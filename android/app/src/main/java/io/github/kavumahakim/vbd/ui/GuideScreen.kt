package io.github.kavumahakim.vbd.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.ContentCut
import androidx.compose.material.icons.rounded.DirectionsCar
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Equalizer
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lyrics
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.SettingsBackupRestore
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Widgets
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import io.github.kavumahakim.vbd.MediaSaver

/** Where a guide's button leads. */
enum class GuideLink(val label: String) {
    Downloads("Open Downloads"), Search("Open Search"), Library("Open Library"), Settings("Open Settings")
}

private class Guide(
    val icon: ImageVector, val title: String, val steps: List<String>, val tip: String? = null, val link: GuideLink? = null,
)

/** Names of buttons and screens are in **bold**; keep them the same as on the screens themselves. */
private val GUIDES = listOf(
    Guide(Icons.Rounded.Download, "Download from a link", listOf(
        "Copy the link of a video or song in the app or website it is on.",
        "Open **Downloads** and tap **Paste**. For several links, put each on its own line.",
        "Choose **Video** or **Audio only**.",
        "Tap **Download**. A card shows the progress, and you can leave the app meanwhile.",
    ), "Tap **Play** instead to listen to a YouTube or Spotify link without saving it.", GuideLink.Downloads),
    Guide(Icons.Rounded.Share, "Download from another app", listOf(
        "In YouTube, Instagram, TikTok or a browser, tap **Share**.",
        "Choose **Download now**. It starts at once with your current settings, and you stay where you are.",
    ), "Choose **Video Batch Downloader** in the share menu instead to pick video or audio first."),
    Guide(Icons.Rounded.Search, "Find and play music", listOf(
        "Open **Search**, pick a site such as YouTube Music, and type a song or artist.",
        "Tap ▶ to listen right away.",
        "To save songs instead, tap each result to tick it, then tap **Download**.",
    ), "The ⋮ beside a song has **Play next**, **Add to queue** and **Start radio**, which plays songs like it.", GuideLink.Search),
    Guide(Icons.Rounded.PlayCircle, "Use the player", listOf(
        "Tap the small player above the tabs to open it full size.",
        "Tap **Video** at the top to watch, or **Audio** to go back to the cover.",
        "Drag the seek bar to move through the song. The buttons beside play skip 10 seconds.",
        "The bottom row has shuffle, repeat, speed, lyrics and the queue.",
        "Tap ⬇ to save a song you are streaming, or ♥ to like it.",
    ), "Change how the seek bar looks in ⋮ → **Seek bar style**."),
    Guide(Icons.Rounded.LiveTv, "Watch live TV", listOf(
        "On **Home**, tap **Live TV**.",
        "Browse by **Country**, **Category** or **Language**, then tap the name below to pick another one.",
        "Tap a channel to watch it. If there is no picture, tap **Video** at the top of the player.",
        "If a channel doesn't play, it may be off the air or closed to your country. Try another one.",
    ), "The channels are free ones collected by the iptv-org and Free-TV projects. The app doesn't run them. TV uses a lot of mobile data."),
    Guide(Icons.Rounded.Mic, "Sing karaoke", listOf(
        "Play a song, open the player and swipe the cover to the lyrics.",
        "Tap **Karaoke**. The singing is turned down and the words get bigger.",
        "Sing the bright line. Tap any line to jump to it.",
        "Drag **Singer** to keep a little of the voice as a guide.",
        "Tap **Karaoke** again to bring the singer back.",
    ), "It works best on studio recordings. A trace of the voice, such as an s or a t, can stay, and live or mono recordings change little."),
    Guide(Icons.Rounded.Equalizer, "Change the key and the sound", listOf(
        "In the player, tap ⋮ → **Key and equalizer**.",
        "Tap **+** or **−** to raise or lower the song. Its speed stays the same.",
        "Pick a preset such as **Full bass & treble**, or drag the sliders yourself.",
    ), "The equalizer stays on for every song until you choose **Flat**."),
    Guide(Icons.Rounded.Bedtime, "Fall asleep to music", listOf(
        "In the player, tap ⋮ → **Sleep timer**.",
        "Choose how many minutes to keep playing, or **End of song**.",
        "To cancel, open it again and tap **Turn off**.",
    )),
    Guide(Icons.Rounded.Widgets, "Control music from the home screen", listOf(
        "Hold an empty spot on your phone's home screen and tap **Widgets**.",
        "Find **Video Batch Downloader** and drag the player onto the screen.",
        "Play, skip or like the song from there. Tap the cover to open the app.",
    )),
    Guide(Icons.Rounded.Lyrics, "See and edit lyrics", listOf(
        "In the player, swipe the cover to the left. Swipe back for the cover.",
        "Timed lyrics follow the song. Tap a line to play from it.",
        "If they are early or late, hold the line being sung and they all move to match.",
        "If they are missing or wrong, tap **Add lyrics** or **Edit** and type or paste the words.",
        "To time them, open **Timing**, play the song, and tap the big button as each line starts.",
        "Tap **Save**. Your lyrics stay on the phone and work offline.",
    )),
    Guide(Icons.Rounded.Favorite, "Likes and playlists", listOf(
        "Tap ♥ in the player to add a song to **Liked songs**.",
        "To add one to a playlist, tap its ⋮, then **Add to playlist**.",
        "Your playlists are in **Library** → **Playlists**. Tap **New playlist** to make one.",
        "**Import from link** copies a Spotify or YouTube playlist. Your own must be public or unlisted first.",
        "On **Home**, tap a playlist under **Recommended for you** or **Trending** to play it, or **Save to my playlists**.",
        "Open a playlist and tap ⬇ to save every song in it as audio or video.",
    ), link = GuideLink.Library),
    Guide(Icons.AutoMirrored.Rounded.PlaylistPlay, "Download a playlist or channel", listOf(
        "Paste the playlist, channel or album link in **Downloads**.",
        "Tap **Download**. Each video gets its own card.",
        "To take only some, set **Videos per playlist** in Settings first.",
    ), "Spotify links work too. Spotify's own audio is protected, so each song is found on YouTube Music or SoundCloud.", GuideLink.Downloads),
    Guide(Icons.Rounded.NotificationsActive, "Follow a channel or artist", listOf(
        "On **Home**, tap **Following**, then **Follow**.",
        "Type a name and tap **Find**, or paste a channel or playlist link. Then pick the right one.",
        "You get a notification when something new is out.",
        "Switch a channel on to have its new uploads downloaded by themselves, on Wi-Fi.",
    ), "In the player, ⋮ → **Follow artist** does the same for the song playing."),
    Guide(Icons.Rounded.ContentCut, "Save only a part", listOf(
        "Paste one video link in **Downloads** and tap **Only save a part**.",
        "Type where to start and end, such as 1:30 and 2:15, and tap **Use**.",
        "Tap **Download clip**.",
    ), "For the song playing, tap ⬇ in the player, then **Only a part…**.", GuideLink.Downloads),
    Guide(Icons.Rounded.Tune, "Choose quality and format", listOf(
        "Open **Settings**.",
        "**Video** → **Quality** sets the highest resolution to save.",
        "**Audio** → **Format** and **Bitrate** set how songs are saved. MP3 plays everywhere.",
        "**Streaming** has separate quality settings for Wi-Fi and mobile data.",
    ), "A lower quality downloads faster and takes less space.", GuideLink.Settings),
    Guide(Icons.Rounded.Folder, "Find what you saved", listOf(
        "Open **Library** → **On this phone** to play anything you saved.",
        "Tap ⋮ beside a file to share it, open it in another app, or delete it.",
        "In a file manager, look in **${MediaSaver.LOCATION}**.",
    ), link = GuideLink.Library),
    Guide(Icons.Rounded.LibraryMusic, "Import songs already on your phone", listOf(
        "Open **Library** → **On this phone** and tap **Import**.",
        "Choose **Songs or videos** and hold one to pick several, or **A whole folder**. Songs you add to that folder later show up too.",
        "Play a song and swipe the cover to the left for its lyrics.",
    ), "Files are not copied, so moving or deleting one on your phone stops it playing here.", GuideLink.Library),
    Guide(Icons.Rounded.SettingsBackupRestore, "Keep your playlists safe", listOf(
        "Open **Settings** → **Backup** and tap **Save playlists and likes**.",
        "Choose where to keep the file, such as Google Drive.",
        "On a new phone, tap **Restore playlists and likes** and pick that file.",
    ), "Uninstalling the app erases your playlists, so save a copy first.", GuideLink.Settings),
    Guide(Icons.Rounded.DirectionsCar, "Listen in the car", listOf(
        "On your phone, open the **Android Auto** settings and tap **Version** until developer mode turns on.",
        "Tap ⋮ → **Developer settings** and turn on **Unknown sources**.",
        "Connect to the car and open **Video Batch Downloader** there to browse your playlists.",
    ), "Android Auto hides apps that are not from Google Play until you do this."),
    Guide(Icons.Rounded.Build, "When a download fails", listOf(
        "Read the reason on the card, then tap **Retry**. Many failures pass by themselves.",
        "If it fails again, open **Settings** → **yt-dlp** and tap **Update**. Sites change often, and this keeps up with them.",
        "**Rate limited · waiting** means the site asked for a pause. It carries on by itself.",
        "**Already downloaded** means you saved it before. To save it again, use **Forget download history** in Settings.",
        "Private videos, and ones that need an account, can't be downloaded.",
    ), link = GuideLink.Settings),
)

