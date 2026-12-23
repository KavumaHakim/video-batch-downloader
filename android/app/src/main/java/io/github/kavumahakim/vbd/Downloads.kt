package io.github.kavumahakim.vbd

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

enum class JobStatus(val label: String) {
    Reading("Reading link…"),
    Queued("Queued"),
    Starting("Starting…"),
    Downloading("Downloading"),
    Processing("Processing…"),
    Saving("Saving to Downloads…"),
    Waiting("The site is rate limiting — waiting before trying again"),
    Done("Done"),
    Skipped("Already downloaded"),
    Failed("Failed"),
    Cancelled("Cancelled");

    val finished: Boolean get() = this == Done || this == Skipped || this == Failed || this == Cancelled
}

data class DownloadJob(
    val id: Long,
    val url: String,
    val settings: Settings,
    val title: String = "",
    val playlistTitle: String = "",
    val thumbnail: String = "",
    /** True for links that are read first: Spotify, or a playlist/channel to expand. */
    val needsReading: Boolean = false,
    val status: JobStatus = JobStatus.Queued,
    val progress: Float = 0f,
    val speed: String = "",
    val etaSeconds: Long = -1,
    val error: String = "",
    val note: String = "",
    val files: List<SavedFile> = emptyList(),
    /** Save only this part. */
    val clip: Clip? = null,
    /** Queued by Following, which asks for it again itself when it was not finished. */
    val automatic: Boolean = false,
) {
    val displayTitle: String get() = title.ifBlank { url.substringAfter("search1:") } + clip?.let { " · ${it.label}" }.orEmpty()
}

/**
 * The download queue. Links are read (Spotify, playlists), queued, and run a
 * few at a time; each job downloads into its own cache folder and its files
 * are then copied into Download/Video Batch Downloader.
 */
object Downloads {
    private lateinit var app: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ids = AtomicLong(1)
    private val _jobs = MutableStateFlow<List<DownloadJob>>(emptyList())
    val jobs: StateFlow<List<DownloadJob>> = _jobs.asStateFlow()

    private val running = ConcurrentHashMap<Long, Job>()
    private val cancelled: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val lastProgress = ConcurrentHashMap<Long, Long>()
    private val lock = Any()

    private val DESTINATION = Regex("^\\[download] Destination: (.+)$")
    // yt-dlp's own "at 2.1MiB/s", or aria2's "DL:2.1MiB".
    private val SPEED = Regex("at\\s+([\\d.]+\\s*[KMGT]?i?B/s)|DL:([\\d.]+[KMGT]?i?B)")
    /** yt-dlp writes the song's artist, title and length here, for the album cover lookup. */
    private const val META_FILE = "vbd-meta.txt"
    /** The job's own copy of the archive: what it adds counts only once its files are saved. */
    private const val ARCHIVE_COPY = "vbd-archive.txt"
    private val ARIA2_TROUBLE = Regex("aria2c|external downloader", RegexOption.IGNORE_CASE)
    private val PROCESSING = listOf(
        "[Merger]", "[ExtractAudio]", "[EmbedSubtitle]", "[FixupM3u8]", "[FixupM4a]",
        "[VideoConvertor]", "[Metadata]", "[SubtitlesConvertor]",
    )
    private const val NOTE_NO_SUBTITLES = "Subtitles were unavailable — downloaded without them"
    private const val NOTE_NO_ART = "The album art could not be added — saved without it"
    private const val NOTE_NOT_H264 = "Could not be converted to H.264, so it may not play everywhere"
    private val VIDEO_EXTENSIONS = setOf("mp4", "mkv", "webm", "mov", "m4v", "flv", "avi", "ts", "3gp")
    private const val NOTE_BACKUP = "yt-dlp failed, so the backup downloader (${Backup.NAME}) fetched this"
    private val RATE_LIMIT_BACKOFF_S = listOf(20L, 60L)

