package io.github.purecam.ui

import android.os.SystemClock
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.RawOff
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Timer10
import androidx.compose.material.icons.rounded.Timer3
import androidx.compose.material.icons.rounded.TimerOff
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Flash
import io.github.purecam.camera.Mode
import io.github.purecam.camera.VideoProfile
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

val TopBarHeight = 64.dp

@Composable
fun TopBar(
    engine: CameraEngine,
    rot: () -> Float,
    topInset: Dp,
    onSettings: () -> Unit,
    looksOpen: Boolean,
    onLooks: () -> Unit,
    apertureOpen: Boolean,
    onAperture: () -> Unit,
    onVideoReopen: () -> Unit,
    onSky: () -> Unit,
) {
    val ui = engine.ui
    Box(
        Modifier.fillMaxWidth().padding(top = topInset).height(TopBarHeight).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (ui.recording) {
            RecordingTime(ui.recordStart)
            return@Box
        }
        if (ui.mode == Mode.ASTRO) {
            AstroTopBar(engine, rot, onSky, onSettings)
            return@Box
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            if (ui.mode.video) VideoControls(engine, rot, onVideoReopen)
            else {
                Row(Modifier.glass()) {
                    if (ui.caps.flash && ui.mode != Mode.NIGHT) FlashButton(engine, rot)
                    val (icon, next) = when (ui.timer) {
                        3 -> Icons.Rounded.Timer3 to 10
                        10 -> Icons.Rounded.Timer10 to 0
                        else -> Icons.Rounded.TimerOff to 3
                    }
                    BarIcon(icon, if (ui.timer > 0) "Timer ${ui.timer} seconds" else "Timer off", rot, active = ui.timer > 0) { engine.setTimer(next) }
                }
                Chip(
                    ui.look.title, description = "Look: ${ui.look.title}", active = looksOpen,
                    icon = Icons.Rounded.AutoAwesome, maxWidth = 92, onClick = onLooks,
                )
            }
            if (ui.mode == Mode.PORTRAIT) {
                val f = "ƒ" + fmtF(ui.aperture)
                Chip(f, Modifier.turn(rot), "Background blur, aperture $f", active = apertureOpen, onClick = onAperture)
            }
            Row(Modifier.glass()) {
                if (!ui.mode.video && ui.mode != Mode.PORTRAIT && ui.caps.raw) {
                    BarIcon(if (ui.raw) Icons.Rounded.RawOn else Icons.Rounded.RawOff, if (ui.raw) "RAW on" else "RAW off", rot, active = ui.raw) {
                        engine.setRaw(!ui.raw)
                    }
                }
                BarIcon(Icons.Rounded.Tune, "Settings", rot, onClick = onSettings)
            }
        }
    }
}

@Composable
private fun FlashButton(engine: CameraEngine, rot: () -> Float) {
    val ui = engine.ui
    val (icon, next) = when (ui.flash) {
        Flash.OFF -> Icons.Rounded.FlashOff to Flash.AUTO
        Flash.AUTO -> Icons.Rounded.FlashAuto to Flash.ON
        Flash.ON -> Icons.Rounded.FlashOn to Flash.TORCH
        Flash.TORCH -> Icons.Rounded.FlashlightOn to Flash.OFF
    }
    val name = if (ui.flash == Flash.TORCH) "Flash: torch" else "Flash ${ui.flash.name.lowercase()}"
    BarIcon(icon, name, rot, active = ui.flash != Flash.OFF) { engine.setFlash(next) }
}

@Composable
private fun VideoControls(engine: CameraEngine, rot: () -> Float, onVideoReopen: () -> Unit) {
    val ui = engine.ui
    if (ui.caps.flash) {
        Row(Modifier.glass()) {
            BarIcon(
                if (ui.torch) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                if (ui.torch) "Torch on" else "Torch off", rot, active = ui.torch,
            ) { engine.setTorch(!ui.torch) }
        }
    }
    val res = when { ui.effRes >= 2160 -> "4K"; ui.effRes >= 1080 -> "FHD"; else -> "HD" }
    Chip(res, Modifier.turn(rot), "Resolution $res", active = ui.effRes >= 2160, enabled = ui.caps.uhd) {
        onVideoReopen(); engine.setVideoRes(if (ui.videoRes == 2160) 1080 else 2160)
    }
    Chip("${ui.effFps} fps", Modifier.turn(rot), "${ui.effFps} frames per second", active = ui.effFps == 60) {
        if (!ui.caps.fps60 && ui.videoFps == 30) engine.toast("60 fps isn't offered to apps at this resolution on this lens")
        else { onVideoReopen(); engine.setVideoFps(if (ui.videoFps == 60) 30 else 60) }
    }
    Chip(ui.videoProfile.short, Modifier.turn(rot), "Profile ${ui.videoProfile.title}", active = ui.videoProfile != VideoProfile.STANDARD) {
        val all = VideoProfile.entries.filter { (it != VideoProfile.LOG || ui.caps.log) && (it != VideoProfile.HDR || ui.caps.hdrVideo) }
        engine.setVideoProfile(all[(all.indexOf(ui.videoProfile) + 1) % all.size])
    }
}

fun fmtF(f: Float) = if (f < 10f && f != f.roundToInt().toFloat()) String.format(Locale.US, "%.1f", f) else f.roundToInt().toString()

@Composable
private fun RecordingTime(start: Long) {
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(start) {
        while (true) { now = SystemClock.elapsedRealtime(); delay(250) }
    }
    val secs = ((now - start) / 1000).coerceAtLeast(0)
    val blink = rememberInfiniteTransition(label = "rec")
    val dot = blink.animateFloat(1f, 0.2f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "dot")
    Row(
        Modifier.clip(CircleShape).background(RecordRed).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).graphicsLayer { alpha = dot.value }.clip(CircleShape).background(Color.White))
        Spacer(Modifier.width(8.dp))
        Text(
            String.format(Locale.US, "%02d:%02d:%02d", secs / 3600, (secs / 60) % 60, secs % 60),
            color = Color.White, style = TitleStyle,
        )
    }
}
