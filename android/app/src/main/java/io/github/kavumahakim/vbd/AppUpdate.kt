package io.github.kavumahakim.vbd

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Finds new releases of the app on GitHub, downloads the APK for this
 * phone's CPU, checks it against the SHA-256 GitHub records for it, and hands
 * it to Android's package installer, which asks the user to confirm.
 *
 * Android only installs an update signed with the same key as the app, so a
 * tampered APK is refused there as well.
 */
object AppUpdate {
    /** Set on the intent that opens the app from the update notification. */
    const val EXTRA_SHOW_UPDATE = "showUpdate"
    private const val REPO = "KavumaHakim/video-batch-downloader"
    private const val API_LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    private const val CHECK_EVERY_MS = 12L * 60 * 60 * 1000
    private const val JOB_ID = 1
    private const val CHANNEL = "updates"
    private const val NOTIFICATION_ID = 3       // 1 and 2 are DownloadService's
    private const val ACTION_RESULT = "io.github.kavumahakim.vbd.INSTALL_RESULT"

    data class Release(
        val version: String,
        val title: String,
        val notes: String,
        val page: String,
        val apkUrl: String,
        val apkSize: Long,
        val sha256: String,
    )

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val progress: Float) : State
        data class Installing(val release: Release) : State
        /** Android needs "Install unknown apps" allowed for this app first. */
        data class NeedsPermission(val release: Release) : State
        data class Failed(val message: String, val release: Release? = null) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()
    private var work: Job? = null

    /** Called when the app comes on screen: checks at most twice a day, and stays quiet unless there is news. */
    fun checkOnOpen(context: Context) {
        val prefs = prefs(context)
        if (!SettingsStore.current.checkAppUpdates) return
        if (System.currentTimeMillis() - prefs.getLong("lastCheck", 0) < CHECK_EVERY_MS) return
        check(context, manual = false)
    }

    /** Settings → Check for updates. */
    fun check(context: Context, manual: Boolean) {
        if (work?.isActive == true) return
        val app = context.applicationContext
        if (manual) _state.value = State.Checking
        work = scope.launch {
            val result = runCatching { latest() }
            val release = result.getOrElse {
                _state.value = if (manual) State.Failed("Could not reach GitHub: ${it.message}") else State.Idle
                return@launch
            }
            // Only a check that worked counts: one made offline is tried again next time.
            prefs(app).edit().putLong("lastCheck", System.currentTimeMillis()).apply()
            _state.value = when {
                release == null -> if (manual) State.UpToDate else State.Idle
                !manual && prefs(app).getString("skipped", "") == release.version -> State.Idle
                else -> State.Available(release)
            }
        }
    }

    // ------------------------------------------------- while the app is closed

    /** Has Android run [CheckJob] twice a day when online, also after a restart. */
    fun schedule(context: Context) {
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (jobs.allPendingJobs.any { it.id == JOB_ID }) return     // scheduling again would restart its clock
        jobs.schedule(
            JobInfo.Builder(JOB_ID, ComponentName(context, CheckJob::class.java))
                .setPeriodic(CHECK_EVERY_MS)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .build()
        )
    }

    /** Looks for a new release in the background and says so in a notification. */
    class CheckJob : JobService() {
        private var check: Job? = null

        override fun onStartJob(params: JobParameters): Boolean {
            if (!SettingsStore.current.checkAppUpdates) return false
            check = scope.launch {
                runCatching { latest() }.getOrNull()?.let { announce(applicationContext, it) }
                jobFinished(params, false)
            }
            return true
        }

        override fun onStopJob(params: JobParameters): Boolean {
            check?.cancel()
            return true
        }
    }

    /** A notification for [release], once per version and never for a skipped one. */
    internal fun announce(context: Context, release: Release) {
        val prefs = prefs(context)
        if (release.version in listOf(prefs.getString("skipped", ""), prefs.getString("announced", ""))) return
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, "App updates", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = Intent(context, MainActivity::class.java).putExtra(EXTRA_SHOW_UPDATE, true)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Version ${release.version} is available")
            .setContentText("Tap to see what's new and update.")
            .setAutoCancel(true)
            .setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, open,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .build())
        prefs.edit().putString("announced", release.version).apply()
    }

    fun skip(context: Context, release: Release) {
        prefs(context).edit().putString("skipped", release.version).apply()
        _state.value = State.Idle
    }

    fun dismiss() {
        if (_state.value !is State.Downloading && _state.value !is State.Installing) _state.value = State.Idle
    }

    /** Download and install [release]. */
    fun install(context: Context, release: Release) {
        if (work?.isActive == true) return
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !app.packageManager.canRequestPackageInstalls()) {
            _state.value = State.NeedsPermission(release)
            return
        }
        work = scope.launch {
            try {
                val apk = download(app, release)
                _state.value = State.Installing(release)
                commit(app, apk)
            } catch (e: Exception) {
                _state.value = State.Failed(e.message ?: e.toString(), release)
            }
        }
    }

    /** Opens the system screen where "Install unknown apps" is allowed for this app. */
    fun permissionIntent(context: Context): Intent =
        Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    // ----------------------------------------------------------------- GitHub

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("app_update", Context.MODE_PRIVATE)

    /** The newest release if it is newer than this app and has an APK for this phone. */
    private fun latest(): Release? {
        val connection = (URL(API_LATEST).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 20_000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "video-batch-downloader")
        }
        val json = try {
            if (connection.responseCode != 200) throw IOException("GitHub answered HTTP ${connection.responseCode}")
            JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        } finally {
            connection.disconnect()
        }
        if (json.optBoolean("draft") || json.optBoolean("prerelease")) return null
        val tag = json.str("tag_name")
        if (compare(tag, BuildConfig.VERSION_NAME) <= 0) return null
        val assets = json.optJSONArray("assets")?.objects().orEmpty()
        // The first CPU type this phone supports that the release has an APK for.
        val asset = Build.SUPPORTED_ABIS.firstNotNullOfOrNull { abi ->
            assets.firstOrNull { it.str("name").endsWith("-$abi.apk") }
        } ?: throw IOException("Release $tag has no APK for this phone (${Build.SUPPORTED_ABIS.joinToString()}).")
        val digest = asset.str("digest")
        return Release(
            version = tag.removePrefix("v").removePrefix("V"),
            title = json.str("name").ifBlank { tag },
            notes = json.str("body"),
            page = json.str("html_url"),
            apkUrl = asset.str("browser_download_url"),
            apkSize = asset.optLong("size"),
            sha256 = if (digest.startsWith("sha256:")) digest.removePrefix("sha256:").lowercase() else "",
        )
    }

    /** "v0.10.0" against "0.9.3", number by number. */
    fun compare(a: String, b: String): Int {
        fun parts(v: String) = v.trim().removePrefix("v").removePrefix("V").split('.')
            .map { part -> part.takeWhile { it.isDigit() } }.takeWhile { it.isNotEmpty() }.map { it.toInt() }
        val x = parts(a)
        val y = parts(b)
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d
        }
        return 0
    }

    private fun download(context: Context, release: Release): File {
        if (release.sha256.length != 64) {
            throw IOException("GitHub has no checksum for this APK, so it was not installed. " +
                "Download it from the release page instead.")
        }
        val folder = File(context.cacheDir, "update").apply { deleteRecursively(); mkdirs() }
        val apk = File(folder, "VideoBatchDownloader-${release.version}.apk")
        val sha = MessageDigest.getInstance("SHA-256")
        _state.value = State.Downloading(release, 0f)
        val connection = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20_000
            readTimeout = 60_000
            setRequestProperty("User-Agent", "video-batch-downloader")
        }
        try {
            if (connection.responseCode != 200) throw IOException("GitHub answered HTTP ${connection.responseCode}")
            val total = connection.contentLengthLong.takeIf { it > 0 } ?: release.apkSize
            var done = 0L
            var shown = -1
            connection.inputStream.use { input ->
                apk.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        sha.update(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt() else -1
                        if (percent != shown) {
                            shown = percent
                            _state.value = State.Downloading(release, if (total > 0) done.toFloat() / total else -1f)
                        }
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
        val actual = sha.digest().joinToString("") { "%02x".format(it) }
        if (actual != release.sha256) {
            apk.delete()
            throw IOException("The download did not match the checksum GitHub published, so it was discarded.")
        }
        return apk
    }

    // ---------------------------------------------------------- installing

    private fun commit(context: Context, apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val intent = Intent(context, InstallResult::class.java).setAction(ACTION_RESULT)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(context, sessionId, intent, flags).intentSender)
        }
    }

    /** The package installer reports here: ask the user to confirm, or say what went wrong. */
    class InstallResult : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            val release = (_state.value as? State.Installing)?.release
            when (status) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    } else {
                        intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    }
                    confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let(context::startActivity)
                }
                PackageInstaller.STATUS_SUCCESS -> _state.value = State.Idle   // the app restarts as the new version
                PackageInstaller.STATUS_FAILURE_ABORTED -> _state.value = State.Idle
                else -> {
                    val reason = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
                    _state.value = State.Failed(
                        if (status == PackageInstaller.STATUS_FAILURE_CONFLICT || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE)
                            "Android refused the update ($reason). It may be signed differently from the installed app."
                        else "Install failed: ${reason.ifEmpty { "status $status" }}",
                        release,
                    )
                }
            }
        }
    }
}
