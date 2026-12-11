package nl.markmaaktmedia.spotcopy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.animation.core.snap
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Where something sits in the page's list: the item it is in (by key) and how far down that item. */
private class Spot(val key: String, val at: Dp)

/** Spotify's Liked Songs header on Android (measured on the Oppo): #233480 at the top, #121212 from 171 dp under the status bar. */
private val LikedTop = Color(0xFF233480)
private val LikedBar = Color(0xFF1C2A66)
/** Songs with chords: the same page as Liked Songs, in green. */
private val ChordsTop = Color(0xFF1B5E3C)
private val ChordsBar = Color(0xFF164A30)

/**
 * The page for an album, a playlist, a mix, Liked Songs or an artist, at Spotify's measures (dp under the status bar,
 * taken from screenshots at the same density). The cover shrinks and fades as the list goes up and the bar takes the
 * cover's colour; once the big title has gone under the bar, the bar's own title fades in, centred, rising a little.
 * The green play button goes up with the list and then stays on the bar's lower edge. Pull the list down for
 * "Find in playlist" and Sort.
 */
@Composable
fun CollectionScreen(c: Collection, onBack: () -> Unit, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val density = LocalDensity.current
    val back by rememberUpdatedState(onBack)
    CloseWhenGone(c.ref) { back() }

    val artist = c.kind == Kind.Artist
    // Out here, not in Popular's own row, so the order stays while the page is open even when Popular scrolls away.
    val world = if (artist) rememberTopSongs(c) else null
    // The artist page's tab (Songs or Albums), out here so it stays while the tabs scroll out of sight.
    var tab by remember(c.ref) { mutableStateOf(0) }
    // Spotify's Liked Songs has no cover: the title straight on the colour.
    val plain = c.ref == Ref.Liked || c.ref is Ref.LikedBy || c.ref == Ref.WithChords
    val chordsList = c.ref == Ref.WithChords
    val findable = c.kind == Kind.Playlist && c.items.isNotEmpty()
    val ownId = (c.ref as? Ref.Playlist)?.id?.takeIf { Lists.editable(it) }

    var query by remember(c.ref) { mutableStateOf("") }
    var finding by remember(c.ref) { mutableStateOf(false) }
    var genre by remember(c.ref) { mutableStateOf<String?>(null) }
    val sort = if (findable) ListSorts.of(c.ref) else ListSort.Custom
    val genres = remember(c.items, c.ref) { if (c.ref == Ref.Liked) genresIn(c.items) else emptyList() }
    val shown = remember(c.items, sort, query, genre, finding) { arrange(c, sort, if (finding) query else "", genre) }
    // What the page shows and plays: the songs in the order and filter chosen here.
    val view = if (shown === c.items) c else c.copy(items = shown)
    val playingHere = Now.from == c.ref
    val play = { if (playingHere) Now.toggle() else Now.play(view, 0) }
    val shuffle = { if (playingHere) Now.toggleShuffle() else Now.play(view, -1, shuffled = true) }

    val list = rememberLazyListState()
    // Pulled down at the top: how far "Find in playlist" has come out (px).
    var reveal by remember(c.ref) { mutableFloatStateOf(0f) }
    if (finding) {
        FindInList(c, view, top, query, { query = it }) { finding = false; query = "" }
        return
    }

    val barPx = with(density) { (top + 56.dp).toPx() }
    val title = when { artist -> Spot("artist-head", top + 306.dp); plain -> Spot("head", top + 80.8.dp); else -> Spot("head", 46.9.dp) }
    val playAt = when { artist -> Spot("artist-actions", 50.dp); plain -> Spot("head", top + 148.5.dp); else -> Spot("head", 155.6.dp) }
    val playEnd = when { artist -> 16.dp; plain -> 20.2.dp; else -> 14.2.dp }
    val headerPx = with(density) { (if (artist) 320.dp else 266.dp).toPx() }
    // How far the cover has gone: 0 at rest, 1 once it has passed under the bar.
    val gone by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / headerPx).coerceIn(0f, 1f) } }

    val findPx = with(density) { (if (plain) 44.dp else 82.dp).toPx() }
    val pull = remember(c.ref, findable, findPx) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y >= 0f || reveal <= 0f) return Offset.Zero
                val used = max(available.y, -reveal)
                reveal += used
                return Offset(0f, used)
            }
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (!findable || source != NestedScrollSource.UserInput || available.y <= 0f || reveal >= findPx) return Offset.Zero
                val used = min(available.y, findPx - reveal)
                reveal += used
                return Offset(0f, used)
            }
            override suspend fun onPreFling(available: Velocity): Velocity {
                if (reveal <= 0f || reveal >= findPx) return Velocity.Zero
                // Past half, or a flick down, and it stays out; else it goes back in.
                val to = if (available.y > 600f || (available.y > -600f && reveal > findPx / 2)) findPx else 0f
                animate(reveal, to, animationSpec = tween(200, easing = FastOutSlowInEasing)) { v, _ -> reveal = v }
                return available
            }
        }
    }

    /** Where [spot] is on the screen now (px), very far up once its item has scrolled away, NaN before the first layout. */
    fun y(spot: Spot): Float {
        val items = list.layoutInfo.visibleItemsInfo
        val hit = items.firstOrNull { it.key == spot.key }
        return when {
            hit != null -> hit.offset + reveal + with(density) { spot.at.toPx() }
            items.isEmpty() -> Float.NaN
            else -> -100_000f
        }
    }
    val fadePx = with(density) { (if (plain) 24.dp else 100.dp).toPx() }
    fun barShown(): Float { val t = y(title); return if (t.isNaN()) 0f else ((barPx + fadePx - t) / fadePx).coerceIn(0f, 1f) }
    val titleUnder by remember(c.ref, barPx) { derivedStateOf { val t = y(title); !t.isNaN() && t < barPx } }
    val solid by remember(c.ref, barPx) { derivedStateOf { barShown() > 0.5f } }
    // Once the play button reaches the bar it takes the top right corner; the dots give way (Spotify's bar has none there).
    val playOnBar by remember(c.ref, barPx) { derivedStateOf { val p = y(playAt); !p.isNaN() && p < barPx + with(density) { 48.dp.toPx() } } }
    val dotsIn by animateFloatAsState(if (playOnBar && c.items.isNotEmpty()) 0f else 1f, tween(160), label = "dots")
    // The bar's title: fades in and rises 6 dp in 220 ms when the big title has gone under the bar, and back out.
    val titleIn = remember(c.ref) { Animatable(0f) }
    LaunchedEffect(titleUnder, titleIn) { titleIn.animateTo(if (titleUnder) 1f else 0f, tween(if (titleUnder) 220 else 160, easing = FastOutSlowInEasing)) }
    val headColor = if (chordsList) ChordsTop else if (plain) LikedTop else tintColor(c.tint, 0.46f)

    Box(Modifier.fillMaxSize().background(C.bg)) {
        // Pulled down: the header's colour above it, so the page doesn't show black there.
        if (reveal > 0f) Box(Modifier.fillMaxWidth().height(top + 24.dp + with(density) { reveal.toDp() }).background(headColor))
        LazyColumn(
            Modifier.fillMaxSize().offset { IntOffset(0, reveal.roundToInt()) }.nestedScroll(pull),
            state = list, contentPadding = PaddingValues(bottom = 190.dp),
        ) {
            when {
                artist -> artistPage(c, top, { gone }, playingHere, shuffle, open, world, tab) { tab = it }
                plain -> {
                    item(key = "head") {
                        LikedHead(c, top, playingHere, shuffle, genres, genre, { genre = it }, if (c.ref == Ref.Liked) ({ Layer.page = Layer.Page.Add(c.ref) }) else null, headColor)
                    }
                    if (c.items.isEmpty()) item(key = "empty") { EmptyList(c) }
                    rows(view)
                }
                else -> {
                    item(key = "cover") {
                        Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to headColor, 1f to C.bg))) {
                            Box(
                                Modifier.fillMaxWidth().padding(top = top + 18.7.dp)
                                    .graphicsLayer { val s = 1f - gone * 0.25f; scaleX = s; scaleY = s; alpha = (1f - gone * 1.6f).coerceAtLeast(0f); translationY = gone * headerPx * 0.2f },
                                contentAlignment = Alignment.TopCenter,
                            ) { ArtView(c.art, 247.6.dp, 4.dp, Modifier.shadow(24.dp, RoundedCornerShape(4.dp))) }
                        }
                    }
                    item(key = "head") { CollectionHead(c, playingHere, shuffle, ownId, open) }
                    if (c.items.isEmpty()) item(key = "empty") { if (ownId != null) EmptyOwn(c.ref) else EmptyList(c) }
                    rows(view)
                    if (c.kind == Kind.Album && c.items.isNotEmpty()) item(key = "about") { AlbumFooter(c, open) }
                }
            }
        }
        // "Find in playlist" and Sort, coming out from under the bar as the page is pulled down.
        if (findable && reveal > 0f) FindRow(
            if (chordsList) "Find in songs with chords" else if (plain) "Find in Liked Songs" else "Find in playlist",
            Modifier.offset { IntOffset(0, (with(density) { (top + 52.dp).toPx() } - findPx + reveal).roundToInt()) }.graphicsLayer { alpha = (reveal / findPx).coerceIn(0f, 1f) },
            onFind = { finding = true; reveal = 0f },
            onSort = { Layer.sheet = Layer.Sheet.Sort(c.ref) },
        )
        // The bar at the top: the colour once the header has gone (it takes taps then, so they don't fall through).
        Box(
            Modifier.fillMaxWidth().height(top + 56.dp).graphicsLayer { alpha = barShown() }.background(if (chordsList) ChordsBar else if (plain) LikedBar else tintColor(c.tint, 0.3f))
                .then(if (solid) Modifier.tap() else Modifier),
        )
        Box(
            Modifier.fillMaxWidth().padding(top = top + 5.9.dp).height(40.dp)
                .graphicsLayer { alpha = titleIn.value; translationY = (1f - titleIn.value) * 6.dp.toPx() },
            contentAlignment = Alignment.Center,
        ) { Txt(c.title, 16f, Modifier.padding(horizontal = 64.dp), weight = Bold, align = TextAlign.Center) }
        // The play button: with the list, then on the bar's lower edge (Spotify keeps it there, so play is always at hand).
        if (view.items.isNotEmpty()) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(end = playEnd).graphicsLayer {
                    val p = y(playAt)
                    alpha = if (p.isNaN()) 0f else 1f
                    translationY = if (p.isNaN()) -10_000f else max(p, barPx) - 24.dp.toPx()
                },
            ) { GreenPlay(48.dp, playing = playingHere && Now.playing, onClick = play) }
        }
        // Back and more on dark rounds, 40 dp, centred 25.9 dp under the status bar, as on Spotify. Liked Songs has no dots.
        RoundButton(G.Back, 19.4.dp, "Back", Modifier.padding(top = top + 5.9.dp, start = 15.8.dp)) { back() }
        if (!plain && dotsIn > 0f) RoundButton(G.MoreVert, 17.5.dp, "More", Modifier.align(Alignment.TopEnd).padding(top = top + 5.9.dp, end = 16.2.dp).graphicsLayer { alpha = dotsIn }) { Menus.open = Menu(list = c) }
    }
}

