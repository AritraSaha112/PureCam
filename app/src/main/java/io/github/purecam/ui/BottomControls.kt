package io.github.purecam.ui

import android.content.Intent
import android.hardware.camera2.CameraCharacteristics
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Flash
import io.github.purecam.camera.Mode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

private val SideButton = 56.dp

/** All modes are always visible. A pill in the mode's colours slides to the selected one. */
@Composable
fun ModeSelector(engine: CameraEngine, onSelect: (Mode) -> Unit) {
    val ui = engine.ui
    val selected = ui.mode
    // While frames are being taken the row says so instead; it keeps its place either way
    val holdStill = ui.capturing && !ui.processing && ui.clean && !ui.mode.video
    val hidden = ui.recording || holdStill || engine.astro.running
    val spots = remember { mutableStateMapOf<Mode, Pair<Float, Float>>() } // left edge and width
    val scroll = rememberScrollState()
    // on narrow screens, or with large text, the row scrolls to the chosen mode
    LaunchedEffect(selected, spots[selected] != null, scroll.maxValue) {
        val s = spots[selected] ?: return@LaunchedEffect
        if (scroll.maxValue in 1 until Int.MAX_VALUE) scroll.animateScrollTo((s.first + s.second / 2 - scroll.viewportSize / 2f).toInt().coerceIn(0, scroll.maxValue))
    }
    val haptic = LocalHapticFeedback.current
    val target = spots[selected]
    val glide = spring<Float>(dampingRatio = 0.8f, stiffness = 500f)
    val left = animateFloatAsState(target?.first ?: 0f, glide, label = "pillLeft")
    val width = animateFloatAsState(target?.second ?: 0f, glide, label = "pillWidth")
    val accent = LocalAccent.current
    val main = animateColorAsState(accent.main, tween(300), label = "pillMain")
    val second = animateColorAsState(accent.second, tween(300), label = "pillSecond")
    Box(Modifier.fillMaxWidth().heightIn(min = Touch), contentAlignment = Alignment.Center) {
        Row(
            Modifier
                // not drawn rather than transparent: screen readers don't notice when transparent things come back
                .then(if (hidden) Modifier.clearAndSetSemantics { }.drawWithContent { } else Modifier)
                .glass()
                .horizontalScroll(scroll)
                .padding(horizontal = 5.dp)
                .drawBehind {
                    if (width.value <= 0f) return@drawBehind
                    val inset = 5.dp.toPx()
                    val h = size.height - 2 * inset
                    drawRoundRect(
                        Brush.linearGradient(listOf(main.value, second.value), Offset(left.value, 0f), Offset(left.value + width.value, h)),
                        Offset(left.value, inset), Size(width.value, h), CornerRadius(h / 2),
                    )
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mode.entries.forEach { m ->
                val sel = m == selected
                val color by animateColorAsState(if (sel) Ink else Color.White.copy(alpha = 0.85f), tween(200), label = "modeColor")
                Box(
                    Modifier
                        .heightIn(min = Touch)
                        .widthIn(min = Touch)
                        .onPlaced { spots[m] = it.positionInParent().x to it.size.width.toFloat() }
                        .selectable(
                            selected = sel, enabled = !hidden, role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() }, indication = null,
                        ) {
                            if (!sel) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onSelect(m)
                        }
                        .padding(horizontal = 9.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.label, color = color, style = LabelStyle, maxLines = 1, softWrap = false)
                }
            }
        }
        if (holdStill) {
            Text("Hold still", Modifier.glass().padding(horizontal = 18.dp, vertical = 9.dp), color = accent.main, style = LabelStyle)
        }
    }
}

@Composable
fun ShutterRow(engine: CameraEngine, rot: () -> Float, onFlip: () -> Unit) {
    val ui = engine.ui
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 36.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LastCapture(engine, rot)
        ShutterButton(engine, rot)
        val canFlip = ui.lenses.any { it.front } && ui.lenses.any { !it.front } && !ui.recording && ui.mode != Mode.ASTRO
        var turns by remember { mutableIntStateOf(0) }
        val spin = animateFloatAsState(turns * -180f, spring(dampingRatio = 0.7f, stiffness = 200f), label = "flip")
        Box(
            Modifier
                .size(SideButton)
                .alpha(if (canFlip) 1f else 0f)
                .glass()
                .clickable(enabled = canFlip, role = Role.Button) { turns++; onFlip() }
                .semantics { contentDescription = "Switch camera" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Cached, null, Modifier.size(26.dp).turn { rot() + spin.value }, tint = Color.White)
        }
    }
}

