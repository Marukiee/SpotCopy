package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics

/** One set of timings for everything that comes and goes: in a little slower than out, nothing jumps. */
object Motion {
    private val decelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    private val accelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)
    val enter = tween<IntOffset>(320, easing = decelerate)
    val exit = tween<IntOffset>(220, easing = accelerate)
    val fadeIn = tween<Float>(260)
    val fadeOut = tween<Float>(200)
    val up = tween<Float>(340, easing = decelerate)
    val down = tween<Float>(260, easing = accelerate)
    /** Spotify's buttons and chips: scale and colour in 0.15 s, cubic-bezier(0.3, 0, 0, 1). */
    val tap = CubicBezierEasing(0.3f, 0f, 0f, 1f)
}

/** A tap without the grey press overlay. Also used to keep taps from falling through to what lies underneath. */
fun Modifier.tap(onClick: () -> Unit = {}): Modifier = clickable(interactionSource = null, indication = null, onClick = onClick)

/** A name for a button that shows only an icon, for TalkBack (and for tests that tap by name). */
fun Modifier.label(text: String): Modifier = this.then(Modifier.semantics { contentDescription = text; role = Role.Button })
