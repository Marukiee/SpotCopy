package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * How a row of chips moves (UI-eisen ANI-05): a chip that goes fades out in 180 ms, quick at first; one that comes fades
 * in over 240 ms once the going one is nearly gone, so two chips are never both seen in one place; the ones that stay
 * slide to their new place in 300 ms. A chip sliding to the front waits until the chips it passes have nearly faded, so it
 * doesn't slide over them while they can still be read; one sliding back goes at once, ahead of the chips that come in
 * behind it. A fixed tween, as chips are tapped back and forth.
 */
private object ChipMotion {
    val ease = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    const val SLIDE = 300
    const val IN = 240
    const val OUT = 180
    /** How long a coming chip waits, and a chip sliding to the front: until a going chip is nearly gone. */
    const val WAIT_IN = 120
    const val WAIT_SLIDE = 90
}

private class ChipSlot(shown: Boolean) {
    val alpha = Animatable(if (shown) 1f else 0f)
    var x: Animatable<Float, AnimationVector1D>? = null
    /** Where it is sliding to, so one move starts only once however often the row is placed. */
    var aim = Float.NaN
    var going = false
}

/**
 * A row of filter chips as on Spotify. Choosing one turns it green and slides it to the front behind the round cross,
 * which fades in; the others fade out where they stand. The cross brings them back the same way. Nothing is squeezed or
 * cut off on the way and the gaps never jump: a chip that goes keeps its place until it has faded, and only the chips
 * that stay take part in the spacing. [keys] are the chips shown, in order; [chip] draws one. With [scroll] (the state
 * of a horizontalScroll in [modifier]) the row also glides back to its start when the chips change.
 */
@Composable
fun <K : Any> ChipRow(keys: List<K>, modifier: Modifier = Modifier, gap: Dp = 8.dp, scroll: ScrollState? = null, chip: @Composable (K) -> Unit) {
    val scope = rememberCoroutineScope()
    val slots = remember { LinkedHashMap<K, ChipSlot>() }
    // Bumped when a chip that went is dropped, so the row composes again without it.
    var dropped by remember { mutableIntStateOf(0) }
    dropped
    // The chips there when the row first shows stand at once; only later changes fade.
    val fresh = slots.isEmpty()
    keys.forEach { k -> slots.getOrPut(k) { ChipSlot(shown = fresh) }.going = false }
    slots.forEach { (k, s) -> if (k !in keys) s.going = true }
    // Going chips underneath, so the chosen one slides over them as they fade.
    val drawn = slots.entries.filter { it.value.going }.map { it.key to it.value } + keys.map { it to slots.getValue(it) }

    LaunchedEffect(keys) {
        slots.entries.toList().forEach { (k, s) ->
            launch {
                if (s.going) {
                    s.alpha.animateTo(0f, tween(ChipMotion.OUT, easing = LinearOutSlowInEasing))
                    if (s.going && slots[k] === s) { slots.remove(k); dropped++ }
                } else if (s.alpha.value < 1f) {
                    s.alpha.animateTo(1f, tween(ChipMotion.IN, delayMillis = if (s.alpha.value == 0f) ChipMotion.WAIT_IN else 0))
                }
            }
        }
        scroll?.let { launch { it.animateScrollTo(0, tween(ChipMotion.SLIDE, easing = ChipMotion.ease)) } }
    }

    Layout(
        content = { drawn.forEach { (k, s) -> key(k) { Box(Modifier.graphicsLayer { alpha = s.alpha.value }) { chip(k) } } } },
        modifier = modifier,
    ) { measurables, constraints ->
        // Every chip at its own width, never squeezed.
        val placeables = measurables.map { it.measure(Constraints(maxHeight = constraints.maxHeight)) }
        val space = gap.roundToPx()
        // Where the chips that stay go: one after the other, as a Row with this gap puts them.
        val targets = FloatArray(drawn.size)
        var x = 0
        drawn.forEachIndexed { i, (_, s) -> if (!s.going) { targets[i] = x.toFloat(); x += placeables[i].width + space } }
        // Room for the going chips too while they fade, so a scrolling row doesn't jump back under them.
        var width = (x - space).coerceAtLeast(0)
        drawn.forEachIndexed { i, (_, s) -> if (s.going) width = maxOf(width, ((s.x?.value ?: 0f) + placeables[i].width).roundToInt()) }
        val height = (placeables.maxOfOrNull { it.height } ?: 0).coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(width.coerceIn(constraints.minWidth, constraints.maxWidth), height) {
            drawn.forEachIndexed { i, (_, s) ->
                if (!s.going) {
                    val target = targets[i]
                    val at = s.x
                    if (at == null) { s.x = Animatable(target); s.aim = target }
                    else if (s.aim != target) {
                        s.aim = target
                        // A move that is already under way turns at once, without stopping.
                        val wait = if (!at.isRunning && target < at.value) ChipMotion.WAIT_SLIDE else 0
                        // With Reduce animations nothing moves: the chip is at its new place at once, and only fades.
                        scope.launch { if (Prefs.reduce) at.snapTo(target) else at.animateTo(target, tween(ChipMotion.SLIDE, wait, ChipMotion.ease)) }
                    }
                }
                val p = placeables[i]
                p.placeRelative((s.x?.value ?: targets[i]).roundToInt(), (height - p.height) / 2, zIndex = if (s.going) 0f else 1f)
            }
        }
    }
}
