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
import kotlin.math.roundToInt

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
    private val genres = ConcurrentHashMap<String, String>()
    /** By song for the user's own, by song and length for those found. */
    private val lyrics = ConcurrentHashMap<String, Lyrics>()
    private val NONE = Lyrics(emptyList(), "")
    /** Where found lyrics are kept so they still show offline; set by [VbdApp]. */
    @Volatile var lyricsDir: File? = null

    /** A video frame from YouTube, not an album cover; YouTube Music's covers live elsewhere. */
    fun needsCover(url: String) = url.isEmpty() || "ytimg.com" in url || isPlaylistPicture(url)

    /** Spotify's picture of a whole playlist: its album covers all have this in their address. */
    fun isPlaylistPicture(url: String) = ("scdn.co/" in url || "spotifycdn.com/" in url) && "/ab67616d" !in url

    /** The album cover's URL at 1000 px, or null when no release matches closely. Blocking. */
    fun cover(artist: String, title: String, durationSec: Double?): String? {
        val (a, t) = terms(artist, title)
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

    /** The music genre of the closest match, such as "Afro-fusion", or null. Blocking. */
    fun genre(artist: String, title: String): String? {
        val (a, t) = terms(artist, title)
        if (t.isEmpty()) return null
        return genres.getOrPut("$a|$t") {
            JSONObject(get("https://itunes.apple.com/search?media=music&entity=song&limit=1&term=${enc("$a $t".trim())}"))
                .optJSONArray("results")?.optJSONObject(0)?.str("primaryGenreName").orEmpty()
        }.ifEmpty { null }
    }

    /**
     * Lyrics for the song, or null when LRCLIB has none. A song's video, album and live versions
     * start at different moments, so times are only used from lyrics made for a recording as long
     * as this one; otherwise, or while the length is unknown, the words come without times. Blocking.
     */
    fun lyrics(artist: String, title: String, durationSec: Double?): Lyrics? {
        val (a, t) = clean(artist, title)
        if (t.isEmpty()) return null
        val key = "$a|$t"
        val versionKey = "$key|${durationSec?.roundToInt()}"
        (lyrics[key] ?: lyrics[versionKey])?.let { return it.takeIf { it !== NONE } }
        val kept = saved(key)
        if (kept != null && (kept.str("own").isNotEmpty() || fits(kept.numOrNull("duration"), durationSec))) {
            return toLyrics(kept.str("synced"), kept.str("plain"), kept.str("own")).also { lyrics[versionKey] = it }
        }
        // What is kept is for another version: its words still do when there is nothing better.
        val words = kept?.let { toLyrics("", wordsOf(it.str("synced"), it.str("plain"))) }
        // An empty artist_name is refused by LRCLIB's exact lookup and narrows its search.
        val (singer, song) = terms(artist, title)
        val q = "track_name=${enc(song)}" + if (singer.isEmpty()) "" else "&artist_name=${enc(singer)}"
        val found = runCatching {
            val exact = durationSec?.let {
                runCatching { JSONObject(get("https://lrclib.net/api/get?$q&duration=${it.roundToInt()}")) }.getOrNull()
            }
            if (exact != null && exact.str("syncedLyrics").isNotBlank() && fits(exact.numOrNull("duration"), durationSec)) exact
            else closest(listOfNotNull(exact) + JSONArray(get("https://lrclib.net/api/search?$q")).objects(), singer, song, durationSec)
                // The artist may be only the uploader, or spelt another way: look by all the words, and trust just this title.
                ?: closest(JSONArray(get("https://lrclib.net/api/search?q=${enc("$singer $song".trim())}")).objects()
                    .filter { sameName(it.str("trackName"), song) }, singer, song, durationSec)
        }.getOrElse { return words }
        if (found == null) return words ?: null.also { lyrics[versionKey] = NONE }
        val length = found.numOrNull("duration")
        val synced = if (fits(length, durationSec)) found.str("syncedLyrics") else ""
        val plain = wordsOf(found.str("syncedLyrics"), found.str("plainLyrics"))
        if (durationSec != null) {
            save(key, synced, plain, duration = durationSec)
            lyrics[versionKey] = toLyrics(synced, plain)
        }
        return toLyrics(synced, plain)
    }

    /** The same recording, as far as its length tells: LRCLIB itself allows two seconds. */
    private fun fits(length: Double?, wanted: Double?) = length != null && wanted != null && abs(length - wanted) <= 2.5

    /** Timed lyrics for this length, the nearest first; else the nearest that has the words. */
    internal fun closest(found: List<JSONObject>, artist: String, title: String, durationSec: Double?): JSONObject? {
        fun off(o: JSONObject) = if (durationSec == null) 0.0 else abs(o.optDouble("duration", 0.0) - durationSec)
        val all = found.filter(::hasLyrics)
        return all.filter { it.str("syncedLyrics").isNotBlank() && fits(it.numOrNull("duration"), durationSec) }.minByOrNull(::off)
            // Of another length, it has to be this song by name to be trusted for the words.
            ?: all.filter { off(it) <= 10 || artist.isNotEmpty() && sameName(it.str("artistName"), artist) && sameName(it.str("trackName"), title) }
                .minByOrNull(::off)
    }

    private fun wordsOf(synced: String, plain: String) = plain.ifBlank { parseLrc(synced).joinToString("\n") { it.second } }

    private fun lyricsFile(key: String): File? = lyricsDir?.let { dir ->
        val hash = MessageDigest.getInstance("SHA-1").digest(key.toByteArray()).joinToString("") { "%02x".format(it) }
        File(dir, "$hash.json")
    }

    private fun saved(key: String): JSONObject? =
        runCatching { JSONObject(lyricsFile(key)!!.readText()).takeIf { it.str("key") == key } }.getOrNull()

    private fun toLyrics(synced: String, plain: String, own: String = "") =
        Lyrics(parseLrc(synced), plain, own.ifEmpty { synced.ifEmpty { plain } })

    private fun save(key: String, synced: String, plain: String, own: String = "", duration: Double? = null) {
        runCatching {
            val file = lyricsFile(key) ?: return
            file.parentFile?.mkdirs()
            file.writeText(JSONObject().put("key", key).put("synced", synced).put("plain", plain).put("own", own)
                .put("duration", duration ?: JSONObject.NULL).toString())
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
        lyrics.keys.removeIf { it == key || it.startsWith("$key|") }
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

    /** Every line moved by the same time, so that the one at [from] comes at [to]. */
    fun shift(lines: List<Pair<Long, String>>, from: Long, to: Long): List<LyricLine> =
        lines.map { (time, words) -> LyricLine((time + to - from).coerceAtLeast(0), words) }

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

    /**
     * [clean] for looking a song up, after undoing what it does not expect: Spotify's "A,\u00a0B",
     * long dashes, wide brackets and an "Official Video" without brackets. Kept apart from [clean],
     * whose result names the saved lyrics: changing that would lose the user's own.
     */
    internal fun terms(artist: String, title: String): Pair<String, String> {
        fun plain(s: String) = s.replace(ODD_SPACE, " ").replace(LONG_DASH, " - ")
            .replace('（', '(').replace('【', '[').replace('）', ')').replace('】', ']')
        val bare = plain(title).substringBefore(" | ").replace(NOISE, "").replace(FOREIGN_NOISE, "").replace(LOOSE_NOISE, "")
        return clean(plain(artist), bare)
    }

    // What uploaders add to a song's name in a file: "(Official Video)", "[4K]", "| Official Music Video HD".
    private const val LABEL = "(?:official|oficial|officiel(?:le)?|offizielles?|ufficiale|videoclip(?:e)?|video|clipe?|audio|lyrics?|" +
        "visuali[sz]er|m[/⧸_]?v|hd|hq|uhd|[48]k|\\d{3,4}p)"
    private const val FILLER = "(?:music|version|full|new|with|the|and)"
    private val LABELS_ONLY = Regex("(?=.*\\b$LABEL\\b)(?:\\b(?:$LABEL|$FILLER)\\b|[\\W_])+", RegexOption.IGNORE_CASE)
    private val LABELLED = Regex("\\bofficial\\b.*\\b(?:video|audio|visuali[sz]er)\\b", RegexOption.IGNORE_CASE)
    private val LABEL_WORD = Regex("\\b(?:music|$LABEL)\\b", RegexOption.IGNORE_CASE)
    private val BRACKETS = Regex("\\s*[(\\[\\{【（]([^()\\[\\]\\{\\}【】（）]*)[)\\]\\}】）]")
    private val LABEL_TAIL = Regex(
        "(?:\\W+official\\s+|\\s*[-–—|｜:：]\\s*(?=(?:music|lyrics?)\\s+video))(?:\\b(?:music|$LABEL)\\b\\W*)+$", RegexOption.IGNORE_CASE)

    /** The title without "(Official Video)" and the like, for a file's name. "(Live)" and "(Remix)" stay. */
    fun tidyTitle(title: String): String {
        val short = BRACKETS.replace(title) { m ->
            val words = m.groupValues[1]
            when {
                LABELS_ONLY.matches(words) -> ""
                !LABELLED.containsMatchIn(words) -> m.value
                // "(Official Live Video)" is still a live one.
                else -> " (${words.replace(LABEL_WORD, " ").replace(Regex("\\s+"), " ").trim(' ', '-', '|', ',', '/')})"
            }
        }.replace(LABEL_TAIL, "")
        return short.replace(Regex("\\s+"), " ").trim(' ', '-', '–', '—', '|', '｜').ifEmpty { title }
    }

    private val ODD_SPACE = Regex("[\\u00a0\\u2000-\\u200b\\u202f\\u3000]")
    private val LONG_DASH = Regex("\\s+[–—]\\s+")
    private val FOREIGN_NOISE = Regex("\\s*[(\\[][^)\\]]*(oficial|officiel|\\bclip\\b)[^)\\]]*[)\\]]", RegexOption.IGNORE_CASE)
    private val LOOSE_NOISE = Regex(
        "[\\s\\-:,]+((official|oficial)\\s+((music|lyrics?|hd|4k)\\s+)*(video|audio|visuali[sz]er|clip)|(music|lyrics?)\\s+video|" +
            "video\\s+oficial|clip\\s+officiel)(\\s+(hd|4k))*\\s*$",
        RegexOption.IGNORE_CASE,
    )

    /** "[01:02.50] line" → (62 500 ms, "line"); a line may carry several tags. Untimed lines are dropped. */
    fun parseLrc(text: String): List<Pair<Long, String>> = text.lines().flatMap { line ->
        val tags = generateSequence(LRC_TAG.matchAt(line, 0)) { LRC_TAG.matchAt(line, it.range.last + 1) }.toList()
        val words = line.substring(tags.lastOrNull()?.range?.last?.plus(1) ?: 0).trim()
        tags.map { (it.groupValues[1].toLong() * 60_000 + (it.groupValues[2].toDouble() * 1000).toLong()) to words }
    }.sortedBy { it.first }

    internal fun norm(s: String) = s.replace(Regex("\\s*[(\\[].*?[)\\]]"), "").lowercase().filter { it.isLetterOrDigit() }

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
