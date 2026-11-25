package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val FILTERS = listOf("All", "On this phone", "Navidrome")

@Composable
fun HomeScreen(list: LazyListState, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var filter by remember { mutableIntStateOf(0) }
    Column(Modifier.padding(top = top)) {
        // The chips stay put while the page scrolls under them, as on Spotify.
        Row(
            Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Avatar()
            Spacer(Modifier.width(2.dp))
            Fold(filter != 0) { ClearChip { filter = 0 } }
            FILTERS.forEachIndexed { i, label ->
                Fold(filter == 0 || filter == i) { Chip(label, selected = filter == i && i != 0) { filter = if (i == 0) 0 else i } }
            }
        }
        AnimatedContent(filter, transitionSpec = { fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut) }, label = "filter") { f ->
            if (f == 0) Feed(list, open) else Filtered(local = f == 1, open)
        }
    }
}

@Composable
private fun Feed(list: LazyListState, open: (Ref) -> Unit) {
    LazyColumn(state = list, contentPadding = PaddingValues(top = 4.dp, bottom = 190.dp)) {
        item { ShortcutGrid(Picks.shortcuts, open) }
        item {
            SectionTitle("Jump back in")
            CardRow(Picks.jumpBackIn.map(Lib::by), open)
        }
        item {
            SectionTitle("Made for ${Lib.user}")
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                items(Picks.mixes) { m ->
                    Column(Modifier.width(150.dp).press { open(Ref.Mix(m.n)) }) {
                        ArtView(Lib.mixArt(m), 150.dp)
                        Spacer(Modifier.height(8.dp))
                        Txt(Lib.mixLine(m), 13f, color = C.sub, lines = 2)
                    }
                }
            }
        }
        item {
            SectionTitle("Your favourite artists")
            ArtistRow(Picks.favourites, open)
        }
        item {
            SectionTitle("Recently added", small = "From Navidrome")
            CardRow(Picks.recentlyAdded.map(Lib::by), open)
        }
    }
}

/** Home with one source chosen: only what is on this phone, or only what is on the server. */
@Composable
private fun Filtered(local: Boolean, open: (Ref) -> Unit) {
    val albums = Lib.albums.filter { it.local == local }
    val jump = Picks.jumpBackIn.map(Lib::by).filter { it.local == local }
    LazyColumn(contentPadding = PaddingValues(top = 4.dp, bottom = 190.dp)) {
        if (albums.isEmpty()) item {
            Column(Modifier.fillMaxWidth().padding(top = 96.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Txt(if (local) "Nothing on this phone yet" else "Nothing on Navidrome yet", 18f, weight = Bold)
                Spacer(Modifier.height(8.dp))
                Txt(if (local) "Music you keep on this phone shows up here." else "Albums on your server show up here.", 14f, color = C.sub, lines = 2, align = TextAlign.Center)
            }
        }
        if (albums.isNotEmpty()) item { ShortcutGrid(albums.take(8).map { Ref.AlbumBy(it.artist) }, open) }
        if (jump.isNotEmpty()) item {
            SectionTitle("Jump back in")
            CardRow(jump, open)
        }
        if (albums.isNotEmpty()) item {
            SectionTitle(if (local) "Albums on this phone" else "Albums on Navidrome")
            CardRow(albums, open)
        }
        if (albums.isNotEmpty()) item {
            SectionTitle("Artists")
            ArtistRow(albums.map { it.artist }.distinct(), open)
        }
    }
}

@Composable
private fun ShortcutGrid(refs: List<Ref>, open: (Ref) -> Unit) {
    Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        refs.map(Lib::open).chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { c -> Shortcut(c, Modifier.weight(1f)) { open(c.ref) } }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Shortcut(c: Collection, modifier: Modifier, onClick: () -> Unit) {
    val playing = Now.from == c.ref
    Row(
        modifier.height(56.dp).clip(RoundedCornerShape(5.dp)).background(C.tile).press(0.96f, onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtView(c.art, 56.dp, 0.dp)
        Txt(c.title, 12.5f, Modifier.weight(1f).padding(horizontal = 8.dp), weight = Bold, lines = 2)
        if (playing) PlayingBars(13.dp, modifier = Modifier.padding(end = 10.dp))
    }
}

@Composable
fun CardRow(albums: List<Album>, open: (Ref) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(albums) { a ->
            Column(Modifier.width(150.dp).press { open(Ref.AlbumBy(a.artist)) }) {
                Cover(a.cover, 150.dp)
                Spacer(Modifier.height(8.dp))
                Txt(a.title, 13.5f, weight = Bold, lines = 2)
                Txt("Album • ${a.artist}", 13f, color = C.sub)
            }
        }
    }
}

@Composable
private fun ArtistRow(artists: List<String>, open: (Ref) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(artists) { a ->
            Column(Modifier.width(140.dp).press { open(Ref.Artist(a)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Cover(Lib.cover(a), 140.dp, 70.dp)
                Spacer(Modifier.height(8.dp))
                Txt(a, 13.5f, weight = Bold, align = TextAlign.Center)
            }
        }
    }
}
