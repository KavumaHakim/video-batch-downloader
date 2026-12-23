package io.github.kavumahakim.vbd

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.LibraryResult
import androidx.media3.session.SessionError
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.Futures
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * One thing for the player: a file on the phone, or a song to stream when
 * [pageUrl] is set (then [uri] is a vbdstream: link the player resolves itself).
 */
data class PlayItem(
    val uri: Uri,
    val title: String,
    val subtitle: String = "",
    val artwork: String = "",
    val mime: String = "",
    val pageUrl: String = "",
    /** What the site of a TV channel wants to be asked with. */
    val headers: Map<String, String> = emptyMap(),
) {
    val audio: Boolean get() = mime.startsWith("audio/") || pageUrl.isNotEmpty()

    companion object {
        /** A song to stream; an empty title is filled in once yt-dlp has looked it up. */
        fun stream(pageUrl: String, title: String = "", artist: String = "", artwork: String = "") =
            PlayItem(Streams.uriFor(pageUrl), title, artist, artwork, "audio/*", pageUrl)
    }
}

/** The song a queue entry holds: one to stream, or a file on the phone. */
fun MediaItem.toSong(): Song? {
    val m = mediaMetadata
    val streamed = m.extras?.getString(EXTRA_PAGE)?.ifEmpty { null } ?: Streams.pageUrlOf(mediaId)
    val page = streamed ?: mediaId.takeIf { it.startsWith("content:") } ?: return null
    val mime = if (streamed != null) "" else m.extras?.getString(EXTRA_MIME).orEmpty().ifEmpty { "audio/*" }
    return Song(page, m.title?.toString().orEmpty(), m.artist?.toString().orEmpty(), m.artworkUri?.toString().orEmpty(),
        m.durationMs?.takeIf { it > 0 }?.div(1000.0), mime)
}

fun PlayItem.toMediaItem(): MediaItem {
    val metadata = MediaMetadata.Builder()
        .setTitle(title)
        .setArtist(subtitle.ifEmpty { null })
        .setArtworkUri(artwork.takeIf { it.startsWith("http") }?.let(Uri::parse))
        .setMediaType(if (audio) MediaMetadata.MEDIA_TYPE_MUSIC else MediaMetadata.MEDIA_TYPE_VIDEO)
        .setExtras(Bundle().apply {
            putString(EXTRA_MIME, mime)
            putString(EXTRA_PAGE, pageUrl)
            putBundle(EXTRA_HEADERS, Bundle().apply { headers.forEach(::putString) })
        })
        .build()
    return MediaItem.Builder().setMediaId(uri.toString()).setUri(uri).setMediaMetadata(metadata).build()
}

const val EXTRA_MIME = "mime"
const val CMD_LIKE = "vbd.like"
const val EXTRA_PAGE = "page"
private const val EXTRA_HEADERS = "headers"
const val EXTRA_OPEN_PLAYER = "open_player"
/** Tries after 2, 4, 8, 16 and 32 seconds: about a minute without a connection. */
private const val NETWORK_RETRIES = 5
/** YouTube took the connection for a bot: once more in case it passed, then the player says so. */
private const val TURNED_AWAY_RETRIES = 1
private const val TURNED_AWAY_WAIT_MS = 6_000L
/** This many songs failing in a row stops the queue instead of running through it. */
private const val MAX_FAILED = 3

/** The media cache: what has been streamed, kept so replays need no data. */
@UnstableApi
object MediaCache {
    private const val SIZE = 500L * 1024 * 1024
    @Volatile private var cache: SimpleCache? = null

    fun get(context: Context): SimpleCache = cache ?: synchronized(this) {
        cache ?: SimpleCache(
            File(context.applicationContext.cacheDir, "media"),
            LeastRecentlyUsedCacheEvictor(SIZE),
            StandaloneDatabaseProvider(context.applicationContext),
        ).also { cache = it }
    }

    fun sizeBytes(context: Context): Long = get(context).cacheSpace

    fun clear(context: Context) {
        val c = get(context)
        c.keys.toList().forEach { runCatching { c.removeResource(it) } }
    }
}

