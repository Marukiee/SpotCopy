package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val KINDS = listOf("Playlists", "Albums", "Artists", "On this phone")

/**
 * Search Your Library: Spotify's magnifier in Your Library turns the title into a field that filters the library in
 * place; you stay in the tab. Back (or the arrow) closes it again.
 */
object LibSearch {
    var on by mutableStateOf(false)
        private set
    var query by mutableStateOf("")
    /** Set when it opens, so the field takes the keyboard once and not again each time the tab comes back. */
    internal var fresh = false

    fun open() { on = true; fresh = true; query = "" }
    fun close() { on = false; query = "" }
}

@Composable
fun LibraryScreen(list: LazyListState, open: (Ref) -> Unit, onCreate: () -> Unit, onProfile: () -> Unit, start: Starts) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var filter by remember { mutableIntStateOf(-1) }
    var grid by remember { mutableStateOf(false) }
    // Filtered and sorted from the library's kept shelf; only the rows on screen build their page.
    val all = Lib.shelf
    val sort = Store.sort
    val query = if (LibSearch.on) fold(LibSearch.query).trim() else ""
    val shelf = remember(all, filter, sort, query) {
        val kept = all.filter { p ->
            when (filter) {
                0 -> p.kind == Kind.Playlist
                1 -> p.kind == Kind.Album
                2 -> p.kind == Kind.Artist
                3 -> p.local
                else -> true
            }
        }.filter { p -> query.isEmpty() || p.matches(query) }
        val (pinned, rest) = kept.partition { it.pinned }
        pinned + when (sort) {
            1 -> rest.sortedByDescending { it.added }
            2 -> rest.sortedBy { it.title.lowercase() }
            3 -> rest.sortedBy { it.owner.lowercase() }
            else -> rest
        }
    }
    Column {
        if (LibSearch.on) LibSearchBar(top)
        else Row(Modifier.padding(top = top, start = 16.dp, end = 4.dp).height(48.8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.label("Settings").press(0.92f, onProfile)) { Avatar() }
            Spacer(Modifier.width(16.dp))
            Txt("Your Library", 24f, Modifier.weight(1f), weight = Bold)
            Box(Modifier.size(48.dp).label("Search Your Library").press(0.9f) { LibSearch.open() }, contentAlignment = Alignment.Center) { Icon(G.Search, 21.3.dp) }
            Box(Modifier.size(48.dp).label("Create playlist").press(0.9f, onCreate), contentAlignment = Alignment.Center) { Icon(G.Plus, 22.1.dp) }
        }
        Row(
            Modifier.padding(start = 10.dp, end = 10.dp, top = 12.3.dp).height(32.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Fold(filter >= 0) { ClearChip { filter = -1 } }
            KINDS.forEachIndexed { i, label ->
                Fold(filter < 0 || filter == i) { Chip(label, selected = filter == i) { filter = if (filter == i) -1 else i } }
            }
        }
        if (Lib.empty) { Empty(start); return@Column }
        // As Spotify's: 10 dp more under the chips, where the list ends; once it scrolls, a line with a soft edge there.
        Spacer(Modifier.height(10.dp))
        // The sort row is the list's first row, so it scrolls away with the list while the title and chips stay (Spotify).
        val sortRow: @Composable () -> Unit = { SortRow(sort, grid) { grid = !grid } }
        val nothing = query.isNotEmpty() && shelf.isEmpty()
        val gridState = rememberLazyListState()
        val scrolled by remember { androidx.compose.runtime.derivedStateOf { (if (grid) gridState else list).let { it.firstVisibleItemIndex > 0 || it.firstVisibleItemScrollOffset > 0 } } }
        val edge by androidx.compose.animation.core.animateFloatAsState(if (scrolled) 1f else 0f, androidx.compose.animation.core.tween(160), label = "edge")
        Box(Modifier.fillMaxSize()) {
        AnimatedContent(grid, transitionSpec = { fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut) }, label = "shelf") { g ->
            if (g) {
                val state = gridState
                ScrollsToTop(2, state)
                KeyboardAwayOnScroll(state)
                LazyColumn(state = state, contentPadding = PaddingValues(bottom = 190.dp)) {
                    item(key = "sort") { sortRow() }
                    if (nothing) item(key = "none") { NoMatch(LibSearch.query) }
                    items(shelf.chunked(3), key = { row -> row.first().ref.code() }) { row ->
                        Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                            row.forEach { pick -> val c = Lib.open(pick.ref); GridTile(c, pick.pinned, Modifier.weight(1f)) { open(c.ref) } }
                            repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                        }
                    }
                }
            } else {
                ScrollsToTop(2, list)
                KeyboardAwayOnScroll(list)
                LazyColumn(state = list, contentPadding = PaddingValues(bottom = 190.dp)) {
                    item(key = "sort") { sortRow() }
                    if (nothing) item(key = "none") { NoMatch(LibSearch.query) }
                    items(shelf, key = { it.ref.code() }) { pick ->
                        val c = Lib.open(pick.ref)
                        LibraryRow(c, pick.pinned) { open(c.ref) }
                    }
                }
            }
        }
            if (edge > 0f) Column(Modifier.fillMaxWidth().graphicsLayer { alpha = edge }) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(Color.Black))
                Box(Modifier.fillMaxWidth().height(6.dp).background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))))
            }
        }
    }
}

/** Whether a list can be pinned in Your Library: everything that shows there (not genres or search). */
fun canPin(c: Collection) = c.ref !is Ref.Tile && c.ref !is Ref.Search

