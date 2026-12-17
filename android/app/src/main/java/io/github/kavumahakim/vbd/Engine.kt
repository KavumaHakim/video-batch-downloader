package io.github.kavumahakim.vbd

import android.content.Context
import com.yausername.aria2c.Aria2c
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.locks.ReentrantReadWriteLock
import kotlin.concurrent.read
import kotlin.concurrent.thread
import kotlin.concurrent.write

/**
 * Unpacks the bundled Python, yt-dlp and FFmpeg on first launch, and keeps
 * yt-dlp current: sites change often, and an old yt-dlp is the usual reason
 * downloads start failing.
 */
object Engine {
    @Volatile private var ready = CompletableDeferred<Unit>()
    private val _status = MutableStateFlow("Starting yt-dlp…")
    private val _version = MutableStateFlow("")
    private val _failed = MutableStateFlow(false)
    /** True once aria2 is unpacked, so downloads can use many connections per file. */
    @Volatile var aria2Ready = false
        private set

    /** A line for the UI while the engine is busy or broken; "" when all is well. */
    val status: StateFlow<String> = _status.asStateFlow()
    val version: StateFlow<String> = _version.asStateFlow()
    /** True when starting failed; the UI then offers [retry] instead of a spinner. */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    private const val UPDATE_EVERY_MS = 24L * 60 * 60 * 1000
    /** After a failed download, a fix may be out already: ask again this soon. */
    private const val RECHECK_AFTER_FAILURE_MS = 60L * 60 * 1000

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Downloads run yt-dlp under the read lock; an update holds the write lock,
    // so yt-dlp is never replaced while a download is using it. Fair, so a
    // waiting update is not starved by a steady stream of new downloads.
    private val lock = ReentrantReadWriteLock(true)
    @Volatile private var failureUpdate: Deferred<Boolean>? = null

    /** Run [block] (a blocking yt-dlp call) where an update cannot swap yt-dlp out. */
    fun <T> usingYtdlp(block: () -> T): T = lock.read(block)

    /**
     * Run [block] (an update) once nothing is using yt-dlp. Waiting in the
     * lock's queue instead would hold up every new search and song behind
     * downloads that may take minutes; this waits on the side, then takes
     * the gap.
     */
    private fun <T> whenIdle(block: () -> T): T {
        while (true) {
            if (lock.writeLock().tryLock()) {
                try { return block() } finally { lock.writeLock().unlock() }
            }
            Thread.sleep(2_000)
        }
    }

    /**
     * yt-dlp just failed on a link: look for a newer one, at most once an hour.
     * Several failing downloads share one check. Completes with true when a
     * newer yt-dlp was installed, so the failed download is worth another go.
     * Must not be awaited while holding [usingYtdlp].
     */
    @Synchronized
    fun updateAfterFailure(context: Context): Deferred<Boolean> {
        failureUpdate?.let { if (it.isActive) return it }
        val app = context.applicationContext
        val prefs = app.getSharedPreferences("engine", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!SettingsStore.current.autoUpdate || !ready.isCompleted ||
            now - prefs.getLong("lastUpdateCheck", 0) < RECHECK_AFTER_FAILURE_MS
        ) return CompletableDeferred(false)
        prefs.edit().putLong("lastUpdateCheck", now).apply()
        return scope.async {
            val updated = whenIdle {
                runCatching {
                    YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE) ==
                        YoutubeDL.UpdateStatus.DONE
                }.getOrDefault(false)
            }
            if (updated) _version.value = runCatching { YoutubeDL.getInstance().version(app).orEmpty() }
                .getOrDefault(_version.value)
            updated
        }.also { failureUpdate = it }
    }

    fun start(context: Context) {
        val app = context.applicationContext
        val deferred = ready
        _failed.value = false
        _status.value = "Starting yt-dlp…"
        thread(name = "engine-init") {
            try {
                YoutubeDL.getInstance().init(app)
                FFmpeg.getInstance().init(app)
                // Without aria2, downloads still work over yt-dlp's single connection.
                aria2Ready = runCatching { Aria2c.getInstance().init(app) }.isSuccess
                if (SettingsStore.current.autoUpdate) autoUpdate(app)
                _status.value = ""
                deferred.complete(Unit)
                // Asking yt-dlp its version starts Python, which takes seconds on a
                // phone: do it after the engine is open for work, not before.
                _version.value = runCatching { usingYtdlp { YoutubeDL.getInstance().version(app).orEmpty() } }
                    .getOrDefault("")
            } catch (e: Throwable) {
                _status.value = "Could not start yt-dlp: ${e.message}"
                _failed.value = true
                deferred.completeExceptionally(e)
            }
        }
    }

    suspend fun await() = ready.await()

    /** Try starting again after a failure (often a full disk on first launch). */
    fun retry(context: Context) {
        if (!_failed.value) return
        ready = CompletableDeferred()
        start(context)
    }

    /** Checks at most once a day; no network just means trying again next launch. */
    private fun autoUpdate(app: Context) {
        val prefs = app.getSharedPreferences("engine", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("lastUpdateCheck", 0) < UPDATE_EVERY_MS) return
        _status.value = "Checking for a newer yt-dlp…"
        try {
            YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE)
            prefs.edit().putLong("lastUpdateCheck", now).apply()
        } catch (_: Exception) {
        }
    }

    /** Settings → Update now. Blocking; returns a message for the user. */
    fun updateNow(context: Context): String {
        val app = context.applicationContext
        return try {
            val result = lock.write { YoutubeDL.getInstance().updateYoutubeDL(app, YoutubeDL.UpdateChannel._STABLE) }
            _version.value = YoutubeDL.getInstance().version(app).orEmpty()
            app.getSharedPreferences("engine", Context.MODE_PRIVATE).edit()
                .putLong("lastUpdateCheck", System.currentTimeMillis()).apply()
            if (result == YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE) "yt-dlp is already up to date."
            else "Updated yt-dlp to ${_version.value}."
        } catch (e: Exception) {
            "Update failed: ${e.message}"
        }
    }
}
