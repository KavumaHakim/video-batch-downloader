package io.github.kavumahakim.vbd.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.view.TextureView
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOne
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import io.github.kavumahakim.vbd.Backup
import io.github.kavumahakim.vbd.Clip
import io.github.kavumahakim.vbd.Downloads
import io.github.kavumahakim.vbd.EXTRA_MIME
import io.github.kavumahakim.vbd.EXTRA_PAGE
import io.github.kavumahakim.vbd.Library
import io.github.kavumahakim.vbd.Karaoke
import io.github.kavumahakim.vbd.Lyrics as SongLyrics
import io.github.kavumahakim.vbd.MusicStore
import io.github.kavumahakim.vbd.SearchResult
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.SleepTimer
import io.github.kavumahakim.vbd.SongInfo
import io.github.kavumahakim.vbd.Streams
import io.github.kavumahakim.vbd.Tracks
import io.github.kavumahakim.vbd.Tv
import io.github.kavumahakim.vbd.Ytdlp
import io.github.kavumahakim.vbd.isTv
import io.github.kavumahakim.vbd.toMediaItem
import io.github.kavumahakim.vbd.toSong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ----------------------------------------------------------------- state

/** A snapshot of the player for drawing; refreshed on every player event and twice a second. */
data class PlayerUi(
    val hasMedia: Boolean = false,
    val playing: Boolean = false,
    val buffering: Boolean = false,
    val position: Long = 0,
    val duration: Long = 0,
    val title: String = "",
    val subtitle: String = "",
    val artwork: String = "",
    val mediaUri: String = "",
    val mime: String = "",
    /** Its picture is on screen now. */
    val video: Boolean = false,
    /** It has a picture to show, or will once it has loaded. */
    val canVideo: Boolean = false,
    /** Loaded, and there is no picture in it: the cover stays. */
    val noPicture: Boolean = false,
    val aspect: Float = 16f / 9f,
    val index: Int = 0,
    val count: Int = 0,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val shuffle: Boolean = false,
    val queue: List<MediaItem> = emptyList(),
    /** The page being streamed; empty for a file on the phone. */
    val pageUrl: String = "",
    val error: String = "",
) {
    val streaming: Boolean get() = pageUrl.isNotEmpty()
    val live: Boolean get() = mime == Tv.MIME
    val fraction: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f

    companion object {
        fun of(p: Player?): PlayerUi {
            if (p == null || p.mediaItemCount == 0) return PlayerUi()
            val item = p.currentMediaItem
            val meta = item?.mediaMetadata ?: MediaMetadata.EMPTY
            val size = p.videoSize
            val mime = meta.extras?.getString(EXTRA_MIME).orEmpty()
            val page = meta.extras?.getString(EXTRA_PAGE).orEmpty()
            return PlayerUi(
                hasMedia = true,
                playing = p.isPlaying,
                buffering = p.playbackState == Player.STATE_BUFFERING,
                position = p.currentPosition.coerceAtLeast(0),
                duration = p.duration.takeIf { it > 0 } ?: 0,
                title = meta.title?.toString().orEmpty(),
                subtitle = meta.artist?.toString().orEmpty(),
                artwork = meta.artworkUri?.toString().orEmpty(),
                mediaUri = item?.mediaId.orEmpty(),
                mime = mime,
                video = size.width > 0 && p.currentTracks.isTypeSelected(C.TRACK_TYPE_VIDEO),
                canVideo = if (page.isEmpty()) meta.mediaType == MediaMetadata.MEDIA_TYPE_VIDEO && !mime.startsWith("audio/")
                    else Backup.hasPicture(page),
                noPicture = p.playbackState == Player.STATE_READY && !p.currentTracks.isEmpty &&
                    !p.currentTracks.containsType(C.TRACK_TYPE_VIDEO),
                aspect = if (size.width > 0 && size.height > 0) size.width * size.pixelWidthHeightRatio / size.height else 16f / 9f,
                index = p.currentMediaItemIndex,
                count = p.mediaItemCount,
                speed = p.playbackParameters.speed,
                pitch = p.playbackParameters.pitch,
                repeat = p.repeatMode,
                shuffle = p.shuffleModeEnabled,
                queue = (0 until p.mediaItemCount).map { p.getMediaItemAt(it) },
                pageUrl = page,
                error = p.playerError?.let { e ->
                    val reasons = generateSequence(e as Throwable) { it.cause }.mapNotNull { it.message }.toList()
                    if (mime == Tv.MIME) "Can't reach this channel. It may be off the air, closed to your country, or you may be offline."
                    else if (reasons.any(Ytdlp.TURNED_AWAY::containsMatchIn)) "YouTube is refusing this internet connection for now. " +
                        "Wait a while, or see if it works on another connection. Downloaded songs still play."
                    else reasons.lastOrNull() ?: e.errorCodeName
                }.orEmpty(),
            )
        }
    }
}

