package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val FILTERS = listOf("All", "On this phone", "Navidrome")

/** Home's filter chips are a step lighter than Your Library's (measured on four Spotify screenshots). */
private val HomeChip = Color(0xFF333333)

/** What the tabs need to get music in: allow access, or connect a server. */
data class Starts(val needsAccess: Boolean, val allow: () -> Unit, val connect: () -> Unit)

@Composable
fun HomeScreen(list: LazyListState, open: (Ref) -> Unit, onProfile: () -> Unit, start: Starts, onRecents: () -> Unit = {}) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var filter by remember { mutableIntStateOf(0) }
    Column(Modifier.padding(top = top)) {
        // The chips stay put while the page scrolls under them, as on Spotify.
        Row(Modifier.fillMaxWidth().height(48.4.dp).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.label("Settings").press(0.92f, onProfile)) { Avatar() }
            Spacer(Modifier.width(18.dp))
            // As on Spotify: "All" is green while no other filter is chosen; a chosen chip goes to the front behind the
            // cross, and tapping it again (or the cross) brings all three back.
            ChipRow(if (filter == 0) FILTERS.indices.toList() else listOf(-1, filter)) { i ->
                if (i < 0) ClearChip(HomeChip) { filter = 0 }
                else Chip(FILTERS[i], selected = filter == i, rest = HomeChip) { filter = if (filter == i) 0 else i }
            }
        }
        // Right after opening the library is still being read: show nothing then, not "Looking for music" for a moment.
        val reading = !start.needsAccess && (!Lib.scanned || (Navidrome.connected && Navidrome.loading && Navidrome.albums.isEmpty()))
        if (Lib.empty && reading) Spacer(Modifier.fillMaxSize())
        else if (Lib.empty) Empty(start)
        // The page fades out before the other one fades in, so two pages are never seen over each other, and nothing
        // grows or is cut off on the way.
        else AnimatedContent(
            filter,
            transitionSpec = { fadeIn(tween(240, delayMillis = 150)) togetherWith fadeOut(tween(180, easing = LinearOutSlowInEasing)) using null },
            label = "filter",
        ) { f ->
            if (f == 0) Feed(list, open, onRecents) else Filtered(local = f == 1, open, start)
        }
    }
}

