package nl.markmaaktmedia.spotcopy

import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Now playing. Pull it down from the top, or tap the arrow, to put it away again. */
@Composable
fun PlayerScreen(onClose: () -> Unit, onDevices: () -> Unit) {
    val item = Now.item
    val album = item.album
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val tint by animateColorAsState(tintColor(album.tint, 0.5f, 0.45f), tween(500), label = "tint")
    val deep by animateColorAsState(tintColor(album.tint, 0.2f, 0.4f), tween(500), label = "deep")
    val card by animateColorAsState(tintColor(album.tint, 0.34f, 0.45f), tween(500), label = "card")
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var drag by remember { mutableFloatStateOf(0f) }
    val pull = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0 && drag > 0) {
                    val used = maxOf(available.y, -drag)
                    drag += used
                    return Offset(0f, used)
                }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0 && source == NestedScrollSource.UserInput) {
                    drag += available.y
                    return Offset(0f, available.y)
                }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (drag <= 0f) return Velocity.Zero
                if (drag > 260f || available.y > 1800f) onClose() else animate(drag, 0f, animationSpec = tween(220)) { v, _ -> drag = v }
                return available
            }
        }
    }

    Box(
        Modifier.fillMaxSize().graphicsLayer { translationY = drag }
            .background(Brush.verticalGradient(0f to tint, 0.7f to deep, 1f to deep)).tap()
            .nestedScroll(pull),
    ) {
        Column(Modifier.verticalScroll(scroll).padding(top = top).padding(horizontal = 24.dp)) {
            Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).press(0.9f, onClose), contentAlignment = Alignment.CenterStart) { Icon(G.Down, 24.dp) }
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    val from = Lib.open(Now.from)
                    Txt("PLAYING FROM ${from.kind.name.uppercase()}", 10.5f, spacing = 1f, align = TextAlign.Center, weight = Medium)
                    Txt(from.title, 13f, weight = Bold, align = TextAlign.Center)
                }
                Box(Modifier.size(40.dp), contentAlignment = Alignment.CenterEnd) { Icon(G.MoreVert, 20.dp) }
            }
            Spacer(Modifier.height(36.dp))
            androidx.compose.foundation.Image(
                painterResource(album.cover), null,
                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop,
            )
            Spacer(Modifier.height(40.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt(item.track.title, 22f, weight = Bold)
                    Spacer(Modifier.height(2.dp))
                    Txt(item.track.artistLine(), 16f, color = Color.White.copy(alpha = 0.7f))
                }
                LikeButton(item, 28.dp, tint, Modifier.offset(x = 10.dp))
            }
            Spacer(Modifier.height(14.dp))
            Seek()
            Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
                Txt(duration((Now.position * item.track.seconds).toInt()), 11.5f, Modifier.weight(1f), color = Color.White.copy(alpha = 0.7f))
                Txt(duration(item.track.seconds), 11.5f, color = Color.White.copy(alpha = 0.7f))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 6.dp).height(80.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Toggle(G.Shuffle, Now.shuffle) { Now.shuffle = !Now.shuffle }
                Box(Modifier.size(52.dp).press(0.9f) { Now.previous() }, contentAlignment = Alignment.Center) { Icon(G.Prev, 30.dp) }
                Box(Modifier.size(68.dp).clip(CircleShape).background(Color.White).press(0.94f) { Now.playing = !Now.playing }, contentAlignment = Alignment.Center) {
                    if (Now.playing) Icon(G.Pause, 26.dp, Color.Black) else Icon(G.Play, 26.dp, Color.Black, Modifier.padding(start = 3.dp))
                }
                Box(Modifier.size(52.dp).press(0.9f) { Now.next() }, contentAlignment = Alignment.Center) { Icon(G.Next, 30.dp) }
                Toggle(G.Loop, Now.loop) { Now.loop = !Now.loop }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp).height(44.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).height(44.dp).press(0.97f, onDevices), verticalAlignment = Alignment.CenterVertically) {
                    if (Now.onPhone) Icon(G.Connect, 20.dp, C.text)
                    else {
                        Icon(G.Speaker, 16.dp, C.green)
                        Spacer(Modifier.width(8.dp))
                        Txt(Now.device.uppercase(), 11.5f, color = C.green, weight = Bold, spacing = 1f)
                    }
                }
                Box(
                    Modifier.size(44.dp).press(0.9f) {
                        val text = "${item.track.title} by ${item.track.artistLine()}"
                        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
                    },
                    contentAlignment = Alignment.Center,
                ) { Icon(G.Share, 20.dp, back = deep) }
                Box(Modifier.size(44.dp).press(0.9f) { scope.launch { scroll.animateScrollTo(scroll.maxValue) } }, contentAlignment = Alignment.CenterEnd) {
                    Icon(G.Queue, 20.dp)
                }
            }
            Spacer(Modifier.height(28.dp))
            // Next in queue: the songs after this one, as Spotify's card under the controls.
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(card).padding(16.dp)) {
                Txt("Next in queue", 16f, weight = Bold)
                Spacer(Modifier.height(10.dp))
                val next = (1..4).map { (Now.index + it) % Now.queue.size }.distinct().filter { it != Now.index }
                next.forEach { i ->
                    val n = Now.queue[i]
                    Row(Modifier.fillMaxWidth().press(0.98f) { Now.index = i; Now.position = 0f }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Cover(n.album.cover, 44.dp, 3.dp)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Txt(n.track.title, 15f, weight = Medium)
                            Txt(n.track.artistLine(), 13f, color = Color.White.copy(alpha = 0.7f))
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp + bottom))
        }
    }
}

/** Shuffle and repeat: green with a dot under it when on. */
@Composable
private fun Toggle(icon: G, on: Boolean, onClick: () -> Unit) {
    Column(Modifier.size(48.dp).press(0.9f, onClick), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Spacer(Modifier.height(8.dp))
        Icon(icon, 24.dp, if (on) C.green else Color.White)
        Box(Modifier.padding(top = 4.dp).size(4.dp).clip(CircleShape).background(if (on) C.green else Color.Transparent))
    }
}

/** The position line: tap or drag along it to go elsewhere in the song. */
@Composable
private fun Seek() {
    Box(
        Modifier.fillMaxWidth().height(24.dp)
            .pointerInput(Unit) { detectTapGestures { Now.position = (it.x / size.width).coerceIn(0f, 1f) } }
            .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> Now.position = (change.position.x / size.width).coerceIn(0f, 1f) } },
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(Modifier.fillMaxWidth().height(4.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
        Box(Modifier.fillMaxWidth(Now.position.coerceIn(0.005f, 1f)).height(4.dp).clip(CircleShape).background(Color.White))
        Box(Modifier.fillMaxWidth(Now.position.coerceIn(0.005f, 1f)), contentAlignment = Alignment.CenterEnd) {
            Box(Modifier.offset(x = 6.dp).size(12.dp).clip(CircleShape).background(Color.White))
        }
    }
}
