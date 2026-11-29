package nl.markmaaktmedia.spotcopy

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.InputStream
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * What Spotify shows under an album: the release date ("3 April 2025") and the copyright lines. From the file's own tags
 * on the phone (FLAC and MP3), or from Navidrome's album (OpenSubsonic gives the date, not the copyright). Only what is
 * really there is shown; nothing is made up from the year or the label.
 */
object AlbumInfo {
    data class Info(val date: String, val copyright: String, val phonographic: String)

    private val found = mutableStateMapOf<String, Info>()
    private val asked = HashSet<String>()

    fun of(album: Album): Info? = found[album.id]

    /** Reads the album's details once (in the background); [of] has them afterwards. */
    suspend fun load(context: Context, album: Album) {
        if (!asked.add(album.id)) return
        val info = withContext(Dispatchers.IO) { runCatching { read(context, album) }.getOrNull() } ?: Info(album.year, "", "")
        found[album.id] = info
    }

    private suspend fun read(context: Context, album: Album): Info {
        if (!album.local) {
            val d = Navidrome.releaseDate(album.id)
            return Info(d?.let { date(it.first, it.second, it.third) } ?: album.year, "", "")
        }
        val uri = album.tracks.firstOrNull()?.uri ?: return Info(album.year, "", "")
        val tags = context.contentResolver.openInputStream(uri.toUri())?.use(::tags).orEmpty()
        val stamp = listOf("DATE", "RELEASEDATE", "RELEASE DATE", "TDRL", "TDRC", "ORIGINALDATE", "YEAR", "TYER").firstNotNullOfOrNull { tags[it]?.takeIf(String::isNotBlank) }
        var date = stamp?.let(::parseDate) ?: album.year
        // ID3 v2.3 keeps the day and month apart, as "DDMM".
        val dm = tags["TDAT"]
        if (stamp != null && dm?.length == 4 && Regex("^\\d{4}$").matches(stamp.trim())) {
            date = date(stamp.trim().toInt(), dm.substring(2, 4).toIntOrNull() ?: 0, dm.substring(0, 2).toIntOrNull() ?: 0)
        }
        val copy = (tags["COPYRIGHT"] ?: tags["TCOP"]).orEmpty().trim()
        return when {
            copy.isEmpty() -> Info(date, "", "")
            copy.startsWith("℗") || copy.startsWith("(P)", ignoreCase = true) -> Info(date, "", "℗ " + copy.removePrefix("℗").removePrefix("(P)").removePrefix("(p)").trim())
            else -> Info(date, "© " + copy.removePrefix("©").removePrefix("(C)").removePrefix("(c)").trim(), "")
        }
    }

    private fun parseDate(s: String): String? {
        val m = Regex("(\\d{4})(?:-(\\d{1,2})(?:-(\\d{1,2}))?)?").find(s) ?: return null
        return date(m.groupValues[1].toInt(), m.groupValues[2].toIntOrNull() ?: 0, m.groupValues[3].toIntOrNull() ?: 0)
    }

    /** As Spotify writes it: "3 April 2025", "April 2025" or "2025". */
    private fun date(year: Int, month: Int, day: Int): String = runCatching {
        when {
            month in 1..12 && day in 1..31 -> LocalDate.of(year, month, day).format(DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH))
            month in 1..12 -> LocalDate.of(year, month, 1).format(DateTimeFormatter.ofPattern("MMMM yyyy", Locale.ENGLISH))
            else -> "$year"
        }
    }.getOrDefault("$year")

    /** The text tags at the start of a file: FLAC's Vorbis comments, or an ID3v2 tag (MP3, and FLAC files with one in front). */
    private fun tags(input: InputStream): Map<String, String> {
        val d = DataInputStream(input.buffered())
        val magic = ByteArray(4)
        d.readFully(magic)
        return when {
            magic[0] == 'I'.code.toByte() && magic[1] == 'D'.code.toByte() && magic[2] == '3'.code.toByte() -> id3(d, magic[3].toInt())
            String(magic, Charsets.ISO_8859_1) == "fLaC" -> flac(d)
            else -> emptyMap()
        }
    }

    private fun flac(d: DataInputStream): Map<String, String> {
        repeat(32) {
            val header = d.readInt()
            val last = header ushr 31 == 1
            val type = (header ushr 24) and 0x7F
            val length = header and 0xFFFFFF
            if (type == 4) {
                val block = ByteArray(length)
                d.readFully(block)
                return vorbis(block)
            }
            skip(d, length.toLong())
            if (last) return emptyMap()
        }
        return emptyMap()
    }

    private fun vorbis(b: ByteArray): Map<String, String> {
        fun int(at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8) or ((b[at + 2].toInt() and 0xFF) shl 16) or ((b[at + 3].toInt() and 0xFF) shl 24)
        val out = HashMap<String, String>()
        var at = 4 + int(0)
        val count = int(at); at += 4
        repeat(count.coerceAtMost(500)) {
            if (at + 4 > b.size) return out
            val n = int(at); at += 4
            if (n < 0 || at + n > b.size) return out
            val s = String(b, at, n, Charsets.UTF_8); at += n
            val k = s.substringBefore('=').uppercase()
            if (k !in out) out[k] = s.substringAfter('=', "")
        }
        return out
    }

    private fun id3(d: DataInputStream, major: Int): Map<String, String> {
        d.readUnsignedByte() // revision
        val flags = d.readUnsignedByte()
        val size = syncsafe(d.readInt())
        if (major < 3) return emptyMap()
        var left = size.toLong()
        if (flags and 0x40 != 0) { val ext = d.readInt(); val n = if (major == 4) syncsafe(ext) - 4 else ext; skip(d, n.toLong()); left -= 4 + n }
        val wanted = setOf("TCOP", "TDRC", "TDRL", "TYER", "TDAT")
        val out = HashMap<String, String>()
        while (left > 10) {
            val id = ByteArray(4).also { d.readFully(it) }
            if (id[0].toInt() == 0) break
            val raw = d.readInt()
            val n = if (major == 4) syncsafe(raw) else raw
            d.readUnsignedShort()
            if (n < 0 || n > left - 10) break
            left -= 10 + n
            val name = String(id, Charsets.ISO_8859_1)
            if (name in wanted && n in 1..4096) {
                val data = ByteArray(n).also { d.readFully(it) }
                out[name] = text(data)
                if (out.size == wanted.size) break
            } else skip(d, n.toLong())
        }
        return out
    }

    private fun text(data: ByteArray): String {
        val body = data.copyOfRange(1, data.size)
        val s = when (data[0].toInt()) {
            1 -> String(body, Charsets.UTF_16)
            2 -> String(body, Charsets.UTF_16BE)
            3 -> String(body, Charsets.UTF_8)
            else -> String(body, Charsets.ISO_8859_1)
        }
        return s.trimEnd('\u0000').substringBefore('\u0000').trim()
    }

    private fun syncsafe(v: Int) = (v and 0x7F) or ((v shr 8 and 0x7F) shl 7) or ((v shr 16 and 0x7F) shl 14) or ((v shr 24 and 0x7F) shl 21)

    private fun skip(d: DataInputStream, n: Long) {
        var left = n
        while (left > 0) {
            val s = d.skip(left)
            if (s <= 0) { if (d.read() < 0) return; left-- } else left -= s
        }
    }
}
