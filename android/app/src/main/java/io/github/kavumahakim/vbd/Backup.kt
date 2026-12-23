package io.github.kavumahakim.vbd

import android.content.Context
import android.os.SystemClock
import android.text.format.Formatter
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.AudioTrackType
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A second, independent way to download from YouTube: NewPipeExtractor.
 *
 * It goes first for YouTube links without subtitles: it runs inside the app,
 * where yt-dlp has to start Python and spends many seconds before the first
 * byte. yt-dlp takes over whenever this fails, and this gets another go when
 * yt-dlp fails. The two are maintained separately and break at different
 * times, so one engine being down rarely means both are.
 *
 * It is plain on purpose: the best H.264 video and AAC audio within
 * the quality cap, joined by FFmpeg without re-encoding; or the best audio,
 * converted to the chosen format. Subtitles stay yt-dlp's.
 */
object Backup {
    const val NAME = "NewPipe"
    private val SEARCH = Regex("^yt(?:m)?search\\d*:", RegexOption.IGNORE_CASE)
    private val HOSTS = setOf(
        "youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be",
        "www.youtube-nocookie.com", "youtube-nocookie.com",
    )
    private const val CHUNK = 2L * 1024 * 1024
    private const val CONNECTIONS = 4
    private const val COVER_LIMIT_S = 10L
    private const val LOOKUP_TRIES = 3
    private const val REFUSED_PAUSE_MS = 4_000L
    private const val REFUSED = "YouTube says to confirm you're not a bot"
    private const val PAGE_LIFE_MS = 2 * 60_000L
    private const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

    class Cancelled : Exception()

    @Volatile private var initialised = false

    private fun init() {
        if (initialised) return
        synchronized(this) {
            if (!initialised) {
                NewPipe.init(Http, Localization("en", "US"))
                initialised = true
            }
        }
    }

    /** True for a YouTube video link or a YouTube search target such as ytsearch1:… */
    fun handles(url: String): Boolean {
        val u = url.trim()
        if (SEARCH.containsMatchIn(u)) return true
        val parsed = runCatching { java.net.URI(u) }.getOrNull() ?: return false
        val host = parsed.host?.lowercase() ?: return false
        if (host !in HOSTS) return false
        val path = parsed.path.orEmpty()
        if (host == "youtu.be") return path.trim('/').isNotEmpty()
        return path.startsWith("/watch") || path.startsWith("/shorts/") || path.startsWith("/live/") ||
            path.startsWith("/embed/") || path.startsWith("/v/")
    }

    data class Result(val file: File?, val videoId: String, val skipped: Boolean = false)

    // ------------------------------------------------- player and search

    /**
     * A direct audio link for the player, found in-process. yt-dlp has to start
     * Python on every lookup, which takes seconds on a phone; NewPipe answers in
     * about one. Itag 140 (AAC, about 130 kbps) and 139 (AAC, about 50 kbps) are
     * the same files yt-dlp picks for Normal and Data saver, so cached bytes of a
     * song stay valid whichever engine looked it up. Blocking.
     */
    fun playerAudio(url: String, dataSaver: Boolean): Pair<StreamInfo, AudioStream> =
        firstLive({ isRefused(it.second.content) }) { attempt -> findAudio(url, dataSaver, fresh = attempt > 0) }

    /** Pages read in the last [PAGE_LIFE_MS]: a song's sound and its picture come from one request, as YouTube refuses who asks a lot. */
    private val pages = ConcurrentHashMap<String, Pair<Long, StreamInfo>>()

    private fun page(url: String, fresh: Boolean): StreamInfo {
        init()
        val page = resolve(url)
        val oldest = System.currentTimeMillis() - PAGE_LIFE_MS
        pages.values.removeIf { it.first < oldest }
        if (fresh) pages.remove(page)
        // The picture would only be refused as its sound just was.
        if (refusedWithin(REFUSED_PAUSE_MS)) throw IOException(REFUSED)
        return try {
            pages.computeIfAbsent(page) { System.currentTimeMillis() to StreamInfo.getInfo(ServiceList.YouTube, it) }.second
        } catch (e: SignInConfirmNotBotException) {
            refusedAt = System.currentTimeMillis()
            throw e
        }
    }

