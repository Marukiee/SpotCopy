package nl.markmaaktmedia.spotcopy

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

// Measured on Spotify's queue (Android, 420 dpi): the sheet, its raised buttons and the grapple.
private val SheetColor = Color(0xFF1F1F1F)
private val Raised = Color(0xFF363636)
private val RaisedOff = Color(0xFF262626)
private val TextOff = Color(0xFF626262)
private val Grapple = Color(0xFF636363)
private val BoxLine = Color(0xFF7C7C7C)
private val Remove = Color(0xFFED2C3F)
/** Android's AccelerateDecelerateInterpolator, which the list animator uses for moves. */
private val EaseInOut = CubicBezierEasing(0.37f, 0f, 0.63f, 1f)

/**
 * Spotify's queue: a sheet over the player. It opens at a third from the top, drags up to the status bar and down
 * to close, and scrolling the list pulls it along first. On top: "Queue", what plays from, Edit, and the song
 * playing now with a play button. Then the songs that come next, each with a handle to drag it elsewhere; swipe one
 * left to take it out. At the bottom Shuffle, Repeat and Timer. Edit gives each song a box to tick, and Move up and
 * Remove for the ticked ones.
 */
@Composable
fun QueueSheet(open: Boolean, onClose: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val h = constraints.maxHeight.toFloat()
        val full = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val half = h * 0.34f
        val scope = rememberCoroutineScope()
        val close = rememberUpdatedState(onClose)
        var y by remember { mutableFloatStateOf(h) }
        var job by remember { mutableStateOf<Job?>(null) }
        var editing by remember { mutableStateOf(false) }
        var selected by remember { mutableStateOf(emptySet<String>()) }

        // Moves as Spotify's queue, measured frame by frame (SheetMotion): the same ease and times, the same rule for closing.
        val w = constraints.maxWidth.toFloat()
        val minFling = android.view.ViewConfiguration.get(androidx.compose.ui.platform.LocalContext.current).scaledMinimumFlingVelocity.toFloat()
        fun go(to: Float, v: Float = 0f, then: () -> Unit = {}) {
            job?.cancel()
            val spec = SheetMotion.spec(SheetMotion.ms(to - y, v, w, h, minFling))
            job = scope.launch { animate(y, to, animationSpec = spec) { a, _ -> y = a }; then() }
        }
        fun settle(v: Float) {
            val to = SheetMotion.target(y, v, full, half, h, minFling)
            if (to == h) go(h, v) { close.value() } else go(to, v)
        }
        LaunchedEffect(open) {
            if (open) go(half) else { editing = false; selected = emptySet(); if (y < h) go(h) }
        }
        val item = Now.item
        if (item == null || (!open && y >= h - 0.5f)) return@BoxWithConstraints
        BackHandler(editing) { editing = false; selected = emptySet() }

        val shown = ((h - y) / (h - half)).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f * shown)).tap { close.value() })

        val list = rememberLazyListState()
        val nested = remember(full, half, h) {
            object : NestedScrollConnection {
                // A dead zone of 24 dp: a swipe sideways that starts a little slanted (removing a song) no longer
                // nudges the sheet down and back; a real pull still moves it.
                val dead = with(density) { 24.dp.toPx() }
                var slack = 0f
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y >= 0f || y <= full) return Offset.Zero
                    if (slack > 0f) slack = 0f
                    slack += available.y
                    if (-slack < dead) return Offset(0f, available.y)
                    job?.cancel()
                    val to = (y + available.y).coerceAtLeast(full)
                    val used = to - y
                    y = to
                    return Offset(0f, used)
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                    if (slack < 0f) slack = 0f
                    slack += available.y
                    if (slack < dead) return Offset(0f, available.y)
                    job?.cancel()
                    val to = (y + available.y).coerceAtMost(h)
                    val used = to - y
                    y = to
                    return Offset(0f, used)
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    slack = 0f
                    if (y <= full + 0.5f || kotlin.math.abs(y - half) < 1f) return Velocity.Zero
                    settle(available.y)
                    return available
                }
            }
        }
        val headDrag = rememberDraggableState { d -> job?.cancel(); y = (y + d).coerceIn(full, h) }
        val listTop by animateDpAsState(if (editing) 120.4.dp else 140.2.dp, tween(250), label = "listTop")

        // A taken-over speaker's own queue (Keep playing this) shows as yours does: its songs after the one that plays,
        // to tap, drag, swipe away or play next, which changes the speaker's queue (Mark, 2026-12-06). On repeat or
        // shuffle its start shows after them; those can only be tapped.
        val theirs = Follow.on && Follow.next.isNotEmpty()
        val queue = if (theirs) Follow.queue else Now.queue
        val next = if (theirs) Follow.next else Now.upNext
        // Keys that stay with a song while the queue changes around it, so rows slide instead of blinking.
        val keys = remember(queue, next) {
            val seen = HashMap<String, Int>()
            val nth = queue.map { q -> seen.getOrDefault(q.key, 0).also { seen[q.key] = it + 1 } }
            next.map { i -> "${queue.getOrNull(i)?.key}#${nth.getOrElse(i) { 0 }}" }
        }
        val keysNow = rememberUpdatedState(keys)
        val theirsNow = rememberUpdatedState(theirs)
        /** The rows that can be dragged: the first ones of the list. */
        val movable = if (theirs) (if (Follow.canMove) keys.take(next.count { it > Follow.at }) else emptyList()) else keys
        val movableNow = rememberUpdatedState(movable)
        val drag = remember { QueueDrag() }
        // A new order (Shuffle, another song playing) shows from the song that comes next. The list held on to the song
        // that happened to be at the top, so after a reshuffle the songs now first were above it, out of sight, and the
        // queue seemed to play something else than it showed (Mark, 2026-12-09). Not while you move songs yourself.
        val firstKey = keys.firstOrNull()
        var shownFirst by remember { mutableStateOf(firstKey) }
        LaunchedEffect(firstKey) {
            if (firstKey != shownFirst && drag.from < 0 && drag.pending == null) list.scrollToItem(0)
            shownFirst = firstKey
        }
        drag.move = { p, q ->
            if (theirsNow.value) Follow.next.let { n -> if (p in n.indices && q in n.indices) Follow.move(n[p], n[q]) }
            else Now.upNext.toMutableList().let { n -> if (p in n.indices && q in n.indices) { n.add(q, n.removeAt(p)); Now.reorder(n) } }
        }
        val feel = LocalHapticFeedback.current

        // The sheet: full height, moved down by y; its lower part is under the screen's edge until dragged up.
        Box(
            Modifier.offset { IntOffset(0, y.roundToInt()) }.fillMaxWidth().height(with(density) { (h - full).toDp() })
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(SheetColor).tap(),
        ) {
            // While a song is held near the top or bottom edge of what shows, the list scrolls along under it.
            LaunchedEffect(drag.from >= 0) {
                if (drag.from < 0) return@LaunchedEffect
                val edge = with(density) { 72.dp.toPx() }
                while (true) {
                    val seen = h - y - with(density) { listTop.toPx() } - with(density) { 120.dp.toPx() }
                    val v = when {
                        drag.y < edge -> -(edge - drag.y) / edge * 22f
                        drag.y > seen - edge -> (drag.y - (seen - edge)) / edge * 22f
                        else -> 0f
                    }
                    if (v != 0f) { list.scrollBy(v); drag.measure(list, movableNow.value) }
                    withFrameNanos { }
                }
            }
            Box(
                Modifier.padding(top = listTop).fillMaxSize().queueDrag(list, movableNow, drag, with(density) { 56.dp.toPx() }, scope) {
                    feel.performHapticFeedback(HapticFeedbackType.LongPress)
                },
            ) {
                CompositionLocalProvider(LocalOverscrollFactory provides null) {
                    LazyColumn(Modifier.fillMaxSize().nestedScroll(nested), state = list, contentPadding = PaddingValues(bottom = 130.dp)) {
                        if (next.isEmpty()) item(key = "empty") {
                            Txt(Follow.playsOn?.let { "$it." } ?: "Nothing after this song.", 14f, Modifier.padding(horizontal = 16.dp, vertical = 12.dp), color = C.sub)
                        }
                        // After a drop the new order shows at once (the player reports it a moment later); rows jump, not slide.
                        val waiting = drag.pending
                        val order = waiting?.takeIf { w -> w.size == keys.size && w.toSet() == keys.toSet() } ?: keys
                        val at = keys.withIndex().associate { (p, k) -> k to p }
                        itemsIndexed(order, key = { _, k -> k }) { p, k ->
                            val i = next.getOrNull(at[k] ?: -1) ?: return@itemsIndexed
                            val q = queue.getOrNull(i) ?: return@itemsIndexed
                            val landed = waiting != null
                            // While a song is held, the rows between where it was and where it would land move aside by one row.
                            val room = when {
                                landed || drag.from < 0 || p == drag.from -> 0f
                                drag.gap > drag.from && p > drag.from && p < drag.gap -> -drag.height.toFloat()
                                drag.gap <= drag.from && p >= drag.gap && p < drag.from -> drag.height.toFloat()
                                else -> 0f
                            }
                            val aside by animateFloatAsState(room, tween(250, easing = FastOutSlowInEasing), label = "room")
                            Box(
                                // As Android's list animator in Spotify's queue: skipped songs fade in 120 ms, then the rest slides up in 250 ms.
                                Modifier.animateItem(fadeInSpec = tween(120), placementSpec = if (landed) null else tween(250, delayMillis = 120, easing = EaseInOut), fadeOutSpec = tween(120))
                                    // Not holding anything: no row is moved aside, whatever the animation still says. The held
                                    // song's own row is hidden whole (its swipe background too), else it covered the row that
                                    // moved into its place.
                                    .graphicsLayer { translationY = if (drag.from < 0) 0f else aside; alpha = if (drag.from == p && !landed) 0f else 1f },
                            ) {
                                // Right adds the song to the queue (again), left takes it out, as in Spotify's queue. In a
                                // speaker's queue right plays it next, as it can't hold a song twice for this app.
                                val canEdit = !theirs || i > Follow.at
                                // In a Jam only your own songs come out again (any, when the host lets guests control it).
                                val canRemove = canEdit && (!Jam.guest || Jam.canRemove(i))
                                fun here() = keysNow.value.indexOf(k)
                                Swipe(
                                    back = SheetColor, enabled = !editing && canRemove,
                                    right = if (Jam.guest) null else if (theirs) SwipeAction(C.green, G.SwipeQueue) { Follow.next.getOrNull(here())?.let(Follow::playNext); Toast.show("Plays next") } else queueSwipe(q),
                                    left = SwipeAction(Remove, G.Trash, removes = true, reach = 0.4f, pixel = true) {
                                        if (theirsNow.value) Follow.next.getOrNull(here())?.let(Follow::remove) else Now.upNext.getOrNull(here())?.let(Now::remove)
                                    },
                                ) {
                                    QueueRow(
                                        q, editing, k in selected, Modifier, queued = !theirs && i in Now.queued, handle = canEdit && (!theirs || Follow.canMove),
                                        by = if (theirs) Follow.by(i) else Now.addedBy[i],
                                        onClick = { if (editing) selected = if (k in selected) selected - k else selected + k else if (theirs) Follow.jump(i) else Now.jump(i) },
                                    )
                                }
                            }
                        }
                    }
                }
                // The song under your finger, lifted; on letting go it glides into its place.
                next.getOrNull(drag.from)?.let(queue::getOrNull)?.let { q ->
                    QueueRow(q, editing, keys.getOrNull(drag.from) in selected, Modifier.offset { IntOffset(0, (drag.y - drag.grab).roundToInt()) }.background(androidx.compose.ui.graphics.lerp(SheetColor, C.lift, drag.lift)), onClick = {})
                }
                // The player has the new order (or it never came): back to the list as the player has it.
                LaunchedEffect(keys, drag.pending) {
                    val w = drag.pending ?: return@LaunchedEffect
                    if (w == keys) drag.pending = null else { kotlinx.coroutines.delay(1500); drag.pending = null }
                }
            }
            // The top: grapple, title, Edit, and the song playing now. Dragging here moves the sheet.
            Box(Modifier.fillMaxWidth().height(listTop).background(SheetColor).draggable(headDrag, Orientation.Vertical, onDragStopped = { v -> settle(v) })) {
                Box(Modifier.align(Alignment.TopCenter).padding(top = 9.9.dp).size(36.2.dp, 4.2.dp).clip(CircleShape).background(Grapple))
                Crossfade(editing, animationSpec = tween(200), label = "title") { e ->
                    Txt(if (e) "Edit queue" else "Queue", 20f, Modifier.padding(start = 16.dp, top = 23.6.dp), weight = Bold)
                }
                AnimatedVisibility(!editing, enter = fadeIn(tween(200)), exit = fadeOut(tween(150)), modifier = Modifier.padding(start = 16.dp, end = 120.dp, top = 50.dp)) {
                    val from = if (Follow.on) Follow.source else Now.from?.let(Lib::find)?.title ?: item.album.title
                    Row {
                        Txt(if (Follow.on) "Playing from " else "Playing ", 14f, color = C.sub)
                        Txt(from, 14f, Modifier.weight(1f, fill = false))
                    }
                }
                Crossfade(editing, Modifier.align(Alignment.TopEnd), animationSpec = tween(200), label = "edit") { e ->
                    if (!e) Row(Modifier.padding(top = 24.dp, end = 14.9.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // With songs you added yourself, Spotify's Clear takes them all out again.
                        // In a speaker's queue Clear takes out every song after the one that plays.
                        if (if (theirs) movable.isNotEmpty() else Now.upNext.any { it in Now.queued }) Box(
                            Modifier.height(34.dp).clip(CircleShape).background(Raised).label("Clear queue").press(0.94f) {
                                if (theirs) Follow.clear() else Now.upNext.filter { it in Now.queued }.sortedDescending().forEach(Now::remove)
                            }.padding(horizontal = 15.dp),
                            contentAlignment = Alignment.Center,
                        ) { Txt("Clear", 13.5f, weight = Bold) }
                        // A taken-over speaker's queue isn't this app's to edit.
                        if (!Follow.on) Box(
                            Modifier.height(34.dp).clip(CircleShape).background(Raised).label("Edit queue").press(0.94f) { editing = true }.padding(horizontal = 15.dp),
                            contentAlignment = Alignment.Center,
                        ) { Txt("Edit", 13.5f, weight = Bold) }
                    }
                    else Box(Modifier.padding(top = 15.8.dp, end = 8.dp).size(48.dp).label("Close edit mode").press(0.9f) { editing = false; selected = emptySet() }, contentAlignment = Alignment.Center) {
                        Icon(G.CloseSmall, 11.8.dp)
                    }
                }
                val currentTop by animateDpAsState(if (editing) 64.4.dp else 84.2.dp, tween(250), label = "current")
                // Spotify swaps the song playing now at once; only the list below moves.
                Box(Modifier.padding(top = currentTop)) { CurrentRow(item) }
            }
        }

        // The bottom stays on the screen's edge; closing takes it down with the sheet.
        val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val lift = (nav - 22.dp).coerceAtLeast(0.dp)
        Column(Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, max(0f, y - half).roundToInt()) }.fillMaxWidth()) {
            Box(Modifier.fillMaxWidth().height(40.dp).background(Brush.verticalGradient(listOf(SheetColor.copy(alpha = 0f), SheetColor))))
            Box(Modifier.fillMaxWidth().background(SheetColor).padding(bottom = lift).height(81.5.dp).tap()) {
                Crossfade(editing, animationSpec = tween(200), label = "bottom") { e ->
                    if (!e) Tiles()
                    else EditBar(
                        any = selected.isNotEmpty(),
                        onClear = { selected = emptySet() },
                        onMoveUp = {
                            val ks = keysNow.value
                            val up = Now.upNext.filterIndexed { p, _ -> ks.getOrNull(p) in selected }
                            Now.reorder(up + Now.upNext.filterIndexed { p, _ -> ks.getOrNull(p) !in selected })
                            selected = emptySet()
                        },
                        onRemove = {
                            val ks = keysNow.value
                            Now.upNext.filterIndexed { p, _ -> ks.getOrNull(p) in selected }.sortedDescending().forEach(Now::remove)
                            selected = emptySet()
                        },
                    )
                }
            }
        }
    }
}

