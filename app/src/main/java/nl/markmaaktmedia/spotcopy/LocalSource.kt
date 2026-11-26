package nl.markmaaktmedia.spotcopy

import android.content.ContentUris
import android.content.Context
import android.os.Build
import android.provider.MediaStore
import androidx.core.net.toUri

/** The music on this phone, from Android's own index (MediaStore), grouped into albums. */
object LocalSource {
    private val artUri = "content://media/external/audio/albumart".toUri()

    fun load(context: Context): List<Album> {
        val media = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val columns = buildList {
            addAll(listOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.ALBUM,
                MediaStore.Audio.Media.ALBUM_ID, MediaStore.Audio.Media.ALBUM_ARTIST, MediaStore.Audio.Media.DURATION, MediaStore.Audio.Media.TRACK,
                MediaStore.Audio.Media.YEAR, MediaStore.Audio.Media.DATE_ADDED, MediaStore.Audio.Media.RELATIVE_PATH, MediaStore.Audio.Media.DISPLAY_NAME))
            if (Build.VERSION.SDK_INT >= 30) add(MediaStore.Audio.Media.GENRE)
        }.toTypedArray()
        data class Row(val albumId: Long, val album: String, val albumArtist: String, val year: String, val genre: String, val added: Long, val track: Track)
        val rows = mutableListOf<Row>()
        context.contentResolver.query(media, columns, "${MediaStore.Audio.Media.IS_MUSIC} != 0", null, null)?.use { c ->
            val genre = if (Build.VERSION.SDK_INT >= 30) c.getColumnIndex(MediaStore.Audio.Media.GENRE) else -1
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val artist = c.getString(2)?.takeUnless { it == "<unknown>" } ?: "Unknown artist"
                val number = c.getInt(7) % 1000
                rows += Row(
                    albumId = c.getLong(4),
                    album = c.getString(3) ?: "Unknown album",
                    albumArtist = c.getString(5)?.takeUnless { it.isBlank() } ?: artist,
                    year = c.getInt(8).takeIf { it > 0 }?.toString() ?: "",
                    genre = if (genre >= 0) c.getString(genre) ?: "" else "",
                    added = c.getLong(9),
                    track = Track(
                        "local:$id", c.getString(1) ?: "Unknown", (c.getLong(6) / 1000).toInt(), artist, number, ContentUris.withAppendedId(media, id).toString(),
                        path = (c.getString(10) ?: "") + (c.getString(11) ?: ""),
                    ),
                )
            }
        }
        return rows.groupBy { it.albumId }.map { (albumId, list) ->
            val first = list.first()
            Album(
                id = "local:$albumId",
                title = first.album,
                artist = first.albumArtist,
                year = list.firstNotNullOfOrNull { it.year.ifEmpty { null } } ?: "",
                cover = ContentUris.withAppendedId(artUri, albumId),
                tracks = list.map { it.track }.sortedWith(compareBy({ it.number }, { it.title })),
                local = true,
                genre = list.firstNotNullOfOrNull { it.genre.ifEmpty { null } } ?: "",
                added = list.maxOf { it.added },
            )
        }.sortedBy { it.title.lowercase() }
    }
}
