package nl.markmaaktmedia.spotcopy

import androidx.compose.ui.text.font.FontWeight

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Tap with Spotify's press: the thing shrinks a touch and dims while the finger is on it. */
fun Modifier.press(scale: Float = 0.97f, onClick: () -> Unit): Modifier = hold(scale, null, onClick)

/** [press], and holding it does something else (opens the menu), with a little buzz. */
fun Modifier.hold(scale: Float = 0.97f, onLong: (() -> Unit)?, onClick: () -> Unit): Modifier = composed {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val s by animateFloatAsState(if (pressed) scale else 1f, tween(150, easing = Motion.tap), label = "press")
    graphicsLayer { scaleX = s; scaleY = s; alpha = if (pressed) 0.7f else 1f }.then(
        if (onLong == null) Modifier.clickable(interactionSource = source, indication = null, onClick = onClick)
        // combinedClickable gives the long-press buzz itself (one LONG_PRESS, as Spotify's); a second one doubled it.
        else Modifier.combinedClickable(interactionSource = source, indication = null, onClick = onClick, onLongClick = onLong),
    )
}

/** A cover from wherever it lives (this phone, the server, a drawable), on a grey tile while it loads. */
@Composable
fun Cover(model: Any?, size: Dp, radius: Dp = 4.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(RoundedCornerShape(radius)).background(C.tile), contentAlignment = Alignment.Center) {
        if (model == null) Icon(G.Note, size * 0.36f, C.dim)
        else coil.compose.AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun ArtView(art: Art, size: Dp, radius: Dp = 4.dp, modifier: Modifier = Modifier) {
    when (art) {
        is Art.One -> Cover(art.model, size, radius, modifier)
        is Art.Round -> Cover(art.model, size, size / 2, modifier)
        is Art.Four -> Column(modifier.size(size).clip(RoundedCornerShape(radius))) {
            for (row in 0..1) Row {
                for (col in 0..1) Cover(art.models[row * 2 + col], size / 2, 0.dp)
            }
        }
        Art.Blank -> Box(modifier.size(size).clip(RoundedCornerShape(radius)).background(Color(0xFF333333)), contentAlignment = Alignment.Center) {
            Icon(G.Note, size * 0.36f, C.sub)
        }
        Art.Liked -> LikedCover(size, radius, modifier)
        is Art.Mix -> MixCover(art, size, radius, modifier)
        Art.Chords -> ChordsCover(size, radius, modifier)
    }
}

/**
 * The round letter for the person whose library this is, or their photo from the server when they have one (as the Mac);
 * the letter stays under it until the photo has loaded, and when it can't.
 */
@Composable
fun Avatar(size: Dp = 32.dp, letter: String = Lib.userLetter, scale: Float = 0.45f, photo: String? = Navidrome.photo) {
    Box(Modifier.size(size).clip(CircleShape).background(Color(0xFFF59B4C)), contentAlignment = Alignment.Center) {
        Txt(letter, size.value * scale, color = Color(0xFF121212), weight = Bold)
        if (photo != null) coil.compose.AsyncImage(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
fun Chip(label: String, selected: Boolean = false, rest: Color = C.chip, onClick: () -> Unit = {}) {
    val back by animateColorAsState(if (selected) C.green else rest, tween(150, easing = Motion.tap), label = "chip")
    Box(
        Modifier.height(32.dp).clip(CircleShape).background(back).press(0.95f, onClick).padding(horizontal = 14.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, 13.5f, color = if (selected) Color.Black else C.text) }
}

/** The round cross in front of a chosen chip that takes the choice away again. */
@Composable
fun ClearChip(back: Color = C.chip, onClick: () -> Unit) {
    Box(Modifier.size(32.dp).clip(CircleShape).background(back).label("Clear filter").press(0.95f, onClick), contentAlignment = Alignment.Center) {
        Icon(G.Close, 12.dp, C.text)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, small: String? = null) {
    Column(modifier.padding(start = 16.dp, end = 16.dp, top = 28.dp, bottom = 12.dp)) {
        if (small != null) Txt(small, 13f, color = C.sub)
        Txt(text, 22f, weight = Bold)
    }
}

/** The big round play in the accent green with a black triangle. */
@Composable
fun GreenPlay(size: Dp = 52.dp, playing: Boolean = false, onClick: () -> Unit = {}) {
    Box(Modifier.size(size).clip(CircleShape).background(C.green).label(if (playing) "Pause" else "Play").press(0.94f, onClick), contentAlignment = Alignment.Center) {
        if (playing) Icon(G.Pause, size * 0.352f, Color.Black)
        else Icon(G.Play, size * 0.329f, Color.Black, Modifier.padding(start = size * 0.04f))
    }
}

/** The like button: an outlined plus, or the green tick once the song is in Liked Songs. */
@Composable
fun LikeButton(item: Item, size: Dp, back: Color, modifier: Modifier = Modifier, box: Dp = size + 18.dp) {
    // A song a taken-over speaker plays that isn't yours: nothing to like (its place stays, so nothing shifts).
    if (item.fromSpeaker) { Box(modifier.size(box)); return }
    val liked = Now.liked(item)
    // Liking pops the button up and back, and the plus turns into the green tick (and back) with a little spring.
    val pop = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    Box(
        // As on Spotify: the plus saves to Liked Songs; the green tick opens "Saved in" (Liked Songs and your playlists).
        modifier.size(box).label(if (liked) "Saved in" else "Add to Liked Songs").press(0.9f) {
            if (liked) Ask.open = Ask.Kind.SavedIn(item.key)
            else {
                Now.toggleLike(item)
                scope.launch { pop.snapTo(0.7f); pop.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.35f, stiffness = 500f)) }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.AnimatedContent(
            liked,
            Modifier.graphicsLayer { scaleX = pop.value; scaleY = pop.value },
            transitionSpec = {
                (androidx.compose.animation.scaleIn(tween(220), initialScale = 0.5f) + androidx.compose.animation.fadeIn(tween(160))) togetherWith
                    (androidx.compose.animation.scaleOut(tween(160), targetScale = 0.5f) + androidx.compose.animation.fadeOut(tween(120)))
            },
            label = "like",
        ) { on -> if (on) Icon(G.Check, size, C.green, back = back) else Icon(G.AddCircle, size, C.text) }
    }
}

/**
 * The player above the tabs: in the colour of the cover, a thin line for the position along its bottom. Swipe the song
 * sideways for the next one or the one before, as Spotify's carousel. The bar doesn't dim when touched, as Spotify's.
 */
@Composable
fun MiniPlayer(onOpen: () -> Unit, onDevices: () -> Unit, onPull: (Float) -> Unit = {}, onRelease: (Float) -> Unit = {}, fade: () -> Float = { 0f }) {
    val item = Now.item ?: return
    val back by animateColorAsState(tintColor(item.album.tint, 0.3f, 0.5f), tween(400), label = "mini")
    // Long titles only run while the bar can be seen, not under the open player.
    val fadeNow by androidx.compose.runtime.rememberUpdatedState(fade)
    val seen by remember { androidx.compose.runtime.derivedStateOf { fadeNow() < 0.4f } }
    Box(
        Modifier.padding(horizontal = 8.dp).fillMaxWidth().height(56.dp)
            .graphicsLayer { alpha = (1f - fade() * 2.5f).coerceIn(0f, 1f) }
            .clip(RoundedCornerShape(6.dp))
            .background(back).label("Now playing").tap(onOpen)
            // Up opens the player and it follows the finger, as on Spotify.
            .draggable(rememberDraggableState { onPull(it) }, Orientation.Vertical, onDragStopped = { onRelease(it) }),
    ) {
        Row(Modifier.fillMaxSize().padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            MiniSongs(item, seen, Modifier.weight(1f).fillMaxHeight())
            // The Connect button becomes the green icon of the device that plays.
            Box(Modifier.size(40.dp).label("Devices").press(0.9f, onDevices), contentAlignment = Alignment.Center) {
                if (Now.onPhone) Icon(G.Connect, 20.2.dp, C.text) else Icon(deviceGlyph(), 19.8.dp, C.green)
            }
            LikeButton(item, 22.5.dp, back, box = 40.dp)
            Box(Modifier.size(40.dp).label(if (Now.playing) "Pause" else "Play").press(0.9f) { Now.toggle() }, contentAlignment = Alignment.Center) {
                if (Now.playing) Icon(G.Pause, 17.5.dp, C.text) else Icon(G.Play, 16.4.dp, C.text)
            }
        }
        Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp).fillMaxWidth().height(2.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.25f)))
        Box(Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp).fillMaxWidth(Now.position.coerceIn(0.01f, 1f)).height(2.dp).clip(CircleShape).background(Color.White))
    }
}

/**
 * The song in the mini player as Spotify's carousel: the whole song (cover and text) follows the finger, with the next
 * song (or the one before) right beside it. Let go past a quarter of the way, or flick, and that song slides into place
 * and plays; else it springs back. Where there is no song on that side it only gives a little. Nothing slides under the
 * buttons, and there is no moment without a song.
 */
@Composable
private fun MiniSongs(item: Item, seen: Boolean, modifier: Modifier) {
    val prev = Now.queue.getOrNull(Now.prevIndex)
    val next = Now.upNext.firstOrNull()?.let { Now.queue.getOrNull(it) }
    val hasPrev by androidx.compose.runtime.rememberUpdatedState(prev != null)
    val hasNext by androidx.compose.runtime.rememberUpdatedState(next != null)
    val scope = rememberCoroutineScope()
    var dx by remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    var job by remember { androidx.compose.runtime.mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var w by remember { androidx.compose.runtime.mutableIntStateOf(1) }
    val flick = with(androidx.compose.ui.platform.LocalDensity.current) { 400.dp.toPx() }
    // The song the offset belongs to: once the next song plays, it stands in the middle in that same frame (no jump back).
    var owner by remember { androidx.compose.runtime.mutableStateOf(item.key) }
    val shift = if (owner == item.key) dx else 0f
    androidx.compose.runtime.LaunchedEffect(item.key) { job?.cancel(); dx = 0f; owner = item.key }
    fun settle(v: Float) {
        job?.cancel()
        job = scope.launch {
            val slide = tween<Float>(220, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            val back = androidx.compose.animation.core.spring<Float>(dampingRatio = 0.8f, stiffness = 500f)
            when {
                (dx < -w * 0.25f || (v < -flick && dx < 0f)) && hasNext -> {
                    androidx.compose.animation.core.animate(dx, -w.toFloat(), animationSpec = slide) { a, _ -> dx = a }
                    Now.next()
                    // Should the player not move on, the song comes back (a new song cancels this first).
                    kotlinx.coroutines.delay(1500)
                    androidx.compose.animation.core.animate(dx, 0f, animationSpec = back) { a, _ -> dx = a }
                }
                // Always the song before (not the start of this one), as the cover in the player.
                (dx > w * 0.25f || (v > flick && dx > 0f)) && hasPrev -> {
                    androidx.compose.animation.core.animate(dx, w.toFloat(), animationSpec = slide) { a, _ -> dx = a }
                    Now.previousTrack()
                    kotlinx.coroutines.delay(1500)
                    androidx.compose.animation.core.animate(dx, 0f, animationSpec = back) { a, _ -> dx = a }
                }
                else -> androidx.compose.animation.core.animate(dx, 0f, animationSpec = back) { a, _ -> dx = a }
            }
        }
    }
    val drag = rememberDraggableState { d ->
        job?.cancel()
        owner = Now.item?.key ?: owner
        val toward = dx + d
        dx += if ((toward < 0 && hasNext) || (toward > 0 && hasPrev)) d else d * 0.3f
    }
    Box(
        modifier.clipToBounds().onSizeChanged { w = it.width.coerceAtLeast(1) }
            .draggable(drag, Orientation.Horizontal, onDragStopped = { v -> settle(v) }),
    ) {
        if (shift > 0f) MiniSong(prev, shift - w, running = false)
        if (shift < 0f) MiniSong(next, shift + w, running = false)
        MiniSong(item, shift, running = seen)
    }
}

/** One song in the mini player: its cover and its title and artist (or, playing elsewhere, the device). */
@Composable
private fun MiniSong(i: Item?, at: Float, running: Boolean) {
    if (i == null) return
    androidx.compose.runtime.key(i.key) {
        Row(Modifier.fillMaxSize().graphicsLayer { translationX = at }.padding(start = 9.5.dp), verticalAlignment = Alignment.CenterVertically) {
            // Each song keeps its own cover as it slides in, without the crossfade of a fresh load.
            val context = androidx.compose.ui.platform.LocalContext.current
            Box(Modifier.size(38.dp).clip(RoundedCornerShape(4.dp)).background(C.tile), contentAlignment = Alignment.Center) {
                if (i.album.cover == null) Icon(G.Note, 38.dp * 0.36f, C.dim)
                else coil.compose.AsyncImage(
                    remember(i.album.cover) { coil.request.ImageRequest.Builder(context).data(i.album.cover).crossfade(false).build() }, null,
                    Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
                )
            }
            Column(Modifier.weight(1f).padding(start = 12.7.dp, end = 8.dp)) {
                if (Now.onPhone) {
                    // Too long for the line, they run sideways as on Spotify instead of ending in dots.
                    Marquee(i.track.title, 13.5f, weight = Bold, running = running)
                    Marquee(i.track.artistLine(), 13f, color = C.sub, running = running)
                } else {
                    // Spotify while it plays on another device (measured on the Oppo): song and, lighter, artist on one line
                    // that fades out; under it a green "plays on" mark with the device's name, regular.
                    TxtPair(i.track.title, i.track.artistLine(), 13.5f, Modifier.fillMaxWidth())
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlaysOn(11.8.dp, C.green)
                        Spacer(Modifier.width(5.7.dp))
                        Txt(Now.device, 12f, color = C.green)
                    }
                }
            }
        }
    }
}

@Composable
fun BottomBar(
    tab: Int, onTab: (Int) -> Unit, onOpenPlayer: () -> Unit, onPull: (Float) -> Unit, onRelease: (Float) -> Unit, fade: () -> Float,
    onDevices: () -> Unit, modifier: Modifier = Modifier,
) {
    Column(
        modifier.fillMaxWidth().background(
            Brush.verticalGradient(0f to Color.Transparent, 0.14f to Color.Black.copy(alpha = 0.6f), 0.42f to Color.Black.copy(alpha = 0.93f), 0.52f to Color.Black.copy(alpha = 0.98f), 1f to Color.Black),
        ),
    ) {
        Spacer(Modifier.height(18.dp))
        MiniPlayer(onOpenPlayer, onDevices, onPull, onRelease, fade)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().height(48.8.dp)) {
            NavItem(if (tab == 0) G.HomeOn else G.Home, "Home", tab == 0, 21.dp) { onTab(0) }
            NavItem(if (tab == 1) G.SearchOn else G.Search, "Search", tab == 1, 21.3.dp) { onTab(1) }
            NavItem(if (tab == 2) G.LibraryOn else G.Library, "Your Library", tab == 2, 20.2.dp) { onTab(2) }
        }
        Spacer(Modifier.windowInsetsPadding(WindowInsets.navigationBars))
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.NavItem(icon: G, label: String, selected: Boolean, iconHeight: Dp, onClick: () -> Unit) {
    // As measured: the icon 5.3 dp from the top, the label centred 36.6 dp down.
    Box(Modifier.weight(1f).fillMaxHeight().label(label).press(0.92f, onClick)) {
        Box(Modifier.align(Alignment.TopCenter).padding(top = 5.3.dp).height(22.dp), contentAlignment = Alignment.TopCenter) {
            Icon(icon, iconHeight, if (selected) C.text else C.sub)
        }
        Txt(label, 10.5f, Modifier.align(Alignment.TopCenter).padding(top = 30.dp), color = if (selected) C.text else C.sub, weight = if (selected) Medium else FontWeight.Normal)
    }
}

/** A sheet from the bottom: rounded top, a grip, and it keeps taps to itself. */
@Composable
fun Sheet(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth()
            .clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)).background(C.sheet).tap()
            .windowInsetsPadding(WindowInsets.navigationBars).padding(bottom = 12.dp),
    ) {
        Box(Modifier.align(Alignment.CenterHorizontally).padding(top = 10.dp).size(36.dp, 4.dp).clip(CircleShape).background(Color(0xFF5A5A5A)))
        content()
    }
}