/** The song playing now: green title behind the playing bars (three dots when paused), and play or pause. */
@Composable
private fun CurrentRow(item: Item) {
    Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Cover(item.album.cover, 48.dp, 4.dp)
        Spacer(Modifier.width(12.2.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PlayingBars(12.2.dp)
                Spacer(Modifier.width(4.2.dp))
                Txt(item.track.title, 16f, color = C.green)
            }
            Spacer(Modifier.height(3.8.dp))
            Txt(item.track.artistLine(), 14f, color = C.sub)
        }
        Spacer(Modifier.width(12.dp))
        Box(Modifier.padding(bottom = 4.dp).size(32.dp).clip(CircleShape).background(Color.White).label(if (Now.playing) "Pause" else "Play").press(0.92f) { Now.toggle() }, contentAlignment = Alignment.Center) {
            if (Now.playing) Icon(G.Pause, 10.dp, Color.Black, back = Color.White) else Icon(G.Play, 9.5.dp, Color.Black, Modifier.padding(start = 2.2.dp), back = Color.White)
        }
    }
}

/** A song in the queue: a box to tick in Edit, the cover, title and artist, and the handle to drag it. */
@Composable
private fun QueueRow(item: Item, editing: Boolean, ticked: Boolean, modifier: Modifier = Modifier, queued: Boolean = false, handle: Boolean = true, by: String? = null, onClick: () -> Unit) {
    val shift by animateDpAsState(if (editing) 32.dp else 0.dp, tween(250, easing = FastOutSlowInEasing), label = "tick")
    Row(modifier.fillMaxWidth().height(64.dp).press(0.98f, onClick).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(shift).graphicsLayer { alpha = shift / 32.dp; clip = true }) {
            if (ticked) Box(Modifier.size(16.dp).clip(RoundedCornerShape(3.dp)).background(C.green), contentAlignment = Alignment.Center) {
                Icon(G.CheckSmall, 7.2.dp, Color(0xFF121212), Modifier.padding(top = 0.5.dp), back = C.green)
            } else Icon(G.Checkbox, 16.dp, BoxLine, back = SheetColor)
        }
        Cover(item.album.cover, 48.dp, 4.dp)
        Column(Modifier.weight(1f).padding(start = 12.2.dp)) {
            Txt(item.track.title, 16f)
            Spacer(Modifier.height(3.8.dp))
            // A song you added yourself: Spotify's green queue mark in front of the artist.
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (queued) { Icon(G.Queued, 11.4.dp, C.green, back = SheetColor); Spacer(Modifier.width(6.dp)) }
                Txt(item.track.artistLine(), 14f, color = C.sub)
            }
        }
        // In a Jam, as Spotify's: the round letter of who added it.
        if (by != null) Box(Modifier.padding(start = 8.dp, end = if (handle) 0.dp else 12.dp).label("Added by $by")) { Avatar(24.dp, by.take(1).uppercase(), scale = 0.5f, photo = null) }
        if (handle) Box(Modifier.size(48.dp).label("Move ${item.track.title}"), contentAlignment = Alignment.Center) { Icon(G.Handle, 9.1.dp, back = SheetColor) }
    }
}

