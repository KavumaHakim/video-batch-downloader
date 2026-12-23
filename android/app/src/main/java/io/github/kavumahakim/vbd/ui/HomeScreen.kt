package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Radio
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kavumahakim.vbd.Discover
import io.github.kavumahakim.vbd.MusicStore
import io.github.kavumahakim.vbd.PlayerConnection
import io.github.kavumahakim.vbd.Song
import io.github.kavumahakim.vbd.Tracks
import kotlinx.coroutines.launch
import java.util.Calendar

@Composable
fun HomeScreen(
    snackbar: SnackbarHostState,
    hasMedia: Boolean,
    onOpenSettings: () -> Unit,
    onOpenGuide: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenDownloads: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenFollowing: () -> Unit,
    onOpenTv: () -> Unit,
    onPlaying: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val history by MusicStore.history.collectAsState()
    val liked by MusicStore.liked.collectAsState()
    val playlists by MusicStore.playlists.collectAsState()
    val saved by MusicStore.savedQueue.collectAsState()
    val recent = remember(history) { MusicStore.recent(12) }
    val picks = remember(history) { MusicStore.topPlayed(8) }
    val seeds = remember(history) { MusicStore.mixSeeds(6) }
    val searches by MusicStore.searches.collectAsState()
    val shelves by Discover.shelves.collectAsState()
    var opened by remember { mutableStateOf<Discover.Pick?>(null) }
    LaunchedEffect(searches) { Discover.refresh() }
    fun say(text: String) {
        scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) }
    }
    fun play(songs: List<Song>, start: Int = 0, positionMs: Long = 0) {
        PlayerConnection.play(context, songs.map { it.toPlayItem() }, start, positionMs)
    }

    ScreenScaffold(
        title = greeting(),
        snackbar = snackbar,
        modifier = modifier,
        actions = {
            IconButton(onClick = onOpenGuide) { Icon(Icons.AutoMirrored.Rounded.HelpOutline, contentDescription = "How to use the app") }
            IconButton(onClick = onOpenSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
        },
    ) { inner ->
        LazyColumn(
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = inner.calculateTopPadding(), bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (history.isEmpty() && liked.isEmpty() && playlists.isEmpty()) {
                item {
                    EmptyState(
                        Icons.Rounded.Headphones,
                        "Start listening",
                        "Search for a song and tap ▶. What you play shows up here, with mixes made from it.",
                    )
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        Button(onClick = onOpenSearch) {
                            Icon(Icons.Rounded.Search, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text("Find music")
                        }
                    }
                }
            }

            // Where you left off, when the player is empty (the queue usually comes back on its own).
            val q = saved
            if (q != null && !hasMedia) {
                item(key = "resume") {
                    val song = q.songs.getOrNull(q.index) ?: q.songs.first()
                    Card(
                        onClick = { play(q.songs, q.index, q.positionMs); onPlaying() },
                        shape = RoundedCornerShape(24.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    ) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Artwork(song.artwork, song.fileUri, audio = true, modifier = Modifier.size(56.dp), corner = 14.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Pick up where you left off", style = MaterialTheme.typography.labelMedium)
                                Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                            }
                            FilledIconButton(onClick = { play(q.songs, q.index, q.positionMs); onPlaying() }) {
                                Icon(Icons.Rounded.PlayArrow, contentDescription = "Resume")
                            }
                        }
                    }
                }
            }

            // The app opens on music, so keep saying it downloads too.
            item(key = "download") { DownloadPromoCard(onOpenDownloads, Modifier.padding(top = 8.dp)) }
            item(key = "following") { FollowingCard(onOpenFollowing, Modifier.padding(top = 8.dp)) }
            item(key = "tv") { TvCard(onOpenTv, Modifier.padding(top = 8.dp)) }

            if (recent.isNotEmpty()) {
                item(key = "recent-h") { SectionHeader("Recently played") }
                item(key = "recent") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        itemsIndexed(recent, key = { _, s -> s.key }) { i, song ->
                            SongCard(song) { play(recent, i) }
                        }
                    }
                }
            }

            if (seeds.isNotEmpty()) {
                item(key = "mixes-h") { SectionHeader("Mixes for you") }
                item(key = "mixes") {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(seeds, key = { it.key }) { seed ->
                            MixCard(seed) {
                                PlayerConnection.startRadio(context, seed)
                                say("Starting a mix from ${seed.title}…")
                            }
                        }
                    }
                }
            }

            for ((name, found) in listOf("Recommended for you" to shelves.forYou, "Trending" to shelves.trending)) {
                if (found.isEmpty()) continue
                item(key = "$name-h") { SectionHeader(name) }
                item(key = name) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items(found, key = { it.link }) { pick -> PickCard(pick) { opened = pick } }
                    }
                }
            }

            if (picks.size >= 3) {
                item(key = "picks-h") {
                    SectionHeader("Quick picks", "Play all") { play(picks); onPlaying() }
                }
                itemsIndexed(picks, key = { _, s -> "pick:" + s.key }) { i, song ->
                    SongRow(song, onClick = { play(picks, i) }, say = ::say)
                }
            }

            item(key = "lists-h") { SectionHeader("Your playlists") }
            item(key = "lists") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    item(key = "liked") {
                        PlaylistCard("Liked songs", "${liked.size} songs", liked, liked = true) {
                            onOpenPlaylist(MusicStore.LIKED_ID)
                        }
                    }
                    items(playlists, key = { it.id }) { p ->
                        PlaylistCard(p.name, "${p.songs.size} songs", p.songs) { onOpenPlaylist(p.id) }
                    }
                }
            }
        }
    }
    opened?.let { pick ->
        PickSheet(pick, onPlay = { songs, i -> opened = null; play(songs, i); onPlaying() }, onDismiss = { opened = null }, say = ::say)
    }
}

