package io.github.kavumahakim.vbd

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Everything the Settings screen controls. A copy is taken for each job when it is queued. */
data class Settings(
    val audioOnly: Boolean = false,
    val quality: String = "Best available",
    val audioFormat: String = "mp3",
    val audioQuality: String = "192",
    val subtitles: Boolean = false,
    val subtitleLangs: String = "en",
    val playlists: Boolean = true,
    val playlistLimit: Int = 0,
    val playlistFolders: Boolean = true,
    val skipExisting: Boolean = true,
    val workers: Int = 3,
    val spotifySource: String = "ytsearch",
    val searchSite: String = "ytmusic",
    val autoUpdate: Boolean = true,
    /** Look for new releases of the app on GitHub once a day. */
    val checkAppUpdates: Boolean = true,
    /** Streams.Quality names: what to stream on Wi-Fi and on mobile data. */
    val streamQualityWifi: String = "Normal",
    val streamQualityMobile: String = "DataSaver",
    /** Show the picture of a streamed video; off plays only its sound. */
    val streamVideo: Boolean = true,
    /** When the queue runs out, keep going with songs like the last one. */
    val autoplay: Boolean = true,
    /** Put the video's thumbnail into downloaded songs as their cover. */
    val albumArt: Boolean = true,
    /** "system", "light" or "dark". */
    val themeMode: String = "system",
    /** A ui.Accents key: "wallpaper" follows the phone's colours on Android 12+. */
    val accent: String = "wallpaper",
    /** Pure black backgrounds in dark mode, easier on OLED batteries. */
    val pureBlack: Boolean = false,
    /** The "custom" accent: a hue (0-360) and how strong it is (0-1). */
    val customHue: Float = 210f,
    val customSaturation: Float = 0.45f,
    /** Give backgrounds and cards a faint shade of the accent colour. */
    val tintedSurfaces: Boolean = false,
    /** How screens change: "slide", "fade" or "off". */
    val transitions: String = "slide",
    /** The player's seek bar: its look, colour, movement and size (see ui/SeekBar.kt). */
    val seekStyle: String = "wave",
    val seekColor: String = "theme",
    val seekMotion: String = "lively",
    val seekSize: Float = 1f,
    /** Decibels for each of Equalizer.BANDS. */
    val equalizer: String = Equalizer.FLAT,
    /** The TV list last chosen, such as "countries/ug"; empty is the phone's own country. */
    val tvList: String = "",
) {
    /** One line describing what Start download will produce, e.g. "MP4 · H.264 · 1080p". */
    val summary: String
        get() = if (audioOnly) {
            val bitrate = if (audioFormat in Ytdlp.LOSSLESS_AUDIO) "lossless" else "$audioQuality kbps"
            "${audioFormat.uppercase()} · $bitrate"
        } else {
            "MP4 · H.264 · $quality"
        }
}

/** Screen transition styles, as stored in [Settings.transitions]. */
val TRANSITIONS = listOf("slide", "fade", "off")

object SettingsStore {
    private lateinit var prefs: SharedPreferences
    private val _state = MutableStateFlow(Settings())
    val state: StateFlow<Settings> = _state.asStateFlow()
    val current: Settings get() = _state.value

