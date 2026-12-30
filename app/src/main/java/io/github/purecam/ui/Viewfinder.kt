package io.github.purecam.ui

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.SurfaceTexture
import android.view.TextureView
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.spring
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import io.github.purecam.camera.Brightness
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Mode
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** The live picture with everything drawn on it: gestures, grid, focus ring, countdown. */
@Composable
fun Viewfinder(
    engine: CameraEngine,
    rot: () -> Float,
    snapshot: () -> ImageBitmap?,
    snapshotAlpha: () -> Float,
    onView: (TextureView) -> Unit,
    onSwipe: (Int) -> Unit,
    modifier: Modifier,
) {
    val ui = engine.ui
    val swipe by rememberUpdatedState(onSwipe)
    Box(modifier.fillMaxWidth().aspectRatio(ui.previewAspect).clip(RoundedCornerShape(28.dp))) {
        // If the phone ignores a zoom request, PureCam scales the viewfinder itself (and crops the saved photo)
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = ui.softZoom; scaleY = ui.softZoom }) {
            CameraTexture(engine, onView)
        }
        ReopenStill(snapshot, snapshotAlpha)
        Box(
            Modifier.fillMaxSize().semantics { contentDescription = "Viewfinder" }.pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    var pan = Offset.Zero
                    var multi = false
                    var swiped = false
                    var stops: Float? = null // set while this drag changes the brightness
                    do {
                        val ev = awaitPointerEvent()
                        val pressed = ev.changes.count { it.pressed }
                        if (pressed >= 2) {
                            multi = true
                            val z = ev.calculateZoom()
                            if (z != 1f) engine.pinch(z)
                            ev.changes.forEach { it.consume() }
                        } else if (!multi && !swiped) {
                            val move = ev.calculatePan()
                            pan += move
                            val along = Brightness.along(pan.x, pan.y, ui.rotation)
                            if (stops == null && ui.focusPoint != null && engine.brightnessAvailable &&
                                abs(along) > viewConfiguration.touchSlop && abs(along) > 0.8f * pan.getDistance()
                            ) stops = ui.ev * ui.caps.evStep
                            val now = stops
                            if (now != null) {
                                val limits = Brightness.limits(ui.caps.evRange, ui.caps.evStep)
                                val perPx = (limits.endInclusive - limits.start) / SliderTrack.toPx()
                                stops = (now + Brightness.along(move.x, move.y, ui.rotation) * perPx).coerceIn(limits)
                                    .also(engine::setBrightness)
                            } else if (abs(pan.x) > 56.dp.toPx() && abs(pan.x) > 2 * abs(pan.y)) {
                                swiped = true
                                swipe(if (pan.x < 0) 1 else -1)
                            }
                        }
                    } while (ev.changes.any { it.pressed })
                    if (!multi && !swiped && stops == null && pan.getDistance() < viewConfiguration.touchSlop) {
                        engine.tapFocus(down.position.x / size.width, down.position.y / size.height)
                    }
                }
            },
        )
        if (ui.grid) GridOverlay()
        FocusRing(ui.focusPoint, ui.focusLocked)
        if (engine.brightnessAvailable) ui.focusPoint?.let { BrightnessSlider(engine, it) }
        ShutterBlink(ui.shutterBlink)
        if (ui.pro) ExposureReadout(engine, Modifier.align(Alignment.TopStart).padding(8.dp))
        Countdown(engine, rot, Modifier.align(Alignment.Center))
        if (!ui.ready && snapshot() == null) {
            CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White, strokeWidth = 2.dp)
        }
    }
}

@Composable
private fun CameraTexture(engine: CameraEngine, onView: (TextureView) -> Unit) {
    val ui = engine.ui
    val look = if (ui.mode == Mode.VIDEO) null else ui.look
    // Live preview of the selected look (the same colour grade is applied to the saved photo)
    val paint = remember(look) { look?.matrix()?.let { m -> Paint().apply { colorFilter = ColorMatrixColorFilter(m) } } }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { c ->
            TextureView(c).apply {
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = engine.onSurfaceAvailable(st)
                    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        engine.onSurfaceDestroyed(st)
                        return false
                    }
                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                }
                onView(this)
            }
        },
        update = { it.setLayerPaint(paint) },
    )
}