/** Thumbnail of the last photo / video; opens it in the gallery. A new one pops in. */
@Composable
private fun LastCapture(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val ctx = LocalContext.current
    val image = remember(ui.thumb) { ui.thumb?.asImageBitmap() }
    val pop = remember { Animatable(1f) }
    LaunchedEffect(image) {
        if (image == null) return@LaunchedEffect
        pop.snapTo(0.82f)
        pop.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = 400f))
    }
    val shape = RoundedCornerShape(18.dp)
    Box(
        Modifier
            .size(SideButton)
            .alpha(if (ui.recording) 0f else 1f)
            .graphicsLayer { rotationZ = rot(); scaleX = pop.value; scaleY = pop.value }
            .clip(shape)
            .background(Surface2)
            .border(2.dp, Color.White.copy(alpha = 0.9f), shape)
            .clickable(enabled = ui.lastUri != null && !ui.recording, role = Role.Button) {
                ui.lastUri?.let { uri ->
                    runCatching {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW).setDataAndType(uri, if (ui.lastIsVideo) "video/mp4" else "image/jpeg")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                        )
                    }.onFailure { engine.toast("No app found to open it") }
                }
            }
            .semantics { contentDescription = "Open last capture" },
        contentAlignment = Alignment.Center,
    ) {
        if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        else Icon(Icons.Rounded.PhotoLibrary, null, tint = Dim)
    }
}

/**
 * A ring in the mode's two colours round a white disc (red for video, a rounded square while recording).
 * The ring fills up while frames are taken and turns while the photo is being finished.
 */
@Composable
private fun ShutterButton(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 0.88f else 1f, spring(dampingRatio = 0.55f, stiffness = 700f), label = "press")
    val video = ui.mode.video
    val astro = engine.astro
    val rolling = ui.recording || (astro.running && !astro.testing)
    val busy = ui.capturing || ui.processing || astro.stopping || (astro.running && astro.testing)
    val enabled = video || !ui.capturing // a press while the camera is switching is remembered
    val inner by animateDpAsState(if (rolling) 32.dp else 64.dp, spring(dampingRatio = 0.7f, stiffness = 500f), label = "inner")
    val corner by animateDpAsState(if (rolling) 9.dp else 32.dp, tween(200), label = "corner")
    val fill by animateColorAsState(if (video) RecordRed else Color.White, tween(250), label = "fill")
    val accent = LocalAccent.current
    val main = animateColorAsState(accent.main, tween(300), label = "ringMain")
    val second = animateColorAsState(accent.second, tween(300), label = "ringSecond")
    val progress = animateFloatAsState(if ((ui.capturing && !ui.processing) || astro.running) ui.shotProgress else 0f, tween(120), label = "progress")
    val name = when {
        ui.recording -> "Stop recording"
        video -> "Start recording"
        astro.running -> "Stop the run"
        ui.mode == Mode.ASTRO -> "Start the run"
        busy -> "Processing photo"
        else -> "Take photo"
    }
    Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(84.dp)) {
            val w = 4.5.dp.toPx()
            val ring = Brush.sweepGradient(listOf(main.value, second.value, main.value))
            val stroke = Stroke(w, cap = StrokeCap.Round)
            drawCircle(ring, radius = (size.minDimension - w) / 2, style = stroke, alpha = if (busy || astro.running) 0.25f else 1f)
            if (progress.value > 0f) drawArc(
                ring, -90f, 360f * progress.value, false, Offset(w / 2, w / 2), Size(size.width - w, size.height - w), style = stroke,
            )
        }
        Box(
            Modifier
                .size(76.dp)
                .clip(CircleShape)
                .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button) {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    engine.shutter()
                }
                .semantics { contentDescription = name },
            contentAlignment = Alignment.Center,
        ) {
            Box(
                Modifier.size(inner).graphicsLayer { scaleX = press.value; scaleY = press.value }.clip(RoundedCornerShape(corner))
                    .background(if (enabled) fill else fill.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center,
            ) {
                val icon = when {
                    video || busy -> null
                    ui.timer > 0 && ui.mode != Mode.ASTRO -> Icons.Rounded.Timer
                    ui.mode == Mode.ASTRO -> if (rolling) null else Icons.Rounded.AutoAwesome
                    ui.mode == Mode.NIGHT -> Icons.Rounded.DarkMode
                    else -> null
                }
                if (icon != null) Icon(icon, null, Modifier.turn(rot), tint = Ink)
            }
        }
        if (ui.processing || (ui.capturing && !ui.clean)) BusyArc(accent)
    }
}

