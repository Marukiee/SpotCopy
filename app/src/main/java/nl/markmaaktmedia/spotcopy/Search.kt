package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
fun SearchScreen(list: LazyListState, open: (Ref) -> Unit, onFind: () -> Unit, onProfile: () -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Make the search index already, so the first letter typed finds at once.
    val artists = Lib.artists
    val albums = Lib.albums
    val lists = Lib.searchLists
    LaunchedEffect(artists, albums, lists) { withContext(Dispatchers.Default) { Index.of(artists, albums, lists) } }
    ScrollsToTop(1, list)
    LazyColumn(state = list, contentPadding = PaddingValues(top = top + 4.dp, bottom = 190.dp)) {
        item {
            Row(Modifier.padding(horizontal = 16.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.label("Settings").press(0.92f, onProfile)) { Avatar() }
                Spacer(Modifier.width(12.dp))
                Txt("Search", 24f, Modifier.weight(1f), weight = Bold)
            }
        }
        item {
            Row(
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 16.dp).fillMaxWidth().height(48.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.White).press(0.98f, onFind).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(G.SearchField, 21.3.dp, Color(0xFF121212))
                Spacer(Modifier.width(12.dp))
                Txt("What do you want to listen to?", 15.5f, color = Color(0xFF535353), weight = Bold)
            }
        }
        // As measured on Spotify: no header over the first tiles, 16 dp under the field, 68 dp high and 16 dp apart; the
        // header over the big tiles as Home's (64 dp from tile to tile).
        item { TileGrid(Lib.startTiles, 68.dp, small = true, open) }
        if (Lib.genres.isNotEmpty()) {
            item { Txt("Browse all", 20f, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 23.5.dp), weight = Bold) }
            item { TileGrid(Lib.genres, 100.dp, small = false, open) }
        }
    }
}

@Composable
private fun TileGrid(tiles: List<TilePick>, height: Dp, small: Boolean, open: (Ref) -> Unit) {
    // Two tiles a row, three with the phone on its side (as Spotify).
    val n = if (LocalWide.current) 3 else 2
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        tiles.chunked(n).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                pair.forEach { t ->
                    Box(Modifier.weight(1f).height(height).clip(RoundedCornerShape(6.dp)).background(Color(t.color)).press(0.96f) { open(Ref.Tile(t.title)) }) {
                        Txt(t.title, if (small) 15f else 16.5f, Modifier.padding(12.dp).fillMaxWidth(if (small) 0.62f else 0.7f), weight = Bold, lines = 2)
                        val size = if (small) 44.dp else 72.dp
                        val art: Art = if (t.title == "Liked Songs") Art.Liked else Art.One(t.albums.firstOrNull()?.cover)
                        ArtView(
                            art, size, 3.dp,
                            Modifier.align(Alignment.BottomEnd).offset(x = size * 0.16f, y = size * (if (small) 0.18f else 0.06f)).rotate(25f),
                        )
                    }
                }
                repeat(n - pair.size) { androidx.compose.foundation.layout.Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

/** One result: an artist, an album, a song or a playlist. */
private sealed interface Hit {
    data class Artist(val name: String) : Hit
    data class Record(val album: Album) : Hit
    data class Song(val item: Item) : Hit
    data class Playlist(val ref: Ref.Playlist, val name: String, val owner: String) : Hit
}

/** The songs of the last results a song was played from, for that queue's page and "Playing from search". */
object Searched {
    private var query = ""
    private var list: List<Item> = emptyList()

    fun keep(q: String, songs: List<Item>) { query = q; list = songs }
    fun songs(q: String): List<Item> = if (q == query) list else emptyList()
}

/** Spotify puts the keyboard away as soon as you scroll the results. */
@Composable
fun KeyboardAwayOnScroll(list: LazyListState) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { if (it) { keyboard?.hide(); focus.clearFocus() } }
    }
}

/** Letters without their marks and in lower case, so "hakan" finds Håkan and "trädgården" finds tradgarden. */
fun fold(s: String): String {
    if (s.all { it.code < 128 }) return s.lowercase()
    return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(marks, "")
        .replace("ø", "o").replace("Ø", "o").replace("æ", "ae").replace("Æ", "ae").replace("ß", "ss").replace("ł", "l").replace("đ", "d").lowercase()
}
private val marks = Regex("\\p{Mn}+")

