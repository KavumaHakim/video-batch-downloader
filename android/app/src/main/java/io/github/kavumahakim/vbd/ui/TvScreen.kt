package io.github.kavumahakim.vbd.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.kavumahakim.vbd.PlayerConnection
import io.github.kavumahakim.vbd.SettingsStore
import io.github.kavumahakim.vbd.Tv
import io.github.kavumahakim.vbd.TvChannel
import java.io.IOException

/** Free live channels, by country, category or language. */
@Composable
fun TvScreen(snackbar: SnackbarHostState, onBack: () -> Unit, onPlaying: () -> Unit, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val settings by SettingsStore.state.collectAsState()
    val lists = remember { Tv.lists(context) }
    val home = remember { "countries/" + Tv.usual(context, "countries") }
    // One that a newer version no longer has gives way to the phone's country.
    val path = settings.tvList.takeIf { lists[it.substringBefore('/')]?.containsKey(it.substringAfter('/')) == true } ?: home
    val kind = path.substringBefore('/')
    val name = lists.getValue(kind).getValue(path.substringAfter('/'))
    fun choose(kind: String, code: String) = SettingsStore.update { it.copy(tvList = "$kind/$code") }

    var picking by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var tries by remember { mutableIntStateOf(0) }
    // null while loading
    val found by produceState<Result<List<TvChannel>>?>(null, path, tries) {
        value = null
        value = try {
            Result.success(Tv.channels(context, path))
        } catch (e: IOException) {
            Result.failure(e)
        }
    }
    val channels = found?.getOrNull().orEmpty()
    val shown = remember(channels, query) {
        val words = query.lowercase().split(' ').filter { it.isNotEmpty() }
        channels.filter { c -> val text = "${c.name} ${c.detail}".lowercase(); words.all { it in text } }
    }

    ScreenScaffold(
        title = "Live TV", snackbar = snackbar, modifier = modifier,
        navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back") } },
    ) { inner ->
        LazyColumn(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = inner.calculateTopPadding(), bottom = 24.dp)) {
            item(key = "choose") {
                Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Tv.KINDS.forEach { (key, label) ->
                            FilterChip(selected = key == kind, label = { Text(label) },
                                onClick = { if (key != kind) choose(key, Tv.usual(context, key)) })
                        }
                    }
                    FilledTonalButton(onClick = { picking = true }, modifier = Modifier.fillMaxWidth()) {
                        Text(name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Icon(Icons.Rounded.ArrowDropDown, contentDescription = "Choose another")
                    }
                    OutlinedTextField(
                        query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(16.dp),
                        placeholder = { Text("Channel, country or kind, such as news") },
                        leadingIcon = { Icon(Icons.Rounded.Search, null) },
                    )
                }
            }
            val result = found
            when {
                result == null -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                }
                result.isFailure -> item(key = "failed") {
                    EmptyState(Icons.Rounded.LiveTv, "Could not load the channels", "Check that you are online.")
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { Button(onClick = { tries++ }) { Text("Try again") } }
                }
                shown.isEmpty() -> item(key = "none") {
                    EmptyState(Icons.Rounded.LiveTv, "No channels",
                        if (channels.isEmpty()) "No free channels are listed for $name." else "No channel in $name matches that.")
                }
                else -> {
                    item(key = "count") {
                        Text((if (shown.size == 1) "1 channel" else "${shown.size} channels") + ". Not all of them are on air all the time.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp, top = 12.dp, bottom = 4.dp))
                    }
                    items(shown) { channel ->
                        ChannelRow(channel) { PlayerConnection.play(context, listOf(channel.toPlayItem())); onPlaying() }
                    }
                }
            }
        }
    }
    if (picking) {
        ListSheet(lists.getValue(kind), path.substringAfter('/'), onDismiss = { picking = false }) { picking = false; choose(kind, it) }
    }
}

@Composable
private fun ChannelRow(channel: TvChannel, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = {
            var loaded by remember(channel.logo) { mutableStateOf(false) }
            Box(Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.secondaryContainer),
                contentAlignment = Alignment.Center) {
                if (!loaded) Icon(Icons.Rounded.LiveTv, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                // Logos are wide or tall, so all of one is shown instead of filling the square.
                if (channel.logo.isNotEmpty()) AsyncImage(channel.logo, null, Modifier.matchParentSize().padding(6.dp),
                    contentScale = ContentScale.Fit, onSuccess = { loaded = true })
            }
        },
        headlineContent = { Text(channel.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = if (channel.detail.isEmpty()) null else {
            { Text(channel.detail, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
    )
}

/** Every country, category or language to choose from. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ListSheet(names: Map<String, String>, chosen: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val entries = remember(names) { names.toList() }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        LazyColumn(state = rememberLazyListState(entries.indexOfFirst { it.first == chosen }.coerceAtLeast(0)),
            contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)) {
            items(entries, key = { it.first }) { (code, name) ->
                ListItem(
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).clickable { onPick(code) },
                    colors = ListItemDefaults.colors(
                        containerColor = if (code == chosen) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent),
                    headlineContent = { Text(name) },
                )
            }
        }
    }
}

/** The way to [TvScreen] on Home. */
@Composable
fun TvCard(onOpen: () -> Unit, modifier: Modifier = Modifier) {
    ListItem(
        modifier = modifier.clip(RoundedCornerShape(24.dp)).clickable(onClick = onOpen),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        leadingContent = { Icon(Icons.Rounded.LiveTv, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text("Live TV") },
        supportingContent = { Text("Free channels from around the world") },
    )
}