/** After a playlist is deleted (or an album leaves the library) the page goes, as Spotify's does; once, and never for a page that never was. */
@Composable
private fun CloseWhenGone(ref: Ref, close: () -> Unit) {
    val watched = ref is Ref.Playlist || ref is Ref.AlbumOf
    val here = watched && Lib.exists(ref)
    var seen by remember(ref) { mutableStateOf(false) }
    var closed by remember(ref) { mutableStateOf(false) }
    LaunchedEffect(here) {
        if (here) seen = true
        else if (watched && seen && !closed) { closed = true; close() }
    }
}

private fun LazyListScope.rows(view: Collection) {
    itemsIndexed(view.items, key = { i, it -> "$i/${it.key}" }) { i, item -> TrackRow(view, i, item) }
}

@Composable
private fun RoundButton(icon: G, height: Dp, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.32f)).label(label).press(0.9f, onClick), contentAlignment = Alignment.Center) {
        Icon(icon, height)
    }
}

/** The row "Find in playlist" and Sort that comes out when the page is pulled down. */
@Composable
private fun FindRow(hint: String, modifier: Modifier, onFind: () -> Unit, onSort: () -> Unit) {
    val field = Color.White.copy(alpha = 0.1f)
    Row(modifier.fillMaxWidth().padding(horizontal = 16.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(field).press(0.98f, onFind).padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(G.SearchField, 17.dp, C.text)
            Txt(hint, 14f, Modifier.padding(start = 10.dp), color = C.text.copy(alpha = 0.8f))
        }
        Spacer(Modifier.width(8.dp))
        Box(Modifier.fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(field).label("Sort").press(0.95f, onSort).padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
            Txt("Sort", 14f, weight = Bold)
        }
    }
}