    fun init(context: Context) {
        app = context.applicationContext
        // Not in the phone's backup: another phone has no use for a half-done queue.
        file = AtomicFile(File(context.noBackupFilesDir, "queue.json"))
        waiting = runCatching { parse(String(file.readFully())) }.getOrDefault(emptyList())
        scope.launch {
            _jobs.map { jobs -> jobs.filterNot { it.status.finished }.map { it.id } }.distinctUntilChanged().collect { save() }
        }
    }

    // ------------------------------------------- when Android closes the app

    private lateinit var file: AtomicFile
    /** What the app was closed on, until [resume]. */
    @Volatile private var waiting: List<DownloadJob> = emptyList()

    /** Carries on with what was unfinished when the app was closed. Only with the app on screen: Android refuses the service otherwise. */
    fun resume() {
        val back = waiting.ifEmpty { return }
        waiting = emptyList()
        _jobs.update { back + it }
        back.filter { it.needsReading }.forEach { scope.launch { read(it) } }
        kick()
    }

    private fun save() {
        val text = format(waiting + _jobs.value)
        var out: java.io.FileOutputStream? = null
        try {
            out = file.startWrite()
            out.write(text.toByteArray())
            file.finishWrite(out)
        } catch (e: IOException) {
            Log.w("Downloads", "Could not save the queue", e)
            file.failWrite(out)
        }
    }

    internal fun format(jobs: List<DownloadJob>): String = JSONArray(jobs.filterNot { it.status.finished || it.automatic }.map { j ->
        val s = j.settings
        JSONObject().put("url", j.url).put("title", j.title).put("playlistTitle", j.playlistTitle).put("thumbnail", j.thumbnail)
            .put("needsReading", j.needsReading).put("clip", j.clip?.let { JSONArray(listOf(it.start, it.end)) })
            .put("audioOnly", s.audioOnly).put("quality", s.quality).put("audioFormat", s.audioFormat)
            .put("audioQuality", s.audioQuality).put("subtitles", s.subtitles).put("subtitleLangs", s.subtitleLangs)
            .put("playlistLimit", s.playlistLimit).put("playlistFolders", s.playlistFolders)
            .put("skipExisting", s.skipExisting).put("spotifySource", s.spotifySource).put("albumArt", s.albumArt)
    }).toString()

    internal fun parse(text: String): List<DownloadJob> = JSONArray(text).objects().map { o ->
        val reading = o.getBoolean("needsReading")
        DownloadJob(
            ids.getAndIncrement(), o.getString("url"),
            SettingsStore.current.copy(
                audioOnly = o.getBoolean("audioOnly"), quality = o.getString("quality"), audioFormat = o.getString("audioFormat"),
                audioQuality = o.getString("audioQuality"), subtitles = o.getBoolean("subtitles"),
                subtitleLangs = o.getString("subtitleLangs"), playlistLimit = o.getInt("playlistLimit"),
                playlistFolders = o.getBoolean("playlistFolders"), skipExisting = o.getBoolean("skipExisting"),
                spotifySource = o.getString("spotifySource"), albumArt = o.getBoolean("albumArt"),
            ),
            title = o.getString("title"), playlistTitle = o.getString("playlistTitle"), thumbnail = o.getString("thumbnail"),
            needsReading = reading, status = if (reading) JobStatus.Reading else JobStatus.Queued,
            clip = o.optJSONArray("clip")?.let { Clip(it.getInt(0), it.getInt(1)) },
        )
    }

    val busy: Boolean get() = _jobs.value.any { !it.status.finished }

    // ------------------------------------------------------------- adding work

    /** Queue every link found in [text]. Returns how many were found. [clip] is for a single video. */
    fun addLinks(text: String, settings: Settings, clip: Clip? = null): Int {
        val links = Ytdlp.extractLinks(text)
        for (link in links) {
            val reading = Spotify.looksLike(link) || (settings.playlists && Ytdlp.looksLikePlaylist(link))
            val job = DownloadJob(
                ids.getAndIncrement(), link, settings,
                needsReading = reading,
                status = if (reading) JobStatus.Reading else JobStatus.Queued,
                clip = clip.takeIf { links.size == 1 && !reading },
            )
            _jobs.update { it + job }
            if (reading) scope.launch { read(job) }
        }
        if (links.isNotEmpty()) kick()
        return links.size
    }

