package io.github.kavumahakim.vbd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TvTest {
    private val list = """
        #EXTM3U
        #EXTINF:-1 tvg-id="BBSTV.ug@SD" tvg-logo="https://i.imgur.com/a.png" group-title="General",BBS TV (Uganda)
        https://bbstv.ug/hls/ch01/index.m3u8
        #EXTINF:-1 tvg-id="ACW.ug@SD" tvg-logo="" group-title="General;Music",ACW, UG TV (480p) [Not 24/7]
        http://live.example/stream.m3u8?token=1
        #EXTINF:-1 tvg-id="" tvg-logo="" http-referrer="https://p.example/" http-user-agent="Browser" group-title="Undefined",Picky
        #EXTVLCOPT:http-referrer=https://p.example/
        https://live.example/picky.m3u8
        #EXTINF:-1 tvg-id="" tvg-logo="" group-title="News",Dash
        https://live.example/live.mpd
        #EXTINF:-1 tvg-id="" tvg-logo="" group-title="News",Flash
        rtmp://live.example/live
        #EXTINF:-1 tvg-name="HRT 1" tvg-logo="" tvg-id="HRT1.hr" group-title="Croatia",HRT 1 Ⓢ Ⓖ
        https://live.example/hrt.m3u8
        #EXTINF:-1 tvg-name="Top News" tvg-logo="" group-title="Croatia",Top News Ⓨ
        https://www.youtube.com/@topnews/live
        https://live.example/no-entry.m3u8
    """.trimIndent()
    private val lists = Tv.readLists(File("../../assets/tv/lists.json").readText())
    private val countries = lists.getValue("countries")

    @Test fun readsAListOfChannels() {
        assertEquals(listOf(
            TvChannel("BBS TV (Uganda)", "https://bbstv.ug/hls/ch01/index.m3u8", "General", "https://i.imgur.com/a.png", "Uganda · General"),
            TvChannel("ACW, UG TV", "http://live.example/stream.m3u8?token=1", "General;Music", "", "Uganda · General, Music · 480p · Not 24/7"),
            TvChannel("Picky", "https://live.example/picky.m3u8", "Undefined",
                headers = mapOf("User-Agent" to "Browser", "Referer" to "https://p.example/")),
            TvChannel("HRT 1", "https://live.example/hrt.m3u8", "Croatia", "", "Croatia · Croatia · Geo-blocked"),
        ), Tv.parse(list, countries))
        assertEquals("its own country goes without saying", "General", Tv.parse(list, countries, "ug").first().detail)
        assertEquals("nor does its own category", listOf("Uganda", "Uganda · Music · 480p · Not 24/7"),
            Tv.parse(list, countries, "general").take(2).map { it.detail })
        assertEquals("Geo-blocked", Tv.parse(list, countries, "Croatia").last().detail)
        assertEquals(emptyList<TvChannel>(), Tv.parse("<html>not a list</html>", countries))
    }

    @Test fun namesTheLists() {
        assertEquals("Uganda", countries["ug"])
        assertEquals("United Kingdom", countries["uk"])
        assertEquals("International", countries.values.first())
        assertEquals("Other", lists.getValue("categories").values.last())
        assertTrue("News" in lists.getValue("freetv"))
    }
}
