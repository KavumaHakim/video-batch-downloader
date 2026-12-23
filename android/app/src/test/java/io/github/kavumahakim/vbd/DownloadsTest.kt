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
}