/** Typing in "Find in playlist": the field on top with the keyboard, only the songs that match under it. Back or Cancel ends it. */
@Composable
private fun FindInList(c: Collection, view: Collection, top: Dp, query: String, onQuery: (String) -> Unit, onDone: () -> Unit) {
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BackHandler(enabled = Menus.open == null && Ask.open == null && Layer.sheet == null && Layer.page == null) { onDone() }
    Column(Modifier.fillMaxSize().background(C.bg)) {
        Row(Modifier.padding(top = top).fillMaxWidth().height(60.dp).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            FindField(query, onQuery, if (c.ref == Ref.Liked || c.ref is Ref.LikedBy) "Find in Liked Songs" else "Find in playlist", Modifier.weight(1f), focus)
            Txt("Cancel", 15f, Modifier.press(0.95f, onDone).padding(horizontal = 16.dp, vertical = 10.dp), weight = Bold)
        }
        LazyColumn(contentPadding = keyboardPadding(190.dp)) {
            if (query.isNotBlank() && view.items.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 48.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt("Couldn't find “$query”", 18f, weight = Bold, align = TextAlign.Center, lines = 2)
                    Spacer(Modifier.height(8.dp))
                    Txt("Try searching again using a different spelling or keyword.", 14f, color = C.sub, align = TextAlign.Center, lines = 2)
                }
            }
            rows(view)
        }
    }
}

