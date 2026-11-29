package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

/**
 * A line that doesn't fit runs sideways instead of ending in dots, as Spotify's song title and artist line in the
 * player and the mini player. It moves as Android's own marquee, which Spotify's screenshots match: it waits 1.2 s,
 * runs left at 30 dp a second until a copy that follows a third of the width behind it has taken its place, and starts
 * over. The edges fade over 12 dp (measured on Spotify's player): the right one while text runs past it, the left one
 * once the text has moved off its start. A line that fits just stands. With Reduce animations it stands too, with the
 * faded end. [running] false holds it at its start (a song beside the one playing, or a player out of sight).
 */
@Composable
fun Marquee(
    text: String,
    size: Float,
    modifier: Modifier = Modifier,
    color: Color = C.text,
    weight: FontWeight = FontWeight.Normal,
    running: Boolean = true,
) {
    var boxW by remember { mutableIntStateOf(0) }
    var textW by remember { mutableIntStateOf(0) }
    val scroll = remember { Animatable(0f) }
    val density = LocalDensity.current
    val over = boxW > 0 && textW > boxW
    val moves = over && running && !Prefs.reduce
    val gap = boxW / 3f
    LaunchedEffect(text, moves, boxW, textW) {
        scroll.snapTo(0f)
        if (!moves) return@LaunchedEffect
        val perMs = with(density) { 30.dp.toPx() } / 1000f
        val distance = textW + gap
        while (true) {
            delay(1200)
            scroll.animateTo(distance, tween((distance / perMs).roundToInt(), easing = LinearEasing))
            scroll.snapTo(0f)
        }
    }
    Box(
        modifier.clipToBounds().onSizeChanged { boxW = it.width }
            .graphicsLayer { compositingStrategy = if (over) CompositingStrategy.Offscreen else CompositingStrategy.Auto }
            .drawWithContent {
                drawContent()
                if (!over) return@drawWithContent
                val edge = 12.dp.toPx()
                // The left edge fades in as the text leaves it, and stops fading once the copy comes near (Android's rule).
                val s = scroll.value
                val left = if (s > 0f && s <= textW + boxW / 6f) (s / edge).coerceAtMost(1f) * edge else 0f
                if (left > 0f) drawRect(
                    Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), startX = 0f, endX = left),
                    size = Size(left, this.size.height), blendMode = BlendMode.DstIn,
                )
                drawRect(
                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = this.size.width - edge, endX = this.size.width),
                    topLeft = Offset(this.size.width - edge, 0f), size = Size(edge, this.size.height), blendMode = BlendMode.DstIn,
                )
            },
    ) {
        // Laid out at its whole width (so never cut short with dots); the box shows what fits.
        Txt(
            text, size,
            Modifier.wrapContentWidth(Alignment.Start, unbounded = true).onSizeChanged { textW = it.width }.graphicsLayer { translationX = -scroll.value },
            color = color, weight = weight,
        )
        if (moves) Txt(
            text, size,
            Modifier.wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer { translationX = textW + gap - scroll.value },
            color = color, weight = weight,
        )
    }
}