/** No music yet: say why, and offer the way out. */
@Composable
fun Empty(start: Starts, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxSize().padding(horizontal = 32.dp).padding(bottom = 160.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(C.tile), contentAlignment = Alignment.Center) { Icon(G.Note, 30.dp, C.sub) }
        Spacer(Modifier.height(20.dp))
        Txt(if (Lib.scanning) "Looking for music" else "No music yet", 22f, weight = Bold, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Txt(
            if (start.needsAccess) "Let SpotCopy see the music on this phone, or connect your Navidrome server."
            else "SpotCopy found no music on this phone. Connect your Navidrome server, or copy music to the phone.",
            14.5f, color = C.sub, lines = 3, align = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        if (start.needsAccess) {
            WhitePill("Allow access to music", start.allow)
            Spacer(Modifier.height(12.dp))
        }
        OutlinePill("Connect Navidrome", tall = true, onClick = start.connect)
    }
}

/**
 * The card sizes measured on Spotify: 165 dp with 16 dp between them in the big rows ("It's New Music Friday!",
 * "Your shows"), and 97 dp in the Recents row of what you opened last.
 */
private val CARD = 165.dp
private val SMALL_CARD = 97.dp
private val GAP = 16.dp

@Composable
private fun Feed(list: LazyListState, open: (Ref) -> Unit, onRecents: () -> Unit) {
    ScrollsToTop(0, list)
    LazyColumn(state = list, contentPadding = PaddingValues(top = 8.dp, bottom = 190.dp)) {
        item { ShortcutGrid(Lib.shortcuts, open) }
        item {
            // Spotify's row of what you played last: small cards, and "Show all" for the whole list.
            HomeHeader("Recents", onShowAll = onRecents, below = 11.dp)
            CollectionRow(Lib.jumpBackIn, open, SMALL_CARD, GAP, titleLines = 1)
        }
        val others = MixSync.others
        if (Lib.mixes.isNotEmpty() || others.isNotEmpty()) item {
            HomeHeader("Made for ${Lib.user}")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(GAP)) {
                // First the mixes your other apps made (Your Mix, PixelPlayer's Daily Mix), as they are on the server.
                items(others) { (p, mark) ->
                    val ref = Ref.Playlist("nd:" + p.id)
                    Column(Modifier.width(CARD).hold(onLong = { Menus.open = Menu(list = Lib.open(ref)) }) { open(ref) }) {
                        ArtView(Lib.serverMixArt(p, mark), CARD)
                        Spacer(Modifier.height(8.dp))
                        Txt(Lib.serverMixLine(p), 13f, color = C.sub, lines = 2)
                    }
                }
                items(Lib.mixes) { m ->
                    Column(Modifier.width(CARD).hold(onLong = { Menus.open = Menu(list = Lib.open(Ref.Mix(m.n))) }) { open(Ref.Mix(m.n)) }) {
                        ArtView(Lib.mixArt(m), CARD)
                        Spacer(Modifier.height(8.dp))
                        Txt(Lib.mixLine(m), 13f, color = C.sub, lines = 2)
                    }
                }
            }
        }
        item {
            HomeHeader("Your favourite artists")
            ArtistRow(Lib.favourites, open)
        }
        if (Navidrome.albums.isNotEmpty()) item {
            HomeHeader("Recently added", small = "From Navidrome")
            CardRow(Navidrome.albums.sortedByDescending { it.added }.take(10), open, CARD, GAP)
        }
        if (Lib.local.isNotEmpty()) item {
            HomeHeader("Recently added", small = "On this phone")
            CardRow(Lib.recentlyAdded, open, CARD, GAP)
        }
    }
}

/**
 * A section header on Home, as measured on Spotify: 20 sp, its middle 44 dp under the row above and 20 dp above the
 * cards; "Show all" at the right in 14 sp bold grey where Spotify has it.
 */
@Composable
fun HomeHeader(text: String, small: String? = null, onShowAll: (() -> Unit)? = null, below: Dp = 7.5.dp) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 31.dp, bottom = below), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            if (small != null) Txt(small, 13f, color = C.sub)
            Txt(text, 20f, weight = Bold)
        }
        if (onShowAll != null) Box(Modifier.height(25.dp).label("Show all").press(0.95f, onShowAll).padding(start = 12.dp), contentAlignment = Alignment.CenterEnd) {
            Txt("Show all", 14f, color = C.sub, weight = Bold)
        }
    }
}

