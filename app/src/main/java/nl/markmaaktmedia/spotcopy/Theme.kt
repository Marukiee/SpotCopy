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
    val green = Color(0xFF1ED760)
}

/** Google Sans Flex with straight ends (rounded axis at 0): geometric, close to the feel of Spotify's type. */
@OptIn(ExperimentalTextApi::class)
private fun flex(weight: FontWeight) = Font(
    R.font.gflex_variable,
    weight = weight,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight.weight), FontVariation.Setting("ROND", 0f)),
)

val Sans = FontFamily(flex(FontWeight.Normal), flex(FontWeight.Medium), flex(FontWeight.SemiBold), flex(FontWeight.Bold), flex(FontWeight.ExtraBold))

private val tight = TextStyle(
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
        fontWeight = weight,
        maxLines = lines,
        overflow = TextOverflow.Ellipsis,
        // Big bold titles sit a little tighter, as Spotify's do.
        letterSpacing = (spacing ?: if (size >= 20f && weight >= FontWeight.Bold) -0.02f * size else 0f).sp,
        textAlign = align,
        lineHeight = (size * 1.25f).sp,
        style = tight,
    )
}

val Bold = FontWeight.Bold
val Semi = FontWeight.SemiBold
val Medium = FontWeight.Medium
val Black = FontWeight.ExtraBold
