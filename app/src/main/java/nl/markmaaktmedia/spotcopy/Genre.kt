package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** The genre a tile from Search stands for, or null for the other tiles (this phone, the server, Liked Songs). */
fun genreTile(ref: Ref): TilePick? {
    val title = (ref as? Ref.Tile)?.title ?: return null
    if (Lib.startTiles.any { it.title == title }) return null
    return Lib.genres.firstOrNull { it.title == title }
}

/** How often a song was played: here, and as the server counted it. */
private fun timesPlayed(item: Item) = (Store.songPlays[item.key] ?: 0) + item.track.plays

/**
 * A genre tile opens a genre page as on Spotify: a header in the tile's colour with the genre's name big, then rows
 * made from your own music in that genre: the artists you play most, the songs you play most, and its albums.
 * Opening it saves nothing.
 */
@Composable
fun GenreScreen(t: TilePick, onBack: () -> Unit, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val color = Color(t.color)
    val ref = Ref.Tile(t.title)
    val artists = remember(t) { t.artists.sortedByDescending { Store.plays[it] ?: 0 } }
    // All its songs, the most played first, so a tap plays on through the genre.
    val songs = remember(t) { Lib.open(ref).items.sortedByDescending(::timesPlayed) }
    val albums = remember(t) {
        t.albums.distinctBy { it.id }.sortedWith(compareByDescending<Album> { a -> a.tracks.sumOf { (Store.songPlays[it.key] ?: 0) + it.plays } }.thenByDescending { it.added })
    }
    val queue = Collection(ref, Kind.Playlist, t.title, "Playlist • ${Lib.me}", Lib.me, Art.One(albums.firstOrNull()?.cover), t.color, songs)
    val list = rememberLazyListState()
    val headerPx = with(LocalDensity.current) { 150.dp.toPx() }
    val gone by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / headerPx).coerceIn(0f, 1f) } }

    Box(Modifier.fillMaxSize().background(C.bg)) {
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 190.dp)) {
            item {
                Box(Modifier.fillMaxWidth().height(top + 176.dp).background(Brush.verticalGradient(0f to color, 0.55f to lerp(color, C.bg, 0.35f), 1f to C.bg))) {
                    Txt(t.title, 40f, Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 16.dp), weight = Bold, lines = 2)
                }
            }
            if (artists.isNotEmpty()) item {
                HomeHeader("Top artists")
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(16.dp)) {
                    items(artists) { a ->
                        Column(Modifier.width(140.dp).hold(onLong = { Menus.open = Menu(list = Lib.open(Ref.Artist(a))) }) { open(Ref.Artist(a)) }) {
                            Cover(Lib.cover(a), 140.dp, 70.dp)
                            Spacer(Modifier.height(8.dp))
                            Txt(a, 13.5f, weight = Bold)
                            Txt("Artist", 13f, color = C.sub)
                        }
                    }
                }
            }
            if (songs.isNotEmpty()) {
                item { HomeHeader("Top songs") }
                itemsIndexed(songs.take(10), key = { _, it -> "song/" + it.key }) { i, item -> GenreSong(queue, i, item) }
            }
            if (albums.isNotEmpty()) item {
                HomeHeader("Albums")
                CardRow(albums, open, 165.dp, 16.dp)
            }
        }
        // The bar at the top in the tile's colour, with the name once the big one has gone under it.
        Box(Modifier.fillMaxWidth().height(top + 56.dp).graphicsLayer { alpha = ((gone - 0.6f) / 0.4f).coerceIn(0f, 1f) }.background(lerp(color, Color.Black, 0.3f)))
        Txt(
            t.title, 16f,
            Modifier.padding(top = top + 16.dp, start = 64.dp, end = 64.dp).graphicsLayer { alpha = ((gone - 0.75f) / 0.25f).coerceIn(0f, 1f) },
            weight = Bold,
        )
        Box(
            Modifier.padding(top = top + 5.9.dp, start = 15.8.dp).size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.32f)).label("Back").press(0.9f, onBack),
            contentAlignment = Alignment.Center,
        ) { Icon(G.Back, 19.4.dp) }
    }
}

/** A song in the genre: cover, title and artist, the dots at the right; a tap plays the genre from it. */
@Composable
private fun GenreSong(c: Collection, i: Int, item: Item) {
    val current = Now.from == c.ref && Now.item?.key == item.key
    Row(
        Modifier.fillMaxWidth().height(64.dp).hold(0.98f, onLong = { Menus.open = Menu(item = item, from = c.ref) }) { Now.play(c, i) }.padding(start = 16.dp, end = 9.4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cover(item.album.cover, 48.dp, 2.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) { PlayingBars(11.2.dp); Spacer(Modifier.width(5.dp)) }
                Txt(item.track.title, 16f, color = if (current) C.green else C.text)
            }
            Spacer(Modifier.height(2.dp))
            Txt(item.track.artistLine(), 14f, color = C.sub)
        }
        Box(Modifier.size(48.dp).label("More for ${item.track.title}").press(0.9f) { Menus.open = Menu(item = item, from = c.ref) }, contentAlignment = Alignment.Center) {
            Icon(G.MoreVert, 17.5.dp, C.sub)
        }
    }
}