    @Volatile private var refusedAt = 0L

    /** YouTube lately took this connection for a bot. Asking more only makes that last longer. */
    fun refusedWithin(ms: Long) = System.currentTimeMillis() - refusedAt < ms

    /** For when a link from one of them stopped working. */
    fun forgetPages() = pages.clear()

    private fun findAudio(url: String, dataSaver: Boolean, fresh: Boolean): Pair<StreamInfo, AudioStream> {
        val info = page(url, fresh)
        val m4a = info.audioStreams.filter {
            plainHttp(it) && it.format == MediaFormat.M4A &&
                (it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL)
        }
        val wanted = if (dataSaver) listOf(139, 140) else listOf(140)
        val audio = wanted.firstNotNullOfOrNull { itag -> m4a.firstOrNull { it.itag == itag } }
            ?: throw IOException("NewPipe found no AAC audio stream")
        return info to audio
    }

    /** The best H.264 video-only stream up to [cap] lines tall, to play beside [playerAudio]'s sound. Blocking. */
    fun playerVideo(url: String, cap: Int): VideoStream = firstLive({ isRefused(it.content) }) { attempt ->
        val info = page(url, fresh = attempt > 0)
        bestVideo(info.videoOnlyStreams.filter(::plainHttp), cap)
            ?: throw IOException("NewPipe found no H.264 video stream")
    }

    /**
     * YouTube hands out some links that answer 403 from the start and never recover,
     * about one in five when measured; looking the song up again usually gets a good one.
     */
    internal fun <T> firstLive(isRefused: (T) -> Boolean, find: (attempt: Int) -> T): T {
        repeat(LOOKUP_TRIES) { attempt -> find(attempt).let { if (!isRefused(it)) return it } }
        throw IOException("YouTube refused every link it gave")
    }