    fun init(context: Context) {
        prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
        val d = Settings()
        _state.value = Settings(
            audioOnly = prefs.getBoolean("audioOnly", d.audioOnly),
            // Older builds offered 1440p/2160p; H.264 tops out at 1080p.
            quality = (prefs.getString("quality", d.quality) ?: d.quality)
                .takeIf { it in Ytdlp.QUALITIES } ?: d.quality,
            audioFormat = prefs.getString("audioFormat", d.audioFormat) ?: d.audioFormat,
            audioQuality = prefs.getString("audioQuality", d.audioQuality) ?: d.audioQuality,
            subtitles = prefs.getBoolean("subtitles", d.subtitles),
            subtitleLangs = prefs.getString("subtitleLangs", d.subtitleLangs) ?: d.subtitleLangs,
            playlists = prefs.getBoolean("playlists", d.playlists),
            playlistLimit = prefs.getInt("playlistLimit", d.playlistLimit),
            playlistFolders = prefs.getBoolean("playlistFolders", d.playlistFolders),
            skipExisting = prefs.getBoolean("skipExisting", d.skipExisting),
            workers = prefs.getInt("workers", d.workers),
            spotifySource = prefs.getString("spotifySource", d.spotifySource) ?: d.spotifySource,
            searchSite = prefs.getString("searchSite", d.searchSite) ?: d.searchSite,
            autoUpdate = prefs.getBoolean("autoUpdate", d.autoUpdate),
            checkAppUpdates = prefs.getBoolean("checkAppUpdates", d.checkAppUpdates),
            streamQualityWifi = prefs.getString("streamQualityWifi", d.streamQualityWifi) ?: d.streamQualityWifi,
            streamQualityMobile = prefs.getString("streamQualityMobile", d.streamQualityMobile) ?: d.streamQualityMobile,
            streamVideo = prefs.getBoolean("streamVideo", d.streamVideo),
            autoplay = prefs.getBoolean("autoplay", d.autoplay),
            albumArt = prefs.getBoolean("albumArt", d.albumArt),
            themeMode = prefs.getString("themeMode", d.themeMode) ?: d.themeMode,
            accent = prefs.getString("accent", d.accent) ?: d.accent,
            pureBlack = prefs.getBoolean("pureBlack", d.pureBlack),
            customHue = prefs.getFloat("customHue", d.customHue).coerceIn(0f, 360f),
            customSaturation = prefs.getFloat("customSaturation", d.customSaturation).coerceIn(0f, 1f),
            tintedSurfaces = prefs.getBoolean("tintedSurfaces", d.tintedSurfaces),
            transitions = (prefs.getString("transitions", d.transitions) ?: d.transitions)
                .takeIf { it in TRANSITIONS } ?: d.transitions,
            seekStyle = prefs.getString("seekStyle", d.seekStyle) ?: d.seekStyle,
            seekColor = prefs.getString("seekColor", d.seekColor) ?: d.seekColor,
            seekMotion = prefs.getString("seekMotion", d.seekMotion) ?: d.seekMotion,
            seekSize = prefs.getFloat("seekSize", d.seekSize).coerceIn(0.7f, 1.5f),
            equalizer = prefs.getString("equalizer", d.equalizer) ?: d.equalizer,
            tvList = prefs.getString("tvList", d.tvList) ?: d.tvList,
        )
    }

    fun update(change: (Settings) -> Settings) {
        val s = change(_state.value)
        _state.value = s
        prefs.edit()
            .putBoolean("audioOnly", s.audioOnly)
            .putString("quality", s.quality)
            .putString("audioFormat", s.audioFormat)
            .putString("audioQuality", s.audioQuality)
            .putBoolean("subtitles", s.subtitles)
            .putString("subtitleLangs", s.subtitleLangs)
            .putBoolean("playlists", s.playlists)
            .putInt("playlistLimit", s.playlistLimit)
            .putBoolean("playlistFolders", s.playlistFolders)
            .putBoolean("skipExisting", s.skipExisting)
            .putInt("workers", s.workers)
            .putString("spotifySource", s.spotifySource)
            .putString("searchSite", s.searchSite)
            .putBoolean("autoUpdate", s.autoUpdate)
            .putBoolean("checkAppUpdates", s.checkAppUpdates)
            .putString("streamQualityWifi", s.streamQualityWifi)
            .putString("streamQualityMobile", s.streamQualityMobile)
            .putBoolean("streamVideo", s.streamVideo)
            .putBoolean("autoplay", s.autoplay)
            .putBoolean("albumArt", s.albumArt)
            .putString("themeMode", s.themeMode)
            .putString("accent", s.accent)
            .putBoolean("pureBlack", s.pureBlack)
            .putFloat("customHue", s.customHue)
            .putFloat("customSaturation", s.customSaturation)
            .putBoolean("tintedSurfaces", s.tintedSurfaces)
            .putString("transitions", s.transitions)
            .putString("seekStyle", s.seekStyle)
            .putString("seekColor", s.seekColor)
            .putString("seekMotion", s.seekMotion)
            .putFloat("seekSize", s.seekSize)
            .putString("equalizer", s.equalizer)
            .putString("tvList", s.tvList)
            .apply()
    }
}
