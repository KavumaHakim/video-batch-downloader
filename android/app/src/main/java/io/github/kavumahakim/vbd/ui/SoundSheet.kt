package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import io.github.kavumahakim.vbd.Equalizer
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.SleepTimer
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

const val MAX_KEY = 6

/** How many half steps (semitones) a pitch is above or below the song's own. */
internal fun keyOf(pitch: Float): Int = (12 * log2(pitch)).roundToInt()

internal fun Player.setKey(steps: Int) {
    playbackParameters = PlaybackParameters(playbackParameters.speed, 2f.pow(steps.coerceIn(-MAX_KEY, MAX_KEY) / 12f))
}

internal fun signed(n: Int) = if (n > 0) "+$n" else "$n"

/** The song's key and the equalizer. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SoundSheet(player: Player, pitch: Float, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        SoundControls(player, pitch)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SoundControls(player: Player, pitch: Float) {
    val settings by SettingsStore.state.collectAsState()
    val gains = Equalizer.gains(settings.equalizer)
    val key = keyOf(pitch)
    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Key", style = MaterialTheme.typography.titleLarge)
                Text("Higher or lower, at the same speed", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FilledTonalIconButton(onClick = { player.setKey(key - 1) }, enabled = key > -MAX_KEY) {
                Icon(Icons.Rounded.Remove, contentDescription = "Lower the key")
            }
            TextButton(onClick = { player.setKey(0) }, enabled = key != 0,
                modifier = Modifier.width(72.dp).semantics { contentDescription = "Key ${signed(key)}, reset" }) {
                Text(signed(key), style = MaterialTheme.typography.titleLarge)
            }
            FilledTonalIconButton(onClick = { player.setKey(key + 1) }, enabled = key < MAX_KEY) {
                Icon(Icons.Rounded.Add, contentDescription = "Raise the key")
            }
        }
        Spacer(Modifier.height(24.dp))
        Text("Equalizer", style = MaterialTheme.typography.titleLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Equalizer.PRESETS.forEach { (name, value) ->
                FilterChip(selected = value == gains.joinToString(","), label = { Text(name) },
                    onClick = { SettingsStore.update { it.copy(equalizer = value) } })
            }
        }
        Equalizer.BANDS.forEachIndexed { i, hz ->
            val name = if (hz < 1000) "$hz Hz" else "${"%.1f".format(hz / 1000f).removeSuffix(".0").removeSuffix(",0")} kHz"
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(name, style = MaterialTheme.typography.labelLarge, modifier = Modifier.width(64.dp))
                Slider(
                    value = gains[i].toFloat(),
                    onValueChange = { v ->
                        val changed = gains.toMutableList().also { it[i] = v.roundToInt() }.joinToString(",")
                        if (changed != settings.equalizer) SettingsStore.update { it.copy(equalizer = changed) }
                    },
                    valueRange = -Equalizer.MAX_DB.toFloat()..Equalizer.MAX_DB.toFloat(),
                    modifier = Modifier.weight(1f).semantics { contentDescription = name },
                )
                Text("${signed(gains[i])} dB", style = MaterialTheme.typography.labelLarge, textAlign = TextAlign.End,
                    modifier = Modifier.width(56.dp))
            }
        }
    }
}

/** Stop after some minutes, or when this song ends. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SleepSheet(onDismiss: () -> Unit) {
    val at by SleepTimer.stopAt.collectAsState()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 32.dp)) {
            Text("Sleep timer", style = MaterialTheme.typography.titleLarge)
            Text(if (at == SleepTimer.OFF) "Pauses the music by itself" else SleepTimer.label(at),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(5, 15, 30, 45, 60, 90).forEach { m ->
                    FilterChip(selected = false, label = { Text("$m min") }, onClick = { SleepTimer.start(m); onDismiss() })
                }
                FilterChip(selected = at == SleepTimer.END_OF_SONG, label = { Text("End of song") },
                    onClick = { SleepTimer.stopAt.value = SleepTimer.END_OF_SONG; onDismiss() })
                if (at != SleepTimer.OFF) {
                    FilterChip(selected = false, label = { Text("Turn off") },
                        onClick = { SleepTimer.stopAt.value = SleepTimer.OFF; onDismiss() })
                }
            }
        }
    }
}