    /** Asks for one byte. Only a refusal counts: on a slow answer the player may still manage. */
    private fun isRefused(streamUrl: String): Boolean = runCatching {
        val connection = (URL(streamUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 5_000
            setRequestProperty("User-Agent", userAgentFor(streamUrl))
            setRequestProperty("Range", "bytes=0-0")
        }
        try {
            connection.responseCode in setOf(403, 410)
        } finally {
            connection.disconnect()
        }
    }.getOrDefault(false)

    /** The User-Agent googlevideo expects for a link NewPipe found. */
    fun userAgent(streamUrl: String): String = userAgentFor(streamUrl)

    /** YouTube video search, in-process. Blocking. */
    fun search(query: String): List<StreamInfoItem> {
        init()
        val handler = ServiceList.YouTube.searchQHFactory
            .fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        return SearchInfo.getInfo(ServiceList.YouTube, handler).relatedItems.filterIsInstance<StreamInfoItem>()
    }

    /** True for a YouTube link that names a playlist. */
    fun handlesPlaylist(url: String): Boolean {
        val parsed = runCatching { java.net.URI(url.trim()) }.getOrNull() ?: return false
        return parsed.host?.lowercase() in HOSTS && Regex("(^|&)list=[\\w-]+").containsMatchIn(parsed.rawQuery.orEmpty())
    }

    /** What a YouTube playlist holds, as yt-dlp would list it. [limit] 0 takes it all. Blocking. */
    fun playlist(url: String, limit: Int): Playlists.Listing {
        init()
        // NewPipe refuses a list named on a youtu.be link; a Mix only opens beside its video.
        val id = Regex("[?&]list=([\\w-]+)").find(url)?.groupValues?.get(1)
        val page = if (Ytdlp.isMix(url) || id == null) url else "https://www.youtube.com/playlist?list=$id"
        val info = PlaylistInfo.getInfo(ServiceList.YouTube, page)
        val items = info.relatedItems.toMutableList()
        val seen = items.mapTo(mutableSetOf()) { it.url }
        var next = info.nextPage
        while (next != null && (limit == 0 || items.size < limit)) {
            val more = PlaylistInfo.getMoreItems(ServiceList.YouTube, page, next)
            // A page of nothing new means the list goes round in circles.
            if (more.items.count { seen.add(it.url) } == 0) break
            items += more.items
            next = more.nextPage
        }
        val entries = (if (limit > 0) items.take(limit) else items).map {
            // Following a playlist tells its videos apart by ID, and leaves out ones not finished yet.
            val state = when { it.streamType == StreamType.LIVE_STREAM -> "is_live"; it.duration <= 0 -> "is_upcoming"; else -> "" }
            JSONObject().put("id", it.url.substringAfter("v=").substringBefore("&")).put("live_status", state)
                .put("url", it.url).put("title", it.name).put("channel", it.uploaderName.orEmpty())
                .put("thumbnail", it.thumbnails.maxByOrNull { t -> t.height }?.url.orEmpty())
                .put("duration", if (it.duration > 0) it.duration else JSONObject.NULL)
        }
        return Playlists.Listing(true, info.name, entries, JSONObject())
    }

    /**
     * Download one video into [workDir]. Blocking. [progress] gets a fraction
     * and a speed line; [isCancelled] is polled between chunks. With [strict],
     * it fails rather than settle for less than yt-dlp might find.
     */
    fun download(
        context: Context,
        url: String,
        settings: Settings,
        workDir: File,
        alreadyHave: (videoId: String) -> Boolean,
        onTitle: (title: String, thumbnail: String) -> Unit,
        progress: (fraction: Float, speed: String) -> Unit,
        isCancelled: () -> Boolean,
        strict: Boolean = false,
    ): Result {
        init()
        val info = StreamInfo.getInfo(ServiceList.YouTube, resolve(url))
        val id = info.id
        if (alreadyHave(id)) return Result(null, id, skipped = true)
        onTitle(info.name, info.thumbnails.maxByOrNull { it.height }?.url.orEmpty())
        val name = safeName(SongInfo.tidyTitle(info.name))
        val meta = listOf("-metadata", "title=${info.name}", "-metadata", "artist=${info.uploaderName.orEmpty().removeSuffix(" - Topic")}")
        val audios = info.audioStreams.filter(::plainHttp)

        val meter = Meter(context, progress)
        if (settings.audioOnly) {
            val format = settings.audioFormat
            val audio = bestAudio(audios, preferOpus = format == "opus")
                ?: throw IOException("YouTube offered no audio stream.")
            meter.total = size(audio)
            // Ogg (opus) and WAV have no cover the way FFmpeg writes one; the rest do.
            // Looked up while the song downloads, so it costs no time of its own.
            val coverFile = File(workDir, "$name.temp.cover.jpg")   // ".temp." is never saved as a result
            val finding = if (settings.albumArt && format in setOf("mp3", "m4a", "flac"))
                CompletableFuture.supplyAsync { runCatching { findCover(info, coverFile) }.getOrNull() } else null
            val part = File(workDir, "$name.backup-audio.${audio.format?.suffix ?: "m4a"}")
            fetch(audio.content, part, meter, isCancelled)
            val out = File(workDir, "$name.$format")
            val codec = when {
                format == "m4a" && audio.format == MediaFormat.M4A -> listOf("-c:a", "copy")
                format == "opus" && audio.format == MediaFormat.WEBMA_OPUS -> listOf("-c:a", "copy")
                format == "mp3" -> listOf("-c:a", "libmp3lame", "-b:a", "${settings.audioQuality}k")
                format == "m4a" -> listOf("-c:a", "aac", "-b:a", "${settings.audioQuality}k")
                format == "opus" -> listOf("-c:a", "libopus", "-b:a", "${settings.audioQuality}k")
                format == "flac" -> listOf("-c:a", "flac")
                else -> listOf("-c:a", "pcm_s16le")
            }
            progress(1f, "")
            val cover = finding?.let { runCatching { it.get(COVER_LIMIT_S, TimeUnit.SECONDS) }.getOrNull() }
            val plain = listOf("-i", part.path, "-vn") + codec + meta + out.path
            if (cover != null) {
                val withArt = listOf("-i", part.path, "-i", cover.path, "-map", "0:a", "-map", "1:v") + codec +
                    listOf("-c:v", "mjpeg", "-vf", "crop='min(iw,ih)':'min(iw,ih)'", "-disposition:v", "attached_pic") +
                    (if (format == "mp3") listOf("-id3v2_version", "3") else emptyList()) + meta + out.path
                // A cover that will not go in must not cost the song.
                try { Ffmpeg.run(context, withArt, isCancelled) }
                catch (e: Cancelled) { throw e }
                catch (e: IOException) { Ffmpeg.run(context, plain, isCancelled) }
            } else {
                Ffmpeg.run(context, plain, isCancelled)
            }
            part.delete()
            coverFile.delete()
            return Result(out, id)
        }

        val cap = if (settings.quality == "Best available") Int.MAX_VALUE
                  else settings.quality.removeSuffix("p").toIntOrNull() ?: Int.MAX_VALUE
        val out = File(workDir, "$name.mp4")
        val video = bestVideo(info.videoOnlyStreams.filter(::plainHttp), cap)
        val audio = bestAudio(audios.filter { it.format == MediaFormat.M4A }, preferOpus = false)
        if (strict) {
            val best = info.videoOnlyStreams.maxOfOrNull { it.height } ?: 0
            // H.264 stops at 1080p on YouTube, so a taller stream in another codec is no loss.
            if (video == null || audio == null || video.height < minOf(best, cap, 1080))
                throw IOException("NewPipe did not find the best stream.")
        }
        if (video == null || audio == null) {
            // Nothing to join: take the best single MP4 within the cap.
            val single = info.videoStreams.filter { plainHttp(it) && it.format == MediaFormat.MPEG_4 }
                .filter { it.height in 1..cap }.maxByOrNull { it.height }
                ?: throw IOException("YouTube offered no MP4 stream within ${settings.quality}.")
            meter.total = size(single)
            fetch(single.content, out, meter, isCancelled)
            return Result(out, id)
        }
        meter.total = size(video) + size(audio)
        val videoPart = File(workDir, "$name.backup-video.mp4")
        val audioPart = File(workDir, "$name.backup-audio.m4a")
        fetch(video.content, videoPart, meter, isCancelled)
        fetch(audio.content, audioPart, meter, isCancelled)
        progress(1f, "")
        Ffmpeg.run(
            context,
            listOf("-i", videoPart.path, "-i", audioPart.path, "-map", "0:v:0", "-map", "1:a:0", "-c", "copy") +
                meta + listOf("-movflags", "+faststart", out.path),
            isCancelled,
        )
        videoPart.delete()
        audioPart.delete()
        return Result(out, id)
    }

    /** The song's real album cover, else the video's thumbnail. */
    private fun findCover(info: StreamInfo, file: File): File? {
        val real = runCatching {
            SongInfo.cover(info.uploaderName.orEmpty().removeSuffix(" - Topic"), info.name, info.duration.toDouble())
                ?.let { SongInfo.download(it, file) }
        }.getOrNull()
        return real ?: downloadCover(info, file)
    }

    /** The largest thumbnail, saved to [file]. */
    private fun downloadCover(info: StreamInfo, file: File): File? {
        val url = info.thumbnails.maxByOrNull { it.height }?.url?.ifEmpty { null } ?: return null
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", DESKTOP_UA)
        }
        try {
            if (connection.responseCode !in 200..299) return null
            connection.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
            return file
        } finally {
            connection.disconnect()
        }
    }

