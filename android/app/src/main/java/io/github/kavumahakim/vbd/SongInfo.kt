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

/**
 * Time-stamped lyrics when the song has them, else [plain] text. [source] is the
 * text they came from, which also holds the lines nobody has timed yet.
 */
data class Lyrics(val lines: List<Pair<Long, String>>, val plain: String, val source: String = plain) {
    val synced: Boolean get() = lines.isNotEmpty()
}

/** One line in the lyrics editor; [time] is null until it has been timed. */
data class LyricLine(val time: Long?, val words: String)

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
        val result = found?.let { toLyrics(it.str("syncedLyrics"), it.str("plainLyrics")) } ?: NONE
        lyrics[key] = result
        return result.takeIf { it !== NONE }
    }

    private fun lyricsFile(key: String): File? = lyricsDir?.let { dir ->
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        File(dir, "$hash.json")
    }

    private fun saved(key: String): Lyrics? = runCatching {
        val o = JSONObject(lyricsFile(key)!!.readText())
        if (o.str("key") != key) null else toLyrics(o.str("synced"), o.str("plain"), o.str("own"))
    }.getOrNull()

    private fun toLyrics(synced: String, plain: String, own: String = "") =
        Lyrics(parseLrc(synced), plain, own.ifEmpty { synced.ifEmpty { plain } })

    private fun save(key: String, synced: String, plain: String, own: String = "") {
        runCatching {
            val file = lyricsFile(key) ?: return
            file.parentFile?.mkdirs()
            file.writeText(JSONObject().put("key", key).put("synced", synced).put("plain", plain).put("own", own).toString())
        }
    }

    /**
     * Keeps the user's own lyrics for the song ahead of LRCLIB's; no words at all goes back to
     * LRCLIB's. They follow the music once every line is timed. Blocking.
     */
    fun saveOwn(artist: String, title: String, lines: List<LyricLine>) {
        val (a, t) = clean(artist, title)
        if (t.isEmpty()) return
        val key = "$a|$t"
        lyrics.remove(key)
        if (lines.all { it.words.isBlank() }) {
            lyricsFile(key)?.delete()
            return
        }
        val own = toLrc(lines)
        val plain = lines.joinToString("\n") { it.words }
        val synced = if (allTimed(lines)) own else ""
        save(key, synced, plain, own)
        lyrics[key] = toLyrics(synced, plain, own)
    }

    /** 62 500 → "[01:02.50]". */
    fun lrcStamp(ms: Long): String {
        val cs = maxOf(0L, ms) / 10
        return String.format(Locale.ROOT, "[%02d:%02d.%02d]", cs / 6000, cs / 100 % 60, cs % 100)
    }

    /** Lyrics text, plain or LRC, as lines to edit. A chorus line with several times becomes one line for each. */
    fun toLines(text: String): List<LyricLine> {
        val out = text.trim('\n', '\r').lines().flatMap { raw ->
            val line = raw.trim()
            val tags = LRC_TAGS.find(line)
            when {
                LRC_META.matches(line) -> emptyList()
                tags == null -> listOf(LyricLine(null, line))
                else -> parseLrc(line).map { LyricLine(it.first, it.second) }
            }
        }
        return if (out.all { it.time != null }) out.sortedBy { it.time } else out
    }

    fun toLrc(lines: List<LyricLine>): String =
        lines.joinToString("\n") { l -> listOfNotNull(l.time?.let(::lrcStamp), l.words.ifEmpty { null }).joinToString(" ") }

    /** True once every line with words has its time. */
    fun allTimed(lines: List<LyricLine>) = lines.any { it.words.isNotBlank() } && lines.all { it.time != null || it.words.isBlank() }

    /** The words after an edit, each line keeping its time where it is still the same line. */
    fun retime(old: List<LyricLine>, text: String): List<LyricLine> {
        val new = toLines(text)
        if (new.any { it.time != null }) return new   // LRC was pasted in: it brings its own times
        val head = old.zip(new).takeWhile { (o, n) -> o.words == n.words }.size
        val tail = old.drop(head).reversed().zip(new.drop(head).reversed()).takeWhile { (o, n) -> o.words == n.words }.size
        val sameCount = old.size == new.size
        return new.mapIndexed { i, line ->
            val from = when {
                i < head || sameCount -> i      // a corrected word leaves the line where it was
                i >= new.size - tail -> i - new.size + old.size
                else -> return@mapIndexed line
            }
            line.copy(time = old[from].time)
        }
    }

    /** The first line from [at] that has words, or [lines]' size when there is none. */
    fun nextWords(lines: List<LyricLine>, at: Int): Int =
        (at..lines.lastIndex).firstOrNull { lines[it].words.isNotBlank() } ?: lines.size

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

    /** The hue and saturation (0-1) a cover is mostly made of; greys and near-blacks count for little. */
    fun mainColor(pixels: IntArray): FloatArray {
        val weight = FloatArray(12)
        val red = FloatArray(12); val green = FloatArray(12); val blue = FloatArray(12)
        for (p in pixels) {
            val (h, s, l) = hsl((p shr 16 and 255) / 255f, (p shr 8 and 255) / 255f, (p and 255) / 255f)
            val w = s * (1 - abs(2 * l - 1)) + 0.001f
            val i = (h / 30).toInt().coerceIn(0, 11)
            weight[i] += w
            red[i] += w * (p shr 16 and 255); green[i] += w * (p shr 8 and 255); blue[i] += w * (p and 255)
        }
        val top = weight.indices.maxBy { weight[it] }
        val (h, s) = hsl(red[top] / weight[top] / 255, green[top] / weight[top] / 255, blue[top] / weight[top] / 255)
        return floatArrayOf(h, s)
    }

    private fun hsl(r: Float, g: Float, b: Float): FloatArray {
        val max = maxOf(r, g, b)
        val d = max - minOf(r, g, b)
        val l = max - d / 2
        if (d < 1e-4f) return floatArrayOf(0f, 0f, l)
        val h = when (max) { r -> (g - b) / d; g -> (b - r) / d + 2; else -> (r - g) / d + 4 }
        return floatArrayOf((h * 60 + 360) % 360, (d / (1 - abs(2 * l - 1))).coerceIn(0f, 1f), l)
    }

    // ---------------------------------------------------------------- parsing

    private val TOPIC = Regex("\\s*-\\s*Topic$|VEVO$|\\s+Official$", RegexOption.IGNORE_CASE)
    private val NOISE = Regex(
        "\\s*[(\\[][^)\\]]*(official|video|audio|lyric|visuali[sz]er|\\bhd\\b|4k|\\bmv\\b|remaster|explicit)[^)\\]]*[)\\]]",
        RegexOption.IGNORE_CASE,
    )
    private val FEAT = Regex("\\s*[(\\[]?\\s*\\b(feat\\.?|ft\\.?|featuring)\\s[^)\\]]*[)\\]]?", RegexOption.IGNORE_CASE)
    private val VERSION = Regex("^(live\\b|acoustic|.*\\b(remix|mix|edit|version|remaster(ed)?)$)", RegexOption.IGNORE_CASE)
    private val LRC_TAGS = Regex("^\\[\\d+:\\d+(?:\\.\\d+)?]")
    /** "[ar:Someone]": a header, not a line of the song. "[Chorus]" is kept. */
    private val LRC_META = Regex("^\\[[a-zA-Z#]+:.*]$")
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
