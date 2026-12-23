package io.github.kavumahakim.vbd

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.util.AtomicFile
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/** Something a followed channel put online. [tries] counts the downloads that failed. */
data class Upload(val id: String, val url: String, val title: String, val thumbnail: String, val tries: Int = 0)

/** A channel or playlist being followed: what it held when last looked at, and what is new since. */
data class Follow(
    val url: String,
    val title: String,
    val thumbnail: String,
    /** Download what is new, instead of only telling. */
    val auto: Boolean = false,
    val seen: List<String> = emptyList(),
    val news: List<Upload> = emptyList(),
) {
    /** This follow after a look at its [uploads], newest first. */
    fun updated(uploads: List<Upload>): Follow {
        val known = seen.toSet()
        val fresh = uploads.filter { it.id !in known }.distinctBy { it.id }
        return copy(seen = (fresh.map { it.id } + seen).take(5000), news = (fresh + news).take(Follows.CHANNEL_LOOK_BACK))
    }
}

/** A channel found by its name. */
data class Channel(val url: String, val title: String, val thumbnail: String, val followers: Long)

/**
 * Follows YouTube channels, artists and playlists: looks for new uploads a few
 * times a day, also with the app closed, and downloads them or tells about them.
 */
object Follows {
    /** Set on the intent that opens the app from the notification. */
    const val EXTRA_SHOW = "showFollowing"
    private const val CHECK_EVERY_MS = 6L * 60 * 60 * 1000
    private const val JOB_ID = 2                // 1 is AppUpdate's
    private const val CHANNEL = "following"
    private const val NOTIFICATION_ID = 4       // 1 to 3 are DownloadService's and AppUpdate's
    private const val MAX_TRIES = 3
    /** A channel lists its newest uploads first, so this many are enough to find what is new. */
    internal const val CHANNEL_LOOK = 15
    /** shortcut: how far back a look goes when all of those are new; raise it if a channel puts up more than this at once. */
    internal const val CHANNEL_LOOK_BACK = 200
    private val CHANNEL_LINK = Regex("youtube\\.com/(?:@|channel/|c/|user/)", RegexOption.IGNORE_CASE)

    private lateinit var app: Context
    private lateinit var file: AtomicFile
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val checking = Mutex()
    private val _list = MutableStateFlow<List<Follow>>(emptyList())
    private val _busy = MutableStateFlow(false)
    val list: StateFlow<List<Follow>> = _list.asStateFlow()
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun init(context: Context) {
        app = context.applicationContext
        file = AtomicFile(File(context.filesDir, "follows.json"))
        _list.value = runCatching { parse(String(file.readFully())) }.getOrDefault(emptyList())
        schedule()
    }

    internal fun parse(text: String): List<Follow> = JSONArray(text).objects().map { f ->
        val seen = f.optJSONArray("seen") ?: JSONArray()
        Follow(f.str("url"), f.str("title"), f.str("thumbnail"), f.optBoolean("auto"), (0 until seen.length()).map(seen::getString),
            f.optJSONArray("news")?.objects().orEmpty().map {
                Upload(it.str("id"), it.str("url"), it.str("title"), it.str("thumbnail"), it.optInt("tries"))
            })
    }

    internal fun format(follows: List<Follow>): String = JSONArray(follows.map { f ->
        JSONObject().put("url", f.url).put("title", f.title).put("thumbnail", f.thumbnail).put("auto", f.auto)
            .put("seen", JSONArray(f.seen))
            .put("news", JSONArray(f.news.map {
                JSONObject().put("id", it.id).put("url", it.url).put("title", it.title).put("thumbnail", it.thumbnail).put("tries", it.tries)
            }))
    }).toString()

    private fun change(edit: (List<Follow>) -> List<Follow>) {
        _list.update(edit)
        scope.launch {
            synchronized(file) {
                val out = file.startWrite()
                try {
                    out.write(format(_list.value).toByteArray())
                    file.finishWrite(out)
                } catch (e: IOException) {
                    file.failWrite(out)
                }
            }
        }
    }