@Composable
private fun ReopenStill(snapshot: () -> ImageBitmap?, alpha: () -> Float) {
    val still = snapshot() ?: return
    Canvas(Modifier.fillMaxSize().graphicsLayer { this.alpha = alpha() }) {
        // centre-crop into the (possibly differently shaped) viewfinder
        val scale = max(size.width / still.width, size.height / still.height)
        val w = (still.width * scale).roundToInt()
        val h = (still.height * scale).roundToInt()
        drawImage(
            still,
            dstOffset = androidx.compose.ui.unit.IntOffset(((size.width - w) / 2).roundToInt(), ((size.height - h) / 2).roundToInt()),
            dstSize = IntSize(w, h),
        )
        drawRect(Color.Black.copy(alpha = 0.25f))
    }
}

/** Two box-blur passes on a very small bitmap. */
fun blurSmall(src: Bitmap): ImageBitmap {
    val w = src.width
    val h = src.height
    var px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
    repeat(2) {
        val out = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0
            var g = 0
            var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val c = px[(y + dy).coerceIn(0, h - 1) * w + (x + dx).coerceIn(0, w - 1)]
                r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255
            }
            out[y * w + x] = (255 shl 24) or ((r / 9) shl 16) or ((g / 9) shl 8) or (b / 9)
        }
        px = out
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

@Composable
private fun GridOverlay() {
    Canvas(Modifier.fillMaxSize()) {
        val c = Color.White.copy(alpha = 0.22f)
        val stroke = 0.75.dp.toPx()
        for (i in 1..2) {
            val x = size.width * i / 3
            val y = size.height * i / 3
            drawLine(c, Offset(x, 0f), Offset(x, size.height), stroke)
            drawLine(c, Offset(0f, y), Offset(size.width, y), stroke)
        }
    }
}

@Composable
private fun FocusRing(point: Offset?, locked: Boolean) {
    if (point == null) return
    val scale = remember(point) { Animatable(1.4f) }
    val accent = LocalAccent.current
    LaunchedEffect(point) { scale.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 500f)) }
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(point.x * size.width, point.y * size.height)
        val s = 34.dp.toPx() * scale.value
        val r = 14.dp.toPx()
        val leg = 8.dp.toPx()
        // four rounded corners; a dark edge keeps them visible on white
        for ((color, width) in listOf(Color.Black.copy(alpha = 0.3f) to 4.dp.toPx(), (if (locked) accent.main else Color.White) to 2.dp.toPx())) {
            for (k in 0 until 4) rotate(k * 90f, c) {
                val path = Path().apply {
                    moveTo(c.x - s, c.y - s + r + leg)
                    lineTo(c.x - s, c.y - s + r)
                    arcTo(Rect(c.x - s, c.y - s, c.x - s + 2 * r, c.y - s + 2 * r), 180f, 90f, false)
                    lineTo(c.x - s + r + leg, c.y - s)
                }
                drawPath(path, color, style = Stroke(width, cap = StrokeCap.Round))
            }
        }
    }
}

private val SliderTrack = 136.dp
private val SliderWidth = 46.dp
private val SliderLabel = 34.dp