/** Shuffle, Repeat and Timer as Spotify's three tiles; green when on. */
@Composable
private fun Tiles() {
    Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp).height(59.4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Tile(G.Shuffle, 21.dp, "Shuffle", Now.shuffle, Modifier.weight(1f)) { Now.toggleShuffle() }
        Tile(G.Loop, 21.dp, if (Now.repeat == androidx.media3.common.Player.REPEAT_MODE_ONE) "Repeat one" else "Repeat", Now.repeat != androidx.media3.common.Player.REPEAT_MODE_OFF, Modifier.weight(1f)) { Now.cycleRepeat() }
        Tile(G.Timer, 24.dp, Sleep.label()?.let { if (it == "end of track") "End of track" else it } ?: "Timer", Sleep.on, Modifier.weight(1f)) { Ask.open = Ask.Kind.Sleep }
    }
}

@Composable
private fun Tile(icon: G, size: androidx.compose.ui.unit.Dp, label: String, on: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val color = if (on) C.green else Color.White
    Box(modifier.height(59.4.dp).clip(RoundedCornerShape(8.dp)).background(Raised).label(label).press(0.96f, onClick)) {
        // Icons sit centred 19.2 dp from the top, whatever their height.
        Box(Modifier.align(Alignment.TopCenter).padding(top = 7.2.dp).height(24.dp), contentAlignment = Alignment.Center) { Icon(icon, size, color, back = Raised) }
        Txt(label, 11f, Modifier.align(Alignment.TopCenter).padding(top = 36.dp), color = color)
    }
}

