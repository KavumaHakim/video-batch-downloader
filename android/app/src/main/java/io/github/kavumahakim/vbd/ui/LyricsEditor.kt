package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.Player
import io.github.kavumahakim.vbd.SongInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The user's own lyrics for a song: type or paste the words, then time them with
 * Tap along (tap as each line starts while the song plays) or Stamp line.
 */
@Composable
fun LyricsEditor(player: Player, ui: PlayerUi, initial: String, onDone: (saved: Boolean) -> Unit) {
    var value by remember { mutableStateOf(TextFieldValue(initial)) }
    var tapping by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    fun stamp() {
        val (text, at) = SongInfo.stampLine(value.text, value.selection.start, player.currentPosition)
        val next = if (tapping) SongInfo.nextWords(text, at) else at
        value = TextFieldValue(text, TextRange(next))
        if (tapping && next >= text.length) tapping = false
    }

    Dialog(onDismissRequest = { onDone(false) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Lyrics · ${ui.title}", style = MaterialTheme.typography.titleMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TextButton(onClick = { onDone(false) }) { Text("Cancel") }
                    TextButton(onClick = {
                        scope.launch {
                            withContext(Dispatchers.IO) { SongInfo.saveOwn(ui.subtitle, ui.title, value.text) }
                            onDone(true)
                        }
                    }) { Text("Save") }
                }
                Text(
                    "One line per lyric line. Tap along plays the song from the start: tap as each line starts " +
                        "and its time is recorded. Stamp line times the line the cursor is on. " +
                        "Save with no text to go back to the lyrics found online.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(value, { if (!tapping) value = it }, readOnly = tapping,
                    modifier = Modifier.fillMaxWidth().weight(1f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { if (player.isPlaying) player.pause() else player.play() }) {
                        Icon(if (ui.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, contentDescription = "Play or pause")
                    }
                    IconButton(onClick = { player.seekTo((player.currentPosition - 3000).coerceAtLeast(0)) }) {
                        Icon(Icons.Rounded.Replay, contentDescription = "Back 3 seconds")
                    }
                    Text(SongInfo.lrcStamp(ui.position), style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.End) {
                        if (tapping) TextButton(onClick = { tapping = false }) { Text("Stop") }
                        else TextButton(onClick = ::stamp) { Text("Stamp line") }
                    }
                }
                if (tapping) {
                    val text = value.text
                    val at = value.selection.start.coerceIn(0, text.length)
                    val line = text.substring(at).substringBefore('\n')
                    Text("Next: ${line.ifBlank { "—" }}", style = MaterialTheme.typography.titleMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Button(onClick = ::stamp, modifier = Modifier.fillMaxWidth().height(96.dp)) {
                        Text("Tap", style = MaterialTheme.typography.headlineSmall)
                    }
                } else {
                    FilledTonalButton(
                        onClick = {
                            tapping = true
                            value = value.copy(selection = TextRange(SongInfo.nextWords(value.text, 0)))
                            player.seekTo(0)
                            player.play()
                        },
                        enabled = value.text.isNotBlank(),
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Tap along") }
                }
            }
        }
    }
}
