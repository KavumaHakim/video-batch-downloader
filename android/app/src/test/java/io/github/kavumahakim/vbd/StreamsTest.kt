package io.github.kavumahakim.vbd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import java.io.IOException
import java.util.concurrent.CompletableFuture

class StreamsTest {
    @Test fun looksAgainWhenALinkIsRefused() {
        var lookups = 0
        assertEquals(3, Backup.firstLive({ it < 3 }) { ++lookups })
        lookups = 0
        assertThrows(IOException::class.java) { Backup.firstLive({ true }) { ++lookups } }
        assertEquals(3, lookups)
    }

    @Test fun asksOnlyOnceWhenTakenForABot() {
        var lookups = 0
        assertThrows(SignInConfirmNotBotException::class.java) { Backup.firstLive<Int>({ false }) { lookups++; throw SignInConfirmNotBotException("bot") } }
        assertEquals(1, lookups)
        assertTrue(Ytdlp.TURNED_AWAY.containsMatchIn("YouTube says to confirm you're not a bot"))
        assertTrue(Ytdlp.TURNED_AWAY.containsMatchIn("[youtube] x: Sign in to confirm you’re not a bot. Use --cookies"))
        assertFalse(Ytdlp.TURNED_AWAY.containsMatchIn("[youtube] x: Sign in to confirm your age"))
    }

    @Test fun tellsAPlaylistPictureFromACover() {
        assertTrue(SongInfo.needsCover("https://charts-images.scdn.co/assets/region_global_default.jpg"))
        assertTrue(SongInfo.needsCover("https://image-cdn-ak.spotifycdn.com/image/ab67706c0000da84"))
        assertFalse(SongInfo.needsCover("https://image-cdn-ak.spotifycdn.com/image/ab67616d00001e02f2d2"))
    }

    @Test fun takesTheFirstLinkFound() {
        fun ok(v: String) = CompletableFuture.completedFuture(v)
        fun bad(why: String) = CompletableFuture<String>().apply { completeExceptionally(IOException(why)) }
        assertEquals("quick", Streams.firstOf(ok("quick"), CompletableFuture()))
        assertEquals("a stuck one is not waited for", "slow", Streams.firstOf(CompletableFuture(), ok("slow")))
        assertEquals("slow", Streams.firstOf(bad("a"), ok("slow")))
        assertEquals("quick", Streams.firstOf(ok("quick"), bad("b")))
        assertEquals("b", assertThrows(IOException::class.java) { Streams.firstOf(bad("a"), bad("b")) }.message)
    }

    @Test fun tellsABadConnectionFromABadSong() {
        fun network(message: String) = Ytdlp.NETWORK_TROUBLE.containsMatchIn(message)
        assertTrue(network("[youtube] x: Unable to download API page: [Errno 7] No address associated with hostname"))
        assertTrue(network("Unable to resolve host \"www.youtube.com\""))
        assertTrue(network("The read operation timed out"))
        assertFalse(network("[youtube] x: Video unavailable"))
        assertFalse(network("Unable to download API page: HTTP Error 403: Forbidden"))
        assertFalse(network("yt-dlp found no stream"))
    }
}