    private fun edit(url: String, edit: (Follow) -> Follow) = change { list -> list.map { if (it.url == url) edit(it) else it } }

    // ------------------------------------------------------ choosing what to follow

    /** YouTube channels with [name], the most followed first. */
    suspend fun find(name: String): List<Channel> = withContext(Dispatchers.IO) {
        Engine.await()
        val query = URLEncoder.encode(name.trim(), "UTF-8")
        // sp= is the search page's own "Channels only" filter.
        Playlists.flat("https://www.youtube.com/results?search_query=$query&sp=EgIQAg%3D%3D", 12)
            .map { Channel(entryUrl(it), it.str("title"), picture(it), it.optLong("channel_follower_count")) }
            .filter { it.url.isNotEmpty() && it.title.isNotEmpty() }
            .distinctBy { it.url }
            .sortedByDescending { it.followers }
    }

    /** Follows [url] from now on: what it holds already is not news. Returns its name. */
    suspend fun add(url: String, title: String = "", thumbnail: String = ""): String = withContext(Dispatchers.IO) {
        _list.value.firstOrNull { it.url == url }?.let { return@withContext it.title }
        Engine.await()
        val listing = Playlists.read(url, if (CHANNEL_LINK.containsMatchIn(url)) CHANNEL_LOOK * 4 else 0)
        if (!listing.isPlaylist) throw IOException("That link is one video. Use a channel or a playlist.")
        val name = title.ifEmpty { listing.title.removeSuffix(" - Videos") }
        val follow = Follow(url, name, thumbnail.ifEmpty { picture(listing.root) },
            seen = uploads(listing.entries).map { it.id })
        change { list -> if (list.any { it.url == url }) list else list + follow }
        schedule()
        name
    }

    fun remove(url: String) {
        change { list -> list.filterNot { it.url == url } }
        schedule()
    }

    fun setAuto(url: String, on: Boolean) = edit(url) { it.copy(auto = on) }

    fun clearNews() = change { list -> list.map { it.copy(news = emptyList()) } }

    private fun picture(o: JSONObject) = bestThumbnail(o).let { if (it.startsWith("//")) "https:$it" else it }

    /** What can be watched now: a stream that has not started, or is for members only, is news once it can. */
    internal fun uploads(entries: List<JSONObject>): List<Upload> = entries.filter {
        it.str("live_status") !in setOf("is_upcoming", "is_live") &&
            it.str("availability") !in setOf("subscriber_only", "premium_only", "needs_auth", "private")
    }.map { Upload(it.str("id").ifEmpty { entryUrl(it) }, entryUrl(it), it.str("title"), picture(it)) }

    /** What a followed link holds: all of a playlist, or a channel's uploads since the last look. */
    internal fun newest(url: String, seen: List<String>, read: (Int) -> List<Upload>): List<Upload> {
        if (!CHANNEL_LINK.containsMatchIn(url)) return read(0)
        val uploads = read(CHANNEL_LOOK)
        if (uploads.isEmpty() || seen.isEmpty() || uploads.any { it.id in seen }) return uploads
        // Up to the first known one: what follows it is old, whether it was seen or not.
        val further = read(CHANNEL_LOOK_BACK)
        return further.take(further.indexOfFirst { it.id in seen }.coerceAtLeast(0)).ifEmpty { uploads }
    }

    // ---------------------------------------------------------------- checking

    fun checkOnOpen() {
        val last = prefs().getLong("lastCheck", 0)
        if (_list.value.isNotEmpty() && System.currentTimeMillis() - last > CHECK_EVERY_MS) scope.launch { check() }
    }

    /** Looks at everything followed; [done] hears how many uploads are new, or null when nothing could be read. */
    fun checkNow(done: (Int?) -> Unit) {
        scope.launch {
            val found = check()
            withContext(Dispatchers.Main) { done(found) }
        }
    }