@Composable
fun rememberPlayerUi(player: Player?): PlayerUi {
    var ui by remember(player) { mutableStateOf(PlayerUi.of(player)) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) { ui = PlayerUi.of(p) }
        }
        player?.addListener(listener)
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player) {
        while (player != null) {
            if (player.isPlaying) ui = PlayerUi.of(player)
            delay(500)
        }
    }
    return ui
}

internal fun clock(ms: Long) = Ytdlp.formatDuration(ms / 1000.0).ifEmpty { "0:00" }

// -------------------------------------------------------------- artwork

/**
 * Thumbnail from the web when the download had one, else a frame or cover from the file itself.
 * A TV channel's [logo] is shown whole instead of filling the space.
 */
@Composable
fun Artwork(web: String, mediaUri: String, audio: Boolean, modifier: Modifier = Modifier, corner: Dp = 28.dp, logo: Boolean = false) {
    val context = LocalContext.current
    val local by produceState<android.graphics.Bitmap?>(null, mediaUri, web) {
        value = if (web.isEmpty() && mediaUri.isNotEmpty() && !logo) Library.thumbnail(context, Uri.parse(mediaUri), audio) else null
    }
    var loaded by remember(web) { mutableStateOf(false) }
    Box(
        modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        // A logo doesn't cover the icon, so that goes once it is there.
        if (!logo || !loaded) Icon(
            if (logo) Icons.Rounded.LiveTv else if (audio) Icons.Rounded.MusicNote else Icons.Rounded.Movie, contentDescription = null,
            tint = MaterialTheme.colorScheme.onSecondaryContainer, modifier = Modifier.size(48.dp),
        )
        when {
            web.isNotEmpty() -> AsyncImage(web, null, contentScale = if (logo) ContentScale.Fit else ContentScale.Crop,
                onSuccess = { loaded = true }, modifier = Modifier.matchParentSize().padding(if (logo) 6.dp else 0.dp))
            local != null -> Image(local!!.asImageBitmap(), null, contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize())
        }
    }
}

// ----------------------------------------------------------- mini player

@Composable
fun MiniPlayer(player: Player?, ui: PlayerUi, onOpen: () -> Unit) {
    if (player == null || !ui.hasMedia) return
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
    ) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(ui.artwork, ui.mediaUri, !ui.canVideo || ui.streaming, Modifier.size(48.dp), corner = 14.dp, logo = ui.live)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(ui.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    ui.subtitle.ifEmpty { if (ui.count > 1) "${ui.index + 1} of ${ui.count}" else clock(ui.duration) },
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.75f),
                )
            }
            IconButton(onClick = { if (ui.playing) player.pause() else player.play() }) {
                Icon(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (ui.playing) "Pause" else "Play")
            }
            if (ui.count > 1) {
                IconButton(onClick = { player.seekToNextMediaItem() }, enabled = player.hasNextMediaItem()) {
                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next")
                }
            }
            // Stops playback and clears the queue, which hides the mini player.
            IconButton(onClick = { player.stop(); player.clearMediaItems() }) {
                Icon(Icons.Rounded.Close, contentDescription = "Stop and close")
            }
        }
        LinearProgressIndicator(
            progress = { ui.fraction },
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
        )
    }
}

// ----------------------------------------------------------- full player

