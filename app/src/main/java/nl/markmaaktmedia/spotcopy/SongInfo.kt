package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What a song's file is (type, bit rate, sample rate) and the folder it sits in, read from the phone or the server. */
private data class FileFacts(val format: String?, val folder: String?)

/** "FLAC · 1011 kbps · 44.1 kHz", from what is known; null when nothing is. */
internal fun formatLine(suffix: String?, kbps: Int?, hertz: Int?): String? {
    val khz = hertz?.takeIf { it > 0 }?.let { h -> if (h % 1000 == 0) "${h / 1000} kHz" else "%.1f kHz".format(Locale.ROOT, h / 1000.0) }
    return listOfNotNull(suffix?.takeIf { it.isNotBlank() }?.uppercase(), kbps?.takeIf { it > 0 }?.let { "$it kbps" }, khz)
        .joinToString(" · ").ifEmpty { null }
}

private suspend fun facts(context: Context, phone: Item?, server: Item?): FileFacts {
    if (phone != null) {
        val path = phone.track.path
        val read = runCatching {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(context, Uri.parse(phone.track.uri))
                    val bits = extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
                    val rate = if (Build.VERSION.SDK_INT >= 31) extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() else null
                    bits to rate
                } finally { release() }
            }
        }.getOrNull()
        val suffix = path.substringAfterLast('.', "").takeIf { it.length in 2..5 }
        return FileFacts(formatLine(suffix, read?.first?.let { (it + 500) / 1000 }, read?.second), path.substringBeforeLast('/', "").ifEmpty { null })
    }
    if (server != null) {
        val song = Navidrome.song(server.key.removePrefix("nd:")) ?: return FileFacts(null, null)
        val path = song.optString("path")
        return FileFacts(
            formatLine(song.optString("suffix"), song.optInt("bitRate").takeIf { it > 0 }, song.optInt("samplingRate").takeIf { it > 0 }),
            path.substringBeforeLast('/', "").ifEmpty { null },
        )
    }
    return FileFacts(null, null)
}

/**
 * The Mac's Song Info, as a sheet in the style of the Credits sheet: the song's details, what its file is and where it
 * sits, and how often you played it. Reads only; the file's details come a moment later.
 */
@Composable
fun SongInfoSheet(key: String) {
    val item = Lib.item(key) ?: Now.queue.firstOrNull { it.key == key } ?: return
    val context = LocalContext.current
    // A Spotify song plays through the Spotify app: no file here or on the server to tell about.
    val spotify = Spotify.isSpotify(item.key)
    val phone = if (spotify) null else Lib.here(item).takeIf { it.album.local }
    val server = if (spotify) null else Lib.onServer(item)
    val file by produceState<FileFacts?>(null, key) { value = withContext(Dispatchers.IO) { facts(context, phone, server) } }
    val album = item.album
    val plays = server?.track?.plays?.takeIf { it > 0 } ?: Store.songPlays[item.key] ?: 0
    Txt("Song info", 18f, Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp), weight = Bold)
    Txt(item.track.title, 14f, Modifier.padding(start = 20.dp, end = 20.dp, top = 2.dp), color = C.sub)
    Column(Modifier.heightIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(top = 8.dp, bottom = 12.dp)) {
        InfoRow("Album", album.title)
        InfoRow("Artist", item.track.artist.ifBlank { album.artist })
        if (album.year.isNotBlank() && album.year != "0") InfoRow("Year", album.year)
        if (album.genre.isNotBlank()) InfoRow("Genre", album.genre)
        if (item.track.number > 0) InfoRow("Track", "${item.track.number} of ${album.tracks.size}")
        if (item.track.seconds > 0) InfoRow("Duration", duration(item.track.seconds))
        InfoHead("File")
        file?.format?.let { InfoRow("Format", it) }
        InfoRow("Source", when {
            spotify -> "Spotify"
            phone != null && server != null -> "This phone and Navidrome"
            phone != null -> "This phone"
            else -> "Navidrome"
        })
        file?.folder?.let { InfoRow("Location", it) }
        if (plays > 0 || album.added > 0) {
            InfoHead("Listening")
            if (plays > 0) InfoRow("Plays", "$plays")
            if (album.added > 0) InfoRow("Added", DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH).format(Instant.ofEpochSecond(album.added).atZone(ZoneId.systemDefault())))
        }
    }
}

@Composable
private fun InfoHead(title: String) = Txt(title, 16f, Modifier.padding(start = 20.dp, top = 20.dp, bottom = 4.dp), weight = Bold)

/** One detail: what it is in grey, the value under it in white, as a credit's role and name. */
@Composable
private fun InfoRow(label: String, value: String) {
    Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
        Txt(label, 13.5f, color = C.sub)
        Txt(value, 16f, lines = 3)
    }
}
