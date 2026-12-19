package io.github.kavumahakim.vbd

import org.junit.Assert.assertEquals
import org.junit.Test

class SongInfoTest {
    @Test fun cleansYoutubeTitles() {
        assertEquals("Adele" to "Hello", SongInfo.clean("AdeleVEVO", "Adele - Hello (Official Music Video)"))
        assertEquals("Adele" to "Hello", SongInfo.clean("Some Uploader", "Adele - Hello [Lyrics] | 4K"))
        assertEquals("Queen" to "Bohemian Rhapsody - Remastered 2011",
            SongInfo.clean("Queen - Topic", "Bohemian Rhapsody - Remastered 2011"))
        assertEquals("Drake" to "One Dance", SongInfo.clean("Drake", "One Dance (feat. Wizkid & Kyla)"))
        assertEquals("Oasis" to "Wonderwall - Live", SongInfo.clean("Oasis", "Wonderwall - Live"))
    }

    @Test fun parsesLrc() {
        val lines = SongInfo.parseLrc("[ar:Someone]\n[00:01.50]first\n[00:10.00][01:00.00]chorus\n[00:05.25]")
        assertEquals(listOf(1500L to "first", 5250L to "", 10_000L to "chorus", 60_000L to "chorus"), lines)
    }

    @Test fun stampsLines() {
        assertEquals("[01:02.50]", SongInfo.lrcStamp(62_500))
        assertEquals("[00:59.99]", SongInfo.lrcStamp(59_999))
        assertEquals("[00:01.00] one\n[00:09.00] two\nthree" to 15,
            SongInfo.stampLine("one\n[00:09.00] two\nthree", 0, 1000))
        assertEquals("[00:01.00] one\n[00:04.20] two" to 29,
            SongInfo.stampLine("[00:01.00] one\n[00:09.00] two", 16, 4200))
        assertEquals(6, SongInfo.nextWords("one\n\n\ntwo", 4))
    }
}
