package nl.markmaaktmedia.spotcopy

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.DataInputStream
import java.io.InputStream
import java.util.concurrent.TimeUnit

/** One line of a song's text, with when it is sung (0 for every line when the lyrics are not synced). */
/** Spotify's switch for the line of lyrics under the cover in the player (its menu, and Settings). */
object LyricLine {
    private var shown by androidx.compose.runtime.mutableStateOf<Boolean?>(null)
    var on: Boolean
        get() = shown ?: Store.flag("lyricLine", true).also { shown = it }
        set(v) { shown = v; Store.setFlag("lyricLine", v) }
}

data class Line(val ms: Long, val text: String)
data class Words(val lines: List<Line>, val synced: Boolean)

/**
 * A song's lyrics, from where they can be found: the Navidrome server, inside the file on this phone (MP3 and FLAC),
 * and, if allowed in Settings, LRCLIB on the internet (only the title, artist, album and length are sent there).
 */
object Lyrics {
    sealed interface State {
        data object Looking : State
        data object None : State
        data class Found(val words: Words) : State
    }

    private val known = mutableStateMapOf<String, State>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val http = OkHttpClient.Builder().connectTimeout(8, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private var context: Context? = null

    fun init(context: Context) { this.context = context.applicationContext }

    fun of(item: Item): State {
        known[item.key]?.let { return it }
        known[item.key] = State.Looking
        scope.launch {
            val text = withContext(Dispatchers.IO) { runCatching { find(item) }.getOrNull() }
            known[item.key] = text?.let(::parse)?.let(::mendingLostBreaks)?.takeIf { it.lines.isNotEmpty() }?.let(State::Found) ?: State.None
        }
        return State.Looking
    }

    private suspend fun find(item: Item): String? {
        if (item.key.startsWith("nd:") && !Prefs.offline) Navidrome.lyrics(item)?.let { return it }
        if (item.key.startsWith("local:")) context?.let { embedded(it, item) }?.let { return it }
        if (Store.flag("lrclib", true) && !Prefs.offline) return lrclib(item)
        return null
    }

    /**
     * LRCLIB's own match for the song's title, artist, album and length first: that is the record of its own album. When
     * it has none, or only plain lyrics, a search by title and artist, picked as SpotCopy for Mac does ([LrcLib.best]:
     * synced first, then its own album, then the closest length; Mark, 2026-12-26), so a song LRCLIB knows under another
     * album still gets lyrics, and synced ones before plain.
     */
    private fun lrclib(item: Item): String? {
        val exact = runCatching {
            ask("https://lrclib.net/api/get".toHttpUrl().newBuilder()
                .addQueryParameter("artist_name", item.track.artist).addQueryParameter("track_name", item.track.title)
                .addQueryParameter("album_name", item.album.title).addQueryParameter("duration", item.track.seconds.toString()).build().toString())
                ?.let { LrcLib.entry(JSONObject(it)) }
        }.getOrNull()
        if (exact?.synced == true) return exact.text
        val title = LrcLib.clean(item.track.title)
        val artist = LrcLib.clean(item.track.artist)
        val searches = listOf(
            "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("track_name", title).addQueryParameter("artist_name", artist),
            "https://lrclib.net/api/search".toHttpUrl().newBuilder().addQueryParameter("q", "$artist $title"),
        )
        var found: LrcLib.Entry? = null
        if (title.isNotEmpty()) for (search in searches) {
            val answer = runCatching { ask(search.build().toString()) }.getOrNull() ?: continue
            found = LrcLib.best(LrcLib.entries(answer), item.track.title, item.track.artist, item.album.title, item.track.seconds.toDouble())
            if (found != null) break
        }
        return (found?.takeIf { it.synced } ?: exact ?: found)?.text
    }

    /** The answer's body, or null when LRCLIB has nothing (404) or can't be reached. */
    private fun ask(url: String): String? =
        http.newCall(Request.Builder().url(url).header("User-Agent", "SpotCopy/0.2").build()).execute().use { r -> if (r.isSuccessful) r.body.string() else null }

    /**
     * "[01:02.50]words" lines become synced; anything else is plain text, one line per line. The fraction may also follow
     * a colon or a comma ("[00:01,30]", as some files write it).
     */
    fun parse(text: String): Words {
        val stamp = Regex("""\[(\d{1,3}):(\d{2})(?:[.:,](\d{1,3}))?]""")
        val synced = mutableListOf<Line>()
        val plain = mutableListOf<Line>()
        text.lines().forEach { raw ->
            val stamps = stamp.findAll(raw).toList()
            val words = raw.replace(stamp, "").trim()
            if (stamps.isEmpty()) {
                if (!Regex("""^\[\w+:.*]$""").matches(raw.trim())) plain += Line(0, raw.trim())
            } else stamps.forEach { m ->
                val frac = m.groupValues[3].let { if (it.isEmpty()) 0 else it.padEnd(3, '0').take(3).toInt() }
                synced += Line(m.groupValues[1].toLong() * 60000 + m.groupValues[2].toLong() * 1000 + frac, words)
            }
        }
        return if (synced.isNotEmpty()) Words(synced.sortedBy { it.ms }, true) else Words(plain.dropWhile { it.text.isEmpty() }.dropLastWhile { it.text.isEmpty() }, false)
    }

    /**
     * Lines whose break got lost in the source put apart again (two lines glued as "...on the harbour wallNeon fading...",
     * as in the lyrics inside one of Mark's files; Mark, 2026-12-05). A small letter right before a capital splits a line
     * only when one half is a line of its own elsewhere in the song, so a name such as McCartney stays whole. Compared
     * without case, accents or punctuation. The second half is sung halfway to the next later line, 2 s later at the end.
     * The same as the Mac (Lyrics.mendingLostBreaks).
     */
    fun mendingLostBreaks(words: Words): Words {
        val lines = words.lines
        val known = lines.map { fold(it.text) }.filter { it.isNotEmpty() }.toSet()
        val out = ArrayList<Line>(lines.size + 2)
        lines.forEachIndexed { i, line ->
            val cut = lostBreak(line.text, known)
            if (cut == null) { out += line; return@forEachIndexed }
            out += Line(line.ms, line.text.substring(0, cut).trim())
            val ms = if (!words.synced) 0L else lines.drop(i + 1).firstOrNull { it.ms > line.ms }?.let { (line.ms + it.ms) / 2 } ?: (line.ms + 2000)
            out += Line(ms, line.text.substring(cut).trim())
        }
        // Stable, so a later line with the glued one's time doesn't come after the second half.
        return if (out.size == lines.size) words else words.copy(lines = if (words.synced) out.sortedBy { it.ms } else out)
    }

    /** Where a lost line break is in a line, if it has one: see [mendingLostBreaks]. */
    internal fun lostBreak(text: String, known: Set<String>): Int? {
        for (k in 1 until text.length) {
            if (text[k - 1].isLowerCase() && text[k].isUpperCase() &&
                (fold(text.substring(0, k)) in known || fold(text.substring(k)) in known)) return k
        }
        return null
    }

    private fun fold(text: String) = foldWords(text).joinToString(" ")

    private fun embedded(context: Context, item: Item): String? =
        context.contentResolver.openInputStream(item.track.uri.toUri())?.use { input ->
            val head = ByteArray(4)
            val stream = DataInputStream(input.buffered())
            stream.readFully(head)
            when {
                head[0] == 'I'.code.toByte() && head[1] == 'D'.code.toByte() && head[2] == '3'.code.toByte() -> id3(stream, head[3].toInt())
                String(head, Charsets.US_ASCII) == "fLaC" -> flac(stream)
                else -> null
            }
        }

    /** The USLT frame of an ID3v2.3 or 2.4 tag. */
    private fun id3(input: DataInputStream, version: Int): String? {
        input.readUnsignedByte() // revision
        val flags = input.readUnsignedByte()
        val size = syncsafe(input.readInt())
        val tag = ByteArray(minOf(size, 16 shl 20))
        input.readFully(tag)
        var p = 0
        if (flags and 0x40 != 0) p += if (version == 4) syncsafe(int(tag, 0)) else int(tag, 0) + 4
        while (p + 10 <= tag.size) {
            val id = String(tag, p, 4, Charsets.ISO_8859_1)
            if (id[0].code == 0) break
            val length = if (version == 4) syncsafe(int(tag, p + 4)) else int(tag, p + 4)
            val data = p + 10
            if (length <= 0 || data + length > tag.size) break
            if (id == "USLT") {
                val enc = tag[data].toInt()
                var q = data + 4
                val wide = enc == 1 || enc == 2
                if (wide) { while (q + 1 < data + length && !(tag[q].toInt() == 0 && tag[q + 1].toInt() == 0)) q += 2; q += 2 }
                else { while (q < data + length && tag[q].toInt() != 0) q++; q++ }
                val charset = when (enc) { 1 -> Charsets.UTF_16; 2 -> Charsets.UTF_16BE; 3 -> Charsets.UTF_8; else -> Charsets.ISO_8859_1 }
                return String(tag, q, (data + length - q).coerceAtLeast(0), charset).trim('\u0000').ifBlank { null }
            }
            p = data + length
        }
        return null
    }

    /** The LYRICS or UNSYNCEDLYRICS comment in a FLAC file's Vorbis comments. */
    private fun flac(input: DataInputStream): String? {
        while (true) {
            val header = input.readUnsignedByte()
            val length = (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
            if (header and 0x7F == 4) {
                val block = ByteArray(length)
                input.readFully(block)
                var p = 0
                val vendor = le(block, p); p += 4 + vendor
                val count = le(block, p); p += 4
                repeat(count) {
                    val n = le(block, p); p += 4
                    val comment = String(block, p, n, Charsets.UTF_8); p += n
                    val key = comment.substringBefore("=").uppercase()
                    if (key == "LYRICS" || key == "UNSYNCEDLYRICS") return comment.substringAfter("=").ifBlank { null }
                }
                return null
            }
            skip(input, length.toLong())
            if (header and 0x80 != 0) return null
        }
    }

    private fun skip(input: InputStream, n: Long) { var left = n; while (left > 0) { val s = input.skip(left); if (s <= 0) { if (input.read() < 0) return; left-- } else left -= s } }
    private fun int(b: ByteArray, p: Int) = ((b[p].toInt() and 0xFF) shl 24) or ((b[p + 1].toInt() and 0xFF) shl 16) or ((b[p + 2].toInt() and 0xFF) shl 8) or (b[p + 3].toInt() and 0xFF)
    private fun le(b: ByteArray, p: Int) = (b[p].toInt() and 0xFF) or ((b[p + 1].toInt() and 0xFF) shl 8) or ((b[p + 2].toInt() and 0xFF) shl 16) or ((b[p + 3].toInt() and 0xFF) shl 24)
    private fun syncsafe(v: Int) = ((v shr 24) and 0x7F shl 21) or ((v shr 16) and 0x7F shl 14) or ((v shr 8) and 0x7F shl 7) or (v and 0x7F)
}
