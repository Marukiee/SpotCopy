package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/** What a swipe to one side does: the strip's colour, its icon, and whether the row goes away. */
class SwipeAction(val color: Color, val icon: G, val removes: Boolean = false, val reach: Float = 1f / 3f, val run: () -> Unit)

/** Swipe right on a song: add it to the queue (Spotify's green strip). */
fun queueSwipe(item: Item) = SwipeAction(C.green, G.SwipeQueue) { Now.addToQueue(listOf(item)); Toast.show("Added to queue") }

/**
 * A song row you can swipe sideways, as in Spotify: right to add it to the queue, left in the queue to take it out.
 * The row follows the finger one to one from the first touch over a coloured strip; the icon keeps its size in the
 * middle of the strip, cut off while the strip is narrower (measured on Spotify). Past the action's reach it buzzes
 * once, and letting go there does it. A row that is taken out slides away, the others spring back.
 */
@Composable
fun Swipe(back: Color, right: SwipeAction? = null, left: SwipeAction? = null, enabled: Boolean = true, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val view = androidx.compose.ui.platform.LocalView.current
    val feel = LocalHapticFeedback.current
    // As Spotify (read from the phone's vibration log): a tick past the threshold, another when back under it.
    fun threshold(on: Boolean) {
        if (android.os.Build.VERSION.SDK_INT >= 34) view.performHapticFeedback(if (on) android.view.HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE else android.view.HapticFeedbackConstants.GESTURE_THRESHOLD_DEACTIVATE)
        else if (on) feel.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
    }
    val r = rememberUpdatedState(right)
    val l = rememberUpdatedState(left)
    var dx by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    var job by remember { mutableStateOf<Job?>(null) }
    fun action(d: Float) = if (d > 0f) r.value else if (d < 0f) l.value else null
    fun past(d: Float) = action(d)?.let { abs(d) > width * it.reach } == true
    fun settle(to: Float, then: () -> Unit = {}) {
        job?.cancel()
        job = scope.launch {
            animate(dx, to, animationSpec = if (to == 0f) spring(dampingRatio = 0.8f, stiffness = 500f) else tween(200)) { v, _ -> dx = v }
            then()
        }
    }
    Box(
        Modifier.fillMaxWidth().onSizeChanged { width = it.width }.then(
            if (!enabled || (right == null && left == null)) Modifier else Modifier.pointerInput(Unit) {
                var first = true
                detectHorizontalDragGestures(
                    onDragStart = { job?.cancel(); first = true },
                    onHorizontalDrag = { change, amount ->
                        // The touch slop counts too, so the row is under the finger from where it was touched.
                        val step = if (first) amount + sign(amount) * viewConfiguration.touchSlop else amount
                        first = false
                        val was = past(dx)
                        val max = if (r.value != null) width * 0.75f else 0f
                        val min = if (l.value != null) -width * 0.75f else 0f
                        dx = (dx + step).coerceIn(min, max)
                        if (was != past(dx)) threshold(!was)
                        change.consume()
                    },
                    onDragEnd = {
                        val a = action(dx)
                        when {
                            a == null || !past(dx) -> settle(0f)
                            a.removes -> settle(sign(dx) * width) { a.run() }
                            else -> { a.run(); settle(0f) }
                        }
                    },
                    onDragCancel = { settle(0f) },
                )
            },
        ),
    ) {
        val a = action(dx)
        if (a != null) {
            val shown = with(LocalDensity.current) { abs(dx).toDp() }
            Box(Modifier.matchParentSize(), contentAlignment = if (dx > 0f) Alignment.CenterStart else Alignment.CenterEnd) {
                Box(Modifier.width(shown).fillMaxHeight().clipToBounds().background(a.color), contentAlignment = Alignment.Center) {
                    Box(Modifier.wrapContentWidth(unbounded = true), contentAlignment = Alignment.Center) { Icon(a.icon, 22.5.dp, Color.Black, back = a.color) }
                }
            }
        }
        Box(Modifier.offset { IntOffset(dx.roundToInt(), 0) }.background(back)) { content() }
    }
}
