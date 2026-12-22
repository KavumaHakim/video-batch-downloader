package io.github.kavumahakim.vbd.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import io.github.kavumahakim.vbd.LyricLine
import io.github.kavumahakim.vbd.SongInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The user's own lyrics for [song], in two steps: Words is plain text to type or
 * paste, Timing sets when each line starts by tapping along. [now] is the player
 * as it is at this moment, which may have moved on to another song.
 */
@Composable
fun LyricsEditor(player: Player, song: PlayerUi, now: PlayerUi, initial: String, onDone: (saved: Boolean) -> Unit) {
    val start = remember { SongInfo.toLines(initial) }
    var lines by remember { mutableStateOf(start) }
    var words by remember { mutableStateOf(start.joinToString("\n") { it.words }) }
    var timing by remember { mutableStateOf(false) }
    var next by remember { mutableIntStateOf(0) }   // the line the next tap times
    var leaving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    // The song starts over at its end instead of moving on while it is being timed.
    DisposableEffect(player) {
        val repeat = player.repeatMode
        player.repeatMode = Player.REPEAT_MODE_ONE
        onDispose { player.repeatMode = repeat }
    }

    fun applyWords() {
        if (words != lines.joinToString("\n") { it.words }) lines = SongInfo.retime(lines, words)
    }
    fun show(step: Boolean) {
        if (step == timing) return
        if (step) {
            applyWords()
            next = lines.indexOfFirst { it.time == null && it.words.isNotBlank() }.takeIf { it >= 0 } ?: lines.size
        } else words = lines.joinToString("\n") { it.words }
        timing = step
    }
    fun close() {
        if (!timing) applyWords()
        if (lines == start) onDone(false) else leaving = true
    }
    BackHandler { close() }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding()) {
            Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::close) { Icon(Icons.Rounded.Close, contentDescription = "Close without saving") }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text("Edit lyrics", style = MaterialTheme.typography.titleLarge)
                    Text(song.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(onClick = {
                    if (!timing) applyWords()
                    scope.launch {
                        withContext(Dispatchers.IO) { SongInfo.saveOwn(song.subtitle, song.title, lines) }
                        onDone(true)
                    }
                }) { Text("Save") }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                listOf(false to "Words", true to "Timing").forEachIndexed { i, (step, label) ->
                    SegmentedButton(selected = timing == step, onClick = { show(step) }, enabled = !step || words.isNotBlank(),
                        shape = SegmentedButtonDefaults.itemShape(i, 2), icon = {}) { Text(label) }
                }
            }
            if (!timing) {
                WordsStep(words, { words = it }, Modifier.weight(1f))
            } else {
                TimingStep(
                    lines, next, now, sameSong = now.mediaUri == song.mediaUri,
                    onPick = { i -> next = i; lines[i].time?.let { player.seekTo((it - 2000).coerceAtLeast(0)) } },
                    onPlayPause = { if (now.playing) player.pause() else player.play() },
                    onBack = { player.seekTo((player.currentPosition - 3000).coerceAtLeast(0)) },
                    onRestart = { next = SongInfo.nextWords(lines, 0); player.seekTo(0); player.play() },
                    onTap = {
                        val at = player.currentPosition
                        lines = lines.mapIndexed { i, l -> if (i == next) l.copy(time = at) else l }
                        next = SongInfo.nextWords(lines, next + 1)
                    },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            title = { Text("Discard your changes?") },
            confirmButton = { TextButton(onClick = { onDone(false) }) { Text("Discard") } },
            dismissButton = { TextButton(onClick = { leaving = false }) { Text("Keep editing") } },
        )
    }
}

@Composable
internal fun WordsStep(words: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    TextField(
        words, onChange,
        placeholder = { Text("Type or paste the lyrics, one line at a time.\n\nLeave this empty and save to use the lyrics found online.",
            style = MaterialTheme.typography.bodyLarge) },
        textStyle = MaterialTheme.typography.titleMedium.copy(lineHeight = 30.sp, fontWeight = FontWeight.Normal),
        shape = RoundedCornerShape(20.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth().padding(16.dp),
    )
}

@Composable
internal fun TimingStep(
    lines: List<LyricLine>, next: Int, now: PlayerUi, sameSong: Boolean, onPick: (Int) -> Unit,
    onPlayPause: () -> Unit, onBack: () -> Unit, onRestart: () -> Unit, onTap: () -> Unit, modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val list = rememberLazyListState()
    LaunchedEffect(next) {
        if (next < lines.size) list.animateScrollToItem(next, -list.layoutInfo.viewportSize.height / 3)
    }
    Column(modifier) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
            itemsIndexed(lines) { i, line ->
                if (line.words.isBlank() && line.time == null) return@itemsIndexed
                val chosen = i == next
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (chosen) colors.secondaryContainer else Color.Transparent)
                        .clickable(onClickLabel = "Time this line") { onPick(i) }.padding(horizontal = 12.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        line.time?.let { SongInfo.lrcStamp(it).substring(1, 8) } ?: "–",
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        color = if (chosen) colors.onSecondaryContainer else colors.onSurfaceVariant,
                        modifier = Modifier.width(68.dp),
                    )
                    Text(
                        line.words.ifEmpty { "♪" }, style = MaterialTheme.typography.titleMedium,
                        color = if (chosen) colors.onSecondaryContainer else colors.onSurface,
                    )
                }
            }
        }
        Column(
            Modifier.fillMaxWidth().background(colors.surfaceContainer, RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val sung = lines.filter { it.words.isNotBlank() }
            val timed = sung.count { it.time != null }
            Text(
                if (timed == sung.size) "Every line is timed. Tap a line to correct it."
                else "$timed of ${sung.size} lines timed. The lyrics follow the song once all of them are.",
                style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onPlayPause) {
                    Icon(if (now.playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = if (now.playing) "Pause" else "Play")
                }
                IconButton(onClick = onBack) { Icon(Icons.Rounded.Replay, contentDescription = "Back 3 seconds") }
                Text(SongInfo.lrcStamp(now.position).substring(1, 6), modifier = Modifier.weight(1f).padding(start = 8.dp),
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
                TextButton(onClick = onRestart) { Text("Start from the top") }
            }
            Button(
                onClick = { if (now.playing) onTap() else onPlayPause() },
                enabled = sameSong && next < lines.size,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().height(88.dp),
            ) {
                Text(
                    when {
                        !sameSong -> "Another song is playing"
                        next >= lines.size -> "All done"
                        now.playing -> "Tap when this line starts"
                        else -> "Play the song"
                    },
                    style = MaterialTheme.typography.titleLarge,
                )
            }
        }
    }
}
