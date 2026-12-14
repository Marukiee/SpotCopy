package nl.markmaaktmedia.spotcopy

import androidx.compose.foundation.gestures.draggable

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp

/**
 * Now playing, laid out as Spotify Android on a phone of the same density (positions in dp under the status bar,
 * measured on screenshots). Pull it down from the top, or tap the arrow, to put it away again.
 */
@Composable
fun PlayerScreen(
    onClose: () -> Unit, onDevices: () -> Unit, onQueue: () -> Unit, onLyrics: () -> Unit,
    pulled: () -> Boolean, onPull: (Float) -> Unit, onRelease: (Float) -> Unit, open: (Ref) -> Unit,
) {
    val item = Now.item ?: return
    val album = item.album
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val bottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val tint by animateColorAsState(tintColor(album.tint, 0.42f, 0.5f), tween(500), label = "tint")
    val deep by animateColorAsState(tintColor(album.tint, 0.16f, 0.45f), tween(500), label = "deep")
    val card by animateColorAsState(tintColor(album.tint, 0.5f, 0.5f), tween(500), label = "card")
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val words = (Lyrics.of(item) as? Lyrics.State.Found)?.words
    // Only a new line builds the player again, not every tick of the position (four a second while playing): that made
    // the lyrics page hitch as it grew out of the card (Mark, 2026-12-12).
    val line by remember(words) { derivedStateOf { words?.takeIf { it.synced }?.lines?.lastOrNull { it.ms <= Now.millis + 300 }?.text?.takeIf { it.isNotBlank() } } }
    // Past the controls, a bar with the song and a play button takes the top, as on Spotify.
    val compact by remember { derivedStateOf { scroll.value > with(density) { 640.dp.toPx() } } }
    // Where the finger has the position line, so the time and the knob follow it as on Spotify.
    val seek = rememberSeekFinger(item)
    val shownMs = seek.ms

    // Pulled down from the top, the whole player follows the finger; let go and it goes down or back up.
    val pull = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < 0 && pulled()) { onPull(available.y); return Offset(0f, available.y) }
                return Offset.Zero
            }

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (available.y > 0 && source == NestedScrollSource.UserInput) { onPull(available.y); return Offset(0f, available.y) }
                return Offset.Zero
            }

            override suspend fun onPreFling(available: Velocity): Velocity {
                if (!pulled()) return Velocity.Zero
                onRelease(available.y)
                return available
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to tint, 0.55f to deep, 1f to deep)).tap().nestedScroll(pull)) {
        // No stretch at the top: a pull down there moves the whole player instead.
        CompositionLocalProvider(LocalOverscrollFactory provides null) {
            Column(Modifier.verticalScroll(scroll).padding(top = top)) {
                // Top bar: the arrow and the dots centred 36 dp down.
                Box(Modifier.fillMaxWidth().height(67.8.dp)) {
                    Box(Modifier.padding(start = 8.dp, top = 15.dp).size(42.dp).label("Close player").press(0.9f, onClose), contentAlignment = Alignment.Center) {
                        Icon(G.Down, 11.dp)
                    }
                    // A taken-over speaker plays from its own queue (or Spotify, the radio, the TV), not from a list of yours.
                    val from = if (Follow.on) null else Now.from?.let(Lib::find)
                    Column(
                        Modifier.align(Alignment.TopCenter).padding(top = 20.dp, start = 64.dp, end = 64.dp).press(0.97f) { from?.let { open(it.ref) } },
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Txt(if (Follow.on) "Playing from" else if (from == null) "Playing" else if (from.ref is Ref.Search) "Playing from search" else "Playing from ${from.kind.name.lowercase().replaceFirstChar { it.uppercase() }}", 11f, align = TextAlign.Center)
                        Txt(if (Follow.on) Follow.source else from?.title ?: album.title, 12.5f, weight = Bold, align = TextAlign.Center)
                    }
                    // A song of the speaker's that isn't yours has no menu (nothing to save, share or go to).
                    if (!item.fromSpeaker) Box(
                        Modifier.align(Alignment.TopEnd).padding(end = 12.dp, top = 13.dp).size(42.dp).label("More")
                            .press(0.9f) { Menus.open = Menu(item = Now.item, from = Now.from, player = true) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(G.MoreVert, 19.8.dp) }
                }
                // The cover: 348.6 dp with the line being sung under it when the song has synced lyrics (and the line is on),
                // else the full width and lower, centred between the top bar and the title. The title stays where it is.
                // While the lyrics are still being looked up it keeps the size it had, and any change glides.
                val looking = Lyrics.of(item) == Lyrics.State.Looking
                val held = remember { booleanArrayOf(false) }
                if (!looking) held[0] = words?.synced == true && LyricLine.on
                val withLine = held[0]
                val side by androidx.compose.animation.core.animateDpAsState(if (withLine) 31.4.dp else 24.dp, tween(300), label = "cover")
                val above by androidx.compose.animation.core.animateDpAsState(if (withLine) 0.dp else 40.8.dp, tween(300), label = "above")
                val lineSpace by androidx.compose.animation.core.animateDpAsState(if (withLine) 112.4.dp else 57.2.dp, tween(300), label = "line")
                Spacer(Modifier.height(above))
                CoverSwipe(side)
                Box(Modifier.fillMaxWidth().height(lineSpace), contentAlignment = Alignment.Center) {
                    if (withLine) LyricTicker(line, item.key)
                }
                // Title and artist, with the like button at the right.
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    // Too long for the line, they run sideways as on Spotify instead of ending in dots.
                    Column(Modifier.weight(1f)) {
                        Marquee(item.track.title, 20f, Modifier.height(26.3.dp).press(0.97f) { open(Ref.AlbumOf(album.id)) }, weight = Bold)
                        Marquee(item.track.artistLine(), 16f, Modifier.height(24.8.dp).press(0.97f) { open(Ref.Artist(album.artist)) }, color = Color.White.copy(alpha = 0.7f))
                    }
                    LikeButton(item, 31.6.dp, tint, box = 50.dp)
                }
                Spacer(Modifier.height(11.9.dp))
                Seek(seek)
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(top = 2.dp)) {
                    Elapsed(Modifier.weight(1f), 11f, Color.White.copy(alpha = 0.7f), shownMs)
                    Txt(duration(item.track.seconds.coerceAtLeast(0)), 11f, color = Color.White.copy(alpha = 0.7f))
                }
                Spacer(Modifier.height(15.2.dp))
                // The controls, at Spotify's own spacing: 42, 35, 50, 29, 68, 29, 50, 35, 42 dp from 16 dp in.
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(68.2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Toggle(G.Shuffle, 22.1f, Now.shuffle, label = "Shuffle") { Now.toggleShuffle() }
                    Spacer(Modifier.weight(35f))
                    Box(Modifier.size(50.dp).label("Previous").press(0.9f) { Now.previous() }, contentAlignment = Alignment.Center) { Icon(G.Prev, 25.5.dp) }
                    Spacer(Modifier.weight(29f))
                    Box(
                        Modifier.size(68.2.dp).clip(CircleShape).background(Color.White).label(if (Now.playing) "Pause" else "Play").press(0.94f) { Now.toggle() },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (Now.playing) Icon(G.Pause, 23.2.dp, Color.Black) else Icon(G.Play, 21.7.dp, Color.Black, Modifier.padding(start = 2.5.dp))
                    }
                    Spacer(Modifier.weight(29f))
                    Box(Modifier.size(50.dp).label("Next").press(0.9f) { Now.next() }, contentAlignment = Alignment.Center) { Icon(G.Next, 25.5.dp) }
                    Spacer(Modifier.weight(35f))
                    Toggle(
                        G.Loop, 22.9f, Now.repeat != androidx.media3.common.Player.REPEAT_MODE_OFF,
                        one = Now.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE, label = "Repeat",
                    ) { Now.cycleRepeat() }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 16.2.dp).height(52.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f).height(48.dp).label("Devices").press(0.97f, onDevices), verticalAlignment = Alignment.CenterVertically) {
                        Spacer(Modifier.width(13.dp))
                        if (Now.onPhone) Icon(G.Connect, 17.1.dp, C.text)
                        else {
                            // Spotify (measured on the Oppo, playing on the MacBook): the device's icon and its name as it is, regular, green.
                            Icon(deviceGlyph(), 16.dp, C.green)
                            Spacer(Modifier.width(8.dp))
                            Txt(Now.device, 12f, color = C.green)
                        }
                    }
                    Box(Modifier.size(52.2.dp).then(if (item.fromSpeaker) Modifier.graphicsLayer { alpha = 0f } else Modifier.label("Share").press(0.9f) { Ask.open = Ask.Kind.Share(key = item.key) }), contentAlignment = Alignment.Center) {
                        Icon(G.Share, 19.4.dp)
                    }
                    Spacer(Modifier.width(7.6.dp))
                    Box(Modifier.size(36.2.dp).label("Queue").press(0.9f, onQueue), contentAlignment = Alignment.Center) { Icon(G.Queue, 17.9.dp) }
                }
                Spacer(Modifier.height(20.dp))
                Column(Modifier.padding(horizontal = 12.dp)) {
                    LyricsCard(item, card, onLyrics)
                    // Up next, as Spotify's card: the next song and a link to the whole queue.
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Color.White.copy(alpha = 0.08f)).padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Txt("Up next", 16f, Modifier.weight(1f), weight = Bold)
                            Txt("Open queue", 13f, Modifier.press(0.95f, onQueue), color = C.green, weight = Bold)
                        }
                        Spacer(Modifier.height(14.dp))
                        val next = Now.upNext.firstOrNull()?.let { Now.queue.getOrNull(it) }
                        if (next == null) Txt(Follow.playsOn ?: "Nothing after this song", 14f, color = Color.White.copy(alpha = 0.7f))
                        else Row(Modifier.fillMaxWidth().press(0.98f) { Now.upNext.firstOrNull()?.let(Now::jump) }, verticalAlignment = Alignment.CenterVertically) {
                            Cover(next.album.cover, 56.dp, 4.dp)
                            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                                Txt(next.track.title, 16f)
                                Txt(next.track.artistLine(), 13.5f, color = Color.White.copy(alpha = 0.7f))
                            }
                        }
                    }
                    // Credits, as Spotify's card under the others: who made the song, from the tags.
                    Spacer(Modifier.height(16.dp))
                    CreditsCard(item, open)
                }
                Spacer(Modifier.height(24.dp + bottom))
            }
        }
        // The compact bar once the controls have scrolled away.
        androidx.compose.animation.AnimatedVisibility(compact, enter = androidx.compose.animation.fadeIn(Motion.fadeIn), exit = androidx.compose.animation.fadeOut(Motion.fadeOut)) {
        // Measured on ref/22-player-3: 71.6 dp under the status bar with the line, title regular 16 sp, artist 14 sp white 70 %.
        Box(Modifier.fillMaxWidth().background(tint).padding(top = top).height(71.6.dp)) {
            Row(Modifier.fillMaxSize().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Marquee(item.track.title, 16f)
                    Marquee(item.track.artistLine(), 14f, color = Color.White.copy(alpha = 0.7f))
                }
                LikeButton(item, 22.5.dp, tint, box = 44.dp)
                Box(Modifier.size(44.dp).label(if (Now.playing) "Pause" else "Play").press(0.9f) { Now.toggle() }, contentAlignment = Alignment.Center) {
                    if (Now.playing) Icon(G.Pause, 17.5.dp) else Icon(G.Play, 16.4.dp)
                }
            }
            // Spotify's thin position line along the bottom of the bar (measured on ref/22-player-3): 2 dp over the
            // whole width, the played part white, the rest white at 10 %.
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth().height(2.dp).background(Color.White.copy(alpha = 0.1f)))
            Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((seek.at ?: Now.position).coerceIn(0f, 1f)).height(2.dp).background(Color.White))
        }
        }
    }
}