/** Title, owner, the line under it and the action row, at the measured places; your own playlists get Add, Edit and Sort. */
@Composable
private fun CollectionHead(c: Collection, playingHere: Boolean, shuffle: () -> Unit, ownId: String?, open: (Ref) -> Unit) {
    val context = LocalContext.current
    Column {
        Spacer(Modifier.height(24.4.dp))
        Txt(c.title, 24f, Modifier.padding(horizontal = 16.dp).height(28.6.dp), weight = Bold, lines = 1)
        Spacer(Modifier.height(10.25.dp))
        Row(
            Modifier.padding(start = 16.dp).height(24.dp).press(0.97f) { if (c.kind == Kind.Album) open(Ref.Artist(c.owner)) },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OwnerMark(c, 24.dp)
            Spacer(Modifier.width(4.2.dp))
            Txt(c.owner, 14f, weight = Bold)
        }
        Spacer(Modifier.height(14.45.dp))
        Txt(meta(c), 13.5f, Modifier.padding(horizontal = 16.dp).height(17.5.dp), color = C.sub)
        Spacer(Modifier.height(10.3.dp))
        // Spotify (ref/ic-album): the play button is 48 dp, its right edge 14.2 dp in; it is drawn over the page (see above).
        Row(Modifier.fillMaxWidth().padding(end = 14.2.dp).height(52.2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (c.kind == Kind.Album) {
                var saved by remember(c.ref) { mutableStateOf(Store.flag("saved:" + c.ref.code(), true)) }
                Box(
                    Modifier.size(48.4.dp).label(if (saved) "Remove from Your Library" else "Save to Your Library").press(0.9f) {
                        saved = !saved; Store.setFlag("saved:" + c.ref.code(), saved); Toast.show(if (saved) "Added to Your Library" else "Removed from Your Library")
                    },
                    contentAlignment = Alignment.Center,
                ) { if (saved) Icon(G.Check, 22.5.dp, C.green) else Icon(G.AddCircle, 22.5.dp, C.sub) }
            }
            if (c.items.isNotEmpty()) {
                DownloadButton(c)
                Box(
                    Modifier.size(48.4.dp).label("Share").press(0.9f) { Ask.open = Ask.Kind.Share(ref = c.ref) },
                    contentAlignment = Alignment.Center,
                ) { Icon(G.Share, 20.2.dp, C.sub) }
            }
            Spacer(Modifier.weight(1f))
            if (c.items.isNotEmpty()) {
                ShuffleButton(Now.shuffle && playingHere, shuffle)
                Spacer(Modifier.width(1.6.dp))
                Spacer(Modifier.size(48.dp))
            }
        }
        if (ownId != null) OwnPills(ownId, c.ref)
    }
}

/** Spotify's pills under the buttons of your own playlist. */
@Composable
private fun OwnPills(id: String, ref: Ref) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Pill(G.Plus, "Add") { Layer.page = Layer.Page.Add(ref) }
        Pill(G.Pencil, "Edit") { Layer.page = Layer.Page.Edit(id) }
        Pill(G.Sort, "Sort") { Layer.sheet = Layer.Sheet.Sort(ref) }
        Pill(null, "Name & details") { Layer.page = Layer.Page.Edit(id) }
    }
}

@Composable
private fun Pill(icon: G?, label: String, onClick: () -> Unit) {
    Row(
        Modifier.height(32.dp).clip(CircleShape).background(C.chip).label(label).press(0.95f, onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) { Icon(icon, 14.dp, C.text, back = C.chip); Spacer(Modifier.width(6.dp)) }
        Txt(label, 13f, weight = Bold)
    }
}

/**
 * Spotify's Liked Songs header (sq/21 on the Oppo): no cover; on the blue the title and the number of songs, the row
 * with download, shuffle and play, genre chips that scroll sideways and filter the list, and "Add to this playlist".
 */
