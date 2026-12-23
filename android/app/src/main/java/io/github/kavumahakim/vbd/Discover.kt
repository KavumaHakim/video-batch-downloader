package io.github.kavumahakim.vbd

import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Playlists worth trying: charts, and ones that go with what the user searches for and plays.
 * Searches and history stay on the phone; only the words searched for go to YouTube Music, and an
 * artist and title to iTunes for the genre, as both already do for search and album covers.
 */
object Discover {
    /** A playlist somewhere else; [link] is what [Tracks.importLink] opens. */
    data class Pick(val title: String, val source: String, val artwork: String, val link: String)

    data class Shelves(val forYou: List<Pick> = emptyList(), val trending: List<Pick> = emptyList())

    private const val FRESH_MS = 6 * 60 * 60 * 1000L
    private const val TOP_HITS = "37i9dQZF1DXcBWIGoYBM5M"
    private const val TOP_50 = "37i9dQZEVXbMDoHDwVN2tF"

    // shortcut: Spotify has no open search, so its editors' best-known list for each genre is named
    // here; add a line when a genre people play is missing. The first match wins.
    private val SPOTIFY_GENRES = listOf(
        Regex("afro|africa|amapiano") to "37i9dQZF1DWYkaDif7Ztbp",
        Regex("hip.?hop|\\brap\\b|trap") to "37i9dQZF1DX0XUsuxWHRQd",
        Regex("r&b|rnb|soul") to "37i9dQZF1DX4SBhb3fqCJd",
        Regex("k-?pop") to "37i9dQZF1DX9tPFwDMOaN1",
        Regex("latin|reggaeton|urbano") to "37i9dQZF1DX10zKzsJ2jva",
        Regex("reggae|dancehall") to "37i9dQZF1DXan38dNVDdl4",
        Regex("gospel|christian") to "37i9dQZF1DXcb6CQIjdqKy",
        Regex("country") to "37i9dQZF1DX1lVhptIYRda",
        Regex("jazz") to "37i9dQZF1DWV7EzJMK2FUI",
        Regex("classical|piano") to "37i9dQZF1DWWEJlAGA9gs0",
        Regex("dance|electronic|house|edm") to "37i9dQZF1DX4dyzvuaRJ0n",
        Regex("rock|metal|punk") to "37i9dQZF1DWXRqgorJj26U",
        Regex("\\bpop\\b") to "37i9dQZF1DWXti3N4Wp5xy",
    )

    private val _shelves = MutableStateFlow(Shelves())
    val shelves: StateFlow<Shelves> = _shelves.asStateFlow()
    private var madeFrom: List<String>? = null
    private var madeAt = 0L

    fun spotifyListFor(genre: String): String? =
        genre.lowercase().let { g -> SPOTIFY_GENRES.firstOrNull { it.first.containsMatchIn(g) }?.second }

    /** Fills [shelves] unless they are recent and nothing new has been searched for. Offline keeps what is there. */
    suspend fun refresh() {
        val searches = MusicStore.searches.value.take(2)
        val played = MusicStore.topPlayed(3)
        val seeds = searches + played.map { it.key }
        if (seeds == madeFrom && _shelves.value.trending.isNotEmpty() && SystemClock.elapsedRealtime() - madeAt < FRESH_MS) return
        coroutineScope {
            val charts = ask { YtMusic.charts() }
            val top = listOf(TOP_HITS, TOP_50).map { id -> ask { listOf(spotify(id)) } }
            val genres = (searches.map { "" to it } + played.map { it.artist to it.title })
                .map { (artist, title) -> ask { listOfNotNull(SongInfo.genre(artist, title)) } }.awaitAll().flatten()
                .groupBy { it }.entries.sortedByDescending { it.value.size }.map { it.key }.take(3)
            // The words themselves may name a genre: "afrobeats 2026".
            val lists = (searches + genres).mapNotNull(::spotifyListFor).distinct().take(3)
            val fromSpotify = lists.map { id -> ask { listOf(spotify(id)) } }
            val fromYouTube = (searches + genres).distinct().map { q -> ask { YtMusic.searchPlaylists(q).take(4) } }
            val trending = (top.awaitAll().flatten() + charts.await()).distinctBy { it.link }
            // One from each in turn, so no single search fills the row.
            val columns = fromYouTube.awaitAll() + listOf(fromSpotify.awaitAll().flatten())
            val forYou = (0 until (columns.maxOfOrNull { it.size } ?: 0)).flatMap { i -> columns.mapNotNull { it.getOrNull(i) } }
                .distinctBy { it.link }.filter { p -> trending.none { it.link == p.link } }.take(12)
            if (trending.isEmpty() && forYou.isEmpty()) return@coroutineScope
            _shelves.value = Shelves(forYou, trending)
            madeFrom = seeds
            madeAt = SystemClock.elapsedRealtime()
        }
    }

    /** One source that does not answer only leaves its playlists out. */
    private fun <T> CoroutineScope.ask(find: () -> List<T>) = async(Dispatchers.IO) { runCatching(find).getOrDefault(emptyList()) }

    private fun spotify(id: String): Pick {
        val link = "https://open.spotify.com/playlist/$id"
        val (name, tracks) = Spotify.tracks(link, 1)
        return Pick(name, "Spotify", tracks.first().artwork, link)
    }
}