/**
 * Spotify's position line (measured on the Oppo): a 3 dp track in white at 30 %, the played part white, and an 8 dp
 * knob whose middle sits on the position, so at 0:00 it is a whole ball half over the start of the line.
 */
@Composable
fun SeekLine(position: Float, modifier: Modifier = Modifier) {
    androidx.compose.foundation.Canvas(modifier.fillMaxWidth().height(24.dp)) {
        val h = 3.dp.toPx(); val r = 4.dp.toPx(); val y = size.height / 2
        val x = size.width * position.coerceIn(0f, 1f)
        val round = androidx.compose.ui.geometry.CornerRadius(h / 2)
        drawRoundRect(Color.White.copy(alpha = 0.3f), androidx.compose.ui.geometry.Offset(0f, y - h / 2), androidx.compose.ui.geometry.Size(size.width, h), round)
        if (x > 0f) drawRoundRect(Color.White, androidx.compose.ui.geometry.Offset(0f, y - h / 2), androidx.compose.ui.geometry.Size(x, h), round)
        drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(x, y))
    }
}

/** An outlined pill, as Spotify's Follow button. */
@Composable
fun OutlinePill(label: String, tall: Boolean = false, onClick: () -> Unit) {
    Box(
        Modifier.height(if (tall) 48.dp else 32.dp).clip(CircleShape).border(1.dp, C.sub, CircleShape).press(0.95f, onClick).padding(horizontal = if (tall) 28.dp else 15.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(label, if (tall) 15f else 13f, weight = Bold) }
}

/**
 * Spotify's mark for music playing on another device, in the mini player: a speaker in a ring that opens to the right,
 * with a small and a larger sound wave (traced from the Oppo at 8 times its size).
 */
@Composable
fun PlaysOn(size: Dp, color: Color) {
    androidx.compose.foundation.Canvas(Modifier.size(size)) {
        val s = this.size.width
        val c = androidx.compose.ui.geometry.Offset(s / 2f, s / 2f)
        fun arc(r: Float, from: Float, sweep: Float, w: Float) = drawArc(
            color, from, sweep, false, topLeft = androidx.compose.ui.geometry.Offset(c.x - r * s, c.y - r * s),
            size = androidx.compose.ui.geometry.Size(2 * r * s, 2 * r * s),
            style = androidx.compose.ui.graphics.drawscope.Stroke(w * s, cap = androidx.compose.ui.graphics.StrokeCap.Round),
        )
        arc(0.457f, 60f, 240f, 0.086f)
        arc(0.21f, -38f, 76f, 0.078f)
        arc(0.40f, -42f, 84f, 0.078f)
        val cone = androidx.compose.ui.graphics.Path().apply {
            moveTo(0.235f * s, 0.49f * s); lineTo(0.53f * s, 0.275f * s); lineTo(0.53f * s, 0.706f * s); close()
        }
        drawPath(cone, color)
    }
}

/**
 * The equaliser beside what plays, as Spotify's (recorded on the Oppo at 60 frames a second): three bars that sink to
 * three small squares when paused. Playing, each bar runs in straight lines through five set heights, one every 0.258 s,
 * so the pattern repeats every 1.29 s; the heights are four levels between the square and the full box. Every play starts
 * the pattern from its beginning; the bars rise into it in 0.15 s and drop back to squares in 0.13 s.
 */
@Composable
fun PlayingBars(size: Dp, color: Color = C.green, modifier: Modifier = Modifier, playing: Boolean = Now.playing) {
    val still = Prefs.reduce
    val level = remember { Animatable(if (playing) 1f else 0f) }
    val time = remember { androidx.compose.runtime.mutableFloatStateOf(0f) }
    androidx.compose.runtime.LaunchedEffect(playing) {
        // From standing still the pattern starts over, as on Spotify; a pause undone while sinking just goes on.
        if (playing && level.value < 0.05f) time.floatValue = 0f
        level.animateTo(if (playing) 1f else 0f, tween(if (playing) 150 else 130, easing = androidx.compose.animation.core.FastOutSlowInEasing))
    }
    // The clock runs while the bars move, and on while they sink after a pause.
    androidx.compose.runtime.LaunchedEffect(playing, still) {
        if (still) return@LaunchedEffect
        var last = 0L
        while (playing || level.value > 0f) {
            androidx.compose.runtime.withFrameNanos { n -> if (last != 0L) time.floatValue += (n - last) / 1e9f; last = n }
        }
    }
    androidx.compose.foundation.Canvas(modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val lv = level.value
        val t = time.floatValue
        BAR_X.forEachIndexed { i, x ->
            // Reduce animations: the bars stand still at different heights.
            val move = if (still) BAR_STILL[i] else barHeight(t, i)
            val f = BAR_MIN + (move - BAR_MIN) * lv
            drawRect(color, androidx.compose.ui.geometry.Offset(x * w, (1f - f) * h), androidx.compose.ui.geometry.Size(0.19f * w, f * h))
        }
    }
}

// Spotify's bars: 0.19 of the box wide at 0.06, 0.41 and 0.75; paused they are squares 0.19 high.
private val BAR_X = floatArrayOf(0.06f, 0.41f, 0.75f)
private val BAR_STILL = floatArrayOf(0.55f, 0.9f, 0.4f)
private const val BAR_MIN = 0.19f
private const val BAR_STEP = 0.258f

/** Each bar's five heights in a round, in levels from 0 (the square) to 3 (the full box), measured off Spotify. */
private val BAR_KEYS = arrayOf(
    floatArrayOf(0f, 2f, 1f, 3f, 1.75f),
    floatArrayOf(2f, 1f, 2f, 0f, 3f),
    floatArrayOf(2f, 0f, 3f, 2f, 1f),
)

/** A bar's height (share of the box) at [t] seconds: straight from one set height to the next, round after round. */
private fun barHeight(t: Float, i: Int): Float {
    val keys = BAR_KEYS[i]
    val at = t / BAR_STEP
    val k = at.toInt()
    val from = keys[k % keys.size]
    val to = keys[(k + 1) % keys.size]
    val lv = from + (to - from) * (at - k)
    return BAR_MIN + (1f - BAR_MIN) * lv / 3f
}

/** The app's own mark, where Spotify shows its logo: on mixes and tiles the app makes itself. */
@Composable
fun AppMark(size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(C.bg)) {
        Image(painterResource(R.drawable.ic_fg), null, Modifier.fillMaxSize().graphicsLayer { scaleX = 1.95f; scaleY = 1.95f }) // the green round (56 of 108) just past the edge
    }
}