/** Edit's bottom: clear the ticks, Move up (to play next) and Remove; grey until a song is ticked. */
@Composable
private fun EditBar(any: Boolean, onClear: () -> Unit, onMoveUp: () -> Unit, onRemove: () -> Unit) {
    val start by animateDpAsState(if (any) 16.dp else 24.dp, tween(200), label = "start")
    Row(Modifier.padding(start = start, top = 19.3.dp), verticalAlignment = Alignment.CenterVertically) {
        AnimatedVisibility(any, enter = fadeIn(tween(200)) + expandHorizontally(tween(200)), exit = fadeOut(tween(150)) + shrinkHorizontally(tween(200))) {
            Row {
                Box(Modifier.size(34.dp).clip(CircleShape).background(Raised).label("Clear selection").press(0.92f, onClear), contentAlignment = Alignment.Center) {
                    Icon(G.CloseSmall, 11.4.dp, back = Raised)
                }
                Spacer(Modifier.width(8.dp))
            }
        }
        Pill("Move up", any, onMoveUp)
        Spacer(Modifier.width(8.dp))
        Pill("Remove", any, onRemove)
    }
}

@Composable
private fun Pill(text: String, on: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(34.dp).clip(CircleShape).background(if (on) Raised else RaisedOff).then(if (on) Modifier.press(0.94f, onClick) else Modifier).padding(horizontal = 15.6.dp),
        contentAlignment = Alignment.Center,
    ) { Txt(text, 13.5f, color = if (on) Color.White else TextOff, weight = Bold) }
}

