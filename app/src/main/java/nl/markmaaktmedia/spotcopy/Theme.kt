package nl.markmaaktmedia.spotcopy

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

object C {
    val bg = Color(0xFF121212)
    val tile = Color(0xFF2A2A2A)
    val chip = Color(0xFF2A2A2A)
    val sheet = Color(0xFF1F1F1F)
    val text = Color.White
    val sub = Color(0xFFB3B3B3)
    val dim = Color(0xFF7A7A7A)
    /** A row picked up to move it. */
    val lift = Color(0xFF282828)
    val green = Color(0xFF1ED760)
}

/**
 * Figtree: of 40 free typefaces laid over Spotify's own title letters (Spotify Mix), the closest (PixelPlayer Mac
 * measured it: 78 % of the pixels the same). One variable file covers every weight.
 */
@OptIn(ExperimentalTextApi::class)
private fun figtree(weight: FontWeight) = Font(R.font.figtree_variable, weight = weight, variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight)))

private val Figtree = FontFamily(figtree(FontWeight.Normal), figtree(FontWeight.Medium), figtree(FontWeight.SemiBold), figtree(FontWeight.Bold), figtree(FontWeight.ExtraBold))

/** The typeface: one you imported in Settings (Spotify Mix), else Figtree. Read in composition, so a switch shows at once. */
val Sans: FontFamily get() = OwnFont.family ?: Figtree

private val tight get() = TextStyle(
    fontFamily = Sans,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
)

@Composable
fun Txt(
    text: String,
    size: Float,
    modifier: Modifier = Modifier,
    color: Color = C.text,
    weight: FontWeight = FontWeight.Normal,
    lines: Int = 1,
    align: TextAlign? = null,
    spacing: Float? = null,
) {
    Text(
        text,
        modifier,
        color = color,
        fontSize = size.sp,
        // Measured with Spotify Mix on the Oppo: bold text up to 24 sp (sheet titles, page and section headers) is 700;
        // only the big titles of lists, albums and artists are 800 ("Very high" at 32 sp in Connect is still 700).
        fontWeight = if (size >= 36f && weight >= FontWeight.Bold) FontWeight.ExtraBold else weight,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        // Titles (big and bold): weight 800, as Spotify's measured. Figtree also sits 0.019 em tighter to look like Spotify
        // Mix; an imported Mix has its own spacing, so then nothing is changed.
        letterSpacing = (spacing ?: if (OwnFont.family == null && size >= 20f && weight >= FontWeight.Bold) -0.019f * size else 0f).sp,
        textAlign = align,
        lineHeight = (size * 1.25f).sp,
        style = tight,
    )
}

val Bold = FontWeight.Bold
val Semi = FontWeight.SemiBold
val Medium = FontWeight.Medium
val Black = FontWeight.ExtraBold