    // ------------------------------------------------------------- choosing

    private fun plainHttp(s: org.schabi.newpipe.extractor.stream.Stream) =
        s.isUrl && s.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP

    private fun bestVideo(streams: List<VideoStream>, cap: Int): VideoStream? =
        streams.filter { it.format == MediaFormat.MPEG_4 && it.codec.orEmpty().startsWith("avc") && it.height in 1..cap }
            .maxWithOrNull(compareBy<VideoStream>({ it.height }, { it.fps }, { it.bitrate }))

    private fun bestAudio(streams: List<AudioStream>, preferOpus: Boolean): AudioStream? =
        streams.maxWithOrNull(compareBy<AudioStream>(
            // The original soundtrack, not a dub or a described track.
            { it.audioTrackType == null || it.audioTrackType == AudioTrackType.ORIGINAL },
            { (it.format == MediaFormat.WEBMA_OPUS) == preferOpus },
            { it.averageBitrate },
        ))

    private fun size(s: org.schabi.newpipe.extractor.stream.Stream): Long = when (s) {
        is VideoStream -> s.itagItem?.contentLength ?: 0L
        is AudioStream -> s.itagItem?.contentLength ?: 0L
        else -> 0L
    }.coerceAtLeast(0L)

    /** A song found by its name is a recording with a still cover: nothing to watch. */
    fun hasPicture(url: String) = handles(url) && !isSearch(url)

