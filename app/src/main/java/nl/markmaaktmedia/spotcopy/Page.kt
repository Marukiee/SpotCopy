package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.animateColorAsState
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/**
 * The page for an album, a playlist, a mix or an artist. As on Spotify: the cover shrinks and fades as the list goes up,
 * and a bar in the cover's colour with the title takes its place at the top.
 */
@Composable
fun CollectionScreen(c: Collection, onBack: () -> Unit, open: (Ref) -> Unit) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val header = tintColor(c.tint, 0.46f)
    val list = rememberLazyListState()
    val density = LocalDensity.current
    val headerPx = with(density) { (if (c.kind == Kind.Artist) 320.dp else 290.dp).toPx() }
    // How far the header has gone: 0 at rest, 1 once the title has passed under the bar.
    val gone by remember { derivedStateOf { if (list.firstVisibleItemIndex > 0) 1f else (list.firstVisibleItemScrollOffset / headerPx).coerceIn(0f, 1f) } }
    val playingHere = Now.from == c.ref
    val play = { if (playingHere) Now.toggle() else Now.play(c, 0) }

    Box(Modifier.fillMaxSize().background(C.bg)) {
        LazyColumn(state = list, contentPadding = PaddingValues(bottom = 190.dp)) {
            item {
                if (c.kind == Kind.Artist) ArtistHeader(c, top, gone)
                else Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to header, 1f to C.bg))) {
                    Box(
                        Modifier.fillMaxWidth().padding(top = top + 56.dp, bottom = 20.dp)
                            .graphicsLayer { val s = 1f - gone * 0.25f; scaleX = s; scaleY = s; alpha = (1f - gone * 1.6f).coerceAtLeast(0f); translationY = gone * headerPx * 0.2f },
                        contentAlignment = Alignment.Center,
                    ) {
                        ArtView(c.art, 250.dp, 4.dp, Modifier.shadow(24.dp, RoundedCornerShape(4.dp)))
                    }
                }
            }
            item {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    if (c.kind == Kind.Artist) Spacer(Modifier.height(14.dp))
                    if (c.kind != Kind.Artist) {
                        Txt(c.title, 24f, weight = Bold, lines = 2)
                        Spacer(Modifier.height(10.dp))
                        Row(Modifier.press(0.97f) { if (c.kind == Kind.Album) open(Ref.Artist(c.owner)) }, verticalAlignment = Alignment.CenterVertically) {
                            OwnerMark(c, 24.dp)
                            Spacer(Modifier.width(8.dp))
                            Txt(c.owner, 13.5f, weight = Bold)
                        }
                        Spacer(Modifier.height(6.dp))
                    }
                    Txt(meta(c), 13f, color = C.sub)
                    Row(Modifier.padding(top = 6.dp).fillMaxWidth().height(64.dp), verticalAlignment = Alignment.CenterVertically) {
                        when (c.kind) {
                            Kind.Artist -> {
                                var following by remember { mutableStateOf(true) }
                                OutlinePill(if (following) "Following" else "Follow") { following = !following }
                            }
                            Kind.Album -> {
                                var saved by remember { mutableStateOf(true) }
                                Box(Modifier.size(40.dp).press(0.9f) { saved = !saved }, contentAlignment = Alignment.Center) {
                                    if (saved) Icon(G.Check, 26.dp, C.green, back = C.bg) else Icon(G.AddCircle, 26.dp, C.sub)
                                }
                            }
                            Kind.Playlist -> {}
                        }
                        if (c.kind != Kind.Artist) {
                            Spacer(Modifier.width(14.dp))
                            Icon(G.Download, 26.dp, if (c.local) C.green else C.sub)
                        }
                        Spacer(Modifier.width(8.dp))
                        Box(Modifier.size(40.dp).label("More").press(0.9f) { Menus.open = Menu(list = c) }, contentAlignment = Alignment.Center) { Icon(G.More, 22.dp, C.sub) }
                        Spacer(Modifier.weight(1f))
                        Box(Modifier.size(44.dp).label("Shuffle").press(0.9f) { if (playingHere) Now.toggleShuffle() else Now.play(c, -1, shuffled = true) }, contentAlignment = Alignment.Center) {
                            Icon(G.Shuffle, 24.dp, if (Now.shuffle && playingHere) C.green else C.sub)
                        }
                        Spacer(Modifier.width(8.dp))
                        GreenPlay(56.dp, playing = playingHere && Now.playing, onClick = play)
                    }
                    if (c.kind == Kind.Artist) Txt("Popular", 22f, Modifier.padding(top = 12.dp, bottom = 6.dp), weight = Bold)
                }
            }
            if (c.items.isEmpty()) item {
                Column(Modifier.fillMaxWidth().padding(top = 32.dp, start = 32.dp, end = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Txt(if (c.ref == Ref.Liked) "Songs you like show up here" else "Nothing in here yet", 18f, weight = Bold, align = androidx.compose.ui.text.style.TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Txt(
                        if (c.ref == Ref.Liked) "Tap the plus beside a song to save it." else "Add songs with the three dots beside any song, or by holding it.",
                        14f, color = C.sub, lines = 3, align = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }
            }
            itemsIndexed(if (c.kind == Kind.Artist) c.items.take(10) else c.items) { i, item -> TrackRow(c, i, item) }
        }
        // The bar at the top: the back arrow always, the colour and the title once the header has gone.
        Box(Modifier.fillMaxWidth().height(top + 56.dp).graphicsLayer { alpha = ((gone - 0.6f) / 0.4f).coerceIn(0f, 1f) }.background(tintColor(c.tint, 0.3f)))
        Row(Modifier.padding(top = top, start = 8.dp, end = 16.dp).height(56.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(Color.Black.copy(alpha = if (c.kind == Kind.Artist) 0.3f * (1f - gone) else 0f)).label("Back").press(0.9f, onBack), contentAlignment = Alignment.Center) {
                Icon(G.Back, 22.dp)
            }
            Spacer(Modifier.width(10.dp))
            Txt(c.title, 16f, Modifier.weight(1f).graphicsLayer { alpha = ((gone - 0.75f) / 0.25f).coerceIn(0f, 1f) }, weight = Bold)
        }
    }
}