/**
 * The line being sung under the cover, as Spotify's: a new line pushes the old one up out of a 94 dp window (175 ms,
 * ease in and out) and slides in from under it (260 ms, slowing down), no fading. Measured on the Oppo at 120 fps.
 * Another song ([song]) is different: the line shown fades away where it stands and nothing scrolls in (Mark).
 */
@Composable
private fun LyricTicker(text: String?, song: String) {
    var shown by remember { mutableStateOf(text) }
    var shownSong by remember { mutableStateOf(song) }
    var leaving by remember { mutableStateOf<String?>(null) }
    val out = remember { androidx.compose.animation.core.Animatable(1f) }
    val come = remember { androidx.compose.animation.core.Animatable(0f) }
    val fade = remember { androidx.compose.animation.core.Animatable(1f) }
    var high by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var highOut by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(text, song) {
        if (song != shownSong) {
            // Started again while it fades (the new song's position came in): it carries on from where the fade is.
            leaving = null
            come.snapTo(0f)
            if (shown != null && !Prefs.reduce) fade.animateTo(0f, tween(200))
            shownSong = song
            shown = text
            // A new song that has a line right at its start lets it come in softly, without moving.
            if (text != null && !Prefs.reduce) { fade.snapTo(0f); fade.animateTo(1f, tween(220)) } else fade.snapTo(1f)
            return@LaunchedEffect
        }
        if (text == shown) return@LaunchedEffect
        // Reduce animations: the new line is simply there.
        if (Prefs.reduce) { leaving = null; shown = text; come.snapTo(0f); return@LaunchedEffect }
        leaving = shown
        shown = text
        out.snapTo(0f); come.snapTo(1f)
        launch { out.animateTo(1f, tween(175, easing = androidx.compose.animation.core.CubicBezierEasing(0.4f, 0f, 0.6f, 1f))) }
        delay(114)
        come.animateTo(0f, tween(260, easing = androidx.compose.animation.core.CubicBezierEasing(0f, 0f, 0.2f, 1f)))
        leaving = null
    }
    val density = LocalDensity.current
    val window = 94.dp
    Box(Modifier.fillMaxWidth().height(window).clipToBounds(), contentAlignment = Alignment.CenterStart) {
        val half = with(density) { window.toPx() / 2f }
        leaving?.let { l ->
            Txt(
                l, 16f, Modifier.fillMaxWidth().padding(horizontal = 24.dp).onSizeChanged { highOut = it.height }
                    .graphicsLayer { translationY = -(half + highOut / 2f) * out.value },
                weight = Bold, lines = 2,
            )
        }
        if (shown != null) Txt(
            shown!!, 16f, Modifier.fillMaxWidth().padding(horizontal = 24.dp).onSizeChanged { high = it.height }
                .graphicsLayer { translationY = (half + high / 2f) * come.value; alpha = fade.value },
            weight = Bold, lines = 2,
        )
    }
}

