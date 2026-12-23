package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.Animation
import androidx.compose.material.icons.rounded.FormatColorFill
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Autorenew
import androidx.compose.material.icons.rounded.DoneAll
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.FormatListNumbered
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LinearScale
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.text.format.Formatter
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.media3.common.util.UnstableApi
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import io.github.kavumahakim.vbd.MusicStore
import io.github.kavumahakim.vbd.AppUpdate
import io.github.kavumahakim.vbd.MediaCache
import io.github.kavumahakim.vbd.Streams
import io.github.kavumahakim.vbd.BuildConfig
import io.github.kavumahakim.vbd.Downloads
import io.github.kavumahakim.vbd.Engine
import io.github.kavumahakim.vbd.MediaSaver
import io.github.kavumahakim.vbd.PlayerConnection
import io.github.kavumahakim.vbd.Settings
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.Ytdlp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.Upload
import org.json.JSONException
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

private const val BACKUP_MAX = 20 * 1024 * 1024

/** At most [max] bytes; InputStream.readNBytes needs a newer Android. */
private fun InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buffer = ByteArray(64 * 1024)
    while (out.size() < max) {
        val n = read(buffer, 0, minOf(buffer.size, max - out.size()))
        if (n < 0) break
        out.write(buffer, 0, n)
    }
    return out.toByteArray()
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SettingsScreen(snackbar: SnackbarHostState, onBack: () -> Unit, onOpenGuide: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val s by SettingsStore.state.collectAsState()
    val version by Engine.version.collectAsState()
    val jobs by Downloads.jobs.collectAsState()
    var updating by remember { mutableStateOf(false) }
    val lookupMs by Streams.lastLookupMs.collectAsState()
    var cacheBytes by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { cacheBytes = withContext(Dispatchers.IO) { runCatching { MediaCache.sizeBytes(context) }.getOrDefault(0L) } }
    fun set(change: (Settings) -> Settings) = SettingsStore.update(change)
    fun say(text: String) { scope.launch { snackbar.showSnackbar(text) } }
    val fieldModifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 12.dp)

    ScreenScaffold(
        title = "Settings", snackbar = snackbar, modifier = modifier,
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
    ) { inner ->
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(top = inner.calculateTopPadding(), bottom = 24.dp),
        ) {
            SettingsGroup("Help") {
                SettingRow(Icons.AutoMirrored.Rounded.HelpOutline, "How to use the app",
                    "Short guides to downloading, playing and lyrics", onClick = onOpenGuide)
            }

            SettingsGroup("Appearance") {
                ChoiceRow(
                    Icons.Rounded.DarkMode, "Theme",
                    options = listOf("system" to "Follow the phone", "light" to "Light", "dark" to "Dark"),
                    value = s.themeMode,
                    onChange = { m -> set { it.copy(themeMode = m) } },
                )
                SettingRow(Icons.Rounded.Palette, "Colour",
                    if (wallpaperColorsAvailable) "Wallpaper follows your phone's colours" else null)
                AccentPicker(
                    s.accent, s.customHue, s.customSaturation,
                    onSelect = { a -> set { it.copy(accent = a) } },
                    onCustom = { h, sat -> set { it.copy(accent = "custom", customHue = h, customSaturation = sat) } },
                )
                SwitchRow(Icons.Rounded.FormatColorFill, "Tinted backgrounds",
                    "Backgrounds and cards take a hint of the colour",
                    s.tintedSurfaces) { v -> set { it.copy(tintedSurfaces = v) } }
                SwitchRow(Icons.Rounded.Contrast, "Pure black in dark mode", "Easier on OLED screens and the battery",
                    s.pureBlack) { v -> set { it.copy(pureBlack = v) } }
                ChoiceRow(
                    Icons.Rounded.Animation, "Screen transitions",
                    options = listOf("slide" to "Slide", "fade" to "Fade", "off" to "Off"),
                    value = s.transitions,
                    onChange = { t -> set { it.copy(transitions = t) } },
                )
            }

            SettingsGroup("Player") {
                SettingRow(Icons.Rounded.LinearScale, "Seek bar", "Also in the player's ⋮ menu")
                val playing by PlayerConnection.controller.collectAsState()
                SeekBarPicker(playing?.currentMediaItem?.mediaMetadata?.artworkUri?.toString().orEmpty(),
                    Modifier.padding(bottom = 12.dp))
            }

            SettingsGroup("Video") {
                ChoiceRow(
                    Icons.Rounded.HighQuality, "Quality",
                    options = Ytdlp.QUALITIES.map { it to it },
                    value = s.quality,
                    onChange = { q -> set { it.copy(quality = q) } },
                    hint = "H.264 MP4, plays everywhere",
                )
            }

            SettingsGroup("Audio") {
                ChoiceRow(
                    Icons.Rounded.AudioFile, "Format",
                    options = Ytdlp.AUDIO_FORMATS.map { it to it.uppercase() },
                    value = s.audioFormat,
                    onChange = { f -> set { it.copy(audioFormat = f) } },
                )
                ChoiceRow(
                    Icons.Rounded.GraphicEq, "Bitrate",
                    options = Ytdlp.AUDIO_QUALITIES.map { it to "$it kbps" },
                    value = s.audioQuality,
                    onChange = { q -> set { it.copy(audioQuality = q) } },
                    enabled = s.audioFormat !in Ytdlp.LOSSLESS_AUDIO,
                    hint = if (s.audioFormat in Ytdlp.LOSSLESS_AUDIO) "not used for lossless" else null,
                )
                SwitchRow(Icons.Rounded.Image, "Album art",
                    if (s.audioFormat in Ytdlp.ART_FORMATS) "Adds the cover to each song, cropped square"
                    else "WAV files cannot hold a cover",
                    s.albumArt) { v -> set { it.copy(albumArt = v) } }
            }

            SettingsGroup("Subtitles") {
                SwitchRow(Icons.Rounded.Subtitles, "Embed subtitles", "Skipped quietly when a video has none",
                    s.subtitles) { v -> set { it.copy(subtitles = v) } }
                if (s.subtitles) {
                    var langs by remember { mutableStateOf(s.subtitleLangs) }
                    OutlinedTextField(
                        value = langs,
                        onValueChange = { langs = it; set { st -> st.copy(subtitleLangs = it) } },
                        label = { Text("Languages, e.g. en, fr — or all") },
                        singleLine = true,
                        shape = RoundedCornerShape(16.dp),
                        modifier = fieldModifier,
                    )
                }
            }

            SettingsGroup("Playlists and channels") {
                SwitchRow(Icons.AutoMirrored.Rounded.PlaylistPlay, "One card per video",
                    "Off downloads a whole playlist as a single card",
                    s.playlists) { v -> set { it.copy(playlists = v) } }
                SwitchRow(Icons.Rounded.Folder, "A folder for each playlist", null,
                    s.playlistFolders) { v -> set { it.copy(playlistFolders = v) } }
                NumberRow(
                    Icons.Rounded.FormatListNumbered, "Videos per playlist",
                    value = s.playlistLimit,
                    zeroLabel = "All of them",
                    hint = "Leave empty to take every video",
                    onChange = { n -> set { it.copy(playlistLimit = n) } },
                )
            }

            SettingsGroup("Spotify") {
                ChoiceRow(
                    Icons.Rounded.LibraryMusic, "Find tracks on",
                    options = Ytdlp.SPOTIFY_SOURCES,
                    value = s.spotifySource,
                    onChange = { src -> set { it.copy(spotifySource = src) } },
                    hint = "Spotify's own audio is protected",
                )
            }

            SettingsGroup("Downloads") {
                SettingRow(Icons.Rounded.Layers, "At the same time", "${s.workers} downloads")
                Slider(
                    value = s.workers.toFloat(),
                    onValueChange = { v -> set { it.copy(workers = v.toInt()) } },
                    valueRange = 1f..5f,
                    steps = 3,
                    modifier = Modifier.padding(horizontal = 24.dp),
                )
                SwitchRow(Icons.Rounded.DoneAll, "Skip what's already downloaded",
                    "Remembers what this app has saved before",
                    s.skipExisting) { v -> set { it.copy(skipExisting = v) } }
                SettingRow(Icons.Rounded.History, "Forget download history",
                    "Lets everything be downloaded again",
                    onClick = { Downloads.clearHistory(); say("Download history cleared.") })
                SettingRow(Icons.Rounded.FolderOpen, "Saved to", MediaSaver.LOCATION)
                SettingRow(Icons.Rounded.Share, "Share to download",
                    "In YouTube or Spotify, tap Share → Download now")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Android 12+ sends web links to an app only once the user allows it here.
                    SettingRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open YouTube and Spotify links here",
                        "Open by default → Add links, then tick the sites",
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS,
                                        Uri.parse("package:${context.packageName}")),
                                )
                            }.onFailure { say("Open App info → Open by default to allow it.") }
                        })
                }
            }

            SettingsGroup("Streaming") {
                SwitchRow(Icons.Rounded.Radio, "Autoplay", "When the queue runs out, keep going with similar songs",
                    s.autoplay) { v -> set { it.copy(autoplay = v) } }
                SettingRow(Icons.Rounded.History, "Clear listening history",
                    "Resets Recently played, Quick picks, Mixes and recommendations on Home",
                    onClick = { MusicStore.clearHistory(); say("Listening history cleared.") })
                val qualities = Streams.Quality.entries.map { it.name to it.label }
                ChoiceRow(
                    Icons.Rounded.Wifi, "Quality on Wi-Fi",
                    options = qualities,
                    value = s.streamQualityWifi,
                    onChange = { q -> set { it.copy(streamQualityWifi = q) } },
                )
                ChoiceRow(
                    Icons.Rounded.SignalCellularAlt, "Quality on mobile data",
                    options = qualities,
                    value = s.streamQualityMobile,
                    onChange = { q -> set { it.copy(streamQualityMobile = q) } },
                )
                SettingRow(
                    Icons.Rounded.Timer, "Last song lookup",
                    when {
                        lookupMs < 0 -> "Nothing streamed yet"
                        else -> "Took %.1f seconds".format(lookupMs / 1000.0)
                    },
                )
                SettingRow(
                    Icons.Rounded.Storage, "Clear listening cache",
                    "${Formatter.formatShortFileSize(context, cacheBytes)} of songs kept so replays use no data",
                    onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { MediaCache.clear(context) }
                            cacheBytes = 0
                            say("Listening cache cleared.")
                        }
                    },
                )
            }

            SettingsGroup("Backup") {
                val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { to ->
                    if (to != null) scope.launch {
                        say(try {
                            withContext(Dispatchers.IO) {
                                val out = context.contentResolver.openOutputStream(to, "wt") ?: throw IOException("the file would not open")
                                out.use { it.write(MusicStore.export().toByteArray()) }
                            }
                            "Playlists and likes saved."
                        } catch (e: Exception) {
                            "Couldn't save: ${e.message}"
                        })
                    }
                }
                val restore = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { from ->
                    if (from != null) scope.launch {
                        say(try {
                            val added = withContext(Dispatchers.IO) {
                                val input = context.contentResolver.openInputStream(from) ?: throw IOException("the file would not open")
                                // A backup is far smaller; this is some other file picked by mistake.
                                val bytes = input.use { it.readNBytesCompat(BACKUP_MAX + 1) }
                                if (bytes.size > BACKUP_MAX) throw IOException("that file is not a backup from this app")
                                MusicStore.restore(String(bytes)) { song ->
                                    runCatching { context.contentResolver.openFileDescriptor(Uri.parse(song.pageUrl), "r")!!.close() }.isSuccess
                                }
                            }
                            if (added == 0) "Everything in that backup is already here." else "Restored $added songs."
                        } catch (_: JSONException) {
                            "That file is not a backup from this app."
                        } catch (e: Exception) {
                            "Couldn't restore: ${e.message}"
                        })
                    }
                }
                fun open(launch: () -> Unit) = try { launch() } catch (_: ActivityNotFoundException) { say("This phone has no app for choosing files.") }
                SettingRow(Icons.Rounded.Upload, "Save playlists and likes", "To a file you can keep or move to another phone",
                    onClick = { open { export.launch("vbd-playlists.json") } })
                SettingRow(Icons.Rounded.SettingsBackupRestore, "Restore playlists and likes", "Adds to what you have; nothing is replaced",
                    onClick = { open { restore.launch(arrayOf("*/*")) } })
            }

            SettingsGroup("yt-dlp") {
                SwitchRow(Icons.Rounded.Autorenew, "Keep yt-dlp up to date", "Checks once a day when the app starts",
                    s.autoUpdate) { v -> set { it.copy(autoUpdate = v) } }
                val busy = jobs.any { !it.status.finished }
                val versionLine = when {
                    version.isEmpty() -> "Starting…"
                    busy -> "$version · finish or cancel downloads to update"
                    else -> version
                }
                SettingRow(Icons.Rounded.SystemUpdate, "Version", versionLine) {
                    FilledTonalButton(
                        enabled = !updating && !busy && version.isNotEmpty(),
                        onClick = {
                            updating = true
                            scope.launch {
                                val result = withContext(Dispatchers.IO) { Engine.updateNow(context) }
                                updating = false
                                say(result)
                            }
                        },
                    ) { Text(if (updating) "Updating…" else "Update") }
                }
            }

            SettingsGroup("App updates") {
                val updateState by AppUpdate.state.collectAsState()
                SwitchRow(Icons.Rounded.Autorenew, "Check GitHub for new versions",
                    "Notifies you when one is out; nothing is installed without asking",
                    s.checkAppUpdates) { v -> set { it.copy(checkAppUpdates = v) } }
                val line = when (val st = updateState) {
                    AppUpdate.State.Checking -> "Checking…"
                    AppUpdate.State.UpToDate -> "${BuildConfig.VERSION_NAME} is the newest release"
                    is AppUpdate.State.Available -> "Version ${st.release.version} is available"
                    is AppUpdate.State.Downloading -> "Downloading ${st.release.version}…"
                    is AppUpdate.State.Installing -> "Installing ${st.release.version}…"
                    is AppUpdate.State.Failed -> st.message
                    else -> "You have ${BuildConfig.VERSION_NAME}"
                }
                SettingRow(Icons.Rounded.SystemUpdate, "Video Batch Downloader", line) {
                    FilledTonalButton(
                        enabled = updateState !is AppUpdate.State.Checking &&
                            updateState !is AppUpdate.State.Downloading && updateState !is AppUpdate.State.Installing,
                        onClick = { AppUpdate.check(context, manual = true) },
                    ) { Text("Check") }
                }
            }

            SettingsGroup("About") {
                SettingRow(Icons.Rounded.Info, "Video Batch Downloader ${BuildConfig.VERSION_NAME}",
                    "Downloads with yt-dlp and FFmpeg; NewPipe is the backup for YouTube")
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