    /** [playlistTitle] files them in that playlist's folder, when Settings keeps playlists apart. Returns the jobs' ids. */
    fun addSearchResults(
        results: List<SearchResult>, settings: Settings, playlistTitle: String = "", clip: Clip? = null, automatic: Boolean = false,
    ): List<Long> {
        val jobs = results.map {
            DownloadJob(ids.getAndIncrement(), it.url, settings, title = it.title, thumbnail = it.thumbnail,
                playlistTitle = playlistTitle, clip = clip, automatic = automatic)
        }
        _jobs.update { it + jobs }
        if (jobs.isNotEmpty()) kick()
        return jobs.map { it.id }
    }

    private fun kick() {
        DownloadService.start(app)
        pump()
    }

    /** Turn a Spotify link or a playlist/channel into one job per video. */
    private suspend fun read(job: DownloadJob) {
        try {
            Engine.await()
            val replacements = if (Spotify.looksLike(job.url)) {
                val source = job.settings.spotifySource
                val (name, tracks) = Spotify.tracks(job.url, job.settings.playlistLimit)
                tracks.map {
                    DownloadJob(
                        ids.getAndIncrement(), it.searchUrl(source), job.settings,
                        title = it.label, thumbnail = it.artwork,
                        playlistTitle = if (tracks.size > 1) name else "",
                    )
                }
            } else {
                expandPlaylist(job)
            }
            if (job.id in cancelled) return
            _jobs.update { list -> list.flatMap { if (it.id == job.id) replacements else listOf(it) } }
        } catch (e: Exception) {
            if (job.id in cancelled) return
            val message = when (e) {
                is YoutubeDLException -> Ytdlp.cleanError(e.message.orEmpty())
                else -> e.message ?: e.toString()
            }
            update(job.id) { it.copy(status = JobStatus.Failed, error = message) }
        }
        pump()
    }

    private fun expandPlaylist(job: DownloadJob): List<DownloadJob> {
        val listing = Playlists.read(job.url, job.settings.playlistLimit)
        if (!listing.isPlaylist) {
            // Not a playlist after all: a plain video with a list-looking URL.
            return listOf(job.copy(status = JobStatus.Queued, needsReading = false,
                title = listing.title, thumbnail = bestThumbnail(listing.root)))
        }
        val found = listing.entries
        if (found.isEmpty()) {
            return listOf(job.copy(status = JobStatus.Failed, needsReading = true, error = "That playlist is empty."))
        }
        if (found.size == 1) {
            val only = found.single()
            return listOf(job.copy(url = entryUrl(only), status = JobStatus.Queued, needsReading = false,
                title = only.str("title"), thumbnail = bestThumbnail(only)))
        }
        return found.map {
            DownloadJob(
                ids.getAndIncrement(), entryUrl(it), job.settings,
                title = it.str("title"), thumbnail = bestThumbnail(it), playlistTitle = listing.title,
            )
        }
    }

    // --------------------------------------------------------------- the queue

    private fun pump(): Unit = synchronized(lock) {
        val limit = SettingsStore.current.workers.coerceIn(1, 5)
        while (running.size < limit) {
            val next = _jobs.value.firstOrNull { it.status == JobStatus.Queued && !running.containsKey(it.id) } ?: break
            // Cancelled at this very moment, it stays cancelled.
            update(next.id) { if (it.status == JobStatus.Queued) it.copy(status = JobStatus.Starting, error = "", progress = 0f) else it }
            val worker = scope.launch(start = CoroutineStart.LAZY) { run(next.id) }
            running[next.id] = worker
            worker.invokeOnCompletion {
                running.remove(next.id)
                lastProgress.remove(next.id)
                pump()
            }
            worker.start()
        }
    }