    fun isSearch(url: String) = SEARCH.containsMatchIn(url.trim())

    /** The page of YouTube Music's recording of the song a search target names, or null when it has none. Blocking. */
    fun findSong(target: String): String? = YtMusic.findSong(target.trim().replace(SEARCH, ""))?.pageUrl

    /** YouTube's upload of the song a search target names. Blocking. */
    fun findVideo(target: String): String {
        init()
        return resolve(target)
    }

    private fun resolve(url: String): String {
        val match = SEARCH.find(url.trim()) ?: return url
        val query = url.trim().substring(match.range.last + 1)
        val handler = ServiceList.YouTube.searchQHFactory
            .fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        val hits = SearchInfo.getInfo(ServiceList.YouTube, handler).relatedItems.filterIsInstance<StreamInfoItem>()
        if (hits.isEmpty()) throw IOException("No YouTube results for “$query”.")
        return hits[bestUpload(hits.map { it.name.orEmpty() to it.uploaderName.orEmpty() }, query)].url
    }

    /** Which of these titles and uploaders is the song itself rather than its official video; failing that, the first. */
    internal fun bestUpload(found: List<Pair<String, String>>, query: String): Int = found.indexOfFirst { (title, uploader) ->
        (!OFFICIAL_VIDEO.containsMatchIn(title) || LYRICS_OR_AUDIO.containsMatchIn(title)) && YtMusic.isMatch(title, uploader, query)
    }.coerceAtLeast(0)

    private val OFFICIAL_VIDEO = Regex("\\b(official|oficial|officiel|music|hd|4k)\\W+(\\w+\\W+)?(video|clip)|" +
        "\\b(video|clip)\\W+(oficial|officiel)|\\bm/?v\\b|[(\\[]\\s*video\\s*[)\\]]", RegexOption.IGNORE_CASE)
    private val LYRICS_OR_AUDIO = Regex("\\b(lyrics?|audio)\\b", RegexOption.IGNORE_CASE)

    internal fun safeName(title: String): String =
        title.replace(Regex("[<>:\"/\\\\|?*\\x00-\\x1f]"), "_").trim().trimEnd('.')
            // Android allows 255 bytes, and a letter can take three or four of them.
            .let { t -> var end = minOf(t.length, 150); while (t.take(end).toByteArray().size > 180) end--; t.take(end) }
            .trimEnd { it.isHighSurrogate() || it == ' ' }.ifEmpty { "video" }

