package nl.markmaaktmedia.spotcopy

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** A playlist you made: a name and the keys of its songs, in order. */
data class Mine(val id: String, val name: String, val songs: List<String>, val created: Long)

/**
 * What the app remembers between runs, in its own private storage: likes, your playlists, what you opened last,
 * how often you play each artist, your name and the Navidrome login. Nothing of this leaves the phone.
 */
object Store {
    private lateinit var prefs: SharedPreferences

    /** Liked songs by key, newest first. */
    val likes = mutableStateListOf<String>()
    /** Songs starred on Navidrome that you took out of Liked Songs here (the server is never changed). */
    val unliked = mutableStateListOf<String>()
    val playlists = mutableStateListOf<Mine>()
    /** What was opened or played last, newest first. */
    val recents = mutableStateListOf<Ref>()
    /** When each of [recents] was opened (seconds, by code), for Recents by day. Older entries have no time. */
    val openedAt = mutableStateMapOf<String, Long>()
    /** Pinned in Your Library (codes), in the order pinned; Liked Songs is pinned until you unpin it. */
    val pins = mutableStateListOf<String>()
    /** What you opened from a search, newest first ("song:…", "album:…", "artist:…"). */
    val searches = mutableStateListOf<String>()
    val plays = mutableStateMapOf<String, Int>()
    /** Plays per song key, counted here when a song starts. */
    val songPlays = mutableStateMapOf<String, Int>()
    /** When each song last started playing (seconds), for Shuffle style "Fewer repeats". */
    val lastPlayed = HashMap<String, Long>()
    /** Where each song was played from last (a ref's code: the playlist, album or radio), for Recents. */
    val playedFrom = HashMap<String, String>()
    var name by mutableStateOf("")
    /** How Your Library is sorted: 0 recents, 1 recently added, 2 alphabetical, 3 creator. */
    var sort by mutableStateOf(0)
    var lastFrom by mutableStateOf<Ref?>(null)

