package nl.markmaaktmedia.spotcopy

import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer

/**
 * Picking lyrics among what LRCLIB (lrclib.net) has for a song, the same as SpotCopy for Mac (LRCLib.best): the same title,
 * the artist named, a length close to the song's; synced before plain, then one of the song's own album (another release
 * can be as long and still be timed otherwise: Acda en De Munnik, Het geeft niet, up to 3 s early; Mark, 2026-12-26), then
 * the closest length.
 */
object LrcLib {
    data class Entry(
        val id: Long, val trackName: String?, val artistName: String?, val albumName: String? = null, val duration: Double?,
        val instrumental: Boolean = false, val plainLyrics: String? = null, val syncedLyrics: String? = null,
    ) {
        val synced get() = !syncedLyrics.isNullOrBlank()
        val plain get() = !plainLyrics.isNullOrBlank()
        /** The lyrics to show: synced when there are, else plain. */
        val text get() = syncedLyrics?.takeIf { it.isNotBlank() } ?: plainLyrics?.takeIf { it.isNotBlank() }
    }

    /** How far an entry's length may be from the song's: 2% of it (5 to 8 s) for synced lyrics, 4% (8 to 15 s) for plain. */
    fun tolerance(seconds: Double, synced: Boolean) =
        if (synced) (seconds * 0.02).coerceIn(5.0, 8.0) else (seconds * 0.04).coerceIn(8.0, 15.0)

    private val BRACKETS = Regex("""\s*[(\[{（［【「『〔〈《][^)\]}）］】」』〕〉》]*[)\]}）］】」』〕〉》]""")

    /** A title or artist without what is in brackets ("(Remastered 2011)", "[Live]"), trimmed. */
    fun clean(text: String) = BRACKETS.replace(text, "").trim()

    /** For comparing names: lower case, letters and digits only (accents kept, so "Hjälp" is not "Hjalp"). */
    fun key(text: String): String =
        Normalizer.normalize(clean(text), Normalizer.Form.NFC).lowercase().filter { it.isLetterOrDigit() }

    /** The entry to use (see above); null when none fits. A song of unknown length ([seconds] 0) takes entries without one. */
    fun best(entries: List<Entry>, title: String, artist: String, album: String?, seconds: Double): Entry? {
        val wantedTitle = key(title)
        val wantedAlbum = key(album ?: "")
        val wantedArtist = key(artist.split(',', '&').first())
        val fitting = entries.filter { e ->
            if (e.instrumental || !(e.synced || e.plain)) return@filter false
            if (key(e.trackName ?: "") != wantedTitle) return@filter false
            val entryArtist = key(e.artistName ?: "")
            if (!(wantedArtist.isEmpty() || entryArtist.contains(wantedArtist) || (wantedArtist.contains(entryArtist) && entryArtist.isNotEmpty()))) return@filter false
            val length = e.duration
            if (seconds <= 0 || length == null) return@filter seconds <= 0
            kotlin.math.abs(length - seconds) <= tolerance(seconds, e.synced)
        }
        fun ofAlbum(e: Entry) = wantedAlbum.isNotEmpty() && key(e.albumName ?: "") == wantedAlbum
        return fitting.minWithOrNull(
            compareBy<Entry>({ if (it.synced) 0 else 1 }, { if (ofAlbum(it)) 0 else 1 }, { kotlin.math.abs((it.duration ?: 0.0) - seconds) })
        )
    }

    /** One entry from LRCLIB's answer. */
    fun entry(o: JSONObject): Entry {
        fun text(k: String) = if (!o.has(k) || o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        return Entry(
            o.optLong("id"), text("trackName"), text("artistName"), text("albumName"),
            if (!o.has("duration") || o.isNull("duration")) null else o.optDouble("duration"),
            o.optBoolean("instrumental", false), text("plainLyrics"), text("syncedLyrics"),
        )
    }

    /** The entries of a search's answer. */
    fun entries(json: String): List<Entry> = runCatching {
        val a = JSONArray(json)
        (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::entry) }
    }.getOrDefault(emptyList())
}