    // ----------------------------------------------------------- downloading

    /** Byte counts across every stream of one job, turned into progress and speed. */
    private class Meter(val context: Context, val report: (Float, String) -> Unit) {
        var total = 0L
        var done = 0L
        private var windowStart = SystemClock.elapsedRealtime()
        private var windowBytes = 0L
        private var speed = ""
        private var lastReport = 0L

        /** Called from every connection's thread. */
        @Synchronized fun add(bytes: Int) {
            done += bytes
            windowBytes += bytes
            val now = SystemClock.elapsedRealtime()
            if (now - windowStart >= 1000) {
                speed = Formatter.formatShortFileSize(context, windowBytes * 1000 / (now - windowStart)) + "/s"
                windowStart = now
                windowBytes = 0
            }
            if (now - lastReport >= 200) {
                lastReport = now
                report(if (total > 0) (done.toFloat() / total).coerceAtMost(0.99f) else -1f, speed)
            }
        }
    }

    /**
     * Fetch a googlevideo URL in ranged chunks, [CONNECTIONS] at a time. The first chunk
     * says how big the file is; a chunk that drops is resumed where it stopped.
     */
    private fun fetch(url: String, out: File, meter: Meter, isCancelled: () -> Boolean) {
        val agent = userAgentFor(url)
        RandomAccessFile(out, "rw").use { file ->
            file.setLength(0)
            val length = fetchChunk(url, agent, file.channel, 0, CHUNK - 1, meter, isCancelled)
            val next = AtomicLong(CHUNK)
            val failure = AtomicReference<Exception>()
            fun work() {
                while (failure.get() == null) {
                    val start = next.getAndAdd(CHUNK)
                    if (start >= length) return
                    try {
                        fetchChunk(url, agent, file.channel, start, minOf(start + CHUNK, length) - 1, meter, isCancelled)
                    } catch (e: Exception) {        // Cancelled too: it must not escape a helper thread
                        failure.compareAndSet(null, e)
                    }
                }
            }
            val helpers = List(minOf(CONNECTIONS - 1L, (length - 1) / CHUNK - 1).toInt().coerceAtLeast(0)) { thread { work() } }
            work()
            // They share this file, so it may only close once they are done.
            helpers.forEach { it.join() }
            failure.get()?.let { throw it }
        }
    }

