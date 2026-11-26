package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** True with the phone on its side: Spotify's layout with the tabs and the mini player in a rail on the left. */
val LocalWide = compositionLocalOf { false }

/** The rail's width, measured on Spotify (594 px at 420 dpi). */
val RailWidth = 226.dp
private val RailColor = Color(0xFF181818)

/**
 * Spotify's rail with the phone on its side: Home, Search and Your Library on top (icon at 14 dp, label at 44 dp,
 * white and bold when chosen), and the mini player at the bottom: a thin progress line, cover, song and the plus,
 * and under it Connect, a white play button and next. Tapping the cover opens the player, the song its album.
 */
@Composable
fun Rail(tab: Int, onTab: (Int) -> Unit, onOpenPlayer: () -> Unit, onDevices: () -> Unit, open: (Ref) -> Unit, modifier: Modifier = Modifier) {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(modifier.fillMaxHeight().width(RailWidth).background(RailColor).tap().padding(top = top)) {
        RailItem(if (tab == 0) G.HomeOn else G.Home, "Home", tab == 0, 21.dp) { onTab(0) }
        RailItem(if (tab == 1) G.SearchOn else G.Search, "Search", tab == 1, 21.3.dp) { onTab(1) }
        RailItem(if (tab == 2) G.LibraryOn else G.Library, "Your Library", tab == 2, 20.2.dp) { onTab(2) }
        Spacer(Modifier.weight(1f))
        val item = Now.item
        if (item != null) {
            Box(Modifier.fillMaxWidth().height(1.9.dp).background(Color(0xFF303030))) {
                Box(Modifier.fillMaxWidth(Now.position.coerceIn(0f, 1f)).height(1.9.dp).background(Color.White))
            }
            Row(Modifier.fillMaxWidth().height(55.dp), verticalAlignment = Alignment.CenterVertically) {
                Cover(item.album.cover, 55.dp, 0.dp, Modifier.label("Open player").press(0.96f, onOpenPlayer))
                Column(Modifier.weight(1f).padding(start = 7.dp).press(0.98f) { open(Ref.AlbumOf(item.album.id)) }) {
                    Txt(item.track.title, 13.5f, weight = Bold)
                    Txt(item.track.artistLine(), 13f, color = C.sub)
                }
                LikeButton(item, 21.7.dp, back = RailColor, box = 56.dp)
            }
            Row(Modifier.fillMaxWidth().padding(top = 7.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.padding(start = 8.dp).size(48.dp).label("Connect to a device").press(0.9f, onDevices), contentAlignment = Alignment.Center) {
                    Icon(G.Connect, 17.dp, if (Sonos.active != null) C.green else Color.White, back = RailColor)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.size(40.dp).clip(CircleShape).background(Color.White).label(if (Now.playing) "Pause" else "Play").press(0.92f) { Now.toggle() }, contentAlignment = Alignment.Center) {
                    if (Now.playing) Icon(G.Pause, 13.dp, Color.Black, back = Color.White) else Icon(G.Play, 12.5.dp, Color.Black, Modifier.padding(start = 2.dp), back = Color.White)
                }
                Spacer(Modifier.weight(1f))
                Box(Modifier.padding(end = 8.dp).size(48.dp).label("Next").press(0.9f) { Now.next() }, contentAlignment = Alignment.Center) { Icon(G.Next, 18.dp, back = RailColor) }
            }
            Spacer(Modifier.height(12.dp + bottom))
        }
    }
}

@Composable
private fun RailItem(icon: G, label: String, selected: Boolean, size: Dp, onClick: () -> Unit) {
    val color = if (selected) Color.White else C.sub
    Row(Modifier.fillMaxWidth().height(48.dp).label(label).press(0.98f, onClick).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(30.dp)) { Icon(icon, size, color, back = RailColor) }
        Txt(label, 14f, color = color, weight = if (selected) Bold else Medium)
    }
}