/**
 * The cover, as Spotify's: swipe it sideways to skip. It follows the finger with the next and the previous cover beside
 * it; let go past a quarter of the way (or flick) and it slides on and that song plays, else it springs back. Where
 * there is no song on that side it only gives a little.
 */
@Composable
private fun CoverSwipe(side: androidx.compose.ui.unit.Dp) {
    val item = Now.item ?: return
    val prev = Now.queue.getOrNull(Now.prevIndex)
    val next = Now.upNext.firstOrNull()?.let { Now.queue.getOrNull(it) }
    val hasPrev by androidx.compose.runtime.rememberUpdatedState(prev != null)
    val hasNext by androidx.compose.runtime.rememberUpdatedState(next != null)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var dx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var job by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var w by remember { androidx.compose.runtime.mutableIntStateOf(1) }
    val gap = with(LocalDensity.current) { (side * 2 - 8.dp).coerceAtLeast(16.dp).toPx() }
    // The song the offset belongs to: once another song plays, the covers stand still in the same frame (else the
    // song after the new one showed in the middle for a frame, and the cover seemed to jump).
    var owner by remember { mutableStateOf(item.key) }
    val shift = if (owner == item.key) dx else 0f
    LaunchedEffect(item.key) { job?.cancel(); dx = 0f; owner = item.key }
    fun settle(v: Float) {
        val step = w + gap
        job?.cancel()
        job = scope.launch {
            when {
                (dx < -w * 0.25f || v < -1200f) && hasNext -> { androidx.compose.animation.core.animate(dx, -step, animationSpec = tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { a, _ -> dx = a }; Now.next() }
                (dx > w * 0.25f || v > 1200f) && hasPrev -> { androidx.compose.animation.core.animate(dx, step, animationSpec = tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)) { a, _ -> dx = a }; Now.previousTrack() }
                else -> androidx.compose.animation.core.animate(dx, 0f, animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.8f, stiffness = 500f)) { a, _ -> dx = a }
            }
        }
    }
    val drag = androidx.compose.foundation.gestures.rememberDraggableState { d ->
        job?.cancel()
        owner = Now.item?.key ?: owner
        val toward = dx + d
        dx += if ((toward < 0 && hasNext) || (toward > 0 && hasPrev)) d else d * 0.3f
    }
    Box(
        Modifier.fillMaxWidth().padding(horizontal = side).aspectRatio(1f).onSizeChanged { w = it.width }
            .draggable(drag, androidx.compose.foundation.gestures.Orientation.Horizontal, onDragStopped = { v -> settle(v) }),
    ) {
        val context = androidx.compose.ui.platform.LocalContext.current
        // Each cover keeps its own image as it moves from beside to the middle (keyed by song), and without crossfade.
        @Composable fun cover(i: Item?, at: Float) {
            if (i == null) return
            androidx.compose.runtime.key(i.key) {
                coil.compose.AsyncImage(
                    remember(i.album.cover) { coil.request.ImageRequest.Builder(context).data(i.album.cover).crossfade(false).build() }, null,
                    Modifier.fillMaxSize().graphicsLayer { translationX = at }.clip(RoundedCornerShape(8.dp)).background(C.tile), contentScale = ContentScale.Crop,
                )
            }
        }
        val step = w + gap
        if (shift > 0f) cover(prev, shift - step)
        if (shift < 0f) cover(next, shift + step)
        cover(item, shift)
    }
}