/** A fixed-length arc turning on the shutter's outer ring, so it is as visible in every frame. */
@Composable
private fun BusyArc(accent: Accent) {
    val turn = rememberInfiniteTransition(label = "busy")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "turn")
    Canvas(Modifier.size(84.dp).graphicsLayer { rotationZ = turn.value }) {
        val w = 4.5.dp.toPx()
        drawArc(
            accent.main, startAngle = -90f, sweepAngle = 100f, useCenter = false,
            topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
            style = Stroke(w, cap = StrokeCap.Round),
        )
    }
}

/** Offered when the scene is so dim that Night gives a clearly better photo. */
@Composable
fun NightHint(engine: CameraEngine, onNight: () -> Unit) {
    val ui = engine.ui
    AnimatedVisibility(
        ui.dim && ui.mode == Mode.PHOTO && !ui.capturing && ui.flash == Flash.OFF && ui.lens?.front == false,
        enter = fadeIn() + scaleIn(initialScale = 0.9f), exit = fadeOut(),
    ) {
        ModeColours(Mode.NIGHT) { Chip("Dark here? Use Night", icon = Icons.Rounded.DarkMode, active = true, onClick = onNight) }
    }
}

/** Samsung keeps the telephoto for its own camera: a quiet one-tap hand-off for a true 3× shot. */
@Composable
fun TelephotoAction(engine: CameraEngine) {
    val ui = engine.ui
    val show by remember {
        derivedStateOf {
            val l = ui.lens
            l?.zoomRatio != null && !ui.recording && ui.zoom >= 2.9f && ui.liveFocal > 0f && !isTelephotoActive(l.chars, ui.liveFocal)
        }
    }

    var externalUri by rememberSaveable { mutableStateOf<String?>(null) }
    var externalVideo by rememberSaveable { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ExternalCapture()) { ok ->
        externalUri?.let { engine.onExternalCapture(Uri.parse(it), ok, externalVideo) }
        externalUri = null
    }
    if (!show) return
    Chip("3× telephoto", description = "Shoot with the 3× telephoto in Samsung Camera", icon = Icons.AutoMirrored.Rounded.OpenInNew) {
        val video = ui.mode.video
        val uri = engine.createExternalTarget(video) ?: return@Chip
        externalUri = uri.toString()
        externalVideo = video
        try {
            launcher.launch(ExternalRequest(uri, video, samsung = true))
        } catch (e: android.content.ActivityNotFoundException) {
            try {
                launcher.launch(ExternalRequest(uri, video, samsung = false))
            } catch (e2: android.content.ActivityNotFoundException) {
                engine.onExternalCapture(uri, false, video)
                externalUri = null
                engine.toast("No camera app found for the telephoto shot")
            }
        }
    }
}

/** True when the reported focal length is clearly longer than the main lens' focal length. */
private fun isTelephotoActive(ch: CameraCharacteristics, liveFocal: Float): Boolean {
    val focals = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS) ?: return false
    if (focals.isEmpty()) return false
    val phys = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    val diag = if (phys != null) hypot(phys.width, phys.height) else 7f
    val mainFocal = focals.minBy { abs(it * 43.27f / diag - 26f) }
    return liveFocal > mainFocal * 1.6f
}

private data class ExternalRequest(val uri: Uri, val video: Boolean, val samsung: Boolean)

/** Opens Samsung's camera in capture mode; it writes the photo/video straight into PureCam's file. */
private class ExternalCapture : ActivityResultContract<ExternalRequest, Boolean>() {
    override fun createIntent(context: android.content.Context, input: ExternalRequest): Intent =
        Intent(if (input.video) android.provider.MediaStore.ACTION_VIDEO_CAPTURE else android.provider.MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(android.provider.MediaStore.EXTRA_OUTPUT, input.uri)
            if (input.video) putExtra(android.provider.MediaStore.EXTRA_VIDEO_QUALITY, 1)
            clipData = android.content.ClipData.newRawUri("", input.uri)
            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (input.samsung) setPackage("com.sec.android.app.camera")
        }

    override fun parseResult(resultCode: Int, intent: Intent?): Boolean = resultCode == android.app.Activity.RESULT_OK
}

fun formatShutter(ns: Long): String {
    if (ns <= 0) return "–"
    val s = ns / 1e9
    return if (s >= 0.3) {
        if (s >= 1 && abs(s - Math.round(s)) < 0.05) "${Math.round(s)}s" else String.format(Locale.US, "%.1fs", s)
    } else "1/${Math.round(1 / s)}"
}