/** Home with one source chosen: only what is on this phone, or only what is on the server. */
@Composable
private fun Filtered(local: Boolean, open: (Ref) -> Unit, start: Starts) {
    // Worked out once, not on each frame of the fade.
    val source = if (local) Lib.local else Navidrome.albums
    val albums = remember(source) { source.sortedByDescending { it.added } }
    val recent = Lib.jumpBackIn
    val jump = remember(recent, local) { recent.filter { c -> c.items.isNotEmpty() && c.items.all { it.album.local == local } } }
    if (albums.isEmpty()) {
        Column(Modifier.fillMaxWidth().padding(top = 96.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Txt(if (local) "Nothing on this phone yet" else "Not connected to Navidrome", 18f, weight = Bold)
            Spacer(Modifier.height(8.dp))
            Txt(if (local) "Music you keep on this phone shows up here." else "Albums on your server show up here once you log in.", 14f, color = C.sub, lines = 2, align = TextAlign.Center)
            Spacer(Modifier.height(20.dp))
            if (local && start.needsAccess) WhitePill("Allow access to music", start.allow)
            if (!local) WhitePill("Connect Navidrome", start.connect)
        }
        return
    }
    val state = rememberLazyListState()
    ScrollsToTop(0, state)
    LazyColumn(state = state, contentPadding = PaddingValues(top = 8.dp, bottom = 190.dp)) {
        item { ShortcutGrid(albums.take(8).map { Ref.AlbumOf(it.id) }, open) }
        if (jump.isNotEmpty()) item {
            HomeHeader("Recents", below = 11.dp)
            CollectionRow(jump, open, SMALL_CARD, GAP, titleLines = 1)
        }
        item {
            HomeHeader(if (local) "Albums on this phone" else "Albums on Navidrome")
            CardRow(albums, open, CARD, GAP)
        }
        item {
            HomeHeader("Artists")
            ArtistRow(albums.map { it.artist }.distinct(), open)
        }
    }
}

@Composable
private fun ShortcutGrid(refs: List<Ref>, open: (Ref) -> Unit) {
    // Two shortcuts a row, four with the phone on its side (as Spotify).
    val n = if (LocalWide.current) 4 else 2
    Column(Modifier.padding(start = 16.dp, end = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        refs.map(Lib::open).chunked(n).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { c -> Shortcut(c, Modifier.weight(1f), onLong = { Menus.open = Menu(list = c) }) { open(c.ref) } }
                repeat(n - pair.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun Shortcut(c: Collection, modifier: Modifier, onLong: () -> Unit, onClick: () -> Unit) {
    val playing = Now.from == c.ref && Now.item != null
    Row(
        modifier.height(48.dp).clip(RoundedCornerShape(4.dp)).background(C.tile).hold(0.96f, onLong, onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtView(c.art, 48.dp, 0.dp)
        Txt(c.title, 13f, Modifier.weight(1f).padding(horizontal = 8.dp), weight = Bold, lines = 2)
        if (playing) PlayingBars(13.dp, modifier = Modifier.padding(end = 10.dp))
    }
}

@Composable
fun CardRow(albums: List<Album>, open: (Ref) -> Unit, size: Dp = 150.dp, gap: Dp = 14.dp) =
    CollectionRow(albums.map { Lib.open(Ref.AlbumOf(it.id)) }, open, size, gap)

/**
 * A row of covers with a title and a line under each: albums, playlists, mixes and artists mixed. Names stay at the
 * left, also under a round artist, as on Spotify; holding a card opens its menu.
 */
@Composable
fun CollectionRow(list: List<Collection>, open: (Ref) -> Unit, size: Dp = 150.dp, gap: Dp = 14.dp, titleLines: Int = 2) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
        items(list, key = { it.ref.code() }) { c ->
            Column(Modifier.width(size).hold(onLong = { Menus.open = Menu(list = c) }) { open(c.ref) }) {
                ArtView(c.art, size)
                Spacer(Modifier.height(8.dp))
                Txt(c.title, 13.5f, weight = Bold, lines = titleLines)
                Txt(c.subtitle, 13f, color = C.sub)
            }
        }
    }
}

@Composable
private fun ArtistRow(artists: List<String>, open: (Ref) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(GAP)) {
        items(artists) { a ->
            Column(Modifier.width(140.dp).hold(onLong = { Menus.open = Menu(list = Lib.open(Ref.Artist(a))) }) { open(Ref.Artist(a)) }) {
                Cover(Lib.cover(a), 140.dp, 70.dp)
                Spacer(Modifier.height(8.dp))
                Txt(a, 13.5f, weight = Bold)
            }
        }
    }
}

/** The white pill Spotify uses for the one thing to do on an empty page. */
@Composable
fun WhitePill(label: String, onClick: () -> Unit) {
    Box(Modifier.height(48.dp).clip(CircleShape).background(Color.White).press(0.96f, onClick).padding(horizontal = 28.dp), contentAlignment = Alignment.Center) {
        Txt(label, 15f, color = Color.Black, weight = Bold)
    }
}