    /** Fetches bytes [start]..[end] into place, and returns the whole file's length. */
    private fun fetchChunk(
        url: String, agent: String, out: FileChannel, start: Long, end: Long, meter: Meter, isCancelled: () -> Boolean,
    ): Long {
        var position = start
        var length = -1L
        var failures = 0
        while (true) {
            if (isCancelled()) throw Cancelled()
            val connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", agent)
                setRequestProperty("Range", "bytes=$position-$end")
            }
            try {
                val code = connection.responseCode
                if (code != 206) throw IOException("HTTP $code from YouTube's media server")
                length = connection.getHeaderField("Content-Range")?.substringAfter('/', "")?.toLongOrNull()
                    ?: throw IOException("YouTube's media server did not say how big the file is")
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        if (isCancelled()) throw Cancelled()
                        val n = input.read(buffer)
                        if (n < 0) break
                        val bytes = ByteBuffer.wrap(buffer, 0, n)
                        while (bytes.hasRemaining()) position += out.write(bytes, position)
                        meter.add(n)
                    }
                }
                if (position > minOf(end, length - 1)) return length
                throw IOException("The connection to YouTube's media server dropped")
            } catch (e: Cancelled) {
                throw e
            } catch (e: IOException) {
                if (++failures > 3) throw e
                SystemClock.sleep(1000L * failures)
            } finally {
                connection.disconnect()
            }
        }
    }

    private fun userAgentFor(url: String): String {
        val client = Regex("[?&]c=([A-Z_]+)").find(url)?.groupValues?.get(1).orEmpty()
        return runCatching {
            when {
                client.startsWith("VISIONOS") -> YoutubeParsingHelper.getVisionOsUserAgent(null)
                else -> DESKTOP_UA
            }
        }.getOrDefault(DESKTOP_UA)
    }

    /** NewPipe's network access, over HttpURLConnection. */
    private object Http : Downloader() {
        override fun execute(request: Request): Response {
            val connection = (URL(request.url()).openConnection() as HttpURLConnection).apply {
                connectTimeout = TimeUnit.SECONDS.toMillis(10).toInt()
                readTimeout = TimeUnit.SECONDS.toMillis(12).toInt()
                requestMethod = request.httpMethod()
                setRequestProperty("User-Agent", DESKTOP_UA)
                for ((key, values) in request.headers()) {
                    // HttpURLConnection only unzips a body when it asked for gzip itself.
                    if (key.equals("Accept-Encoding", ignoreCase = true)) continue
                    values.forEachIndexed { i, v -> if (i == 0) setRequestProperty(key, v) else addRequestProperty(key, v) }
                }
            }
            try {
                request.dataToSend()?.let { body ->
                    connection.doOutput = true
                    connection.outputStream.use { it.write(body) }
                }
                val code = connection.responseCode
                if (code == 429) throw ReCaptchaException("YouTube is rate limiting this connection", request.url())
                val stream = if (code >= 400) connection.errorStream else connection.inputStream
                val body = stream?.use { it.readBytes().toString(Charsets.UTF_8) }
                val headers = connection.headerFields.filterKeys { it != null }
                return Response(code, connection.responseMessage, headers, body, connection.url.toString())
            } finally {
                connection.disconnect()
            }
        }
    }
}

/** Runs the FFmpeg that youtubedl-android unpacks, the same way it does for yt-dlp. */
object Ffmpeg {
    private fun start(context: Context, binary: String, args: List<String>): Process {
        val packages = File(context.noBackupFilesDir, "youtubedl-android/packages")
        return ProcessBuilder(listOf(File(context.applicationInfo.nativeLibraryDir, binary).path) + args)
            .redirectErrorStream(true)
            .apply {
                environment()["LD_LIBRARY_PATH"] = listOf("python", "ffmpeg", "aria2c")
                    .joinToString(":") { File(packages, "$it/usr/lib").path }
            }
            .start()
    }

    /** The codec of a file's first video stream, such as "vp9", or "" when it cannot be told. */
    fun videoCodec(context: Context, file: File): String = runCatching {
        val process = start(context, "libffprobe.so", listOf("-v", "error", "-select_streams", "v:0",
            "-show_entries", "stream=codec_name", "-of", "default=nk=1:nw=1", file.path))
        process.inputStream.bufferedReader().readText().trim().takeIf { process.waitFor() == 0 }.orEmpty()
    }.getOrDefault("")

    fun run(context: Context, args: List<String>, isCancelled: () -> Boolean) {
        val process = start(context, "libffmpeg.so", listOf("-hide_banner", "-loglevel", "error", "-y") + args)
        val output = StringBuilder()
        val reader = Thread { process.inputStream.bufferedReader().forEachLine { output.appendLine(it) } }
        reader.start()
        // The output ends when FFmpeg does. Process.waitFor with a time limit needs Android 8.
        while (reader.isAlive) {
            if (isCancelled()) {
                process.destroy()
                throw Backup.Cancelled()
            }
            reader.join(300)
        }
        if (process.waitFor() != 0) {
            val tail = output.lines().map { it.trim() }.filter { it.isNotEmpty() }.takeLast(2).joinToString(" ")
            throw IOException("FFmpeg failed: ${tail.ifEmpty { "exit code ${process.exitValue()}" }}")
        }
    }
}
