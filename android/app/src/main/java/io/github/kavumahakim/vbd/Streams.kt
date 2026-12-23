package io.github.kavumahakim.vbd

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import org.schabi.newpipe.extractor.stream.VideoStream

/**
 * Turns a page link (or a yt-dlp search such as ytsearch1:artist title) into
 * a playable audio URL, on demand.
 *
 * yt-dlp takes several seconds per lookup on a phone, so links are kept
 * until shortly before YouTube expires them (about six hours), two requests
 * for the same song share one lookup, and the next songs in the queue are
 * looked up early while the current one plays.
 */
object Streams {
    const val SCHEME = "vbdstream"
    private const val VIDEO = "video"
    private const val TAG = "Streams"
    private const val STAND_IN = "?"
    private const val NO_OFFICIAL_VIDEOS = "no official videos"
    private const val EXPIRY_MARGIN_MS = 30L * 60 * 1000
    private const val FALLBACK_LIFETIME_MS = 2L * 60 * 60 * 1000

    enum class Quality(val label: String, val format: String) {
        // Direct (http) links only: the player reads each song as one file, so an
        // HLS-only source (SoundCloud today) is refused instead of half-playing.
        // YouTube's itags first, the same ones the NewPipe lookup takes, so a song's
        // cached bytes match whichever engine found its link.
        Normal("Normal · about 130 kbps", "140/ba[ext=m4a][protocol^=http]/ba[protocol^=http]/b[protocol^=http]"),
        DataSaver("Data saver · about 50 kbps", "139/140/wa[ext=m4a][protocol^=http]/ba[abr<=70][protocol^=http]/wa[protocol^=http]/ba[protocol^=http]/b[protocol^=http]"),
    }

    data class Resolved(
        val url: String,
        val headers: Map<String, String>,
        val expiresAt: Long,
        val title: String,
        val artist: String,
        val duration: Double?,
        val thumbnail: String,
        val webpage: String,
    ) {
        fun toJson(): String = JSONObject().apply {
            put("url", url); put("headers", JSONObject(headers)); put("expiresAt", expiresAt)
            put("title", title); put("artist", artist); put("duration", duration ?: JSONObject.NULL)
            put("thumbnail", thumbnail); put("webpage", webpage)
        }.toString()

        companion object {
            fun fromJson(text: String): Resolved {
                val o = JSONObject(text)
                val h = o.optJSONObject("headers")
                val headers = h?.keys()?.asSequence()?.associateWith { h.optString(it) }.orEmpty()
                return Resolved(o.str("url"), headers, o.optLong("expiresAt"), o.str("title"), o.str("artist"),
                    o.numOrNull("duration"), o.str("thumbnail"), o.str("webpage"))
            }
        }
    }

    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private val links = ConcurrentHashMap<String, Resolved>()
    // shortcut: video links live in memory only and are looked up once per song; persist them like
    // links if starting a video after a restart feels slow.
    private val videoLinks = ConcurrentHashMap<String, Resolved>()
    /** Search target to the page found for it, kept so a song always means the same recording. */
    private lateinit var matchPrefs: SharedPreferences
    private val matches = ConcurrentHashMap<String, String>()
    private val inflight = ConcurrentHashMap<String, Lookup>()
    /** Keys of the songs the player will reach next; older prefetches are dropped. */
    @Volatile private var wanted: Set<String> = emptySet()
    // One quality per song for the life of the app: cached bytes of one
    // quality must never be continued with bytes of another.
    private val pinned = ConcurrentHashMap<String, Quality>()
    // The same for the lines of its picture.
    private val pinnedCaps = ConcurrentHashMap<String, Int>()
    // Prefetches only, two at a time: a slow phone gains nothing from more
    // yt-dlp processes fighting for the CPU. The playing song runs on the player's thread.
    private val pool = Executors.newFixedThreadPool(2)
    // NewPipe runs here so a lookup can stop waiting on it after NEWPIPE_LIMIT_S.
    private val newPipePool = Executors.newCachedThreadPool()
    private const val NEWPIPE_LIMIT_S = 15L
    private const val PREFETCH_PAUSE_MS = 2 * 60_000L
    private const val HEAD_START_MS = 6_000L
    private val _lastLookupMs = MutableStateFlow(-1L)