/**
 * Sends streams through the cache and the yt-dlp resolver, and files on the
 * phone straight to the platform, so local playback is never cached twice.
 */
@UnstableApi
private class RoutingDataSource(private val stream: DataSource, private val local: DataSource) : DataSource {
    private var current: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        stream.addTransferListener(transferListener)
        local.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val target = if (dataSpec.uri.scheme == Streams.SCHEME) stream else local
        current = target
        return target.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        current?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = current?.uri

    override fun getResponseHeaders(): Map<String, List<String>> = current?.responseHeaders ?: emptyMap()

    override fun close() {
        try {
            current?.close()
        } finally {
            current = null
        }
    }
}

/**
 * Owns the ExoPlayer, so playback carries on with the app closed, with
 * controls in the notification and on the lock screen.
 */
@UnstableApi
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null
    private val main = Handler(Looper.getMainLooper())
    /** Streamed videos whose picture would not play: they go on as sound only. */
    private val soundOnly = mutableSetOf<String>()
    /** TV channels that turned out to be one endless stream instead of a list of short pieces. */
    private val plainStreams = mutableSetOf<String>()
    /** What is chosen now has played: a channel that stops is only joined again if so. */
    private var played = false
    /** Songs already given a fresh link after a 403, so one bad song cannot loop. */
    private val relinked = mutableSetOf<String>()
    /** The wait before trying again on a bad connection, and how many there have been in a row. */
    private var retry: Job? = null
    private var retries = 0
    /** Songs that would not play, in a row. */
    private var failed = 0
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** The song whose radio was last fetched, so autoplay asks once per song. */
    private var radioSeed: String? = null
    /** The song last written to history, so pausing and resuming is not a second listen. */
    private var recordedKey: String? = null

    override fun onCreate() {
        super.onCreate()
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            val page = Streams.pageUrlOf(spec.uri) ?: return@Factory spec
            val r = if (Streams.isVideo(spec.uri)) Streams.resolveVideo(page) else Streams.resolve(page)
            // Without a Range header YouTube sends a song at about twice its playing speed, so it
            // starts slowly; the player leaves the header out when it reads from the first byte.
            val fromStart = spec.position == 0L && spec.length == C.LENGTH_UNSET.toLong()
            val headers = if (fromStart) r.headers + ("Range" to "bytes=0-") else r.headers
            spec.buildUpon().setUri(r.url).setHttpRequestHeaders(headers).build()
        }
        val streams = CacheDataSource.Factory()
            .setCache(MediaCache.get(this))
            .setCacheKeyFactory { spec -> Streams.cacheKey(spec.uri) }
            .setUpstreamDataSourceFactory(resolving)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        val local = DefaultDataSource.Factory(this)
        val routing = DataSource.Factory { RoutingDataSource(streams.createDataSource(), local.createDataSource()) }

        val defaults = DefaultMediaSourceFactory(routing)
        // A streamed YouTube video plays its sound and its picture side by side, as a
        // downloaded one does; with Video off in the player it is sound only.
        val sources = object : MediaSource.Factory by defaults {
            override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                if (mediaItem.isTv) return channel(mediaItem)
                val sound = defaults.createMediaSource(mediaItem)
                val page = mediaItem.localConfiguration?.uri?.let(Streams::pageUrlOf)
                if (page == null || !wantsPicture(page)) return sound
                return MergingMediaSource(sound, defaults.createMediaSource(MediaItem.fromUri(Streams.videoUriFor(page))))
            }
        }
        val player = ExoPlayer.Builder(this, KaraokeRenderers(this))
            .setMediaSourceFactory(sources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones come out
            .build()
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                retries = 0
                played = false
                if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) failed = 0      // the last one played to its end
                // A song that failed leaves the player stopped, so another one chosen after it has to start it again.
                retry?.cancel()
                if (player.playerError != null) player.prepare()
                if (mediaItem?.isTv == true) {
                    // Left over from a song, and the player has no buttons for them on a channel.
                    Karaoke.on.value = false
                    player.setPlaybackSpeed(1f)
                }
                prefetchAhead(player)
                // A new song counts once it actually plays: restoring a queue
                // or queueing music paused is not listening to it.
                recordedKey = null
                if (player.isPlaying) recordIfNew(player)
                refreshLikeButton(player)
                saveQueue(player)
                autoplay(player)
                upgradeCover(player)
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                prefetchAhead(player)
                autoplay(player)
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) recordIfNew(player) else saveQueue(player)
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    retries = 0
                    played = true
                    prefetchAhead(player)
                }
                if (playbackState == Player.STATE_ENDED) songEnded()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) songEnded()
            }
            override fun onPlayerError(error: PlaybackException) = recover(player, error)
            override fun onEvents(p: Player, events: Player.Events) = showOnWidget(p.isPlaying)
        })
        showPicture(player, SettingsStore.current.streamVideo)
        Streams.onResolved = { page, r -> main.post { fillIn(player, page, r) } }

        val openPlayer = PendingIntent.getActivity(
            this, 1,
            Intent(this, MainActivity::class.java).putExtra(EXTRA_OPEN_PLAYER, true)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaLibrarySession.Builder(this, player, object : MediaLibrarySession.Callback {
                override fun onConnect(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                ): MediaSession.ConnectionResult = MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(
                        MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                            .add(SessionCommand(CMD_LIKE, Bundle.EMPTY)).build()
                    )
                    .build()

                override fun onCustomCommand(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    customCommand: SessionCommand,
                    args: Bundle,
                ): ListenableFuture<SessionResult> {
                    if (customCommand.customAction == CMD_LIKE) {
                        session.player.currentMediaItem?.toSong()?.let(MusicStore::toggleLike)
                    }
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }

                // Controllers send items without their playable URI; it travels as the media ID.
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { it.buildUpon().setUri(it.mediaId).build() }.toMutableList()
                )

                // A song picked in the car brings the rest of its list along.
                override fun onSetMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                    startIndex: Int,
                    startPositionMs: Long,
                ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
                    val (list, key) = mediaItems.singleOrNull()?.let { CarMenu.parse(it.mediaId) }
                        ?: return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
                    return answer {
                        val songs = CarMenu.songs(this@PlaybackService, list)
                        MediaSession.MediaItemsWithStartPosition(songs.map { it.toPlayItem().toMediaItem() },
                            songs.indexOfFirst { it.key == key }.coerceAtLeast(0), 0L)
                    }
                }

                override fun onGetLibraryRoot(
                    session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
                ): ListenableFuture<LibraryResult<MediaItem>> = Futures.immediateFuture(
                    if (mayBrowse(session, browser)) LibraryResult.ofItem(CarMenu.folder(CarMenu.ROOT, "Library"), params)
                    else LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED)
                )

                override fun onGetChildren(
                    session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                    page: Int, pageSize: Int, params: LibraryParams?,
                ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
                    if (!mayBrowse(session, browser)) {
                        return Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    return answer {
                        val all = CarMenu.children(this@PlaybackService, parentId)
                        val from = (page.toLong() * pageSize).coerceAtMost(all.size.toLong()).toInt()
                        LibraryResult.ofItemList(all.drop(from).take(pageSize), params)
                    }
                }
            })
            .setSessionActivity(openPlayer)
            .build()
        // The heart in the notification follows likes made anywhere in the app.
        scope.launch { MusicStore.liked.collect { refreshLikeButton(player); showOnWidget(player.isPlaying) } }
        scope.launch {
            SettingsStore.state.map { it.streamVideo }.distinctUntilChanged().drop(1).collect { on -> switchVideo(player, on) }
        }
        scope.launch {
            SleepTimer.stopAt.collectLatest { at ->
                player.pauseAtEndOfMediaItems = at == SleepTimer.END_OF_SONG
                if (at <= 0) return@collectLatest
                while (SystemClock.elapsedRealtime() < at) delay(1000)
                player.pause()
                SleepTimer.stopAt.value = SleepTimer.OFF
            }
        }
    }

    /** A TV channel: live, so never cached. */
    private fun channel(item: MediaItem): MediaSource {
        val headers = item.mediaMetadata.extras?.getBundle(EXTRA_HEADERS) ?: Bundle.EMPTY
        val http = DefaultHttpDataSource.Factory()
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(15_000)
            .setReadTimeoutMs(20_000)
            .setDefaultRequestProperties(headers.keySet().associateWith { headers.getString(it).orEmpty() })
        val sources = if (item.mediaId in plainStreams) ProgressiveMediaSource.Factory(http) else HlsMediaSource.Factory(http)
        return sources.createMediaSource(item)
    }

    /** The service is open to every app, but the user's playlists are only for this one, the car and the system. */
    private fun mayBrowse(session: MediaSession, who: MediaSession.ControllerInfo) =
        who.packageName == packageName || who.isTrusted || session.isAutoCompanionController(who) || session.isAutomotiveController(who)

    private fun <T : Any> answer(find: suspend () -> T): ListenableFuture<T> = SettableFuture.create<T>().also { f ->
        scope.launch {
            try {
                f.set(find())
            } catch (e: Exception) {
                f.setException(e)
            }
        }
    }

    /** The song the sleep timer was waiting for is over, and the player has stopped there. */
    private fun songEnded() {
        SleepTimer.stopAt.compareAndSet(SleepTimer.END_OF_SONG, SleepTimer.OFF)
    }

    private fun showOnWidget(playing: Boolean) {
        val item = session?.player?.currentMediaItem ?: return      // an empty player leaves the last song there
        val m = item.mediaMetadata
        PlayerWidget.show(this, PlayerWidget.Look(m.title?.toString().orEmpty(), m.artist?.toString().orEmpty(),
            m.artworkUri?.toString().orEmpty(), playing, item.toSong()?.let(MusicStore::isLiked) == true))
    }

    private fun recordIfNew(player: Player) {
        val song = player.currentMediaItem?.toSong() ?: return
        if (song.key == recordedKey) return
        recordedKey = song.key
        MusicStore.recordPlay(song)
    }

    private fun refreshLikeButton(player: Player) {
        val song = player.currentMediaItem?.toSong()
        val buttons = if (song == null) emptyList() else listOf(
            CommandButton.Builder(if (MusicStore.isLiked(song)) CommandButton.ICON_HEART_FILLED else CommandButton.ICON_HEART_UNFILLED)
                .setDisplayName(if (MusicStore.isLiked(song)) "Unlike" else "Like")
                .setSessionCommand(SessionCommand(CMD_LIKE, Bundle.EMPTY))
                .setSlots(CommandButton.SLOT_FORWARD_SECONDARY)
                .build()
        )
        session?.setMediaButtonPreferences(buttons)
    }

    /** The queue, so it comes back after a restart. */
    private fun saveQueue(player: Player) {
        val songs = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).toSong() }
        if (songs.isEmpty()) return
        val current = player.currentMediaItem?.toSong()
        // Counted, not looked for: a song can be in the queue twice.
        val index = (0 until player.currentMediaItemIndex).count { player.getMediaItemAt(it).toSong() != null }.coerceAtMost(songs.lastIndex)
        MusicStore.saveQueue(SavedQueue(songs, index, if (current != null) player.currentPosition else 0))
    }

    /** On the last song with autoplay on, queue its radio so the music keeps going. */
    private fun autoplay(player: Player) {
        if (!SettingsStore.current.autoplay || player.mediaItemCount == 0) return
        if (player.currentMediaItemIndex != player.mediaItemCount - 1) return
        val song = player.currentMediaItem?.toSong() ?: return
        if (song.videoId == null || radioSeed == song.key) return
        radioSeed = song.key
        scope.launch {
            val queued = (0 until player.mediaItemCount).mapNotNull { player.getMediaItemAt(it).toSong()?.key }.toSet()
            val more = runCatching { Tracks.radioFor(song, queued + MusicStore.recentlyHeardKeys()) }.getOrDefault(emptyList())
            if (more.isNotEmpty() && player.currentMediaItem?.toSong()?.key == song.key) {
                player.addMediaItems(more.take(25).map { it.toPlayItem().toMediaItem() })
            }
        }
    }

    /** Look up the next two streamed songs once this one plays: all at once, YouTube refuses more and this one starts later. */
    private fun prefetchAhead(player: Player) {
        if (player.mediaItemCount == 0) return
        relinked.retainAll(setOfNotNull(player.currentMediaItem?.let { Streams.pageUrlOf(it.mediaId) }))
        val start = player.currentMediaItemIndex
        val ahead = if (player.playbackState == Player.STATE_READY) 2 else 0
        val pages = (start..minOf(start + ahead, player.mediaItemCount - 1))
            .mapNotNull { Streams.pageUrlOf(player.getMediaItemAt(it).mediaId) }
        Streams.prefetch(pages, pages.filter(::wantsPicture).toSet())
    }

    private fun wantsPicture(page: String) =
        SettingsStore.current.streamVideo && Backup.hasPicture(page) && page !in soundOnly

    /**
     * A stream link YouTube stopped accepting (403/410) is looked up again and
     * playback carries on from the same second. A bad connection, or YouTube turning
     * everyone away for a moment, is waited out,
     * as the next song would fail too; a song that cannot be found at all is
     * skipped, as a music app would.
     */
    private fun recover(player: ExoPlayer, error: PlaybackException) {
        val item = player.currentMediaItem ?: return
        if (item.isTv) return recoverChannel(player, item, error)
        val page = Streams.pageUrlOf(item.mediaId) ?: return skip(player, item, error)   // a file, perhaps moved or deleted
        val http = generateSequence(error as Throwable) { it.cause }
            .filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()
        if (http != null && http.responseCode in setOf(403, 410)) {
            Streams.invalidate(page)
            if (relinked.add(page)) {
                player.prepare()        // carries on if it was playing; a paused song stays paused
                return
            }
        }
        val onlyPicture = wantsPicture(page) && generateSequence(error as Throwable) { it.cause }.any { it is Streams.NoPicture }
        val turnedAway = says(error, Ytdlp.TURNED_AWAY)
        if (!onlyPicture && (isNetworkTrouble(error) || turnedAway)) return retryLater(player, turnedAway)
        // The picture may be what failed: try the song again with sound only before skipping it.
        if (wantsPicture(page)) {
            soundOnly += page
            Log.w("PlaybackService", "Playing $page as sound only after: ${error.errorCodeName}")
            Toast.makeText(this, "The video would not load, so this is playing as audio", Toast.LENGTH_SHORT).show()
            val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
            player.setMediaItems(items, player.currentMediaItemIndex, player.currentPosition)
            player.prepare()
            return
        }
        skip(player, item, error)
    }

    /**
     * A channel is joined again where that can help. For the rest, the player screen says it can't be
     * reached, as what follows in the queue was not asked for.
     */
    private fun recoverChannel(player: ExoPlayer, item: MediaItem, error: PlaybackException) {
        when {
            // Paused for too long, the channel has moved on: join it where it is now.
            error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW -> {
                player.seekToDefaultPosition()
                player.prepare()
            }
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED && plainStreams.add(item.mediaId) -> {
                val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
                player.setMediaItems(items, player.currentMediaItemIndex, C.TIME_UNSET)
                player.prepare()
            }
            // Neither: perhaps a Wi-Fi's sign-in page. Chosen again, it is tried as a list again.
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED -> plainStreams -= item.mediaId
            // 2xxx are the errors of the connection.
            played && error.errorCode in 2000..2999 -> retryLater(player)
        }
    }

    /** Tries again after a wait. Out of tries, the player screen keeps showing the error with its Try again button. */
    private fun retryLater(player: ExoPlayer, turnedAway: Boolean = false) {
        retry?.cancel()
        if (retries >= (if (turnedAway) TURNED_AWAY_RETRIES else NETWORK_RETRIES)) return
        retry = scope.launch {
            delay(if (turnedAway) TURNED_AWAY_WAIT_MS else 2_000L shl retries)
            retries++
            // Not after Try again or a new queue; prepare alone leaves a paused song paused.
            if (player.playerError != null) player.prepare()
        }
    }

    /**
     * Goes on to the next song. After a few failures in a row the fault is not the songs': it stops
     * there, and the player screen shows the error with its Try again button.
     */
    private fun skip(player: ExoPlayer, item: MediaItem, error: PlaybackException) {
        Log.w("PlaybackService", "Could not play ${item.mediaId}", error)
        if (player.currentPosition > 1000) failed = 0      // it did play for a while
        if (++failed >= MAX_FAILED) {
            failed = 0
            return
        }
        val title = item.mediaMetadata.title?.toString().orEmpty().ifEmpty { "That song" }
        if (player.hasNextMediaItem()) {
            Toast.makeText(this, "Couldn't play “$title” — skipped", Toast.LENGTH_SHORT).show()
            player.seekToNextMediaItem()
            player.prepare()
        }
    }

    private fun isNetworkTrouble(error: PlaybackException) =
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
            says(error, Ytdlp.NETWORK_TROUBLE)

    private fun says(error: PlaybackException, what: Regex) =
        generateSequence(error as Throwable) { it.cause }.any { what.containsMatchIn(it.message.orEmpty()) }

    /** Titles, artists and artwork found by a lookup go onto the songs that lacked them. */
    private fun fillIn(player: ExoPlayer, page: String, r: Streams.Resolved) {
        for (i in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(i)
            if (Streams.pageUrlOf(item.mediaId) != page) continue
            val m = item.mediaMetadata
            val title = m.title?.toString().orEmpty()
            val needsTitle = title.isEmpty() || title.startsWith("http")
            val needsArtist = m.artist.isNullOrEmpty() && r.artist.isNotEmpty()
            val needsArt = m.artworkUri == null && r.thumbnail.startsWith("http")
            if (!needsTitle && !needsArtist && !needsArt) continue
            val meta = m.buildUpon()
                .setTitle(if (needsTitle) r.title.ifEmpty { title } else title)
                .setArtist(if (needsArtist) r.artist else m.artist)
                .setArtworkUri(if (needsArt) Uri.parse(r.thumbnail) else m.artworkUri)
                .setDurationMs(r.duration?.let { (it * 1000).toLong() } ?: m.durationMs)
                .build()
            player.replaceMediaItem(i, item.buildUpon().setMediaMetadata(meta).build())
        }
        upgradeCover(player)
    }

    /** Swaps a YouTube video frame, or a file's missing cover, for the song's real album cover when one is found. */
    private fun upgradeCover(player: Player) {
        val item = player.currentMediaItem ?: return
        val song = item.toSong() ?: return
        if (!SongInfo.needsCover(song.artwork) || song.title.isEmpty() || song.title.startsWith("http")) return
        if (song.mime.startsWith("video/")) return
        scope.launch {
            if (song.local && Library.thumbnail(this@PlaybackService, Uri.parse(song.pageUrl), audio = true) != null) return@launch
            val length = song.durationSec ?: player.duration.takeIf { it > 0 && player.currentMediaItem?.mediaId == item.mediaId }?.div(1000.0)
            val cover = withContext(Dispatchers.IO) { SongInfo.cover(song.artist, song.title, length) } ?: return@launch
            for (i in 0 until player.mediaItemCount) {
                val it = player.getMediaItemAt(i)
                if (it.mediaId != item.mediaId) continue
                val meta = it.mediaMetadata.buildUpon().setArtworkUri(Uri.parse(cover)).build()
                player.replaceMediaItem(i, it.buildUpon().setMediaMetadata(meta).build())
            }
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    // Swiping the app away stops playback unless something is actually playing.
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    /** Audio mode drops the picture's track, which also stops its download. */
    private fun showPicture(player: ExoPlayer, on: Boolean) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, !on).build()
    }

    /**
     * Audio or Video chosen in the player; it holds for every song and file until changed.
     * Video rebuilds a streamed queue, as songs queued in Audio have no picture to turn on.
     */
    private fun switchVideo(player: ExoPlayer, on: Boolean) {
        showPicture(player, on)
        if (!on) return
        soundOnly.clear()   // asking for the picture again is worth another try
        if (player.mediaItemCount == 0 || player.currentMediaItem?.let { Streams.pageUrlOf(it.mediaId) } == null) return
        val items = (0 until player.mediaItemCount).map(player::getMediaItemAt)
        player.setMediaItems(items, player.currentMediaItemIndex, player.currentPosition)
        player.prepare()
    }

    override fun onDestroy() {
        Streams.onResolved = null
        SleepTimer.stopAt.value = SleepTimer.OFF
        showOnWidget(playing = false)
        session?.player?.let(::saveQueue)
        scope.cancel()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}

