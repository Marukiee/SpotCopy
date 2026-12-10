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

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
    private fun keyOf(a: Album) = norm(a.title) + "|" + norm(a.artist)
    // Only the phone's albums that are shown count: with the phone's music hidden, the server's copies show instead.
    private val localAlbumKeys: Set<String> by derivedStateOf { (if (Prefs.local) local else emptyList()).map(::keyOf).toSet() }
    /** Songs on the phone by title and artist, to find the phone's copy of a server song. */
    private val localByName: Map<String, Item> by derivedStateOf { local.flatMap(::items).associateBy { norm(it.track.title) + "|" + norm(it.track.artist) } }

    /** Everything, once: the phone's albums, and the server's albums that are not also on the phone. */
    val albums: List<Album> by derivedStateOf { (if (Prefs.local) local else emptyList()) + if (!Navidrome.library || Prefs.offline) emptyList() else Navidrome.albums.filter { norm(it.title) + "|" + norm(it.artist) !in localAlbumKeys } }
    private val byKey: Map<String, Item> by derivedStateOf { (local + Navidrome.albums).flatMap(::items).associateBy { it.key } }

    /**
     * A cover the file on this phone has first, Navidrome's only when there is none (Mark, 2026-12-05, as on the Mac): a
     * server album also on the phone shows the phone's cover, wherever it shows (playlists, search, the player); an album
     * on the phone whose file has no cover shows the server's. Null when the album is only in one place. Used by the
     * image loader ([PhoneFirst]), so every cover follows it.
     */
    fun phoneFirst(cover: Any): PhoneFirst? = when (cover) {
        is String -> phoneCoverOf[cover]?.let { PhoneFirst(it, cover) }
        is android.net.Uri -> serverCoverOf[cover.toString()]?.let { PhoneFirst(cover, it) }
        else -> null
    }
    /** A server album's cover address, to the cover of its copy on the phone. */
    private val phoneCoverOf: Map<String, android.net.Uri> by derivedStateOf {
        val phone = local.mapNotNull { a -> (a.cover as? android.net.Uri)?.let { keyOf(a) to it } }.toMap()
        Navidrome.albums.mapNotNull { a -> (a.cover as? String)?.let { c -> phone[keyOf(a)]?.let { c to it } } }.toMap()
    }
    /** A phone album's cover, to the cover address of the same album on the server. */
    private val serverCoverOf: Map<String, String> by derivedStateOf {
        val server = Navidrome.albums.mapNotNull { a -> (a.cover as? String)?.let { keyOf(a) to it } }.toMap()
        local.mapNotNull { a -> (a.cover as? android.net.Uri)?.let { c -> server[keyOf(a)]?.let { c.toString() to it } } }.toMap()
    }

    /** The phone's copy of a song when there is one (a server song you also have here), else the song itself. */
    fun here(item: Item): Item = if (item.album.local) item else localByName[norm(item.track.title) + "|" + norm(item.track.artist)] ?: item

    private val serverByName: Map<String, Item> by derivedStateOf { Navidrome.albums.flatMap(::items).associateBy { norm(it.track.title) + "|" + norm(it.track.artist) } }

    /** The song as the server knows it (for its playlists and stars), or null when it isn't on the server. */
    fun onServer(item: Item): Item? = if (item.key.startsWith("nd:")) item else serverByName[norm(item.track.title) + "|" + norm(item.track.artist)]

    /** Liked Songs: what you liked here, newest first, then your stars on Navidrome; the phone's copy where there is one. */
    val liked: List<Item> by derivedStateOf {
        val mine = Store.likes.mapNotNull(::item)
        val stars = if (!Navidrome.likes) emptyList() else Navidrome.starred.entries.sortedByDescending { it.value }.mapNotNull { item(it.key) }.map(::here)
        (mine + stars).distinctBy { it.key }.filter { it.key !in Store.unliked }
    }
    private val likedKeys: Set<String> by derivedStateOf { liked.map { it.key }.toSet() }

    /**
     * Songs with chords: the song of the library each sheet in the chords folder goes with (the same title and artist
     * rules as the lyrics page), the phone's copy where there is one, by artist and title. Worked out again when the
     * folder is read again or the library changes.
     */
    val withChords: List<Item> by derivedStateOf {
        // Not the sheets the chord tool made: they come in once approved (Mark, 2026-12-02).
        val sheets = Chords.entries.filter { !it.auto }
        if (sheets.isEmpty()) emptyList() else {
            val index = ChordMatch.SongIndex(albums.flatMap(::items)) { Chords.key(it) }
            sheets.mapNotNull { e -> index.song(e.sheet.title.orEmpty(), e.sheet.artist.orEmpty()) }.map(::here).distinctBy { it.key }
                .sortedWith(compareBy({ it.track.artist.lowercase() }, { it.track.title.lowercase() }))
        }
    }
    fun isLiked(i: Item) = here(i).key in likedKeys || (Navidrome.likes && onServer(i)?.key?.let { it in Navidrome.starred } ?: false)
    private val byId: Map<String, Album> by derivedStateOf { albums.associateBy { it.id } }
    /** The library's albums by name and artist, the phone's first, to find the copy of an album that is shown. */
    private val byName: Map<String, Album> by derivedStateOf { albums.reversed().associateBy(::keyOf) }
    private val serverById: Map<String, Album> by derivedStateOf { Navidrome.albums.associateBy { it.id } }
    private val localById: Map<String, Album> by derivedStateOf { local.associateBy { it.id } }
    /** Every album seen on the phone this run, by id, so a page stays open when its album leaves the phone (a download removed). */
    private val seen = HashMap<String, String>()

    val user get() = Store.name.ifBlank { "you" }
    /** Who the lists the app makes for you (mixes, genres, radios) are by: you. */
    val me get() = Store.name.ifBlank { "You" }
    val userLetter get() = Store.name.ifBlank { "Y" }.take(1).uppercase()
    val empty get() = albums.isEmpty()

    suspend fun scan(context: Context) {
        scanning = true
        local = withContext(Dispatchers.IO) { runCatching { LocalSource.load(context) }.getOrDefault(emptyList()) }
        local.forEach { seen[it.id] = keyOf(it) }
        scanned = true
        scanning = false
    }

    fun items(album: Album) = album.tracks.map { Item(it, album) }
    /** A song by key; a Spotify song (found in Search, in the queue) comes from what Spotify told before. */
    fun item(key: String) = byKey[key] ?: Spotify.item(key)

    /** The library's own copy of a song from elsewhere (Spotify), the phone's first, by title and artist; null when it has none. */
    fun findOwn(item: Item): Item? {
        val name = norm(item.track.title) + "|" + norm(item.track.artist)
        return localByName[name] ?: serverByName[name]
    }

    /**
     * An album by id, as the library shows it. A server album that is also on the phone is left out of the library, so
     * its id finds the phone's copy (Home's Navidrome row and filter use server ids); an album that left the phone (a
     * download removed) finds the server's copy again. A server album also opens when server music is hidden.
     */
    fun album(id: String): Album? = shown(id) ?: serverById[id]

    /** The album as the library shows it, or null when the library doesn't show it (so it stays out of the feeds). */
    private fun shown(id: String): Album? {
        byId[id]?.let { return it }
        val key = (localById[id] ?: serverById[id])?.let(::keyOf) ?: seen[id]
        return key?.let { byName[it] }
    }

    /** The same ref, with an album under the id the library shows it by, so one album is never two tiles. */
    fun canon(ref: Ref): Ref = if (ref is Ref.AlbumOf) album(ref.id)?.let { Ref.AlbumOf(it.id) } ?: ref else ref
    val all get() = byKey.values.toList()

    /** Artists, the ones you play most first. */
    val artists: List<String> by derivedStateOf {
        albums.groupBy { it.artist }.entries
            .sortedWith(compareByDescending<Map.Entry<String, List<Album>>> { Store.plays[it.key] ?: 0 }.thenByDescending { e -> e.value.sumOf { it.tracks.size } })
            .map { it.key }
    }

    private val byArtist: Map<String, List<Album>> by derivedStateOf { albums.groupBy { it.artist } }
    fun albumsBy(artist: String) = byArtist[artist].orEmpty()
    fun cover(artist: String): Any? = albumsBy(artist).firstOrNull()?.cover

    /** A Daily Mix's songs: today's playlist on Navidrome when an app wrote it (the same in every app), else worked out here. */
    private fun mixToday(m: MixPick): List<Item> =
        MixSync.ofToday("daily", m.n.toString())?.songs?.mapNotNull(::item)?.map(::here)?.takeIf { it.isNotEmpty() } ?: turns(m.artists)

    /** The cover of a mix another app made: the same two-colour cover, Your Mix in navy and sky, PixelPlayer's Daily Mix in plum and pink. */
    fun serverMixArt(p: NdPlaylist, m: MixSync.Mark): Art.Mix {
        val first = p.songs.firstNotNullOfOrNull(::item)?.let(::here)
        return if (m.kind == "your") Art.Mix(first?.album?.cover, 5, 0, "Your Mix") else Art.Mix(first?.album?.cover, 6, 0, "Daily Mix")
    }

    /** Who's in a mix another app made: its first artists. */
    fun serverMixLine(p: NdPlaylist): String =
        p.songs.asSequence().mapNotNull(::item).map { it.track.artist.substringBefore(";").trim() }.distinct().take(3).joinToString(", ")

    /** A Daily Mix's songs as worked out here: 50 songs of its artists, spread, new each day (Recommend.mix). */
    fun mixSongs(m: MixPick): List<Item> = turns(m.artists, m.n)

    /** Songs from a group of artists as a mix mixes them: the ones you like and play a little more, never one artist twice in a row. */
    private fun turns(artists: List<String>, n: Int = 0): List<Item> {
        val day = java.time.LocalDate.now().toEpochDay()
        return Recommend.mix(taste, artists, 50, seed = day * 31 + n).mapNotNull(::item).map(::here)
    }

    /**
     * The library as the recommendation rules see it: every song with its album's artist, genres and year, how often it
     * was played (on the server and here) and whether you like it; your playlists; the server's similar artists.
     */
    val taste: Recommend.Library by derivedStateOf {
        val songs = albums.flatMap { a ->
            val genres = Recommend.tags(a.genre)
            val year = Recommend.year(a.year)
            items(a).map { i -> Recommend.Song(i.key, a.artist, a.id, genres, year, i.track.plays + (Store.songPlays[i.key] ?: 0), isLiked(i)) }
        }
        val lists = Store.playlists.map { it.songs } + Navidrome.playlists.filterNot(MixSync::isMix).map { it.songs }
        Recommend.Library(songs, lists, Similar.known)
    }

    /** Up to four Daily Mixes: groups of artists alike each other (Recommend.groups), the ones you play most leading. */
    val mixes: List<MixPick> by derivedStateOf {
        val groups = Recommend.groups(taste, artists, count = 4).filter { it.size >= 2 }
        groups.mapIndexed { i, a -> MixPick(i + 1, a) }
    }

    fun mixArt(m: MixPick) = Art.Mix(cover(m.artists.first()), m.n, albumsBy(m.artists.first()).firstOrNull()?.tint ?: 0xFF535353)
    fun mixLine(m: MixPick) = m.artists.take(3).joinToString(", ") + if (m.artists.size > 3) " and more" else ""

    // The feeds are worked out once and kept until what they are made of changes, so tabs open at once.
    private val newest: List<Album> by derivedStateOf { albums.sortedByDescending { it.added } }
    val recentlyAdded: List<Album> by derivedStateOf { local.sortedByDescending { it.added }.take(10) }
    val favourites: List<String> by derivedStateOf { artists.take(8) }

    /** Whether a ref still points at something, without building its page. */
    fun exists(ref: Ref): Boolean = when (ref) {
        Ref.Liked -> true
        is Ref.AlbumOf -> shown(ref.id) != null
        is Ref.Playlist -> playlistExists(ref.id)
        is Ref.Mix -> mixes.any { it.n == ref.n }
        is Ref.Artist -> albumsBy(ref.name).isNotEmpty()
        is Ref.Tile -> (startTiles + genres).any { it.title == ref.title }
        is Ref.Radio -> if (ref.song) item(ref.seed) != null else albumsBy(ref.seed).isNotEmpty()
        // Not a page of its own: kept out of the shortcuts, the Recents row and Your Library.
        is Ref.Search -> false
        is Ref.LikedBy -> likedBy(ref.artist).isNotEmpty()
        Ref.WithChords -> Chords.entries.isNotEmpty()
    }

    private fun playlistExists(id: String) = Store.playlists.any { it.id == id } || Navidrome.playlists.any { "nd:" + it.id == id }

    /** What you opened or played last, as pages; filled up with new albums while there is little history. */
    val jumpBackIn: List<Collection> by derivedStateOf {
        val opened = Store.recents.filter { it !is Ref.Liked && it !is Ref.LikedBy && exists(it) }.map(::canon).distinct().take(8).map(::open).filter { it.items.isNotEmpty() }
        val fill = newest.take(16).map { open(Ref.AlbumOf(it.id)) }.filter { c -> opened.none { it.ref == c.ref } }
        (opened + fill).take(8)
    }

    /** The eight tiles at the top of Home: Liked Songs, then what you had open last. */
    val shortcuts: List<Ref> by derivedStateOf {
        (listOf<Ref>(Ref.Liked) + Store.recents + mixes.take(1).map { Ref.Mix(it.n) } + newest.take(16).map { Ref.AlbumOf(it.id) })
            .filter { it !is Ref.LikedBy && exists(it) }.map(::canon).distinct().take(8)
    }

    /** Your Library: Liked Songs and your playlists on top, then everything else, the last opened first; what you pinned above all. */
    val shelf: List<ShelfPick> by derivedStateOf {
        val you = Store.name.ifBlank { "You" }
        val lists = Store.playlists.map { ShelfPick(Ref.Playlist(it.id), kind = Kind.Playlist, title = it.name, owner = you, added = it.created / 1000) } +
            Navidrome.playlists.filterNot(MixSync::isMix).map { ShelfPick(Ref.Playlist("nd:" + it.id), kind = Kind.Playlist, title = it.name, owner = it.owner, added = it.changed) }
        val byRef = lists.associateBy { it.ref }
        val liked = ShelfPick(Ref.Liked, kind = Kind.Playlist, title = "Liked Songs", owner = you, added = Long.MAX_VALUE)
        // Songs with chords as soon as the chords folder has sheets, a playlist like the others (Mark, 2026-11-30).
        val chords = if (Chords.entries.isEmpty()) null else ShelfPick(Ref.WithChords, kind = Kind.Playlist, title = "Songs with chords", owner = you, added = 0)
        // As Spotify's Recents: what you played or opened last comes first, playlists too; then playlists never opened, then
        // the newest albums and the artists. Opening a genre or another tile from Search doesn't save it, as on Spotify.
        val order = (Store.recents.filter { it !is Ref.LikedBy && it !is Ref.Tile && it !is Ref.Search && exists(it) }.map(::canon) +
            listOf(Ref.Liked) + lists.map { it.ref } + listOfNotNull(chords?.ref) + newest.map { Ref.AlbumOf(it.id) } + artists.map { Ref.Artist(it) }).distinct()
        val picks = order.mapNotNull { r ->
            when (r) {
                Ref.Liked -> liked
                Ref.WithChords -> chords
                is Ref.Playlist -> byRef[r]
                is Ref.AlbumOf -> album(r.id).let { a -> ShelfPick(r, kind = Kind.Album, local = a?.local == true, title = a?.title.orEmpty(), owner = a?.artist.orEmpty(), added = a?.added ?: 0) }
                is Ref.Artist -> albumsBy(r.name).let { l -> ShelfPick(r, kind = Kind.Artist, local = l.all { it.local }, title = r.name, owner = r.name, added = l.maxOfOrNull { it.added } ?: 0) }
                else -> ShelfPick(r, kind = Kind.Playlist, title = r.code())
            }
        }
        // Pins (Liked Songs until you unpin it) carry the green pin and go on top in the order you pinned them.
        val pins = Store.pins.toList()
        picks.map { it.copy(pinned = it.ref.code() in pins) }
            .sortedBy { p -> pins.indexOf(p.ref.code()).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    /** Your playlists and the server's (not the mixes), for search: where each leads, its name and who made it. */
    val searchLists: List<Triple<Ref, String, String>> by derivedStateOf {
        val you = Store.name.ifBlank { "You" }
        Store.playlists.map { Triple<Ref, String, String>(Ref.Playlist(it.id), it.name, you) } +
            Navidrome.playlists.filterNot(MixSync::isMix).map { Triple(Ref.Playlist("nd:" + it.id), it.name, it.owner) }
    }

    private val palette = listOf(0xFFE1118C, 0xFF7D4B32, 0xFF8D67AB, 0xFF0D72EA, 0xFFD84000, 0xFFBA5D07, 0xFF148A08, 0xFF503750, 0xFF608108, 0xFF1E3264, 0xFFAF2896, 0xFF27856A)

    /** Browse all: a tile per genre. */
    val genres: List<TilePick> by derivedStateOf { albums.filter { it.genre.isNotBlank() }.groupBy { it.genre }.entries
        .sortedByDescending { it.value.size }
        .map { (g, list) -> TilePick(g, palette[(g.hashCode() and 0x7fffffff) % palette.size], list.map { it.artist }.distinct(), list) } }

    /** Start browsing: this phone, the server, what came in last, and your likes. */
    val startTiles: List<TilePick> by derivedStateOf { listOfNotNull(
        TilePick("On this phone", 0xFF1E7346, emptyList(), local).takeIf { local.isNotEmpty() },
        TilePick("Navidrome", 0xFF2D46B9, emptyList(), Navidrome.albums).takeIf { Navidrome.library && !Prefs.offline && Navidrome.albums.isNotEmpty() },
        TilePick("Recently added", 0xFF477D95, emptyList(), newest.take(12)).takeIf { albums.isNotEmpty() },
        TilePick("Liked Songs", 0xFF5038A0, emptyList()),
    ) }

    /** A page for a ref, or nothing when what it points at is gone (an album removed from the phone). */
    fun find(ref: Ref): Collection? = when (ref) {
        is Ref.AlbumOf -> album(ref.id)?.let { open(ref) }
        is Ref.Playlist -> if (playlistExists(ref.id)) open(ref) else null
        is Ref.Mix -> mixes.firstOrNull { it.n == ref.n }?.let { open(ref) }
        is Ref.Artist -> if (albumsBy(ref.name).isNotEmpty()) open(ref) else null
        is Ref.Tile -> if ((startTiles + genres).any { it.title == ref.title }) open(ref) else null
        Ref.Liked -> open(ref)
        is Ref.Radio -> if (if (ref.song) item(ref.seed) != null else albumsBy(ref.seed).isNotEmpty()) open(ref) else null
        // The player's "Playing from search" reads this, also after a restart when the results are gone.
        is Ref.Search -> open(ref)
        is Ref.LikedBy -> if (likedBy(ref.artist).isNotEmpty()) open(ref) else null
        Ref.WithChords -> open(ref)
    }

    fun open(ref: Ref): Collection = when (ref) {
        Ref.Liked -> {
            val items = liked
            // As Spotify's Your Library: "Playlist • <your name>".
            Collection(ref, Kind.Playlist, "Liked Songs", "Playlist • $me", Store.name.ifBlank { "You" }, Art.Liked, 0xFF5038E0, items)
        }
        is Ref.Search -> {
            val items = Searched.songs(ref.query)
            Collection(ref, Kind.Playlist, ref.query, "Search", me, Art.One(items.firstOrNull()?.album?.cover), items.firstOrNull()?.album?.tint ?: 0xFF535353, items)
        }
        is Ref.Mix -> {
            val m = mixes.firstOrNull { it.n == ref.n }
            if (m == null) gone(ref) else
                Collection(ref, Kind.Playlist, "Daily Mix ${m.n}", "Playlist • Made for $user", me, mixArt(m), mixTint(m.n), mixToday(m))
        }
        is Ref.AlbumOf -> {
            // The ref stays as asked (rows on Home key their cards by it; two server albums can have the same phone copy).
            val a = album(ref.id)
            if (a == null) gone(ref) else
                Collection(ref, Kind.Album, a.title, "Album • ${a.artist}", a.artist, Art.One(a.cover), a.tint, items(a), album = a)
        }
        is Ref.Playlist -> {
            val nd = Navidrome.playlists.firstOrNull { "nd:" + it.id == ref.id }
            val p = Store.playlists.firstOrNull { it.id == ref.id } ?: nd?.let { Mine(ref.id, it.name, it.songs, it.changed * 1000) }
            val owner = nd?.owner ?: Store.name.ifBlank { "You" }
            val mark = nd?.let(MixSync::markOf)
            if (p == null) gone(ref) else if (nd != null && mark != null) {
                // A mix on the server (from this app or another): its own cover and colour, as the Daily Mixes.
                val art = serverMixArt(nd, mark)
                Collection(ref, Kind.Playlist, nd.name, "Playlist • Made for $user", me, art, mixTint(art.n), nd.songs.mapNotNull(::item).map(::here))
            } else {
                val items = p.songs.mapNotNull(::item).map(::here)
                val covers = items.map { it.album }.distinctBy { it.id }
                val art = when {
                    covers.size >= 4 -> Art.Four(covers.take(4).map { it.cover })
                    covers.isNotEmpty() -> Art.One(covers.first().cover)
                    else -> Art.Blank
                }
                Collection(ref, Kind.Playlist, p.name, "Playlist • $owner", owner, art, covers.firstOrNull()?.tint ?: 0xFF535353, items)
            }
        }
        is Ref.Artist -> {
            val list = albumsBy(ref.name)
            Collection(ref, Kind.Artist, ref.name, "Artist", ref.name, Art.Round(list.firstOrNull()?.cover), list.firstOrNull()?.tint ?: 0xFF535353, list.flatMap(::items))
        }
        is Ref.Radio -> radio(ref)
        is Ref.LikedBy -> Collection(ref, Kind.Playlist, "Liked Songs", "Playlist • ${ref.artist}", Store.name.ifBlank { "You" }, Art.Liked, 0xFF5038E0, likedBy(ref.artist))
        Ref.WithChords -> Collection(ref, Kind.Playlist, "Songs with chords", "Playlist • ${Store.name.ifBlank { "You" }}", Store.name.ifBlank { "You" }, Art.Chords, 0xFF1E6B45, withChords)
        is Ref.Tile -> {
            val t = (startTiles + genres).firstOrNull { it.title == ref.title }
            when {
                t == null -> gone(ref)
                t.title == "Liked Songs" -> open(Ref.Liked)
                else -> {
                    val covers = t.albums.distinctBy { it.id }
                    val art = if (covers.size >= 4) Art.Four(covers.take(4).map { it.cover }) else Art.One(covers.firstOrNull()?.cover)
                    Collection(ref, Kind.Playlist, t.title, "Playlist • $me", me, art, t.color, covers.flatMap(::items))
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
        // Only artists alike the seed's (genres, time, your playlists, the server's similar artists), spread so the same
        // artist never comes within three songs (Mark, 2026-12-02: no Bruce Springsteen in a Kakkmaddafakka radio).
        Similar.want(artist)
        val keys = Recommend.radio(taste, artist, seedItem?.key, 50, seed = ref.code().hashCode().toLong())
        val items = keys.mapNotNull(::item).map(::here)
        val title = (seedItem?.track?.title ?: artist) + " Radio"
        val covers = items.map { it.album }.distinctBy { it.id }
        val art = if (covers.size >= 4) Art.Four(covers.take(4).map { it.cover }) else Art.One(covers.firstOrNull()?.cover)
        return Collection(ref, Kind.Playlist, title, "Playlist • $me", me, art, covers.firstOrNull()?.tint ?: 0xFF535353, items)
    }

    fun songs(n: Int) = if (n == 1) "1 song" else "$n songs"

    /** Your liked songs by one artist: on their albums, or with them among the song's artists. */
    fun likedBy(artist: String): List<Item> = liked.filter { it.album.artist == artist || it.track.artist.split(";").any { a -> a.trim() == artist } }

    private fun gone(ref: Ref) = Collection(ref, Kind.Playlist, "Not available", "", "", Art.Blank, 0xFF535353, emptyList())
}