    /** How long the most recent yt-dlp lookup took, for Settings. -1 before the first. */
    val lastLookupMs: StateFlow<Long> = _lastLookupMs.asStateFlow()

    /** Called on a worker thread whenever a lookup brings back a song's details. */
    @Volatile var onResolved: ((pageUrl: String, Resolved) -> Unit)? = null

    fun init(context: Context) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("stream_links", Context.MODE_PRIVATE)
        matchPrefs = app.getSharedPreferences("song_matches", Context.MODE_PRIVATE)
        // Videos matched before official ones were avoided only stand in until they are looked for again.
        val again = !matchPrefs.getBoolean(NO_OFFICIAL_VIDEOS, false)
        for ((target, page) in matchPrefs.all) if (page is String) {
            matches[if (again && !target.startsWith(STAND_IN) && "music.youtube.com" !in page) STAND_IN + target else target] = page
        }
        if (again) matchPrefs.edit().clear().putBoolean(NO_OFFICIAL_VIDEOS, true)
            .apply { matches.forEach { (target, page) -> putString(target, page) } }.apply()
        val now = System.currentTimeMillis()
        val stale = mutableListOf<String>()
        for ((key, value) in prefs.all) {
            val r = runCatching { Resolved.fromJson(value as String) }.getOrNull()
            // A search's link from before matches were kept may be for another recording.
            val unmatched = key.substringAfter('|').let { Backup.isSearch(it) && !matches.containsKey(it) }
            if (r == null || r.expiresAt <= now || unmatched) stale += key else links[key] = r
        }
        if (stale.isNotEmpty()) prefs.edit().apply { stale.forEach(::remove) }.apply()
    }

    // ------------------------------------------------------------- stream URIs

    fun uriFor(pageUrl: String): Uri =
        Uri.Builder().scheme(SCHEME).authority("track").appendQueryParameter("u", pageUrl).build()

    /** The picture of a streamed YouTube video, played beside its sound from [uriFor]. */
    fun videoUriFor(pageUrl: String): Uri =
        Uri.Builder().scheme(SCHEME).authority(VIDEO).appendQueryParameter("u", pageUrl).build()

    fun isVideo(uri: Uri) = uri.scheme == SCHEME && uri.authority == VIDEO

    fun pageUrlOf(uri: Uri?): String? =
        if (uri?.scheme == SCHEME) uri.getQueryParameter("u") else null

    fun pageUrlOf(mediaId: String): String? = pageUrlOf(Uri.parse(mediaId))

    // ----------------------------------------------------------------- quality

    private fun metered(): Boolean =
        app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false

    fun qualityFor(pageUrl: String): Quality = pinned.getOrPut(pageUrl) {
        val s = SettingsStore.current
        val name = if (metered()) s.streamQualityMobile else s.streamQualityWifi
        Quality.entries.firstOrNull { it.name == name } ?: Quality.Normal
    }

    /** The media cache's key: the recording and its pinned quality, not the expiring URL. Blocking the first time. */
    fun cacheKey(uri: Uri): String {
        val page = watchUrl(pageUrlOf(uri) ?: return uri.toString())
        if (isVideo(uri)) return "$VIDEO${videoCap(pageUrlOf(uri) ?: page)}|$page"
        return "${qualityFor(page).name}|$page"
    }

    // ---------------------------------------------------------------- lookups

    /** The page to play or save for [pageUrl]: itself, or what its search found. Blocking the first time. */
    fun watchUrl(pageUrl: String): String {
        if (!Backup.isSearch(pageUrl)) return pageUrl
        matches[pageUrl]?.let { return it }
        return try {
            newPipePool.submit<String> {
                matches.computeIfAbsent(pageUrl) { target ->
                    val song = runCatching { Backup.findSong(target) }
                    // A refused search is asked again after a restart; until then its video stands in.
                    (song.getOrNull() ?: Backup.findVideo(target)).also { keepMatch(if (song.isSuccess) target else STAND_IN + target, it) }
                }
            }.get(NEWPIPE_LIMIT_S, TimeUnit.SECONDS)
        } catch (e: Exception) {
            Log.w(TAG, "No match for $pageUrl, leaving the search to yt-dlp: ${(e.cause ?: e).message}")
            // Offline, the stand-in may still be in the cache.
            matches[STAND_IN + pageUrl] ?: pageUrl
        }
    }

    private fun keepMatch(target: String, page: String) = matchPrefs.edit().putString(target, page).apply()

    /** YouTube's own answer when [failed], the match for a search, will not play: it may be blocked in this country. */
    private fun rematch(pageUrl: String, failed: String): String? {
        if (failed == pageUrl) return null
        val other = runCatching { Backup.findVideo(pageUrl) }.getOrNull()?.takeIf { it != failed } ?: return null
        matches[pageUrl] = other
        keepMatch(pageUrl, other)
        return other
    }

    /**
     * One song's lookup. Whoever claims [started] first runs it: a prefetch
     * thread, or the player itself when it needs the song before a prefetch
     * thread got to it. Everyone else waits on [future].
     */
    private class Lookup(val find: () -> Resolved) {
        val future = CompletableFuture<Resolved>()
        val started = AtomicBoolean(false)
    }

    private fun run(l: Lookup, key: String) {
        if (!l.started.compareAndSet(false, true)) return
        try {
            l.future.complete(l.find())
        } catch (e: Throwable) {
            l.future.completeExceptionally(e)
        } finally {
            inflight.remove(key, l)
        }
    }

    /**
     * Blocking: Media3 calls it on its loader thread. The song being played
     * never queues behind prefetches: unless a lookup for it is already
     * running, it is looked up right here, at once.
     */
    fun resolve(pageUrl: String): Resolved {
        val key = "${qualityFor(pageUrl).name}|$pageUrl"
        return linkFor(links, key) { lookup(pageUrl, key) }
    }

    private fun linkFor(known: Map<String, Resolved>, key: String, find: () -> Resolved): Resolved {
        known[key]?.takeIf { it.expiresAt > System.currentTimeMillis() }?.let { return it }
        val l = inflight.computeIfAbsent(key) { Lookup(find) }
        run(l, key)
        return try {
            l.future.get()
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: "Could not find a stream", e.cause)
        } catch (e: InterruptedException) {
            throw IOException("Stream lookup was interrupted", e)
        }
    }

    /**
     * Look the songs coming up in the background, so each starts at once
     * when its turn comes. Replaces the previous list: a song skipped past is
     * dropped if its lookup has not begun, so it never holds up newer ones.
     * Those [withPicture] have their video link looked up too.
     */
    fun prefetch(pageUrls: List<String>, withPicture: Set<String>) {
        if (Backup.refusedWithin(PREFETCH_PAUSE_MS)) return
        val finds = LinkedHashMap<String, () -> Resolved>()
        for (page in pageUrls) {
            val key = "${qualityFor(page).name}|$page"
            finds[key] = { lookup(page, key) }
            if (page in withPicture) videoCap(page).let { cap -> finds["$cap|$page"] = { lookupVideo(page, cap) } }
        }
        wanted = finds.keys
        for ((key, find) in finds) {
            if ((links[key] ?: videoLinks[key])?.let { it.expiresAt > System.currentTimeMillis() } == true) continue
            var created = false
            val l = inflight.computeIfAbsent(key) { created = true; Lookup(find) }
            if (!created) continue
            pool.execute {
                if (key in wanted) run(l, key)
                // Not wanted any more: let the player start it fresh if it ever asks.
                else if (!l.started.get()) inflight.remove(key, l)
            }
        }
    }

    /** Video lines: 720 on Wi-Fi, 360 on mobile data, so the picture costs little there. */
    private fun videoCap(pageUrl: String): Int = pinnedCaps.getOrPut(pageUrl) { if (metered()) 360 else 720 }

    /** The video-only link for a YouTube page, to play beside its sound. Blocking: the player's loader thread. */
    fun resolveVideo(pageUrl: String): Resolved {
        val cap = videoCap(pageUrl)
        return linkFor(videoLinks, "$cap|$pageUrl") { lookupVideo(pageUrl, cap) }
    }

    private fun lookupVideo(pageUrl: String, cap: Int): Resolved {
        // No yt-dlp here: the song waits for its picture, and is better off starting without one.
        val video = try {
            newPipePool.submit<VideoStream> { Backup.playerVideo(watchUrl(pageUrl), cap) }.get(NEWPIPE_LIMIT_S, TimeUnit.SECONDS)
        } catch (e: ExecutionException) {
            throw NoPicture(e.cause)
        } catch (e: TimeoutException) {
            throw NoPicture(e)
        }
        val resolved = Resolved(video.content, mapOf("User-Agent" to Backup.userAgent(video.content)), expiresAt(video.content),
            "", "", null, "", pageUrl)
        videoLinks["$cap|$pageUrl"] = resolved
        return resolved
    }

    /** Only the picture could not be had, whatever the reason: the song plays without it. */
    class NoPicture(cause: Throwable?) : IOException("No picture found", cause)

    /** Forget a link that stopped working (HTTP 403 once YouTube expires it early). */
    fun invalidate(pageUrl: String) {
        Backup.forgetPages()
        videoLinks.keys.removeIf { it.endsWith("|$pageUrl") }
        val key = "${qualityFor(pageUrl).name}|$pageUrl"
        links.remove(key)
        prefs.edit().remove(key).apply()
    }

    /** What a lookup found, if it is still fresh: titles and artwork for the UI. */
    fun known(pageUrl: String): Resolved? =
        Quality.entries.firstNotNullOfOrNull { q -> links["${q.name}|$pageUrl"] }

    private fun lookup(pageUrl: String, key: String): Resolved {
        val quality = qualityFor(pageUrl)
        val started = SystemClock.elapsedRealtime()
        // YouTube links go to NewPipe first: it runs in-process and answers in about
        // a second, where yt-dlp needs several just to start Python.
        fun find(page: String) = if (Backup.handles(page)) youtubeLookup(page, quality) else ytdlpLookup(page, quality.format)
        val watch = watchUrl(pageUrl)
        val resolved = try {
            find(watch)
        } catch (e: IOException) {
            // Turned away or offline says nothing about the match.
            val passing = e.message.orEmpty().let { Ytdlp.TURNED_AWAY.containsMatchIn(it) || Ytdlp.NETWORK_TROUBLE.containsMatchIn(it) }
            find((if (passing) null else rematch(pageUrl, watch)) ?: throw e)
        }
        val took = SystemClock.elapsedRealtime() - started
        _lastLookupMs.value = took
        Log.i(TAG, "Looked up $pageUrl in $took ms")
        links[key] = resolved
        prefs.edit().putString(key, resolved.toJson()).apply()
        onResolved?.invoke(pageUrl, resolved)
        return resolved
    }

    private fun expiresAt(url: String): Long {
        val expire = Regex("[?&]expire=(\\d+)").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000)
        return (expire ?: (System.currentTimeMillis() + FALLBACK_LIFETIME_MS)) - EXPIRY_MARGIN_MS
    }

    /**
     * NewPipe first; when it fails or has not answered in [HEAD_START_MS], yt-dlp starts
     * as well and the first link found is played, so no single slow lookup is waited out.
     */
    private fun youtubeLookup(pageUrl: String, quality: Quality): Resolved {
        val quick = CompletableFuture.supplyAsync({ newPipeLookup(pageUrl, quality) }, newPipePool)
        try {
            return quick.get(HEAD_START_MS, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            val reason = if (e is TimeoutException) "no answer in $HEAD_START_MS ms" else (e.cause ?: e).message
            Log.w(TAG, "NewPipe could not look up $pageUrl, trying yt-dlp too: $reason")
        }
        val id = "lookup-${UUID.randomUUID()}"
        val slow = CompletableFuture.supplyAsync({ ytdlpLookup(pageUrl, quality.format, id) }, newPipePool)
        val found = firstOf(quick, slow)
        // A yt-dlp that is no longer needed would only slow the phone down.
        if (!slow.isDone) YoutubeDL.getInstance().destroyProcessById(id)
        return found
    }

    /** Whichever of the two succeeds first; when both fail, [second]'s reason. Blocking. */
    internal fun <T> firstOf(first: CompletableFuture<T>, second: CompletableFuture<T>): T {
        val found = CompletableFuture<T>()
        for (f in listOf(first, second)) f.whenComplete { value, _ -> if (!f.isCompletedExceptionally) found.complete(value) }
        CompletableFuture.allOf(first, second).whenComplete { _, _ ->
            second.whenComplete { _, e -> if (e != null) found.completeExceptionally(e.cause ?: e) }
        }
        try {
            return found.get()
        } catch (e: ExecutionException) {
            throw (e.cause as? IOException) ?: IOException(e.cause?.message ?: "Could not find a stream", e.cause)
        }
    }

    private fun newPipeLookup(pageUrl: String, quality: Quality): Resolved {
        val (info, audio) = Backup.playerAudio(pageUrl, dataSaver = quality == Quality.DataSaver)
        return Resolved(
            url = audio.content,
            headers = mapOf("User-Agent" to Backup.userAgent(audio.content)),
            expiresAt = expiresAt(audio.content),
            title = info.name.orEmpty(),
            artist = info.uploaderName.orEmpty().removeSuffix(" - Topic"),
            duration = info.duration.takeIf { it > 0 }?.toDouble(),
            thumbnail = info.thumbnails.maxByOrNull { it.height }?.url.orEmpty(),
            webpage = info.url.orEmpty(),
        )
    }

    private fun ytdlpLookup(pageUrl: String, format: String, processId: String? = null): Resolved {
        runBlocking { Engine.await() }
        val request = YoutubeDLRequest(pageUrl)
            .addOption("-f", format)
            .addOption("-j")
            .addOption("--no-playlist")
            .addOption("--no-warnings")
        val out = try {
            Engine.usingYtdlp { YoutubeDL.getInstance().execute(request, processId) }.out
        } catch (e: YoutubeDLException) {
            throw IOException(Ytdlp.cleanError(e.message.orEmpty()))
        } catch (e: YoutubeDL.CanceledException) {
            throw IOException("Stream lookup was cancelled")
        }
        val line = out.lines().lastOrNull { it.startsWith("{") } ?: throw IOException("yt-dlp found no stream")
        val info = JSONObject(line)
        // A merged format carries its parts in requested_formats; take the audio one.
        val chosen = info.optJSONArray("requested_formats")?.objects()
            ?.firstOrNull { it.str("vcodec") == "none" } ?: info
        val url = chosen.str("url").ifEmpty { info.str("url") }
        if (url.isEmpty()) throw IOException("yt-dlp found no playable stream")
        val headersJson = chosen.optJSONObject("http_headers") ?: info.optJSONObject("http_headers")
        val headers = headersJson?.keys()?.asSequence()?.associateWith { headersJson.optString(it) }.orEmpty()
        return Resolved(
            url = url,
            headers = headers,
            expiresAt = expiresAt(url),
            title = info.str("track").ifEmpty { info.str("title") },
            artist = info.str("artist").ifEmpty { info.str("uploader") }.ifEmpty { info.str("channel") }
                .removeSuffix(" - Topic"),
            duration = info.numOrNull("duration"),
            thumbnail = bestThumbnail(info),
            webpage = info.str("webpage_url"),
        )
    }
}
