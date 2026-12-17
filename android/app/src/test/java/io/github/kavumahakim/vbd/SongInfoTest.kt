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
}