    private suspend fun run(id: Long) {
        val listed = job(id) ?: return
        // A song found by its name is saved from YouTube Music's recording, not from its official video.
        val job = listed.copy(url = Streams.watchUrl(listed.url))
        val workDir = File(app.cacheDir, "work/$id").apply { deleteRecursively(); mkdirs() }
        var withSubs = job.settings.subtitles && !job.settings.audioOnly
        var withArt = job.settings.audioOnly && job.settings.albumArt && job.settings.audioFormat in Ytdlp.ART_FORMATS
        // aria2 fetches each file over many connections; a site that refuses them gets yt-dlp's own downloader.
        // A clip is cut by FFmpeg while it downloads, which neither aria2 nor NewPipe can do.
        var withAria2 = Engine.aria2Ready && job.clip == null
        var rateLimitHits = 0
        var retriedAfterUpdate = false
        var note = ""
        try {
            // YouTube without subtitles goes to NewPipe first: yt-dlp spends many seconds
            // starting Python and reading the page before the first byte arrives.
            if (!withSubs && job.clip == null && Backup.handles(job.url)) {
                Engine.await()      // it unpacks FFmpeg too
                runBackup(job, workDir, "", first = true) ?: return
                if (id in cancelled) return
                workDir.listFiles()?.forEach { it.deleteRecursively() }
                update(id) { it.copy(status = JobStatus.Starting, progress = 0f, speed = "") }
            }
            Engine.await()
            while (true) {
                if (id in cancelled) return
                val request = buildRequest(job, workDir, withSubs, withArt, withAria2)
                try {
                    val response = Engine.usingYtdlp {
                        YoutubeDL.getInstance().execute(request, id.toString()) { progress, eta, line ->
                            onProgress(id, progress, eta, line)
                        }
                    }
                    finish(job, workDir, response.out, note, withArt)
                    return
                } catch (e: YoutubeDL.CanceledException) {
                    setStatus(id, JobStatus.Cancelled)
                    return
                } catch (e: YoutubeDLException) {
                    if (id in cancelled) return
                    val message = Ytdlp.cleanError(e.message.orEmpty())
                    when {
                        // A missing caption track must never sink a download.
                        withSubs && Ytdlp.SUBTITLE_TROUBLE.containsMatchIn(message) -> {
                            withSubs = false
                            note = NOTE_NO_SUBTITLES
                            workDir.listFiles()?.forEach { it.deleteRecursively() }
                        }
                        // Nor may a cover that will not embed.
                        withArt && Ytdlp.ART_TROUBLE.containsMatchIn(message) -> {
                            withArt = false
                            note = NOTE_NO_ART
                            workDir.listFiles()?.forEach { it.deleteRecursively() }
                        }
                        withAria2 && ARIA2_TROUBLE.containsMatchIn(message) -> {
                            withAria2 = false
                            workDir.listFiles()?.forEach { it.deleteRecursively() }
                        }
                        Ytdlp.RATE_LIMITED.containsMatchIn(message) && rateLimitHits < RATE_LIMIT_BACKOFF_S.size -> {
                            val wait = RATE_LIMIT_BACKOFF_S[rateLimitHits++]
                            setStatus(id, JobStatus.Waiting)
                            delay(wait * 1000)
                            setStatus(id, JobStatus.Starting)
                        }
                        else -> {
                            // yt-dlp gave up. A newer yt-dlp may already be out, so look for one
                            // in the background while the backup engine has a go.
                            val updating = if (Ytdlp.RATE_LIMITED.containsMatchIn(message)) null
                                           else Engine.updateAfterFailure(app)
                            workDir.listFiles()?.forEach { it.deleteRecursively() }
                            val backupError = runBackup(job, workDir, message) ?: return
                            if (id in cancelled) return
                            if (!retriedAfterUpdate && updating != null && updating.await()) {
                                retriedAfterUpdate = true
                                workDir.listFiles()?.forEach { it.deleteRecursively() }
                                update(id) { it.copy(status = JobStatus.Starting, progress = 0f, note = "") }
                            } else {
                                update(id) { it.copy(status = JobStatus.Failed, error = backupError) }
                                return
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            setStatus(id, JobStatus.Cancelled)
            throw e
        } catch (e: Exception) {
            update(id) { it.copy(status = JobStatus.Failed, error = e.message ?: e.toString()) }
        } finally {
            workDir.deleteRecursively()
        }
    }

    /**
     * Try the job with NewPipe, either [first] or after yt-dlp failed. Returns null
     * when it finished the job (or was cancelled), else the message to show:
     * yt-dlp's, with the backup's reason added.
     */
    private fun runBackup(job: DownloadJob, workDir: File, ytdlpError: String, first: Boolean = false): String? {
        if (job.clip != null || !Backup.handles(job.url)) return ytdlpError
        setStatus(job.id, JobStatus.Starting)
        val s = job.settings
        val archive = archiveFile(s)
        return try {
            val result = Backup.download(
                app, job.url, s, workDir,
                alreadyHave = { videoId ->
                    s.skipExisting && archive.isFile && archive.useLines { lines -> lines.any { it.trim() == "youtube $videoId" } }
                },
                onTitle = { title, thumb ->
                    update(job.id) { it.copy(title = it.title.ifBlank { title }, thumbnail = it.thumbnail.ifBlank { thumb }) }
                },
                progress = { fraction, speed ->
                    update(job.id) { j ->
                        if (j.status.finished || job.id in cancelled) j
                        else if (fraction >= 1f) j.copy(status = JobStatus.Processing, progress = 1f, speed = "", etaSeconds = -1)
                        else j.copy(status = JobStatus.Downloading, progress = if (fraction >= 0) fraction else j.progress,
                                    speed = speed, etaSeconds = -1)
                    }
                },
                isCancelled = { job.id in cancelled },
                strict = first,
            )
            when {
                job.id in cancelled -> null
                result.skipped -> { update(job.id) { it.copy(status = JobStatus.Skipped, progress = 1f) }; null }
                else -> {
                    if (s.skipExisting) File(workDir, ARCHIVE_COPY).writeText("youtube ${result.videoId}\n")
                    finish(job, workDir, "", if (first) "" else NOTE_BACKUP, false)
                    null
                }
            }
        } catch (e: Backup.Cancelled) {
            null
        } catch (e: Exception) {
            if (first) Log.w("Downloads", "NewPipe could not fetch ${job.url}, trying yt-dlp: ${e.message}")
            if (job.id in cancelled) null
            else "$ytdlpError  (backup downloader: ${e.message ?: e.javaClass.simpleName})"
        }
    }

    private fun buildRequest(job: DownloadJob, workDir: File, withSubs: Boolean, withArt: Boolean, withAria2: Boolean): YoutubeDLRequest {
        val s = job.settings
        val request = YoutubeDLRequest(job.url)
        val part = job.clip?.let { " (${it.fileLabel})" }.orEmpty()
        // A post holding several clips numbers them so they do not overwrite each other.
        request.addOption("-o", File(workDir, "%(title).150B%(playlist_index& - {}|)s$part.%(ext)s").absolutePath)
        job.clip?.let {
            request.addOption("--download-sections", "*${it.start}-${it.end}")
            request.addOption("--force-keyframes-at-cuts")      // cut at the second asked for, not at the nearest keyframe
        }
        request.addOption("--no-playlist")
        request.addOption("--windows-filenames")
        request.addOption("--no-mtime")
        request.addOption("--retries", 5)
        request.addOption("--fragment-retries", 5)
        // HLS and DASH sites send many small pieces: fetch several at once.
        request.addOption("--concurrent-fragments", 4)
        // Spacing requests keeps a long batch from being throttled. A single link
        // does not need it: YouTube alone makes several requests per video, so the
        // pause added seconds before every download started.
        if (job.playlistTitle.isNotEmpty()) request.addOption("--sleep-requests", "0.75")
        request.addOption("--embed-metadata")
        if (withAria2) {
            // yt-dlp asks aria2 for 16 connections per file.
            request.addOption("--downloader", "libaria2c.so")
        }
        if (s.audioOnly) {
            request.addOption("-f", Ytdlp.audioFormatFor(s.audioFormat))
            request.addOption("-x")
            request.addOption("--audio-format", s.audioFormat)
            if (s.audioFormat !in Ytdlp.LOSSLESS_AUDIO) request.addOption("--audio-quality", "${s.audioQuality}K")
            if (withArt) {
                // The video's thumbnail as the song's cover, cut to a square from the
                // middle: YouTube Music centres the album art in a 16:9 frame.
                request.addOption("--embed-thumbnail")
                request.addOption("--convert-thumbnails", "jpg")
                request.addOption("--postprocessor-args", Ytdlp.SQUARE_COVER)
                request.addCommands(listOf("--print-to-file", "after_move:%(artist,creator,uploader)s\t%(track,title)s\t%(duration)s",
                    File(workDir, META_FILE).absolutePath))
            }
        } else {
            // Always H.264 in MP4: streams are only merged, never re-encoded.
            request.addOption("-f", Ytdlp.formatFor(s.quality))
            request.addOption("--merge-output-format", "mp4")
            if (withSubs) {
                request.addOption("--write-subs")
                request.addOption("--write-auto-subs")
                request.addOption("--sub-langs", s.subtitleLangs.split(Regex("[,;\\s]+")).filter { it.isNotEmpty() }
                    .joinToString(",").ifEmpty { "en" })
                request.addOption("--embed-subs")
            }
        }
        if (s.skipExisting && job.clip == null) {
            val copy = File(workDir, ARCHIVE_COPY)
            archiveFile(s).let { if (it.isFile) it.copyTo(copy, overwrite = true) else copy.delete() }
            request.addOption("--download-archive", copy.absolutePath)
        }
        return request
    }

    /** One history per output kind, so a video already saved can still be fetched as MP3. */
    private fun archiveFile(s: Settings) =
        File(app.filesDir, if (s.audioOnly) "archive-audio-${s.audioFormat}.txt" else "archive-video.txt")

    /** Adds what [copy] has and [archive] does not. */
    internal fun keepArchive(copy: File, archive: File) {
        if (!copy.isFile) return
        val known = if (archive.isFile) archive.readLines().toSet() else emptySet()
        val new = copy.readLines().filter { it.isNotBlank() && it !in known }
        if (new.isNotEmpty()) archive.appendText(new.joinToString("\n", postfix = "\n"))
    }

    fun clearHistory() {
        app.filesDir.listFiles { f -> f.name.startsWith("archive-") }?.forEach { it.delete() }
    }

    private fun onProgress(id: Long, progress: Float, eta: Long, line: String) {
        val processing = PROCESSING.any { line.startsWith(it) }
        val destination = DESTINATION.find(line)?.groupValues?.get(1)
        val now = SystemClock.elapsedRealtime()
        if (!processing && destination == null && now - (lastProgress[id] ?: 0L) < 200) return
        lastProgress[id] = now
        update(id) { j ->
            when {
                j.status.finished || id in cancelled -> j
                processing -> j.copy(status = JobStatus.Processing, speed = "", etaSeconds = -1)
                else -> j.copy(
                    status = JobStatus.Downloading,
                    progress = if (progress >= 0) progress / 100f else j.progress,
                    etaSeconds = eta,
                    speed = SPEED.find(line)?.groupValues?.let { it[1].ifEmpty { it[2] + "/s" } } ?: j.speed,
                    title = j.title.ifBlank { destination?.let(::titleFromPath).orEmpty() },
                )
            }
        }
    }

    private fun titleFromPath(path: String) =
        File(path).nameWithoutExtension.replace(Regex("\\.f\\d+$"), "")

    private fun finish(job: DownloadJob, workDir: File, output: String, note: String, withArt: Boolean) {
        if (job.id in cancelled) return
        val files = workDir.walkTopDown().filter {
            it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") && ".temp." !in it.name &&
                it.name != META_FILE && it.name != ARCHIVE_COPY
        }.sortedBy { it.name }.toList()
        if (withArt && files.size == 1) realCover(job, files.single(), File(workDir, META_FILE))
        if (job.id in cancelled) return     // cancelled while the cover went in
        if (files.isEmpty()) {
            if ("already been recorded in the archive" in output) {
                update(job.id) { it.copy(status = JobStatus.Skipped, progress = 1f) }
            } else {
                update(job.id) { it.copy(status = JobStatus.Failed, error = "yt-dlp finished without producing a file.") }
            }
            return
        }
        var failedToConvert = false
        val ready = if (job.settings.audioOnly) files else files.map { file ->
            toH264(job, file) ?: file.also { failedToConvert = true }
        }
        if (job.id in cancelled) return
        setStatus(job.id, JobStatus.Saving)
        val folder = job.playlistTitle.takeIf { job.settings.playlistFolders && it.isNotBlank() }
            ?.let(Ytdlp::safeFolderName)
        val saved = ready.map { file ->
            val tidy = File(file.parentFile, "${SongInfo.tidyTitle(file.nameWithoutExtension)}.${file.extension}")
            MediaSaver.save(app, if (!tidy.exists() && file.renameTo(tidy)) tidy else file, folder)
        }
        keepArchive(File(workDir, ARCHIVE_COPY), archiveFile(job.settings))
        update(job.id) {
            it.copy(
                status = JobStatus.Done, progress = 1f, files = saved, speed = "", etaSeconds = -1,
                note = listOf(note, if (failedToConvert) NOTE_NOT_H264 else "").filter(String::isNotEmpty).joinToString("\n"),
                title = it.title.ifBlank { files.first().nameWithoutExtension },
            )
        }
    }

    /** [file], converted when the site only had another codec; null when that failed. */
    private fun toH264(job: DownloadJob, file: File): File? {
        if (file.extension.lowercase() !in VIDEO_EXTENSIONS) return file
        if (Ffmpeg.videoCodec(app, file) in setOf("", "h264")) return file
        setStatus(job.id, JobStatus.Processing)
        val out = File(file.parentFile, "${file.nameWithoutExtension}.converting.mp4")
        val target = File(file.parentFile, "${file.nameWithoutExtension}.mp4")
        return try {
            Ffmpeg.run(app, listOf("-i", file.path, "-map", "0:v:0", "-map", "0:a?", "-map", "0:s?",
                "-vf", "pad=ceil(iw/2)*2:ceil(ih/2)*2",     // H.264 needs an even width and height
                "-c:v", "libx264", "-preset", "veryfast", "-crf", "20", "-pix_fmt", "yuv420p",
                "-c:a", if (file.extension.lowercase() in setOf("mp4", "m4v", "mov")) "copy" else "aac",
                "-c:s", "mov_text", "-movflags", "+faststart", out.path)) { job.id in cancelled }
            if (target != file && target.exists()) out else { check(out.renameTo(target)); target }
        } catch (_: Exception) {
            out.delete()
            null
        }
    }

    /**
     * Swaps the cover yt-dlp embedded (a video frame) for the real album cover
     * when one is found. Any failure keeps the song as it is.
     */
    private fun realCover(job: DownloadJob, song: File, meta: File) {
        // Ogg (opus) takes its cover another way; yt-dlp's stays there.
        if (song.extension !in setOf("mp3", "m4a", "flac") || !meta.isFile) return
        val (artist, title, duration) = (meta.readLines().firstOrNull().orEmpty().split('\t') + listOf("", "", ""))
        val url = runCatching { SongInfo.cover(artist, title, duration.toDoubleOrNull().takeIf { job.clip == null }) }.getOrNull() ?: return
        val cover = File(song.parentFile, "vbd-cover.jpg")
        val out = File(song.parentFile, "vbd-cover-out.${song.extension}")
        try {
            SongInfo.download(url, cover)
            Ffmpeg.run(app, listOf("-i", song.path, "-i", cover.path, "-map", "0:a", "-map", "1:v", "-c", "copy",
                "-disposition:v", "attached_pic") + (if (song.extension == "mp3") listOf("-id3v2_version", "3") else emptyList()) +
                out.path) { job.id in cancelled }
            // rename(2) replaces the old file in one step, so the song is never missing.
            if (out.length() > 0) out.renameTo(song)
        } catch (_: Exception) {
        } finally {
            cover.delete()
            out.delete()
        }
    }

    // ------------------------------------------------------------ card actions

    fun cancel(id: Long) {
        val job = job(id) ?: return
        if (job.status.finished) return
        cancelled += id
        setStatus(id, JobStatus.Cancelled)
        YoutubeDL.getInstance().destroyProcessById(id.toString())
        running[id]?.cancel()
    }

    /** Cancels everything unfinished and returns their ids, so the caller can offer Undo. */
    fun cancelAll(): List<Long> {
        val ids = _jobs.value.filter { !it.status.finished }.map { it.id }
        ids.forEach(::cancel)
        return ids
    }

    /** Undo for [cancelAll]: queue those jobs again. */
    fun uncancel(ids: List<Long>) = ids.forEach(::retry)

    fun retry(id: Long) {
        val job = job(id) ?: return
        if (!job.status.finished || job.status == JobStatus.Done) return
        // A cancelled job's process may still be winding down; let it finish
        // first so its last status update cannot land on the fresh attempt.
        val worker = running[id]
        if (worker != null) worker.invokeOnCompletion { scope.launch { retryNow(id) } }
        else retryNow(id)
    }

    private fun retryNow(id: Long) {
        val job = job(id) ?: return
        cancelled -= id
        val fresh = job.copy(
            status = if (job.needsReading) JobStatus.Reading else JobStatus.Queued,
            error = "", note = "", progress = 0f, speed = "", etaSeconds = -1,
        )
        update(id) { fresh }
        if (fresh.needsReading) scope.launch { read(fresh) }
        kick()
    }

    fun retryFailed() = _jobs.value.filter { it.status == JobStatus.Failed || it.status == JobStatus.Cancelled }
        .forEach { retry(it.id) }

    /** Takes a finished card off the list and returns it for Undo. */
    fun remove(id: Long): List<DownloadJob> {
        val gone = _jobs.value.filter { it.id == id && it.status.finished }
        _jobs.update { list -> list.filterNot { j -> gone.any { it.id == j.id } } }
        return gone
    }

    /** Takes every finished card off the list and returns them for Undo. */
    fun clearFinished(): List<DownloadJob> {
        val gone = _jobs.value.filter { it.status.finished }
        _jobs.update { list -> list.filterNot { it.status.finished } }
        return gone
    }

    /** Undo for [remove] and [clearFinished]. */
    fun restore(jobs: List<DownloadJob>) = _jobs.update { list ->
        (list + jobs.filter { j -> list.none { it.id == j.id } }).sortedBy { it.id }
    }

    // ---------------------------------------------------------------- helpers

    private fun job(id: Long) = _jobs.value.firstOrNull { it.id == id }

    private fun update(id: Long, change: (DownloadJob) -> DownloadJob): Unit =
        _jobs.update { list -> list.map { if (it.id == id) change(it) else it } }

    /** Cancelled is final: a late status from a dying process must not overwrite it. */
    private fun setStatus(id: Long, status: JobStatus): Unit = update(id) {
        if (it.status == JobStatus.Cancelled && status != JobStatus.Cancelled) it else it.copy(status = status)
    }
}