@Composable
fun PlayerScreen(player: Player, ui: PlayerUi, onClose: () -> Unit) {
    var fullscreen by rememberSaveable { mutableStateOf(false) }
    val activity = LocalActivity.current

    // Fullscreen video turns the phone sideways and hides the status and navigation bars.
    DisposableEffect(fullscreen, activity) {
        val window = activity?.window
        if (activity != null && window != null) {
            val bars = WindowCompat.getInsetsController(window, window.decorView)
            if (fullscreen) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                bars.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                bars.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (fullscreen && activity != null) {
                activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                activity.window?.let { WindowCompat.getInsetsController(it, it.decorView).show(WindowInsetsCompat.Type.systemBars()) }
            }
        }
    }
    val settings by SettingsStore.state.collectAsState()
    val videoMode = ui.canVideo && settings.streamVideo
    LaunchedEffect(videoMode) { if (!videoMode) fullscreen = false }
    BackHandler { if (fullscreen) fullscreen = false else onClose() }

    if (fullscreen && videoMode) {
        FullscreenVideo(player, ui, onExit = { fullscreen = false })
        return
    }

    var showQueue by remember { mutableStateOf(false) }
    // The song being edited is held as it was: the player may move on meanwhile.
    var editing by remember { mutableStateOf<Pair<PlayerUi, String>?>(null) }
    var lyricsVersion by remember { mutableIntStateOf(0) }     // bumped when the user saves their own
    val pager = rememberPagerState { if (ui.live) 1 else 2 }     // a TV channel has no lyrics side
    val scope = rememberCoroutineScope()
    val turnTo = { page: Int -> scope.launch { pager.animateScrollToPage(page) }; Unit }
    val turnOver = { turnTo(1 - pager.currentPage) }
    val tint by animateColorAsState(coverTint(ui.artwork), tween(600), label = "tint")

    val stage = @Composable { modifier: Modifier ->
        // The cover (or the video) and the lyrics are two sides, swiped between.
        HorizontalPager(pager, modifier, pageSpacing = 24.dp) { page ->
            Box(Modifier.fillMaxSize().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
                when {
                    page == 1 -> LyricsPanel(player, ui, lyricsVersion, Modifier.fillMaxSize()) { editing = ui to it }
                    videoMode && !ui.noPicture -> VideoPane(player, ui, onFullscreen = { fullscreen = true })
                    else -> Artwork(ui.artwork, ui.mediaUri, audio = true, corner = 24.dp, logo = ui.live,
                        modifier = Modifier.padding(vertical = 8.dp).widthIn(max = 420.dp).aspectRatio(1f)
                            .shadow(16.dp, RoundedCornerShape(24.dp))
                            .clickable(enabled = !ui.live, onClickLabel = "Show lyrics") { turnTo(1) })
                }
            }
        }
    }
    val controls = @Composable { modifier: Modifier ->
        Controls(player, ui, lyricsShown = pager.targetPage == 1, onLyrics = turnOver, onQueue = { showQueue = true }, modifier)
    }
    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        BoxWithConstraints(
            Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tint, 0.7f to MaterialTheme.colorScheme.surface))
                .safeDrawingPadding(),
        ) {
            val wide = maxWidth > maxHeight
            Column(Modifier.fillMaxSize()) {
                PlayerTopBar(player, ui, videoMode, onClose)
                if (wide) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                        stage(Modifier.weight(1f).fillMaxHeight().padding(bottom = 16.dp))
                        controls(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(end = 24.dp))
                    }
                } else {
                    stage(Modifier.weight(1f).fillMaxWidth())
                    if (!ui.live) PageDots(pager.currentPage, Modifier.align(Alignment.CenterHorizontally).padding(top = 12.dp))
                    controls(Modifier.padding(horizontal = 24.dp).padding(bottom = 8.dp))
                }
            }
        }
    }
    if (showQueue) QueueSheet(player, ui, onDismiss = { showQueue = false })
    editing?.let { (song, text) ->
        LyricsEditor(player, song, ui, text) { saved ->
            editing = null
            if (saved) lyricsVersion++
        }
    }
}

/** Which side is showing: the cover or the lyrics. */
@Composable
private fun PageDots(page: Int, modifier: Modifier = Modifier) {
    Row(modifier.clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        repeat(2) { i ->
            val width by animateDpAsState(if (i == page) 18.dp else 6.dp, label = "dot")
            Box(Modifier.size(width, 6.dp).background(
                MaterialTheme.colorScheme.onSurface.copy(alpha = if (i == page) 0.8f else 0.3f), CircleShape))
        }
    }
}

/** The hue and saturation of a cover, or null until it is known. */
@Composable
internal fun coverHue(artwork: String): FloatArray? {
    val context = LocalContext.current
    val hsl by produceState<FloatArray?>(null, artwork) {
        if (artwork.isEmpty()) { value = null; return@produceState }
        val request = ImageRequest.Builder(context).data(artwork).size(24).allowHardware(false).build()
        val image = (context.imageLoader.execute(request).drawable ?: return@produceState).toBitmap(24, 24)
        value = SongInfo.mainColor(IntArray(24 * 24).also { image.getPixels(it, 0, 24, 0, 0, 24, 24) })
    }
    return hsl
}

/** The cover's own colour, at a lightness text stays readable on in either theme. */
@Composable
private fun coverTint(artwork: String): Color {
    val surface = MaterialTheme.colorScheme.surface
    val c = coverHue(artwork) ?: return surface
    return if (surface.luminance() < 0.5f) Color.hsl(c[0], c[1].coerceAtMost(0.5f), 0.22f)
        else Color.hsl(c[0], c[1].coerceAtMost(0.6f), 0.85f)
}