/** Only the letters and digits, so "acdc" finds AC/DC and "guns n roses" finds Guns N' Roses. */
private fun squash(s: String) = s.filter { it.isLetterOrDigit() }

/** Whether [q] starts a word here, as "story" does in "(What's the Story)". */
private fun String.wordStart(q: String): Boolean {
    var i = indexOf(q)
    while (i >= 0) {
        if (i == 0 || !this[i - 1].isLetterOrDigit()) return true
        i = indexOf(q, i + 1)
    }
    return false
}

/** One thing search can find, with its name and who it's by folded once. Kind: 0 artist, 1 album, 2 song, 3 playlist. */
private class Entry(val hit: Hit, name: String, by: String, val kind: Int, val plays: Int) {
    /** On an equal match: artists, then albums, then playlists, then songs. */
    val rank = when (kind) { 3 -> 2; 2 -> 3; else -> kind }
    val name = fold(name); val by = fold(by)
    val nameSq = squash(this.name); val bySq = squash(this.by)

    /** How well it matches: the whole name first, then the name's start, a word in it, anywhere; then who it's by. */
    fun score(q: String, sq: String, words: List<String>): Int = when {
        name == q -> 100
        name.startsWith(q) -> 80
        name.wordStart(q) -> 60
        name.contains(q) -> 40
        sq.length > 1 && nameSq.contains(sq) -> 35
        words.size > 1 && words.all { name.contains(it) || by.contains(it) } -> 30
        by.wordStart(q) -> 20
        by.contains(q) || (sq.length > 1 && bySq.contains(sq)) -> 10
        else -> 0
    }
}

/**
 * Everything search looks through, made once per library on a background thread (not at every letter), so typing stays
 * smooth with many thousands of songs. Only what Your Library shows: a server song you also have here is found once.
 */
private class Index(val artists: List<String>, val albums: List<Album>, val lists: List<Triple<Ref, String, String>>) {
    val entries: List<Entry> = buildList {
        artists.forEachIndexed { i, a -> add(Entry(Hit.Artist(a), a, "", 0, artists.size - i)) }
        albums.forEach { add(Entry(Hit.Record(it), it.title, it.artist, 1, 0)) }
        albums.forEach { al -> Lib.items(al).forEach { add(Entry(Hit.Song(it), it.track.title, it.track.artist, 2, 0)) } }
        // Your own playlists and the server's, as Spotify finds them ("Playlist • Marukie"); the hidden mixes are left out.
        lists.forEach { (ref, name, owner) -> if (ref is Ref.Playlist) add(Entry(Hit.Playlist(ref, name, owner), name, owner, 3, 0)) }
    }

    /** The best 50 for [query]; with [kind] (one of Entry's kinds, from a chip) only that kind. */
    fun find(query: String, plays: Map<String, Int>, kind: Int? = null): List<Hit> {
        val q = fold(query).trim().replace(spaces, " ")
        if (q.isEmpty()) return emptyList()
        val sq = squash(q)
        val words = q.split(' ')
        val found = ArrayList<Pair<Entry, Int>>()
        for (e in entries) {
            if (kind != null && e.kind != kind) continue
            val s = e.score(q, sq, words)
            if (s > 0) found += e to s
        }
        // Best match first; on a tie artists, then albums, playlists and songs, and what you play most first.
        return found.sortedWith(
            compareByDescending<Pair<Entry, Int>> { it.second }.thenBy { it.first.rank }
                .thenByDescending { (e) -> if (e.kind == 2) plays[(e.hit as Hit.Song).item.key] ?: 0 else e.plays },
        ).map { it.first.hit }.distinctBy { it.code() }.take(50)
    }

    /** Which kinds [query] finds anything of, over everything (not only the best 50). */
    fun kinds(query: String): Set<Int> {
        val q = fold(query).trim().replace(spaces, " ")
        if (q.isEmpty()) return emptySet()
        val sq = squash(q)
        val words = q.split(' ')
        val out = HashSet<Int>()
        for (e in entries) if (e.kind !in out && e.score(q, sq, words) > 0) { out += e.kind; if (out.size == 4) break }
        return out
    }

    companion object {
        private val spaces = Regex("\\s+")
        @Volatile private var last: Index? = null
        /** The index for this library, the last one again when the library hasn't changed. */
        fun of(artists: List<String>, albums: List<Album>, lists: List<Triple<Ref, String, String>>): Index =
            cached(artists, albums, lists) ?: Index(artists, albums, lists).also { last = it }
        fun cached(artists: List<String>, albums: List<Album>, lists: List<Triple<Ref, String, String>>): Index? =
            last?.takeIf { it.artists === artists && it.albums === albums && it.lists === lists }
    }
}