/** Who a list is by: the artist's picture, the app's mark, or the person's letter. */
@Composable
fun OwnerMark(c: Collection, size: Dp) {
    when {
        c.album != null -> Cover(Lib.cover(c.album.artist) ?: c.album.cover, size, size / 2)
        c.owner == "SpotCopy" -> AppMark(size)
        // As Spotify's: always a capital, and a little larger in the round; your own lists show your photo.
        else -> Avatar(size, c.owner.take(1).uppercase(), scale = 0.55f,
            photo = Navidrome.photo.takeIf { c.owner.equals(Navidrome.user, ignoreCase = true) || (Store.name.isNotBlank() && c.owner == Store.name) })
    }
}

/** A chip that folds open or shut sideways, so the chips beside it slide instead of jump. */
@Composable
fun Fold(visible: Boolean, content: @Composable () -> Unit) {
    androidx.compose.animation.AnimatedVisibility(
        visible,
        enter = androidx.compose.animation.fadeIn(Motion.fadeIn) + androidx.compose.animation.expandHorizontally(tween(280)),
        exit = androidx.compose.animation.fadeOut(Motion.fadeOut) + androidx.compose.animation.shrinkHorizontally(tween(220)),
    ) { content() }
}

/** Spotify's Liked Songs cover: #450AF5 to #C4EFD9 from corner to corner, and a white heart a little over a third wide. */
@Composable
fun LikedCover(size: Dp, radius: Dp = size * 0.1f, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(Color(0xFF450AF5), Color(0xFF8B6CE7), Color(0xFFC4EFD9)))),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(size * 0.35f, size * 0.35f * 117f / 125f)) { drawPath(likedHeart(this.size.width), Color.White) }
    }
}

