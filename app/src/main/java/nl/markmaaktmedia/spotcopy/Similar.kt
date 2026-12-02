package nl.markmaaktmedia.spotcopy

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import kotlinx.coroutines.launch

/**
 * The server's similar artists (Navidrome asks Last.fm), kept on the phone for a month so a radio or a mix doesn't ask
 * again each time. Asked for an artist when its radio opens, and for the artists you play most once the library is read.
 * Reads only; nothing is written to the server.
 */
object Similar {
    private const val KEY = "similarArtists"
    private const val MONTH = 30L * 24 * 3600 * 1000
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)
    private val asking = HashSet<String>()
    private var at = HashMap<String, Long>()

    /** Per artist (as the library writes it) the alike artists, most alike first. */
    var known by mutableStateOf<Map<String, List<String>>>(emptyMap())
        private set

    fun init() {
        runCatching {
            val o = JSONObject(Store.text(KEY).ifEmpty { "{}" })
            val map = HashMap<String, List<String>>()
            o.keys().forEach { k ->
                val e = o.getJSONObject(k)
                val list = e.getJSONArray("a")
                map[k] = List(list.length()) { list.getString(it) }
                at[k] = e.optLong("t")
            }
            known = map
        }
    }

    /** Asks the server for [artist]'s similar artists unless they are known from this month or it is being asked. */
    fun want(artist: String) {
        if (!Navidrome.connected || artist.isBlank() || artist in asking) return
        if (System.currentTimeMillis() - (at[artist] ?: 0L) < MONTH && known.containsKey(artist)) return
        asking += artist
        scope.launch {
            val list = Navidrome.similarArtists(artist)
            asking -= artist
            if (list == null) return@launch
            known = known + (artist to list)
            at[artist] = System.currentTimeMillis()
            save()
        }
    }

    /** The artists you play most, a few at a time, so the Daily Mixes can use what the server knows too. */
    fun wantMost(artists: List<String>) = artists.take(20).forEach(::want)

    private fun save() {
        val o = JSONObject()
        known.forEach { (k, v) -> o.put(k, JSONObject().put("a", JSONArray(v)).put("t", at[k] ?: 0L)) }
        Store.setText(KEY, o.toString())
    }
}