/** Shuffle and repeat: green with a dot under it when on. */
@Composable
private fun Toggle(icon: G, height: Float, on: Boolean, one: Boolean = false, label: String, onClick: () -> Unit) {
    Box(Modifier.size(42.dp).label(label).press(0.9f, onClick), contentAlignment = Alignment.Center) {
        Box {
            Icon(icon, height.dp, if (on) C.green else Color.White)
            // Repeat one: a small 1 on the loop, as Spotify marks it.
            if (one) Box(Modifier.align(Alignment.TopEnd).offset(x = 5.dp, y = (-5).dp).size(13.dp).clip(CircleShape).background(C.green), contentAlignment = Alignment.Center) {
                Txt("1", 9f, color = Color.Black, weight = Bold)
            }
        }
        if (on) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 1.dp).size(4.dp).clip(CircleShape).background(C.green))
    }
}

/**
 * The time played so far, in a part of its own that is built again once a second: read in the player or the lyrics
 * page itself, every tick of the position built the whole page again.
 */
@Composable
fun Elapsed(modifier: Modifier, size: Float, color: Color, ms: () -> Long) {
    val now by androidx.compose.runtime.rememberUpdatedState(ms)
    val seconds by remember { derivedStateOf { (now() / 1000).toInt() } }
    Txt(duration(seconds), size, modifier, color = color)
}