    private suspend fun check(): Int? {
        val found = mutableListOf<Pair<Follow, Upload>>()
        var read = 0
        checking.withLock {
            _busy.value = true
            try {
                Engine.await()
                for (follow in _list.value) {
                    val uploads = try {
                        newest(follow.url, follow.seen) { limit -> uploads(Playlists.read(follow.url, limit).entries) }
                    } catch (e: Exception) {
                        Log.w("Follows", "Could not look at ${follow.url}: ${e.message}")
                        continue
                    }
                    read++
                    val known = follow.seen.toSet()
                    found += uploads.filter { it.id !in known }.distinctBy { it.id }.map { follow to it }
                    edit(follow.url) { it.updated(uploads) }
                }
            } finally {
                _busy.value = false
            }
            if (read > 0) prefs().edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            if (found.isNotEmpty()) announce(found)
        }
        // Not inside the lock: downloads take long, and looking again meanwhile is fine.
        scope.launch { download() }.also { downloading = it }
        return if (read > 0 || _list.value.isEmpty()) found.size else null
    }

    @Volatile private var downloading: Job? = null
    private val fetching = Mutex()

    /** Downloads what is new from the follows set to that. Mobile data is left alone; the next check on Wi-Fi gets it. */
    private suspend fun download() = fetching.withLock {
        if (app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered != false) return@withLock
        for (follow in _list.value.filter { it.auto }) {
            val wanted = follow.news.filter { it.tries < MAX_TRIES }
            if (wanted.isEmpty()) continue
            val ids = Downloads.addSearchResults(
                wanted.map { SearchResult(it.title, it.url, follow.title, null, null, it.thumbnail) },
                SettingsStore.current, follow.title, automatic = true)
            val jobs = Downloads.jobs.first { jobs -> jobs.none { it.id in ids && !it.status.finished } }.associateBy { it.id }
            val results = wanted.mapIndexed { i, upload -> upload.id to jobs[ids[i]]?.status }.toMap()
            edit(follow.url) { f ->
                f.copy(news = f.news.mapNotNull { upload ->
                    when (results[upload.id]) {
                        JobStatus.Done, JobStatus.Skipped -> null
                        JobStatus.Failed -> upload.copy(tries = upload.tries + 1)
                        // Cancelled or taken off the list by hand: not fetched again by itself.
                        else -> if (upload.id in results) upload.copy(tries = MAX_TRIES) else upload
                    }
                })
            }
        }
    }

    private fun announce(found: List<Pair<Follow, Upload>>) {
        val manager = app.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "New uploads", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val names = found.map { it.first.title }.distinct()
        val open = Intent(app, MainActivity::class.java).putExtra(EXTRA_SHOW, true).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(app, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(if (found.size == 1) "New from ${names[0]}" else "${found.size} new from ${names.joinToString(", ")}")
            .setContentText(found.first().second.title)
            .setStyle(NotificationCompat.BigTextStyle().bigText(found.take(6).joinToString("\n") { it.second.title }))
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(app, NOTIFICATION_ID, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build())
    }

    // ------------------------------------------------- while the app is closed

    private fun prefs() = app.getSharedPreferences("follows", Context.MODE_PRIVATE)

    /** Has Android run [CheckJob] a few times a day while anything is followed. */
    private fun schedule() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (_list.value.isEmpty()) return jobs.cancel(JOB_ID)
        if (jobs.allPendingJobs.any { it.id == JOB_ID }) return     // scheduling again would restart its clock
        jobs.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(app, CheckJob::class.java))
                .setPeriodic(CHECK_EVERY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        )
    }

    class CheckJob : JobService() {
        private var check: Job? = null

        override fun onStartJob(params: JobParameters): Boolean {
            check = scope.launch {
                runCatching { check() }.onFailure { Log.w("Follows", "Check failed", it) }
                downloading?.join()     // the app may be stopped as soon as the job is finished
                jobFinished(params, false)
            }
            return true
        }

        override fun onStopJob(params: JobParameters): Boolean {
            check?.cancel()
            return false
        }
    }
}