@Composable
private fun PlayerTopBar(player: Player, ui: PlayerUi, videoMode: Boolean, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onClose) {
            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Close player", modifier = Modifier.size(32.dp))
        }
        Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
            if (ui.canVideo) AudioVideoSwitch(videoMode)
            else Text("Now playing", style = MaterialTheme.typography.titleSmall)
        }
        MoreMenu(player, ui)
    }
}

/** Audio shows the cover, Video the picture. The choice stays until it is changed. */
@Composable
private fun AudioVideoSwitch(video: Boolean) {
    Row(
        Modifier.background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f), CircleShape).padding(4.dp).selectableGroup(),
    ) {
        listOf(false to "Audio", true to "Video").forEach { (on, label) ->
            val chosen = on == video
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                color = if (chosen) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.clip(CircleShape)
                    .background(if (chosen) MaterialTheme.colorScheme.onSurface else Color.Transparent)
                    .selectable(chosen, role = Role.RadioButton) { SettingsStore.update { it.copy(streamVideo = on) } }
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            )
        }
    }
}

/** The picture in the cover's place, with the cover standing in until it arrives. */
@Composable
private fun VideoPane(player: Player, ui: PlayerUi, onFullscreen: () -> Unit) {
    val aspect = ui.aspect.coerceIn(0.5f, 2.4f)
    Box(
        Modifier.widthIn(max = 720.dp).aspectRatio(aspect, matchHeightConstraintsFirst = aspect < 1f)
            .clip(RoundedCornerShape(16.dp)).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        // A TextureView, as a SurfaceView neither clips to the corners nor moves smoothly with the swipe.
        AndroidView(
            factory = { TextureView(it) },
            update = { player.setVideoTextureView(it); it.keepScreenOn = ui.video && ui.playing },
            onRelease = { player.clearVideoTextureView(it) },
            modifier = Modifier.aspectRatio(ui.aspect),
        )
        if (!ui.video) Artwork(ui.artwork, ui.mediaUri, audio = ui.streaming, corner = 0.dp, logo = ui.live,
            modifier = Modifier.matchParentSize())
        IconButton(
            onClick = onFullscreen,
            enabled = ui.video,
            modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp),
            colors = IconButtonDefaults.iconButtonColors(containerColor = Color.Black.copy(alpha = 0.5f), contentColor = Color.White,
                disabledContainerColor = Color.Transparent, disabledContentColor = Color.Transparent),
        ) { Icon(Icons.Rounded.Fullscreen, contentDescription = "Full screen") }
    }
}