/** Sun slider beside the focus box. Dragging anywhere along it on the picture moves it (see the gestures above). */
@Composable
private fun BrightnessSlider(engine: CameraEngine, point: Offset) {
    val ui = engine.ui
    val stops = ui.ev * ui.caps.evStep
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(point, ui.ev) {
        alpha.animateTo(1f, tween(150))
        delay(3000)
        alpha.animateTo(0.55f, tween(400))
    }
    val accent = LocalAccent.current
    val text = if (ui.ev == 0) "" else String.format(Locale.US, "%+.1f", stops)
    Box(
        Modifier.layout { m, c ->
            val halfL = (SliderTrack / 2 + SliderLabel).toPx()
            val p = m.measure(Constraints.fixed(SliderWidth.roundToPx(), (2 * halfL).roundToInt()))
            val (x, y) = Brightness.place(
                point.x * c.maxWidth, point.y * c.maxHeight, c.maxWidth.toFloat(), c.maxHeight.toFloat(), ui.rotation,
                offset = 58.dp.toPx(), halfLength = halfL, halfWidth = p.width / 2f, bottom = 64.dp.toPx(),
            )
            layout(c.maxWidth, c.maxHeight) { p.place((x - p.width / 2f).roundToInt(), (y - p.height / 2f).roundToInt()) }
        }.graphicsLayer { rotationZ = ui.rotation.toFloat(); this.alpha = alpha.value }
            .semantics { contentDescription = "Brightness"; stateDescription = if (ui.ev == 0) "Normal" else text },
        contentAlignment = Alignment.TopCenter,
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val limits = Brightness.limits(ui.caps.evRange, ui.caps.evStep)
            val top = SliderLabel.toPx()
            val len = SliderTrack.toPx()
            val at = { v: Float -> top + len * (limits.endInclusive - v.coerceIn(limits)) / (limits.endInclusive - limits.start) }
            val cx = size.width / 2
            val sun = at(ui.ev * ui.caps.evStep)
            val gap = 14.dp.toPx()
            // dark edge first, so it can be seen on a white wall too
            for ((color, extra) in listOf(Color.Black.copy(alpha = 0.35f) to 1.5.dp.toPx(), accent.main to 0f)) {
                val line = 1.5.dp.toPx() + extra
                if (sun - gap > top) drawLine(color, Offset(cx, top), Offset(cx, sun - gap), line)
                if (sun + gap < top + len) drawLine(color, Offset(cx, sun + gap), Offset(cx, top + len), line)
                if (abs(at(0f) - sun) > gap) drawLine(color, Offset(cx - 5.dp.toPx(), at(0f)), Offset(cx + 5.dp.toPx(), at(0f)), line)
                drawCircle(color, 4.5.dp.toPx() + extra / 2, Offset(cx, sun))
                for (k in 0 until 8) {
                    val d = Offset(cos(k * PI.toFloat() / 4), sin(k * PI.toFloat() / 4))
                    drawLine(color, Offset(cx, sun) + d * 7.dp.toPx(), Offset(cx, sun) + d * 10.dp.toPx(), line, StrokeCap.Round)
                }
            }
        }
        // fixed size: must stay inside its place with large system text
        if (text.isNotEmpty()) Text(
            text, Modifier.background(Scrim, CircleShape).padding(horizontal = 7.dp, vertical = 1.dp), color = accent.main, maxLines = 1, softWrap = false, textAlign = TextAlign.Center,
            style = LabelStyle.copy(fontSize = with(LocalDensity.current) { 13.dp.toSp() }),
        )
    }
}

@Composable
private fun ShutterBlink(trigger: Int) {
    val alpha = remember { Animatable(0f) }
    LaunchedEffect(trigger) {
        if (trigger == 0) return@LaunchedEffect
        alpha.snapTo(0.85f)
        alpha.animateTo(0f, tween(180))
    }
    Box(Modifier.fillMaxSize().drawBehind { if (alpha.value > 0f) drawRect(Color.Black, alpha = alpha.value) })
}

@Composable
private fun ExposureReadout(engine: CameraEngine, modifier: Modifier) {
    val ui = engine.ui
    if (ui.liveIso <= 0) return
    Readout("ISO ${ui.liveIso} · ${formatShutter(ui.liveExposure)}", modifier)
}

@Composable
private fun Countdown(engine: CameraEngine, rot: () -> Float, modifier: Modifier) {
    val n = engine.ui.countdown
    if (n > 0) Text("$n", modifier.turn(rot), color = Color.White, fontSize = 96.sp)
}
