package io.github.purecam.ui

import android.app.Activity
import android.content.Context
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.RawOff
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.purecam.astro.AstroState
import io.github.purecam.astro.Finder
import io.github.purecam.astro.FrameKind
import io.github.purecam.astro.Sky
import io.github.purecam.astro.formatSeconds
import io.github.purecam.astro.formatSpan
import io.github.purecam.camera.CameraEngine
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

private val SECONDS = listOf(0.1f, 0.25f, 0.5f, 1f, 2f, 3f, 4f, 5f, 6f, 8f, 10f, 13f, 15f, 20f, 25f, 30f)
private val ISOS = listOf(100, 200, 400, 640, 800, 1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400)
private val FRAMES = listOf(5, 10, 20, 30, 50, 75, 100, 150, 200, 300, 500, 1000)
private const val SKY_FOCUS = 0.5f // dioptres: 2 m is far closer than any star needs

private enum class AstroDial { TIME, ISO, FRAMES, FOCUS, KIND }

@Composable
fun AstroTopBar(engine: CameraEngine, rot: () -> Float, onSky: () -> Unit, onSettings: () -> Unit) {
    val a = engine.astro
    if (a.running) {
        Readout(if (a.testing) "Test frame" else if (a.stopping) "Stopping" else "${a.kind.label} ${a.taken}/${a.frames}")
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Chip(a.target?.title ?: "Tonight's sky", description = "Tonight's sky", active = a.target != null, icon = Icons.Rounded.Explore, maxWidth = 170, onClick = onSky)
        Row(Modifier.glass()) {
            BarIcon(if (a.keepRaw) Icons.Rounded.RawOn else Icons.Rounded.RawOff, if (a.keepRaw) "Keep every RAW frame" else "Keep only the stack", rot, active = a.keepRaw) {
                a.plan(keepRaw = !a.keepRaw)
                engine.toast(if (a.keepRaw) "Every RAW frame is kept, about 24 MB each" else "Only the finished stack is kept")
            }
            BarIcon(Icons.Rounded.Tune, "Settings", rot, onClick = onSettings)
        }
    }
}

/** Below the picture: the plan before a run, its progress during one. */
@Composable
fun AstroControls(engine: CameraEngine) {
    val a = engine.astro
    var dial by remember { mutableStateOf<AstroDial?>(null) }
    BackHandler(a.running) { engine.toast("Press the shutter button to stop the run") }
    DimWhile(a.running && !a.testing)
    if (a.running) { dial = null; AstroProgress(a); return }
    BackHandler(dial != null) { dial = null }
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        when (dial) {
            AstroDial.TIME -> StopsPanel("Exposure per frame", formatSeconds(a.seconds), SECONDS, a.seconds, timeHint(engine)) { a.plan(seconds = it) }
            AstroDial.ISO -> StopsPanel("ISO", "${a.iso}", ISOS.filter { it in engine.ui.caps.isoRange }.ifEmpty { listOf(a.iso) }, a.iso, "800 to 1600 near a city, up to 3200 under a dark sky") { a.plan(iso = it) }
            AstroDial.FRAMES -> StopsPanel("Frames", "${a.frames}", FRAMES, a.frames, framesHint(a)) { a.plan(frames = it) }
            AstroDial.FOCUS -> Panel {
                PanelHead("Focus", if (a.focus == 0f) "Infinity" else String.format(Locale.US, "%.0f m", 1 / a.focus))
                PureSlider(a.focus, { engine.setAstroFocus((it * 100).roundToInt() / 100f) }, 0f..min(SKY_FOCUS, engine.ui.caps.minFocus.coerceAtLeast(0.1f)))
                Hint("Take test frames and look for the smallest star width. Infinity is a good start.")
            }
            AstroDial.KIND -> Panel {
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                    FrameKind.entries.forEach { k -> Chip(k.label, active = a.kind == k) { a.kind = k } }
                }
                Hint(a.kind.help)
            }
            null -> {}
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            fun flip(d: AstroDial) { dial = if (dial == d) null else d }
            Chip(formatSeconds(a.seconds), description = "Exposure ${formatSeconds(a.seconds)}", active = dial == AstroDial.TIME) { flip(AstroDial.TIME) }
            Chip("ISO ${a.iso}", active = dial == AstroDial.ISO) { flip(AstroDial.ISO) }
            Chip("× ${a.frames}", description = "${a.frames} frames", active = dial == AstroDial.FRAMES) { flip(AstroDial.FRAMES) }
            Chip("Focus", active = dial == AstroDial.FOCUS) { flip(AstroDial.FOCUS) }
            Chip("Test", description = "Take a test frame", icon = Icons.Rounded.CenterFocusStrong) { dial = null; engine.startAstro(test = true) }
            Chip(a.kind.label, active = dial == AstroDial.KIND) { flip(AstroDial.KIND) }
        }
        Text(
            if (a.kind == FrameKind.LIGHT) "${formatSpan(a.seconds * a.frames)} of light" + if (a.keepRaw) String.format(Locale.US, ", %.1f GB", a.frames * 0.024f) else "" else a.kind.help,
            Modifier.padding(horizontal = 24.dp).glass(RoundedCornerShape(16.dp)).padding(horizontal = 12.dp, vertical = 5.dp),
            color = Color.White, style = CaptionStyle, textAlign = TextAlign.Center,
        )
    }
}

