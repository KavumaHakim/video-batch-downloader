package io.github.kavumahakim.vbd

import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.AtomicFile
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Songs and videos already on the phone that the user picked for the Library. They are played
 * from where they are, never copied: the list holds links Android lets the app keep reading.
 */
object Imports {
    // Android keeps this many picked files and folders per app and silently drops the oldest beyond it.
    private val MAX = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) 512 else 128
    private const val BATCH = 50
    // shortcut: a big folder would mean thousands of lookups at once; the rest are looked up when opened.
    private const val LYRICS_AHEAD = 200

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()
    private val _version = MutableStateFlow(0)
    /** Goes up whenever the imported files change. */
    val version: StateFlow<Int> = _version.asStateFlow()
    private val scanning = Mutex()

    private class Found(val item: LibraryItem, val durationSec: Double?)
    private class Doc(val uri: Uri, val name: String, val mime: String, val size: Long, val folder: String)

    /** Adds the picked files. */
    fun start(context: Context, uris: List<Uri>) = import(context, uris.isNotEmpty()) { app ->
        val known = stored(app).map { it.uri }.toSet()
        val new = uris.distinct().filter { it !in known }
        val room = (MAX - app.contentResolver.persistedUriPermissions.size).coerceAtLeast(0)
        val found = new.take(room).mapNotNull { uri ->
            runCatching {
                val item = read(app, describe(app, uri))
                // Last, so a file that could not be read does not use up a grant.
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                item
            }.getOrNull()
        }
        add(app, found)
        val failed = minOf(new.size, room) - found.size
        found to listOfNotNull(
            if (new.isEmpty()) "Already in your library" else imported(found.size),
            "$failed could not be opened".takeIf { failed > 0 },
            "Android allows $MAX picked files, so import a folder instead".takeIf { new.size > room },
        ).joinToString(". ")
    }

    /** Adds a folder and everything under it; songs put there later are found by [refresh]. */
    fun startFolder(context: Context, tree: Uri) = import(context, true) { app ->
        app.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Picked again, a folder brings back what was taken out of the library.
        change(app) { list -> list.filterNot { it.hidden && treeOf(it.uri) == tree } }
        val found = scan(app, tree) ?: throw IOException("that folder could not be read")
        found to if (found.isEmpty()) "No new songs or videos in that folder" else imported(found.size)
    }

    private fun imported(n: Int) = if (n == 1) "Imported 1 file" else "Imported $n files"

    /** Runs [find], says how it went, then looks up the songs' lyrics so they are there offline. */
    private fun import(context: Context, wanted: Boolean, find: (Context) -> Pair<List<Found>, String>) {
        if (!wanted || _busy.value) return
        _busy.value = true
        val app = context.applicationContext
        scope.launch {
            val (found, message) = try {
                scanning.withLock { withContext(Dispatchers.IO) { find(app) } }
            } catch (e: Exception) {
                emptyList<Found>() to "Couldn't import: ${e.message}"
            }
            _busy.value = false
            Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            withContext(Dispatchers.IO) {
                // Kept on disk by SongInfo; any missed here are looked up when the song's lyrics are opened.
                for (f in found.filter { it.item.audio }.take(LYRICS_AHEAD)) {
                    runCatching { SongInfo.lyrics(f.item.artist, f.item.title, f.durationSec) }
                }
            }
        }
    }

    /** Looks for what was added to or taken from the imported folders. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        scope.launch {
            if (!scanning.tryLock()) return@launch
            try {
                withContext(Dispatchers.IO) { for (tree in trees(app)) runCatching { scan(app, tree) } }
            } finally {
                scanning.unlock()
            }
        }
    }

    /** Blocking. Files Android no longer lets the app read, as after moving to a new phone, are left out. */
    fun load(context: Context): List<LibraryItem> {
        val granted = grants(context)
        return stored(context).filter { !it.hidden && (it.uri in granted || treeOf(it.uri) in granted) }
    }

    /** Takes the file out of the library; the file itself stays on the phone. Blocking. */
    fun remove(context: Context, item: LibraryItem) {
        if (treeOf(item.uri) != null) {
            // Still in its folder, so it is remembered as unwanted.
            change(context) { list -> list.map { if (it.uri == item.uri) it.copy(hidden = true) else it } }
            return
        }
        change(context) { list -> list.filterNot { it.uri == item.uri } }
        release(context, item.uri)
    }

    /** Takes the whole imported folder [item] is in out of the library. Blocking. */
    fun removeFolder(context: Context, item: LibraryItem) {
        val tree = treeOf(item.uri) ?: return
        val gone = stored(context).filter { treeOf(it.uri) == tree }.map { it.uri }.toSet()
        release(context, tree)
        change(context) { list -> list.filterNot { it.uri in gone } }
        MusicStore.forget(gone.map { it.toString() }.toSet())
    }

    /** The imported folder a file came with, or null for one picked by itself. */
    fun treeOf(uri: Uri): Uri? = if (!DocumentsContract.isTreeUri(uri)) null
        else DocumentsContract.buildTreeDocumentUri(uri.authority, DocumentsContract.getTreeDocumentId(uri))

    private fun grants(context: Context) =
        context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.map { it.uri }.toSet()

    private fun trees(context: Context) = grants(context).filter(DocumentsContract::isTreeUri)

    private fun release(context: Context, uri: Uri) {
        runCatching { context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** Brings the list up to date with what is in [tree]; returns what is new, or null when it cannot be read now. */
    private fun scan(context: Context, tree: Uri): List<Found>? {
        val docs = list(context, tree) ?: return null
        val here = docs.map { it.uri }.toSet()
        val known = stored(context).filter { treeOf(it.uri) == tree }.map { it.uri }.toSet()
        if (!here.containsAll(known)) change(context) { list -> list.filterNot { it.uri in known && it.uri !in here } }
        // In batches, so a big folder shows up as it is read.
        return docs.filter { it.uri !in known }.chunked(BATCH).flatMap { batch ->
            batch.map { read(context, it) }.also { add(context, it) }
        }
    }

    /** Every song and video under [tree]; null when any part of it could not be listed, as with the SD card out. */
    private fun list(context: Context, tree: Uri): List<Doc>? {
        val columns = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE)
        val out = mutableListOf<Doc>()
        val folders = ArrayDeque(listOf(DocumentsContract.getTreeDocumentId(tree) to ""))
        while (folders.isNotEmpty()) {
            val (id, name) = folders.removeFirst()
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, id)
            val cursor = runCatching { context.contentResolver.query(children, columns, null, null, null) }.getOrNull() ?: return null
            cursor.use { c ->
                while (c.moveToNext()) {
                    val child = c.getString(0)
                    val title = c.getString(1).orEmpty()
                    val mime = c.getString(2).orEmpty()
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) folders += child to title
                    else if (playable(mime)) {
                        out += Doc(DocumentsContract.buildDocumentUriUsingTree(tree, child), title, mimeOf(mime), c.getLong(3), name)
                    }
                }
            }
        }
        return out
    }

    // Some phones call an Ogg song application/ogg.
    private fun playable(mime: String) = mime.startsWith("audio/") || mime.startsWith("video/") || mime == "application/ogg"
    private fun mimeOf(mime: String) = if (mime.startsWith("audio/") || mime.startsWith("video/")) mime else "audio/ogg"

    private fun describe(context: Context, uri: Uri): Doc {
        val resolver = context.contentResolver
        var name = ""
        var size = 0L
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) { name = c.getString(0).orEmpty(); size = c.getLong(1) }
        }
        return Doc(uri, name, mimeOf(resolver.getType(uri).orEmpty()), size, "")
    }

    private fun read(context: Context, doc: Doc): Found {
        var title = ""
        var artist = ""
        var duration: Double? = null
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, doc.uri)
            fun tag(key: Int) = r.extractMetadata(key)?.trim().orEmpty()
            title = tag(MediaMetadataRetriever.METADATA_KEY_TITLE)
            artist = tag(MediaMetadataRetriever.METADATA_KEY_ARTIST).ifEmpty { tag(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST) }
            duration = tag(MediaMetadataRetriever.METADATA_KEY_DURATION).toLongOrNull()?.div(1000.0)
        } catch (_: RuntimeException) {
            // The player may still know a format this cannot read; the file name will do for a title.
        } finally {
            r.release()
        }
        return Found(
            LibraryItem(doc.uri, doc.name, doc.mime, doc.folder, doc.size, added = System.currentTimeMillis() / 1000,
                title = title.ifEmpty { titleFromFile(doc.name) }, artist = artist, imported = true),
            duration,
        )
    }

    /** "03. Adele_-_Hello.mp3" → "Adele - Hello": the track number would be taken for the artist. */
    fun titleFromFile(name: String): String {
        val plain = name.substringBeforeLast('.').replace('_', ' ').trim()
        return plain.replace(TRACK_NUMBER, "").ifEmpty { plain }
    }

    private val TRACK_NUMBER = Regex("^(\\d{1,3}(\\.|\\s*-)\\s+|0\\d\\s+)")

    // ---------------------------------------------------------------- storage

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "imports.json"))

    @Synchronized
    private fun stored(context: Context): List<LibraryItem> {
        val file = file(context)
        if (!file.baseFile.exists()) return emptyList()
        return JSONArray(String(file.readFully())).objects().map { o ->
            LibraryItem(Uri.parse(o.str("uri")), o.str("name"), o.str("mime"), o.str("folder"), o.optLong("size"), o.optLong("added"),
                title = o.str("title"), artist = o.str("artist"), imported = true, hidden = o.optBoolean("hidden"))
        }
    }

    private fun add(context: Context, found: List<Found>) {
        if (found.isNotEmpty()) change(context) { list -> found.map { it.item } + list }
    }

    @Synchronized
    private fun change(context: Context, edit: (List<LibraryItem>) -> List<LibraryItem>) {
        val json = JSONArray(edit(stored(context)).distinctBy { it.uri }.map {
            JSONObject().put("uri", it.uri.toString()).put("name", it.name).put("mime", it.mime).put("size", it.size)
                .put("added", it.added).put("title", it.title).put("artist", it.artist)
                .put("folder", it.folder).put("hidden", it.hidden)
        })
        val file = file(context)
        val out = file.startWrite()
        try {
            out.write(json.toString().toByteArray())
            file.finishWrite(out)
            _version.update { it + 1 }
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }
}
