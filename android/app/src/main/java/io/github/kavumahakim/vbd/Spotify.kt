package io.github.kavumahakim.vbd

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.abs

/**
 * Reading track lists off Spotify links, without an account or API key.
 *
 * Spotify's audio is DRM-protected and yt-dlp cannot download it. What the
 * public embed page does give us is the track titles and artists; those become
 * search queries so the matching track is fetched from YouTube or SoundCloud.
 * Port of the desktop app's spotify.py.
 */
object Spotify {
    private val LINK = Regex(
        "^https?://(?:open|play)\\.spotify\\.com/(?:intl-[a-z]{2,5}(?:-[a-z]+)?/)?" +
            "(track|album|playlist|artist|show|episode)/([A-Za-z0-9]+)",
        RegexOption.IGNORE_CASE,
    )
    private val NEXT_DATA = Regex("<script id=\"__NEXT_DATA__\"[^>]*>(.*?)</script>", RegexOption.DOT_MATCHES_ALL)
    /** What the Spotify app's own Share button may give instead: a short link to the real one. */
    private val SHORT_LINK = Regex("^https?://(?:spotify\\.link|spotify\\.app\\.link)/\\w+", RegexOption.IGNORE_CASE)
    /** The embed page lists no more songs than this, however long the playlist. */
    const val MAX_LISTED = 100
    // Generic client string: nothing here identifies the person running the app.
    private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
        "(KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"

    class SpotifyException(message: String) : Exception(message)

    data class Track(val title: String, val artist: String, val artwork: String, val durationSec: Double? = null, val uri: String = "") {
        val label: String get() = if (artist.isNotEmpty()) "$artist — $title" else title
        fun searchUrl(prefix: String): String =
            "${prefix}1:" + "$artist $title".replace(Regex("\\s+"), " ").trim()
    }

    fun looksLike(url: String) = LINK.containsMatchIn(url.trim()) || SHORT_LINK.containsMatchIn(url.trim())

    /** (collection name, tracks) for a Spotify link. Blocking: call off the main thread. */
    fun tracks(url: String, limit: Int = 0): Pair<String, List<Track>> {
        val match = LINK.find(expand(url.trim()))
            ?: throw SpotifyException("That Spotify link holds nothing this app can read.")
        val kind = match.groupValues[1].lowercase()
        val id = match.groupValues[2]
        val html = try {
            fetch("https://open.spotify.com/embed/$kind/$id")
        } catch (e: IOException) {
            throw SpotifyException("Could not reach Spotify: ${e.message}")
        }
        val json = NEXT_DATA.find(html)?.groupValues?.get(1)
            ?: throw SpotifyException("Spotify did not return the data this page usually carries.")
        val entity = try {
            entity(JSONObject(json))
        } catch (e: Exception) {
            throw SpotifyException("Could not read the Spotify page: ${e.message}")
        } ?: throw SpotifyException("That Spotify link holds nothing this app can read.")

        val name = entity.str("name").ifEmpty { entity.str("title") }.ifEmpty { kind.replaceFirstChar { it.uppercase() } }
        // The embed gives one cover per release; album and playlist tracks share it.
        val cover = artwork(entity)
        val entries = entity.optJSONArray("trackList")?.objects().orEmpty()
        if (entries.isEmpty()) {
            val title = entity.str("name").ifEmpty { entity.str("title") }
            if (title.isEmpty()) throw SpotifyException("That Spotify link holds nothing this app can read.")
            return name to listOf(Track(title, artists(entity), cover))
        }
        val tracks = mutableListOf<Track>()
        for (entry in entries) {
            val title = entry.str("title").ifEmpty { entry.str("name") }.trim()
            if (title.isEmpty()) continue
            tracks += Track(title, artists(entry).trim(), cover, entry.numOrNull("duration")?.div(1000), entry.str("uri"))
            if (limit > 0 && tracks.size >= limit) break
        }
        if (tracks.isEmpty()) throw SpotifyException("Spotify listed no tracks for that link.")
        return name to tracks
    }

    /** Each track's own album cover, "" where there is none: a playlist's page has only the playlist's picture. */
    suspend fun covers(tracks: List<Track>): List<String> = coroutineScope {
        val few = Semaphore(8)
        tracks.map { t ->
            async(Dispatchers.IO) {
                few.withPermit {
                    runCatching {
                        JSONObject(fetch("https://open.spotify.com/oembed?url=${t.uri}")).str("thumbnail_url")
                            .replace("ab67616d00001e02", "ab67616d0000b273")     // 640 px instead of 300
                    }.getOrDefault("")
                }
            }
        }.awaitAll()
    }

    /** Where a short link leads. Only the address is read: nothing on the way is opened. */
    private fun expand(url: String): String {
        var at = url
        repeat(5) {
            if (!SHORT_LINK.containsMatchIn(at)) return at
            try {
                val conn = URL(at).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                // A phone's browser is sent to the Spotify app instead of the web page.
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) Chrome/124.0.0.0")
                try {
                    at = conn.getHeaderField("Location") ?: return at
                } finally {
                    conn.disconnect()
                }
            } catch (e: IOException) {
                throw SpotifyException("Could not reach Spotify: ${e.message}")
            }
        }
        return at
    }

    private fun fetch(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 25_000
        conn.readTimeout = 25_000
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.setRequestProperty("Accept-Language", "en")
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun entity(payload: JSONObject): JSONObject? {
        val pageProps = payload.optJSONObject("props")?.optJSONObject("pageProps") ?: return null
        val data = pageProps.optJSONObject("state")?.optJSONObject("data")
            ?: pageProps.optJSONObject("data") ?: return null
        return data.optJSONObject("entity") ?: data
    }

    private fun artwork(entity: JSONObject): String {
        val art = entity.optJSONObject("visualIdentity") ?: entity.optJSONObject("coverArt") ?: return ""
        val images = (art.optJSONArray("image") ?: art.optJSONArray("sources"))?.objects()
            ?.filter { it.str("url").isNotEmpty() }.orEmpty()
        if (images.isEmpty()) return ""
        fun width(o: JSONObject) = o.optInt("width", 0).takeIf { it > 0 } ?: o.optInt("maxWidth", 0)
        val sized = images.filter { width(it) > 0 }.sortedBy { abs(width(it) - 160) }
        return (sized.firstOrNull() ?: images.last()).str("url")
    }

    private fun artists(entry: JSONObject): String {
        val names = entry.optJSONArray("artists")?.objects()?.map { it.str("name") }?.filter { it.isNotEmpty() }.orEmpty()
        // Album and playlist track lists carry the artist as a plain subtitle.
        return if (names.isNotEmpty()) names.joinToString(", ") else entry.str("subtitle")
    }
}