/** A playlist from Spotify or YouTube Music. */
@Composable
private fun PickCard(pick: Discover.Pick, onClick: () -> Unit) {
    Column(Modifier.width(148.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(6.dp)) {
        Artwork(pick.artwork, "", audio = true, modifier = Modifier.fillMaxWidth().aspectRatio(1f), corner = 20.dp)
        Spacer(Modifier.height(8.dp))
        Text(pick.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(pick.source, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** What is in [pick], to play as it is or keep as a playlist. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickSheet(pick: Discover.Pick, onPlay: (List<Song>, Int) -> Unit, onDismiss: () -> Unit, say: (String) -> Unit) {
    var ready by remember(pick) { mutableStateOf(false) }      // the covers are in too, so they are saved with the songs
    val found by produceState<Result<List<Song>>?>(null, pick) {
        value = runCatching { Tracks.importLink(pick.link) { value = Result.success(it) }.second }
        ready = true
    }
    val songs = found?.getOrNull().orEmpty()
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 24.dp)) {
            Text(pick.title, style = MaterialTheme.typography.titleLarge)
            Text(if (songs.isEmpty()) pick.source else "${pick.source} · ${songs.size} songs",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { onPlay(songs, 0) }, enabled = songs.isNotEmpty()) { Text("Play") }
                FilledTonalButton(
                    onClick = { MusicStore.createPlaylist(pick.title, songs); say("Saved to your playlists"); onDismiss() },
                    enabled = ready && songs.isNotEmpty(),
                ) { Text("Save to my playlists") }
            }
        }
        val state = found
        when {
            state == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(24.dp))
            songs.isEmpty() -> Text("Couldn't open this playlist: ${state.exceptionOrNull()?.message ?: "it has no songs"}",
                Modifier.padding(24.dp))
            else -> LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
                itemsIndexed(songs) { i, song -> SongRow(song, onClick = { onPlay(songs, i) }, say = say) }
            }
        }
    }
}

@Composable
private fun MixCard(seed: Song, onClick: () -> Unit) {
    Column(Modifier.width(148.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(6.dp)) {
        Box {
            Artwork(seed.artwork, "", audio = true, modifier = Modifier.fillMaxWidth().aspectRatio(1f), corner = 20.dp)
            Pill("Mix", Icons.Rounded.Radio, MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer, Modifier.align(Alignment.BottomStart).padding(8.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(seed.artist.ifEmpty { seed.title } + " mix", style = MaterialTheme.typography.titleSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text("Based on ${seed.title}", style = MaterialTheme.typography.bodySmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun PlaylistCard(name: String, subtitle: String, songs: List<Song>, liked: Boolean = false, onClick: () -> Unit) {
    Column(Modifier.width(148.dp).clip(RoundedCornerShape(20.dp)).clickable(onClick = onClick).padding(6.dp)) {
        PlaylistCover(songs, Modifier.fillMaxWidth().aspectRatio(1f), liked = liked)
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(if (liked) Icons.Rounded.Favorite else Icons.AutoMirrored.Rounded.QueueMusic, null,
                Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(4.dp))
            Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun greeting(): String = when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}
