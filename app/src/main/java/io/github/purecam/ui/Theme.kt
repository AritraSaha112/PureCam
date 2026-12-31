package io.github.purecam.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import io.github.purecam.R
import io.github.purecam.camera.Mode

/*
 * Colour system. All accents have the same lightness in OKLCH (0.80), so no mode shouts louder than another
 * and all read equally well (contrast 9.9 to 11.2 on Ink). Each mode has its own hue and a neighbour about 30°
 * away for gradients. Everything that touches the photo itself is neutral, because a tint next to a picture
 * changes how its colours look.
 */
@Immutable
class Accent(val main: Color, val second: Color) {
    /** Text and icons on top of the accent. */
    val on: Color get() = Ink
    val brush: Brush get() = Brush.linearGradient(listOf(main, second))
}

private val Astro = Accent(Color(0xFF63CDF6), Color(0xFFB3B6FF))
private val Night = Accent(Color(0xFFB3B6FF), Color(0xFF89C3FF))
private val Video = Accent(Color(0xFFFFA194), Color(0xFFFFA565))
private val Photo = Accent(Color(0xFF15DBBE), Color(0xFF7ED682))
private val Portrait = Accent(Color(0xFFFF98C7), Color(0xFFE99DF5))
private val Pro = Accent(Color(0xFFE8B53B), Color(0xFFFFA751))

fun accentOf(mode: Mode) = when (mode) {
    Mode.ASTRO -> Astro
    Mode.NIGHT -> Night
    Mode.VIDEO -> Video
    Mode.PHOTO -> Photo
    Mode.PORTRAIT -> Portrait
    Mode.PRO -> Pro
}

val LocalAccent = compositionLocalOf { Photo }

/** Red means one thing only: recording. */
val RecordRed = Color(0xFFFF4B3E)

// Neutrals: near-black with a trace of blue, in even steps of lightness
val Ink = Color(0xFF080A0F)
val Surface1 = Color(0xFF121419)
val Surface2 = Color(0xFF1C1E24)
val Surface3 = Color(0xFF26292F)
val Dim = Color.White.copy(alpha = 0.64f)

/** Controls that float over the picture. */
val Glass = Color(0xB8121419)
val Scrim = Color(0x99080A0F)
val GlassEdge = Brush.verticalGradient(listOf(Color.White.copy(alpha = 0.20f), Color.White.copy(alpha = 0.05f)))

val Figtree = FontFamily(
    Font(R.font.figtree_medium, FontWeight.Medium),
    Font(R.font.figtree_medium, FontWeight.Normal),
    Font(R.font.figtree_semibold, FontWeight.SemiBold),
    Font(R.font.figtree_bold, FontWeight.Bold),
)

// Five text styles. Numbers have equal widths, so values don't jitter while they change.
private const val TABULAR = "tnum"
val HeadlineStyle = TextStyle(fontFamily = Figtree, fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
val TitleStyle = TextStyle(fontFamily = Figtree, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR)
val LabelStyle = TextStyle(fontFamily = Figtree, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR)
val CaptionStyle = TextStyle(fontFamily = Figtree, fontSize = 13.sp, fontWeight = FontWeight.Medium, fontFeatureSettings = TABULAR)
val TinyStyle = TextStyle(fontFamily = Figtree, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = TABULAR)

@Composable
fun PureTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Photo.main,
            onPrimary = Ink,
            background = Ink,
            surface = Surface1,
            surfaceContainerLow = Surface1,
            onSurface = Color.White,
        ),
        typography = Typography(bodyLarge = TitleStyle, bodyMedium = LabelStyle, bodySmall = CaptionStyle, labelLarge = LabelStyle),
        content = content,
    )
}

/** Everything inside takes the colours of [mode]. */
@Composable
fun ModeColours(mode: Mode, content: @Composable () -> Unit) =
    CompositionLocalProvider(LocalAccent provides accentOf(mode), content = content)
