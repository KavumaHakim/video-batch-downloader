package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.kavumahakim.vbd.Clip

/** Asks for a start and an end. [onWhole], when given, offers to go back to the whole video. */
@Composable
fun ClipDialog(start: Int, end: Int, confirm: String, onDismiss: () -> Unit, onWhole: (() -> Unit)? = null, onConfirm: (Clip) -> Unit) {
    var from by rememberSaveable { mutableStateOf(Clip.time(start)) }
    var to by rememberSaveable { mutableStateOf(Clip.time(end)) }
    val clip = Clip.of(from, to)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Only save a part") },
        text = {
            Column {
                Text("Write times as minutes:seconds, like 1:30.")
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    OutlinedTextField(from, { from = it.take(8) }, Modifier.weight(1f), singleLine = true,
                        label = { Text("Start") }, isError = Clip.seconds(from) == null, shape = RoundedCornerShape(16.dp))
                    OutlinedTextField(to, { to = it.take(8) }, Modifier.weight(1f), singleLine = true,
                        label = { Text("End") }, isError = clip == null, shape = RoundedCornerShape(16.dp))
                }
            }
        },
        confirmButton = { TextButton(onClick = { clip?.let(onConfirm) }, enabled = clip != null) { Text(confirm) } },
        dismissButton = {
            if (onWhole != null) TextButton(onClick = onWhole) { Text("Whole video") }
            else TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}