/** The song's words; time-stamped ones follow the music, and tapping a line plays from it. */
@Composable
private fun LyricsPanel(player: Player, ui: PlayerUi, version: Int, modifier: Modifier = Modifier, onEdit: (text: String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var moved by remember { mutableIntStateOf(0) }      // bumped when the lines are shifted to fit
    // null while looking; a result holding null when the song has none.
    val found by produceState<Result<SongLyrics?>?>(null, ui.mediaUri, ui.title, ui.subtitle, ui.duration > 0, version, moved) {
        value = null
        // The length picks the right version's lyrics; a song that will not load still gets its words.
        if (ui.duration <= 0) delay(4000)
        value = runCatching {
            withContext(Dispatchers.IO) { SongInfo.lyrics(ui.subtitle, ui.title, ui.duration.takeIf { it > 0 }?.div(1000.0)) }
        }
    }
    val karaoke by Karaoke.on.collectAsState()
    val mono by Karaoke.mono.collectAsState()
    val voice by Karaoke.voice.collectAsState()
    // Hands are not on the phone while singing.
    val view = LocalView.current
    DisposableEffect(karaoke && ui.playing) {
        view.keepScreenOn = karaoke && ui.playing
        onDispose { view.keepScreenOn = false }
    }
    Column(modifier) {
        LyricsView(found == null, found?.getOrNull(), ui, { player.currentPosition }, { player.seekTo(it) },
            onSung = { time ->
                val lines = SongInfo.shift(found?.getOrNull()?.lines.orEmpty(), time, player.currentPosition)
                scope.launch {
                    withContext(Dispatchers.IO) { SongInfo.saveOwn(ui.subtitle, ui.title, lines) }
                    moved++
                    Toast.makeText(context, "Lyrics moved to match", Toast.LENGTH_SHORT).show()
                }
            }, onEdit,
            Modifier.weight(1f).fillMaxWidth(), karaoke)
        if (karaoke && mono) {
            Text("This recording is mono, so the singing can't be turned down.", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            FilterChip(
                selected = karaoke, onClick = { Karaoke.on.value = !karaoke }, label = { Text("Karaoke") },
                leadingIcon = { Icon(Icons.Rounded.Mic, null, Modifier.size(18.dp)) },
            )
            if (karaoke && !mono) {
                Text("Singer", style = MaterialTheme.typography.labelLarge)
                Slider(voice, { Karaoke.voice.value = it }, valueRange = 0f..Karaoke.MAX_VOICE,
                    modifier = Modifier.weight(1f).semantics { contentDescription = "How much of the singer to keep" })
            }
        }
    }
}

/** [onSung] hears the time of a line held down: it is the one being sung right now. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun LyricsView(
    loading: Boolean, lyrics: SongLyrics?, ui: PlayerUi, position: () -> Long, onSeek: (Long) -> Unit, onSung: (Long) -> Unit,
    onEdit: (text: String) -> Unit, modifier: Modifier = Modifier, large: Boolean = false,
) {
    if (loading) {
        Box(modifier, contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        return
    }
    if (lyrics == null) {
        Column(modifier, verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Text("No lyrics found", style = MaterialTheme.typography.titleLarge)
            Text("Type or paste them and they stay with this song.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp, bottom = 20.dp))
            FilledTonalButton(onClick = { onEdit("") }) { Text("Add lyrics") }
        }
        return
    }
    Column(modifier) {
        // Lines fade out at the top and bottom instead of being cut off.
        val faded = Modifier.weight(1f).fillMaxWidth().graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                drawRect(Brush.verticalGradient(0f to Color.Transparent, 0.1f to Color.Black, 0.88f to Color.Black, 1f to Color.Transparent),
                    blendMode = BlendMode.DstIn)
            }
        val style = (if (large) MaterialTheme.typography.displaySmall else MaterialTheme.typography.headlineSmall)
            .copy(fontWeight = FontWeight.Bold)
        if (lyrics.synced) {
            // Read ten times a second: the player's own snapshot is too coarse to land on a line.
            val current by produceState(-1, lyrics, ui.playing, ui.position) {
                while (true) {
                    val now = position()
                    value = lyrics.lines.indexOfLast { it.first <= now }
                    if (!ui.playing) break
                    delay(100)
                }
            }
            val list = rememberLazyListState()
            // Scrolling by hand reads ahead; a few seconds later the song's place comes back.
            val dragged by list.interactionSource.collectIsDraggedAsState()
            var following by remember { mutableStateOf(true) }
            LaunchedEffect(dragged) { if (dragged) following = false else if (!following) { delay(4000); following = true } }
            LaunchedEffect(current, following) {
                if (following && current >= 0) list.animateScrollToItem(current, -list.layoutInfo.viewportSize.height / 4)
            }
            LazyColumn(faded, state = list, contentPadding = PaddingValues(vertical = 40.dp)) {
                itemsIndexed(lyrics.lines) { i, (time, words) ->
                    val color by animateColorAsState(
                        MaterialTheme.colorScheme.onSurface.copy(alpha = if (i == current) 1f else 0.45f), label = "line")
                    Text(words.ifEmpty { "♪" }, style = style, color = color,
                        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .combinedClickable(onLongClickLabel = "This line is being sung now", onLongClick = { onSung(time) }) { onSeek(time) }
                            .padding(vertical = 8.dp))
                }
            }
        } else {
            Text(lyrics.plain, style = MaterialTheme.typography.titleLarge.copy(lineHeight = 34.sp),
                modifier = faded.verticalScroll(rememberScrollState()).padding(vertical = 40.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (lyrics.synced) "Out of time? Hold the line being sung." else "", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = { onEdit(lyrics.source) }) {
                Icon(Icons.Rounded.Edit, null, Modifier.size(18.dp))
                Text(if (lyrics.synced) "Edit" else "Edit or time these", modifier = Modifier.padding(start = 8.dp))
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: Player, playing: Boolean, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                setShutterBackgroundColor(android.graphics.Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        },
        update = { it.player = player; it.keepScreenOn = playing },
        onRelease = { it.player = null },
        modifier = modifier,
    )
}

/** ♥ for the song that is playing; also in the notification. */
@Composable
private fun LikeButton(player: Player) {
    val liked by MusicStore.liked.collectAsState()
    val song = player.currentMediaItem?.toSong() ?: return
    val on = liked.any { it.key == song.key }
    IconButton(onClick = { MusicStore.toggleLike(song) }) {
        Icon(
            if (on) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
            contentDescription = if (on) "Remove from Liked songs" else "Like",
            tint = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** ⬇ for the streamed song: save it as audio or as video. */
@Composable
private fun DownloadButton(ui: PlayerUi) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var clipAt by remember { mutableStateOf<Int?>(null) }     // where the song was when a clip was asked for
    fun download(audio: Boolean, clip: Clip? = null) {
        val page = Streams.known(ui.pageUrl)?.webpage?.ifEmpty { null } ?: ui.pageUrl
        Downloads.addSearchResults(
            listOf(SearchResult(ui.title, page, ui.subtitle, ui.duration / 1000.0, null, ui.artwork)),
            SettingsStore.current.copy(audioOnly = audio), clip = clip,
        )
        Toast.makeText(context, "Downloading ${if (clip != null) "a clip" else if (audio) "audio" else "video"}", Toast.LENGTH_SHORT).show()
    }
    clipAt?.let { at ->
        ClipDialog(at, if (ui.duration > 0) minOf(at + 30, (ui.duration / 1000).toInt()) else at + 30,
            if (SettingsStore.current.audioOnly) "Save audio" else "Save video", onDismiss = { clipAt = null }) {
            clipAt = null
            download(SettingsStore.current.audioOnly, it)
        }
    }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.Download, contentDescription = "Download this song") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(true to "Download audio", false to "Download video").forEach { (audio, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    leadingIcon = { Icon(if (audio) Icons.Rounded.MusicNote else Icons.Rounded.Movie, null) },
                    onClick = {
                        open = false
                        download(audio)
                    },
                )
            }
            DropdownMenuItem(
                text = { Text("Only a part…") },
                leadingIcon = { Icon(Icons.Rounded.ContentCut, null) },
                onClick = { open = false; clipAt = (ui.position / 1000).toInt() },
            )
        }
    }
}

/** ⋮ for the song playing: radio for a streamed one, other apps for a file, playlists for both. */
@Composable
private fun MoreMenu(controller: Player, ui: PlayerUi) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var addTo by remember { mutableStateOf(false) }
    var styling by remember { mutableStateOf(false) }
    var sound by remember { mutableStateOf(false) }
    var sleep by remember { mutableStateOf(false) }
    var follow by remember { mutableStateOf(false) }
    val stopAt by SleepTimer.stopAt.collectAsState()
    val song = controller.currentMediaItem?.toSong()
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Rounded.MoreVert, contentDescription = "More") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            if (song?.videoId != null) {
                DropdownMenuItem(
                    text = { Text("Start radio") },
                    leadingIcon = { Icon(Icons.Rounded.Radio, null) },
                    onClick = {
                        open = false
                        // Keep this song playing; replace what follows it with its radio.
                        val c = controller
                        scope.launch {
                            val more = runCatching { Tracks.radioFor(song, setOf(song.key)) }.getOrDefault(emptyList())
                            if (more.isEmpty()) {
                                Toast.makeText(context, "No radio found for this song.", Toast.LENGTH_SHORT).show()
                            } else {
                                val next = c.currentMediaItemIndex + 1
                                if (next < c.mediaItemCount) c.removeMediaItems(next, c.mediaItemCount)
                                c.addMediaItems(more.take(25).map { it.toPlayItem().toMediaItem() })
                                Toast.makeText(context, "Radio queued: ${more.size.coerceAtMost(25)} songs", Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                )
            }
            if (song != null) {
                DropdownMenuItem(
                    text = { Text("Add to playlist") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, null) },
                    onClick = { open = false; addTo = true },
                )
                if (song.artist.isNotBlank()) {
                    DropdownMenuItem(
                        text = { Text("Follow artist") },
                        leadingIcon = { Icon(Icons.Rounded.NotificationsActive, null) },
                        onClick = { open = false; follow = true },
                    )
                }
            }
            if (!ui.streaming) {
                DropdownMenuItem(
                    text = { Text("Open in another app") },
                    leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                    onClick = {
                        open = false
                        val intent = Intent(Intent.ACTION_VIEW)
                            .setDataAndType(Uri.parse(ui.mediaUri), ui.mime.ifEmpty { if (ui.canVideo) "video/*" else "audio/*" })
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        try {
                            context.startActivity(Intent.createChooser(intent, "Open with"))
                        } catch (_: ActivityNotFoundException) {
                            Toast.makeText(context, "No other app can open this file.", Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(if (stopAt == SleepTimer.OFF) "Sleep timer" else "Sleep timer · ${SleepTimer.label(stopAt)}") },
                leadingIcon = { Icon(Icons.Rounded.Bedtime, null) },
                onClick = { open = false; sleep = true },
            )
            DropdownMenuItem(
                text = { Text("Key and equalizer") },
                leadingIcon = { Icon(Icons.Rounded.Equalizer, null) },
                onClick = { open = false; sound = true },
            )
            DropdownMenuItem(
                text = { Text("Seek bar style") },
                leadingIcon = { Icon(Icons.Rounded.Palette, null) },
                onClick = { open = false; styling = true },
            )
        }
    }
    if (sleep) SleepSheet(onDismiss = { sleep = false })
    if (sound) SoundSheet(controller, ui.pitch, onDismiss = { sound = false })
    if (styling) SeekBarSheet(ui.artwork, onDismiss = { styling = false })
    if (follow && song != null) {
        FollowSheet(song.artist, onDismiss = { follow = false }, say = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() })
    }
    if (addTo && song != null) {
        AddToPlaylistSheet(listOf(song), onDismiss = { addTo = false },
            say = { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() })
    }
}

/** Shown when a song would not play: what went wrong, and a way to try again. */
@Composable
private fun PlaybackError(player: Player, message: String) {
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
        modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Error, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Text(message, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f))
            TextButton(onClick = { player.prepare(); player.play() }) { Text("Try again") }
        }
    }
}

