package io.github.kavumahakim.vbd

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class DownloadsTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun remembersOnlyWhatIsNew() {
        val copy = File(folder.root, "copy.txt")
        val archive = File(folder.root, "archive.txt")
        Downloads.keepArchive(copy, archive)            // yt-dlp wrote nothing
        assertFalse(archive.exists())
        copy.writeText("youtube a\n")
        Downloads.keepArchive(copy, archive)
        archive.appendText("youtube b\n")               // another job, finished meanwhile
        copy.writeText("youtube a\nyoutube c\n")
        Downloads.keepArchive(copy, archive)
        assertEquals("youtube a\nyoutube b\nyoutube c\n", archive.readText())
    }

    @Test fun keepsWhatWasUnfinished() {
        val music = Settings(audioOnly = true, quality = "720p", audioFormat = "opus", audioQuality = "128", subtitles = true,
            subtitleLangs = "sw", playlistLimit = 7, playlistFolders = false, skipExisting = false, spotifySource = "x", albumArt = false)
        val song = DownloadJob(1, "https://youtu.be/a", music, "A", "List", "https://i/a.jpg", status = JobStatus.Downloading,
            progress = 0.5f, clip = Clip(30, 42))
        val playlist = DownloadJob(2, "https://youtube.com/playlist?list=PLx", Settings(), needsReading = true, status = JobStatus.Reading)
        val gone = listOf(JobStatus.Done, JobStatus.Skipped, JobStatus.Failed, JobStatus.Cancelled).map { song.copy(status = it) }
        val back = Downloads.parse(Downloads.format(gone + song + playlist + song.copy(automatic = true)))
        assertEquals(listOf(song.copy(id = 0, status = JobStatus.Queued, progress = 0f), playlist.copy(id = 0)), back.map { it.copy(id = 0) })
        assertEquals(2, back.map { it.id }.toSet().size)
    }

    @Test fun looksBackToTheLastKnownUpload() {
        val channel = "https://www.youtube.com/@someone/videos"
        val uploads = (300 downTo 1).map { Upload("$it", "", "", "") }
        val asked = mutableListOf<Int>()
        fun found(vararg seen: String, url: String = channel): Int {
            asked.clear()
            return Follows.newest(url, seen.toList()) { asked += it; if (it == 0) uploads else uploads.take(it) }.size
        }
        assertEquals(Follows.CHANNEL_LOOK, found("299"))
        assertEquals(listOf(Follows.CHANNEL_LOOK), asked)
        assertEquals("250 is known; older ones are not news", 50, found("250", "249"))
        assertEquals("nothing to go by", Follows.CHANNEL_LOOK, found("gone"))
        assertEquals(300, found("299", url = "https://www.youtube.com/playlist?list=PLx"))
    }
}