@Composable
private fun LikedHead(
    c: Collection, top: Dp, playingHere: Boolean, shuffle: () -> Unit,
    genres: List<String>, genre: String?, onGenre: (String?) -> Unit, onAdd: (() -> Unit)?, color: Color = LikedTop,
) {
    val end = with(LocalDensity.current) { (top + 171.4.dp).toPx() }
    val chordsList = c.ref == Ref.WithChords
    Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to color, 1f to C.bg, startY = 0f, endY = end))) {
        Spacer(Modifier.height(top + 58.7.dp))
        Txt(c.title, 24f, Modifier.padding(horizontal = 16.dp).height(28.6.dp), weight = Bold, lines = 1)
        Spacer(Modifier.height(8.3.dp))
        val line = when {
            c.ref is Ref.LikedBy -> "${Lib.songs(c.items.size)} • ${c.ref.artist}"
            // When the chords folder was read last, so it's clear whether new sheets are in.
            chordsList -> Lib.songs(c.items.size) + (if (Chords.readAt > 0) " • read " + java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(Chords.readAt)) else "")
            else -> Lib.songs(c.items.size)
        }
        Txt(line, 13f, Modifier.padding(horizontal = 16.dp).height(17.5.dp), color = C.sub)
        Spacer(Modifier.height(9.3.dp))
        Row(Modifier.fillMaxWidth().height(52.2.dp).padding(start = 4.dp, end = 20.2.dp), verticalAlignment = Alignment.CenterVertically) {
            if (c.items.isNotEmpty()) DownloadButton(c)
            // Read the chords folder again: new sheets (from Syncthing, say) come in; the arrows turn while it reads.
            if (chordsList) RefreshButton(Chords.reading) { Chords.reload() }
            Spacer(Modifier.weight(1f))
            if (c.items.isNotEmpty()) {
                ShuffleButton(Now.shuffle && playingHere, shuffle)
                Spacer(Modifier.width(1.5.dp))
                Spacer(Modifier.size(48.dp))
            }
        }
        if (genres.isNotEmpty()) {
            Spacer(Modifier.height(18.3.dp))
            val chipScroll = rememberScrollState()
            val chosen = genres.indexOf(genre)
            ChipRow(
                if (genre == null) genres.indices.toList() else listOf(-1) + listOfNotNull(chosen.takeIf { it >= 0 }),
                Modifier.horizontalScroll(chipScroll).padding(horizontal = 16.dp),
                scroll = chipScroll,
            ) { i ->
                if (i < 0) ClearChip { onGenre(null) }
                else genres[i].let { g -> GenreChip(g, genre == g) { onGenre(if (genre == g) null else g) } }
            }
        }
        if (onAdd != null) {
            Spacer(Modifier.height(if (genres.isNotEmpty()) 11.9.dp else 8.dp))
            Row(Modifier.fillMaxWidth().height(64.dp).press(0.98f, onAdd).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(48.dp).background(C.tile), contentAlignment = Alignment.Center) { Icon(G.Plus, 22.dp, C.sub, back = C.tile) }
                Txt("Add to this playlist", 16f, Modifier.padding(start = 13.dp))
            }
        }
    }
}

/** The round arrows that read the chords folder again, turning while it reads. */
@Composable
private fun RefreshButton(reading: Boolean, onClick: () -> Unit) {
    val turn = remember { Animatable(0f) }
    LaunchedEffect(reading) {
        if (reading) while (true) { turn.animateTo(turn.value + 360f, tween(700, easing = androidx.compose.animation.core.LinearEasing)) }
        else turn.animateTo(kotlin.math.ceil(turn.value / 360f) * 360f, tween(250))
    }
    Box(Modifier.size(48.dp).label("Refresh").press(0.9f, onClick), contentAlignment = Alignment.Center) {
        Icon(G.SetUpdates, 22.dp, C.sub, Modifier.graphicsLayer { rotationZ = turn.value })
    }
}

/** A genre chip on Liked Songs (measured: 32 dp high, 13 sp, 8 dp apart); green with black text when chosen. */
@Composable
private fun GenreChip(label: String, selected: Boolean, onClick: () -> Unit) {
    // Choosing is a colour change, as on the other chips (UI-eisen ANI-04).
    val back by androidx.compose.animation.animateColorAsState(if (selected) C.green else C.chip, androidx.compose.animation.core.tween(150, easing = Motion.tap), label = "genre")
    val ink by androidx.compose.animation.animateColorAsState(if (selected) Color.Black else C.text, androidx.compose.animation.core.tween(150, easing = Motion.tap), label = "genreText")
    Box(
        Modifier.height(32.dp).clip(CircleShape).background(back).press(0.95f, onClick).padding(horizontal = 10.5.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, 13f, color = ink) }
}

private fun meta(c: Collection) = when (c.kind) {
    Kind.Album -> listOf("Album", c.album!!.year, if (c.local) "On this phone" else "Navidrome").filter { it.isNotEmpty() }.joinToString(" • ")
    Kind.Playlist -> "${Lib.songs(c.items.size)} • ${hours(c.minutes)}"
    Kind.Artist -> c.items.sumOf { playsOf(it) }.let { n -> plays(n) + if (n == 1) " play" else " plays" }
}

private fun hours(min: Int) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

/** How long an album plays, as Spotify writes it under the songs: "23 min" or "1 hr 5 min". */
private fun length(c: Collection): String {
    val min = c.items.sumOf { it.track.seconds } / 60
    return if (min >= 60) "${min / 60} hr ${min % 60} min" else "$min min"
}

/** How often a song was played: on the server (Navidrome counts it) plus here. */
fun playsOf(item: Item) = item.track.plays + (Store.songPlays[item.key] ?: 0)

fun plays(n: Int) = "%,d".format(n).replace(',', '.')

