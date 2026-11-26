package nl.markmaaktmedia.spotcopy

import android.content.Context
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Everything the screens show, from the real sources: the music on this phone, the Navidrome server, and what the
 * app remembers (likes, your playlists, what you played). The feeds on Home are worked out from those.
 */
object Lib {
    var local by mutableStateOf<List<Album>>(emptyList())
    /** Whether this phone's music has been read at least once (with permission). */
    var scanned by mutableStateOf(false)
    var scanning by mutableStateOf(false)

    val albums: List<Album> by derivedStateOf { local + Navidrome.albums }
    private val byKey: Map<String, Item> by derivedStateOf { albums.flatMap(::items).associateBy { it.key } }
    private val byId: Map<String, Album> by derivedStateOf { albums.associateBy { it.id } }

    val user get() = Store.name.ifBlank { "you" }
    val userLetter get() = Store.name.ifBlank { "Y" }.take(1).uppercase()
    val empty get() = albums.isEmpty()

    suspend fun scan(context: Context) {
        scanning = true
        local = withContext(Dispatchers.IO) { runCatching { LocalSource.load(context) }.getOrDefault(emptyList()) }
        scanned = true
        scanning = false
    }

    fun items(album: Album) = album.tracks.map { Item(it, album) }
    fun item(key: String) = byKey[key]
    fun album(id: String) = byId[id]
    val all get() = byKey.values.toList()