/** The UI's handle on the player: a MediaController bound to [PlaybackService]. */
object PlayerConnection {
    private val _controller = MutableStateFlow<MediaController?>(null)
    val controller: StateFlow<MediaController?> = _controller.asStateFlow()
    private var future: ListenableFuture<MediaController>? = null
    private var pending: ((MediaController) -> Unit)? = null

    @androidx.annotation.OptIn(UnstableApi::class)
    fun connect(context: Context) {
        if (future != null) return
        val app = context.applicationContext
        val token = SessionToken(app, ComponentName(app, PlaybackService::class.java))
        val f = MediaController.Builder(app, token).buildAsync()
        future = f
        f.addListener({
            val c = runCatching { f.get() }.getOrNull()
            if (future !== f) return@addListener        // let go of meanwhile
            _controller.value = c
            if (c == null) {
                future = null       // so the next tap connects again
            } else {
                val action = pending
                pending = null
                if (action != null) action(c) else restore(c)
            }
        }, ContextCompat.getMainExecutor(app))
    }

    private var restored = false

    /** Once per launch, an empty player gets back the queue it had, paused where it stopped. */
    private fun restore(c: MediaController) {
        if (restored) return
        restored = true
        restoreQueue(c)
    }

    /** Gives an empty player the queue it had last. */
    fun restoreQueue(c: MediaController) {
        val q = MusicStore.savedQueue.value ?: return
        if (c.mediaItemCount > 0) return
        c.setMediaItems(q.songs.map { it.toPlayItem().toMediaItem() }, q.index.coerceIn(q.songs.indices), q.positionMs)
        c.prepare()
    }

