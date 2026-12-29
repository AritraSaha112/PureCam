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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FlashAuto
import androidx.compose.material.icons.outlined.FlashOff
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.FlashlightOff
import androidx.compose.material.icons.outlined.FlashlightOn
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RawOff
import androidx.compose.material.icons.outlined.RawOn
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Timer10
import androidx.compose.material.icons.outlined.Timer3
import androidx.compose.material.icons.outlined.TimerOff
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Flash
import io.github.purecam.camera.Mode
import io.github.purecam.camera.VideoProfile
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

val TopBarHeight = 56.dp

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
) {
    val ui = engine.ui
    Box(
        Modifier
            .fillMaxWidth()
            .background(
                if (ui.mode.video) Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.6f), Color.Transparent))
                else Brush.verticalGradient(listOf(Color.Black, Color.Black)),
            )
            .padding(top = topInset)
            .height(TopBarHeight)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (ui.recording) {
            RecordingTime(ui.recordStart)
            return@Box
        }
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (ui.mode.video) {
                if (ui.caps.flash) {
                    BarIcon(
                        if (ui.torch) Icons.Outlined.FlashlightOn else Icons.Outlined.FlashlightOff,
                        if (ui.torch) "Torch on" else "Torch off", rot, active = ui.torch,
                    ) { engine.setTorch(!ui.torch) }
                } else {
                    Spacer(Modifier.size(Touch))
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
                    val all = VideoProfile.entries
                    engine.setVideoProfile(all[(all.indexOf(ui.videoProfile) + 1) % all.size])
                }
            } else {
                if (ui.caps.flash) {
                    val (icon, next) = when (ui.flash) {
                        Flash.OFF -> Icons.Outlined.FlashOff to Flash.AUTO
                        Flash.AUTO -> Icons.Outlined.FlashAuto to Flash.ON
                        Flash.ON -> Icons.Outlined.FlashOn to Flash.TORCH
                        Flash.TORCH -> Icons.Outlined.FlashlightOn to Flash.OFF
                    }
                    val name = if (ui.flash == Flash.TORCH) "Flash: torch" else "Flash ${ui.flash.name.lowercase()}"
                    BarIcon(icon, name, rot, active = ui.flash != Flash.OFF) { engine.setFlash(next) }
                } else {
                    Spacer(Modifier.size(Touch))
                }
                val (timerIcon, nextTimer) = when (ui.timer) {
                    3 -> Icons.Outlined.Timer3 to 10
                    10 -> Icons.Outlined.Timer10 to 0
                    else -> Icons.Outlined.TimerOff to 3
                }
                BarIcon(timerIcon, if (ui.timer > 0) "Timer ${ui.timer} seconds" else "Timer off", rot, active = ui.timer > 0) {
                    engine.setTimer(nextTimer)
                }
                // Fixed slots either side, so nothing shifts when the look name changes or RAW is unavailable
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Chip(
                        ui.look.title, description = "Look: ${ui.look.title}", active = looksOpen,
                        icon = Icons.Outlined.Palette, maxWidth = 96, onClick = onLooks,
                    )
                }
                Box(Modifier.width(64.dp), contentAlignment = Alignment.Center) {
                    if (ui.mode == Mode.PORTRAIT) {
                        val f = "ƒ" + fmtF(ui.aperture)
                        Chip(f, Modifier.turn(rot), "Background blur, aperture $f", active = apertureOpen, onClick = onAperture)
                    } else if (ui.caps.raw) {
                        BarIcon(if (ui.raw) Icons.Outlined.RawOn else Icons.Outlined.RawOff, if (ui.raw) "RAW on" else "RAW off", rot, active = ui.raw) {
                            engine.setRaw(!ui.raw)
                        }
                    }
                }
            }
            BarIcon(Icons.Outlined.Settings, "Settings", rot, onClick = onSettings)
        }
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
        Modifier.clip(RoundedCornerShape(8.dp)).background(RecordRed).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(8.dp).graphicsLayer { alpha = dot.value }.clip(CircleShape).background(Color.White))
        Spacer(Modifier.width(8.dp))
        Text(
            String.format(Locale.US, "%02d:%02d:%02d", secs / 3600, (secs / 60) % 60, secs % 60),
            color = Color.White, style = TitleStyle, fontFamily = FontFamily.Monospace,
        )
    }
}
