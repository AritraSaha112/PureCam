package io.github.purecam.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
import io.github.purecam.camera.CameraEngine
import kotlinx.coroutines.delay
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

// Spacing is a 4 dp grid; touch targets are at least 48 dp.
val Touch = 48.dp

/** Floating control: dark glass with a lit upper edge. */
fun Modifier.glass(shape: Shape = CircleShape): Modifier = clip(shape).background(Glass).border(1.dp, GlassEdge, shape)

/** Turns icons and labels with the phone. Read in the draw phase, so turning costs no recomposition. */
fun Modifier.turn(degrees: () -> Float) = graphicsLayer { rotationZ = degrees() }

@Composable
fun BarIcon(icon: ImageVector, description: String, rot: () -> Float, active: Boolean = false, onClick: () -> Unit) {
    val accent = LocalAccent.current
    val tint by animateColorAsState(if (active) accent.main else Color.White, tween(200), label = "icon")
    IconButton(onClick = onClick, modifier = Modifier.size(Touch)) {
        Icon(icon, description, Modifier.size(22.dp).turn(rot), tint = tint)
    }
}

/** Rounded chip with a 48 dp touch target. An active chip is filled with the mode's colour. */
@Composable
fun Chip(
    text: String,
    modifier: Modifier = Modifier,
    description: String = text,
    active: Boolean = false,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    maxWidth: Int = 220,
    onClick: () -> Unit,
) {
    val accent = LocalAccent.current
    val color = (if (active) accent.on else Color.White).copy(alpha = if (enabled) 1f else 0.4f)
    Box(
        modifier
            .heightIn(min = Touch)
            .widthIn(min = Touch)
            .selectable(
                selected = active, enabled = enabled, role = Role.Button,
                interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick,
            )
            .semantics(mergeDescendants = true) { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            (if (active) Modifier.clip(CircleShape).background(accent.brush) else Modifier.glass())
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = color)
            Text(text, Modifier.widthIn(max = maxWidth.dp), color = color, style = LabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Card that opens above the zoom buttons (looks, aperture, pro sliders). */
@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .glass(RoundedCornerShape(24.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
        content = content,
    )
}

/** The filled part runs through the mode's two colours; steps snap without drawing a row of dots. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PureSlider(value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>, steps: Int = 0) {
    val accent = LocalAccent.current
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        thumb = {
            Box(Modifier.size(24.dp).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(accent.brush))
            }
        },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val span = state.valueRange.endInclusive - state.valueRange.start
                val at = if (span > 0f) ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f) else 0f
                val r = CornerRadius(size.height / 2)
                drawRoundRect(Color.White.copy(alpha = 0.16f), cornerRadius = r)
                drawRoundRect(
                    Brush.horizontalGradient(listOf(accent.second, accent.main), endX = (size.width * at).coerceAtLeast(1f)),
                    size = Size(size.width * at, size.height), cornerRadius = r,
                )
            }
        },
    )
}

/** Small passive label over the picture. */
@Composable
fun Readout(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier.glass().padding(horizontal = 12.dp, vertical = 5.dp), color = Color.White, style = CaptionStyle)
}

/** Notes from the camera appear at the top of the picture, out of the way of the controls, and leave by themselves. */
@Composable
fun MessagePill(engine: CameraEngine, modifier: Modifier) {
    val now = engine.ui.message
    // keeps the words while the pill fades out
    var shown by remember { mutableStateOf("") }
    LaunchedEffect(now) {
        if (now == null) return@LaunchedEffect
        shown = now.text
        delay(2_500L + 40L * now.text.length)
        if (engine.ui.message == now) engine.ui.message = null
    }
    AnimatedVisibility(now != null, modifier, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut()) {
        Text(
            shown,
            Modifier.padding(horizontal = 24.dp).glass(RoundedCornerShape(20.dp)).padding(horizontal = 18.dp, vertical = 12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            color = Color.White, style = CaptionStyle, textAlign = TextAlign.Center,
        )
    }
}
