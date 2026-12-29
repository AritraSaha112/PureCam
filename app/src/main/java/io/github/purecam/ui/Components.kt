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
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

// Spacing is a 4 dp grid; touch targets are at least 48 dp; four text styles.
val Touch = 48.dp
val TitleStyle = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
val LabelStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
val CaptionStyle = TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium)
val TinyStyle = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.SemiBold)

/** Turns icons and labels with the phone. Read in the draw phase, so turning costs no recomposition. */
fun Modifier.turn(degrees: () -> Float) = graphicsLayer { rotationZ = degrees() }

@Composable
fun BarIcon(icon: ImageVector, description: String, rot: () -> Float, active: Boolean = false, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(Touch)) {
        Icon(icon, description, Modifier.size(24.dp).turn(rot), tint = if (active) Amber else Color.White)
    }
}

/**
 * Rounded chip with a 48 dp touch target: top-bar values, white balance, Auto/Reset, camera hand-off.
 */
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
    val color = (if (active) Amber else Color.White).copy(alpha = if (enabled) 1f else 0.35f)
    Box(
        modifier
            .heightIn(min = Touch)
            .widthIn(min = Touch)
            .selectable(selected = active, enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .clip(RoundedCornerShape(50))
                .background(Scrim)
                .border(1.dp, if (active) Amber else Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = color)
            Text(text, Modifier.widthIn(max = maxWidth.dp), color = color, style = LabelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Sheet-like panel that opens above the zoom buttons (looks, aperture, pro sliders). */
@Composable
fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(Color.Black.copy(alpha = 0.7f))
            .padding(horizontal = 12.dp, vertical = 8.dp),
        content = content,
    )
}

/** A thin line and a round thumb; steps snap without drawing a row of dots. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PureSlider(value: Float, onValueChange: (Float) -> Unit, valueRange: ClosedFloatingPointRange<Float>, steps: Int = 0) {
    Slider(
        value = value,
        onValueChange = onValueChange,
        valueRange = valueRange,
        steps = steps,
        thumb = { Box(Modifier.size(20.dp).clip(CircleShape).background(Color.White)) },
        track = { state ->
            Canvas(Modifier.fillMaxWidth().height(2.dp)) {
                val span = state.valueRange.endInclusive - state.valueRange.start
                val at = if (span > 0f) ((state.value - state.valueRange.start) / span).coerceIn(0f, 1f) else 0f
                val y = size.height / 2
                drawLine(Color.White.copy(alpha = 0.3f), Offset(0f, y), Offset(size.width, y), size.height)
                drawLine(Color.White, Offset(0f, y), Offset(size.width * at, y), size.height)
            }
        },
    )
}

/** Small passive label over the picture. */
@Composable
fun Readout(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.clip(CircleShape).background(Scrim).padding(horizontal = 12.dp, vertical = 4.dp),
        color = Color.White,
        style = CaptionStyle,
    )
}
