package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The page for an album, a playlist, a mix or an artist, at Spotify's measures (dp under the status bar, taken from
 * screenshots at the same density). The cover shrinks and fades as the list goes up, and a bar in the cover's colour
 * with the title takes its place; the back and more buttons stay put on their dark rounds.
 */
@Composable
fun CollectionScreen(c: Collection, onBack: () -> Unit, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val header = tintColor(c.tint, 0.46f)
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val headerPx = with(density) { (if (c.kind == Kind.Artist) 320.dp else 266.dp).toPx() }
    // How far the header has gone: 0 at rest, 1 once the title has passed under the bar.
    val gone by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / headerPx).coerceIn(0f, 1f) } }
    val playingHere = Now.from == c.ref
    val play = { if (playingHere) Now.toggle() else Now.play(c, 0) }
    val shuffle = { if (playingHere) Now.toggleShuffle() else Now.play(c, -1, shuffled = true) }

    Box(Modifier.fillMaxSize().background(C.bg)) {
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 190.dp)) {
            if (c.kind == Kind.Artist) artistPage(c, top, { gone }, playingHere, play, shuffle, open)
            else {
                item {
                    Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to header, 1f to C.bg))) {
                        Box(
                            Modifier.fillMaxWidth().padding(top = top + 18.7.dp)
                                .graphicsLayer { val s = 1f - gone * 0.25f; scaleX = s; scaleY = s; alpha = (1f - gone * 1.6f).coerceAtLeast(0f); translationY = gone * headerPx * 0.2f },
                            contentAlignment = Alignment.TopCenter,
                        ) { ArtView(c.art, 247.6.dp, 4.dp, Modifier.shadow(24.dp, RoundedCornerShape(4.dp))) }
                    }
                }
                item { CollectionHead(c, playingHere, play, shuffle, open) }
                if (c.items.isEmpty()) item { EmptyList(c) }
                itemsIndexed(c.items, key = { i, it -> "$i/${it.key}" }) { i, item -> TrackRow(c, i, item) }
            }
        }
        // The bar at the top: the colour and the title once the header has gone.
        Box(Modifier.fillMaxWidth().height(top + 56.dp).graphicsLayer { alpha = ((gone - 0.6f) / 0.4f).coerceIn(0f, 1f) }.background(tintColor(c.tint, 0.3f)))
        Txt(
            c.title, 16f,
            Modifier.padding(top = top + 16.dp, start = 64.dp, end = 64.dp).graphicsLayer { alpha = ((gone - 0.75f) / 0.25f).coerceIn(0f, 1f) },
            weight = Bold,
        )
        // Back and more on dark rounds, 40 dp, centred 25.9 dp under the status bar, as on Spotify.
        RoundButton(G.Back, 19.4.dp, "Back", Modifier.padding(top = top + 5.9.dp, start = 15.8.dp), onBack)
        RoundButton(G.MoreVert, 17.5.dp, "More", Modifier.align(Alignment.TopEnd).padding(top = top + 5.9.dp, end = 16.2.dp)) { Menus.open = Menu(list = c) }
    }
}

@Composable
private fun RoundButton(icon: G, height: Dp, label: String, modifier: Modifier, onClick: () -> Unit) {
    Box(modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.32f)).label(label).press(0.9f, onClick), contentAlignment = Alignment.Center) {
        Icon(icon, height)
    }
}

/** Title, owner, the line under it and the action row, at the measured places. */
@Composable
private fun CollectionHead(c: Collection, playingHere: Boolean, play: () -> Unit, shuffle: () -> Unit, open: (Ref) -> Unit) {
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
        Row(Modifier.fillMaxWidth().padding(end = 12.2.dp).height(52.2.dp), verticalAlignment = Alignment.CenterVertically) {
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
                // Green when every song is on this phone; grey when it streams from Navidrome.
                Box(Modifier.size(48.4.dp).label(if (c.local) "On this phone" else "Streams from Navidrome"), contentAlignment = Alignment.Center) {
                    if (c.local) Icon(G.Downloaded, 22.5.dp, C.green, back = C.bg) else Icon(G.Download, 22.5.dp, C.sub)
                }
                Box(
                    Modifier.size(48.4.dp).label("Share").press(0.9f) { share(context, if (c.kind == Kind.Album) "${c.title} by ${c.owner}" else c.title) },
                    contentAlignment = Alignment.Center,
                ) { Icon(G.Share, 20.2.dp, C.sub) }
            }
            Spacer(Modifier.weight(1f))
            if (c.items.isNotEmpty()) {
                ShuffleButton(Now.shuffle && playingHere, shuffle)
                GreenPlay(52.2.dp, playing = playingHere && Now.playing, onClick = play)
            }
        }
    }
}