private fun meta(c: Collection) = when (c.kind) {
    Kind.Album -> listOf("Album", c.album!!.year, if (c.local) "On this phone" else "Navidrome").filter { it.isNotEmpty() }.joinToString(" • ")
    Kind.Playlist -> "${c.items.size} songs • ${hours(c.minutes)}"
    Kind.Artist -> "${c.items.size} songs • " + if (c.local) "On this phone" else "Navidrome"
}

private fun hours(min: Int) = if (min >= 60) "${min / 60} h ${min % 60} min" else "$min min"

/** The artist's own header: the picture over the full width, the name big across its bottom. */
@Composable
private fun ArtistHeader(c: Collection, top: androidx.compose.ui.unit.Dp, gone: Float) {
    BoxWithConstraints(Modifier.fillMaxWidth().height(320.dp + top)) {
        coil.compose.AsyncImage(
            c.items.firstOrNull()?.album?.cover, null,
            Modifier.fillMaxSize().background(C.tile).graphicsLayer { alpha = 1f - gone * 0.8f },
            contentScale = ContentScale.Crop,
        )
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to Color.Black.copy(alpha = 0.45f), 0.22f to Color.Transparent, 0.5f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.75f))))
        Txt(c.title, 46f, Modifier.align(Alignment.BottomStart).padding(start = 16.dp, end = 16.dp, bottom = 14.dp), weight = Black, lines = 2)
    }
}

@Composable
private fun TrackRow(c: Collection, i: Int, item: Item) {
    val current = Now.from == c.ref && Now.item?.key == item.key
    Row(
        Modifier.fillMaxWidth().hold(0.98f, onLong = { Menus.open = Menu(item = item, from = c.ref) }) { Now.play(c, i) }.padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (c.kind == Kind.Artist) {
            Txt("${i + 1}", 15f, Modifier.width(26.dp), color = if (current) C.green else C.sub)
        }
        if (c.kind != Kind.Album) {
            Cover(item.album.cover, 48.dp, 2.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (current) { PlayingBars(12.dp); Spacer(Modifier.width(8.dp)) }
                Txt(item.track.title, 16f, color = if (current) C.green else C.text, weight = Medium)
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (item.album.local) { Icon(G.Download, 13.dp, C.green); Spacer(Modifier.width(6.dp)) }
                Txt(if (c.kind == Kind.Artist) item.album.title else item.track.artistLine(), 13.5f, color = C.sub)
            }
        }
        Box(Modifier.size(40.dp).label("More for ${item.track.title}").press(0.9f) { Menus.open = Menu(item = item, from = c.ref) }, contentAlignment = Alignment.Center) { Icon(G.MoreVert, 18.dp, C.sub) }
    }
}