/** The chips over the results, in the Mac's order, with the kind of [Entry] each one shows. */
private val CHIPS = listOf("Songs" to 2, "Albums" to 1, "Artists" to 0, "Playlists" to 3)

private fun Hit.code() = when (this) {
    is Hit.Artist -> "artist:$name"
    is Hit.Record -> "album:${album.id}"
    is Hit.Song -> "song:${item.key}"
    is Hit.Playlist -> "playlist:${ref.id}"
}

private fun hit(code: String): Hit? {
    val (kind, arg) = code.substringBefore(":") to code.substringAfter(":")
    return when (kind) {
        "artist" -> Hit.Artist(arg).takeIf { Lib.albumsBy(arg).isNotEmpty() }
        "album" -> Lib.album(arg)?.let(Hit::Record)
        "song" -> Lib.item(arg)?.let(Hit::Song)
        "playlist" -> Lib.searchLists.firstOrNull { (it.first as? Ref.Playlist)?.id == arg }?.let { (r, name, owner) -> Hit.Playlist(r as Ref.Playlist, name, owner) }
        else -> null
    }
}

/** What holding a result opens: the song's menu, or the menu of the album, artist or playlist. */
private fun Hit.menu(): Menu = when (this) {
    is Hit.Artist -> Menu(list = Lib.open(Ref.Artist(name)))
    is Hit.Record -> Menu(list = Lib.open(Ref.AlbumOf(album.id)))
    is Hit.Song -> Menu(item = item)
    is Hit.Playlist -> Menu(list = Lib.open(ref))
}