@Composable
private fun EmptyList(c: Collection) {
    Column(Modifier.fillMaxWidth().padding(top = 32.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(if (c.ref == Ref.Liked) "Songs you like show up here" else if (c.ref == Ref.WithChords) "Songs with chords show up here" else "Nothing in here yet", 18f, weight = Bold, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Txt(
            if (c.ref == Ref.Liked) "Tap the plus beside a song to save it."
            else if (c.ref == Ref.WithChords) "Choose your chords folder in Settings, or add chords from a song's lyrics."
            else "Add songs with the three dots beside any song, or by holding it.",
            14f, color = C.sub, lines = 3, align = TextAlign.Center,
        )
    }
}

/** Spotify's new, empty playlist: "Let's start building your playlist" and the white "Add to this playlist". */
@Composable
private fun EmptyOwn(ref: Ref) {
    Column(Modifier.fillMaxWidth().padding(top = 40.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt("Let's start building your playlist", 20f, weight = Bold, align = TextAlign.Center, lines = 2)
        Spacer(Modifier.height(20.dp))
        Box(
            Modifier.height(48.dp).clip(CircleShape).background(Color.White).press(0.96f) { Layer.page = Layer.Page.Add(ref) }.padding(horizontal = 28.dp),
            contentAlignment = Alignment.Center,
        ) { Txt("Add to this playlist", 15f, color = Color.Black, weight = Bold) }
    }
}

/**
 * Under an album's songs, as on Spotify: the release date, the number of songs and how long, the artist, "More by" the
 * artist, and the copyright lines when the tags have them.
 */
@Composable
private fun AlbumFooter(c: Collection, open: (Ref) -> Unit) {
    val a = c.album ?: return
    val context = LocalContext.current
    LaunchedEffect(a.id) { AlbumInfo.load(context.applicationContext, a) }
    val info = AlbumInfo.of(a)
    Column {
        Spacer(Modifier.height(24.dp))
        val date = info?.date ?: a.year
        if (date.isNotEmpty()) Txt(date, 14f, Modifier.padding(horizontal = 16.dp))
        Txt("${Lib.songs(c.items.size)} • ${length(c)}", 14f, Modifier.padding(start = 16.dp, end = 16.dp, top = 2.dp), color = C.sub)
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth().height(64.dp).press(0.98f) { open(Ref.Artist(a.artist)) }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Cover(Lib.cover(a.artist) ?: a.cover, 48.dp, 24.dp)
            Txt(a.artist, 16f, Modifier.padding(start = 12.dp), weight = Bold)
        }
        val more = Lib.albumsBy(a.artist).filter { it.id != a.id }.sortedByDescending { it.year }
        if (more.isNotEmpty()) {
            SectionTitle("More by ${a.artist}")
            CollectionRow(more.map { m -> Lib.open(Ref.AlbumOf(m.id)).copy(subtitle = m.year) }, open)
        }
        if (info != null && (info.copyright.isNotEmpty() || info.phonographic.isNotEmpty())) {
            Spacer(Modifier.height(24.dp))
            if (info.copyright.isNotEmpty()) Txt(info.copyright, 12f, Modifier.padding(horizontal = 16.dp), color = C.sub, lines = 3)
            if (info.phonographic.isNotEmpty()) Txt(info.phonographic, 12f, Modifier.padding(horizontal = 16.dp), color = C.sub, lines = 3)
        }
    }
}

/**
 * The order for an artist's Popular: the server's top songs (TopSongs), an empty list for your plays alone, or null
 * while the server is first asked (1.5 s at most). Once known it stays while the page is open, so no row jumps when an
 * answer comes late; the next visit has it at once.
 */
@Composable
private fun rememberTopSongs(c: Collection): List<TopSongs.Top>? {
    val ask = remember(c.items) { c.items.any { it.key.startsWith("nd:") } } && Navidrome.connected && !Prefs.offline
    var top by remember(c.ref) { mutableStateOf(TopSongs.known[c.title] ?: if (ask) null else emptyList()) }
    LaunchedEffect(c.ref) {
        if (ask) TopSongs.want(c.title)
        if (top == null) top = withTimeoutOrNull(1500) {
            snapshotFlow { TopSongs.known[c.title] ?: if (c.title in TopSongs.asking) null else emptyList() }.filterNotNull().first()
        } ?: emptyList()
    }
    return top
}

/**
 * The artist page, with only what is useful for your own music, under two tabs: Songs (your liked songs by them, their
 * popular songs in the world's order when the server knows it, else by your plays with the counts, and your playlists the
 * artist is in) and Albums (all their releases). No follow, no events, no about.
 */
private fun LazyListScope.artistPage(
    c: Collection, top: Dp, gone: () -> Float, playingHere: Boolean, shuffle: () -> Unit, open: (Ref) -> Unit,
    world: List<TopSongs.Top>?, tab: Int, onTab: (Int) -> Unit,
) {
    item(key = "artist-head") { ArtistHeader(c, top, gone) }
    item(key = "artist-actions") {
        // As Spotify (Division 7, Mark 2026-12-11): the numbers right under the picture, 13.3 dp to the tops of the letters
        // and 16 sp as there. Below them the tabs (Songs, Albums) where Spotify has Follow, as far down as Spotify's row
        // (their words' middle 62.4 dp under the picture; Mark, 2026-12-11: as a row of their own under the buttons too far
        // below the plays, right under the plays too close). Shuffle and play a little higher than Spotify's, play's middle
        // 50 dp under the picture (Mark, 2026-12-11: level with the tabs "maar dan wel iets omhoog"; at 38 dp too high).
        Box(Modifier.fillMaxWidth().height(91.4.dp)) {
            Txt(meta(c), 16f, Modifier.padding(start = 16.dp, top = 8.6.dp, end = 124.dp), color = C.sub, lines = 1)
            ArtistTabs(tab, onTab, Modifier.padding(top = 45.9.dp))
            Row(Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 16.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                ShuffleButton(Now.shuffle && playingHere, shuffle)
                Spacer(Modifier.width(1.6.dp))
                Spacer(Modifier.size(48.dp))
            }
        }
    }
    if (tab == 1) {
        item(key = "artist-albums") { Releases(c.title, open) }
        return
    }
    item(key = "artist-liked") {
        val liked = Lib.likedBy(c.title)
        if (liked.isNotEmpty()) LikedByRow(c.title, liked.size) { open(Ref.LikedBy(c.title)) }
    }
    item(key = "artist-popular") {
        var more by remember(c.ref) { mutableStateOf(false) }
        // In the world's order when the server knows it (rememberTopSongs), else by your plays. Rows wait unseen, their
        // room kept, while the server is first asked, then fade in. In the world's order the album stands under each
        // song: your own plays under it would contradict the order (a 6 under number 3, a 1 under number 2).
        val seen by animateFloatAsState(if (world == null) 0f else 1f, Motion.fadeIn, label = "popular")
        val popular = remember(c.items, world) {
            popularOrder(c.items, world.orEmpty(), { it.key }, { it.track.title }, ::playsOf).map { IndexedValue(it, c.items[it]) }
        }
        val ownOrder = world.isNullOrEmpty()
        Column {
            Txt("Popular", 22f, Modifier.padding(start = 16.dp, top = 16.dp, bottom = 8.dp), weight = Bold)
            Column(Modifier.graphicsLayer { alpha = seen }) {
                popular.take(if (more) 10 else 5).forEachIndexed { n, (i, item) -> TrackRow(c, i, item, number = n + 1, ownPlays = ownOrder) }
                if (popular.size > 5) Txt(
                    if (more) "Show less" else "See more", 14f,
                    Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp).press(0.95f) { more = !more }, color = C.sub, weight = Bold,
                )
            }
        }
    }
    // Appears on: your own playlists with songs by this artist.
    item(key = "artist-appears") {
        val mine = Lists.yours().map { Lib.open(Ref.Playlist(it.first)) }.filter { p -> p.items.any { it.album.artist == c.title || it.track.artist.contains(c.title) } }
        if (mine.isNotEmpty()) {
            SectionTitle("Appears on")
            CollectionRow(mine, open)
        }
    }
}

/**
 * Spotify's "Liked songs" row on an artist page (ref/00-now): the artist's picture with a green heart on a dark round at
 * its corner, "Liked songs", "14 songs • Artist", and an arrow. Opens your liked songs by this artist.
 */
@Composable
private fun LikedByRow(artist: String, count: Int, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(72.dp).press(0.98f, onClick).padding(start = 16.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(48.dp)) {
            Cover(Lib.cover(artist), 48.dp, 24.dp)
            Box(Modifier.align(Alignment.BottomEnd).offset(x = 4.dp, y = 4.dp).size(20.dp).clip(CircleShape).background(C.bg), contentAlignment = Alignment.Center) {
                androidx.compose.foundation.Canvas(Modifier.size(12.dp, 12.dp * 117f / 125f)) { drawPath(likedHeart(size.width), C.green) }
            }
        }
        Column(Modifier.weight(1f).padding(start = 16.dp)) {
            Txt("Liked songs", 16f)
            Txt("${Lib.songs(count)} • $artist", 14f, color = C.sub)
        }
        Icon(G.Chevron, 15.dp, C.sub)
    }
}

