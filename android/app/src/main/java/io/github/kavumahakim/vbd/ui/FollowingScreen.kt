package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.kavumahakim.vbd.Channel
import io.github.kavumahakim.vbd.Downloads
import io.github.kavumahakim.vbd.Follow
import io.github.kavumahakim.vbd.Follows
import io.github.kavumahakim.vbd.PlayerConnection
import io.github.kavumahakim.vbd.SearchResult
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.Song
import io.github.kavumahakim.vbd.Ytdlp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The channels, artists and playlists being followed, and what they put online since. */
@Composable
fun FollowingScreen(snackbar: SnackbarHostState, onBack: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val follows by Follows.list.collectAsState()
    val busy by Follows.busy.collectAsState()
    var adding by rememberSaveable { mutableStateOf(false) }
    val news = remember(follows) { follows.flatMap { f -> f.news.map { f to it } } }
    val songs = remember(news) { news.map { (f, u) -> Song(u.url, u.title, f.title, u.thumbnail) } }
    fun say(text: String) { scope.launch { snackbar.currentSnackbarData?.dismiss(); snackbar.showSnackbar(text) } }

    ScreenScaffold(
        title = "Following", snackbar = snackbar, modifier = modifier,
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
        actions = {
            if (busy) {
                Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp) }
            } else if (follows.isNotEmpty()) {
                IconButton(onClick = {
                    Follows.checkNow { found ->
                        say(when (found) {
                            null -> "Could not check. Are you online?"
                            0 -> "Nothing new"
                            1 -> "1 new upload"
                            else -> "$found new uploads"
                        })
                    }
                }) { Icon(Icons.Rounded.Refresh, contentDescription = "Check for new uploads") }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(onClick = { adding = true },
                icon = { Icon(Icons.Rounded.Add, null) }, text = { Text("Follow") })
        },
    ) { inner ->
        LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = inner.calculateTopPadding(), bottom = 104.dp)) {
            if (follows.isEmpty()) item {
                EmptyState(Icons.Rounded.NotificationsActive, "Nobody followed yet",
                    "Follow a YouTube channel, an artist or a playlist to hear about new uploads, or have them downloaded for you.")
            }
            if (news.isNotEmpty()) {
                item(key = "news-h") {
                    Row(Modifier.fillMaxWidth().padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("New", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { Follows.clearNews() }) { Text("Clear") }
                        TextButton(onClick = {
                            follows.filter { it.news.isNotEmpty() }.forEach { f ->
                                Downloads.addSearchResults(f.news.map { SearchResult(it.title, it.url, f.title, null, null, it.thumbnail) },
                                    SettingsStore.current, f.title)
                            }
                            Follows.clearNews()
                            say("Downloading ${news.size}")
                        }) { Text("Download all") }
                    }
                }
                itemsIndexed(songs, key = { i, s -> "$i:${s.key}" }) { i, song ->
                    SongRow(song, onClick = { PlayerConnection.play(context, songs.map { it.toPlayItem() }, i) }, say = ::say)
                }
            }
            if (follows.isNotEmpty()) {
                item(key = "follows-h") {
                    Column(Modifier.padding(start = 8.dp, top = 16.dp, bottom = 4.dp)) {
                        Text("Channels and playlists", style = MaterialTheme.typography.titleLarge)
                        Text("Switch one on to download its new uploads by itself, on Wi-Fi.", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                items(follows, key = { it.url }) { f -> FollowRow(f, ::say) }
            }
        }
    }
    if (adding) FollowSheet("", onDismiss = { adding = false }, say = ::say)
}

@Composable
private fun FollowRow(f: Follow, say: (String) -> Unit) {
    ListItem(
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Artwork(f.thumbnail, "", audio = true, modifier = Modifier.size(48.dp), corner = 24.dp) },
        headlineContent = { Text(f.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(if (f.auto) "Downloads new uploads" else "Tells you about new uploads") },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(f.auto, { Follows.setAuto(f.url, it) }, Modifier.semantics { contentDescription = "Download new uploads from ${f.title}" })
                IconButton(onClick = { Follows.remove(f.url); say("No longer following ${f.title}") }) {
                    Icon(Icons.Rounded.Close, contentDescription = "Stop following ${f.title}")
                }
            }
        },
    )
}

/** Finds a channel by name, or takes a link, and follows it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FollowSheet(initial: String, onDismiss: () -> Unit, say: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val askNotifications = rememberNotificationAsk()
    var query by rememberSaveable { mutableStateOf(initial) }
    var found by remember { mutableStateOf<List<Channel>>(emptyList()) }
    var work by remember { mutableStateOf<Job?>(null) }
    var message by remember { mutableStateOf("") }

    fun run(block: suspend () -> Unit) {
        work?.cancel()
        message = ""
        work = scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = Ytdlp.cleanError(e.message ?: e.toString())
            }
            work = null
        }
    }
    fun follow(url: String, title: String = "", thumbnail: String = "") = run {
        val name = Follows.add(url, title, thumbnail)
        askNotifications()
        say("Following $name")
        onDismiss()
    }
    fun search() {
        if (query.isBlank()) return
        val link = Ytdlp.extractLinks(query).firstOrNull()
        if (link != null) follow(link) else run {
            found = Follows.find(query)
            if (found.isEmpty()) message = "No channel found with that name."
        }
    }
    LaunchedEffect(Unit) { if (initial.isNotEmpty()) search() }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
            Text("Follow", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
            Spacer(Modifier.height(12.dp))
            OutlinedTextField(
                query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                placeholder = { Text("Artist, channel or playlist link") },
                trailingIcon = {
                    if (work != null) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = ::search) { Icon(Icons.Rounded.Search, contentDescription = "Find") }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { search() }),
            )
            if (message.isNotEmpty()) {
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(start = 8.dp, top = 8.dp))
            }
            LazyColumn(contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                items(found, key = { it.url }) { c ->
                    ListItem(
                        modifier = Modifier.clip(RoundedCornerShape(16.dp))
                            .clickable(enabled = work == null) { follow(c.url, c.title, c.thumbnail) },
                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                        leadingContent = { Artwork(c.thumbnail, "", audio = true, modifier = Modifier.size(48.dp), corner = 24.dp) },
                        headlineContent = { Text(c.title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = if (c.followers <= 0) null else {
                            { Text(Ytdlp.formatViews(c.followers).replace("views", "subscribers")) }
                        },
                    )
                }
            }
        }
    }
}

/** The way to [FollowingScreen] on Home. */
@Composable
fun FollowingCard(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    val follows by Follows.list.collectAsState()
    val news = follows.sumOf { it.news.size }
    ListItem(
        modifier = modifier.clip(RoundedCornerShape(24.dp)).clickable(onClick = onOpen),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        leadingContent = { Icon(Icons.Rounded.NotificationsActive, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text("Following") },
        supportingContent = {
            Text(when {
                follows.isEmpty() -> "Get new uploads from channels and artists"
                news > 0 -> if (news == 1) "1 new upload" else "$news new uploads"
                else -> follows.joinToString(", ") { it.title }
            }, maxLines = 1, overflow = TextOverflow.Ellipsis)
        },
    )
}
