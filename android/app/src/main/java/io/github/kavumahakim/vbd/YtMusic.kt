package io.github.kavumahakim.vbd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * YouTube Music's own web API (InnerTube), for song search and radio.
 *
 * It answers in about a second with artist, album, length and cover, where
 * yt-dlp's search takes several and returns titles only. It is not a public
 * API and can change; stream links still come from yt-dlp, and radio falls
 * back to yt-dlp's Mix playlists when this fails.
 */
object YtMusic {
    private const val BASE = "https://music.youtube.com/youtubei/v1/"
    // Generic browser client string: nothing here identifies the person using the app.
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"
    private const val CLIENT_VERSION = "1.20241127.01.00"
    /** The search filter the web client sends for its "Songs" chip. */
    private const val SONGS_FILTER = "EgWKAQIIAWoMEA4QChADEAQQCRAF"
    /** The one for its "Featured playlists" chip. */
    private const val PLAYLISTS_FILTER = "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU="
    private const val REFUSED_PAUSE_MS = 5 * 60_000L
    @Volatile private var refusedUntil = 0L
    private val VERSIONS = Regex("\\b(live|acoustic|remix|mix|extended|instrumental|karaoke|cover|slowed|sped up|nightcore)\\b")
    private val GUESTS = Regex("\\s*[(\\[](feat|ft|with)\\b[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val DURATION = Regex("^\\d+(?::\\d{2}){1,2}$")

    suspend fun searchSongs(query: String): List<Song> = withContext(Dispatchers.IO) { songs(query, waitMs = 8_000) }

    private fun songs(query: String, waitMs: Int = 20_000): List<Song> =
        find(post("search", JSONObject().put("query", query).put("params", SONGS_FILTER), waitMs), "musicResponsiveListItemRenderer")
            .mapNotNull(::songFromListItem)

    /**
     * The song "artist title" names, or null when none of the first results is it. Asked twice:
     * commas and "(with …)" throw the search off, so the full words are only the second try. A refusal, which takes many seconds to
     * arrive, throws and keeps this from asking again for a while: songs must not each wait for one. Blocking.
     */
    fun findSong(query: String): Song? {
        if (System.currentTimeMillis() < refusedUntil) throw IOException("YouTube Music is refusing searches for now")
        fun ask(words: String) = songs(words, waitMs = 5_000).take(5).firstOrNull { isMatch(it.title, it.artist, query) }
        return try {
            ask(plainWords(query)) ?: ask(query)
        } catch (e: IOException) {
            refusedUntil = System.currentTimeMillis() + REFUSED_PAUSE_MS
            throw e
        }
    }

    internal fun plainWords(query: String): String =
        query.replace(GUESTS, "").replace(Regex("[^\\p{L}\\p{M}\\p{N}\\s'’.&$-]"), " ").trim().replace(Regex("\\s+"), " ").ifEmpty { query }

    /** The search always answers with something, so a song it lacks would come back as another one. */
    internal fun isMatch(title: String, artist: String, query: String): Boolean {
        fun versions(s: String) = VERSIONS.findAll(s.lowercase()).map { it.value }.toSet()
        val wanted = SongInfo.norm(query)
        val (singer, song) = SongInfo.terms(artist, title)
        val name = SongInfo.norm(song)
        return name.isNotEmpty() && name in wanted && versions("$artist $title") == versions(query) &&
            (artist.split(",", "&", " x ", " and ") + singer).map(SongInfo::norm).any { it.isNotEmpty() && it in wanted }
    }

    /** Up to 50 songs that go with [videoId], the song itself first. */
    suspend fun radio(videoId: String): List<Song> = withContext(Dispatchers.IO) {
        val data = post("next", JSONObject().put("videoId", videoId).put("playlistId", "RDAMVM$videoId")
            .put("isAudioOnly", true))
        find(data, "playlistPanelVideoRenderer").mapNotNull { p ->
            val id = p.str("videoId").ifEmpty { return@mapNotNull null }
            Song.music(
                id,
                title = text(p.optJSONObject("title")),
                artist = text(p.optJSONObject("shortBylineText")),
                artwork = bigThumbnail(p.optJSONObject("thumbnail")?.optJSONArray("thumbnails")),
                durationSec = parseDuration(text(p.optJSONObject("lengthText"))),
            )
        }
    }

    /** One of YouTube Music's own playlists or an album, as yt-dlp would list it. [limit] 0 takes it all. Blocking. */
    fun playlist(listId: String, limit: Int): Playlists.Listing {
        val data = post("browse", JSONObject().put("browseId", "VL$listId"))
        val name = text(find(data, "musicResponsiveHeaderRenderer").firstOrNull()?.optJSONObject("title"))
            .ifEmpty { data.optJSONObject("microformat")?.optJSONObject("microformatDataRenderer")?.str("title").orEmpty() }
        val shelf = find(data, "musicPlaylistShelfRenderer").firstOrNull()
        // A longer list goes on in further pages, which yt-dlp follows.
        if (shelf != null && find(shelf, "continuationItemRenderer").isNotEmpty() && limit !in 1..100) throw IOException("The list has more pages")
        val rows = find(shelf, "musicResponsiveListItemRenderer")
        val songs = rows.mapNotNull(::songFromListItem)
        // An album has no heading of its own here, but every song names it.
        val album = text(rows.firstOrNull()?.let(::columns)?.getOrNull(2))
        val entries = (if (limit > 0) songs.take(limit) else songs).map {
            JSONObject().put("id", it.videoId).put("url", it.pageUrl).put("title", it.title).put("channel", it.artist).put("thumbnail", it.artwork)
                .put("duration", it.durationSec ?: JSONObject.NULL)
        }
        return Playlists.Listing(true, name.ifEmpty { album }.ifEmpty { "Playlist" }, entries, JSONObject())
    }

    /** Playlists YouTube Music's editors made that match [query]. Blocking. */
    fun searchPlaylists(query: String): List<Discover.Pick> =
        find(post("search", JSONObject().put("query", query).put("params", PLAYLISTS_FILTER)), "musicResponsiveListItemRenderer")
            .mapNotNull { item ->
                pick(item.optJSONObject("navigationEndpoint"), columns(item).firstOrNull(), thumbnails(item.optJSONObject("thumbnail")))
            }

    /** The chart playlists for the country the phone is in. Blocking. */
    fun charts(): List<Discover.Pick> =
        find(post("browse", JSONObject().put("browseId", "FEmusic_charts")), "musicTwoRowItemRenderer").mapNotNull { item ->
            pick(item.optJSONObject("navigationEndpoint"), item.optJSONObject("title"), thumbnails(item.optJSONObject("thumbnailRenderer")))
        }

    // ---------------------------------------------------------------- parsing

    private fun pick(endpoint: JSONObject?, title: JSONObject?, thumbs: JSONArray?): Discover.Pick? {
        val id = endpoint?.optJSONObject("browseEndpoint")?.str("browseId").orEmpty()
        // "VL" and a list ID: anything else is an artist or an album page.
        if (!id.startsWith("VL") || text(title).isEmpty()) return null
        return Discover.Pick(text(title), "YouTube Music", bigThumbnail(thumbs), "https://music.youtube.com/playlist?list=${id.drop(2)}")
    }

    private fun columns(item: JSONObject) = item.optJSONArray("flexColumns")?.objects().orEmpty()
        .map { it.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text") }

    private fun thumbnails(o: JSONObject?) =
        o?.optJSONObject("musicThumbnailRenderer")?.optJSONObject("thumbnail")?.optJSONArray("thumbnails")

    private fun songFromListItem(item: JSONObject): Song? {
        val id = item.optJSONObject("playlistItemData")?.str("videoId")?.ifEmpty { null } ?: return null
        val columns = columns(item)
        val title = text(columns.getOrNull(0)).ifEmpty { return null }
        // "Artist • Album • 3:05": the artist is everything before the first dot.
        val parts = text(columns.getOrNull(1)).split(" • ").map { it.trim() }
        // Search puts the length after the artist; a playlist has a column of its own for it.
        val duration = parts.lastOrNull { DURATION.matches(it) } ?: text(item.optJSONArray("fixedColumns")?.optJSONObject(0)
            ?.optJSONObject("musicResponsiveListItemFixedColumnRenderer")?.optJSONObject("text"))
        return Song.music(id, title, parts.firstOrNull().orEmpty(), bigThumbnail(thumbnails(item.optJSONObject("thumbnail"))),
            parseDuration(duration))
    }

    private fun text(o: JSONObject?): String =
        o?.optJSONArray("runs")?.objects()?.joinToString("") { it.str("text") } ?: o?.str("simpleText").orEmpty()

    /** Covers come at 60 px; the URL's size suffix can ask for a sharper one. */
    private fun bigThumbnail(thumbs: JSONArray?): String {
        val url = thumbs?.objects()?.lastOrNull()?.str("url").orEmpty()
        return url.replace(Regex("=w\\d+-h\\d+"), "=w544-h544").replace(Regex("=s\\d+$"), "=s544")
    }

    private fun parseDuration(text: String?): Double? {
        if (text.isNullOrEmpty() || !DURATION.matches(text)) return null
        return text.split(":").fold(0.0) { acc, part -> acc * 60 + part.toDouble() }
    }

    /** Every object stored under [key], anywhere in the response. */
    private fun find(root: Any?, key: String): List<JSONObject> {
        val out = mutableListOf<JSONObject>()
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> o.keys().forEach { k ->
                    val v = o.opt(k)
                    if (k == key && v is JSONObject) out += v else walk(v)
                }
                is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
            }
        }
        walk(root)
        return out
    }

    private fun post(endpoint: String, body: JSONObject, waitMs: Int = 20_000): JSONObject {
        body.put("context", JSONObject().put("client", JSONObject()
            .put("clientName", "WEB_REMIX").put("clientVersion", CLIENT_VERSION).put("hl", "en").put("gl", "US")))
        val conn = URL("$BASE$endpoint?prettyPrint=false").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = waitMs
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Origin", "https://music.youtube.com")
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            if (conn.responseCode !in 200..299) throw IOException("YouTube Music answered HTTP ${conn.responseCode}")
            return JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }
}