    // Outlives any one screen, so a radio started from a menu still arrives.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Play [song] now, then line up its radio behind it. */
    fun startRadio(context: Context, song: Song) {
        play(context, listOf(song.toPlayItem()))
        scope.launch {
            val more = runCatching { Tracks.radioFor(song, setOf(song.key)) }.getOrDefault(emptyList())
            if (more.isNotEmpty()) enqueue(context, more.take(25).map { it.toPlayItem() })
        }
    }

    fun disconnect() {
        future?.let { MediaController.releaseFuture(it) }
        future = null
        _controller.value = null
    }

    private fun withController(context: Context, action: (MediaController) -> Unit) {
        val c = _controller.value
        if (c != null) action(c) else {
            pending = action
            connect(context)
        }
    }

    /** Replace the queue with [items] and start at [start], [positionMs] into it. */
    fun play(context: Context, items: List<PlayItem>, start: Int = 0, positionMs: Long = 0) {
        if (items.isEmpty()) return
        restored = true
        withController(context) { c ->
            c.setMediaItems(items.map { it.toMediaItem() }, start.coerceIn(items.indices), positionMs)
            c.prepare()
            c.play()
        }
    }

    /** Put [items] right after the current song; plays them if nothing is playing. */
    fun playNext(context: Context, items: List<PlayItem>) {
        if (items.isEmpty()) return
        withController(context) { c ->
            if (c.mediaItemCount == 0) {
                c.setMediaItems(items.map { it.toMediaItem() }); c.prepare(); c.play()
            } else {
                c.addMediaItems(c.currentMediaItemIndex + 1, items.map { it.toMediaItem() })
            }
        }
    }

    /** Add [items] to the end of the queue; plays them if nothing is playing. */
    fun enqueue(context: Context, items: List<PlayItem>) {
        if (items.isEmpty()) return
        withController(context) { c ->
            val wasEmpty = c.mediaItemCount == 0
            c.addMediaItems(items.map { it.toMediaItem() })
            if (wasEmpty) { c.prepare(); c.play() }
        }
    }
}
