package io.github.purecam.ui

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Grid3x3
import androidx.compose.material.icons.rounded.HdrAuto
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.PanoramaWideAngle
import androidx.compose.material.icons.rounded.RawOn
import androidx.compose.material.icons.rounded.Vibration
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Codec
import io.github.purecam.camera.Mode
import io.github.purecam.camera.VideoProfile

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(engine: CameraEngine, onDismiss: () -> Unit) {
    val ui = engine.ui
    var showReport by remember { mutableStateOf(false) }
    if (showReport) DiagnosticsDialog(engine) { showReport = false }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Surface1,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Settings", Modifier.padding(start = 8.dp, bottom = 4.dp), color = Color.White, style = HeadlineStyle)
            Section("Photo", Mode.PHOTO) {
                Toggle(
                    Icons.Rounded.AutoAwesome, "Clean photos",
                    "Merges 6 to 8 frames, up to 15 in Night, to remove grain. Hold still while it shoots.", ui.clean, engine::setClean,
                )
                Toggle(
                    Icons.Rounded.HdrAuto, "HDR",
                    when {
                        !ui.caps.manualSensor -> "Not available: this lens doesn't let apps set the exposure."
                        !ui.clean -> "Needs Clean photos."
                        else -> "Two darker frames keep the detail in bright skies and windows. Only used when needed."
                    },
                    ui.hdr, engine::setHdr, enabled = ui.caps.manualSensor && ui.clean,
                )
                Toggle(
                    Icons.Rounded.PanoramaWideAngle, "Straighten ultra-wide in Natural",
                    "Other looks always correct the curved edges.", ui.uwCorrection, engine::setUwCorrection,
                )
                Toggle(
                    Icons.Rounded.RawOn, "Save RAW (DNG) as well",
                    if (ui.caps.raw) "About 24 MB per photo. Not used in Portrait." else "Not available on this lens.",
                    ui.raw, engine::setRaw, enabled = ui.caps.raw,
                )
            }
            Section("Video", Mode.VIDEO) {
                VideoProfile.entries.forEach { p ->
                    val offered = when (p) { VideoProfile.LOG -> ui.caps.log; VideoProfile.HDR -> ui.caps.hdrVideo; else -> true }
                    Choice(p.title, if (offered) p.detail else "Not offered to apps on this lens.", ui.videoProfile == p, enabled = offered) { engine.setVideoProfile(p) }
                }
                Row(Modifier.height(IntrinsicSize.Max).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Codec.entries.forEach { c -> CodecCard(c, ui.codec == c, Modifier.weight(1f).fillMaxHeight()) { engine.setCodec(c) } }
                }
                Toggle(Icons.Rounded.Vibration, "Stabilisation", "Electronic; crops slightly.", ui.stabilization, engine::setStabilization)
            }
            Section("Shooting", Mode.PRO) {
                Toggle(Icons.Rounded.Grid3x3, "Grid lines", null, ui.grid, engine::setGrid)
                Toggle(Icons.AutoMirrored.Rounded.VolumeUp, "Volume keys as shutter", null, ui.volumeShutter, engine::setVolumeShutter)
                Toggle(Icons.Rounded.MusicNote, "Shutter sounds", null, ui.sound, engine::setSound)
            }
            Section("About", Mode.NIGHT) {
                Line(Icons.Rounded.Insights, "Camera diagnostics", "Lenses this phone offers to apps, and how the last photo was made.", Modifier.clickable { showReport = true }) {
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, tint = Dim)
                }
            }
            Text(
                "PureCam ${BuildInfo.version(LocalContext.current)} · Saved to Gallery › DCIM › PureCam",
                Modifier.fillMaxWidth(), color = Dim, style = CaptionStyle, textAlign = TextAlign.Center,
            )
        }
    }
}

private object BuildInfo {
    fun version(ctx: android.content.Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: ""
}

/** A card of settings. It wears the colour of the mode it belongs to. */
@Composable
private fun Section(title: String, colours: Mode, content: @Composable ColumnScope.() -> Unit) = ModeColours(colours) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp)).background(Surface2).padding(vertical = 8.dp)) {
        Text(title, Modifier.padding(start = 16.dp, top = 8.dp, bottom = 4.dp), color = LocalAccent.current.main, style = LabelStyle)
        content()
    }
}

@Composable
private fun Line(icon: ImageVector, title: String, subtitle: String?, modifier: Modifier = Modifier, enabled: Boolean = true, end: @Composable () -> Unit) {
    val accent = LocalAccent.current
    val fade = if (enabled) 1f else 0.4f
    Row(
        modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(accent.main.copy(alpha = 0.16f * fade)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = accent.main.copy(alpha = fade))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White.copy(alpha = fade), style = TitleStyle)
            if (subtitle != null) Text(subtitle, color = Dim, style = CaptionStyle)
        }
        end()
    }
}

@Composable
private fun Toggle(icon: ImageVector, title: String, subtitle: String?, checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val accent = LocalAccent.current
    Line(icon, title, subtitle, Modifier.toggleable(checked && enabled, enabled = enabled, role = Role.Switch, onValueChange = onChange), enabled) {
        Switch(
            checked = checked && enabled, onCheckedChange = null, enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Ink, checkedTrackColor = accent.main,
                uncheckedThumbColor = Color.White.copy(alpha = 0.7f), uncheckedTrackColor = Surface3, uncheckedBorderColor = Color.Transparent,
            ),
        )
    }
}

@Composable
private fun Choice(title: String, subtitle: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    val fade = if (enabled) 1f else 0.4f
    Row(
        Modifier.fillMaxWidth().selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            RadioButton(
                selected = selected, onClick = null, enabled = enabled,
                colors = RadioButtonDefaults.colors(selectedColor = LocalAccent.current.main, unselectedColor = Dim),
            )
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Color.White.copy(alpha = fade), style = TitleStyle)
            Text(subtitle, color = Dim, style = CaptionStyle)
        }
    }
}

@Composable
private fun CodecCard(codec: Codec, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val accent = LocalAccent.current
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier.clip(shape).background(Surface3)
            .border(2.dp, if (selected) accent.brush else SolidColor(Color.Transparent), shape)
            .selectable(selected, role = Role.RadioButton, onClick = onClick).padding(14.dp),
    ) {
        Text(codec.title, color = if (selected) accent.main else Color.White, style = LabelStyle)
        Text(codec.detail, color = Dim, style = CaptionStyle)
    }
}

@Composable
private fun DiagnosticsDialog(engine: CameraEngine, onDismiss: () -> Unit) {
    val report = remember { engine.diagnostics() }
    val clipboard = LocalClipboardManager.current
    val ctx = LocalContext.current
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = Ink) {
            Column(Modifier.fillMaxSize().systemBarsPadding().padding(12.dp)) {
                Row {
                    Text("Camera report", Modifier.weight(1f).padding(top = 12.dp), color = Color.White, style = TitleStyle)
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(report))
                        engine.toast("Report copied")
                    }) { Text("Copy", color = LocalAccent.current.main) }
                    TextButton(onClick = {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                        ctx.startActivity(Intent.createChooser(send, "Share camera report"))
                    }) { Text("Share", color = LocalAccent.current.main) }
                    TextButton(onClick = onDismiss) { Text("Close", color = Color.White) }
                }
                Text(
                    report,
                    Modifier.weight(1f).verticalScroll(rememberScrollState()),
                    color = Color.White.copy(alpha = 0.85f), fontSize = 11.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
                )
            }
        }
    }
}
