package io.github.purecam.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/** The one accent colour. It only ever means "this is on" or "this is selected". */
val Amber = Color(0xFFFFC340)
val RecordRed = Color(0xFFFF3B30)
val Scrim = Color(0x99000000)
val Surface1 = Color(0xFF16181C)
val Dim = Color.White.copy(alpha = 0.65f)

@Composable
fun PureTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Amber,
            onPrimary = Color.Black,
            background = Color.Black,
            surface = Surface1,
            surfaceContainerLow = Surface1,
            onSurface = Color.White,
        ),
        content = content,
    )
}
