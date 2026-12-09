package io.github.kavumahakim.vbd.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.kavumahakim.vbd.AppUpdate
import io.github.kavumahakim.vbd.BuildConfig

/** Offers a new release from GitHub, and shows it downloading and installing. */
@Composable
fun UpdateDialog() {
    val context = LocalContext.current
    val state by AppUpdate.state.collectAsState()
    when (val st = state) {
        is AppUpdate.State.Available -> {
            val r = st.release
            AlertDialog(
                onDismissRequest = AppUpdate::dismiss,
                title = { Text("Version ${r.version} is available") },
                text = {
                    Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState())) {
                        Text("You have ${BuildConfig.VERSION_NAME}. " +
                            "The update is about ${r.apkSize / 1_048_576} MB.")
                        if (r.notes.isNotBlank()) {
                            Text(r.notes.trim(), style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(top = 12.dp))
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { AppUpdate.install(context, r) }) { Text("Download and install") } },
                dismissButton = {
                    Column {
                        TextButton(onClick = AppUpdate::dismiss) { Text("Later") }
                        TextButton(onClick = { AppUpdate.skip(context, r) }) { Text("Skip this version") }
                    }
                },
            )
        }
        is AppUpdate.State.Downloading -> AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading ${st.release.version}") },
            text = {
                if (st.progress >= 0) LinearProgressIndicator(progress = { st.progress }, Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
            },
            confirmButton = {},
        )
        is AppUpdate.State.NeedsPermission -> AlertDialog(
            onDismissRequest = AppUpdate::dismiss,
            title = { Text("Allow installing the update") },
            text = { Text("Android asks you to let this app install updates first. Turn on " +
                "\"Allow from this source\", come back, and tap Install again.") },
            confirmButton = {
                TextButton(onClick = {
                    context.startActivity(AppUpdate.permissionIntent(context))
                    AppUpdate.dismiss()
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = AppUpdate::dismiss) { Text("Cancel") } },
        )
        is AppUpdate.State.Failed -> if (st.release != null) AlertDialog(
            onDismissRequest = AppUpdate::dismiss,
            title = { Text("Update failed") },
            text = { Text(st.message) },
            confirmButton = {
                TextButton(onClick = {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(st.release.page)))
                    AppUpdate.dismiss()
                }) { Text("Open release page") }
            },
            dismissButton = { TextButton(onClick = AppUpdate::dismiss) { Text("Close") } },
        )
        else -> Unit
    }
}