/** A song being dragged to another place in the queue; positions count in the list of songs that come next. */
private class QueueDrag {
    var from by mutableIntStateOf(-1)
    /** The finger, from the top of the list. */
    var y by mutableFloatStateOf(0f)
    /** Where the finger holds the row, from the row's top. */
    var grab = 0f
    var height = 0
    /** The slot it would land in: 0 is before the first song, n after the last. */
    var gap by mutableIntStateOf(-1)
    /** Where the lifted row's top goes when let go, from the top of the list. */
    private var slot = 0f
    /** How far the held row is lifted (its lighter colour), 0 to 1. */
    var lift by mutableFloatStateOf(0f)
    /** After letting go: the new order (row keys), shown at once until the player reports it. */
    var pending by mutableStateOf<List<String>?>(null)
    /** Moves the song at that position of the list to the other (your queue, or a taken-over speaker's). */
    var move: (Int, Int) -> Unit = { _, _ -> }

    fun measure(list: LazyListState, keys: List<String>) {
        val at = keys.withIndex().associate { (p, k) -> k to p }
        val rows = list.layoutInfo.visibleItemsInfo.mapNotNull { info -> at[info.key]?.let { it to info } }
        if (rows.isEmpty()) return
        val middle = y - grab + height / 2f
        gap = rows.firstOrNull { (_, info) -> info.offset + info.size / 2f > middle }?.first ?: (rows.last().first + 1)
        val q = if (gap > from) gap - 1 else gap
        slot = rows.firstOrNull { it.first == q }?.second?.offset?.toFloat() ?: (y - grab)
    }

