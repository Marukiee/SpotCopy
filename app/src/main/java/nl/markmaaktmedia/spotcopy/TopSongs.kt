package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spotify's "Popular" on an artist page in the world's order instead of only your own plays: the server's top songs of
 * the artist (Navidrome asks Last.fm, the same way as for similar artists; Mark, 2026-12-11, chose this over Deezer,
 * which wants an approved developer, and Last.fm, which wants Pro). No counts come with them, only the order. Kept on
 * the phone for a week, so a page has them at once next time; the artists you play most are asked for once the library
 * is read. Reads only; nothing is written to the server.
 */
object TopSongs {
    private const val KEY = "topSongs"
    private const val WEEK = 7L * 24 * 3600 * 1000
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private val at = HashMap<String, Long>()

    /** One of an artist's top songs: its key on the server and its title folded (for a copy on this phone). */
    data class Top(val key: String, val title: String)

    /** Per artist (as the library writes it) the top songs, most popular first. */
    var known by mutableStateOf<Map<String, List<Top>>>(emptyMap())
        private set

    /** The artists being asked for right now. */
    var asking by mutableStateOf<Set<String>>(emptySet())
        private set

    fun init() {
        runCatching {
            val o = JSONObject(Store.text(KEY).ifEmpty { "{}" })
            val map = HashMap<String, List<Top>>()
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                val list = e.getJSONArray("s")
                map[k] = List(list.length()) { list.getJSONArray(it).let { p -> Top(p.getString(0), p.getString(1)) } }
                at[k] = e.optLong("t")
            }
            known = map
        }
    }

    /** Asks the server for [artist]'s top songs unless they are known from this week or being asked. */
    fun want(artist: String) {
        if (!Navidrome.connected || Prefs.offline || artist.isBlank() || artist in asking) return
        if (System.currentTimeMillis() - (at[artist] ?: 0L) < WEEK && known.containsKey(artist)) return
        asking = asking + artist
        scope.launch {
            val list = Navidrome.topSongs(artist)
            if (list != null) {
                known = known + (artist to list.map { (key, title) -> Top(key, foldWords(title).joinToString(" ")) })
                at[artist] = System.currentTimeMillis()
                save()
            }
            asking = asking - artist
        }
    }

    /** The artists you play most, so their pages have the order at once. */
    fun wantMost(artists: List<String>) = artists.take(20).forEach(::want)

    private fun save() {
        val o = JSONObject()
        known.forEach { (k, v) -> o.put(k, JSONObject().put("s", JSONArray(v.map { JSONArray().put(it.key).put(it.title) })).put("t", at[k] ?: 0L)) }
        Store.setText(KEY, o.toString())
    }
}

/**
 * Where each song goes in Popular, as indexes into [songs]: the server's [top] songs first in its order (found by key,
 * or by title for a copy on this phone), then the rest by your plays, most first. Without [top] it is your plays alone,
 * as before.
 */
fun <T> popularOrder(songs: List<T>, top: List<TopSongs.Top>, key: (T) -> String, title: (T) -> String, plays: (T) -> Int): List<Int> {
    val left = songs.indices.toMutableList()
    val first = ArrayList<Int>(top.size)
    val folded = HashMap<Int, String>()
    fun foldedTitle(i: Int) = folded.getOrPut(i) { foldWords(title(songs[i])).joinToString(" ") }
    for (t in top) {
        val at = left.indexOfFirst { key(songs[it]) == t.key }.takeIf { it >= 0 }
            ?: left.indexOfFirst { t.title.isNotEmpty() && foldedTitle(it) == t.title }.takeIf { it >= 0 }
            ?: continue
        first += left.removeAt(at)
    }
    return first + left.sortedByDescending { plays(songs[it]) }
}
