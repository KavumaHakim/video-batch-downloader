package io.github.kavumahakim.vbd

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/** Time-stamped lyrics when the song has them, else [plain] text. */
data class Lyrics(val lines: List<Pair<Long, String>>, val plain: String) {
    val synced: Boolean get() = lines.isNotEmpty()
}

/**
 * The real album cover (from the iTunes Search API) and lyrics (from LRCLIB)
 * for a song known only by a YouTube title and channel. Both services are
 * free and need no key; only the song's artist, title and length are sent.
 */
object SongInfo {
    private const val USER_AGENT = "VideoBatchDownloader-Android (github.com/kavumahakim)"
    // shortcut: in-memory caches that live as long as the process, fine for a few hundred songs.
    private val covers = ConcurrentHashMap<String, String>()
    private val lyrics = ConcurrentHashMap<String, Lyrics>()
    private val NONE = Lyrics(emptyList(), "")
    /** Where found lyrics are kept so they still show offline; set by [VbdApp]. */
    @Volatile var lyricsDir: File? = null

    /** A video frame from YouTube, not an album cover; YouTube Music's covers live elsewhere. */
    fun isVideoFrame(url: String) = url.isEmpty() || "ytimg.com" in url

    /** The album cover's URL at 1000 px, or null when no release matches closely. Blocking. */
    fun cover(artist: String, title: String, durationSec: Double?): String? {
        val (a, t) = clean(artist, title)
        if (t.isEmpty()) return null
        val key = "$a|$t"
        covers[key]?.let { return it.ifEmpty { null } }
        val term = URLEncoder.encode("$a $t".trim(), "UTF-8")
        val results = runCatching {
            JSONObject(get("https://itunes.apple.com/search?media=music&entity=song&limit=10&term=$term"))
                .optJSONArray("results")?.objects().orEmpty()
        }.getOrElse { return null }   // offline: ask again next time
        val hit = results.firstOrNull { r ->
            sameName(r.str("trackName"), t) && (a.isEmpty() || sameName(r.str("artistName"), a)) &&
                (durationSec == null || abs(r.optLong("trackTimeMillis") / 1000.0 - durationSec) <= 15)
        }
        val url = hit?.str("artworkUrl100")?.replace("100x100bb", "1000x1000bb").orEmpty()
        covers[key] = url
        return url.ifEmpty { null }
    }

    /** Lyrics for the song, or null when LRCLIB has none. Blocking. */
    fun lyrics(artist: String, title: String, durationSec: Double?): Lyrics? {
        val (a, t) = clean(artist, title)
        if (t.isEmpty()) return null
        val key = "$a|$t"
        lyrics[key]?.let { return it.takeIf { it !== NONE } }
        saved(key)?.let { lyrics[key] = it; return it }
        // An empty artist_name is refused by LRCLIB's exact lookup and narrows its search.
        val q = "track_name=${enc(t)}" + if (a.isEmpty()) "" else "&artist_name=${enc(a)}"
        val found = runCatching {
            // An exact match needs the length; without one, or on a miss, search instead.
            val exact = durationSec?.let {
                runCatching { JSONObject(get("https://lrclib.net/api/get?$q&duration=${it.toLong()}")) }.getOrNull()
            }
            exact?.takeIf(::hasLyrics) ?: JSONArray(get("https://lrclib.net/api/search?$q")).objects()
                .firstOrNull { hasLyrics(it) && (durationSec == null || abs(it.optDouble("duration", 0.0) - durationSec) <= 10) }
        }.getOrElse { return null }
        found?.let { save(key, it.str("syncedLyrics"), it.str("plainLyrics")) }
        val result = found?.let { Lyrics(parseLrc(it.str("syncedLyrics")), it.str("plainLyrics")) } ?: NONE
        lyrics[key] = result
        return result.takeIf { it !== NONE }
    }

    private fun lyricsFile(key: String): File? = lyricsDir?.let { dir ->
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        File(dir, "$hash.json")
    }

    private fun saved(key: String): Lyrics? = runCatching {
        val o = JSONObject(lyricsFile(key)!!.readText())
        if (o.str("key") != key) null else Lyrics(parseLrc(o.str("synced")), o.str("plain"))
    }.getOrNull()

    private fun save(key: String, synced: String, plain: String) {
        runCatching {
            val file = lyricsFile(key) ?: return
            file.parentFile?.mkdirs()
            file.writeText(JSONObject().put("key", key).put("synced", synced).put("plain", plain).toString())
        }
    }

    /** Keeps the user's own lyrics for the song ahead of LRCLIB's; blank text goes back to LRCLIB's. Blocking. */
    fun saveOwn(artist: String, title: String, text: String) {
        val (a, t) = clean(artist, title)
        if (t.isEmpty()) return
        val key = "$a|$t"
        lyrics.remove(key)
        if (text.isBlank()) {
            lyricsFile(key)?.delete()
            return
        }
        val plain = text.lines().joinToString("\n") { it.replace(TAG_RUN, "").trim() }
        val synced = if (parseLrc(text).isNotEmpty()) text else ""
        save(key, synced, plain)
        lyrics[key] = Lyrics(parseLrc(synced), plain)
    }

