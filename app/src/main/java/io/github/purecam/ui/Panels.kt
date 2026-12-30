package io.github.purecam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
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

/** What the camera sees right now, in every look at once. */
@Composable
fun LooksStrip(engine: CameraEngine, live: () -> ImageBitmap?) {
    val ui = engine.ui
    val haptic = LocalHapticFeedback.current
    val list = rememberLazyListState(Look.entries.indexOf(ui.look).coerceAtLeast(1) - 1)
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp).glass(RoundedCornerShape(24.dp))) {
        LazyRow(state = list, contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(Look.entries) { look ->
                LookCard(look, look == ui.look, live) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    engine.setLook(look)
                }
            }
        }
    }
}

@Composable
private fun LookCard(look: Look, selected: Boolean, live: () -> ImageBitmap?, onClick: () -> Unit) {
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(16.dp)
    val filter = remember(look) { look.matrix()?.let { ColorFilter.colorMatrix(ColorMatrix(it.array.copyOf())) } }
    val lifted = animateFloatAsState(if (selected) 1f else 0.94f, spring(dampingRatio = 0.6f, stiffness = 500f), label = "look")
    Box(
        Modifier
            .size(76.dp, 100.dp)
            .graphicsLayer { scaleX = lifted.value; scaleY = lifted.value }
            .clip(shape)
            .background(Surface3)
            .border(if (selected) 2.5.dp else 1.dp, if (selected) accent.brush else GlassEdge, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.BottomCenter,
    ) {
        Canvas(Modifier.matchParentSize()) {
            // read while drawing: a new viewfinder frame only redraws the cards
            val img = live()
            if (img != null) {
                val s = maxOf(size.width / img.width, size.height / img.height)
                val w = (img.width * s).roundToInt()
                val h = (img.height * s).roundToInt()
                drawImage(
                    img, dstOffset = IntOffset(((size.width - w) / 2).roundToInt(), ((size.height - h) / 2).roundToInt()),
                    dstSize = IntSize(w, h), colorFilter = filter,
                )
            } else {
                drawRect(Brush.verticalGradient(listOf(Color(0xFF5B8FD6), Color(0xFFE2A27E), Color(0xFF4F8A3C))), colorFilter = filter)
            }
            drawRect(Brush.verticalGradient(0.45f to Color.Transparent, 1f to Ink.copy(alpha = 0.85f)))
        }
        Text(
            look.title, Modifier.padding(horizontal = 6.dp, vertical = 8.dp), color = if (selected) accent.main else Color.White,
            style = TinyStyle, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
        )
    }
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
        PureSlider(
            value = idx.toFloat(),
            onValueChange = { engine.setAperture(APERTURES[it.roundToInt().coerceIn(0, APERTURES.lastIndex)]) },
            valueRange = 0f..APERTURES.lastIndex.toFloat(),
            steps = APERTURES.size - 2,
        )
    }
}
