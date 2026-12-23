package io.github.kavumahakim.vbd

import android.content.Context
import android.net.Uri
import android.telephony.TelephonyManager
import androidx.media3.common.MediaItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/** A live channel. [headers] are what its site wants to be asked with, such as a browser's name. */
data class TvChannel(
    val name: String,
    val url: String,
    val group: String = "",
    val logo: String = "",
    /** "Uganda · News, Music · 1080p · Geo-blocked" */
    val detail: String = "",
    val headers: Map<String, String> = emptyMap(),
) {
    fun toPlayItem() = PlayItem(Uri.parse(url), name, detail.ifEmpty { "Live TV" }, logo, Tv.MIME, headers = headers)
}

val MediaItem.isTv: Boolean get() = mediaMetadata.extras?.getString(EXTRA_MIME) == Tv.MIME

/**
 * Free live channels from iptv-org (github.com/iptv-org/iptv) and Free-TV (github.com/Free-TV/IPTV).
 * The app only reads their lists; a channel plays straight from whoever sends it. The desktop app's tv.py does the same.
 */
object Tv {
    const val MIME = "application/x-mpegURL"
    val KINDS = listOf("countries" to "Country", "categories" to "Category", "languages" to "Language", "freetv" to "Free-TV list")
    private const val LISTS_AT = "https://iptv-org.github.io/iptv/"
    private const val FREE_TV = "https://raw.githubusercontent.com/Free-TV/IPTV/master/playlist.m3u8"

    // #EXTINF:-1 tvg-id="KBSTV.ug@SD" tvg-logo="https://…" group-title="News;Music",KBS TV (1080p) [Geo-blocked]
    private val ENTRY = Regex("""#EXTINF:-?\d+((?: [\w\-]+="[^"]*")*)\s*,(.*)""")
    private val ATTRIBUTE = Regex("""([\w\-]+)="([^"]*)"""")
    private val COUNTRY = Regex("""\.(\w\w)(?:@|$)""")
    /** Pages with a player on them, and DASH, which this app's player can't open. */
    private val NOT_A_STREAM = Regex("""\.mpd(?:\?|$)|//(?:www\.)?(?:youtube|twitch|dailymotion|ok)\.\w+/""", RegexOption.IGNORE_CASE)
    /** Free-TV's: "HRT 1 Ⓢ Ⓖ" is not in HD, and geo-blocked. */
    private val MARKS = Regex("""[\sⒶ-Ⓩ]*$""")
    private val NAME = Regex("""(.*?)(?: \((\d+[pi])\))?(?: \[(.+)\])?""")

    @Volatile private var lists: Map<String, Map<String, String>>? = null
    /** Free-TV's groups are all in one file, so it is kept until the app closes. */
    @Volatile private var freeTv: String? = null

    /** The names of the lists of each kind by code: "countries" → "ug" → "Uganda". The file is shared with the desktop app. */
    fun lists(context: Context): Map<String, Map<String, String>> = lists
        ?: readLists(context.assets.open("lists.json").bufferedReader().use { it.readText() }).also { lists = it }

    internal fun readLists(json: String): Map<String, Map<String, String>> {
        val root = JSONObject(json)
        return KINDS.associate { (kind, _) ->
            val names = root.getJSONObject(kind)
            kind to names.keys().asSequence().associateWith(names::getString).toList()
                // JSONObject may lose the file's order: International first, Other last.
                .sortedWith(compareBy({ it.first != "int" }, { it.second == "Other" }, { it.second })).toMap()
        }
    }

    /** The list to start with: the country this phone is in, or its language. */
    fun usual(context: Context, kind: String): String {
        val names = lists(context).getValue(kind)
        val phone = context.getSystemService(TelephonyManager::class.java)?.networkCountryIso.orEmpty()
        val country = phone.ifEmpty { Locale.getDefault().country }.lowercase(Locale.ROOT).replace("gb", "uk")
        val code = when (kind) {
            "languages" -> runCatching { Locale.getDefault().isO3Language }.getOrDefault("")
            "freetv" -> lists(context).getValue("countries")[country].orEmpty()
            else -> country
        }
        return if (code in names) code else names.keys.first()
    }

    /** The channels of a list such as "countries/ug", or of a group in Free-TV's only one, such as "freetv/News". */
    suspend fun channels(context: Context, path: String): List<TvChannel> = withContext(Dispatchers.IO) {
        val name = path.substringAfter('/')
        val countries = lists(context).getValue("countries")
        if (path.startsWith("freetv/")) {
            val all = freeTv ?: read(FREE_TV).also { if (it.isNotEmpty()) freeTv = it }
            parse(all, countries, name).filter { it.group == name }
        } else {
            parse(read("$LISTS_AT$path.m3u"), countries, name)
        }
    }

    private fun read(address: String): String {
        val connection = URL(address).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 20_000
        try {
            return when (connection.responseCode) {
                404 -> ""               // its last channel is gone
                in 200..299 -> connection.inputStream.bufferedReader().readText()
                else -> throw IOException("HTTP ${connection.responseCode}")
            }
        } finally {
            connection.disconnect()
        }
    }

    /** The channels of an M3U list that the player can open. What they all share, [home], goes without saying. */
    internal fun parse(text: String, countries: Map<String, String>, home: String = ""): List<TvChannel> {
        val channels = mutableListOf<TvChannel>()
        val unsaid = setOf("", "undefined", home.lowercase(Locale.ROOT))
        var entry: MatchResult? = null
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.startsWith("#EXTINF")) {
                entry = ENTRY.matchEntire(line)
                continue
            }
            if (line.isEmpty() || line.startsWith("#")) continue
            val (attributes, title) = (entry ?: continue).destructured
            entry = null
            if (!line.startsWith("http://") && !line.startsWith("https://") || NOT_A_STREAM.containsMatchIn(line)) continue
            val about = ATTRIBUTE.findAll(attributes).associate { it.groupValues[1] to it.groupValues[2] }
            val marks = MARKS.find(title)?.value.orEmpty()
            val (name, quality, note) = NAME.matchEntire(title.dropLast(marks.length))!!.destructured
            val group = about["group-title"].orEmpty()
            val code = COUNTRY.find(about["tvg-id"].orEmpty())?.groupValues?.get(1)
            val country = if (code == home) "" else countries[code].orEmpty()
            val groups = group.split(';').filter { it.lowercase(Locale.ROOT) !in unsaid }.joinToString(", ")
            val detail = listOf(country, groups, quality, note.ifEmpty { if ('Ⓖ' in marks) "Geo-blocked" else "" })
                .filter { it.lowercase(Locale.ROOT) !in unsaid }.joinToString(" · ")
            val headers = listOf("http-user-agent" to "User-Agent", "http-referrer" to "Referer")
                .mapNotNull { (key, header) -> about[key]?.let { header to it } }.toMap()
            channels += TvChannel(name, line, group, about["tvg-logo"].orEmpty(), detail, headers)
        }
        return channels
    }
}