/** Searching itself: a field with the keyboard up, the last searches while it is empty, and results as you type. */
@Composable
fun FindScreen(query: String, onQuery: (String) -> Unit, onBack: () -> Unit, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    val recent = Store.searches.mapNotNull(::hit)
    // The index is made off the main thread; results are worked out there too, a moment after the last letter, and the
    // ones shown stay until the new ones are ready, so the list never flashes empty while you type.
    val artists = Lib.artists
    val albums = Lib.albums
    val lists = Lib.searchLists
    val index by produceState(Index.cached(artists, albums, lists), artists, albums, lists) {
        if (value?.albums !== albums || value?.artists !== artists || value?.lists !== lists) value = withContext(Dispatchers.Default) { Index.of(artists, albums, lists) }
    }
    var shown by remember { mutableStateOf("" to emptyList<Hit>()) }
    // Spotify's chips over the results: one kind at a time, tapped again (or the cross) for everything again.
    var filter by rememberSaveable { mutableStateOf(-1) }
    // Which kinds the words find at all: a kind with nothing found has no chip (as the Mac).
    var kinds by remember { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(query, index, filter, Jam.guest) {
        // In someone's Jam: their music, asked over the Jam's line; a song tapped goes into the Jam.
        if (Jam.guest) {
            if (query.isBlank()) { shown = query to emptyList(); return@LaunchedEffect }
            delay(250)
            val songs = Jam.search(query.trim()) ?: return@LaunchedEffect
            kinds = emptySet()
            shown = query to songs.map { Hit.Song(Jam.itemOf(it)) }
            return@LaunchedEffect
        }
        val ix = index ?: return@LaunchedEffect
        if (query.isBlank()) { shown = query to emptyList(); filter = -1; return@LaunchedEffect }
        if (shown.first.isNotBlank()) delay(60)
        val plays = Store.songPlays.toMap()
        val (found, hits) = withContext(Dispatchers.Default) {
            ix.kinds(query) to ix.find(query, plays, CHIPS.getOrNull(filter)?.second)
        }
        kinds = CHIPS.indices.filter { i -> CHIPS[i].second in found || i == filter }.toSet()
        shown = query to hits
    }
    val hits = shown.second
    val settled = shown.first == query
    // Spotify is asked once the typing has stopped for half a second (on, logged in and online), as on the Mac.
    LaunchedEffect(query) {
        if (query.isBlank() || !Spotify.active || Jam.guest) return@LaunchedEffect
        delay(500)
        Spotify.search(query)
    }
    // What Spotify has that the library hasn't, under your own results: songs, so not under another chip, and not in
    // someone's Jam (the host can't play a Spotify song of yours).
    val withSpotify = Spotify.active && !Jam.guest && (filter < 0 || CHIPS.getOrNull(filter)?.first == "Songs")
    val spotify = if (query.isBlank() || !withSpotify) emptyList() else Spotify.results(query).map(Hit::Song)
    val waitingForSpotify = withSpotify && Spotify.asking(query)
    // A song from the results plays as on Spotify: "Playing from search", with the songs found as the queue (Spotify's last).
    val playFound: (Item) -> Unit = { item ->
        val term = shown.first.trim().ifEmpty { query.trim() }
        val songs = (shown.second.filterIsInstance<Hit.Song>() + spotify).map { it.item }
        Searched.keep(term, songs)
        Now.play(Lib.open(Ref.Search(term)), songs.indexOfFirst { it.key == item.key }.coerceAtLeast(0))
    }
    val results = rememberLazyListState()
    KeyboardAwayOnScroll(results)
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(
            Modifier.background(Color(0xFF282828)).padding(top = top).fillMaxWidth().height(60.dp).padding(start = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp).press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
            Box(Modifier.weight(1f).padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Txt(if (Jam.guest) "Add to ${Jam.title(Jam.host.orEmpty())}" else "What do you want to listen to?", 16f, color = C.sub)
                BasicTextField(
                    query, onQuery,
                    Modifier.fillMaxWidth().focusRequester(focus),
                    singleLine = true,
                    textStyle = TextStyle(color = C.text, fontSize = 16.sp, fontFamily = Sans, textGeometricTransform = narrow),
                    cursorBrush = SolidColor(C.green),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                )
            }
            if (query.isNotEmpty()) Box(Modifier.size(44.dp).press(0.9f) { onQuery("") }, contentAlignment = Alignment.Center) { Icon(G.Close, 15.dp) }
        }
        if (query.isNotBlank() && kinds.isNotEmpty()) {
            val chipScroll = rememberScrollState()
            ChipRow(
                if (filter < 0) CHIPS.indices.filter { it in kinds } else listOf(-1) + listOfNotNull(filter.takeIf { it in kinds }),
                Modifier.horizontalScroll(chipScroll).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).height(32.dp),
                scroll = chipScroll,
            ) { i ->
                if (i < 0) ClearChip { filter = -1 }
                else Chip(CHIPS[i].first, selected = filter == i) { filter = if (filter == i) -1 else i }
            }
            LaunchedEffect(filter) { results.scrollToItem(0) }
        }
        // The keyboard's height is read while laying out, not composing, so its slide doesn't redo the whole screen.
        val ime = WindowInsets.ime.asPaddingValues()
        val pad = remember(ime) {
            object : PaddingValues {
                override fun calculateTopPadding() = 8.dp
                override fun calculateBottomPadding() = 190.dp + ime.calculateBottomPadding()
                override fun calculateLeftPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = 0.dp
                override fun calculateRightPadding(layoutDirection: androidx.compose.ui.unit.LayoutDirection) = 0.dp
            }
        }
        LazyColumn(Modifier.fillMaxSize(), state = results, contentPadding = pad) {
            if (query.isBlank()) {
                if (recent.isNotEmpty()) {
                    // As on Spotify: what you opened from a search, newest first, each with a cross, and a way to clear them all.
                    item { Txt("Recent searches", 16f, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 6.dp), weight = Bold) }
                    items(recent, key = { it.code() }) { h -> HitRow(h, open, focusManager::clearFocus, onRemove = { Store.forgetSearch(h.code()) }) }
                    item {
                        Box(Modifier.fillMaxWidth().padding(top = 20.dp), contentAlignment = Alignment.Center) {
                            OutlinePill("Clear recent searches", onClick = { Store.clearSearches() })
                        }
                    }
                } else item {
                    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Txt("Play what you love", 18f, weight = Bold)
                        Spacer(Modifier.height(8.dp))
                        Txt("Search for artists, albums and songs.", 14f, color = C.sub)
                    }
                }
            } else if (hits.isEmpty() && spotify.isEmpty()) {
                if (settled && index != null && !waitingForSpotify) item {
                    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Txt("Couldn't find \"${query.trim()}\"", 18f, weight = Bold, lines = 2)
                        Spacer(Modifier.height(8.dp))
                        Txt("Check the spelling, or try fewer words.", 14f, color = C.sub)
                    }
                }
            } else {
                items(hits, key = { it.code() }) { h ->
                    // A Jam's covers come a moment after its songs.
                    val shownHit = if (h is Hit.Song) Jam.jamId(h.item)?.let { id -> Hit.Song(h.item.copy(album = h.item.album.copy(cover = Jam.covers[id]))) } ?: h else h
                    HitRow(shownHit, open, focusManager::clearFocus, onSong = playFound)
                }
                if (spotify.isNotEmpty()) {
                    item(key = "spotify") { SpotifyHeader(Modifier.padding(top = if (hits.isEmpty()) 8.dp else 20.dp)) }
                    items(spotify, key = { "spotify-" + it.code() }) { h -> HitRow(h, open, focusManager::clearFocus, onSong = playFound) }
                }
            }
        }
    }
}

