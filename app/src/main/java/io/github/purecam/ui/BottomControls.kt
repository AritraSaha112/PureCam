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
import androidx.compose.material.icons.outlined.Cameraswitch
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Shadow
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
import androidx.compose.ui.unit.sp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Mode
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot

private val SideButton = 56.dp

/** All modes are always visible; the selected one is amber. */
@Composable
fun ModeSelector(engine: CameraEngine, onSelect: (Mode) -> Unit) {
    val ui = engine.ui
    val selected = ui.mode
    // While frames are being taken the row says so instead; it keeps its place either way
    val holdStill = ui.capturing && !ui.processing && ui.clean && !ui.mode.video
    val hidden = ui.recording || holdStill
    val style = LabelStyle.copy(shadow = Shadow(Color.Black.copy(alpha = 0.8f), blurRadius = 6f), letterSpacing = 1.sp)
    Box(Modifier.fillMaxWidth().heightIn(min = Touch), contentAlignment = Alignment.Center) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp).graphicsLayer { alpha = if (hidden) 0f else 1f },
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Mode.entries.forEach { m ->
                val sel = m == selected
                val color by animateColorAsState(if (sel) Amber else Color.White, tween(200), label = "modeColor")
                Box(
                    Modifier
                        .heightIn(min = Touch)
                        .widthIn(min = Touch)
                        .clip(CircleShape)
                        .selectable(selected = sel, enabled = !hidden, role = Role.Tab) { onSelect(m) }
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(m.label, color = color, style = style, maxLines = 1, softWrap = false)
                }
            }
        }
        if (holdStill) Text("Hold still", color = Color.White, style = style)
    }
}

@Composable
fun ShutterRow(engine: CameraEngine, rot: () -> Float, onFlip: () -> Unit) {
    val ui = engine.ui
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 32.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LastCapture(engine, rot)
        ShutterButton(engine, rot)
        val canFlip = ui.lenses.any { it.front } && ui.lenses.any { !it.front } && !ui.recording
        Box(
            Modifier
                .size(SideButton)
                .alpha(if (canFlip) 1f else 0f)
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f))
                .clickable(enabled = canFlip, role = Role.Button, onClick = onFlip)
                .semantics { contentDescription = "Switch camera" },
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.Cameraswitch, null, Modifier.turn(rot), tint = Color.White)
        }
    }
}

/** Thumbnail of the last photo / video; opens it in the gallery. */
@Composable
private fun LastCapture(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val ctx = LocalContext.current
    val image = remember(ui.thumb) { ui.thumb?.asImageBitmap() }
    Box(
        Modifier
            .size(SideButton)
            .alpha(if (ui.recording) 0f else 1f)
            .turn(rot)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.12f))
            .border(1.5.dp, Color.White.copy(alpha = 0.6f), CircleShape)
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
        else Icon(Icons.Outlined.PhotoLibrary, null, tint = Color.White.copy(alpha = 0.7f))
    }
}

/**
 * White circle for photos, red for video (a rounded square while recording). A thin ring runs round
 * it while a photo is taken and processed, so nothing has to cover the picture.
 */
@Composable
private fun ShutterButton(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val haptic = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(if (pressed) 0.9f else 1f, tween(90), label = "press")
    val video = ui.mode.video
    val busy = ui.capturing || ui.processing
    val enabled = ui.ready && (video || !ui.capturing)
    val inner by animateDpAsState(if (ui.recording) 28.dp else 60.dp, tween(180), label = "inner")
    val corner by animateDpAsState(if (ui.recording) 6.dp else 30.dp, tween(180), label = "corner")
    val fill by animateColorAsState(if (video) RecordRed else Color.White, tween(200), label = "fill")
    val name = when {
        ui.recording -> "Stop recording"
        video -> "Start recording"
        busy -> "Processing photo"
        else -> "Take photo"
    }
    Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(76.dp)
                .border(3.dp, Color.White.copy(alpha = if (busy) 0.3f else 1f), CircleShape)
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
                if (!video && ui.timer > 0 && !busy) Icon(Icons.Outlined.Timer, null, Modifier.turn(rot), tint = Color.Black)
            }
        }
        if (busy) BusyArc()
    }
}

/** A fixed-length arc turning on the shutter's outer ring, so it is as visible in every frame. */
@Composable
private fun BusyArc() {
    val turn = rememberInfiniteTransition(label = "busy")
        .animateFloat(0f, 360f, infiniteRepeatable(tween(1100, easing = LinearEasing)), label = "turn")
    Canvas(Modifier.size(76.dp).graphicsLayer { rotationZ = turn.value }) {
        val w = 3.dp.toPx()
        drawArc(
            Amber, startAngle = -90f, sweepAngle = 100f, useCenter = false,
            topLeft = Offset(w / 2, w / 2), size = Size(size.width - w, size.height - w),
            style = Stroke(w, cap = StrokeCap.Round),
        )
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
    Chip("3× telephoto", description = "Shoot with the 3× telephoto in Samsung Camera", icon = Icons.Outlined.OpenInNew) {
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