/**
 * The Albums tab: all the artist's releases under each other (cover, title, "2024 • Album"), the newest first as
 * "Latest release", then the ones you play most, as Spotify's "Popular releases" orders them.
 */
@Composable
private fun Releases(artist: String, open: (Ref) -> Unit) {
    val albums = Lib.albumsBy(artist)
    if (albums.isEmpty()) return
    val latest = albums.maxWithOrNull(compareBy<Album>({ it.year }, { it.added }))
    val rest = albums.filter { it !== latest }.sortedByDescending { a -> Lib.items(a).sumOf { playsOf(it) } }
    Column(Modifier.padding(top = 8.dp)) {
        (listOfNotNull(latest) + rest).forEach { a ->
            Row(Modifier.fillMaxWidth().height(80.dp).press(0.98f) { open(Ref.AlbumOf(a.id)) }.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(a.cover, 64.dp, 4.dp)
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Txt(a.title, 16f)
                    Txt(listOf(if (a === latest && albums.size > 1) "Latest release" else a.year, "Album").filter { it.isNotEmpty() }.joinToString(" • "), 14f, color = C.sub)
                }
            }
        }
    }
}

/**
 * Spotify's tabs (Music and Merch there; Mark, 2026-12-11: songs and albums here), measured on Division 7: 16 sp bold,
 * the chosen one white and the other grey, a green line 1.8 dp high 18 dp under the words, 3.5 dp wider than its word on
 * each side, that slides to the other one. The words 16.5 dp apart.
 */