    /** Glides the lifted row into its slot, then moves the song (or puts everything back when it stayed). */
    suspend fun end(keys: List<String>) {
        val p = from
        val q = if (gap > p) gap - 1 else gap
        kotlinx.coroutines.coroutineScope {
            launch { animate(y, slot + grab, animationSpec = tween(200, easing = FastOutSlowInEasing)) { v, _ -> y = v } }
            launch { animate(lift, 0f, animationSpec = tween(250)) { v, _ -> lift = v } }
        }
        if (gap >= 0 && q != p && p in keys.indices && q in keys.indices) {
            // Show the new order right away (no hidden or shifted rows), then tell the player.
            pending = keys.toMutableList().apply { add(q, removeAt(p)) }
            from = -1; gap = -1
            move(p, q)
        } else clear()
    }

    fun clear() { from = -1; gap = -1; pending = null }
}


/**
 * Drag a song up or down: grab its handle on the right, or press and hold anywhere on the row, as in Spotify.
 * Watched on the whole list, not on the row, so the drag keeps going when the row itself scrolls out of view.
 * Holding waits without taking the touch, so scrolling, swiping and tapping work as before until it fires.
 */
private fun Modifier.queueDrag(list: LazyListState, keys: State<List<String>>, drag: QueueDrag, zone: Float, scope: kotlinx.coroutines.CoroutineScope, onStart: () -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val ks = keys.value
        val hit = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key in ks && down.position.y >= it.offset && down.position.y < it.offset + it.size }
            ?: return@awaitEachGesture
        if (down.position.x < size.width - zone) {
            val slop = viewConfiguration.touchSlop
            val held = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                    if (!change.pressed || change.isConsumed || (change.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
                }
                @Suppress("UNREACHABLE_CODE") false
            }
            if (held != null) return@awaitEachGesture
        }
        down.consume()
        drag.grab = down.position.y - hit.offset
        drag.height = hit.size
        drag.y = down.position.y
        drag.from = ks.indexOf(hit.key)
        drag.lift = 0f
        scope.launch { animate(0f, 1f, animationSpec = tween(120)) { v, _ -> if (drag.from >= 0) drag.lift = v } }
        onStart()
        drag.measure(list, ks)
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            val change = event.changes.firstOrNull { it.id == down.id } ?: break
            change.consume()
            if (!change.pressed) break
            drag.y = change.position.y.coerceIn(0f, size.height.toFloat())
            drag.measure(list, keys.value)
        }
        val order = keys.value
        scope.launch { drag.end(order) }
    }
}
