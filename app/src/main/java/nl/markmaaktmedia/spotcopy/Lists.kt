package nl.markmaaktmedia.spotcopy

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Playlists and likes, in one place: on Navidrome when you are connected (as PixelPlayer keeps them), else on the
 * phone. Server playlists have ids starting with "nd:". A song from the phone goes to the server as its server copy.
 */
object Lists {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private fun server(id: String) = id.startsWith("nd:")

    /** The playlists you can add songs to: yours on the server, then the ones on the phone. */
    fun yours(): List<Pair<String, String>> =
        Navidrome.playlists.filter { it.mine && !MixSync.isMix(it) }.map { ("nd:" + it.id) to it.name } + Store.playlists.map { it.id to it.name }

    fun size(id: String) = Navidrome.playlists.firstOrNull { "nd:" + it.id == id }?.songs?.size ?: Store.playlists.firstOrNull { it.id == id }?.songs?.size ?: 0

    fun canChange(id: String) = !server(id) && Store.playlists.any { it.id == id } || Navidrome.playlists.any { "nd:" + it.id == id && it.mine }

    /** Your own playlists you can add to, edit and sort (Spotify's Add, Edit and Sort): not the mixes, the next sync would undo it. */
    fun editable(id: String) = canChange(id) && Navidrome.playlists.none { "nd:" + it.id == id && MixSync.isMix(it) }

    /** A playlist's song keys as stored, in order, including songs this phone can't find (they stay where they are when editing). */
    fun keys(id: String): List<String> =
        Navidrome.playlists.firstOrNull { "nd:" + it.id == id }?.songs ?: Store.playlists.firstOrNull { it.id == id }?.songs ?: emptyList()

    /**
     * Saves an edited playlist, once, when you tap Save: the new name and the songs (taken out or moved), each only when
     * it changed. On the server the songs are replaced in one go, then the name, one after the other so neither undoes the other.
     */
    fun saveEdit(id: String, name: String?, keys: List<String>?, was: List<String>) {
        if (!server(id)) { keys?.let { Store.setPlaylistSongs(id, it) }; name?.let { Store.renamePlaylist(id, it) }; return }
        if (name == null && keys == null) return
        scope.launch {
            val nd = id.removePrefix("nd:")
            var problem: String? = null
            if (keys != null) problem = Navidrome.replacePlaylistSongs(nd, keys, was)
            if (problem == null && name != null) problem = Navidrome.renamePlaylist(nd, name)
            problem?.let(Toast::show)
        }
    }

    private fun serverKeys(items: List<Item>) = items.mapNotNull { Lib.onServer(it)?.key }

    private fun report(problem: String?, done: String) = Toast.show(problem ?: done)

    /** A new playlist: on the server when connected, else here. Gives the new playlist's id to [then]. */
    fun create(name: String, items: List<Item>, then: (String) -> Unit) {
        val clean = name.trim().ifEmpty { "My playlist #${yours().size + 1}" }
        if (!Navidrome.connected) { then(Store.newPlaylist(clean, items.map { it.key }).id); return }
        scope.launch {
            val problem = Navidrome.createPlaylist(clean, serverKeys(items))
            if (problem != null) Toast.show(problem)
            else Navidrome.playlists.filter { it.mine && it.name == clean && !MixSync.isMix(it) }.maxByOrNull { it.changed }?.let { then("nd:" + it.id) }
        }
    }

    fun add(id: String, items: List<Item>) {
        val name = yours().firstOrNull { it.first == id }?.second ?: "playlist"
        if (!server(id)) { Store.addToPlaylist(id, items.map { it.key }); Toast.show("Added to $name"); return }
        // A Spotify song only goes in as the server's own copy; without one there is nothing to add (Spotify keys never go to Navidrome).
        val keys = serverKeys(items)
        if (keys.isEmpty()) { Toast.show(if (items.any { Spotify.isSpotify(it.key) }) "Spotify songs can't go in a server playlist" else "Not on your server"); return }
        scope.launch { report(Navidrome.addToPlaylist(id.removePrefix("nd:"), keys), "Added to $name") }
    }

    fun remove(id: String, item: Item) {
        if (!server(id)) { Store.removeFromPlaylist(id, item.key); return }
        val key = Lib.onServer(item)?.key ?: return
        scope.launch { report(Navidrome.removeFromPlaylist(id.removePrefix("nd:"), key), "Removed from this playlist") }
    }

    fun rename(id: String, name: String) {
        if (!server(id)) { Store.renamePlaylist(id, name); return }
        scope.launch { Navidrome.renamePlaylist(id.removePrefix("nd:"), name.trim())?.let(Toast::show) }
    }

    fun delete(id: String) {
        if (!server(id)) { Store.deletePlaylist(id); Toast.show("Playlist deleted"); return }
        scope.launch { report(Navidrome.deletePlaylist(id.removePrefix("nd:")), "Playlist deleted") }
    }

    /** Like or unlike: a star on the server when the song is there and you are connected, else a like on the phone. */
    fun like(item: Item, on: Boolean) {
        val there = if (Navidrome.connected && Navidrome.likes) Lib.onServer(item) else null
        if (there != null) {
            scope.launch { report(Navidrome.star(there.key, on), if (on) "Added to Liked Songs" else "Removed from Liked Songs") }
            Store.setLiked(Lib.here(item).key, false, starredElsewhere = false)
        } else {
            Store.setLiked(Lib.here(item).key, on, starredElsewhere = false)
            Toast.show(if (on) "Added to Liked Songs" else "Removed from Liked Songs")
        }
    }
}