@Composable
private fun ArtistTabs(chosen: Int, onChoose: (Int) -> Unit, modifier: Modifier = Modifier) {
    val names = listOf("Songs", "Albums")
    val spots = remember { mutableStateListOf(*Array(names.size) { 0f to 0f }) }
    // The first place is taken without sliding; after that the line slides.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { withFrameNanos { }; withFrameNanos { }; ready = true }
    val spec: androidx.compose.animation.core.AnimationSpec<Float> = if (ready && !Prefs.reduce) tween(250, easing = Motion.tap) else snap()
    val x by animateFloatAsState(spots[chosen].first, spec, label = "tab x")
    val w by animateFloatAsState(spots[chosen].second, spec, label = "tab width")
    val density = LocalDensity.current
    Box(modifier.height(41.dp)) {
        Row(Modifier.padding(start = 16.dp).height(33.dp), verticalAlignment = Alignment.CenterVertically) {
            names.forEachIndexed { i, name ->
                if (i > 0) Spacer(Modifier.width(16.5.dp))
                Box(
                    Modifier.fillMaxHeight().onPlaced { spots[i] = it.positionInParent().x to it.size.width.toFloat() }
                        .semantics { role = androidx.compose.ui.semantics.Role.Tab; selected = i == chosen }
                        .tap { onChoose(i) }.padding(horizontal = 3.5.dp),
                    contentAlignment = Alignment.Center,
                ) { Txt(name, 16f, color = if (i == chosen) C.text else C.sub, weight = Bold) }
            }
        }
        Box(
            Modifier.padding(start = 16.dp, top = 38.7.dp).offset { IntOffset(x.roundToInt(), 0) }
                .size(with(density) { w.toDp() }, 1.8.dp).background(C.green),
        )
    }
}

/** The artist's own header: the picture over the full width, the name big across its bottom. */
@Composable
private fun ArtistHeader(c: Collection, top: Dp, gone: () -> Float) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(320.dp + top)) {
        coil.compose.AsyncImage(
            Lib.cover(c.title), null,
            Modifier.fillMaxSize().background(C.tile).graphicsLayer { alpha = 1f - gone() * 0.8f },
            contentScale = ContentScale.Crop,
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.22f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
        Txt(c.title, 46f, Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 14.dp), weight = Black, lines = 2)
    }
}

/** A song: 64 dp as Spotify's, title 16 sp, the line under it 14 sp, the dots at the right. */
@Composable
private fun TrackRow(c: Collection, i: Int, item: Item, number: Int? = null, ownPlays: Boolean = true) {
    val current = Now.from == c.ref && Now.item?.key == item.key
    // Swipe right to add the song to the queue, as in Spotify.
    Swipe(back = C.bg, right = queueSwipe(item)) {
    Row(
        Modifier.fillMaxWidth().height(64.dp).hold(0.98f, onLong = { Menus.open = Menu(item = item, from = c.ref) }) { Now.play(c, i) }.padding(start = 16.dp, end = 9.4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (number != null) Txt("$number", 15f, Modifier.width(28.dp), color = if (current) C.green else C.sub)
        if (c.kind != Kind.Album) {
            Cover(item.album.cover, 48.dp, 2.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Spotify (Oppo): the bars 11.2 dp, 7 dp before the title.
                if (current) { PlayingBars(11.2.dp); Spacer(Modifier.width(5.dp)) }
                Txt(item.track.title, 16f, color = if (current) C.green else C.text)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val under = if (number != null) playsOf(item).takeIf { ownPlays && it > 0 }?.let { plays(it) } ?: item.album.title else item.track.artistLine()
                Txt(under, 14f, color = C.sub)
            }
        }
        Box(Modifier.size(48.dp).label("More for ${item.track.title}").press(0.9f) { Menus.open = Menu(item = item, from = c.ref) }, contentAlignment = Alignment.Center) {
            Icon(G.MoreVert, 17.5.dp, C.sub)
        }
    }
    }
}

/** Shuffle on a page: green with a dot under it when on, the icon itself staying where it is. */
@Composable
private fun ShuffleButton(on: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(48.4.dp).label("Shuffle").press(0.9f, onClick), contentAlignment = Alignment.Center) {
        Icon(G.Shuffle, 20.2.dp, if (on) C.green else C.sub)
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 6.dp).size(4.dp).clip(CircleShape).background(C.green))
    }
}