private fun timeHint(engine: CameraEngine): String {
    val limit = engine.ui.caps.expRange.last / 1e9f
    val real = engine.astro.realSeconds
    val round = "Above about 10 s stars turn into short lines."
    return if (engine.astro.seconds <= limit * 1.01f) round
    else if (real > 0 && real < engine.astro.seconds * 0.6f) "Last time the phone gave only ${formatSeconds(real)}."
    else "Officially apps get at most ${formatSeconds(limit)} here. PureCam asks for more; a test frame shows whether it works. $round"
}

private fun framesHint(a: AstroState) = "Four times the frames halve the grain. ${a.frames} frames take about ${formatSpan(a.frames * (a.seconds + 0.5f))}."

@Composable
private fun PanelHead(name: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, color = Dim, style = LabelStyle)
        Text(value, color = LocalAccent.current.main, style = LabelStyle)
    }
}

@Composable
private fun Hint(text: String) = Text(text, color = Dim, style = CaptionStyle)

@Composable
private fun <T : Number> StopsPanel(name: String, shown: String, stops: List<T>, value: T, hint: String, onPick: (T) -> Unit) {
    val at = stops.indices.minByOrNull { abs(stops[it].toFloat() - value.toFloat()) } ?: 0
    Panel {
        PanelHead(name, shown)
        PureSlider(at.toFloat(), { v -> stops[v.roundToInt().coerceIn(stops.indices)].let { if (it != value) onPick(it) } }, 0f..(stops.size - 1).coerceAtLeast(1).toFloat(), (stops.size - 2).coerceAtLeast(0))
        Hint(hint)
    }
}

@Composable
private fun AstroProgress(a: AstroState) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(a.startedAt) { while (true) { now = SystemClock.elapsedRealtime(); delay(500) } }
    val spent = (now - a.startedAt) / 1000f
    val each = if (a.taken > 0) spent / a.taken else a.seconds + 0.5f
    val left = ((a.frames - a.taken) * each).coerceAtLeast(0f)
    Column(
        Modifier.padding(horizontal = 12.dp).fillMaxWidth().glass(RoundedCornerShape(24.dp)).padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (a.testing) { Text(a.note.ifEmpty { "Looking for stars" }, color = Color.White, style = LabelStyle); return@Column }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (a.kind == FrameKind.LIGHT) "${a.stacked} stacked, ${formatSpan(a.integration)} of light" else "${a.taken} taken", color = Color.White, style = LabelStyle)
            Text(if (a.stopping || a.taken >= a.frames) "Finishing" else formatSpan(left) + " left", color = LocalAccent.current.main, style = LabelStyle)
        }
        val facts = listOfNotNull(
            "${a.stars} stars".takeIf { a.stars > 0 },
            String.format(Locale.US, "width %.1f px", a.starWidth).takeIf { a.starWidth > 0 },
            "${a.skipped} left out".takeIf { a.skipped > 0 },
            (formatSeconds(a.realSeconds) + " per frame").takeIf { a.realSeconds > 0 },
        ).joinToString(" · ")
        if (facts.isNotEmpty()) Text(facts, color = Dim, style = CaptionStyle)
        if (a.note.isNotEmpty()) Text(a.note, color = Dim, style = CaptionStyle)
        if (!a.stopping) Text("Don't touch the phone. The shutter button stops and keeps what is there.", color = Dim, style = CaptionStyle)
    }
}

/** A bright screen spoils the eyes' night vision and warms the sensor. */
@Composable
private fun DimWhile(on: Boolean) {
    val window = (LocalContext.current as? Activity)?.window ?: return
    DisposableEffect(on) {
        fun set(v: Float) { window.attributes = window.attributes.apply { screenBrightness = v } }
        if (on) set(0.08f)
        onDispose { set(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE) }
    }
}

