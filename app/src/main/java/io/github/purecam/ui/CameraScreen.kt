package io.github.purecam.ui

import android.Manifest
import android.content.pm.PackageManager
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.purecam.camera.CameraEngine
import io.github.purecam.camera.Mode
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What is open above the zoom buttons. */
private enum class Panel { NONE, LOOKS, APERTURE }

@Composable
fun CameraScreen(engine: CameraEngine) {
    val ui = engine.ui
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val rotation = animateFloatAsState(ui.rotation.toFloat(), tween(200), label = "iconRotation")
    val rot = remember(rotation) { { rotation.value } }
    var showSky by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var panel by remember { mutableStateOf(Panel.NONE) }
    var proControl by remember { mutableStateOf<ProControl?>(null) }

    // ---- soft still of the last frame while the camera reopens (lens / mode / video setting change)
    val textureView = remember { arrayOfNulls<TextureView>(1) }
    var snapshot by remember { mutableStateOf<ImageBitmap?>(null) }
    val snapAlpha = remember { Animatable(0f) }
    fun transition() {
        val still = softSnapshot(textureView[0] ?: return) ?: return
        snapshot = still
        scope.launch { snapAlpha.snapTo(1f) }
    }
    DisposableEffect(engine) {
        engine.onBeforeReopen = ::transition
        onDispose { engine.onBeforeReopen = null }
    }
    LaunchedEffect(ui.streamSeq) {
        if (snapshot != null) {
            delay(60)
            snapAlpha.animateTo(0f, tween(200))
            snapshot = null
        }
    }
    // Never leave the still on screen if no new frame arrives
    LaunchedEffect(snapshot) {
        if (snapshot != null) {
            delay(2500)
            snapAlpha.animateTo(0f, tween(200)); snapshot = null
        }
    }

    fun changeMode(m: Mode) {
        if (m == ui.mode || ui.recording || engine.astro.running) return
        if (m.video != ui.mode.video || m == Mode.ASTRO || ui.mode == Mode.ASTRO) transition()
        panel = Panel.NONE; proControl = null
        engine.setMode(m)
    }

    // ---- microphone permission the first time Video is opened
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(ui.mode) {
        if (ui.mode.video && ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            micLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    BackHandler(panel != Panel.NONE || proControl != null) { panel = Panel.NONE; proControl = null }

    val topInset = WindowInsets.displayCutout.union(WindowInsets.statusBars).asPaddingValues().calculateTopPadding()
    val video = ui.mode.video

    val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val density = LocalDensity.current
    var controlsHeight by remember { mutableStateOf(156.dp) }

    // Small copies of the viewfinder for the look cards, only while they are open
    var live by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(panel) {
        if (panel != Panel.LOOKS) { live = null; return@LaunchedEffect }
        while (true) {
            textureView[0]?.takeIf { it.isAvailable && ui.ready }?.getBitmap(LIVE_W, LIVE_H)?.let { live = it.asImageBitmap() }
            delay(500)
        }
    }

    val accent = accentOf(ui.mode)
    val glow = animateColorAsState(accent.main, tween(500), label = "glow")

    ModeColours(ui.mode) {
    BoxWithConstraints(
        Modifier.fillMaxSize().background(Ink).drawBehind {
            // a breath of the mode's colour behind the controls, well away from the picture
            val c = Offset(size.width / 2, size.height * 1.02f)
            drawRect(Brush.radialGradient(listOf(glow.value.copy(alpha = 0.20f), Color.Transparent), c, size.width * 0.75f))
        },
    ) {
        // The photo preview sits under the top bar. Whatever floats over the picture ends at its bottom
        // edge, in every mode, so the zoom buttons never straddle the edge or move between modes.
        val photoBottom = topInset + TopBarHeight + maxWidth * 4f / 3f
        val spare = (maxHeight - photoBottom - navInset - controlsHeight).coerceAtLeast(0.dp)
        // The taller video preview ends just above the navigation bar, behind the controls
        val videoTop = (maxHeight - navInset - maxWidth / ui.previewAspect).coerceAtLeast(topInset)

        Viewfinder(
            engine, rot,
            snapshot = { snapshot },
            snapshotAlpha = { snapAlpha.value },
            onView = { textureView[0] = it },
            onSwipe = { step ->
                val i = Mode.entries.indexOf(ui.mode) + step
                if (i in Mode.entries.indices) changeMode(Mode.entries[i])
            },
            modifier = Modifier.align(Alignment.TopCenter).padding(top = if (video) videoTop else topInset + TopBarHeight),
        )

        if (ui.mode == Mode.ASTRO) AstroOverlay(engine, Modifier.align(Alignment.TopCenter).padding(top = topInset + TopBarHeight))

        TopBar(
            engine, rot, topInset,
            onSettings = { showSettings = true },
            looksOpen = panel == Panel.LOOKS,
            onLooks = { panel = if (panel == Panel.LOOKS) Panel.NONE else Panel.LOOKS },
            apertureOpen = panel == Panel.APERTURE,
            onAperture = { panel = if (panel == Panel.APERTURE) Panel.NONE else Panel.APERTURE },
            onVideoReopen = { transition() },
            onSky = { showSky = true },
        )

        MessagePill(engine, Modifier.align(Alignment.TopCenter).padding(top = topInset + TopBarHeight + 16.dp))

        // Bottom-anchored, so whatever opens above the zoom buttons never moves what is below them
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(if (video) VideoScrim else NoScrim)
                .padding(bottom = navInset),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (panel == Panel.LOOKS && !video) LooksStrip(engine) { live }
                if (panel == Panel.APERTURE && ui.mode == Mode.PORTRAIT) ApertureSlider(engine)
                if (ui.pro) {
                    ProSliderPanel(engine, proControl)
                    ProChips(engine, proControl) { proControl = if (proControl == it) null else it }
                }
                if (ui.mode == Mode.ASTRO) AstroControls(engine)
                else {
                    TelephotoAction(engine)
                    NightHint(engine) { changeMode(Mode.NIGHT) }
                    ZoomControl(engine, rot)
                }
            }
            Spacer(Modifier.height(spare / 2))
            Column(
                Modifier.onSizeChanged { controlsHeight = with(density) { it.height.toDp() } }.padding(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ModeSelector(engine, ::changeMode)
                ShutterRow(engine, rot) { panel = Panel.NONE; engine.flip() }
            }
            Spacer(Modifier.height(spare / 2))
        }

        if (showSky) SkySheet(engine) { showSky = false }
        if (showSettings) SettingsSheet(engine) { showSettings = false }
    }
    }
}

private const val LIVE_W = 114
private const val LIVE_H = 150

/** Keeps the controls readable over a bright video preview. */
private val VideoScrim = Brush.verticalGradient(
    0f to Color.Transparent, 0.4f to Ink.copy(alpha = 0.5f), 1f to Ink.copy(alpha = 0.85f),
)
private val NoScrim = Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent))

/** A tiny, blurred copy of what is on screen: cheap to make and to draw while the camera restarts. */
private fun softSnapshot(view: TextureView): ImageBitmap? {
    if (view.width <= 0 || view.height <= 0 || !view.isAvailable) return null
    val small = view.getBitmap(view.width / 16, view.height / 16) ?: return null
    return blurSmall(small)
}
