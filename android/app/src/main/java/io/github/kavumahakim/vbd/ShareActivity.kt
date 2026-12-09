package io.github.kavumahakim.vbd

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat

/**
 * "Share → Download" and "Open with → Download": queues the link with the
 * current settings and closes at once, so the user stays in YouTube, Spotify
 * or the browser while the download runs under its notification.
 */
class ShareActivity : ComponentActivity() {
    private val askNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return // Recreated while asking for notifications.

        val count = Downloads.addLinks(linkText(intent), SettingsStore.current)
        val message = when (count) {
            0 -> "No link found in what was shared."
            1 -> "Downloading…"
            else -> "Downloading $count links…"
        }
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

        // Without notifications on Android 13+ the download runs unseen: ask once, here.
        if (count > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            finish()
        }
    }

    /** The shared text (title and link) or the opened URL. */
    private fun linkText(intent: Intent?): String = when (intent?.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
        Intent.ACTION_VIEW -> intent.dataString.orEmpty()
        else -> ""
    }
}
