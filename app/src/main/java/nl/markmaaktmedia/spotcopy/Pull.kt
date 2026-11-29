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

        fun go(to: Float, spec: AnimationSpec<Float>, then: () -> Unit = {}) {
            job?.cancel()
            job = scope.launch { animate(y, to, animationSpec = spec) { v, _ -> y = v }; then() }
        }
        fun settle(v: Float) {
            val to = when {
                v > 1500f -> if (y < half - 2f) half else h
                v < -1500f -> if (y > half + 2f) half else full
                else -> listOf(full, half, h).minBy { abs(it - y) }
            }
            if (to == h) go(h, Motion.down) { close.value() } else go(to, Motion.up)
        }
        // Where it stood when it was put away by the app (not dragged away), for coming back to it ([keepPlace]).
        var lastRest by remember { mutableFloatStateOf(half) }
        LaunchedEffect(open) {
            if (open) go(if (keepPlace) lastRest else half, Motion.up)
            else if (y < h) { if (y < h - 1f) lastRest = y; go(h, Motion.down) }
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
