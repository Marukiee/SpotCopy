package nl.markmaaktmedia.spotcopy

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp

/**
 * The cover of a mix made for you, in the spirit of the covers Spotify makes for its own lists but our own: the first
 * artist's cover in two colours (deep shadows, bright light), a soft glow from the top corner, and "Daily Mix 1" on one
 * line in the bottom corner (Mark chose this over a small "Mix" above a big number, and the name as PixelPlayer has it).
 * Each mix has its own pair of colours. Everything comes in with the cover, never before it.
 */
@Composable
fun MixCover(art: Art.Mix, size: Dp, radius: Dp, modifier: Modifier = Modifier) {
    val (deep, light) = remember(art.n) { mixColours(art.n) }
    val filter = remember(deep, light) { ColorFilter.colorMatrix(duotone(deep, light)) }
    var loaded by remember(art.model) { mutableStateOf(art.model == null) }
    val show by animateFloatAsState(if (loaded) 1f else 0f, tween(180), label = "mix")
    Box(modifier.size(size).clip(RoundedCornerShape(radius)).background(C.tile)) {
        Box(Modifier.matchParentSize().graphicsLayer { alpha = show }.background(deep))
        coil.compose.AsyncImage(
            art.model, null, Modifier.matchParentSize(), contentScale = ContentScale.Crop, colorFilter = filter,
            onSuccess = { loaded = true }, onError = { loaded = true },
        )
        Box(
            Modifier.matchParentSize().graphicsLayer { alpha = show }.background(
                Brush.radialGradient(listOf(light.copy(alpha = 0.45f), Color.Transparent), center = androidx.compose.ui.geometry.Offset.Zero, radius = size.value * 2.2f),
            ),
        )
        Box(Modifier.matchParentSize().graphicsLayer { alpha = show }.background(Brush.verticalGradient(0.35f to Color.Transparent, 1f to deep.copy(alpha = 0.95f))))
        Txt(
            art.label ?: "Daily Mix ${art.n}", size.value * 0.11f,
            Modifier.align(Alignment.BottomStart).padding(start = size * 0.075f, bottom = size * 0.07f).graphicsLayer { alpha = show },
            color = Color.White, weight = Black,
        )
    }
}

/**
 * The mix's two colours, chosen by hand per mix so each looks its best and Mix 1 and Mix 2 are never alike: a deep one
 * for the shadows and a bright one on the other side of the colour wheel for the light, as two-colour posters do.
 */
private val pairs = listOf(
    0xFF1B2A80 to 0xFFFF8F8F, // deep blue, coral
    0xFF3B0F6E to 0xFFF7E26B, // purple, lemon
    0xFF0A3F3B to 0xFF78F0C6, // dark teal, mint
    0xFF6E0F1E to 0xFFFFB98C, // deep red, peach
    0xFF102544 to 0xFF8CC8FF, // navy, sky
    0xFF4B0E3B to 0xFFFF9FD5, // plum, pink
)
private fun mixColours(n: Int): Pair<Color, Color> = mixPair(n - 1)

/** The colour pair at this place in the list (the onboarding's welcome shows them all). */
fun mixPair(i: Int): Pair<Color, Color> = pairs[i.mod(pairs.size)].let { (d, l) -> Color(d) to Color(l) }

/** The colour of a mix's page (its header and the player behind it), the cover's deep colour. */
fun mixTint(n: Int): Long = pairs[(n - 1).mod(pairs.size)].first

/** A colour matrix that maps a picture's brightness onto two colours: dark to [deep], light to [light], a little more contrast. */
private fun duotone(deep: Color, light: Color): ColorMatrix {
    val k = 1.25f
    fun row(d: Float, l: Float): FloatArray {
        val span = (l - d) * k
        return floatArrayOf(span * 0.299f, span * 0.587f, span * 0.114f, 0f, (d + (l - d) * (0.5f - 0.5f * k)) * 255f)
    }
    return ColorMatrix(row(deep.red, light.red) + row(deep.green, light.green) + row(deep.blue, light.blue) + floatArrayOf(0f, 0f, 0f, 1f, 0f))
}
