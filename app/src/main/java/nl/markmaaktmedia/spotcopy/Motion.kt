package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset

/** One set of timings for everything that comes and goes: in a little slower than out, nothing jumps. */
object Motion {
    private val decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    private val accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val enter = tween<IntOffset>(320, easing = decelerate)
    val exit = tween<IntOffset>(220, easing = accelerate)
    val fadeIn = tween<Float>(260)
    val fadeOut = tween<Float>(200)
}

/** A tap without the grey press overlay. Also used to keep taps from falling through to what lies underneath. */
fun Modifier.tap(onClick: () -> Unit = {}): Modifier = clickable(interactionSource = null, indication = null, onClick = onClick)
