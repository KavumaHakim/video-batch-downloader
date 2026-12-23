package io.github.kavumahakim.vbd

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class PlaylistsTest {
    @Test fun knowsPlaylistLinks() {
        assertTrue(Spotify.looksLike("https://spotify.link/AbC123"))
        assertTrue(Spotify.looksLike("https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x"))
        assertEquals("RDCLAK5uy_abc-1", Ytdlp.musicListId("https://music.youtube.com/playlist?list=RDCLAK5uy_abc-1&si=x"))
        assertEquals(null, Ytdlp.musicListId("https://www.youtube.com/watch?v=4Wxi4sVCeo0&list=RD4Wxi4sVCeo0"))
    }

    @Test fun matchesGenresToTheRightList() {
        val afro = Discover.spotifyListFor("afrobeats 2026")
        assertTrue(afro != null)
        assertEquals(afro, Discover.spotifyListFor("Afro-fusion"))
        assertTrue(Discover.spotifyListFor("K-Pop") != Discover.spotifyListFor("Pop"))
        assertTrue(Discover.spotifyListFor("Reggaeton") != Discover.spotifyListFor("Reggae"))
        assertEquals(null, Discover.spotifyListFor("adele hello"))
    }

    @Test fun takesOnlyTheSongAskedFor() {
        assertTrue(YtMusic.isMatch("Die With A Smile", "Lady Gaga & Bruno Mars", "Lady Gaga, Bruno Mars Die With A Smile"))
        assertTrue(YtMusic.isMatch("Calm Down (feat. Selena Gomez)", "Rema", "Rema, Selena Gomez Calm Down (with Selena Gomez)"))
        assertTrue(YtMusic.isMatch("Yesterday (Remastered 2009)", "The Beatles", "The Beatles Yesterday - Remastered 2009"))
        assertTrue(YtMusic.isMatch("Black Magic", "Little Mix", "Little Mix Black Magic"))
        assertTrue("another song", !YtMusic.isMatch("Someone Like You", "Adele", "Adele Hello"))
        assertTrue("another singer", !YtMusic.isMatch("Hello", "Lionel Richie", "Adele Hello"))
        assertTrue("another version", !YtMusic.isMatch("Hello (Live)", "Adele", "Adele Hello"))
        assertTrue("a longer version", !YtMusic.isMatch("Jingle Bell Rock (Extended Version)", "Bobby Helms", "Bobby Helms Jingle Bell Rock"))
        assertTrue("the remix was asked for", !YtMusic.isMatch("Hello", "Adele", "Adele Hello - Remix"))
    }

    @Test fun carEntriesLeadBackToTheirSong() {
        val song = Song("https://www.youtube.com/watch?v=4Wxi4sVCeo0", "t")
        assertEquals("liked" to "4Wxi4sVCeo0", CarMenu.parse(CarMenu.idFor("liked", song)))
        assertEquals(null, CarMenu.parse("content://media/1"))
    }

    @Test fun restoreAddsWithoutReplacing() {
        fun song(id: String, mime: String = "") = Song(if (mime.isEmpty()) "https://youtu.be/$id" else "content://$id", id, mime = mime)
        val mine = MusicStore.createPlaylist("Mine", listOf(song("aaaaaaaaaaa")))
        val backup = JSONObject()
            .put("liked", JSONArray(listOf(song("bbbbbbbbbbb"), song("gone", "audio/mpeg"), song("here", "audio/mpeg")).map { it.toJson() }))
            .put("playlists", JSONArray(listOf(
                JSONObject().put("id", mine.id).put("name", "Old name")
                    .put("songs", JSONArray(listOf(song("aaaaaaaaaaa"), song("ccccccccccc")).map { it.toJson() })),
                JSONObject().put("id", "other").put("name", "Other").put("songs", JSONArray(listOf(song("ddddddddddd").toJson()))))))
            .toString()
        assertEquals(4, MusicStore.restore(backup) { it.pageUrl == "content://here" })
        assertEquals(listOf("bbbbbbbbbbb", "here"), MusicStore.liked.value.map { it.title })
        assertEquals("Mine" to 2, MusicStore.playlist(mine.id)!!.let { it.name to it.songs.size })
        assertEquals(1, MusicStore.playlist("other")!!.songs.size)
        assertEquals("a second time adds nothing", 0, MusicStore.restore(MusicStore.export()) { true })
        MusicStore.forget(setOf("content://here"))
        assertEquals(listOf("bbbbbbbbbbb"), MusicStore.liked.value.map { it.title })
        assertThrows(IOException::class.java) { MusicStore.restore("{\"a\":1}") { true } }
    }
}