/** How to use the app: short step-by-step guides, one open at a time. */
@Composable
fun GuideScreen(snackbar: SnackbarHostState, onBack: () -> Unit, onOpen: (GuideLink) -> Unit, modifier: Modifier = Modifier) {
    var open by rememberSaveable { mutableStateOf<String?>(GUIDES.first().title) }
    ScreenScaffold(
        title = "How to use the app", snackbar = snackbar, modifier = modifier,
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
    ) { inner ->
        LazyColumn(
            Modifier.fillMaxSize(),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = inner.calculateTopPadding() + 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(GUIDES, key = { it.title }) { guide ->
                GuideCard(guide, open == guide.title, { open = if (open == guide.title) null else guide.title }, onOpen)
            }
        }
    }
}

@Composable
private fun GuideCard(guide: Guide, open: Boolean, onToggle: () -> Unit, onOpen: (GuideLink) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle)
                .semantics { stateDescription = if (open) "Open" else "Closed" }.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(guide.icon, null, tint = colors.primary)
            Text(guide.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = colors.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Column(
                Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                guide.steps.forEachIndexed { i, step ->
                    Row {
                        Text("${i + 1}", style = MaterialTheme.typography.titleSmall, color = colors.primary, modifier = Modifier.width(24.dp))
                        Text(bold(step), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                guide.tip?.let {
                    Text(bold(it), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = 24.dp))
                }
                guide.link?.let { link ->
                    FilledTonalButton(onClick = { onOpen(link) }, modifier = Modifier.padding(start = 24.dp)) { Text(link.label) }
                }
            }
        }
    }
}

/** "Tap **Save**" with the marked words in bold. */
private fun bold(text: String) = buildAnnotatedString {
    text.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(part) } else append(part)
    }
}