    /** Artists, the ones you play most first. */
    val artists: List<String> by derivedStateOf {
        albums.groupBy { it.artist }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<Album>>> { Store.plays[it.key] ?: 0 }.thenByDescending { e -> e.value.sumOf { it.tracks.size } })
            .map { it.key }
    }

    fun albumsBy(artist: String) = albums.filter { it.artist == artist }
    fun cover(artist: String): Any? = albumsBy(artist).firstOrNull()?.cover

    /** Songs from a few artists, taking turns, as a mix mixes them. */
    private fun turns(artists: List<String>): List<Item> {
        val lists = artists.map { a -> albumsBy(a).flatMap(::items) }
        return (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { i -> lists.mapNotNull { it.getOrNull(i) } }
    }

    /** Up to four mixes, one per genre with more than one artist; without genres, artists in threes. */
    val mixes: List<MixPick> by derivedStateOf {
        val byGenre = albums.filter { it.genre.isNotBlank() }.groupBy { it.genre }.values
            .map { list -> list.map { it.artist }.distinct().sortedByDescending { Store.plays[it] ?: 0 } }
            .filter { it.size >= 2 }.sortedByDescending { it.size }
        val groups = byGenre.ifEmpty { artists.chunked(3).filter { it.size >= 2 } }
        groups.take(4).mapIndexed { i, a -> MixPick(i + 1, a) }
    }

    fun mixArt(m: MixPick) = Art.Mix(cover(m.artists.first()), m.n, albumsBy(m.artists.first()).firstOrNull()?.tint ?: 0xFF535353)
    fun mixLine(m: MixPick) = m.artists.take(3).joinToString(", ") + if (m.artists.size > 3) " and more" else ""

    val recentlyAdded: List<Album> get() = local.sortedByDescending { it.added }.take(10)
    val favourites: List<String> get() = artists.take(8)

    /** What you opened or played last, as pages; filled up with new albums while there is little history. */
    val jumpBackIn: List<Collection> get() {
        val opened = Store.recents.filter { it !is Ref.Liked }.mapNotNull(::find).filter { it.items.isNotEmpty() }.take(8)
        val fill = albums.sortedByDescending { it.added }.map { open(Ref.AlbumOf(it.id)) }.filter { c -> opened.none { it.ref == c.ref } }
        return (opened + fill).take(8)
    }

    /** The eight tiles at the top of Home: Liked Songs, then what you had open last. */
    val shortcuts: List<Ref> get() {
        val refs = (listOf<Ref>(Ref.Liked) + Store.recents + mixes.take(1).map { Ref.Mix(it.n) } + albums.sortedByDescending { it.added }.map { Ref.AlbumOf(it.id) })
        return refs.distinct().filter { find(it) != null }.take(8)
    }

    /** Your Library: Liked Songs and your playlists pinned on top, then everything else, the last opened first. */
    val shelf: List<ShelfPick> get() {
        val pinned = listOf(ShelfPick(Ref.Liked, pinned = true)) + Store.playlists.map { ShelfPick(Ref.Playlist(it.id)) }
        val rest = (Store.recents + albums.sortedByDescending { it.added }.map { Ref.AlbumOf(it.id) } + artists.map { Ref.Artist(it) })
            .distinct().filter { r -> pinned.none { it.ref == r } && find(r) != null }
        return pinned + rest.map { ShelfPick(it) }
    }

    private val palette = listOf(0xFFE1118C, 0xFF7D4B32, 0xFF8D67AB, 0xFF0D72EA, 0xFFD84000, 0xFFBA5D07, 0xFF148A08, 0xFF503750, 0xFF608108, 0xFF1E3264, 0xFFAF2896, 0xFF27856A)

    /** Browse all: a tile per genre. */
    val genres: List<TilePick> get() = albums.filter { it.genre.isNotBlank() }.groupBy { it.genre }.entries
        .sortedByDescending { it.value.size }
        .map { (g, list) -> TilePick(g, palette[(g.hashCode() and 0x7fffffff) % palette.size], list.map { it.artist }.distinct(), list) }

    /** Start browsing: this phone, the server, what came in last, and your likes. */
    val startTiles: List<TilePick> get() = listOfNotNull(
        TilePick("On this phone", 0xFF1E7346, emptyList(), local).takeIf { local.isNotEmpty() },
        TilePick("Navidrome", 0xFF2D46B9, emptyList(), Navidrome.albums).takeIf { Navidrome.albums.isNotEmpty() },
        TilePick("Recently added", 0xFF477D95, emptyList(), albums.sortedByDescending { it.added }.take(12)).takeIf { albums.isNotEmpty() },
        TilePick("Liked Songs", 0xFF5038A0, emptyList()),
    )

    /** A page for a ref, or nothing when what it points at is gone (an album removed from the phone). */
    fun find(ref: Ref): Collection? = when (ref) {
        is Ref.AlbumOf -> album(ref.id)?.let { open(ref) }
        is Ref.Playlist -> Store.playlists.firstOrNull { it.id == ref.id }?.let { open(ref) }
        is Ref.Mix -> mixes.firstOrNull { it.n == ref.n }?.let { open(ref) }
        is Ref.Artist -> if (albumsBy(ref.name).isNotEmpty()) open(ref) else null
        is Ref.Tile -> if ((startTiles + genres).any { it.title == ref.title }) open(ref) else null
        Ref.Liked -> open(ref)
        is Ref.Radio -> if (if (ref.song) item(ref.seed) != null else albumsBy(ref.seed).isNotEmpty()) open(ref) else null
    }

    fun open(ref: Ref): Collection = when (ref) {
        Ref.Liked -> {
            val items = Store.likes.mapNotNull(::item)
            Collection(ref, Kind.Playlist, "Liked Songs", "Playlist • ${songs(items.size)}", Store.name.ifBlank { "You" }, Art.Liked, 0xFF5038E0, items)
        }
        is Ref.Mix -> {
            val m = mixes.firstOrNull { it.n == ref.n }
            if (m == null) gone(ref) else
                Collection(ref, Kind.Playlist, "Mix ${m.n}", "Playlist • Made for $user", "SpotCopy", mixArt(m), albumsBy(m.artists.first()).first().tint, turns(m.artists))
        }
        is Ref.AlbumOf -> {
            val a = album(ref.id)
            if (a == null) gone(ref) else
                Collection(ref, Kind.Album, a.title, "Album • ${a.artist}", a.artist, Art.One(a.cover), a.tint, items(a), album = a)
        }
        is Ref.Playlist -> {
            val p = Store.playlists.firstOrNull { it.id == ref.id }
            if (p == null) gone(ref) else {
                val items = p.songs.mapNotNull(::item)
                val covers = items.map { it.album }.distinctBy { it.id }
                val art = when {
                    covers.size >= 4 -> Art.Four(covers.take(4).map { it.cover })
                    covers.isNotEmpty() -> Art.One(covers.first().cover)
                    else -> Art.Blank
                }
                Collection(ref, Kind.Playlist, p.name, "Playlist • ${Store.name.ifBlank { "You" }}", Store.name.ifBlank { "You" }, art, covers.firstOrNull()?.tint ?: 0xFF535353, items)
            }
        }
        is Ref.Artist -> {
            val list = albumsBy(ref.name)
            Collection(ref, Kind.Artist, ref.name, "Artist", ref.name, Art.Round(list.firstOrNull()?.cover), list.firstOrNull()?.tint ?: 0xFF535353, list.flatMap(::items))
        }
        is Ref.Radio -> radio(ref)
        is Ref.Tile -> {
            val t = (startTiles + genres).firstOrNull { it.title == ref.title }
            when {
                t == null -> gone(ref)
                t.title == "Liked Songs" -> open(Ref.Liked)
                else -> {
                    val covers = t.albums.distinctBy { it.id }
                    val art = if (covers.size >= 4) Art.Four(covers.take(4).map { it.cover }) else Art.One(covers.firstOrNull()?.cover)
                    Collection(ref, Kind.Playlist, t.title, "Playlist • SpotCopy", "SpotCopy", art, t.color, covers.flatMap(::items))
                }
            }
        }
    }

    /**
     * A radio from your own library: the seed first, then the artist's songs mixed with those of artists in the same
     * genre (most played first), shuffled the same way each time so the page and the queue agree.
     */
    private fun radio(ref: Ref.Radio): Collection {
        val seedItem = if (ref.song) item(ref.seed) else null
        val artist = seedItem?.album?.artist ?: ref.seed
        val genre = (seedItem?.album ?: albumsBy(artist).firstOrNull())?.genre.orEmpty()
        // Artists in the same genre first; when there are few, those you play most fill it up.
        val sameGenre = albums.filter { genre.isNotBlank() && it.genre == genre && it.artist != artist }.map { it.artist }.distinct().sortedByDescending { Store.plays[it] ?: 0 }
        val near = (sameGenre + artists.filter { it != artist && it !in sameGenre }).take(if (sameGenre.size >= 4) 6 else 8)
        val pool = (albumsBy(artist).flatMap(::items) + near.flatMap { a -> albumsBy(a).flatMap(::items) }).filter { it.key != seedItem?.key }
        val mixed = pool.shuffled(java.util.Random(ref.code().hashCode().toLong())).take(50)
        val items = listOfNotNull(seedItem) + mixed
        val title = (seedItem?.track?.title ?: artist) + " Radio"
        val covers = items.map { it.album }.distinctBy { it.id }
        val art = if (covers.size >= 4) Art.Four(covers.take(4).map { it.cover }) else Art.One(covers.firstOrNull()?.cover)
        return Collection(ref, Kind.Playlist, title, "Playlist • SpotCopy", "SpotCopy", art, covers.firstOrNull()?.tint ?: 0xFF535353, items)
    }

    fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

    private fun gone(ref: Ref) = Collection(ref, Kind.Playlist, "Not available", "", "", Art.Blank, 0xFF535353, emptyList())
}
