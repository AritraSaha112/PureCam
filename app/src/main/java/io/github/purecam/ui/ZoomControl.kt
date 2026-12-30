package io.github.purecam.ui

import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.LensCatalog
import io.github.purecam.camera.ZoomModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt

/** Drag distance (dp) for each 2.718× step of zoom: the dial moves in even, logarithmic steps. */
private const val DIAL_DP_PER_E = 96f

/** "2×", "2.4×", ".5×" */
private fun zoomLabel(z: Float): String {
    val tenths = (z * 10).roundToInt()
    return when {
        z >= 9.95f -> "${z.roundToInt()}×"
        tenths < 10 -> ".$tenths×"
        tenths % 10 == 0 -> "${tenths / 10}×"
        else -> String.format(Locale.US, "%.1f×", z)
    }
}

/**
 * Zoom buttons that turn into a dial: drag sideways on them, long-press one, or pinch the viewfinder.
 * The height is fixed, so nothing around it moves.
 */
@Composable
fun ZoomControl(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val haptic = LocalHapticFeedback.current
    val pxPerE = with(LocalDensity.current) { DIAL_DP_PER_E.dp.toPx() }
    var dragging by remember { mutableStateOf(false) }
    var showDial by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        snapshotFlow { ui.zoomActivity to dragging }.collectLatest { (last, held) ->
            if (held) {
                showDial = true
            } else if (last > 0 && SystemClock.uptimeMillis() - last < 1500) {
                showDial = true
                delay(1400)
                showDial = false
            } else {
                showDial = false
            }
        }
    }
    val key = ui.lens?.key
    val lenses = ui.lenses
    val presets = remember(lenses, key) { engine.zoomPresets() }
    val (lo, hi) = remember(lenses, key) { engine.zoomRange() }
    val hasRange = hi / lo > 1.2f
    Box(
        Modifier
            .fillMaxWidth()
            .height(72.dp)
            .pointerInput(hasRange, presets) {
                if (!hasRange) return@pointerInput
                detectHorizontalDragGestures(
                    onDragStart = { dragging = true },
                    onDragEnd = { dragging = false },
                    onDragCancel = { dragging = false },
                ) { change, dx ->
                    change.consume()
                    val before = ui.zoom
                    engine.dragZoom(before * exp(-dx / pxPerE))
                    val after = ui.zoom
                    // a tick each time the dial passes a zoom button value
                    if (presets.any { (before < it && after >= it) || (before > it && after <= it) }) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(showDial && hasRange, animationSpec = tween(150), label = "dial") { dial ->
            Box(Modifier.fillMaxWidth().height(72.dp), contentAlignment = Alignment.Center) {
                if (dial) ZoomDial(engine, lo, hi, presets)
                else if (hasRange && presets.size > 1) ZoomButtons(engine, presets, rot) { showDial = true; ui.zoomActivity = SystemClock.uptimeMillis() }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ZoomButtons(engine: CameraEngine, presets: List<Float>, rot: () -> Float, onLongPress: () -> Unit) {
    val ui = engine.ui
    val haptic = LocalHapticFeedback.current
    val active by remember(presets) { derivedStateOf { ZoomModel.activePreset(presets, ui.zoom) } }
    Row(
        Modifier.glass().padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        presets.forEachIndexed { i, preset ->
            val selected = i == active
            val disabled = ui.recording && engine.zoomNeedsReopen(preset)
            val name = "Zoom ${zoomLabel(preset)}"
            // Every button is the same size, so selecting one never pushes its neighbours
            Box(
                Modifier
                    .size(Touch)
                    .combinedClickable(
                        enabled = !disabled,
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            engine.tapZoom(preset)
                        },
                        onLongClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onLongPress()
                        },
                    )
                    .semantics(mergeDescendants = true) {
                        contentDescription = name
                        this.selected = selected
                        if (disabled) disabled()
                    },
                contentAlignment = Alignment.Center,
            ) {
                val scale = animateFloatAsState(if (selected) 1f else 0f, spring(dampingRatio = 0.65f, stiffness = 600f), label = "zoomDisc")
                Box(
                    Modifier.size(40.dp).graphicsLayer { scaleX = 0.5f + scale.value / 2; scaleY = scaleX; alpha = scale.value.coerceIn(0f, 1f) }
                        .clip(CircleShape).background(LocalAccent.current.brush),
                )
                if (selected) LiveZoomText(engine, Ink, rot)
                else Text(
                    LensCatalog.format(preset), Modifier.turn(rot),
                    color = Color.White.copy(alpha = if (disabled) 0.35f else 1f), style = CaptionStyle,
                )
            }
        }
    }
}

@Composable
private fun LiveZoomText(engine: CameraEngine, color: Color, rot: () -> Float) {
    val label by remember { derivedStateOf { zoomLabel(engine.ui.zoom) } }
    Text(label, Modifier.turn(rot), color = color, style = LabelStyle, maxLines = 1)
}

private class Tick(val log: Float, val major: Boolean, val label: String?)

private fun ticks(lo: Float, hi: Float, presets: List<Float>): List<Tick> {
    val majors = (presets + listOf(1f, 2f, 5f, 10f)).filter { it >= lo - 0.001f && it <= hi + 0.001f }.distinct()
    val minors = generateSequence(lo) { v -> v + if (v < 1f) 0.1f else if (v < 2f) 0.2f else if (v < 5f) 0.5f else 1f }
        .takeWhile { it <= hi + 0.001f }
        .filter { v -> majors.none { abs(it - v) < 0.06f * it } }
    return majors.map { Tick(ln(it), true, LensCatalog.format(it)) } + minors.map { Tick(ln(it), false, null) }.toList()
}

@Composable
private fun ZoomDial(engine: CameraEngine, lo: Float, hi: Float, presets: List<Float>) {
    val density = LocalDensity.current
    val accent = LocalAccent.current
    val marks = remember(lo, hi, presets) { ticks(lo, hi, presets) }
    val paint = remember(density) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textSize = with(density) { 11.sp.toPx() }
        }
    }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.clip(CircleShape).background(accent.brush).padding(horizontal = 12.dp, vertical = 2.dp)) { LiveZoomText(engine, Ink) { 0f } }
        // its own dark band, so the ticks read over a bright picture too
        Canvas(Modifier.fillMaxWidth().height(40.dp).background(Brush.horizontalGradient(0f to Color.Transparent, 0.2f to Scrim, 0.8f to Scrim, 1f to Color.Transparent))) {
            val cx = size.width / 2f
            val pxPerE = DIAL_DP_PER_E.dp.toPx()
            val at = ln(engine.ui.zoom) // read while drawing, so turning the dial only redraws
            val top = 4.dp.toPx()
            val long = 14.dp.toPx()
            val short = 7.dp.toPx()
            val thick = 2.dp.toPx()
            val thin = 1.dp.toPx()
            val textY = top + long + 14.dp.toPx()
            for (m in marks) {
                val x = cx + (m.log - at) * pxPerE
                if (x < 0f || x > size.width) continue
                val d = abs(x - cx) / cx
                val a = (1f - d * d).coerceIn(0f, 1f)
                drawLine(Color.White, Offset(x, top), Offset(x, top + if (m.major) long else short), if (m.major) thick else thin, alpha = if (m.major) a else a * 0.6f)
                if (m.label != null) {
                    paint.color = android.graphics.Color.argb((a * 230).toInt(), 255, 255, 255)
                    drawContext.canvas.nativeCanvas.drawText(m.label, x, textY, paint)
                }
            }
            drawLine(accent.main, Offset(cx, 0f), Offset(cx, top + long + 2.dp.toPx()), thick)
        }
    }
}