private fun meta(c: Collection) = when (c.kind) {
    Kind.Album -> listOf("Album", c.album!!.year, if (c.local) "On this phone" else "Navidrome").filter { it.isNotEmpty() }.joinToString(" • ")
    Kind.Playlist -> "${Lib.songs(c.items.size)} • ${hours(c.minutes)}"
    Kind.Artist -> plays(c.items.sumOf { playsOf(it) }) + " plays"
}

private fun hours(min: Int) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

/** How often a song was played: on the server (Navidrome counts it) plus here. */
fun playsOf(item: Item) = item.track.plays + (Store.songPlays[item.key] ?: 0)

fun plays(n: Int) = "%,d".format(n).replace(',', '.')

@Composable
private fun EmptyList(c: Collection) {
    Column(Modifier.fillMaxWidth().padding(top = 32.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Txt(if (c.ref == Ref.Liked) "Songs you like show up here" else "Nothing in here yet", 18f, weight = Bold, align = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Txt(
            if (c.ref == Ref.Liked) "Tap the plus beside a song to save it." else "Add songs with the three dots beside any song, or by holding it.",
            14f, color = C.sub, lines = 3, align = TextAlign.Center,
        )
    }
}

/**
 * The artist page, with only what is useful for your own music: the most played songs with their play counts,
 * the albums, and your playlists the artist is in. No follow, no events, no about.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.artistPage(
    c: Collection, top: Dp, gone: () -> Float, playingHere: Boolean, play: () -> Unit, shuffle: () -> Unit, open: (Ref) -> Unit,
) {
    item { ArtistHeader(c, top, gone) }
    item {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(12.dp))
            Txt(meta(c), 14f, color = C.sub)
            Row(Modifier.fillMaxWidth().padding(top = 4.dp).height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.offset(x = (-12).dp).size(48.dp).label("More").press(0.9f) { Menus.open = Menu(list = c) }, contentAlignment = Alignment.Center) {
                    Icon(G.MoreVert, 17.5.dp, C.sub)
                }
                Spacer(Modifier.weight(1f))
                ShuffleButton(Now.shuffle && playingHere, shuffle)
                GreenPlay(52.2.dp, playing = playingHere && Now.playing, onClick = play)
            }
            Txt("Popular", 22f, Modifier.padding(top = 8.dp, bottom = 8.dp), weight = Bold)
        }
    }
    item {
        var more by remember(c.ref) { mutableStateOf(false) }
        val popular = c.items.withIndex().sortedByDescending { playsOf(it.value) }
        Column {
            popular.take(if (more) 10 else 5).forEachIndexed { n, (i, item) -> TrackRow(c, i, item, number = n + 1) }
            if (popular.size > 5) Txt(
                if (more) "Show less" else "See more", 14f,
                Modifier.padding(start = 16.dp, top = 8.dp, bottom = 8.dp).press(0.95f) { more = !more }, color = C.sub, weight = Bold,
            )
        }
    }
    item {
        val albums = Lib.albumsBy(c.title).sortedByDescending { it.year }
        if (albums.isNotEmpty()) {
            SectionTitle("Discography")
            CollectionRow(albums.map { a -> Lib.open(Ref.AlbumOf(a.id)).copy(subtitle = listOf(a.year, "Album").filter { it.isNotEmpty() }.joinToString(" • ")) }, open)
        }
    }
    // Appears on: your own playlists with songs by this artist.
    item {
        val mine = Lists.yours().map { Lib.open(Ref.Playlist(it.first)) }.filter { p -> p.items.any { it.album.artist == c.title || it.track.artist.contains(c.title) } }
        if (mine.isNotEmpty()) {
            SectionTitle("Appears on")
            CollectionRow(mine, open)
        }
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
private fun TrackRow(c: Collection, i: Int, item: Item, number: Int? = null) {
    val current = Now.from == c.ref && Now.item?.key == item.key
    // Swipe right to add the song to the queue, as in Spotify.
    Swipe(toRight = true, color = C.green, icon = G.AddQueue, iconColor = Color.Black, back = C.bg, onSwipe = { Now.addToQueue(listOf(item)); Toast.show("Added to queue") }) {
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
                if (current) { PlayingBars(12.dp); Spacer(Modifier.width(8.dp)) }
                Txt(item.track.title, 16f, color = if (current) C.green else C.text, weight = Medium)
            }
            Spacer(Modifier.height(2.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                val under = if (number != null) playsOf(item).takeIf { it > 0 }?.let { plays(it) } ?: item.album.title else item.track.artistLine()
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
