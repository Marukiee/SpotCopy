package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A song row you can swipe sideways, as in Spotify: swipe right on a song to add it to the queue, swipe left in the
 * queue to take it out. The row follows the finger over a coloured strip with the icon; past a third of the width
 * it buzzes once, and letting go there does [onSwipe]. A row that is taken out slides away, the others spring back.
 */
@Composable
fun Swipe(
    toRight: Boolean,
    color: Color,
    icon: G,
    iconColor: Color,
    back: Color,
    removes: Boolean = false,
    enabled: Boolean = true,
    onSwipe: () -> Unit,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val feel = LocalHapticFeedback.current
    var dx by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableIntStateOf(1) }
    var job by remember { mutableStateOf<Job?>(null) }
    val sign = if (toRight) 1f else -1f
    fun settle(to: Float, then: () -> Unit = {}) {
        job?.cancel()
        job = scope.launch {
            animate(dx, to, animationSpec = if (to == 0f) spring(dampingRatio = 0.8f, stiffness = 500f) else tween(200)) { v, _ -> dx = v }
            then()
        }
    }
    Box(
        Modifier.fillMaxWidth().onSizeChanged { width = it.width }.then(
            if (!enabled) Modifier else Modifier.pointerInput(toRight) {
                detectHorizontalDragGestures(
                    onDragStart = { job?.cancel() },
                    onHorizontalDrag = { change, amount ->
                        val was = abs(dx) > width / 3f
                        dx = (dx + amount).let { if (toRight) it.coerceIn(0f, width * 0.75f) else it.coerceIn(-width * 0.75f, 0f) }
                        if (!was && abs(dx) > width / 3f) feel.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        change.consume()
                    },
                    onDragEnd = {
                        when {
                            abs(dx) <= width / 3f -> settle(0f)
                            removes -> settle(sign * width) { onSwipe() }
                            else -> { onSwipe(); settle(0f) }
                        }
                    },
                    onDragCancel = { settle(0f) },
                )
            },
        ),
    ) {
        if (dx != 0f) {
            val reach = (abs(dx) / (width / 3f)).coerceIn(0f, 1f)
            Box(Modifier.matchParentSize().background(color), contentAlignment = if (toRight) Alignment.CenterStart else Alignment.CenterEnd) {
                Box(Modifier.padding(horizontal = 24.dp).graphicsLayer { alpha = reach; scaleX = 0.6f + 0.4f * reach; scaleY = 0.6f + 0.4f * reach }) {
                    Icon(icon, 22.dp, iconColor, back = color)
                }
            }
        }
        Box(Modifier.offset { IntOffset(dx.roundToInt(), 0) }.background(back)) { content() }
    }
}