@Composable
private fun Controls(
    player: Player, ui: PlayerUi, lyricsShown: Boolean, onLyrics: () -> Unit, onQueue: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    ui.title, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1,
                    modifier = Modifier.fillMaxWidth().basicMarquee(),
                )
                if (ui.subtitle.isNotEmpty()) {
                    Text(ui.subtitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (ui.streaming) DownloadButton(ui)
            LikeButton(player)
        }
        if (ui.error.isNotEmpty()) PlaybackError(player, ui.error)
        Spacer(Modifier.height(8.dp))
        SeekBar(player, ui)
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = { player.seekTo((ui.position - 10_000).coerceAtLeast(0)) }) {
                Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 seconds", modifier = Modifier.size(28.dp))
            }
            IconButton(onClick = { player.seekToPreviousMediaItem() }, enabled = ui.count > 1 || ui.position > 3000,
                modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.SkipPrevious, contentDescription = "Previous", modifier = Modifier.size(40.dp))
            }
            Box(contentAlignment = Alignment.Center) {
                PlayPauseButton(player, ui.playing || (ui.buffering && player.playWhenReady), size = 72.dp)
                if (ui.buffering) CircularProgressIndicator(Modifier.size(82.dp), strokeWidth = 3.dp)
            }
            IconButton(onClick = { player.seekToNextMediaItem() }, enabled = player.hasNextMediaItem(),
                modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.SkipNext, contentDescription = "Next", modifier = Modifier.size(40.dp))
            }
            IconButton(onClick = { player.seekTo(ui.position + 10_000) }) {
                Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds", modifier = Modifier.size(28.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = if (ui.live) Arrangement.End else Arrangement.SpaceBetween) {
            if (!ui.live) {
                ToggleIcon(Icons.Rounded.Shuffle, "Shuffle", ui.shuffle) { player.shuffleModeEnabled = !ui.shuffle }
                ToggleIcon(
                    if (ui.repeat == Player.REPEAT_MODE_ONE) Icons.Rounded.RepeatOne else Icons.Rounded.Repeat,
                    when (ui.repeat) { Player.REPEAT_MODE_ONE -> "Repeat one"; Player.REPEAT_MODE_ALL -> "Repeat all"; else -> "Repeat" },
                    ui.repeat != Player.REPEAT_MODE_OFF,
                ) {
                    player.repeatMode = when (ui.repeat) {
                        Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                        Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                        else -> Player.REPEAT_MODE_OFF
                    }
                }
                SpeedButton(player, ui.speed)
                ToggleIcon(Icons.Rounded.Lyrics, "Lyrics", lyricsShown, onLyrics)
            }
            IconButton(onClick = onQueue) { Icon(Icons.AutoMirrored.Rounded.QueueMusic, contentDescription = "Queue") }
        }
    }
}

