package io.github.kavumahakim.vbd.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** The sites named wherever the app explains what it downloads from. */
const val SITES_LINE = "YouTube, TikTok, Instagram, Facebook, X, SoundCloud, Vimeo and over 1,000 more sites"

/**
 * Shown once, on first launch: the app looks like a music player, so say
 * plainly that it is also a downloader for video and audio from many sites.
 */
@Composable
fun WelcomeDialog(onDownload: () -> Unit, onGuide: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("ui", Context.MODE_PRIVATE) }
    var show by remember { mutableStateOf(!prefs.getBoolean("welcomeSeen", false)) }
    if (!show) return
    fun close() {
        prefs.edit().putBoolean("welcomeSeen", true).apply()
        show = false
    }
    AlertDialog(
        onDismissRequest = ::close,
        icon = { Icon(Icons.Rounded.Download, null) },
        title = { Text("More than a music player") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Point(Icons.Rounded.Movie, "Download videos",
                    "Save MP4 video from $SITES_LINE.")
                Point(Icons.Rounded.AudioFile, "Save audio",
                    "Keep songs and podcasts as MP3, M4A, FLAC and more, with album art.")
                Point(Icons.Rounded.Headphones, "Stream music",
                    "Search, play, like songs and make playlists, like any music app.")
                Text("Paste links in Downloads, or share a link to this app from any other app.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = { close(); onGuide() }) { Text("Show me how to use it") }
            }
        },
        confirmButton = { Button(onClick = { close(); onDownload() }) { Text("Download something") } },
        dismissButton = { TextButton(onClick = ::close) { Text("Start listening") } },
    )
}

@Composable
private fun Point(icon: ImageVector, title: String, body: String) {
    Row {
        Icon(icon, null, Modifier.size(24.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(body, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A standing reminder on Home that links from many sites can be downloaded. */
@Composable
fun DownloadPromoCard(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    Card(
        onClick = onOpen,
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Download, null, tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Spacer(Modifier.width(8.dp))
                Text("Download video and audio", style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onTertiaryContainer)
            }
            Text("Paste a link from $SITES_LINE. Save it as MP4 video or as music.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                modifier = Modifier.padding(top = 6.dp, bottom = 12.dp))
            FilledTonalButton(onClick = onOpen) {
                Icon(Icons.Rounded.ContentPaste, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Paste a link")
            }
        }
    }
}
