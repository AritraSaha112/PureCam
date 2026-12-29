package io.github.purecam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Look
import kotlin.math.abs
import kotlin.math.roundToInt

private val APERTURES = listOf(1.4f, 2f, 2.8f, 4f, 5.6f, 8f, 11f, 16f)

@Composable
fun LooksStrip(engine: CameraEngine) {
    val ui = engine.ui
    Panel {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Look.entries) { look ->
                val selected = look == ui.look
                Column(
                    Modifier.width(64.dp).selectable(selected = selected) { engine.setLook(look) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    LookSwatch(look, selected)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        look.title, color = if (selected) Amber else Color.White, style = TinyStyle,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** A small sample image (sky, skin, foliage) rendered through the look's colour matrix. */
@Composable
private fun LookSwatch(look: Look, selected: Boolean) {
    val brush = remember(look) {
        val m = look.matrix()?.array
        val samples = listOf(Color(0xFF5B8FD6), Color(0xFFE2A27E), Color(0xFF4F8A3C), Color(0xFF2B2B2B))
        Brush.verticalGradient(
            samples.map { c ->
                if (m == null) return@map c
                val r = c.red * 255
                val g = c.green * 255
                val b = c.blue * 255
                fun ch(o: Int) = ((m[o] * r + m[o + 1] * g + m[o + 2] * b + m[o + 4]) / 255f).coerceIn(0f, 1f)
                Color(ch(0), ch(5), ch(10))
            },
        )
    }
    Box(
        Modifier
            .size(48.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(brush)
            .border(2.dp, if (selected) Amber else Color.White.copy(alpha = 0.16f), RoundedCornerShape(12.dp)),
    )
}

@Composable
fun ApertureSlider(engine: CameraEngine) {
    val ui = engine.ui
    val idx = APERTURES.indices.minBy { abs(APERTURES[it] - ui.aperture) }
    Panel {
        Row {
            Text("Blur  ƒ${fmtF(ui.aperture)}", Modifier.weight(1f), color = Color.White, style = LabelStyle)
            Text("Applied after the shot", color = Dim, style = CaptionStyle)
        }
        Slider(
            value = idx.toFloat(),
            onValueChange = { engine.setAperture(APERTURES[it.roundToInt().coerceIn(0, APERTURES.lastIndex)]) },
            valueRange = 0f..APERTURES.lastIndex.toFloat(),
            steps = APERTURES.size - 2,
            colors = sliderColors(),
        )
    }
}
