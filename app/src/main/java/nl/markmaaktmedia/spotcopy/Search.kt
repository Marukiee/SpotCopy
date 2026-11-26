package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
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
    LaunchedEffect(artists, albums) { withContext(Dispatchers.Default) { Index.of(artists, albums) } }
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
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth().height(48.dp)
                    .clip(RoundedCornerShape(6.dp)).background(Color.White).press(0.98f, onFind).padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(G.SearchField, 21.3.dp, Color(0xFF121212))
                Spacer(Modifier.width(12.dp))
                Txt("What do you want to listen to?", 15.5f, color = Color(0xFF535353), weight = Bold)
            }
        }
        item { Txt("Start browsing", 16f, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 12.dp), weight = Bold) }
        item { TileGrid(Lib.startTiles, 64.dp, small = true, open) }
        if (Lib.genres.isNotEmpty()) {
            item { Txt("Browse all", 16f, Modifier.padding(start = 16.dp, top = 24.dp, bottom = 12.dp), weight = Bold) }
            item { TileGrid(Lib.genres, 100.dp, small = false, open) }
        }
    }
}

@Composable
private fun TileGrid(tiles: List<TilePick>, height: Dp, small: Boolean, open: (Ref) -> Unit) {
    // Two tiles a row, three with the phone on its side (as Spotify).
    val n = if (LocalWide.current) 3 else 2
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        tiles.chunked(n).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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

/** One result: an artist, an album or a song. */
private sealed interface Hit {
    data class Artist(val name: String) : Hit
    data class Record(val album: Album) : Hit
    data class Song(val item: Item) : Hit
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

/** One thing search can find, with its name and who it's by folded once. Kind: 0 artist, 1 album, 2 song. */
private class Entry(val hit: Hit, name: String, by: String, val kind: Int, val plays: Int) {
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
private class Index(val artists: List<String>, val albums: List<Album>) {
    val entries: List<Entry> = buildList {
        artists.forEachIndexed { i, a -> add(Entry(Hit.Artist(a), a, "", 0, artists.size - i)) }
        albums.forEach { add(Entry(Hit.Record(it), it.title, it.artist, 1, 0)) }
        albums.forEach { al -> Lib.items(al).forEach { add(Entry(Hit.Song(it), it.track.title, it.track.artist, 2, 0)) } }
    }

    fun find(query: String, plays: Map<String, Int>): List<Hit> {
        val q = fold(query).trim().replace(spaces, " ")
        if (q.isEmpty()) return emptyList()
        val sq = squash(q)
        val words = q.split(' ')
        val found = ArrayList<Pair<Entry, Int>>()
        for (e in entries) {
            val s = e.score(q, sq, words)
            if (s > 0) found += e to s
        }
        // Best match first; on a tie artists, then albums, then songs, and what you play most first.
        return found.sortedWith(
            compareByDescending<Pair<Entry, Int>> { it.second }.thenBy { it.first.kind }
                .thenByDescending { (e) -> if (e.kind == 2) plays[(e.hit as Hit.Song).item.key] ?: 0 else e.plays },
        ).map { it.first.hit }.distinctBy { it.code() }.take(50)
    }

    companion object {
        private val spaces = Regex("\\s+")
        @Volatile private var last: Index? = null
        /** The index for this library, the last one again when the library hasn't changed. */
        fun of(artists: List<String>, albums: List<Album>): Index =
            last?.takeIf { it.artists === artists && it.albums === albums } ?: Index(artists, albums).also { last = it }
        fun cached(artists: List<String>, albums: List<Album>): Index? = last?.takeIf { it.artists === artists && it.albums === albums }
    }
}

private fun Hit.code() = when (this) {
    is Hit.Artist -> "artist:$name"
    is Hit.Record -> "album:${album.id}"
    is Hit.Song -> "song:${item.key}"
}

private fun hit(code: String): Hit? {
    val (kind, arg) = code.substringBefore(":") to code.substringAfter(":")
    return when (kind) {
        "artist" -> Hit.Artist(arg).takeIf { Lib.albumsBy(arg).isNotEmpty() }
        "album" -> Lib.album(arg)?.let(Hit::Record)
        "song" -> Lib.item(arg)?.let(Hit::Song)
        else -> null
    }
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
    val index by produceState(Index.cached(artists, albums), artists, albums) {
        if (value?.albums !== albums || value?.artists !== artists) value = withContext(Dispatchers.Default) { Index.of(artists, albums) }
    }
    var shown by remember { mutableStateOf("" to emptyList<Hit>()) }
    LaunchedEffect(query, index) {
        val ix = index ?: return@LaunchedEffect
        if (query.isBlank()) { shown = query to emptyList(); return@LaunchedEffect }
        if (shown.first.isNotBlank()) delay(60)
        val plays = Store.songPlays.toMap()
        shown = query to withContext(Dispatchers.Default) { ix.find(query, plays) }
    }
    val hits = shown.second
    val settled = shown.first == query
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(
            Modifier.background(Color(0xFF282828)).padding(top = top).fillMaxWidth().height(60.dp).padding(start = 6.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(44.dp).press(0.9f, onBack), contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
            Box(Modifier.weight(1f).padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) Txt("What do you want to listen to?", 16f, color = C.sub)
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
        LazyColumn(Modifier.fillMaxSize(), contentPadding = pad) {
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
            } else if (hits.isEmpty()) {
                if (settled && index != null) item {
                    Column(Modifier.fillMaxWidth().padding(top = 80.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Txt("Couldn't find \"${query.trim()}\"", 18f, weight = Bold, lines = 2)
                        Spacer(Modifier.height(8.dp))
                        Txt("Check the spelling, or try fewer words.", 14f, color = C.sub)
                    }
                }
            } else items(hits, key = { it.code() }) { h -> HitRow(h, open, focusManager::clearFocus) }
        }
    }
}

@Composable
private fun HitRow(h: Hit, open: (Ref) -> Unit, done: () -> Unit, onRemove: (() -> Unit)? = null) {
    val (art, title, sub) = when (h) {
        is Hit.Artist -> Triple(Art.Round(Lib.cover(h.name)), h.name, "Artist")
        is Hit.Record -> Triple(Art.One(h.album.cover), h.album.title, "Album • ${h.album.artist}")
        is Hit.Song -> Triple(Art.One(h.item.album.cover), h.item.track.title, "Song • ${h.item.track.artistLine()}")
    }
    Row(
        Modifier.fillMaxWidth().press(0.98f) {
            done()
            Store.searched(h.code())
            when (h) {
                is Hit.Artist -> open(Ref.Artist(h.name))
                is Hit.Record -> open(Ref.AlbumOf(h.album.id))
                is Hit.Song -> Lib.open(Ref.AlbumOf(h.item.album.id)).let { c -> Now.play(c, c.items.indexOfFirst { it.key == h.item.key }.coerceAtLeast(0)) }
            }
        }.padding(horizontal = 16.dp, vertical = 7.dp),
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
    }
}
