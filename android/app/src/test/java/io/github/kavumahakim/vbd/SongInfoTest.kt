package io.github.kavumahakim.vbd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SongInfoTest {
    @Test fun opensPlaylistLinks() {
        val mix = "https://www.youtube.com/watch?v=4Wxi4sVCeo0&list=RD4Wxi4sVCeo0"
        assertEquals(mix, Ytdlp.playlistPage("https://www.youtube.com/playlist?list=RD4Wxi4sVCeo0"))
        assertEquals("https://www.youtube.com/watch?v=4Wxi4sVCeo0&list=RDAMVM4Wxi4sVCeo0",
            Ytdlp.playlistPage("https://music.youtube.com/watch?v=4Wxi4sVCeo0&list=RDAMVM4Wxi4sVCeo0&si=x"))
        val plain = "https://www.youtube.com/watch?v=4Wxi4sVCeo0&list=PLXdaORVZTx4ArBejoUyAYdtMy5VtDf5C9"
        assertEquals(plain, Ytdlp.playlistPage(plain))
        assertEquals(true, Backup.handlesPlaylist(plain))
        assertEquals(false, Backup.handlesPlaylist("https://www.youtube.com/watch?v=4Wxi4sVCeo0"))
    }

    @Test fun picksSoundThatNeedsNoConversion() {
        assertEquals("ba[ext=m4a]/ba/b", Ytdlp.audioFormatFor("m4a"))
        assertEquals("ba/b", Ytdlp.audioFormatFor("mp3"))
    }

    @Test fun cleansYoutubeTitles() {
        assertEquals("Adele" to "Hello", SongInfo.clean("AdeleVEVO", "Adele - Hello (Official Music Video)"))
        assertEquals("Adele" to "Hello", SongInfo.clean("Some Uploader", "Adele - Hello [Lyrics] | 4K"))
        assertEquals("Queen" to "Bohemian Rhapsody - Remastered 2011",
            SongInfo.clean("Queen - Topic", "Bohemian Rhapsody - Remastered 2011"))
        assertEquals("Drake" to "One Dance", SongInfo.clean("Drake", "One Dance (feat. Wizkid & Kyla)"))
        assertEquals("Oasis" to "Wonderwall - Live", SongInfo.clean("Oasis", "Wonderwall - Live"))
    }

    @Test fun leavesLabelsOutOfFileNames() {
        for ((title, short) in mapOf(
            "Adele - Hello (Official Video)" to "Adele - Hello", "Adele - Hello [Official Music Video] [4K]" to "Adele - Hello",
            "Hello (Official Lyric Video) (Live)" to "Hello (Live)", "Hello (Official Live Video)" to "Hello (Live)",
            "Hello (Remix) (Official Video HD)" to "Hello (Remix)", "Hello | Official Music Video HD" to "Hello",
            "Hello ｜ Official Video" to "Hello", "Hello _ Official Video" to "Hello _", "Hello (M⧸V)" to "Hello",
            "Hello Official Video" to "Hello", "Hello - Music Video" to "Hello", "Hola (Video Oficial)" to "Hola", "Hello (M/V)" to "Hello",
            "Hello (Audio) ft. Someone" to "Hello ft. Someone", "Hello (feat. Drake) [Official Audio]" to "Hello (feat. Drake)",
            "Hello (Official Video) [0.30-1.05]" to "Hello [0.30-1.05]",
            "How to Make a Music Video" to "How to Make a Music Video", "Video Killed the Radio Star" to "Video Killed the Radio Star",
            "Song (Video Game Theme)" to "Song (Video Game Theme)", "Official Trailer (2026)" to "Official Trailer (2026)",
            "(Official Video)" to "(Official Video)", "Hello (Remastered 2011)" to "Hello (Remastered 2011)",
            "Hello (The New Version)" to "Hello (The New Version)", "24K Magic" to "24K Magic",
        )) assertEquals(short, SongInfo.tidyTitle(title))
    }

    @Test fun namesImportedFiles() {
        assertEquals("Adele - Hello", Imports.titleFromFile("03. Adele_-_Hello.mp3"))
        assertEquals("Hello", Imports.titleFromFile("01 - Hello.flac"))
        assertEquals("Hello", Imports.titleFromFile("01 Hello.mp3"))
        assertEquals("99 Problems", Imports.titleFromFile("99 Problems.mp3"))
        assertEquals("1-800-273-8255", Imports.titleFromFile("1-800-273-8255.mp3"))
        assertEquals("22", Imports.titleFromFile("22.mp3"))
    }

    @Test fun parsesLrc() {
        val lines = SongInfo.parseLrc("[ar:Someone]\n[00:01.50]first\n[00:10.00][01:00.00]chorus\n[00:05.25]")
        assertEquals(listOf(1500L to "first", 5250L to "", 10_000L to "chorus", 60_000L to "chorus"), lines)
    }

    @Test fun looksUpTheSongBehindAnyTitle() {
        for (title in listOf("Hello (Official Video)", "Hello - Official Music Video", "Hello Official Video HD", "Hello （Official Video）",
            "Hello (Clip Officiel)", "Adele — Hello (Official Video)", "Adele – Hello Official Lyric Video [4K]", "Adele - Hello (Video Oficial)"))
            assertEquals(title, "Adele" to "Hello", SongInfo.terms("Adele", title))
        assertEquals("Lady Gaga" to "Die With A Smile", SongInfo.terms("Lady Gaga,\u00a0Bruno Mars", "Die With A Smile"))
        assertEquals("a song about it", "The Buggles" to "Video Killed the Radio Star", SongInfo.terms("The Buggles", "Video Killed the Radio Star"))
    }

    @Test fun picksLyricsForTheVersionPlaying() {
        fun hit(length: Int, synced: String = "[00:01.00]x", artist: String = "Adele") = org.json.JSONObject()
            .put("trackName", "Hello").put("artistName", artist).put("duration", length).put("syncedLyrics", synced).put("plainLyrics", "x")
        fun pick(length: Double?, vararg hits: org.json.JSONObject) =
            SongInfo.closest(hits.toList(), "Adele", "Hello", length)?.optInt("duration")
        // The album version comes first, but the video is what is playing.
        assertEquals(366, pick(367.0, hit(296), hit(369), hit(366)))
        assertEquals("timed ones before a nearer one without times", 298, pick(296.0, hit(296, synced = ""), hit(298)))
        assertEquals("another version still has the words", 296, pick(400.0, hit(296)))
        assertEquals("but not another singer's song", null, pick(400.0, hit(296, artist = "Lionel Richie")))
    }

    @Test fun movesAllLinesTogether() {
        assertEquals(listOf(line(71_000, "a"), line(76_000, "b"), line(80_000, "c")),
            SongInfo.shift(listOf(1000L to "a", 6000L to "b", 10_000L to "c"), 6000, 76_000))
        assertEquals(listOf(line(0, "a"), line(2000, "b")), SongInfo.shift(listOf(1000L to "a", 6000L to "b"), 6000, 2000))
    }

    private fun line(time: Long?, words: String) = LyricLine(time, words)

    @Test fun editsLinesWithoutLosingTimes() {
        assertEquals("[01:02.50]", SongInfo.lrcStamp(62_500))
        assertEquals("[00:59.99]", SongInfo.lrcStamp(59_999))
        val old = listOf(line(1000, "one"), line(2000, "two"), line(3000, "three"))
        assertEquals(old, SongInfo.toLines("[ar:X]\n" + SongInfo.toLrc(old)))
        assertEquals(listOf(line(null, "[Chorus]"), line(null, ""), line(null, "la")), SongInfo.toLines("[Chorus]\n\nla"))
        // Correcting, adding and removing a line leave the other lines' times alone.
        assertEquals(listOf(line(1000, "one"), line(2000, "too"), line(3000, "three")), SongInfo.retime(old, "one\ntoo\nthree"))
        assertEquals(listOf(line(1000, "one"), line(null, "new"), line(2000, "two"), line(3000, "three")),
            SongInfo.retime(old, "one\nnew\ntwo\nthree"))
        assertEquals(listOf(line(1000, "one"), line(3000, "three")), SongInfo.retime(old, "one\nthree"))
        assertEquals(listOf(line(5000, "pasted")), SongInfo.retime(old, "[00:05.00] pasted"))
        assertEquals(2, SongInfo.nextWords(listOf(line(null, "a"), line(null, ""), line(null, "b")), 1))
        assertEquals(false, SongInfo.allTimed(listOf(line(1, "a"), line(null, ""), line(null, "b"))))
        assertEquals(true, SongInfo.allTimed(listOf(line(1, "a"), line(null, ""))))
    }

    /** Instagram states no codec for its H.264 files: they must come before its VP9 streams. */
    @Test fun takesUnnamedMp4BeforeOtherCodecs() {
        val order = Ytdlp.formatFor("720p").split("/")
        val unnamed = order.indexOf("b[height<=?720][vcodec~=?'^(avc|h264)'][ext=mp4]")
        assertTrue(order.toString(), unnamed > 0 && unnamed < order.indexOf("bv*[height<=720]+ba"))
    }
}