/**
 * Where the finger has the position line ([at], a share of the song), so the time and the knob follow it. Kept a moment
 * after letting go, until the player has caught up (a Sonos takes a while), so they don't jump back first.
 */
class SeekFinger(private val seconds: () -> Int) {
    var at by mutableStateOf<Float?>(null)
    internal var dropped by androidx.compose.runtime.mutableIntStateOf(0)
    /** The time to show: where the finger has the line, or else where the song is. */
    val ms: () -> Long = { at?.let { (it * seconds() * 1000).toLong() } ?: Now.millis }
}

/** A [SeekFinger] for [item]'s position line; the page that holds it isn't built again as the finger moves or lets go. */
@Composable
fun rememberSeekFinger(item: Item): SeekFinger {
    val seconds by androidx.compose.runtime.rememberUpdatedState(item.track.seconds)
    val finger = remember { SeekFinger { seconds } }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.snapshotFlow { finger.dropped }.collectLatest { n ->
            val at = finger.at ?: return@collectLatest
            if (n == 0) return@collectLatest
            val ms = (at * seconds * 1000).toLong()
            kotlinx.coroutines.withTimeoutOrNull(2500) { androidx.compose.runtime.snapshotFlow { Now.millis }.first { kotlin.math.abs(it - ms) < 1500 } }
            // Unless the finger took the line again meanwhile.
            if (finger.at == at) finger.at = null
        }
    }
    return finger
}

/**
 * The position line, 3 dp with an 8 dp knob, as Spotify's: tap or drag along it to go elsewhere in the song; the knob
 * and the time ([SeekFinger.ms]) follow the finger. The same in the player and on the lyrics page (Mark, 2026-12-13).
 */
@Composable
fun Seek(finger: SeekFinger) = Seek(finger.at, onMove = { finger.at = it }, onDrop = { finger.at = it; finger.dropped++ })

/** [Seek], told where the finger is: [at], through [onMove] while dragging and [onDrop] at the end. */
@Composable
private fun Seek(at: Float?, onMove: (Float?) -> Unit, onDrop: (Float) -> Unit) {
    val move by androidx.compose.runtime.rememberUpdatedState(onMove)
    val drop by androidx.compose.runtime.rememberUpdatedState(onDrop)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp).height(24.dp)
            .pointerInput(Unit) {
                detectTapGestures {
                    val to = (it.x / size.width).coerceIn(0f, 1f)
                    Now.seek(to); drop(to)
                }
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> Now.dragging = true; move((o.x / size.width).coerceIn(0f, 1f)) },
                    onDragEnd = { val to = Now.position; Now.seek(to); Now.dragging = false; drop(to) },
                    onDragCancel = { Now.dragging = false; move(null) },
                ) { change, _ ->
                    Now.position = (change.position.x / size.width).coerceIn(0f, 1f)
                    move(Now.position)
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) { SeekLine(at ?: Now.position) }
}