/**
 * Songs with chords: on a green gradient, a chord diagram as on a chord card, as Mark chose it (2026-12-02): a thick nut
 * rounded only on top and flush with the outer strings, six thin strings, four frets with the last one closing the
 * bottom, and the three dots of C major. The outer strings and the frets end exactly at the edges, so the corners close
 * cleanly. The same measures as the Mac's ChordDiagramGlyph: 0.34 by 0.40 of the cover, line 0.045 of its width.
 */
@Composable
fun ChordsCover(size: Dp, radius: Dp = size * 0.1f, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).clip(RoundedCornerShape(radius)).background(Brush.linearGradient(listOf(Color(0xFF0E5A3A), Color(0xFF1DB954), Color(0xFFB9F2CF)))),
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.size(size * 0.34f, size * 0.40f)) {
            val w = this.size.width
            val h = this.size.height
            val line = kotlin.math.max(1f, kotlin.math.round(w * 0.045f))
            val nut = w * 0.11f
            val top = nut
            val corner = androidx.compose.ui.geometry.CornerRadius(nut * 0.45f)
            val bar = androidx.compose.ui.graphics.Path().apply {
                addRoundRect(androidx.compose.ui.geometry.RoundRect(androidx.compose.ui.geometry.Rect(0f, 0f, w, nut), topLeft = corner, topRight = corner))
            }
            drawPath(bar, Color.White)
            // Strings: the outer ones on the edges, from the nut down to the bottom.
            for (i in 0..5) drawRect(Color.White, androidx.compose.ui.geometry.Offset((w - line) * i / 5f, top), androidx.compose.ui.geometry.Size(line, h - top))
            // Frets: the full width, the last one along the bottom.
            val fret = (h - nut - line) / 4f
            for (j in 1..4) drawRect(Color.White, androidx.compose.ui.geometry.Offset(0f, top + fret * j), androidx.compose.ui.geometry.Size(w, line))
            val r = w * 0.085f
            listOf(1 to 3, 2 to 2, 4 to 1).forEach { (string, at) ->
                drawCircle(Color.White, r, androidx.compose.ui.geometry.Offset(line / 2f + (w - line) * string / 5f, top + fret * (at - 0.5f) + line / 2f))
            }
        }
    }
}

