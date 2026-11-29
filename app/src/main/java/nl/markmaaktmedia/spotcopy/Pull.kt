package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How Spotify's big sheets move, measured on its queue on the Oppo (29 Nov 2026, 120 fps): Android's own bottom sheet
 * physics. Every move slows down as Android's ViewDragHelper does it (quintic: fast at first, gently in), opening and
 * closing in about 430 ms, settling after a drag in at most 600 ms. Let go, it closes when where it would end up (a
 * tenth of a second at the finger's speed) is past half of the way down, else it goes back: dragged 36 % down and let go
 * at 1300 px/s it came back, at 63 % it closed, and a short quick flick came back too.
 */
object SheetMotion {
    val ease = androidx.compose.animation.core.Easing { t -> val u = 1f - t; 1f - u * u * u * u * u }

    /** ViewDragHelper's time for [delta] px: from a tap or Back a quarter second plus the share of the [height]; after a drag from the finger's speed. */
    fun ms(delta: Float, velocity: Float, width: Float, height: Float, minFling: Float): Int {
        val d = abs(delta)
        if (d < 0.5f) return 0
        val v = abs(velocity)
        val time = if (v >= minFling) {
            val ratio = minOf(1f, d / width)
            val half = width / 2f
            val distance = half + half * kotlin.math.sin((ratio - 0.5f) * 0.3f * Math.PI.toFloat() / 2f)
            4 * kotlin.math.round(1000f * distance / v).toInt()
        } else ((d / height + 1f) * 256f).toInt()
        return minOf(time, 600)
    }

    /** Where a sheet let go at [y] with speed [v] (px/s, down is positive) goes: [full] at the top, [half] where it opens, [h] closed. */
    fun target(y: Float, v: Float, full: Float, half: Float, h: Float, minFling: Float): Float = when {
        v <= -minFling -> if (y > half + 2f) half else full
        (y + v * 0.1f - half) / (h - half) > 0.5f -> h
        abs(v) < minFling -> if (abs(y - full) < abs(y - half)) full else half
        else -> half
    }

    fun spec(ms: Int): AnimationSpec<Float> = androidx.compose.animation.core.tween(ms, easing = ease)
}

/** What a pull sheet's content needs: the scroll link for its list and the drag for its top. */
class Pull(val nested: NestedScrollConnection, val head: Modifier)

/**
 * Spotify's big sheets (Connect, as the queue): over a dark scrim, the sheet opens with its top at [top] of the
 * screen, drags up to the status bar and down to close, and scrolling its list pulls it along first. [bottom] stays on
 * the screen's lower edge and goes down with the sheet when it closes.
 */
@Composable
fun PullSheet(open: Boolean, onClose: () -> Unit, top: Float, keepPlace: Boolean = false, bottom: @Composable () -> Unit = {}, content: @Composable (Pull) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val h = constraints.maxHeight.toFloat()
        val full = with(density) { WindowInsets.statusBars.asPaddingValues().calculateTopPadding().toPx() }
        val half = h * top
        val scope = rememberCoroutineScope()
        val close = rememberUpdatedState(onClose)
        var y by remember { mutableFloatStateOf(h) }
        var job by remember { mutableStateOf<Job?>(null) }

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
        // Where it stood when it was put away by the app (not dragged away), for coming back to it ([keepPlace]).
        var lastRest by remember { mutableFloatStateOf(half) }
        LaunchedEffect(open) {
            if (open) go(if (keepPlace) lastRest else half)
            else if (y < h) { if (y < h - 1f) lastRest = y; go(h) }
        }
        if (!open && y >= h - 0.5f) return@BoxWithConstraints

        val shown = ((h - y) / (h - half)).coerceIn(0f, 1f)
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.7f * shown)).tap { close.value() })
        val nested = remember(full, half, h) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y >= 0f || y <= full) return Offset.Zero
                    job?.cancel()
                    val to = (y + available.y).coerceAtLeast(full)
                    val used = to - y
                    y = to
                    return Offset(0f, used)
                }
                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                    if (source != NestedScrollSource.UserInput || available.y <= 0f) return Offset.Zero
                    job?.cancel()
                    val to = (y + available.y).coerceAtMost(h)
                    val used = to - y
                    y = to
                    return Offset(0f, used)
                }
                override suspend fun onPreFling(available: Velocity): Velocity {
                    if (y <= full + 0.5f) return Velocity.Zero
                    settle(available.y)
                    return available
                }
            }
        }
        val drag = rememberDraggableState { d -> job?.cancel(); y = (y + d).coerceIn(full, h) }
        val head = Modifier.draggable(drag, Orientation.Vertical, onDragStopped = { v -> settle(v) })
        Box(
            Modifier.offset { IntOffset(0, y.roundToInt()) }.fillMaxWidth().height(with(density) { (h - full).toDp() })
                .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)).background(Color(0xFF1F1F1F)).tap(),
        ) { content(Pull(nested, head)) }
        Box(Modifier.align(Alignment.BottomCenter).offset { IntOffset(0, max(0f, y - half).roundToInt()) }.fillMaxWidth()) { bottom() }
    }
}
