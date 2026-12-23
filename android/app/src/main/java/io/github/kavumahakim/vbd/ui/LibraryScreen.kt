package io.github.kavumahakim.vbd.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import io.github.kavumahakim.vbd.MusicStore
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.Song
import io.github.kavumahakim.vbd.PlaylistImport
import io.github.kavumahakim.vbd.Downloads
import io.github.kavumahakim.vbd.Imports
import io.github.kavumahakim.vbd.JobStatus
import io.github.kavumahakim.vbd.Library
import io.github.kavumahakim.vbd.LibraryItem
import io.github.kavumahakim.vbd.MediaSaver
import io.github.kavumahakim.vbd.PlayerConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun LibraryScreen(
    snackbar: SnackbarHostState,
    onPlaying: () -> Unit,
    onOpenPlaylist: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var section by rememberSaveable { mutableIntStateOf(0) } // 0 playlists, 1 files on the phone
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by Downloads.jobs.collectAsState()
    var items by remember { mutableStateOf<List<LibraryItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var filter by rememberSaveable { mutableIntStateOf(0) } // 0 all, 1 video, 2 audio
    var deleting by remember { mutableStateOf<LibraryItem?>(null) }     // while Android itself asks
    var search by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableIntStateOf(0) } // an index into SORTS
    var toDelete by remember { mutableStateOf<LibraryItem?>(null) }
    val finishedCount = jobs.count { it.status == JobStatus.Done }

    fun reload() {
        scope.launch {
            loading = true
            items = runCatching { Library.load(context) }.getOrDefault(emptyList())
            loading = false
        }
    }
    fun say(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }
    val importing by Imports.busy.collectAsState()
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) Imports.startFolder(context, it)
    }
    val pickFiles = rememberLauncherForActivityResult(PickLocalFiles) { Imports.start(context, it) }
    val importedVersion by Imports.version.collectAsState()
    LaunchedEffect(finishedCount, importedVersion) { reload() }
    LifecycleResumeEffect(Unit) {
        reload()
        Imports.refresh(context)
        onPauseOrDispose { }
    }
    // Android asks the user itself before deleting a file an earlier install saved.
    val confirmDelete = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) {
            deleting?.let { item -> MusicStore.forget(setOf(item.uri.toString())) }
            say("Deleted.")
            reload()
        }
    }

    val shown = when (filter) {
        1 -> items.filterNot { it.audio }
        2 -> items.filter { it.audio }
        else -> items
    }.filter { search.isBlank() || it.matches(search) }.let { list -> SORTS[sort].second?.let(list::sortedWith) ?: list }
    fun play(start: Int) {
        PlayerConnection.play(context, shown.map { it.toPlayItem() }, start)
        onPlaying()
    }

    ScreenScaffold(
        title = "Library",
        snackbar = snackbar,
        modifier = modifier,
        actions = {
            if (section == 1) IconButton(onClick = { reload() }) { Icon(Icons.Rounded.Refresh, contentDescription = "Refresh") }
            IconButton(onClick = onOpenSettings) { Icon(Icons.Rounded.Settings, contentDescription = "Settings") }
        },
        floatingActionButton = {
            if (section == 1 && shown.isNotEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { play(0) },
                    icon = { Icon(Icons.Rounded.PlayArrow, contentDescription = null) },
                    text = { Text("Play all") },
                )
            }
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(top = inner.calculateTopPadding())) {
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                listOf("Playlists", "On this phone").forEachIndexed { i, label ->
                    SegmentedButton(
                        selected = section == i,
                        onClick = { section = i },
                        shape = SegmentedButtonDefaults.itemShape(index = i, count = 2),
                    ) { Text(label) }
                }
            }
            if (section == 0) {
                PlaylistsSection(onOpenPlaylist)
                return@Column
            }
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                placeholder = { Text("Search your files") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (search.isNotEmpty()) IconButton(onClick = { search = "" }) { Icon(Icons.Rounded.Close, contentDescription = "Clear") }
                },
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item(key = "import") {
                    var choosing by remember { mutableStateOf(false) }
                    fun pick(open: () -> Unit) {
                        choosing = false
                        try {
                            open()
                        } catch (_: ActivityNotFoundException) {
                            say("This phone has no app for choosing files.")
                        }
                    }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        DropdownMenuItem(text = { Text("Songs or videos") }, leadingIcon = { Icon(Icons.Rounded.MusicNote, null) },
                            onClick = { pick { pickFiles.launch(arrayOf("audio/*", "video/*", "application/ogg")) } })
                        DropdownMenuItem(text = { Text("A whole folder") }, leadingIcon = { Icon(Icons.Rounded.Folder, null) },
                            onClick = { pick { pickFolder.launch(null) } })
                    }
                    AssistChip(
                        onClick = { choosing = true },
                        label = { Text(if (importing) "Importing…" else "Import") },
                        enabled = !importing,
                        leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(AssistChipDefaults.IconSize)) },
                    )
                }
                item(key = "sort") {
                    var choosing by remember { mutableStateOf(false) }
                    AssistChip(
                        onClick = { choosing = true }, label = { Text(SORTS[sort].first) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Sort, "Sort by", Modifier.size(AssistChipDefaults.IconSize)) },
                    )
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        SORTS.forEachIndexed { i, (label, _) ->
                            DropdownMenuItem(text = { Text(label) }, onClick = { sort = i; choosing = false })
                        }
                    }
                }
                val counts = listOf(items.size, items.count { !it.audio }, items.count { it.audio })
                items(listOf("All", "Videos", "Music").withIndex().toList()) { (i, label) ->
                    FilterChip(
                        selected = filter == i,
                        onClick = { filter = i },
                        label = { Text("$label · ${counts[i]}") },
                        leadingIcon = if (filter == i) {
                            { Icon(Icons.Rounded.Check, null, Modifier.size(FilterChipDefaults.IconSize)) }
                        } else null,
                    )
                }
            }
            if (loading && items.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(16.dp))
            Box(Modifier.weight(1f)) {
                if (!loading && shown.isEmpty()) {
                    EmptyState(
                        Icons.Rounded.VideoLibrary,
                        if (items.isEmpty()) "Nothing here yet" else "Nothing here",
                        if (items.isNotEmpty()) "Try another search or filter." else "Everything this app saves to ${MediaSaver.LOCATION} shows up here, ready to play. Tap Import to add songs and videos already on your phone.",
                    )
                } else {
                    LazyColumn(
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 104.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        itemsIndexed(shown, key = { _, it -> it.uri.toString() }) { i, item ->
                            LibraryRow(
                                item,
                                onPlay = { play(i) },
                                onOpenWith = { if (!openWith(context, item)) say("No other app can open this file.") },
                                onShare = { share(context, item) },
                                onDelete = { toDelete = item },
                                onRemoveFolder = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { Imports.removeFolder(context, item) }
                                        say("Folder removed. The files stay on your phone.")
                                    }
                                },
                                say = ::say,
                                modifier = Modifier.animateItem(),
                            )
                        }
                    }
                }
            }
        }
    }

    toDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            icon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
            title = { Text(if (item.imported) "Remove from library?" else "Delete this file?") },
            text = {
                Text(if (item.imported) "“${item.title}” will leave the library and your playlists. The file stays on your phone."
                    else "“${item.title}” will be removed from your phone. This can't be undone.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        toDelete = null
                        scope.launch {
                            try {
                                val request = withContext(Dispatchers.IO) { Library.delete(context, item) }
                                if (request != null) {
                                    deleting = item
                                    confirmDelete.launch(IntentSenderRequest.Builder(request).build())
                                } else {
                                    items = items.filterNot { it.uri == item.uri }
                                    say(if (item.imported) "Removed." else "Deleted.")
                                }
                            } catch (e: Exception) {
                                say("Could not delete: ${e.message}")
                            }
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text(if (item.imported) "Remove" else "Delete") }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancel") } },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LibraryRow(
    item: LibraryItem,
    onPlay: () -> Unit,
    onOpenWith: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
    onRemoveFolder: () -> Unit,
    say: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val menu = remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(20.dp)
    Card(
        shape = shape,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = modifier.fillMaxWidth().clip(shape).combinedClickable(onClick = onPlay, onLongClick = { menu.value = true }),
    ) {
        Row(Modifier.padding(start = 10.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            val thumb = if (item.audio) Modifier.size(64.dp) else Modifier.size(width = 112.dp, height = 63.dp)
            Artwork("", item.uri.toString(), item.audio, thumb, corner = 14.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val meta = listOf(
                    item.artist.ifEmpty { item.folder },
                    item.name.substringAfterLast('.', "").uppercase(),
                    Formatter.formatShortFileSize(context, item.size),
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                Text(meta, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
            }
            SongMenuButton(item.toSong(), say, menu) { close ->
                DropdownMenuItem(
                    text = { Text("Open with…") }, leadingIcon = { Icon(Icons.AutoMirrored.Rounded.OpenInNew, null) },
                    onClick = { close(); onOpenWith() },
                )
                DropdownMenuItem(
                    text = { Text("Share") }, leadingIcon = { Icon(Icons.Rounded.Share, null) },
                    onClick = { close(); onShare() },
                )
                DropdownMenuItem(
                    text = { Text(if (item.imported) "Remove from library" else "Delete") },
                    leadingIcon = { Icon(Icons.Rounded.Delete, null, tint = MaterialTheme.colorScheme.error) },
                    onClick = { close(); onDelete() },
                )
                if (item.imported && Imports.treeOf(item.uri) != null) {
                    DropdownMenuItem(
                        text = { Text("Remove imported folder") },
                        leadingIcon = { Icon(Icons.Rounded.FolderOff, null, tint = MaterialTheme.colorScheme.error) },
                        onClick = { close(); onRemoveFolder() },
                    )
                }
            }
        }
    }
}

/** How the files can be ordered; the first is how [Library.load] gives them. */
private val SORTS: List<Pair<String, Comparator<LibraryItem>?>> = listOf(
    "Newest" to null,
    "Title" to compareBy(String.CASE_INSENSITIVE_ORDER) { it.title },
    // Files with no artist go last.
    "Artist" to compareBy<LibraryItem> { it.artist.isEmpty() }.thenBy(String.CASE_INSENSITIVE_ORDER) { it.artist }
        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.title },
    "Largest" to compareByDescending { it.size },
)

/** Files kept online are left out: reading their tags would download each one. */
private object PickLocalFiles : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun openWith(context: Context, item: LibraryItem): Boolean {
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(item.uri, item.mime)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return try {
        context.startActivity(Intent.createChooser(intent, "Open with"))
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}

private fun share(context: Context, item: LibraryItem) {
    val intent = Intent(Intent.ACTION_SEND).setType(item.mime)
        .putExtra(Intent.EXTRA_STREAM, item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(intent, "Share ${item.title}"))
}

@Composable
private fun PlaylistsSection(onOpenPlaylist: (String) -> Unit) {
    val context = LocalContext.current
    val liked by MusicStore.liked.collectAsState()
    val playlists by MusicStore.playlists.collectAsState()
    var naming by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(false) }
    val importBusy by PlaylistImport.busy.collectAsState()
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "actions") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = { naming = true }, label = { Text("New playlist") },
                    leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(AssistChipDefaults.IconSize)) })
                AssistChip(onClick = { importing = true }, label = { Text(if (importBusy) "Importing…" else "Import from link") },
                    enabled = !importBusy,
                    leadingIcon = { Icon(Icons.Rounded.Link, null, Modifier.size(AssistChipDefaults.IconSize)) })
            }
        }
        item(key = "liked") {
            PlaylistRow("Liked songs", liked.size, liked, liked = true) { onOpenPlaylist(MusicStore.LIKED_ID) }
        }
        items(playlists, key = { it.id }) { p ->
            PlaylistRow(p.name, p.songs.size, p.songs) { onOpenPlaylist(p.id) }
        }
        if (playlists.isEmpty()) {
            item(key = "hint") {
                Text(
                    "Make a playlist here, or bring one in from Spotify or YouTube with Import from link.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(8.dp),
                )
            }
        }
    }
    if (naming) {
        NameDialog("New playlist", "", "Create", onDismiss = { naming = false }) { name ->
            val p = MusicStore.createPlaylist(name); naming = false; onOpenPlaylist(p.id)
        }
    }
    if (importing) {
        NameDialog("Spotify or YouTube playlist link", "", "Import", onDismiss = { importing = false },
            placeholder = "https://…", maxLength = 2000) { link ->
            importing = false
            PlaylistImport.start(context, link)
        }
    }
}

@Composable
private fun PlaylistRow(name: String, count: Int, songs: List<Song>, liked: Boolean = false, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            PlaylistCover(songs, Modifier.size(64.dp), liked = liked)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(if (count == 1) "1 song" else "$count songs", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