/**
 * The heart, as PixelPlayer Mac draws it (LikedHeart, measured on Spotify): a box 125 wide, two lobes of radius 34.5
 * at x 34 and 91, the point at 62.5 / 117, rounded off with 9.
 */
fun likedHeart(width: Float): androidx.compose.ui.graphics.Path {
    val u = width / 125f
    val r = 34.5
    val reach = kotlin.math.acos(r / kotlin.math.hypot(62.5 - 34, 117 - 34.5))
    val base = kotlin.math.atan2(117 - 34.5, 62.5 - 34)
    val leftAngle = base + reach
    val rightAngle = Math.PI - leftAngle
    val dip = kotlin.math.atan2(-kotlin.math.sqrt(r * r - 28.5 * 28.5), 28.5)
    fun pt(x: Double, y: Double) = androidx.compose.ui.geometry.Offset((x * u).toFloat(), (y * u).toFloat())
    val start = pt(34 + r * kotlin.math.cos(leftAngle), 34.5 + r * kotlin.math.sin(leftAngle))
    val end = pt(91 + r * kotlin.math.cos(rightAngle), 34.5 + r * kotlin.math.sin(rightAngle))
    val tip = pt(62.5, 117.0)
    fun deg(a: Double) = Math.toDegrees(a).toFloat()
    // Both lobes run clockwise on screen, from where the side leaves them over the top to the dip in the middle.
    val leftSweep = (deg(dip) + 360f - deg(leftAngle)) % 360f
    val rightStart = deg(Math.PI - dip)
    val rightSweep = (deg(rightAngle) + 360f - rightStart) % 360f
    // The rounded point: stop both sides short of the tip by what a radius of 9 needs, and curve through the tip.
    val half = kotlin.math.atan2((tip.x - start.x).toDouble(), (tip.y - start.y).toDouble())
    val cut = (9 * u / kotlin.math.tan(Math.PI / 2 - half)).toFloat().coerceAtLeast(0f)
    fun toward(from: androidx.compose.ui.geometry.Offset, d: Float): androidx.compose.ui.geometry.Offset {
        val v = from - tip
        val len = kotlin.math.hypot(v.x, v.y)
        return tip + v * (d / len)
    }
    return androidx.compose.ui.graphics.Path().apply {
        moveTo(start.x, start.y)
        arcTo(androidx.compose.ui.geometry.Rect(pt(34 - r, 34.5 - r), pt(34 + r, 34.5 + r)), deg(leftAngle), leftSweep, false)
        arcTo(androidx.compose.ui.geometry.Rect(pt(91 - r, 34.5 - r), pt(91 + r, 34.5 + r)), rightStart, rightSweep, false)
        val a = toward(end, cut)
        val b = toward(start, cut)
        lineTo(a.x, a.y)
        quadraticTo(tip.x, tip.y, b.x, b.y)
        close()
    }
}