/** Over Spotify's songs in the results: a title as the other titles here, with the beta tag, as on the Mac. */
@Composable
private fun SpotifyHeader(modifier: Modifier = Modifier) {
    Row(modifier.padding(start = 16.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Txt("From Spotify", 16f, weight = Bold)
        Spacer(Modifier.width(8.dp))
        BetaTag()
    }
}

/** The small grey tag that says Spotify in SpotCopy is still a beta. */
@Composable
fun BetaTag() {
    Box(Modifier.height(16.dp).clip(RoundedCornerShape(4.dp)).background(Color.White.copy(alpha = 0.1f)).padding(horizontal = 5.dp), contentAlignment = Alignment.Center) {
        Txt("Beta", 11f, color = C.sub, weight = Bold)
    }
}

@Composable
private fun HitRow(h: Hit, open: (Ref) -> Unit, done: () -> Unit, onRemove: (() -> Unit)? = null, onSong: ((Item) -> Unit)? = null) {
    val (art, title, sub) = when (h) {
        is Hit.Artist -> Triple(Art.Round(Lib.cover(h.name)), h.name, "Artist")
        is Hit.Record -> Triple(Art.One(h.album.cover), h.album.title, "Album • ${h.album.artist}")
        is Hit.Song -> Triple(Art.One(h.item.album.cover), h.item.track.title, "Song • ${h.item.track.artistLine()}")
        is Hit.Playlist -> Triple(Lib.open(h.ref).art, h.name, "Playlist • ${h.owner}")
    }
    // Songs in the results get Spotify's three dots; recent searches keep their cross instead.
    val dots = h is Hit.Song && onRemove == null
    // A song swipes right into the queue, as in every other list (Mark).
    if (h is Hit.Song) Swipe(back = C.bg, right = queueSwipe(h.item)) { HitRowBody(h, art, title, sub, dots, open, done, onRemove, onSong) }
    else HitRowBody(h, art, title, sub, dots, open, done, onRemove, onSong)
}

@Composable
private fun HitRowBody(h: Hit, art: Art, title: String, sub: String, dots: Boolean, open: (Ref) -> Unit, done: () -> Unit, onRemove: (() -> Unit)?, onSong: ((Item) -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().hold(0.98f, onLong = { done(); Menus.open = h.menu() }) {
            done()
            Store.searched(h.code())
            when (h) {
                is Hit.Artist -> open(Ref.Artist(h.name))
                is Hit.Record -> open(Ref.AlbumOf(h.album.id))
                is Hit.Song -> if (onSong != null) onSong(h.item)
                    else Lib.open(Ref.AlbumOf(h.item.album.id)).let { c -> Now.play(c, c.items.indexOfFirst { it.key == h.item.key }.coerceAtLeast(0)) }
                is Hit.Playlist -> open(h.ref)
            }
        }.padding(start = 16.dp, end = if (dots) 9.4.dp else 16.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtView(art, 52.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            val playing = h is Hit.Song && Now.item?.key == h.item.key
            Txt(title, 16f, color = if (playing) C.green else C.text)
            Spacer(Modifier.height(3.dp))
            Txt(sub, 13.5f, color = C.sub)
        }
        if (onRemove != null) Box(Modifier.size(44.dp).label("Remove $title from recent searches").press(0.9f, onRemove), contentAlignment = Alignment.Center) {
            Icon(G.Close, 13.dp, C.sub)
        }
        if (dots) Box(Modifier.size(48.dp).label("More for $title").press(0.9f) { done(); Menus.open = h.menu() }, contentAlignment = Alignment.Center) {
            Icon(G.MoreVert, 17.5.dp, C.sub)
        }
    }
}
