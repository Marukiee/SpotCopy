package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

private val KINDS = listOf("Playlists", "Albums", "Artists", "On this phone")

@Composable
fun LibraryScreen(list: LazyListState, open: (Ref) -> Unit, onSearch: () -> Unit, onCreate: () -> Unit, onProfile: () -> Unit, start: Starts) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    var filter by remember { mutableIntStateOf(-1) }
    var grid by remember { mutableStateOf(false) }
    val shelf = Lib.shelf.map { it to Lib.open(it.ref) }.filter { (_, c) ->
        when (filter) {
            0 -> c.kind == Kind.Playlist
            1 -> c.kind == Kind.Album
            2 -> c.kind == Kind.Artist
            3 -> c.local
            else -> true
        }
    }
    Column {
        Column(Modifier.padding(top = top)) {
            Row(Modifier.padding(start = 16.dp, end = 4.dp).height(48.8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.label("Settings").press(0.92f, onProfile)) { Avatar() }
                Spacer(Modifier.width(16.dp))
                Txt("Your Library", 24f, Modifier.weight(1f), weight = Bold)
                Box(Modifier.size(48.dp).label("Search Your Library").press(0.9f, onSearch), contentAlignment = Alignment.Center) { Icon(G.Search, 19.8.dp) }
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
        }
        if (Lib.empty) { Empty(start); return@Column }
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 190.dp)) {
            item {
                Row(Modifier.padding(start = 20.dp, end = 8.dp, top = 15.5.dp).fillMaxWidth().height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(G.Sort, 16.dp)
                    Spacer(Modifier.width(8.dp))
                    Txt("Recents", 13.5f, Modifier.weight(1f), weight = Semi)
                    Box(Modifier.size(40.dp).press(0.9f) { grid = !grid }, contentAlignment = Alignment.Center) {
                        Icon(if (grid) G.Sort else G.Grid, if (grid) 16.dp else 14.5.dp)
                    }
                }
            }
            item {
                AnimatedContent(grid to filter, transitionSpec = { fadeIn(Motion.fadeIn) togetherWith fadeOut(Motion.fadeOut) }, label = "shelf") { (g, _) ->
                    Column {
                        if (g) shelf.chunked(3).forEach { row ->
                            Row(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                                row.forEach { (pick, c) -> GridTile(c, pick.pinned, Modifier.weight(1f)) { open(c.ref) } }
                                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        } else shelf.forEach { (pick, c) -> LibraryRow(c, pick.pinned) { open(c.ref) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryRow(c: Collection, pinned: Boolean, onClick: () -> Unit) {
    val playing = Now.from == c.ref
    Row(
        Modifier.fillMaxWidth().press(0.98f, onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ArtView(c.art, 64.dp, if (c.kind == Kind.Artist) 32.dp else 4.dp)
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Txt(c.title, 16f, color = if (playing) C.green else C.text, weight = Medium)
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (pinned) { Icon(G.Pin, 12.2.dp, C.green); Spacer(Modifier.width(4.dp)) }
                if (c.local && c.kind != Kind.Artist) { Icon(G.Download, 12.dp, C.green); Spacer(Modifier.width(6.dp)) }
                Txt(c.subtitle, 13.5f, color = C.sub)
            }
        }
        if (playing) Icon(G.Speaker, 15.dp, C.green)
    }
}

@Composable
private fun GridTile(c: Collection, pinned: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(modifier.press(0.96f, onClick), horizontalAlignment = if (c.kind == Kind.Artist) Alignment.CenterHorizontally else Alignment.Start) {
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
            ArtView(c.art, maxWidth)
        }
        Spacer(Modifier.height(8.dp))
        Txt(c.title, 13f, weight = Medium, color = if (Now.from == c.ref) C.green else C.text, align = if (c.kind == Kind.Artist) TextAlign.Center else null)
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (pinned) { Icon(G.Pin, 10.dp, C.green); Spacer(Modifier.width(4.dp)) }
            Txt(c.subtitle.substringBefore(" • "), 12f, color = C.sub)
        }
    }
}
