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
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.graphicsLayer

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

/**
 * Spotify's own letter is Spotify Mix drawn 0.967 as wide (measured by the Mac session over 70 letters per weight on
 * open.spotify.com, and it fits "This phone" on the Oppo); with an imported Mix the text is narrowed the same way.
 */
val narrow: TextGeometricTransform? get() = if (OwnFont.family != null) TextGeometricTransform(scaleX = 0.967f) else null

internal val tight get() = TextStyle(
    fontFamily = Sans,
    textGeometricTransform = narrow,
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
        // Titles (bold from 20 sp) are Spotify's title letter: every letter 0.019 em closer at 700 and 0.015 em at 800
        // (measured on open.spotify.com). Figtree was set 0.019 em closer at every title size to look like it.
        letterSpacing = (spacing ?: if (size >= 20f && weight >= FontWeight.Bold) (if (OwnFont.family != null && size >= 36f) -0.015f else -0.019f) * size else 0f).sp,
        textAlign = align,
        lineHeight = (size * 1.25f).sp,
        style = tight,
    )
}

/**
 * Two texts on one line, the first bold and the second lighter after a dot, that fade out at the end instead of an
 * ellipsis: Spotify's mini player while the music plays on another device ("Song • Artist").
 */
@Composable
fun TxtPair(first: String, second: String, textSize: Float, modifier: Modifier = Modifier, secondColor: Color = C.sub) {
    val text = androidx.compose.ui.text.buildAnnotatedString {
        pushStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.Bold)); append(first); pop()
        pushStyle(androidx.compose.ui.text.SpanStyle(color = secondColor)); append(" \u2022 $second"); pop()
    }
    Text(
        text,
        modifier.graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            val fade = 28.dp.toPx()
            drawRect(
                androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = size.width - fade, endX = size.width),
                blendMode = androidx.compose.ui.graphics.BlendMode.DstIn,
            )
        },
        color = C.text, fontSize = textSize.sp, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
        lineHeight = (textSize * 1.25f).sp, style = tight,
    )
}

val Bold = FontWeight.Bold
val Semi = FontWeight.SemiBold
val Medium = FontWeight.Medium
val Black = FontWeight.ExtraBold