/** On top of the viewfinder: the stack as it grows, the last test frame, or the way to the target. */
@Composable
fun AstroOverlay(engine: CameraEngine, modifier: Modifier) {
    val a = engine.astro
    Box(modifier.fillMaxWidth().aspectRatio(0.75f).clip(RoundedCornerShape(28.dp))) {
        val picture = a.picture
        val finished = picture != null && !a.running
        if (picture != null) {
            val image = remember(picture) { picture.asImageBitmap() }
            Image(image, if (a.running) "The stack so far" else "The last result", Modifier.fillMaxSize().background(Ink), contentScale = ContentScale.Crop)
        } else if (a.running) Box(Modifier.fillMaxSize().background(Ink.copy(alpha = 0.85f)))
        a.closeUp?.takeIf { picture != null }?.let { b ->
            val image = remember(b) { b.asImageBitmap() }
            Image(
                image, "Brightest star, enlarged",
                Modifier.align(Alignment.TopStart).padding(12.dp).size(112.dp).clip(RoundedCornerShape(16.dp)).border(1.dp, GlassEdge, RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Fit, filterQuality = FilterQuality.None,
            )
        }
        if (finished) {
            Box(
                Modifier.align(Alignment.TopEnd).padding(8.dp).size(Touch).glass().clickable { a.picture = null; a.closeUp = null }
                    .semantics { contentDescription = "Back to the camera" },
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Rounded.Close, null, tint = Color.White) }
            if (a.note.isNotEmpty()) Text(
                a.note, Modifier.align(Alignment.BottomCenter).padding(bottom = 84.dp, start = 24.dp, end = 24.dp).glass(RoundedCornerShape(16.dp)).padding(horizontal = 14.dp, vertical = 8.dp),
                color = Color.White, style = CaptionStyle, textAlign = TextAlign.Center,
            )
        }
        if (picture == null && !a.running) FinderOverlay(engine)
    }
}

@Composable
private fun FinderOverlay(engine: CameraEngine) {
    val a = engine.astro
    val target = a.target ?: return
    val lat = a.lat ?: return
    val lon = a.lon ?: return
    val turn = phoneAttitude()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(5_000) } }
    val spot = remember(target, now / 5_000, lat, lon) { Sky.spot(Sky.today(target.place, now), lat, lon, now) }
    val declination = remember(lat, lon) { GeomagneticField(lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis()).declination }
    val focal = remember(engine.ui.lens) { focalInWidths(engine) }
    val accent = LocalAccent.current
    if (spot.alt < 0) {
        Box(Modifier.fillMaxSize().padding(bottom = 60.dp), contentAlignment = Alignment.Center) { Readout("${target.title} is below the horizon now") }
        return
    }
    val r = turn.value
    val place = "${spot.alt.roundToInt()}° high in the ${Sky.wind(spot.az)}"
    if (r == null) {
        Box(Modifier.fillMaxSize().padding(bottom = 60.dp), contentAlignment = Alignment.Center) { Readout("${target.title}: $place") }
        return
    }
    val aim = Finder.aim(r, spot, focal, declination)
    val inside = aim.ahead && abs(aim.x) < 0.5f && abs(aim.y) < 0.66f
    Canvas(Modifier.fillMaxSize()) {
        val c = Offset(size.width / 2, size.height / 2)
        val s = Stroke(2.dp.toPx())
        drawCircle(Color.White.copy(alpha = 0.5f), 10.dp.toPx(), c, style = Stroke(1.dp.toPx()))
        if (inside) {
            val p = Offset(c.x + aim.x * size.width, c.y - aim.y * size.width)
            drawCircle(accent.main, 26.dp.toPx(), p, style = s)
            drawLine(accent.main.copy(alpha = 0.5f), c, p, 1.dp.toPx())
        }
    }
    Column(Modifier.fillMaxSize().padding(top = 12.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Readout("${target.title}: $place")
        if (!inside) Row(Modifier.glass().padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Canvas(Modifier.size(18.dp).rotate(aim.turn.toFloat())) {
                val w = 2.5.dp.toPx()
                drawLine(accent.main, Offset(size.width / 2, size.height), Offset(size.width / 2, 0f), w)
                drawLine(accent.main, Offset(size.width / 2, 0f), Offset(size.width * 0.15f, size.height * 0.4f), w)
                drawLine(accent.main, Offset(size.width / 2, 0f), Offset(size.width * 0.85f, size.height * 0.4f), w)
            }
            Text("Turn ${aim.off.roundToInt()}°", color = Color.White, style = LabelStyle)
        } else if (aim.off < 6) Readout("On target")
    }
}

/** Focal length of the open lens, in widths of the upright picture. */
private fun focalInWidths(engine: CameraEngine): Float {
    val ch = engine.ui.lens?.chars ?: return 1f
    val f = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return 1f
    val s = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE) ?: return 1f
    val short = min(s.width, s.height)
    return if (short > 0) (f / short).coerceIn(0.4f, 5f) else 1f
}

/** How the phone is held, as a rotation matrix; null until the sensors report, or if there are none. */
@Composable
private fun phoneAttitude(): State<FloatArray?> {
    val ctx = LocalContext.current
    val out = remember { mutableStateOf<FloatArray?>(null) }
    DisposableEffect(Unit) {
        val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                out.value = FloatArray(9).also { SensorManager.getRotationMatrixFromVector(it, e.values.copyOf(min(4, e.values.size))) }
            }
            override fun onAccuracyChanged(s: Sensor?, accuracy: Int) {}
        }
        if (sensor != null) sm.registerListener(listener, sensor, 60_000)
        onDispose { sm.unregisterListener(listener) }
    }
    return out
}