    fun init(context: Context) {
        prefs = context.getSharedPreferences("spotcopy", Context.MODE_PRIVATE)
        likes.addAll(strings("likes"))
        unliked.addAll(strings("unliked"))
        searches.addAll(strings("searches"))
        recents.addAll(strings("recents").mapNotNull(Ref::parse))
        JSONObject(prefs.getString("openedAt", "{}") ?: "{}").let { o -> o.keys().forEach { openedAt[it] = o.getLong(it) } }
        pins.addAll(if (prefs.contains("pins")) strings("pins") else listOf(Ref.Liked.code()))
        name = prefs.getString("name", "") ?: ""
        sort = prefs.getInt("sort", 0)
        lastFrom = prefs.getString("lastFrom", null)?.let(Ref::parse)
        JSONObject(prefs.getString("plays", "{}") ?: "{}").let { o -> o.keys().forEach { plays[it] = o.getInt(it) } }
        JSONObject(prefs.getString("songPlays", "{}") ?: "{}").let { o -> o.keys().forEach { songPlays[it] = o.getInt(it) } }
        JSONObject(prefs.getString("lastPlayed", "{}") ?: "{}").let { o -> o.keys().forEach { lastPlayed[it] = o.getLong(it) } }
        JSONObject(prefs.getString("playedFrom", "{}") ?: "{}").let { o -> o.keys().forEach { playedFrom[it] = o.getString(it) } }
        JSONArray(prefs.getString("playlists", "[]") ?: "[]").let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                val songs = o.getJSONArray("songs").let { s -> List(s.length()) { s.getString(it) } }
                playlists.add(Mine(o.getString("id"), o.getString("name"), songs, o.optLong("created")))
            }
        }
    }

    private fun strings(key: String): List<String> =
        JSONArray(prefs.getString(key, "[]") ?: "[]").let { a -> List(a.length()) { a.getString(it) } }

    private fun put(key: String, list: List<String>) = prefs.edit().putString(key, JSONArray(list).toString()).apply()

    fun liked(key: String) = key in likes

    /** Like or unlike: liking adds it here; unliking a song that is starred on the server hides it here only. */
    fun setLiked(key: String, on: Boolean, starredElsewhere: Boolean) {
        if (on) { likes.remove(key); likes.add(0, key); unliked.remove(key) }
        else { likes.remove(key); if (starredElsewhere && key !in unliked) unliked.add(key) }
        put("likes", likes); put("unliked", unliked)
    }

    fun opened(ref: Ref) {
        if (Prefs.privateOn) return
        // Playing from search results isn't a page you opened.
        if (ref is Ref.Search) return
        recents.remove(ref)
        recents.add(0, ref)
        while (recents.size > 30) recents.removeAt(recents.lastIndex)
        put("recents", recents.map { it.code() })
        val codes = recents.map { it.code() }.toSet()
        openedAt[ref.code()] = System.currentTimeMillis() / 1000
        openedAt.keys.filter { it !in codes }.forEach { openedAt.remove(it) }
        prefs.edit().putString("openedAt", JSONObject(openedAt.toMap()).toString()).apply()
    }

    fun pinned(ref: Ref) = ref.code() in pins

    /** Pin or unpin in Your Library. As on Spotify at most four pins besides Liked Songs; false when that is full. */
    fun pin(ref: Ref, on: Boolean): Boolean {
        val code = ref.code()
        if (on && code !in pins) {
            if (ref != Ref.Liked && pins.count { it != Ref.Liked.code() } >= 4) return false
            pins.add(code)
        }
        if (!on) pins.remove(code)
        put("pins", pins)
        return true
    }

    fun played(from: Ref?) {
        prefs.edit().putString("lastFrom", from?.code()).apply()
        lastFrom = from
    }

    /** A song started playing: count it for the song and its artist. */
    fun countPlay(key: String, artist: String) {
        if (Prefs.privateOn) return
        songPlays[key] = (songPlays[key] ?: 0) + 1
        plays[artist] = (plays[artist] ?: 0) + 1
        lastPlayed[key] = System.currentTimeMillis() / 1000
        lastFrom?.code()?.let { playedFrom[key] = it } ?: playedFrom.remove(key)
        prefs.edit().putString("songPlays", JSONObject(songPlays.toMap()).toString()).putString("plays", JSONObject(plays.toMap()).toString())
            .putString("lastPlayed", JSONObject(lastPlayed.toMap()).toString()).putString("playedFrom", JSONObject(playedFrom.toMap()).toString()).apply()
    }

    /**
     * A library song heard on a speaker this phone follows (Keep playing this): it shows in Recents, on its own, when it
     * played. Not counted as a play here: the app that put it on the speaker counts it, on Navidrome too.
     */
    fun heardElsewhere(key: String) {
        if (Prefs.privateOn) return
        lastPlayed[key] = System.currentTimeMillis() / 1000
        playedFrom.remove(key)
        prefs.edit().putString("lastPlayed", JSONObject(lastPlayed.toMap()).toString()).putString("playedFrom", JSONObject(playedFrom.toMap()).toString()).apply()
    }

    fun searched(code: String) { searches.remove(code); searches.add(0, code); while (searches.size > 30) searches.removeAt(searches.lastIndex); put("searches", searches) }
    fun forgetSearch(code: String) { searches.remove(code); put("searches", searches) }
    fun clearSearches() { searches.clear(); put("searches", searches) }

    fun sortBy(value: Int) { sort = value; prefs.edit().putInt("sort", value).apply() }

    fun rename(value: String) {
        name = value.trim()
        prefs.edit().putString("name", name).apply()
    }

    fun newPlaylist(name: String, songs: List<String> = emptyList()): Mine {
        val mine = Mine("p" + System.currentTimeMillis().toString(36), name.trim().ifEmpty { "My playlist #${playlists.size + 1}" }, songs, System.currentTimeMillis())
        playlists.add(0, mine)
        savePlaylists()
        return mine
    }

    fun addToPlaylist(id: String, keys: List<String>) = editPlaylist(id) { it.copy(songs = it.songs + keys.filter { k -> k !in it.songs }) }
    fun removeFromPlaylist(id: String, key: String) = editPlaylist(id) { it.copy(songs = it.songs - key) }
    fun renamePlaylist(id: String, name: String) = editPlaylist(id) { it.copy(name = name.trim().ifEmpty { it.name }) }
    fun setPlaylistSongs(id: String, keys: List<String>) = editPlaylist(id) { it.copy(songs = keys) }
    fun deletePlaylist(id: String) { playlists.removeAll { it.id == id }; recents.remove(Ref.Playlist(id)); savePlaylists() }

    private fun editPlaylist(id: String, change: (Mine) -> Mine) {
        val i = playlists.indexOfFirst { it.id == id }
        if (i >= 0) { playlists[i] = change(playlists[i]); savePlaylists() }
    }

    private fun savePlaylists() {
        val a = JSONArray()
        playlists.forEach { p -> a.put(JSONObject().put("id", p.id).put("name", p.name).put("songs", JSONArray(p.songs)).put("created", p.created)) }
        prefs.edit().putString("playlists", a.toString()).apply()
    }

    /** Navidrome: the server, the user and a salted token, never the password itself. */
    fun navidrome(): Triple<String, String, Pair<String, String>>? {
        val url = prefs.getString("nd.url", null) ?: return null
        return Triple(url, prefs.getString("nd.user", "") ?: "", (prefs.getString("nd.token", "") ?: "") to (prefs.getString("nd.salt", "") ?: ""))
    }

    fun saveNavidrome(url: String, user: String, token: String, salt: String) =
        prefs.edit().putString("nd.url", url).putString("nd.user", user).putString("nd.token", token).putString("nd.salt", salt).apply()

    fun forgetNavidrome() = prefs.edit().remove("nd.url").remove("nd.user").remove("nd.token").remove("nd.salt").apply()

    /** The queue as it was, so the app opens where you left off, as Spotify does. */
    /**
     * The queue as it was, for the next start: its songs, where it was, and how it played (shuffle with its order, repeat,
     * the songs you added yourself), so it comes back as you left it (Mark, 2026-12-09: after leaving the app, Shuffle
     * was off again and the order gone).
     */
    class SavedQueue(val keys: List<String>, val index: Int, val ms: Long, val shuffle: Boolean, val order: List<Int>, val repeat: Int, val queued: Set<Int>)

    fun saveQueue(q: SavedQueue) =
        prefs.edit().putString("queue", JSONArray(q.keys).toString()).putInt("queue.index", q.index).putLong("queue.ms", q.ms)
            .putBoolean("queue.shuffle", q.shuffle).putString("queue.order", JSONArray(q.order).toString()).putInt("queue.repeat", q.repeat)
            .putString("queue.queued", JSONArray(q.queued.toList()).toString()).apply()

    fun savedQueue(): SavedQueue? {
        val keys = strings("queue").ifEmpty { return null }
        fun ints(key: String) = runCatching { JSONArray(prefs.getString(key, "[]")).let { a -> List(a.length()) { a.getInt(it) } } }.getOrDefault(emptyList())
        return SavedQueue(keys, prefs.getInt("queue.index", 0), prefs.getLong("queue.ms", 0), prefs.getBoolean("queue.shuffle", false),
            ints("queue.order"), prefs.getInt("queue.repeat", 0), ints("queue.queued").toSet())
    }

    /** Sonos speakers added by address, for networks where they can't be found by themselves. */
    fun sonosHosts(): List<String> = strings("sonos.hosts")
    fun addSonosHost(host: String) { val h = host.trim().removePrefix("http://").trimEnd('/'); if (h.isNotEmpty()) put("sonos.hosts", (sonosHosts() - h) + h) }

    /** Sonos rooms marked as favourite: shown first in Connect to a device. */
    fun sonosFavs(): List<String> = strings("sonos.favs")
    fun toggleSonosFav(uuid: String) { val f = sonosFavs(); put("sonos.favs", if (uuid in f) f - uuid else f + uuid); favTick++ }
    var favTick by mutableStateOf(0)

    fun saveSpeakers(list: List<Speaker>) {
        val a = JSONArray()
        list.forEach { s -> a.put(JSONObject().put("uuid", s.uuid).put("name", s.name).put("host", s.host).put("coordinator", s.coordinator).put("group", JSONArray(s.group)).put("model", s.model)) }
        prefs.edit().putString("sonos.speakers", a.toString()).apply()
    }

    fun savedSpeakers(): List<Speaker> = runCatching {
        val a = JSONArray(prefs.getString("sonos.speakers", "[]") ?: "[]")
        List(a.length()) { i -> a.getJSONObject(i).let { o -> Speaker(o.getString("uuid"), o.getString("name"), o.getString("host"), o.getString("coordinator"),
            o.getJSONArray("group").let { g -> List(g.length()) { g.getString(it) } }, o.optString("model")) } }
    }.getOrDefault(emptyList())

    fun number(key: String, default: Long) = prefs.getLong(key, default)
    fun setNumber(key: String, value: Long) = prefs.edit().putLong(key, value).apply()
    fun text(key: String) = prefs.getString(key, "") ?: ""
    fun setText(key: String, value: String) = prefs.edit().putString(key, value).apply()
    fun flag(key: String, default: Boolean) = prefs.getBoolean(key, default)
    fun setFlag(key: String, value: Boolean) = prefs.edit().putBoolean(key, value).apply()
}
