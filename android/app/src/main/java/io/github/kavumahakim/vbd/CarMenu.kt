package io.github.kavumahakim.vbd

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata

/** What Android Auto can browse: liked songs, recent ones, the music on the phone and each playlist. */
object CarMenu {
    const val ROOT = "root"
    private const val RECENT = "recent"
    private const val FILES = "files"
    private const val PLAY = "play|"

    suspend fun children(context: Context, id: String): List<MediaItem> =
        if (id == ROOT) {
            listOf(folder(MusicStore.LIKED_ID, "Liked songs"), folder(RECENT, "Recently played"), folder(FILES, "On this phone")) +
                MusicStore.playlists.value.map { folder(it.id, it.name) }
        } else {
            songs(context, id).map { song(id, it) }
        }

    suspend fun songs(context: Context, id: String): List<Song> = when (id) {
        RECENT -> MusicStore.recent(50)
        FILES -> Library.load(context).filter { it.audio }.map { it.toSong() }
        else -> MusicStore.playlist(id)?.songs.orEmpty()
    }

    /** The list and the song's key behind an entry made by [song], or null for any other ID. */
    fun parse(mediaId: String): Pair<String, String>? =
        if (!mediaId.startsWith(PLAY)) null
        else mediaId.removePrefix(PLAY).let { it.substringBefore('|') to it.substringAfter('|') }

    fun idFor(list: String, song: Song) = "$PLAY$list|${song.key}"

    fun folder(id: String, title: String) = item(id, title, "", browsable = true)

    private fun song(list: String, s: Song) = item(idFor(list, s), s.title, s.artist, browsable = false)

    private fun item(id: String, title: String, artist: String, browsable: Boolean) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(artist.ifEmpty { null })
                .setIsBrowsable(browsable).setIsPlayable(!browsable)
                .setMediaType(if (browsable) MediaMetadata.MEDIA_TYPE_FOLDER_MIXED else MediaMetadata.MEDIA_TYPE_MUSIC)
                .build()
        ).build()
}