@Composable
private fun ToggleIcon(icon: ImageVector, label: String, on: Boolean, onClick: () -> Unit) {
    IconToggleButton(checked = on, onCheckedChange = { onClick() }, colors = IconButtonDefaults.iconToggleButtonColors(
        checkedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
        checkedContentColor = MaterialTheme.colorScheme.primary,
    )) { Icon(icon, contentDescription = label) }
}

/** The big play button: a squircle while playing, a circle while paused. */
@Composable
private fun PlayPauseButton(player: Player, playing: Boolean, size: Dp = 80.dp) {
    val corner by animateDpAsState(if (playing) 26.dp else size / 2, label = "playShape")
    FilledIconButton(
        onClick = { if (playing) player.pause() else player.play() },
        shape = RoundedCornerShape(corner),
        modifier = Modifier.size(size),
    ) {
        Icon(if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
            contentDescription = if (playing) "Pause" else "Play", modifier = Modifier.size(size * 0.45f))
    }
}

@Composable
private fun SpeedButton(player: Player, speed: Float) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }, modifier = Modifier.semantics { contentDescription = "Speed ${speedLabel(speed)}" }) {
            Text(speedLabel(speed), style = MaterialTheme.typography.titleMedium,
                color = if (speed == 1f) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.primary)
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { s ->
                DropdownMenuItem(text = { Text(speedLabel(s)) }, onClick = { player.setPlaybackSpeed(s); open = false })
            }
        }
    }
}