/** The menu line for pinning, in Spotify's words: "Pin playlist", "Unpin album", "Pin artist". */
fun pinLabel(c: Collection): String {
    val what = when (c.kind) { Kind.Album -> "album"; Kind.Artist -> "artist"; Kind.Playlist -> "playlist" }
    return (if (Store.pinned(c.ref)) "Unpin " else "Pin ") + what
}

/** Pin or unpin from the menu; past four pins it says so, as Spotify only takes four. */
fun togglePin(c: Collection) {
    if (!Store.pin(c.ref, !Store.pinned(c.ref))) Toast.show("You can pin up to 4 items")
}

/** Whether a shelf row's name or who made it holds what was typed (folded, so "hakan" finds Håkan). */
private fun ShelfPick.matches(q: String): Boolean {
    // Mixes and radios are kept by their code; their name comes from their page.
    val name = if (title == ref.code() || title.isEmpty()) Lib.open(ref).title else title
    return fold(name).contains(q) || fold(owner).contains(q)
}

/**
 * "Recents" with the sort arrows, and the grid or list switch at the right. Spotify has 6 dp less under it than the
 * row's 44 dp touch height gave (measured: the middle of "Recents" 23.6 dp above the first cover), so the first row
 * sits that much higher.
 */
@Composable
private fun SortRow(sort: Int, grid: Boolean, onGrid: () -> Unit) {
    // 32 dp of room under 21.5 dp: the 44 dp row stands out 6 dp above and below it, its middle where it always was.
    // 10 dp of the room above is now under the chips (the list starts there), so the row sits where it always did.
    Box(Modifier.fillMaxWidth().padding(top = 11.5.dp).height(32.dp)) {
        Row(Modifier.fillMaxWidth().requiredHeight(44.dp).padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.height(44.dp).label("Sort by").press(0.95f) { Ask.open = Ask.Kind.Sort }.padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(G.Sort, 16.dp)
                Spacer(Modifier.width(8.dp))
                Txt(SORTS[sort], 13.5f, weight = Bold)
            }
            Spacer(Modifier.weight(1f))
            // In the grid the switch shows the list icon, to go back to the list (Spotify).
            Box(Modifier.size(40.dp).label(if (grid) "Show as list" else "Show as grid").press(0.9f, onGrid), contentAlignment = Alignment.Center) {
                Icon(if (grid) G.ListView else G.Grid, 14.5.dp)
            }
        }
    }
}

/** Search Your Library's bar: back, the field with the keyboard up, and a cross to empty it. */
@Composable
private fun LibSearchBar(top: androidx.compose.ui.unit.Dp) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (LibSearch.fresh) { LibSearch.fresh = false; focus.requestFocus() } }
    Row(
        Modifier.background(Color(0xFF282828)).padding(top = top).fillMaxWidth().height(60.dp).padding(start = 6.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(44.dp).label("Back").press(0.9f) { LibSearch.close() }, contentAlignment = Alignment.Center) { Icon(G.Back, 19.4.dp) }
        Box(Modifier.weight(1f).padding(start = 6.dp), contentAlignment = Alignment.CenterStart) {
            val q = LibSearch.query
            if (q.isEmpty()) Txt("Search Your Library", 16f, color = C.sub)
            BasicTextField(
                q, { LibSearch.query = it },
                Modifier.fillMaxWidth().focusRequester(focus),
                singleLine = true,
                textStyle = TextStyle(color = C.text, fontSize = 16.sp, fontFamily = Sans, textGeometricTransform = narrow),
                cursorBrush = SolidColor(C.green),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            )
        }
        if (LibSearch.query.isNotEmpty()) Box(Modifier.size(44.dp).label("Clear").press(0.9f) { LibSearch.query = "" }, contentAlignment = Alignment.Center) { Icon(G.Close, 15.dp) }
    }
}

@Composable
private fun NoMatch(query: String) {
    Column(Modifier.fillMaxWidth().padding(top = 64.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt("Couldn't find \"${query.trim()}\"", 18f, weight = Bold, lines = 2)
        Spacer(Modifier.height(8.dp))
        Txt("Check the spelling, or try fewer words.", 14f, color = C.sub)
    }
}

@Composable
private fun LibraryRow(c: Collection, pinned: Boolean, onClick: () -> Unit) {
    val playing = Now.from == c.ref
    Row(
        Modifier.fillMaxWidth().hold(0.98f, onLong = { Menus.open = Menu(list = c) }, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtView(c.art, 64.dp, if (c.kind == Kind.Artist) 32.dp else 4.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Txt(c.title, 16f, color = if (playing) C.green else C.text)
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pinned) { Icon(G.Pin, 12.2.dp, C.green); Spacer(Modifier.width(4.dp)) }
                Txt(c.subtitle, 13.5f, color = C.sub)
            }
        }
        // Paused, Spotify only keeps the title green; the speaker shows while it plays.
        if (playing && Now.playing) Icon(G.Speaker, 15.dp, C.green)
    }
}

@Composable
private fun GridTile(c: Collection, pinned: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.hold(0.96f, onLong = { Menus.open = Menu(list = c) }, onClick = onClick), horizontalAlignment = if (c.kind == Kind.Artist) Alignment.CenterHorizontally else Alignment.Start) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            ArtView(c.art, maxWidth)
        }
        Spacer(Modifier.height(8.dp))
        Txt(c.title, 13f, color = if (Now.from == c.ref) C.green else C.text, align = if (c.kind == Kind.Artist) androidx.compose.ui.text.style.TextAlign.Center else null)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pinned) { Icon(G.Pin, 10.dp, C.green); Spacer(Modifier.width(4.dp)) }
            Txt(c.subtitle.substringBefore(" • "), 12f, color = C.sub)
        }
    }
}
