package io.github.kavumahakim.vbd

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import android.content.Context
import android.util.Log
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException

/** What a playlist, channel or album link holds, read without downloading anything. */
object Playlists {
    class Listing(val isPlaylist: Boolean, val title: String, val entries: List<JSONObject>, val root: JSONObject)

    /** A Mix never ends, so "all of it" means this many. */
    private const val MIX_SIZE = 50
    /** What YouTube calls the entries that can no longer be played. */
    private val GONE = setOf("[Private video]", "[Deleted video]")

    /**
     * Blocking. [limit] caps how many videos are taken; 0 takes them all.
     * YouTube playlists are read in-process first, which takes a second or two where yt-dlp
     * has to start Python; yt-dlp reads everything else and whatever that cannot.
     */
    fun read(url: String, limit: Int): Listing {
        val page = Ytdlp.playlistPage(url)
        val cap = if (limit == 0 && Ytdlp.isMix(url)) MIX_SIZE else limit
        val listing = (if (Backup.handlesPlaylist(page)) inProcess(page, cap) else null) ?: ytdlpRead(page, cap)
        return Listing(listing.isPlaylist, listing.title, listing.entries.filter { it.str("title") !in GONE }, listing.root)
    }

    /** Null when it cannot be read here, so yt-dlp gets its turn. */
    private fun inProcess(page: String, limit: Int): Listing? = try {
        // NewPipe takes YouTube Music's own lists for endless mixes.
        val musicList = Ytdlp.musicListId(page)
        val listing = if (musicList != null) YtMusic.playlist(musicList, limit) else Backup.playlist(page, limit)
        listing.takeIf { it.entries.isNotEmpty() }
    } catch (e: Exception) {
        Log.w("Playlists", "Could not read $page in-process, trying yt-dlp: ${e.message}")
        null
    }

    private fun ytdlpRead(url: String, limit: Int): Listing {
        val root = flatInfo(url, limit)
        val top = root.optJSONArray("entries")?.objects()
        if (root.str("_type") != "playlist" || top == null) return Listing(false, root.str("title"), emptyList(), root)
        val found = mutableListOf<JSONObject>()
        fun collect(items: List<JSONObject>, depth: Int) {
            for (entry in items) {
                if (limit > 0 && found.size >= limit) return
                val nested = entry.optJSONArray("entries")
                when {
                    nested != null -> collect(nested.objects(), depth + 1)
                    // A channel link lists its tabs (Videos, Shorts, Live) as links of their own.
                    entry.str("ie_key") == "YoutubeTab" && depth == 0 -> {
                        val tab = flatInfo(entryUrl(entry), if (limit > 0) limit - found.size else 0)
                        collect(tab.optJSONArray("entries")?.objects().orEmpty(), depth + 1)
                    }
                    entryUrl(entry).isNotEmpty() -> found += entry
                }
            }
        }
        collect(top, 0)
        return Listing(true, root.str("title").ifEmpty { root.str("id") }, found, root)
    }

    /** What one list page holds, such as a search for channels, without opening what it links to. */
    fun flat(url: String, limit: Int): List<JSONObject> = flatInfo(url, limit).optJSONArray("entries")?.objects().orEmpty()

    private fun flatInfo(url: String, limit: Int): JSONObject {
        runBlocking { Engine.await() }
        val request = YoutubeDLRequest(url).addOption("--flat-playlist").addOption("-J")
        if (limit > 0) request.addOption("--playlist-end", limit)
        val out = Engine.usingYtdlp { YoutubeDL.getInstance().execute(request) }.out
        val json = out.lines().lastOrNull { it.startsWith("{") } ?: throw YoutubeDLException("yt-dlp could not read that link.")
        return JSONObject(json)
    }
}

/** Turns pasted or shared links into songs to stream. */
object Tracks {
    /**
     * Spotify links become their tracks (matched on YouTube or SoundCloud),
     * playlists and channels their videos, and any other link one song whose
     * title is filled in once it has been looked up.
     */
    suspend fun fromLinks(text: String, settings: Settings): List<PlayItem> = withContext(Dispatchers.IO) {
        Engine.await()
        val out = mutableListOf<PlayItem>()
        var firstError: String? = null
        for (link in Ytdlp.extractLinks(text)) {
            try {
                out += when {
                    Spotify.looksLike(link) -> Spotify.tracks(link, settings.playlistLimit).second.map {
                        // Streams always come from YouTube: SoundCloud only offers HLS now.
                        PlayItem.stream(it.searchUrl("ytsearch"), it.title, it.artist, it.artwork)
                    }
                    Ytdlp.looksLikePlaylist(link) -> {
                        val listing = Playlists.read(link, settings.playlistLimit)
                        if (!listing.isPlaylist) {
                            listOf(PlayItem.stream(link, listing.title, artwork = bestThumbnail(listing.root)))
                        } else {
                            listing.entries.map {
                                PlayItem.stream(entryUrl(it), it.str("title"), listing.title, bestThumbnail(it))
                            }
                        }
                    }
                    else -> listOf(PlayItem.stream(link, Streams.known(link)?.title.orEmpty()))
                }
            } catch (e: YoutubeDLException) {
                firstError = firstError ?: Ytdlp.cleanError(e.message.orEmpty())
            } catch (e: Spotify.SpotifyException) {
                firstError = firstError ?: e.message
            }
        }
        // One bad link in a batch should not stop the rest from playing.
        if (out.isEmpty() && firstError != null) throw IOException(firstError)
        out
    }