    /** 62 500 → "[01:02.50]". */
    fun lrcStamp(ms: Long): String {
        val cs = maxOf(0L, ms) / 10
        return String.format(Locale.ROOT, "[%02d:%02d.%02d]", cs / 6000, cs / 100 % 60, cs % 100)
    }

    /** Lyrics as editable text: one "[mm:ss.xx] words" line each when timed, else the plain words. */
    fun asText(l: Lyrics?): String = when {
        l == null -> ""
        l.synced -> l.lines.joinToString("\n") { "${lrcStamp(it.first)} ${it.second}".trimEnd() }
        else -> l.plain
    }

    /** Puts the time [ms] at the start of the [cursor]'s line (replacing any there); returns the text and the next line's start. */
    fun stampLine(text: String, cursor: Int, ms: Long): Pair<String, Int> {
        val start = text.lastIndexOf('\n', cursor - 1) + 1
        val end = text.indexOf('\n', start).let { if (it < 0) text.length else it }
        val line = "${lrcStamp(ms)} ${text.substring(start, end).replace(TAG_RUN, "").trim()}".trimEnd()
        val out = text.substring(0, start) + line + text.substring(end)
        val after = start + line.length
        return out to if (after < out.length) after + 1 else after
    }

    /** The start of the first line from [at] that has words, skipping blank ones. */
    fun nextWords(text: String, at: Int): Int {
        var i = at
        while (i < text.length && text[i] == '\n') i++
        return i
    }

    /** Saves the picture at [url] to [file]. Blocking. */
    fun download(url: String, file: File): File {
        val conn = open(url)
        try {
            conn.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
        } finally {
            conn.disconnect()
        }
        return file
    }

    // ---------------------------------------------------------------- parsing

    private val TOPIC = Regex("\\s*-\\s*Topic$|VEVO$|\\s+Official$", RegexOption.IGNORE_CASE)
    private val NOISE = Regex(
        "\\s*[(\\[][^)\\]]*(official|video|audio|lyric|visuali[sz]er|\\bhd\\b|4k|\\bmv\\b|remaster|explicit)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val FEAT = Regex("\\s*[(\\[]?\\s*\\b(feat\\.?|ft\\.?|featuring)\\s[^)\\]]*[)\\]]?", RegexOption.IGNORE_CASE)
    private val VERSION = Regex("^(live\\b|acoustic|.*\\b(remix|mix|edit|version|remaster(ed)?)$)", RegexOption.IGNORE_CASE)
    private val TAG_RUN = Regex("^\\s*(\\[[^\\]]*]\\s*)+")
    private val LRC_TAG = Regex("\\[(\\d+):(\\d+(?:\\.\\d+)?)]")

    /**
     * The artist and song title a music service would use. YouTube titles are
     * often "Artist - Song (Official Video)" on someone else's channel, and
     * "Artist - Topic" channels carry the artist in their name.
     */
    fun clean(artist: String, title: String): Pair<String, String> {
        val topic = artist.trim().endsWith("- Topic", ignoreCase = true)
        var a = artist.replace(TOPIC, "").trim()
        var t = title.substringBefore(" | ").replace(NOISE, "").trim()
        // "Song - Live" or "Song - 2011 Remaster" names a version, not an artist.
        if (!topic && " - " in t && !VERSION.containsMatchIn(t.substringAfter(" - "))) {
            a = t.substringBefore(" - ").trim()
            t = t.substringAfter(" - ").trim()
        }
        t = t.replace(FEAT, "").replace(NOISE, "").trim().trim('"', '\'', '“', '”')
        a = a.replace(FEAT, "").substringBefore(" & ").substringBefore(", ").substringBefore(" x ").trim()
        return a to t
    }

    /** "[01:02.50] line" → (62 500 ms, "line"); a line may carry several tags. Untimed lines are dropped. */
    fun parseLrc(text: String): List<Pair<Long, String>> = text.lines().flatMap { line ->
        val tags = generateSequence(LRC_TAG.matchAt(line, 0)) { LRC_TAG.matchAt(line, it.range.last + 1) }.toList()
        val words = line.substring(tags.lastOrNull()?.range?.last?.plus(1) ?: 0).trim()
        tags.map { (it.groupValues[1].toLong() * 60_000 + (it.groupValues[2].toDouble() * 1000).toLong()) to words }
    }.sortedBy { it.first }

    private fun norm(s: String) = s.replace(Regex("\\s*[(\\[].*?[)\\]]"), "").lowercase().filter { it.isLetterOrDigit() }

    /** One name is the other, or starts it ("Hello" vs "Hello (Remastered)" both reduce to "hello"). */
    private fun sameName(found: String, wanted: String): Boolean {
        val f = norm(found)
        val w = norm(wanted)
        return f.isNotEmpty() && w.isNotEmpty() && (f.startsWith(w) || w.startsWith(f))
    }

    private fun hasLyrics(o: JSONObject) = o.str("syncedLyrics").isNotBlank() || o.str("plainLyrics").isNotBlank()

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    // ---------------------------------------------------------------- network

    private fun open(url: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", USER_AGENT)
            if (responseCode !in 200..299) {
                disconnect()
                throw IOException("HTTP $responseCode")
            }
        }

    private fun get(url: String): String {
        val conn = open(url)
        try {
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}