private fun speedLabel(s: Float) = (if (s % 1f == 0f) "%.0f".format(s) else "%s".format(s)) + "×"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueSheet(player: Player, ui: PlayerUi, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        val settings by SettingsStore.state.collectAsState()
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Up next", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text("Autoplay", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(end = 8.dp))
            Switch(checked = settings.autoplay, onCheckedChange = { v -> SettingsStore.update { it.copy(autoplay = v) } })
        }
        LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            itemsIndexed(ui.queue, key = { i, item -> "$i:${item.mediaId}" }) { i, item ->
                val current = i == ui.index
                val meta = item.mediaMetadata
                val audio = meta.extras?.getString(EXTRA_MIME).orEmpty().startsWith("audio/")
                ListItem(
                    modifier = Modifier.clip(RoundedCornerShape(20.dp)).clickable {
                        player.seekTo(i, 0)
                        player.play()
                    },
                    colors = ListItemDefaults.colors(
                        containerColor = if (current) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
                    leadingContent = {
                        Box {
                            Artwork(meta.artworkUri?.toString().orEmpty(), item.mediaId, audio,
                                Modifier.size(56.dp), corner = 14.dp, logo = item.isTv)
                            if (current) {
                                Box(Modifier.matchParentSize().clip(RoundedCornerShape(14.dp))
                                    .background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) {
                                    Icon(Icons.Rounded.Equalizer, contentDescription = "Playing", tint = Color.White)
                                }
                            }
                        }
                    },
                    headlineContent = { Text(meta.title?.toString().orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                    supportingContent = meta.artist?.let { { Text(it.toString(), maxLines = 1) } },
                )
            }
        }
    }
}

// ------------------------------------------------------- fullscreen video

@Composable
private fun FullscreenVideo(player: Player, ui: PlayerUi, onExit: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    LaunchedEffect(controls, ui.playing) {
        if (controls && ui.playing) { delay(3500); controls = false }
    }
    Box(
        Modifier.fillMaxSize().background(Color.Black)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { controls = !controls },
    ) {
        VideoSurface(player, ui.playing, Modifier.fillMaxSize())
        AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.4f))) {
                Row(Modifier.fillMaxWidth().padding(16.dp).align(Alignment.TopStart),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(ui.title, color = Color.White, style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onExit) {
                        Icon(Icons.Rounded.FullscreenExit, contentDescription = "Leave full screen", tint = Color.White)
                    }
                }
                Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { player.seekTo((ui.position - 10_000).coerceAtLeast(0)) }) {
                        Icon(Icons.Rounded.Replay10, contentDescription = "Back 10 seconds", tint = Color.White,
                            modifier = Modifier.size(36.dp))
                    }
                    PlayPauseButton(player, ui.playing, size = 72.dp)
                    IconButton(onClick = { player.seekTo(ui.position + 10_000) }) {
                        Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10 seconds", tint = Color.White,
                            modifier = Modifier.size(36.dp))
                    }
                }
                Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp, vertical = 12.dp)) {
                    SeekBar(player, ui, onDark = true)
                }
            }
        }
        // Around the play button, and there without the controls too, so a picture that stops says why.
        if (ui.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center).size(82.dp), color = Color.White, strokeWidth = 3.dp)
        if (ui.error.isNotEmpty()) {
            Box(Modifier.align(Alignment.BottomCenter).padding(horizontal = 24.dp).padding(bottom = 64.dp).widthIn(max = 480.dp)) {
                PlaybackError(player, ui.error)
            }
        }
    }
}