    /**
     * Songs that go with [song] for radio: YouTube Music's own radio when it
     * answers, else yt-dlp's reading of YouTube's Mix playlist. [skip] holds
     * song keys to leave out (already queued, or heard a moment ago).
     */
    suspend fun radioFor(song: Song, skip: Set<String> = emptySet()): List<Song> = withContext(Dispatchers.IO) {
        val id = song.videoId ?: return@withContext emptyList()
        val found = runCatching { YtMusic.radio(id) }.getOrNull()?.takeIf { it.size > 1 } ?: run {
            Engine.await()
            Playlists.read("https://www.youtube.com/watch?v=$id&list=RD$id", 30).entries.map {
                Song(entryUrl(it), it.str("title"), it.str("channel").ifEmpty { it.str("uploader") }, bestThumbnail(it),
                    it.numOrNull("duration"))
            }
        }
        found.filter { it.key != song.key && it.key !in skip }.distinctBy { it.key }
    }

    /** A Spotify or YouTube playlist link as (its name, its songs), for importing as a playlist. [early] gets the songs while their covers are still being found. */
    suspend fun importLink(text: String, early: (List<Song>) -> Unit = {}): Pair<String, List<Song>> = withContext(Dispatchers.IO) {
        // Share sheets often add words around the link.
        val link = Ytdlp.extractLinks(text).firstOrNull() ?: throw IOException("That is not a link.")
        try {
            if (Spotify.looksLike(link)) {
                val (name, tracks) = Spotify.tracks(link)
                val songs = tracks.map {
                    Song(it.searchUrl("ytsearch"), it.title, it.artist, if (SongInfo.isPlaylistPicture(it.artwork)) "" else it.artwork, it.durationSec)
                }
                if (songs.none { it.artwork.isEmpty() }) return@withContext name to songs
                early(songs)
                name to songs.zip(Spotify.covers(tracks)) { song, cover -> song.copy(artwork = cover) }
            } else {
                val listing = Playlists.read(link, 0)
                if (!listing.isPlaylist) throw IOException("That link is a single video, not a playlist.")
                listing.title to listing.entries.map {
                    Song(entryUrl(it), it.str("title"), it.str("channel").ifEmpty { it.str("uploader") },
                        bestThumbnail(it), it.numOrNull("duration"))
                }
            }
        } catch (e: YoutubeDLException) {
            val reason = Ytdlp.cleanError(e.message.orEmpty())
            throw IOException(if (HIDDEN_LIST.containsMatchIn(reason))
                "YouTube won't show that playlist. If it is yours, set it to Public or Unlisted first." else reason)
        } catch (e: Spotify.SpotifyException) {
            throw IOException(e.message)
        }
    }

    private val HIDDEN_LIST = Regex("playlist does not exist|playlist is private|private playlist", RegexOption.IGNORE_CASE)

    fun fromSearch(results: List<SearchResult>): List<PlayItem> =
        results.map { PlayItem.stream(it.url, it.title, it.uploader, it.thumbnail) }
}

/** Brings a playlist in from a link. It outlives the screen it was started from, so leaving Library does not stop it. */
object PlaylistImport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    fun start(context: Context, link: String) {
        if (_busy.value) return
        _busy.value = true
        val app = context.applicationContext
        scope.launch {
            val message = try {
                val (name, songs) = Tracks.importLink(link)
                if (songs.isEmpty()) "That playlist has no songs that can be played."
                else "Imported ${songs.size} songs into ${MusicStore.createPlaylist(name, songs).name}" +
                    if (Spotify.looksLike(link) && songs.size == Spotify.MAX_LISTED) ". Spotify shares only a playlist's first ${songs.size}." else ""
            } catch (e: Exception) {
                "Couldn't import: ${e.message}"
            }
            _busy.value = false
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
        }
    }
}
