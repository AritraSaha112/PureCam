package io.github.purecam.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraAccessException
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.MeteringRectangle
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.camera2.params.TonemapCurve
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.media.MediaActionSound
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Surface
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import io.github.purecam.astro.AstroState
import io.github.purecam.astro.Dark
import io.github.purecam.astro.FrameKind
import io.github.purecam.astro.FrameRows
import io.github.purecam.astro.Run
import io.github.purecam.astro.Stack
import io.github.purecam.astro.StarField
import io.github.purecam.astro.formatSeconds
import io.github.purecam.astro.formatSpan
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.io.FileDescriptor
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class LensCaps(
    val manualSensor: Boolean = false,
    val isoRange: IntRange = 100..100,
    val expRange: LongRange = 1_000_000L..1_000_000L,
    val minFocus: Float = 0f,
    val evRange: IntRange = 0..0,
    val evStep: Float = 1f,
    val flash: Boolean = false,
    val raw: Boolean = false,
    val awbModes: List<Int> = listOf(CameraMetadata.CONTROL_AWB_MODE_AUTO),
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
    val uhd: Boolean = false,
    val fps60: Boolean = false,
    val log: Boolean = false,
    /** 10-bit HDR video (HLG). */
    val hdrVideo: Boolean = false,
)

/** A short note for the user; [time] tells two equal ones apart. */
data class Message(val text: String, val time: Long)

/** All state the UI draws. Written from the camera thread and read by Compose. */
class CamUi {
    var photoLenses by mutableStateOf<List<Lens>>(emptyList())
    var videoLenses by mutableStateOf<List<Lens>>(emptyList())
    var blocked by mutableStateOf<Set<String>>(emptySet())
    var lens by mutableStateOf<Lens?>(null)
    var caps by mutableStateOf(LensCaps())
    var mode by mutableStateOf(Mode.PHOTO)
    var previewAspect by mutableFloatStateOf(0.75f)
    var ready by mutableStateOf(false)
    var streamSeq by mutableIntStateOf(0)
    var capturing by mutableStateOf(false)
    var processing by mutableStateOf(false)
    var countdown by mutableIntStateOf(0)
    var shutterBlink by mutableIntStateOf(0)
    var message by mutableStateOf<Message?>(null)
    /** Share of a photo's frames taken so far (0..1). */
    var shotProgress by mutableFloatStateOf(0f)
    /** The scene is dim enough that Night would clearly help. */
    var dim by mutableStateOf(false)
    var thumb by mutableStateOf<Bitmap?>(null)
    var lastUri by mutableStateOf<Uri?>(null)
    var lastIsVideo by mutableStateOf(false)
    var focusPoint by mutableStateOf<Offset?>(null)
    var focusLocked by mutableStateOf(false)
    /** Zoom relative to the 1× lens (0.5, 1, 2.4, 3 …). Mirrors [ZoomModel.zoom]. */
    var zoom by mutableFloatStateOf(1f)
    var liveIso by mutableIntStateOf(0)
    var liveExposure by mutableLongStateOf(0L)
    var activeSensor by mutableStateOf<String?>(null)
    /** Extra zoom PureCam applies itself when the phone ignores a zoom request (viewfinder + saved photo). */
    var softZoom by mutableFloatStateOf(1f)
    /** Time of the last pinch or dial movement, used to show the zoom dial. */
    var zoomActivity by mutableLongStateOf(0L)
    /** Focal length (mm) the camera reports for the current frame: tells whether the telephoto module is really in use. */
    var liveFocal by mutableFloatStateOf(0f)
    var rotation by mutableIntStateOf(0)

    // Video
    var recording by mutableStateOf(false)
    var recordStart by mutableLongStateOf(0L)
    var effRes by mutableIntStateOf(1080)
    var effFps by mutableIntStateOf(30)
    var torch by mutableStateOf(false)

    // Pro (manual) controls; null = automatic
    val pro: Boolean get() = mode == Mode.PRO
    var iso by mutableStateOf<Int?>(null)
    var exposure by mutableStateOf<Long?>(null)
    var focus by mutableStateOf<Float?>(null)
    var awb by mutableIntStateOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)
    /** Exposure compensation in camera steps: the slider at the focus box, or the EV control in Pro. */
    var ev by mutableIntStateOf(0)

    // Settings
    var look by mutableStateOf(Look.NATURAL)
    var aperture by mutableFloatStateOf(2.8f)
    var videoProfile by mutableStateOf(VideoProfile.STANDARD)
    var videoRes by mutableIntStateOf(2160)
    var videoFps by mutableIntStateOf(30)
    var codec by mutableStateOf(Codec.H264)
    var stabilization by mutableStateOf(true)
    var raw by mutableStateOf(false)
    /** Merge a burst of frames to remove grain. */
    var clean by mutableStateOf(true)
    /** Add darker frames so bright skies and windows keep their detail. */
    var hdr by mutableStateOf(true)
    /** What happened in the last multi-frame shot, for the camera report. */
    var lastMerge by mutableStateOf("no multi-frame photo taken yet")
    var grid by mutableStateOf(true)
    var sound by mutableStateOf(true)
    var volumeShutter by mutableStateOf(true)
    var uwCorrection by mutableStateOf(false)
    var flash by mutableStateOf(Flash.OFF)
    var timer by mutableIntStateOf(0)

    val lenses: List<Lens> get() = (if (mode.video) videoLenses else photoLenses).filter { it.key !in blocked }
}

class CameraEngine(private val app: Context, lensSource: (CameraManager) -> LensSet = LensCatalog::discover) {
    private val cm = app.getSystemService(CameraManager::class.java)
    private val thread = HandlerThread("PureCam-camera").apply { start() }
    private val handler = Handler(thread.looper)
    private val executor = Executor { handler.post(it) }
    private val scope = CoroutineScope(SupervisorJob() + handler.asCoroutineDispatcher())
    private val mutex = Mutex()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = Settings(app)
    private val sound = MediaActionSound().apply {
        load(MediaActionSound.SHUTTER_CLICK)
        load(MediaActionSound.START_VIDEO_RECORDING)
        load(MediaActionSound.STOP_VIDEO_RECORDING)
    }
    val ui = CamUi()
    val astro = AstroState(app)

    @Volatile private var texture: SurfaceTexture? = null
    @Volatile private var resumed = false
    @Volatile private var orientation = 0
    @Volatile private var firstFrame = false

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSurface: Surface? = null
    private var jpegReader: ImageReader? = null
    private var yuvReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var openLens: Lens? = null
    private var openVideo = false
    private var lastIso = 100
    private var lastExposure = 16_666_666L
    private var lastBoost = 100
    /** What each lens' RAW colours have to be multiplied by to match the phone's, once a check has succeeded. */
    private val rawGain = ConcurrentHashMap<String, FloatArray>()
    /** How often the check failed, for lenses where it hasn't succeeded yet. */
    private val rawMisses = ConcurrentHashMap<String, Int>()
    private var lastAeState = CameraMetadata.CONTROL_AE_STATE_INACTIVE
    private var afRegion: MeteringRectangle? = null
    private var afResetJob: Job? = null
    private var lastUiUpdate = 0L
    /** Exposure compensation of the last finished preview frame, for tests. */
    @Volatile var lastPreviewEv = 0
        private set

    // Zoom: [zoomModel] belongs to the main thread; [zoomNow] is what the camera thread reads
    private val zoomModel = ZoomModel()
    @Volatile private var zoomNow = 1f
    private var animation: Job? = null
    private val mainScope = CoroutineScope(SupervisorJob() + main.asCoroutineDispatcher())
    /** Set by the UI: called just before the camera is reopened, while the old picture is still there. */
    var onBeforeReopen: (() -> Unit)? = null
    /** Zoom value of the last preview / still request and the camera it went to (for tests and logs). */
    @Volatile var lastPreviewZoom = 0f
        private set
    @Volatile var lastStillZoom = 0f
        private set
    @Volatile var openCameraId: String? = null
        private set

    private val capsCache = ConcurrentHashMap<String, LensCaps>()
    private val previewSignal = Channel<Unit>(Channel.CONFLATED)
    private val reopenSeq = AtomicInteger()

    /** True from the shutter press until that photo is saved: one merge in memory at a time. */
    private val shotBusy = AtomicBoolean(false)
    private val toggling = AtomicBoolean(false)
    private var shotJob: Job? = null
    private var counting = false

    // Zoom the phone ignored, and the request value it was measured for
    private var softNow = 1f
    private var softAsked = 1f

    // Video recording
    private var recorderSurface: Surface? = null
    private var recorder: MediaRecorder? = null
    private var recordUri: Uri? = null
    private var recordPfd: ParcelFileDescriptor? = null
    private var videoSize = Size(1920, 1080)
    private var videoFps = 30
    private var recordHdr = false
    private val hdrRefused = ConcurrentHashMap.newKeySet<String>()

    init {
        GpuFinisher.guard(app.filesDir)
        val set = lensSource(cm)
        ui.photoLenses = set.photo
        ui.videoLenses = set.video
        ui.raw = prefs.raw
        ui.clean = prefs.clean
        ui.hdr = prefs.hdr
        rawGain.putAll(prefs.rawGain)
        ui.grid = prefs.grid
        ui.sound = prefs.sound
        ui.volumeShutter = prefs.volumeShutter
        ui.uwCorrection = prefs.uwCorrection
        ui.flash = prefs.flash
        ui.timer = prefs.timer
        ui.look = prefs.look
        ui.aperture = prefs.aperture
        ui.videoProfile = prefs.videoProfile
        ui.videoRes = prefs.videoRes
        ui.videoFps = prefs.videoFps
        ui.codec = prefs.codec
        ui.stabilization = prefs.stabilization
        val lens = set.photo.firstOrNull { it.key == prefs.lastLens } ?: LensCatalog.main(set.photo, front = false) ?: set.photo.firstOrNull()
        ui.lens = lens
        zoomModel.setLenses(ui.lenses.map(::spec))
        lens?.let { zoomModel.select(spec(it)) }
        syncZoom()
        // Latest value wins: however fast the zoom or a slider moves, at most ~30 requests a second,
        // and the last change is always sent.
        scope.launch {
            for (signal in previewSignal) {
                mutex.withLock { startPreviewLocked() }
                delay(33)
            }
        }
        refreshThumbnail()
    }

    private fun refreshThumbnail() {
        scope.launch(Dispatchers.IO) {
            val (uri, video) = Saver.latest(app) ?: return@launch
            val t = Saver.thumbnail(app, uri)
            main.post { ui.lastUri = uri; ui.lastIsVideo = video; ui.thumb = t }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    fun onResume() { resumed = true; reopen() }

    fun onPause() {
        resumed = false
        cancelCountdown()
        stopAstro()
        early?.cancel()
        clearFocus()
        scope.launch { mutex.withLock { closeLocked() } }
    }

    fun onSurfaceAvailable(t: SurfaceTexture) { texture = t; reopen() }

    fun onSurfaceDestroyed(t: SurfaceTexture) {
        texture = null
        scope.launch { mutex.withLock { closeLocked(); t.release() } }
    }

    fun setDeviceOrientation(degrees: Int) {
        val r = ((degrees + 45) / 90 * 90) % 360
        if (r == orientation) return
        orientation = r
        var target = -r
        val cur = ui.rotation
        while (target - cur > 180) target -= 360
        while (target - cur < -180) target += 360
        ui.rotation = target
    }

    // ------------------------------------------------------------------ lenses & zoom
    // All of these run on the main thread. The maths lives in [ZoomModel].

    private fun spec(l: Lens): ZoomLens {
        val c = capsOf(l)
        return ZoomLens(l.key, l.openId, l.front, l.ratio, l.zoomRatio, c.minZoom, c.maxZoom)
    }

    private fun lensFor(key: String): Lens? = ui.lenses.firstOrNull { it.key == key }

    /** Copies the model into the UI state. */
    private fun syncZoom(remember: Boolean = true) {
        zoomNow = zoomModel.zoom
        ui.zoom = zoomModel.zoom
        val key = zoomModel.lens?.key ?: return
        if (ui.lens?.key == key) return
        val l = lensFor(key) ?: return
        ui.lens = l
        ui.caps = capsOf(l)
        // A lens that still has to be opened is remembered once it has (see openLocked)
        if (remember && !ui.mode.video) prefs.lastLens = l.key
    }

    private fun stopAnimation() {
        animation?.cancel()
        animation = null
    }

    private fun applyZoom(change: ZoomChange) {
        when (change) {
            ZoomChange.NONE -> return
            ZoomChange.REFUSED -> { toast("This lens can't be switched to while recording"); return }
            else -> {}
        }
        // A focus point measured at another zoom no longer matches the picture
        if (ui.focusPoint != null) clearFocus()
        if (change == ZoomChange.REOPEN) {
            onBeforeReopen?.invoke()
            syncZoom(remember = false)
            resetManual()
            reopen()
        } else {
            syncZoom()
            requestPreview()
        }
    }

    /** A zoom button: exactly [target]× relative to the 1× lens. */
    fun tapZoom(target: Float) {
        stopAnimation()
        applyZoom(zoomModel.tap(target, ui.recording, SystemClock.uptimeMillis()))
        if (!zoomModel.animating) return
        animation = mainScope.launch {
            var more = true
            while (more) {
                delay(16)
                more = zoomModel.tick(SystemClock.uptimeMillis())
                syncZoom()
                requestPreview()
            }
        }
    }

    /** Pinch zoom. Zoom runs continuously across all lenses, like an iPhone. */
    fun pinch(factor: Float) = dragZoom(zoomModel.zoom * factor)

    fun dragZoom(target: Float) {
        if (ui.mode == Mode.ASTRO) return
        stopAnimation()
        ui.zoomActivity = SystemClock.uptimeMillis()
        applyZoom(zoomModel.drag(target, ui.recording))
    }

    fun flip() {
        if (ui.recording) return
        stopAnimation()
        cancelCountdown()
        applyZoom(zoomModel.flip(false))
    }

    /** Smallest and largest zoom reachable on the current side of the phone. */
    fun zoomRange(): Pair<Float, Float> = zoomModel.range()

    /** Values of the zoom buttons for the current side of the phone. */
    fun zoomPresets(): List<Float> = zoomModel.presets()

    /** True when going to [target] would mean switching cameras (not possible while recording). */
    fun zoomNeedsReopen(target: Float) = zoomModel.needsReopen(target)

    // ------------------------------------------------------------------ modes & settings

    fun setMode(m: Mode) {
        if (m == ui.mode || ui.recording || astro.running) return
        val astroChange = m == Mode.ASTRO || ui.mode == Mode.ASTRO
        val sky = if (m == Mode.ASTRO) astroLens() else null
        if (m == Mode.ASTRO && sky == null) { toast("Astro needs RAW, which this phone doesn't offer to apps"); return }
        cancelCountdown()
        stopAnimation()
        val videoChange = m.video != ui.mode.video
        val before = ui.lens?.key
        ui.mode = m
        if (m != Mode.PRO) resetManual()
        zoomModel.setLenses(ui.lenses.map(::spec))
        if (sky != null) { ui.lens = sky; zoomModel.select(spec(sky)) }
        syncZoom(remember = sky == null)
        clearFocus()
        if (videoChange || astroChange || ui.lens?.key != before) reopen() else requestPreview()
    }

    fun setFlash(f: Flash) { ui.flash = f; prefs.flash = f; requestPreview() }
    fun setTorch(v: Boolean) { ui.torch = v; requestPreview() }
    fun setTimer(t: Int) { ui.timer = t; prefs.timer = t }
    fun setGrid(v: Boolean) { ui.grid = v; prefs.grid = v }
    fun setSound(v: Boolean) { ui.sound = v; prefs.sound = v }
    fun setVolumeShutter(v: Boolean) { ui.volumeShutter = v; prefs.volumeShutter = v }
    fun setUwCorrection(v: Boolean) { ui.uwCorrection = v; prefs.uwCorrection = v; requestPreview() }
    fun setRaw(v: Boolean) { ui.raw = v; prefs.raw = v; reopen() }
    fun setClean(v: Boolean) { ui.clean = v; prefs.clean = v; reopen() }
    fun setHdr(v: Boolean) { ui.hdr = v; prefs.hdr = v }
    fun setLook(l: Look) { ui.look = l; prefs.look = l; requestPreview() }
    fun setAperture(f: Float) { ui.aperture = f; prefs.aperture = f }
    fun setVideoProfile(p: VideoProfile) {
        if (p == VideoProfile.LOG && !ui.caps.log) { toast("This lens doesn't allow a custom tone curve, so LOG isn't available"); return }
        if (p == VideoProfile.HDR && !ui.caps.hdrVideo) { toast("This phone doesn't let apps record 10-bit HDR on this lens"); return }
        // 10-bit needs differently built outputs, so the camera has to be reopened
        val rebuild = ui.mode.video && (p == VideoProfile.HDR) != (ui.videoProfile == VideoProfile.HDR)
        if (rebuild && ui.recording) return
        ui.videoProfile = p; prefs.videoProfile = p
        if (rebuild) reopen() else requestPreview()
    }
    fun setVideoRes(r: Int) { if (ui.recording) return; ui.videoRes = r; prefs.videoRes = r; reopen() }
    fun setVideoFps(f: Int) { if (ui.recording) return; ui.videoFps = f; prefs.videoFps = f; reopen() }
    fun setCodec(c: Codec) { if (ui.recording) return; ui.codec = c; prefs.codec = c; reopen() }
    fun setStabilization(v: Boolean) { ui.stabilization = v; prefs.stabilization = v; requestPreview() }

    private fun resetManual() {
        ui.iso = null; ui.exposure = null; ui.focus = null
        ui.awb = CameraMetadata.CONTROL_AWB_MODE_AUTO; ui.ev = 0
    }
    fun setIso(v: Int?) { ui.iso = v; requestPreview() }
    fun setExposure(v: Long?) { ui.exposure = v; requestPreview() }
    fun setFocus(v: Float?) { ui.focus = v; if (v != null) clearFocus(); requestPreview() }
    fun setAwb(v: Int) { ui.awb = v; requestPreview() }
    fun setEv(v: Int) { ui.ev = v; requestPreview() }

    /** Tap-to-focus/meter. nx, ny are 0..1 positions on the (portrait) preview. */
    fun tapFocus(nx: Float, ny: Float) {
        if (ui.mode == Mode.ASTRO) return // stars are too faint for autofocus
        if (ui.lens == null) return
        ui.focusPoint = Offset(nx, ny)
        ui.focusLocked = false
        // A new spot starts at normal brightness; in Pro the value belongs to the EV control
        if (!ui.pro) ui.ev = 0
        scope.launch {
            mutex.withLock {
                val l = openLens ?: return@withLock
                afRegion = meteringRect(l, nx, ny)
                startPreviewLocked()
                if (ui.focus == null) triggerAfLocked()
            }
        }
        holdFocus()
    }

    /** Starts the time until the focus box disappears and focus and brightness are automatic again. */
    private fun holdFocus() {
        afResetJob?.cancel()
        val point = ui.focusPoint ?: return
        val ms = Brightness.holdMs(adjusted = ui.ev != 0 && !ui.pro, video = ui.mode.video) ?: return
        afResetJob = scope.launch {
            delay(ms)
            mutex.withLock {
                afRegion = null
                if (!ui.pro) ui.ev = 0
                main.post { if (ui.focusPoint == point) ui.focusPoint = null }
                startPreviewLocked()
            }
        }
    }

    /** Whether the slider next to the focus box can do anything: not with a manual ISO or shutter speed. */
    val brightnessAvailable: Boolean
        get() = Brightness.available(ui.caps.evRange, ui.caps.evStep) && !manualExposureActive(ui.caps)

    /** The slider next to the focus box, in stops. */
    fun setBrightness(stops: Float) {
        if (ui.focusPoint == null || !brightnessAvailable) return
        val v = Brightness.steps(stops, ui.caps.evRange, ui.caps.evStep)
        holdFocus()
        if (v == ui.ev) return
        ui.ev = v
        holdFocus()
        requestPreview()
    }

    private var early: Job? = null

    /** Pressed while the camera is still switching (a new mode or lens): the press counts as soon as it is ready. */
    private fun shutterWhenReady() {
        if (!resumed || early?.isActive == true) return
        val mode = ui.mode
        early = mainScope.launch {
            withTimeoutOrNull(3_000) { while (!ui.ready) delay(20) } ?: return@launch
            if (resumed && ui.mode == mode) shutter()
        }
    }

    /** Shutter button / volume key. */
    fun shutter() {
        if (!ui.ready) { shutterWhenReady(); return }
        if (ui.mode.video) { toggleRecording(); return }
        if (ui.mode == Mode.ASTRO) { if (astro.running) stopAstro() else startAstro(); return }
        if (!ui.ready || !shotBusy.compareAndSet(false, true)) return
        afResetJob?.cancel() // focus and brightness must last until the photo is taken; the time restarts after it
        val t = ui.timer
        shotJob = scope.launch {
            try {
                if (t > 0) {
                    counting = true
                    for (i in t downTo 1) { main.post { ui.countdown = i }; delay(1000) }
                    counting = false
                    main.post { ui.countdown = 0 }
                }
                // The camera is only held while the frames are taken; merging and saving run without it,
                // so zoom, focus and mode changes keep working meanwhile.
                val finish = mutex.withLock { captureLocked() }
                finish?.invoke()
            } finally {
                counting = false
                shotBusy.set(false)
                main.post { holdFocus(); ui.countdown = 0; ui.capturing = false; ui.processing = false }
            }
        }
    }

    private fun cancelCountdown() {
        handler.post { if (counting) shotJob?.cancel() }
    }

    private fun clearFocus() {
        afResetJob?.cancel()
        if (ui.focusPoint != null && !ui.pro) ui.ev = 0
        ui.focusPoint = null
        scope.launch { mutex.withLock { afRegion = null } }
    }

    /** Full text report of every camera the phone exposes, for troubleshooting lens detection. */
    fun diagnostics(): String = CameraReport.build(app, ui, rawStatus() + "\nAstro: " + astro.report)

    private fun isLogical(l: Lens): Boolean =
        CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in
            (l.chars.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf())

    private var softSamples = 0

    /**
     * Compares the crop we asked for with the crop the camera really used. If the phone ignores the
     * request (some Samsung firmware does), PureCam zooms the viewfinder and the saved photo itself,
     * so zoom always works.
     */
    private fun checkZoomApplied(r: CaptureRequest, res: TotalCaptureResult) {
        val l = openLens ?: return
        val soft = ignoredZoom(r, res, l)
        // The value this very frame was requested with (results arrive a few frames late)
        val zoomAsked = r.tag as? Float ?: return
        if (abs(soft - softNow) > 0.02f) {
            softSamples++
            if (softSamples >= 2 || soft == 1f) {
                softSamples = 0
                softNow = soft
                softAsked = zoomAsked
                main.post { ui.softZoom = soft }
            }
        } else {
            softSamples = 0
            softAsked = zoomAsked
        }
    }

    /** Zoom the phone ignored for one capture: what was asked for against what the camera reports. */
    private fun ignoredZoom(r: CaptureRequest, res: TotalCaptureResult, l: Lens): Float {
        val active = l.chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return 1f
        val asked = r.get(CaptureRequest.SCALER_CROP_REGION) ?: return 1f
        val got = res.get(CaptureResult.SCALER_CROP_REGION) ?: return 1f
        if (asked.width() <= 0 || got.width() <= 0) return 1f
        var applied = active.width().toFloat() / got.width()
        if (Build.VERSION.SDK_INT >= 30) res.get(CaptureResult.CONTROL_ZOOM_RATIO)?.let { applied *= it }
        val soft = (active.width().toFloat() / asked.width() / applied).coerceAtLeast(1f)
        return if (soft < 1.03f) 1f else soft
    }

    /** Target file for a shot taken by Samsung's camera (the only app allowed to use the telephoto). */
    fun createExternalTarget(video: Boolean): Uri? = runCatching {
        Saver.createEntry(app, "PURE_TELE_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()), video)
    }.getOrElse { toast("Couldn't create the file: ${it.message}"); null }

    fun onExternalCapture(uri: Uri, ok: Boolean, video: Boolean) {
        scope.launch(Dispatchers.IO) {
            if (!ok || Saver.sizeOf(app, uri) == 0L) {
                Saver.discard(app, uri)
                return@launch
            }
            val t = Saver.thumbnail(app, uri)
            main.post { ui.lastUri = uri; ui.lastIsVideo = video; if (t != null) ui.thumb = t }
            toast("Saved to DCIM/PureCam (shot with the 3× telephoto)")
        }
    }

    /** Says something to the user: on the viewfinder, or in a system pop-up while PureCam isn't on screen. */
    fun toast(msg: String) = main.post {
        if (resumed) ui.message = Message(msg, SystemClock.uptimeMillis())
        else Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
    }

    // ------------------------------------------------------------------ open / close

    private fun reopen() {
        val seq = reopenSeq.incrementAndGet()
        scope.launch {
            mutex.withLock {
                // Quick taps queue several reopens; only the newest one matters
                if (seq != reopenSeq.get()) return@withLock
                closeLocked()
                val t = texture
                val l = ui.lens
                if (!resumed || t == null || l == null) return@withLock
                if (ContextCompat.checkSelfPermission(app, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) return@withLock
                try {
                    openLocked(l, t)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    closeLocked()
                    if (isBusy(l, e)) {
                        toast(BUSY)
                        return@withLock
                    }
                    // 1) Same lens through the multi-camera zoom system
                    val alt = l.fallback
                    if (alt != null) {
                        replaceLens(l, alt)
                        try {
                            openLocked(alt, t)
                            toast("Using the ${l.label}× lens through the phone's multi-camera system")
                            return@withLock
                        } catch (e2: Exception) {
                            closeLocked()
                        }
                    }
                    // 2) Give up on this lens and go back to the main one. Phones can list several hidden
                    // IDs that all refuse, so carry on until one opens.
                    val refused = mutableSetOf(l.key)
                    alt?.let { refused += it.key }
                    var reason = e
                    while (true) {
                        ui.blocked = ui.blocked + refused
                        val others = ui.lenses.filter { it.key !in refused }
                        val fb = LensCatalog.main(others, l.front) ?: LensCatalog.main(others, !l.front)
                        if (fb == null) { toast("Couldn't open the camera: ${reason.message}"); return@withLock }
                        zoomNow = fb.ratio
                        main.post { useFallback(fb) }
                        try {
                            openLocked(fb, t)
                            toast("The ${l.label}× lens isn't available to apps on this phone. Switched to ${fb.label}×.")
                            return@withLock
                        } catch (e3: CancellationException) {
                            throw e3
                        } catch (e3: Exception) {
                            closeLocked()
                            if (isBusy(fb, e3)) { toast(BUSY); return@withLock }
                            refused += fb.key
                            reason = e3
                        }
                    }
                }
            }
        }
    }

    /** A hidden ID that "disconnects" on open is refused for good; only a listed camera can be busy. */
    private fun isBusy(l: Lens, e: Exception): Boolean {
        val listed = runCatching { l.openId in cm.cameraIdList }.getOrDefault(true)
        return listed && e is CameraAccessException && e.reason in setOf(
            CameraAccessException.CAMERA_IN_USE, CameraAccessException.MAX_CAMERAS_IN_USE,
            CameraAccessException.CAMERA_DISABLED, CameraAccessException.CAMERA_DISCONNECTED,
        )
    }

    private fun replaceLens(old: Lens, new: Lens) {
        ui.photoLenses = ui.photoLenses.map { if (it.key == old.key) new else it }
        ui.videoLenses = ui.videoLenses.map { if (it.key == old.key) new else it }
        zoomNow = new.ratio
        main.post { useFallback(new) }
    }

    private fun useFallback(l: Lens) {
        stopAnimation()
        zoomModel.setLenses(ui.lenses.map(::spec))
        zoomModel.select(spec(l))
        ui.lens = null
        syncZoom()
        requestPreview()
    }

    @SuppressLint("MissingPermission")
    private suspend fun openLocked(l: Lens, t: SurfaceTexture) {
        val ch = l.chars
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: error("No stream configuration")
        val caps = capsOf(l)
        // RAW is wired up whenever this camera offers it, so it works whichever zoom button opened it
        val rawOffered = caps.raw || ui.lenses.any { it.openId == l.openId && it.physicalId == l.physicalId && capsOf(it).raw }
        val astroMode = ui.mode == Mode.ASTRO
        val rawWanted = (ui.raw || astroMode) && ui.mode != Mode.PORTRAIT && rawOffered
        val video = ui.mode.video
        val outputs = mutableListOf<Surface>()
        // Photo outputs to try, best first. Each entry builds its readers and returns their surfaces.
        val photoPlans = mutableListOf<() -> List<Surface>>()

        val prevSize: Size
        if (video) {
            val recSizes = map.getOutputSizes(MediaRecorder::class.java) ?: emptyArray()
            val uhd = Size(3840, 2160)
            val fhd = Size(1920, 1080)
            videoSize = if (ui.videoRes == 2160 && caps.uhd) uhd else if (recSizes.contains(fhd)) fhd else pick169(recSizes)
            videoFps = if (ui.videoFps == 60 && supports60(l, videoSize)) 60 else 30
            main.post { ui.effRes = videoSize.height; ui.effFps = videoFps }
            prevSize = pickPreview(map.getOutputSizes(SurfaceTexture::class.java), videoSize)
            t.setDefaultBufferSize(prevSize.width, prevSize.height)
            val ps = Surface(t).also { previewSurface = it }
            outputs += ps
            recordHdr = ui.videoProfile == VideoProfile.HDR && caps.hdrVideo && l.key !in hdrRefused
            val rs = MediaCodec.createPersistentInputSurface()
            recorderSurface = rs
            val dummy = File(app.cacheDir, "warmup.mp4")
            createRecorder(rs, null, dummy, audio = false, rotation = 0).apply { prepare(); release() }
            dummy.delete()
            outputs += rs
        } else {
            val jpegSize = pick43(map.getOutputSizes(ImageFormat.JPEG))
            prevSize = pickPreview(map.getOutputSizes(SurfaceTexture::class.java), jpegSize)
            t.setDefaultBufferSize(prevSize.width, prevSize.height)
            val ps = Surface(t).also { previewSurface = it }
            outputs += ps
            val jpeg = {
                ImageReader.newInstance(jpegSize.width, jpegSize.height, ImageFormat.JPEG, if (ui.clean) MAX_BURST + 2 else 2).also { jpegReader = it }.surface
            }
            val raw = {
                val rs = map.getOutputSizes(ImageFormat.RAW_SENSOR).maxBy { it.width.toLong() * it.height }
                ImageReader.newInstance(rs.width, rs.height, ImageFormat.RAW_SENSOR, if (ui.clean || astroMode) MAX_RAW + 2 else 2).also { rawReader = it }.surface
            }
            // Full-size YUV frames are the best input for merging; otherwise JPEG frames are used
            val yuvSize = map.getOutputSizes(ImageFormat.YUV_420_888)?.takeIf { it.isNotEmpty() }?.let { pick43(it) }
            val yuvOk = ui.clean && yuvSize != null &&
                yuvSize.width.toLong() * yuvSize.height >= jpegSize.width.toLong() * jpegSize.height * 0.8
            val yuv = {
                ImageReader.newInstance(yuvSize!!.width, yuvSize.height, ImageFormat.YUV_420_888, MAX_BURST + 2).also { yuvReader = it }.surface
            }
            if (astroMode && rawWanted) photoPlans += { listOf(raw()) }
            if (rawWanted) {
                if (yuvOk) photoPlans += { listOf(yuv(), raw()) }
                photoPlans += { listOf(jpeg(), raw()) }
            }
            if (yuvOk) {
                if (MERGE_RAW && rawOffered && !rawWanted) photoPlans += { listOf(yuv(), raw()) }
                photoPlans += { listOf(yuv()) }
            }
            photoPlans += { listOf(jpeg()) }
        }

        val dev = openDevice(l.openId)
        device = dev
        openLens = l
        openCameraId = l.openId
        openVideo = video

        session = if (video) {
            if (!recordHdr) createSession(dev, outputs, l.physicalId)
            else try {
                // the viewfinder can stay in normal colours only if the camera can mix both
                if (HdrVideo.mixes(ch)) createSession(dev, outputs, l.physicalId, listOf(HdrVideo.STANDARD, HdrVideo.HLG))
                else createSession(dev, outputs, l.physicalId, listOf(HdrVideo.HLG, HdrVideo.HLG))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                hdrRefused += l.key
                toast("10-bit HDR didn't start on this lens. Recording in Standard.")
                main.post { ui.videoProfile = VideoProfile.STANDARD }
                dev.close()
                device = null
                previewSurface?.release(); previewSurface = null
                recorderSurface?.release(); recorderSurface = null
                openLocked(l, t)
                return
            }
        } else {
            openPhotoSession(dev, outputs, photoPlans, l.physicalId).also {
                if (rawWanted && rawReader == null) toast("RAW isn't available on this lens; saving JPEG only.")
            }
        }
        val so = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val aspect = if (so % 180 == 0) prevSize.width.toFloat() / prevSize.height else prevSize.height.toFloat() / prevSize.width
        if (!video) prefs.lastLens = l.key
        firstFrame = true
        main.post { ui.previewAspect = aspect; ui.lens?.let { ui.caps = capsOf(it) }; ui.ready = true }
        startPreviewLocked()
    }

    private suspend fun openPhotoSession(
        dev: CameraDevice, preview: List<Surface>, plans: List<() -> List<Surface>>, physicalId: String?,
    ): CameraCaptureSession {
        var last: Exception? = null
        for (plan in plans) {
            try {
                return createSession(dev, preview + plan(), physicalId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                last = e
                closeReaders()
            }
        }
        throw last ?: IllegalStateException("No photo output")
    }

    private fun closeReaders() {
        jpegReader?.close(); jpegReader = null
        yuvReader?.close(); yuvReader = null
        rawReader?.close(); rawReader = null
    }

    @SuppressLint("MissingPermission") // only reached from reopen(), which checks it
    private suspend fun openDevice(id: String): CameraDevice = suspendCancellableCoroutine { cont ->
        cm.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) {
                if (cont.isActive) cont.resume(d) else d.close()
            }
            override fun onDisconnected(d: CameraDevice) {
                d.close()
                if (cont.isActive) cont.resumeWithException(CameraAccessException(CameraAccessException.CAMERA_DISCONNECTED))
                else lost(d)
            }
            override fun onError(d: CameraDevice, error: Int) {
                d.close()
                if (cont.isActive) cont.resumeWithException(IllegalStateException("Camera error $error"))
                else lost(d)
            }
        }, handler)
    }

    /**
     * Only the camera in use counts: a late callback from one that failed to open (or was already
     * closed) must not close the camera that replaced it.
     */
    private fun lost(d: CameraDevice) {
        scope.launch {
            mutex.withLock {
                if (device !== d) return@withLock
                toast("The camera was interrupted. Reopen the app to continue.")
                closeLocked()
            }
        }
    }

    private suspend fun createSession(dev: CameraDevice, surfaces: List<Surface>, physicalId: String?, profiles: List<Long>? = null): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            val outs = surfaces.mapIndexed { i, s ->
                OutputConfiguration(s).apply {
                    if (physicalId != null) setPhysicalCameraId(physicalId)
                    if (profiles != null && Build.VERSION.SDK_INT >= 33) dynamicRangeProfile = profiles[i]
                }
            }
            val cb = object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) { if (cont.isActive) cont.resume(s) }
                override fun onConfigureFailed(s: CameraCaptureSession) {
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("Session configuration failed"))
                }
            }
            dev.createCaptureSession(SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outs, executor, cb))
        }

    private fun closeLocked() {
        if (recorder != null) stopRecordingLocked()
        runCatching { session?.close() }
        session = null
        runCatching { device?.close() }
        device = null
        closeReaders()
        previewSurface?.release(); previewSurface = null
        recorderSurface?.release(); recorderSurface = null
        openLens = null
        openCameraId = null
        softNow = 1f
        softAsked = 1f
        softSamples = 0
        main.post { ui.ready = false; ui.softZoom = 1f }
    }

    // ------------------------------------------------------------------ requests

    /** The preview settings changed while a photo was holding the camera. */
    @Volatile private var previewStale = false

    private fun requestPreview() {
        previewStale = true
        previewSignal.trySend(Unit)
    }

    private fun startPreviewLocked() {
        val dev = device ?: return
        val s = session ?: return
        val ps = previewSurface ?: return
        try {
            val b = dev.createCaptureRequest(if (openVideo) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            if (recorder != null) recorderSurface?.let { b.addTarget(it) }
            previewStale = false
            applyCommon(b, still = false)
            s.setRepeatingRequest(b.build(), previewCallback, handler)
        } catch (_: Exception) {
            // session is closing; a new one will start its own preview
        }
    }

    private fun triggerAfLocked() {
        val dev = device ?: return
        val s = session ?: return
        val ps = previewSurface ?: return
        try {
            val b = dev.createCaptureRequest(if (openVideo) CameraDevice.TEMPLATE_RECORD else CameraDevice.TEMPLATE_PREVIEW)
            b.addTarget(ps)
            if (recorder != null) recorderSurface?.let { b.addTarget(it) }
            applyCommon(b, still = false)
            b.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
            s.capture(b.build(), previewCallback, handler)
        } catch (_: Exception) {
        }
    }

    private val previewCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
            if (firstFrame) {
                firstFrame = false
                main.post { ui.streamSeq++ }
            }
            checkZoomApplied(r, res)
            res.get(CaptureResult.SENSOR_SENSITIVITY)?.let { lastIso = it }
            r.get(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION)?.let { lastPreviewEv = it }
            res.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { lastExposure = it }
            res.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST)?.let { lastBoost = it }
            res.get(CaptureResult.CONTROL_AE_STATE)?.let { lastAeState = it }
            val now = SystemClock.uptimeMillis()
            if (now - lastUiUpdate > 250) {
                lastUiUpdate = now
                val i = lastIso
                val e = lastExposure
                val dim = ShotPlan.dim(Exposure(i, e), ui.dim)
                if (dim != ui.dim) main.post { ui.dim = dim }
                val active = res.get(CaptureResult.LOGICAL_MULTI_CAMERA_ACTIVE_PHYSICAL_ID)
                val focal = res.get(CaptureResult.LENS_FOCAL_LENGTH) ?: 0f
                // ISO and shutter speed change all the time and are only shown in Pro
                val exposureShown = ui.mode == Mode.PRO && (i != ui.liveIso || e != ui.liveExposure)
                if (exposureShown || active != ui.activeSensor || focal != ui.liveFocal) {
                    main.post {
                        if (ui.mode == Mode.PRO) { ui.liveIso = i; ui.liveExposure = e }
                        ui.activeSensor = active
                        ui.liveFocal = focal
                    }
                }
            }
            if (afRegion != null && !ui.focusLocked) {
                val st = res.get(CaptureResult.CONTROL_AF_STATE)
                if (st == CameraMetadata.CONTROL_AF_STATE_FOCUSED_LOCKED || st == CameraMetadata.CONTROL_AF_STATE_NOT_FOCUSED_LOCKED) {
                    main.post { ui.focusLocked = true }
                }
            }
        }
    }

    private fun pick(avail: IntArray?, vararg order: Int): Int? =
        if (avail == null) null else order.firstOrNull { it in avail }

    private fun manualExposureActive(caps: LensCaps) = ui.mode == Mode.PRO && caps.manualSensor && (ui.iso != null || ui.exposure != null)

    /** Settings shared by preview, recording and still capture, including the processing pipeline. */
    private fun applyCommon(b: CaptureRequest.Builder, still: Boolean) {
        val l = openLens ?: return
        val ch = l.chars
        val caps = capsOf(l)
        val video = openVideo
        b.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)

        // ---- Focus
        val afModes = ch.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES) ?: intArrayOf()
        val manualFocus = if (ui.mode == Mode.PRO) ui.focus else if (ui.mode == Mode.ASTRO) astro.focus else null
        val region = afRegion
        when {
            manualFocus != null && caps.minFocus > 0f -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
                b.set(CaptureRequest.LENS_FOCUS_DISTANCE, manualFocus)
            }
            region != null && CameraMetadata.CONTROL_AF_MODE_AUTO in afModes -> {
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                if ((ch.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AF) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AF_REGIONS, arrayOf(region))
            }
            video && CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO in afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE in afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            CameraMetadata.CONTROL_AF_MODE_OFF in afModes ->
                b.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
        }

        // ---- Exposure, frame rate, flash
        if (video) {
            b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            b.set(CaptureRequest.FLASH_MODE, if (ui.torch && caps.flash) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
            b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ui.ev.coerceIn(caps.evRange))
            fpsRange(ch, videoFps)?.let { b.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, it) }
            if (region != null && (ch.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
        } else {
            val flash = if (caps.flash && ui.mode != Mode.NIGHT && ui.mode != Mode.ASTRO) ui.flash else Flash.OFF
            if (manualExposureActive(caps)) {
                val exp = (ui.exposure ?: lastExposure).coerceIn(caps.expRange)
                b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.set(CaptureRequest.SENSOR_SENSITIVITY, (ui.iso ?: lastIso).coerceIn(caps.isoRange))
                b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exp)
                b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(exp, 33_333_333L))
                b.set(
                    CaptureRequest.FLASH_MODE,
                    when {
                        flash == Flash.TORCH -> CameraMetadata.FLASH_MODE_TORCH
                        still && flash == Flash.ON -> CameraMetadata.FLASH_MODE_SINGLE
                        else -> CameraMetadata.FLASH_MODE_OFF
                    },
                )
            } else {
                b.set(
                    CaptureRequest.CONTROL_AE_MODE,
                    when (flash) {
                        Flash.AUTO -> CameraMetadata.CONTROL_AE_MODE_ON_AUTO_FLASH
                        Flash.ON -> CameraMetadata.CONTROL_AE_MODE_ON_ALWAYS_FLASH
                        else -> CameraMetadata.CONTROL_AE_MODE_ON
                    },
                )
                b.set(CaptureRequest.FLASH_MODE, if (flash == Flash.TORCH) CameraMetadata.FLASH_MODE_TORCH else CameraMetadata.FLASH_MODE_OFF)
                b.set(CaptureRequest.CONTROL_AE_EXPOSURE_COMPENSATION, ui.ev.coerceIn(caps.evRange))
                if (region != null && (ch.get(CameraCharacteristics.CONTROL_MAX_REGIONS_AE) ?: 0) > 0) {
                    b.set(CaptureRequest.CONTROL_AE_REGIONS, arrayOf(region))
                }
            }
        }

        // ---- White balance
        val awb = if (ui.mode == Mode.PRO) ui.awb else CameraMetadata.CONTROL_AWB_MODE_AUTO
        b.set(CaptureRequest.CONTROL_AWB_MODE, if (awb in caps.awbModes) awb else CameraMetadata.CONTROL_AWB_MODE_AUTO)

        // ---- Zoom
        val zr = l.zoomRatio
        val total = requestValue(l)
        b.setTag(total)
        if (still) lastStillZoom = total else if (total != lastPreviewZoom) {
            lastPreviewZoom = total
            Log.d("PureCamZoom", "camera ${l.openId}: request $total for ${zoomNow}x")
        }
        if (zr != null && isLogical(l) && Build.VERSION.SDK_INT >= 30) {
            // A real multi-camera: the phone switches modules itself
            b.set(CaptureRequest.CONTROL_ZOOM_RATIO, total.coerceIn(caps.minZoom, caps.maxZoom))
        } else if (l.physicalId == null) {
            // Sensor crop: supported by every Android camera (Samsung ignores CONTROL_ZOOM_RATIO here)
            if (Build.VERSION.SDK_INT >= 30 && l.chars.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) != null) {
                b.set(CaptureRequest.CONTROL_ZOOM_RATIO, 1f)
            }
            b.set(CaptureRequest.SCALER_CROP_REGION, cropRect(l, total.coerceIn(1f, max(caps.maxZoom, 1f))))
        }

        // ---- Stabilisation: optical is mechanical and always on; electronic only for processed video
        val ois = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)
        pick(ois, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON)?.let { b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, it) }
        val eisModes = ch.get(CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES)
        val wantEis = video && ui.stabilization && ui.videoProfile != VideoProfile.NATURAL
        b.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (wantEis) pick(eisModes, CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_ON) ?: CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            else CameraMetadata.CONTROL_VIDEO_STABILIZATION_MODE_OFF,
        )

        // ---- Processing pipeline
        val natural = if (video) ui.videoProfile == VideoProfile.NATURAL else ui.look.natural
        val log = video && ui.videoProfile == VideoProfile.LOG && caps.log
        val nrModes = ch.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)
        val edgeModes = ch.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        when {
            natural -> {
                // With merging on, the viewfinder is cleaned a little too; photos are cleaned by the merge
                if (!video && !still && ui.clean) pick(nrModes, CameraMetadata.NOISE_REDUCTION_MODE_FAST)?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
                else pick(nrModes, CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                    ?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
                pick(edgeModes, CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)?.let { b.set(CaptureRequest.EDGE_MODE, it) }
                pick(
                    ch.get(CameraCharacteristics.COLOR_CORRECTION_AVAILABLE_ABERRATION_MODES),
                    CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_OFF, CameraMetadata.COLOR_CORRECTION_ABERRATION_MODE_FAST,
                )?.let { b.set(CaptureRequest.COLOR_CORRECTION_ABERRATION_MODE, it) }
                // A plain, global sRGB curve instead of the phone's punchy tone curve
                val tm = ch.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: intArrayOf()
                if (CameraMetadata.TONEMAP_MODE_PRESET_CURVE in tm) {
                    b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_PRESET_CURVE)
                    b.set(CaptureRequest.TONEMAP_PRESET_CURVE, CameraMetadata.TONEMAP_PRESET_CURVE_SRGB)
                } else if (CameraMetadata.TONEMAP_MODE_GAMMA_VALUE in tm) {
                    b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_GAMMA_VALUE)
                    b.set(CaptureRequest.TONEMAP_GAMMA, 2.2f)
                }
            }
            log -> {
                pick(nrModes, CameraMetadata.NOISE_REDUCTION_MODE_FAST, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL)
                    ?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
                pick(edgeModes, CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)?.let { b.set(CaptureRequest.EDGE_MODE, it) }
                val pts = PureLog.curve(ch.get(CameraCharacteristics.TONEMAP_MAX_CURVE_POINTS) ?: 32)
                b.set(CaptureRequest.TONEMAP_MODE, CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE)
                b.set(CaptureRequest.TONEMAP_CURVE, TonemapCurve(pts, pts.copyOf(), pts.copyOf()))
            }
            video -> {
                // Standard: clean, sharp, YouTube-ready Rec.709
                pick(nrModes, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY, CameraMetadata.NOISE_REDUCTION_MODE_FAST)
                    ?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
                pick(edgeModes, CameraMetadata.EDGE_MODE_FAST)?.let { b.set(CaptureRequest.EDGE_MODE, it) }
            }
            still -> {
                pick(nrModes, CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY)?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
                pick(edgeModes, CameraMetadata.EDGE_MODE_HIGH_QUALITY)?.let { b.set(CaptureRequest.EDGE_MODE, it) }
            }
        }
        val dc = ch.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES)
        val dcMode = if (natural && !ui.uwCorrection) {
            pick(dc, CameraMetadata.DISTORTION_CORRECTION_MODE_OFF)
        } else {
            pick(dc, if (still) CameraMetadata.DISTORTION_CORRECTION_MODE_HIGH_QUALITY else CameraMetadata.DISTORTION_CORRECTION_MODE_FAST, CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)
        }
        if (dcMode != null) b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, dcMode)

        if (still) {
            b.set(CaptureRequest.JPEG_QUALITY, 100.toByte())
            b.set(CaptureRequest.JPEG_ORIENTATION, sensorRotation(l))
        }
    }

    /** The zoom value to ask of the camera opened as [open]. */
    private fun requestValue(open: Lens) =
        ZoomModel.request(ZoomLens(open.key, open.openId, open.front, open.ratio, open.zoomRatio), zoomNow)

    private fun fpsRange(ch: CameraCharacteristics, fps: Int): Range<Int>? {
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return null
        return ranges.firstOrNull { it.lower == fps && it.upper == fps }
            ?: ranges.filter { it.upper == fps }.maxByOrNull { it.lower }
            ?: ranges.filter { it.upper >= fps }.minByOrNull { it.upper }
    }

    private fun supports60(l: Lens, size: Size): Boolean {
        val ch = l.chars
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: return false
        val minDur = runCatching { map.getOutputMinFrameDuration(MediaRecorder::class.java, size) }.getOrDefault(Long.MAX_VALUE)
        val ranges = ch.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES) ?: return false
        return minDur in 1..16_700_000L && ranges.any { it.upper >= 60 }
    }

    // ------------------------------------------------------------------ photo capture

    /**
     * Takes the picture while holding the camera and returns the rest of the work (effects, merge,
     * saving), which the caller runs after letting the camera go. Null when nothing was captured.
     */
    private suspend fun captureLocked(): (suspend () -> Unit)? {
        val dev = device ?: return null
        val s = session ?: return null
        val l = openLens ?: return null
        val selected = ui.lens ?: l
        val caps = capsOf(l)
        // The DNG is only saved when the selected zoom button offers RAW
        val rr = rawReader.takeIf { ui.raw && ui.mode != Mode.PORTRAIT && capsOf(selected).raw }
        // Auto flash only counts as a flash shot when the scene is dark enough to fire it
        val flashFires = caps.flash && ui.mode != Mode.NIGHT && (ui.flash == Flash.ON ||
            (ui.flash == Flash.AUTO && !manualExposureActive(caps) && lastAeState == CameraMetadata.CONTROL_AE_STATE_FLASH_REQUIRED))
        if (yuvReader != null || ui.clean) return burstLocked(dev, s, l, rr, caps, flashFires)

        val jr = jpegReader ?: return null
        main.post { ui.capturing = true }
        val usesFlash = caps.flash && !manualExposureActive(caps) && (ui.flash == Flash.AUTO || ui.flash == Flash.ON)
        var jpegImg: Image? = null
        var rawImg: Image? = null
        try {
            if (usesFlash) precaptureLocked(dev, s)

            jr.acquireLatestImage()?.close()
            rr?.acquireLatestImage()?.close()
            val jpegD = CompletableDeferred<Image>()
            val rawD = CompletableDeferred<Image>()
            jr.setOnImageAvailableListener({ r -> r.acquireNextImage()?.let { if (!jpegD.complete(it)) it.close() } }, handler)
            rr?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.let { if (!rawD.complete(it)) it.close() } }, handler)
            val resultD = CompletableDeferred<TotalCaptureResult>()

            val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
            b.addTarget(jr.surface)
            rr?.let { b.addTarget(it.surface) }
            applyCommon(b, still = true)
            val request = b.build()
            val playSound = ui.sound
            s.capture(request, object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    if (playSound) sound.play(MediaActionSound.SHUTTER_CLICK)
                    main.post { ui.shutterBlink++ }
                }
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    resultD.complete(result)
                }
                override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) {
                    resultD.completeExceptionally(IllegalStateException("Capture failed (${failure.reason})"))
                }
            }, handler)

            val result = withTimeout(10_000) { resultD.await() }
            jpegImg = withTimeout(10_000) { jpegD.await() }
            if (rr != null) rawImg = withTimeoutOrNull(10_000) { rawD.await() }

            val buf = jpegImg.planes[0].buffer
            val captured = ByteArray(buf.remaining()).also { buf.get(it) }
            jpegImg.close(); jpegImg = null

            // Looks and Portrait blur are applied off the camera thread
            val portrait = ui.mode == Mode.PORTRAIT
            val aperture = ui.aperture
            val look = ui.look
            val soft = if (softMatches(l)) softNow else ignoredZoom(request, result, l)
            val name = "PURE_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            // The RAW image belongs to the camera's reader, so it is written before the camera is released
            rawImg?.let { saveRaw(name, l, result, it, sensorRotation(l)) }

            return finish@{
                try {
                    var bytes = captured
                    if (portrait || look.matrix() != null || soft > 1.01f) {
                        main.post { ui.processing = true }
                        try {
                            val res = withContext(Dispatchers.Default) {
                                PhotoProcessor.process(app, bytes, look, if (portrait) aperture else null, soft)
                            }
                            bytes = res.jpeg
                            if (!res.personFound) toast("No person found, so the photo was saved without background blur")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            toast("Couldn't apply the effect; saved the plain photo")
                        }
                    }
                    publishPhoto(name, bytes)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: OutOfMemoryError) {
                    toast("Not enough memory to process the photo. Close other apps and try again.")
                } catch (e: Exception) {
                    notSaved(e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notSaved(e)
            return null
        } finally {
            jpegImg?.close()
            rawImg?.close()
            runCatching { jr.setOnImageAvailableListener(null, null) }
            runCatching { rr?.setOnImageAvailableListener(null, null) }
            if (usesFlash) startPreviewLocked()
        }
    }

    // ------------------------------------------------------------------ astrophotography

    @Volatile private var astroStop = false

    /** The main lens gathers the most light; it has to offer RAW. */
    private fun astroLens(): Lens? {
        val able = ui.photoLenses.filter { it.key !in ui.blocked && capsOf(it).let { c -> c.raw && c.manualSensor } }
        return able.filter { !it.front }.minByOrNull { abs(it.ratio - 1f) } ?: able.firstOrNull()
    }

    fun setAstroFocus(v: Float) { astro.plan(focus = v); requestPreview() }

    fun stopAstro() {
        if (!astro.running || astroStop) return
        astroStop = true
        main.post { astro.stopping = true }
        // a long exposure would otherwise hold the camera for up to half a minute
        handler.post { runCatching { session?.abortCaptures() } }
    }

    /** Takes the planned frames, or one trial frame that is only shown. */
    fun startAstro(test: Boolean = false) {
        if (!ui.ready || ui.mode != Mode.ASTRO || !shotBusy.compareAndSet(false, true)) return
        astroStop = false
        astro.running = true; astro.stopping = false; astro.testing = test
        astro.taken = 0; astro.stacked = 0; astro.skipped = 0; astro.stars = 0; astro.starWidth = 0f; astro.realSeconds = 0f
        astro.note = if (test) "Taking a test frame" else "Letting the phone settle"
        astro.picture = null; astro.closeUp = null
        astro.startedAt = SystemClock.elapsedRealtime()
        shotJob = scope.launch {
            try {
                // the tap on the button still shakes the tripod
                if (!test) for (i in 0 until 20) if (!astroStop) delay(100)
                astroRun(test)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.e("PureCam", "Astro run failed", e)
                toast(if (e is OutOfMemoryError) "Not enough memory to stack. The RAW files are saved." else "The run stopped: ${e.message}")
            } finally {
                shotBusy.set(false)
                main.post { astro.running = false; astro.stopping = false; ui.shotProgress = 0f }
            }
        }
    }

    private class SkyShot(val image: Image, val result: TotalCaptureResult, val index: Int)

    private suspend fun astroRun(test: Boolean) = coroutineScope {
        val kind = if (test) FrameKind.LIGHT else astro.kind
        val total = if (test) 1 else astro.frames
        val keep = !test && (astro.keepRaw || kind == FrameKind.BIAS || kind == FrameKind.FLAT)
        val asked = (astro.seconds * 1e9).toLong()
        val now = System.currentTimeMillis()
        val target = astro.target
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(now))
        val folder = "/Astro/" + stamp + (target?.let { "_" + it.id.replace(" ", "") } ?: "")
        val room = Semaphore(ASTRO_IMAGES)
        val shots = Channel<SkyShot>(Channel.UNLIMITED)
        val rotation: Int
        val worker: Deferred<AstroWork>

        mutex.withLock {
            val l = openLens ?: error("the camera was closed")
            val dev = device ?: error("the camera was closed")
            val s = session ?: error("the camera was closed")
            val reader = rawReader ?: error("this lens gives no RAW frames")
            val caps = capsOf(l)
            rotation = sensorRotation(l)
            run {
                // RAW files to keep, or else just the batch that waits to be stacked
                val need = (if (keep) total else min(total, ASTRO_BATCH)) * reader.width.toLong() * reader.height * 2
                val free = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
                if (free < need + 500_000_000L) error("This run needs ${need / 1_000_000_000 + 1} GB, but only ${free / 1_000_000_000} GB are free")
            }
            val iso = (if (kind == FrameKind.FLAT) lastIso else astro.iso).coerceIn(caps.isoRange)
            val exposure = when (kind) {
                FrameKind.BIAS -> caps.expRange.first
                FrameKind.FLAT -> lastExposure
                // asked for even if it is beyond what the phone admits to: Samsung phones take longer exposures than they tell apps
                else -> asked
            }
            val work = AstroWork(l, reader.width, reader.height, kind, test, exposure, iso, rotation)
            work.clear()
            worker = async(Dispatchers.Default) {
                for (shot in shots) {
                    try {
                        // the file first: whatever happens to the stack, the frame is safe
                        if (keep) saveSkyFrame(shot, l, folder + "/" + kind.folder, rotation)
                        try { work.take(shot.image, shot.result, shot.index) } catch (e: OutOfMemoryError) { work.giveUp() }
                    } finally {
                        shot.image.close()
                        room.release()
                    }
                }
                work
            }
            val incoming = Channel<Image>(Channel.UNLIMITED)
            while (true) (reader.acquireNextImage() ?: break).close()
            reader.setOnImageAvailableListener({ r -> runCatching { r.acquireNextImage() }.getOrNull()?.let { incoming.trySend(it) } }, handler)
            runCatching { s.stopRepeating() }
            var failures = 0
            try {
                for (i in 0 until total) {
                    room.acquire()
                    if (astroStop || !resumed) { room.release(); break }
                    val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                    b.addTarget(reader.surface)
                    applyCommon(b, still = true)
                    b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                    b.set(CaptureRequest.FLASH_MODE, CameraMetadata.FLASH_MODE_OFF)
                    b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, exposure)
                    b.set(CaptureRequest.SENSOR_FRAME_DURATION, exposure)
                    b.set(CaptureRequest.SENSOR_SENSITIVITY, iso)
                    // on a tripod the stabiliser only wanders
                    if (CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF in (l.chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION) ?: intArrayOf()))
                        b.set(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                    val done = CompletableDeferred<TotalCaptureResult?>()
                    val began = SystemClock.elapsedRealtime()
                    s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                        override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) { done.complete(result) }
                        override fun onCaptureFailed(session: CameraCaptureSession, request: CaptureRequest, failure: CaptureFailure) { done.complete(null) }
                        override fun onCaptureSequenceAborted(session: CameraCaptureSession, sequenceId: Int) { done.complete(null) }
                    }, handler)
                    val limit = exposure / 1_000_000 * 2 + 15_000
                    val result = withTimeoutOrNull(limit) { done.await() }
                    val image = if (result != null) withTimeoutOrNull(10_000) { incoming.receive() } else null
                    if (result == null || image == null) {
                        room.release()
                        if (astroStop || !resumed) break
                        if (++failures >= 3) { toast("The camera stopped delivering frames. What was taken is kept."); break }
                        continue
                    }
                    failures = 0
                    if (i == 0 && (kind == FrameKind.LIGHT || kind == FrameKind.DARK)) {
                        // some phones report what was asked for and not what they did; the clock doesn't
                        val took = (SystemClock.elapsedRealtime() - began) * 1_000_000L
                        val real = min(result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: exposure, took)
                        work.exposure = real
                        main.post { astro.realSeconds = real / 1e9f }
                        if (real < exposure * 0.6) toast("This phone gave PureCam only ${formatSeconds(real / 1e9f)} per frame instead of ${formatSeconds(exposure / 1e9f)}. More frames make up for part of it.")
                    }
                    shots.send(SkyShot(image, result, i))
                    main.post { astro.taken = i + 1; ui.shotProgress = (i + 1f) / total }
                }
            } finally {
                shots.close()
                reader.setOnImageAvailableListener(null, null)
                while (true) (incoming.tryReceive().getOrNull() ?: break).close()
                startPreviewLocked()
            }
        }
        val work = worker.await()
        main.post { astro.note = "Finishing" }
        val outcome = withContext(Dispatchers.Default) { try { work.finish() } finally { work.clear() } }
        outcome.bitmap?.let { b ->
            val jpeg = withContext(Dispatchers.Default) {
                val m = Matrix().apply { postRotate(rotation.toFloat()) }
                val turned = if (rotation == 0) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true).also { b.recycle() }
                ByteArrayOutputStream().also { turned.compress(Bitmap.CompressFormat.JPEG, 97, it); turned.recycle() }.toByteArray()
            }
            val name = "ASTRO_$stamp" + (target?.let { "_" + it.id.replace(" ", "") } ?: "")
            val uri = withContext(Dispatchers.IO) { Saver.saveJpeg(app, name, jpeg, folder) }
            val thumb = withContext(Dispatchers.IO) { Saver.thumbnail(app, uri) }
            main.post { ui.lastUri = uri; ui.lastIsVideo = false; if (thumb != null) ui.thumb = thumb }
        }
        main.post { astro.note = outcome.text; astro.report = outcome.report }
        Log.i("PureCam", "Astro: ${outcome.report}")
        if (!test) toast(outcome.text)
    }

    private fun saveSkyFrame(shot: SkyShot, l: Lens, folder: String, rotation: Int) {
        Saver.saveDng(app, String.format(Locale.US, "%s_%04d", folder.substringAfterLast('/'), shot.index + 1), folder) { out ->
            DngCreator(l.chars, shot.result).use { dng ->
                dng.setOrientation(exifOrientation(rotation))
                dng.writeImage(out, shot.image)
            }
        }
    }

    private class Outcome(val bitmap: Bitmap?, val text: String, val report: String)

    /** Does the counting, aligning and stacking of one run, [ASTRO_BATCH] frames at a time. */
    private inner class AstroWork(
        private val l: Lens, private val w: Int, private val h: Int, private val kind: FrameKind, private val test: Boolean,
        @Volatile var exposure: Long, private val iso: Int, private val rotation: Int,
    ) {
        private var colour = RawSource.colours(l.chars)
        private var dark: Dark? = null
        private var darkSum: IntArray? = null
        private var darkCount = 0
        private var run: Run? = null
        private var seen = 0
        private val waiting = ArrayList<Int>()
        private var black = FloatArray(4)
        private var white = 1023f
        private var slowest = 0L
        private val step = if (Runtime.getRuntime().maxMemory() >= 440_000_000L && w.toLong() * h <= 13_000_000L) 1 else 2

        private fun darkFile() = File(app.filesDir, "dark_${w}x${h}_${exposure / 100_000_000}_$iso.bin")

        private fun samples(img: Image): ShortArray {
            val out = ShortArray(w * h)
            val rows = RawSource.rows(img)
            val line = ShortArray(w)
            for (j in 0 until h) { rows.read(j, line); System.arraycopy(line, 0, out, j * w, w) }
            return out
        }

        fun take(img: Image, res: TotalCaptureResult, index: Int) {
            val colour = colour ?: return
            if (kind == FrameKind.BIAS || kind == FrameKind.FLAT) return
            val raw = samples(img)
            if (kind == FrameKind.DARK) {
                val sum = darkSum ?: IntArray(w * h).also { darkSum = it }
                Rows.run(h) { from, to -> for (p in from * w until to * w) sum[p] += raw[p].toInt() and 0xffff }
                darkCount++
                main.post { astro.stacked = darkCount }
                return
            }
            if (seen++ == 0 && !test) dark = readDark()
            black = RawSource.black(l.chars, res)
            white = RawSource.white(l.chars, res)
            if (test) { stackBatch(intArrayOf(index), colour, FrameRows { _, y0, rows, out -> System.arraycopy(raw, y0 * w, out, 0, rows * w) }); return }
            // frames wait in the cache until there are enough to tell the sensor's own marks from the stars
            store(waiting.size, raw)
            waiting += index
            if (waiting.size == ASTRO_BATCH) stackWaiting()
            else {
                val n = waiting.size
                val text = when {
                    run == null -> "The first picture appears after $ASTRO_BATCH frames"
                    run?.stack == null -> "No stars yet: check the focus, the lens cap and the clouds"
                    else -> "$n of $ASTRO_BATCH frames for the next step"
                }
                main.post { astro.note = text }
            }
        }

        private fun slot(k: Int) = File(app.cacheDir, "astro_$k.raw")

        /** Nothing may stay behind in the cache, however a run ends. */
        fun clear() { for (k in 0 until ASTRO_BATCH) slot(k).delete() }

        private fun store(k: Int, raw: ShortArray) {
            FileOutputStream(slot(k)).channel.use { c ->
                val b = ByteBuffer.allocateDirect(w * 256 * 2).order(ByteOrder.nativeOrder())
                var y = 0
                while (y < h) {
                    val n = min(256, h - y) * w
                    b.clear()
                    b.asShortBuffer().put(raw, y * w, n)
                    b.limit(n * 2)
                    while (b.hasRemaining()) c.write(b)
                    y += 256
                }
            }
        }

        private fun stackWaiting() {
            val colour = colour ?: return
            if (waiting.isEmpty()) return
            val index = waiting.toIntArray()
            waiting.clear()
            main.post { astro.note = "Stacking ${index.size} frames" }
            val files = index.indices.map { FileInputStream(slot(it)).channel }
            try {
                stackBatch(index, colour, FrameRows { k, y0, rows, out ->
                    val b = ByteBuffer.allocate(rows * w * 2).order(ByteOrder.nativeOrder())
                    var at = y0 * w * 2L
                    while (b.hasRemaining()) { val n = files[k].read(b, at); if (n < 0) error("a stored frame is incomplete"); at += n }
                    b.flip()
                    b.asShortBuffer().get(out, 0, rows * w)
                })
            } finally {
                files.forEach { it.close() }
                index.indices.forEach { slot(it).delete() }
            }
        }

        private fun stackBatch(index: IntArray, colour: IntArray, from: FrameRows) {
            val t0 = SystemClock.elapsedRealtime()
            val r = run ?: Run(w, h, step, colour).also { run = it }
            r.batch(index, from, black, white, dark, index.size * exposure / 1e9f, always = test)
            slowest = max(slowest, (SystemClock.elapsedRealtime() - t0) / index.size)
            val s = r.stack
            val f = r.best
            val picture = if (s != null && f != null) draw(s, f, max(1, s.outW / 1000)) else null
            val near = if (test && s != null && f != null) closeUp(s, f) else null
            main.post {
                astro.skipped = r.skipped
                astro.stars = f?.stars?.size ?: 0
                astro.starWidth = f?.width ?: 0f
                astro.stacked = s?.frames ?: 0
                if (picture != null) astro.picture = picture
                if (near != null) astro.closeUp = near
                astro.note = if (s == null) "No stars yet: check the focus, the lens cap and the clouds" else ""
            }
        }

        /** Too little memory to stack: the RAW files go on being saved. */
        fun giveUp() {
            run = null; darkSum = null; dark = null
            colour = null
            waiting.clear()
            main.post { astro.note = "Not enough memory to stack here. Saving RAW files only." }
        }

        private fun bitmap(d: Stack.Developed): Bitmap {
            val b = Bitmap.createBitmap(d.w, d.h, Bitmap.Config.ARGB_8888)
            d.draw { y0, rows, px -> synchronized(b) { b.setPixels(px, 0, d.w, 0, y0, d.w, rows) } }
            return b
        }

        /** Upright for the screen, which stays in portrait. */
        private fun draw(s: Stack, f: StarField, every: Int): Bitmap {
            val b = bitmap(s.develop(f.stars, every))
            val turn = l.chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            return Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(turn.toFloat()) }, false)
        }

        private fun closeUp(s: Stack, f: StarField): Bitmap? {
            val star = f.stars.firstOrNull { abs(it.x - w / 2) < w * 0.35f && abs(it.y - h / 2) < h * 0.35f } ?: return null
            val d = s.develop(f.stars, 1)
            val b = bitmap(d)
            val r = 24
            val x = ((star.x + 0.5f) / s.step).toInt().coerceIn(r, b.width - r)
            val y = ((star.y + 0.5f) / s.step).toInt().coerceIn(r, b.height - r)
            return Bitmap.createBitmap(b, x - r, y - r, 2 * r, 2 * r).copy(Bitmap.Config.ARGB_8888, false).also { b.recycle() }
        }

        private fun readDark(): Dark? = runCatching {
            val f = darkFile()
            if (!f.exists()) return null
            val bytes = ByteBuffer.wrap(f.readBytes())
            val scale = bytes.getInt()
            Dark(w, h, scale, ShortArray(w * h).also { bytes.asShortBuffer().get(it) })
        }.getOrNull()

        private fun writeDark(): Boolean = runCatching {
            val sum = darkSum ?: return false
            val white = l.chars.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023
            val scale = (65_000 / white).coerceIn(1, 8)
            val out = ByteBuffer.allocate(4 + w * h * 2)
            out.putInt(scale)
            out.asShortBuffer().put(ShortArray(w * h) { ((sum[it].toLong() * scale + darkCount / 2) / darkCount).toInt().toShort() })
            darkFile().writeBytes(out.array())
            true
        }.getOrDefault(false)

        fun finish(): Outcome {
            try { stackWaiting() } catch (e: OutOfMemoryError) { giveUp() }
            val r = run
            val cloudy = r?.cloudy ?: 0
            val shaken = r?.shaken ?: 0
            val lost = r?.lost ?: 0
            val left = listOfNotNull(
                "$cloudy cloudy".takeIf { cloudy > 0 }, "$shaken blurred".takeIf { shaken > 0 }, "$lost without matching stars".takeIf { lost > 0 },
            ).joinToString(", ")
            val base = "${kind.label}, asked ${formatSeconds(astro.seconds)}, got ${formatSeconds(exposure / 1e9f)}, ISO $iso, ${astro.taken} frames taken"
            if (kind == FrameKind.DARK) {
                if (darkCount == 0) return Outcome(null, "No darks taken", base)
                val ok = writeDark()
                return Outcome(null, if (ok) "$darkCount darks saved. They are used for every run at ${formatSeconds(exposure / 1e9f)} and ISO $iso." else "The darks could not be saved", "$base, dark frame saved: $ok")
            }
            if (kind != FrameKind.LIGHT) return Outcome(null, "${astro.taken} ${kind.label.lowercase()} saved", base)
            val s = r?.stack ?: return Outcome(null, if (astro.taken == 0) "Nothing taken" else "No stars found, so nothing was stacked", "$base, no stars")
            val details = String.format(
                Locale.US, "%s, %d stacked at 1/%d size, %s left out, %d stars, star width %.1f px, darks %s, %.3f%% of light rejected, frame %d is the reference, %d warm pixels corrected, %d ms per frame",
                base, s.frames, s.step, left.ifEmpty { "none" }, r.best!!.stars.size, r.best!!.width, if (dark != null) "used" else "none", s.rejected * 100, r.reference + 1, r.warmPixels, slowest,
            )
            if (test) {
                val f = r.best!!
                return Outcome(null, if (f.stars.isEmpty()) "No stars found. Check the focus and that the lens is free." else String.format(Locale.US, "%d stars, %.1f pixels wide. Smaller is sharper.", f.stars.size, f.width), details)
            }
            return Outcome(bitmap(s.develop(r.best!!.stars)), "${s.frames} frames stacked, ${formatSpan(s.frames * exposure / 1e9f)} of light" + if (left.isEmpty()) "" else ". Left out: $left", details)
        }
    }

    private fun notSaved(e: Exception) {
        Log.e("PureCam", "Photo not saved", e)
        toast("Photo not saved: ${e.message}")
    }

    private fun softMatches(l: Lens) = abs(softAsked - requestValue(l)) <= 0.02f * requestValue(l)

    private suspend fun publishPhoto(name: String, jpeg: ByteArray) {
        val uri = withContext(Dispatchers.IO) { Saver.saveJpeg(app, name, jpeg) }
        val thumb = withContext(Dispatchers.IO) { Saver.thumbnail(app, uri) }
        main.post { ui.lastUri = uri; ui.lastIsVideo = false; if (thumb != null) ui.thumb = thumb }
    }

    private suspend fun saveRaw(name: String, l: Lens, result: TotalCaptureResult, raw: Image, rotation: Int) {
        try {
            withContext(Dispatchers.IO) {
                Saver.saveDng(app, name) { out ->
                    val dng = DngCreator(l.chars, result)
                    try {
                        dng.setOrientation(exifOrientation(rotation))
                        dng.writeImage(out, raw)
                    } finally {
                        dng.close()
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            toast("RAW file not saved: ${e.message}")
        }
    }

    /** The results of a shot's frames, found by the time stamp they share with their image. */
    private class Results {
        private val map = ConcurrentHashMap<Long, CompletableDeferred<TotalCaptureResult>>()
        private fun slot(t: Long) = map.getOrPut(t) { CompletableDeferred() }
        fun put(r: TotalCaptureResult) { r.get(CaptureResult.SENSOR_TIMESTAMP)?.let { slot(it).complete(r) } }
        suspend fun of(img: Image): TotalCaptureResult? = withTimeoutOrNull(1_500) { slot(img.timestamp).await() }
    }

    /**
     * RAW frames can be merged when the photo is meant to look natural and shows exactly what the sensor sees:
     * no digital zoom, and no lens correction that only the phone can do.
     */
    private fun rawMergePossible(l: Lens, caps: LensCaps, look: Look): Boolean {
        val rr = rawReader ?: return false
        val yr = yuvReader ?: return false
        return MERGE_RAW && look.natural && caps.raw && (rawMisses[l.key] ?: 0) < RAW_TRIES && abs(requestValue(l) - 1f) < 0.02f && softNow <= 1.01f &&
            !(ui.uwCorrection && l.ratio < 1f) && abs(ratio(Size(rr.width, rr.height)) - ratio(Size(yr.width, yr.height))) < 0.03f
    }

    /**
     * Shoots several frames with the phone's own smoothing off and merges them (see [FrameMerger]), followed
     * by two much darker frames for highlights the normal ones lose (see [Hdr]).
     * With flash only one frame is taken, because the phone fires the flash once.
     *
     * Frames are merged as they arrive, to keep memory low. This returns as soon as the last one has
     * been copied out of the camera's buffers; the rest of the merge needs no camera.
     */
    private suspend fun burstLocked(
        dev: CameraDevice, s: CameraCaptureSession, l: Lens, rr: ImageReader?, caps: LensCaps, flash: Boolean,
    ): (suspend () -> Unit)? {
        val yr = yuvReader
        val processed = yr ?: jpegReader ?: return null
        val look = ui.look
        val night = ui.mode == Mode.NIGHT && !flash
        val manual = manualExposureActive(caps)
        val metered = Exposure(lastIso, lastExposure)
        val merging = !flash && BurstPhoto.enoughMemory(processed.width, processed.height)
        val rawPossible = merging && yr != null && rawMergePossible(l, caps, look)
        // RAW is only merged on a lens whose RAW colours are known to be right. Until then the photo is made
        // from the phone's processed frames, and one RAW frame is taken alongside to find out.
        val gain = rawGain[l.key]
        val useRaw = rawPossible && gain != null
        val testRaw = rawPossible && gain == null
        val reader = if (useRaw) rawReader!! else processed

        // How the frames are exposed; null = the phone's automatic exposure, held still
        val steady = pick(l.chars.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION), CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_ON) != null
        // Digital zoom: the whole sensor is read, and the zoomed part is merged at the sensor's own size and enlarged
        // last. The phone would enlarge every frame first, which turns fine noise into blotches.
        val zoomed = requestValue(l)
        val ownZoom = if (merging && yr != null && !useRaw && !testRaw && zoomed > 1.1f && l.physicalId == null &&
            !(l.zoomRatio != null && isLogical(l))) zoomed else 1f
        val nightExposure = if (night && merging && caps.manualSensor) ShotPlan.night(metered, caps.isoRange, caps.expRange, steady, zoomNow) else null
        val exposure = nightExposure ?: if (manual) Exposure(ui.iso ?: lastIso, (ui.exposure ?: lastExposure).coerceIn(caps.expRange)) else metered
        val count = when {
            !merging -> 1
            nightExposure != null -> ShotPlan.nightFrames(nightExposure)
            // a small part is quick to merge, and enlarged noise shows more
            else -> BurstPhoto.frameCount(exposure.iso, exposure.ns) + if (ownZoom >= 1.9f && exposure.ns <= 20_000_000L) 4 else 0
        }
        // what the phone really did with the darker frames is measured later, see [Hdr]
        val dark = if (ui.hdr && count > 1 && ui.mode != Mode.PRO && caps.manualSensor && BurstPhoto.enoughMemory(reader.width, reader.height, highlights = true)) {
            ShotPlan.dark(exposure, caps.isoRange, caps.expRange)
        } else null
        val total = count + if (dark != null) 2 else 0

        val portrait = ui.mode == Mode.PORTRAIT
        val aperture = if (portrait) ui.aperture else null
        val previewSoft = if (useRaw || ownZoom > 1f) 1f else softNow.takeIf { softMatches(l) }
        val rotation = sensorRotation(l)
        val time = Date()
        val precapture = flash && !manual
        val images = Channel<Image>(Channel.UNLIMITED)
        // RAW version of the first frame, to be saved or checked, when the photo itself is made from processed frames
        val side = if (useRaw) null else if (testRaw) rawReader else rr
        val sideD = CompletableDeferred<Image>()
        // With flash there is only one shot, which has to supply both
        val sideAlone = side != null && !testRaw && !flash
        val sideResult = CompletableDeferred<TotalCaptureResult>()
        val results = Results()
        val firstResult = CompletableDeferred<TotalCaptureResult>()
        main.post { ui.capturing = true; ui.shotProgress = 0f }
        try {
            if (precapture) precaptureLocked(dev, s)
            reader.acquireLatestImage()?.close()
            side?.acquireLatestImage()?.close()
            reader.setOnImageAvailableListener({ r ->
                val img = runCatching { r.acquireNextImage() }.getOrNull()
                if (img != null && !images.trySend(img).isSuccess) img.close()
            }, handler)
            side?.setOnImageAvailableListener({ r -> r.acquireNextImage()?.let { if (!sideD.complete(it)) it.close() } }, handler)

            val playSound = ui.sound
            val requests = (0 until total).map { i ->
                val b = dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                b.addTarget(reader.surface)
                if (i == 0 && !sideAlone) side?.let { b.addTarget(it.surface) }
                applyCommon(b, still = true)
                if (ownZoom > 1f) b.set(CaptureRequest.SCALER_CROP_REGION, cropRect(l, 1f))
                b.set(CaptureRequest.JPEG_ORIENTATION, 0) // rotated later, together with the look
                if (total > 1) untouched(b, l, look, lockExposure = !manual)
                if (useRaw || testRaw) {
                    val modes = l.chars.get(CameraCharacteristics.STATISTICS_INFO_AVAILABLE_LENS_SHADING_MAP_MODES)
                    pick(modes, CameraMetadata.STATISTICS_LENS_SHADING_MAP_MODE_ON)?.let { b.set(CaptureRequest.STATISTICS_LENS_SHADING_MAP_MODE, it) }
                }
                val own = if (i >= count) dark!!.first else nightExposure
                if (own != null) expose(b, l, own)
                b.build()
            }
            // The RAW file gets a shot of its own, so that asking for it can't change how the photo's frames are processed
            val sideRequest = if (sideAlone) dev.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE).also { b ->
                b.addTarget(side!!.surface)
                applyCommon(b, still = true)
                if (total > 1) untouched(b, l, look, lockExposure = !manual)
                nightExposure?.let { expose(b, l, it) }
            }.build() else null
            var started = false
            var exposed = false
            val cb = object : CameraCaptureSession.CaptureCallback() {
                private var done = 0
                override fun onCaptureStarted(session: CameraCaptureSession, request: CaptureRequest, timestamp: Long, frameNumber: Long) {
                    if (started) return
                    started = true
                    if (playSound) sound.play(MediaActionSound.SHUTTER_CLICK)
                    main.post { ui.shutterBlink++ }
                }
                override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                    results.put(result)
                    firstResult.complete(result)
                    done++
                    val part = done / total.toFloat()
                    if (done >= total) exposed = true
                    // once every frame is exposed the phone may move again
                    main.post { ui.shotProgress = part; if (part >= 1f) ui.processing = true }
                }
            }
            // Never more frames in flight than the camera has buffers for; each one that is done makes room for the next
            val first = min(total, reader.maxImages - 2)
            val next = AtomicInteger(first)
            fun more() {
                val i = next.getAndIncrement()
                if (i < total) runCatching { s.capture(requests[i], cb, handler) }
            }
            if (first > 1) s.captureBurst(requests.take(first), cb, handler) else s.capture(requests[0], cb, handler)

            sideRequest?.let {
                s.capture(it, object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) { sideResult.complete(result) }
                }, handler)
            }

            Log.i("PureCam", "Shooting $count+${total - count} frames, RAW $useRaw, $exposure")
            val waitMs = 4_000L + exposure.ns / 1_000_000L * 2
            val t0 = SystemClock.elapsedRealtime()
            val framesTaken = CompletableDeferred<Unit>()
            val name = "PURE_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(time)
            val job = Burst(l, name, rotation, if (useRaw) rr else null, if (useRaw) gain else null, yr != null, count, dark?.second, testRaw, ownZoom)
            val merged = scope.async(Dispatchers.Default) {
                try {
                    var got = 0
                    while (got < total) {
                        val img = withTimeoutOrNull(waitMs) { images.receive() } ?: break
                        val frame = job.read(img, results)
                        more()
                        got++
                        if (got == total) framesTaken.complete(Unit) // the camera is free again
                        job.sort(frame)
                    }
                    framesTaken.complete(Unit)
                    main.post { ui.processing = true }
                    val base = job.result()
                    val burnt = Hdr.burnt(base)
                    val hdr = job.highlights(base, burnt)
                    // Unsharpened sensor data is always a little soft: Natural gets a light touch, the other looks more
                    val (bmp, gpu) = BurstPhoto.finish(Finish(base, hdr, luma = 1f, sharpen = if (ownZoom > 1f) 0.5f else if (look.natural) 0.3f else 0.6f))
                        .let { (b, gpu) -> (job.region?.let { r -> BurstPhoto.enlarge(b, r, job.crop) } ?: b) to gpu }
                    val result = withTimeoutOrNull(2_000) { firstResult.await() }
                    result?.let { noteColours(l, it) }
                    val soft = previewSoft ?: result?.let { ignoredZoom(requests[0], it, l) } ?: 1f
                    val res = PhotoProcessor.render(app, bmp, rotation, look, aperture, soft) { ex ->
                        if (result != null) BurstPhoto.writeExif(ex, result, l.chars, time)
                    }
                    if (!res.personFound) toast("No person found, so the photo was saved without background blur")
                    val highlights = when {
                        hdr != null -> String.format(Locale.US, "HDR +%.1f stops (x%.1f)", hdr.range, hdr.k)
                        dark == null -> "no HDR frames"
                        burnt > Hdr.WORTH_IT && Hdr.why != null -> "HDR refused (${Hdr.why})"
                        else -> String.format(Locale.US, "HDR not needed (%.1f%% white)", burnt * 100)
                    }
                    val info = String.format(
                        Locale.US, "%s%s, %d of %d frames (%s), %.1f used per pixel, ISO %d, %.1f ms, frame noise %.1f, local noise up to %.1fx, %s, finished on %s, %.1f s",
                        look.title, if (night) " at night" else "", job.kept, count, job.source, job.used, exposure.iso, exposure.ns / 1e6, job.grain, job.uneven, highlights,
                        if (gpu) "GPU" else "CPU (${GpuFinisher.problem})", (SystemClock.elapsedRealtime() - t0) / 1000f,
                    ) + (job.region?.let { String.format(Locale.US, ", zoom %.1fx from %d x %d sensor pixels", job.crop, it.iw, it.ih) } ?: "")
                    Log.i("PureCam", "Photo: $info")
                    main.post { ui.lastMerge = info }
                    res.jpeg
                } finally {
                    framesTaken.complete(Unit)
                }
            }
            // Once every frame is exposed the viewfinder may change again, even though the last ones are still being copied
            while (withTimeoutOrNull(33) { framesTaken.await() } == null) if (exposed && previewStale) startPreviewLocked()

            // The RAW image belongs to the camera's reader, so it is written before the camera is released
            if (side != null) {
                val raw = withTimeoutOrNull(if (rr != null) 10_000 else 2_000) { sideD.await() }
                val result = withTimeoutOrNull(2_000) { (if (sideAlone) sideResult else firstResult).await() }
                if (rr != null && raw != null && result != null) saveRaw(name, l, result, raw, rotation)
                if (testRaw) withContext(Dispatchers.Default) { checkRaw(l, raw, result, job.firstPatches) }
            }

            return finish@{
                try {
                    publishPhoto(name, merged.await())
                } catch (e: CancellationException) {
                    throw e
                } catch (e: IllegalStateException) {
                    // RAW frames stopped coming or lack their colour data: this lens has to pass the check again
                    if (useRaw) { rawGain.remove(l.key); rawMisses[l.key] = (rawMisses[l.key] ?: 0) + 1; prefs.rawGain = rawGain.toMap() }
                    notSaved(e)
                } catch (e: OutOfMemoryError) {
                    toast("Not enough memory to merge the photo. Close other apps, or turn off Clean photos in Settings.")
                } catch (e: Exception) {
                    notSaved(e)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: OutOfMemoryError) {
            toast("Not enough memory to merge the photo. Close other apps, or turn off Clean photos in Settings.")
            return null
        } catch (e: Exception) {
            notSaved(e)
            return null
        } finally {
            runCatching { reader.setOnImageAvailableListener(null, null) }
            runCatching { side?.setOnImageAvailableListener(null, null) }
            images.close()
            while (true) { (images.tryReceive().getOrNull() ?: break).close() }
            if (!sideD.isCompleted) sideD.cancel()
            else runCatching { sideD.getCompleted().close() }
            if (precapture) startPreviewLocked()
        }
    }

    /**
     * Turns the camera images of one photo into a merged picture, frame by frame.
     *
     * @param rawGain colour correction for RAW frames; null = the frames are processed ones
     * @param remember keep the colours of the first frame, to check RAW against
     * @param dng where the untouched first RAW frame is to be saved as well, null = nowhere
     * @param darkRatio how many times darker the highlight frames were asked to be, null = there are none
     */
    private inner class Burst(
        private val l: Lens, private val name: String, private val rotation: Int, private val dng: ImageReader?,
        private val rawGain: FloatArray?, private val yuv: Boolean, private val count: Int, private var darkRatio: Float?,
        private val remember: Boolean, private val ownZoom: Float,
    ) {
        /** The part of the full sensor picture this photo shows, and its magnification; null = the frames show it already. */
        var region: Region? = null
            private set
        var crop = 1f
            private set
        private var shown = 0f
        private var otherView = false

        /** Every frame says how much of the sensor it shows; that decides what is cut out, not what was asked for. */
        private fun findRegion(img: Image, res: TotalCaptureResult?) {
            val active = l.chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
            val got = res?.get(CaptureResult.SCALER_CROP_REGION)
            var applied = if (active != null && got != null && got.width() > 0) active.width().toFloat() / got.width() else if (shown > 0f) shown else 1f
            if (got != null && Build.VERSION.SDK_INT >= 30) res.get(CaptureResult.CONTROL_ZOOM_RATIO)?.let { applied *= it }
            if (shown == 0f) {
                shown = applied
                crop = max(1f, ownZoom / applied)
                if (crop > 1.03f) region = Region.of(img.width, img.height, crop)
            }
            otherView = abs(applied / shown - 1f) > 0.02f
        }

        val source = if (rawGain != null) "RAW" else if (yuv) "YUV" else "JPEG"
        /** Colours of the first frame on a coarse grid. */
        @Volatile var firstPatches: Array<FloatArray>? = null
            private set
        var kept = 0
            private set
        var grain = 0f
            private set
        var used = 0f
            private set
        var uneven = 1f
            private set

        private var seen = 0
        private var firstLight = 0.0
        private var light = 0.0
        private var format: RawFormat? = null
        private var merger: FrameMerger? = null
        private val waiting = ArrayList<YuvFrame>()
        private val dark = ArrayList<YuvFrame>()

        /** Copies the picture out of the camera's buffer and gives the buffer back. */
        suspend fun read(img: Image, results: Results): YuvFrame = try {
            val res = results.of(img)
            light = if (res == null) 0.0 else (res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0).toDouble() * (res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L)
            if (ownZoom > 1f) findRegion(img, res)
            if (rawGain == null) plain(img).also { if (remember && seen == 0) firstPatches = RawDeveloper.patches(it) }
            else {
                if (seen == 0 && dng != null && res != null) saveRaw(name, l, res, img, rotation)
                val f = format ?: RawSource.format(l.chars, res ?: error("No RAW colour data"), img.width, img.height)
                    ?.let { RawSource.scaled(it, rawGain) }?.also { format = it } ?: error("RAW colour data is incomplete")
                RawDeveloper.develop(RawSource.rows(img), f)
            }
        } finally {
            img.close()
        }

        private fun plain(img: Image): YuvFrame {
            if (yuv) return BurstPhoto.fromImage(img, region)
            val buf = img.planes[0].buffer
            return BurstPhoto.fromJpeg(ByteArray(buf.remaining()).also { buf.get(it) })
        }

        /** Merges a normal frame, keeps a dark one for later, drops one that was exposed neither way. */
        fun sort(frame: YuvFrame) {
            if (seen == 0) firstLight = light
            val kind = when {
                firstLight > 0 && light > 0 -> ShotPlan.kind(firstLight, light)
                seen < count -> ShotPlan.Kind.NORMAL
                else -> ShotPlan.Kind.DARK
            }
            seen++
            if (otherView) return // the phone was still changing its zoom
            if (kind == ShotPlan.Kind.NORMAL) {
                kept++
                add(frame)
            } else if (kind == ShotPlan.Kind.DARK && darkRatio != null && dark.size < 2) {
                dark += frame
                if (light > 0) darkRatio = (firstLight / light).toFloat()
            }
        }

        private fun add(frame: YuvFrame) {
            val m = merger
            if (m != null) { m.add(frame); return }
            waiting += frame
            if (waiting.size == min(3, count)) start()
        }

        private fun start(): FrameMerger {
            val m = startMerge(waiting)
            waiting.clear()
            merger = m
            return m
        }

        fun result(): Merged {
            val m = merger ?: if (waiting.isNotEmpty()) start() else error("The camera didn't deliver a picture")
            grain = m.noise()
            used = m.averageFrames()
            uneven = m.unevenness()
            merger = null
            return m.result()
        }

        /** What the dark frames add, or null if [base] has no burnt highlights or there are no dark frames. */
        fun highlights(base: Merged, burnt: Float): Hdr? {
            val ratio = darkRatio
            if (ratio == null || dark.isEmpty() || burnt <= Hdr.WORTH_IT) { dark.clear(); return null }
            val d = FrameMerger(dark[0])
            for (k in 1 until dark.size) d.add(dark[k])
            dark.clear()
            return Hdr.combine(base, d.result(), ratio)
        }
    }

    /** Frames that will be merged: no smoothing or sharpening, which would throw away detail, and one brightness and colour. */
    private fun untouched(b: CaptureRequest.Builder, l: Lens, look: Look, lockExposure: Boolean) {
        pick(l.chars.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES),
            CameraMetadata.NOISE_REDUCTION_MODE_OFF, CameraMetadata.NOISE_REDUCTION_MODE_MINIMAL, CameraMetadata.NOISE_REDUCTION_MODE_FAST,
        )?.let { b.set(CaptureRequest.NOISE_REDUCTION_MODE, it) }
        pick(l.chars.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES), CameraMetadata.EDGE_MODE_OFF, CameraMetadata.EDGE_MODE_FAST)
            ?.let { b.set(CaptureRequest.EDGE_MODE, it) }
        if (!look.natural) pick(l.chars.get(CameraCharacteristics.DISTORTION_CORRECTION_AVAILABLE_MODES), CameraMetadata.DISTORTION_CORRECTION_MODE_FAST)
            ?.let { b.set(CaptureRequest.DISTORTION_CORRECTION_MODE, it) }
        if (lockExposure) {
            if (ui.flash == Flash.AUTO) b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            if (l.chars.get(CameraCharacteristics.CONTROL_AE_LOCK_AVAILABLE) == true) b.set(CaptureRequest.CONTROL_AE_LOCK, true)
        }
        if (l.chars.get(CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) b.set(CaptureRequest.CONTROL_AWB_LOCK, true)
    }

    private fun expose(b: CaptureRequest.Builder, l: Lens, e: Exposure) {
        b.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
        b.set(CaptureRequest.SENSOR_SENSITIVITY, e.iso)
        b.set(CaptureRequest.SENSOR_EXPOSURE_TIME, e.ns)
        b.set(CaptureRequest.SENSOR_FRAME_DURATION, max(e.ns, 33_333_333L))
        // Extra brightening the phone added after the sensor has to stay the same
        if (CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST in l.chars.availableCaptureRequestKeys) b.set(CaptureRequest.CONTROL_POST_RAW_SENSITIVITY_BOOST, lastBoost)
    }

    /** Develops one RAW frame and compares it with the phone's own version of the same frame. */
    private fun checkRaw(l: Lens, img: Image?, res: TotalCaptureResult?, phone: Array<FloatArray>?) {
        val format = if (img != null && res != null) RawSource.format(l.chars, res, img.width, img.height) else null
        val own = if (format != null) RawDeveloper.patches(RawDeveloper.develop(RawSource.rows(img!!), format)) else null
        val gain = if (own != null && phone != null) RawDeveloper.compare(own, phone) else null
        if (gain != null && gain.all { it in 0.4f..2.5f }) {
            rawGain[l.key] = gain
            prefs.rawGain = rawGain.toMap()
            Log.i("PureCam", "RAW matches the phone's picture on ${l.key}: ${gain.joinToString { "%.2f".format(Locale.US, it) }}")
        } else {
            rawMisses[l.key] = (rawMisses[l.key] ?: 0) + 1
            Log.w("PureCam", "RAW doesn't match on ${l.key} (${rawMisses[l.key]}): format ${format != null}, gain ${gain?.joinToString()}")
        }
    }

    /** For the camera report. */
    fun rawStatus(): String = "colour data of the last photo: $colourData"

    @Volatile private var colourData = "none yet"

    /** What the phone says about a frame's colours, for the report. */
    private fun noteColours(l: Lens, r: TotalCaptureResult) {
        val m = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM)
        val g = r.get(CaptureResult.COLOR_CORRECTION_GAINS)
        colourData = "matrix " + (m?.let { t -> (0 until 9).joinToString(" ") { "%.2f".format(Locale.US, t.getElement(it % 3, it / 3).toFloat()) } } ?: "missing") +
            ", gains " + (g?.let { "%.2f/%.2f/%.2f".format(Locale.US, it.red, it.greenEven, it.blue) } ?: "missing") +
            ", vignetting already corrected: " + l.chars.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED)
    }

    /** Uses the sharpest frame as the reference and merges the others into it. */
    private fun startMerge(frames: List<YuvFrame>): FrameMerger {
        val ref = frames.maxBy { it.sharpness() }
        val m = FrameMerger(ref)
        for (f in frames) if (f !== ref) m.add(f)
        return m
    }

    /** Lets auto-exposure measure the scene with the pre-flash before a flash shot. */
    private suspend fun precaptureLocked(dev: CameraDevice, s: CameraCaptureSession) {
        val ps = previewSurface ?: return
        val done = CompletableDeferred<Unit>()
        var frames = 0
        val cb = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                frames++
                val ae = result.get(CaptureResult.CONTROL_AE_STATE)
                if (frames > 3 && ae != CameraMetadata.CONTROL_AE_STATE_PRECAPTURE && ae != CameraMetadata.CONTROL_AE_STATE_SEARCHING) {
                    done.complete(Unit)
                }
            }
        }
        val rep = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(ps); applyCommon(this, false) }
        s.setRepeatingRequest(rep.build(), cb, handler)
        val trig = dev.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
            addTarget(ps)
            applyCommon(this, false)
            set(CaptureRequest.CONTROL_AE_PRECAPTURE_TRIGGER, CameraMetadata.CONTROL_AE_PRECAPTURE_TRIGGER_START)
        }
        s.capture(trig.build(), cb, handler)
        withTimeoutOrNull(2000) { done.await() }
    }

    // ------------------------------------------------------------------ video recording

    private fun toggleRecording() {
        // A double press must not start and immediately stop a recording
        if (!ui.ready || !toggling.compareAndSet(false, true)) return
        scope.launch {
            try {
                mutex.withLock { if (recorder != null) stopRecordingLocked() else startRecordingLocked() }
                delay(500)
            } finally {
                toggling.set(false)
            }
        }
    }

    private fun bitrate(): Int {
        val uhd = videoSize.width >= 3840
        val hi = videoFps >= 60
        val h264 = when {
            uhd && hi -> 80_000_000
            uhd -> 50_000_000
            hi -> 30_000_000
            else -> 20_000_000
        }
        return if (ui.codec == Codec.HEVC || recordHdr) (h264 * 0.7f).toInt() else h264
    }

    @Suppress("DEPRECATION")
    private fun createRecorder(surface: Surface, fd: FileDescriptor?, file: File?, audio: Boolean, rotation: Int): MediaRecorder {
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(app) else MediaRecorder()
        if (audio) r.setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        if (fd != null) r.setOutputFile(fd) else r.setOutputFile(file!!.absolutePath)
        r.setVideoEncodingBitRate(bitrate())
        r.setVideoFrameRate(videoFps)
        r.setVideoSize(videoSize.width, videoSize.height)
        r.setVideoEncoder(if (ui.codec == Codec.HEVC || recordHdr) MediaRecorder.VideoEncoder.HEVC else MediaRecorder.VideoEncoder.H264)
        if (recordHdr) r.setVideoEncodingProfileLevel(MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10, HdrVideo.level(videoSize, videoFps))
        if (audio) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioSamplingRate(48_000)
            r.setAudioEncodingBitRate(256_000)
            r.setAudioChannels(2)
        }
        r.setInputSurface(surface)
        r.setOrientationHint(rotation)
        return r
    }

    private fun startRecordingLocked() {
        val surf = recorderSurface ?: return
        val l = openLens ?: return
        val audio = ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val name = "PURE_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        var uri: Uri? = null
        var pfd: ParcelFileDescriptor? = null
        try {
            val created = Saver.createVideo(app, name)
            uri = created.first
            pfd = created.second
            val rec = createRecorder(surf, created.second.fileDescriptor, null, audio, sensorRotation(l))
            // e.g. storage full: without this the recording stops silently
            rec.setOnErrorListener { _, what, _ ->
                scope.launch {
                    mutex.withLock {
                        if (recorder === rec) {
                            stopRecordingLocked()
                            toast("Recording stopped by the phone (error $what). Check free storage.")
                        }
                    }
                }
            }
            rec.prepare()
            recorder = rec
            recordUri = uri
            recordPfd = pfd
            startPreviewLocked()
            rec.start()
            if (ui.sound) sound.play(MediaActionSound.START_VIDEO_RECORDING)
            val now = SystemClock.elapsedRealtime()
            main.post { ui.recordStart = now; ui.recording = true }
            if (!audio) toast("Recording without sound (microphone permission is off)")
        } catch (e: Exception) {
            runCatching { recorder?.release() }
            recorder = null
            runCatching { pfd?.close() }
            uri?.let { Saver.discard(app, it) }
            recordUri = null; recordPfd = null
            startPreviewLocked()
            toast("Couldn't start recording: ${e.message}")
        }
    }

    private fun stopRecordingLocked() {
        val rec = recorder ?: return
        val ok = runCatching { rec.stop() }.isSuccess
        runCatching { rec.release() }
        recorder = null
        runCatching { recordPfd?.close() }
        recordPfd = null
        val uri = recordUri
        recordUri = null
        if (uri != null) {
            if (ok) Saver.publish(app, uri) else { Saver.discard(app, uri); toast("Video too short, not saved") }
        }
        if (ui.sound) sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
        main.post { ui.recording = false }
        startPreviewLocked()
        if (ok && uri != null) {
            scope.launch(Dispatchers.IO) {
                val t = Saver.thumbnail(app, uri)
                main.post { ui.lastUri = uri; ui.lastIsVideo = true; if (t != null) ui.thumb = t }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    /** Characteristics never change, so each lens is read once (frame rates depend on the resolution). */
    private fun capsOf(l: Lens): LensCaps = capsCache.getOrPut("${l.key}|${ui.videoRes}") { readCaps(l) }

    private fun readCaps(l: Lens): LensCaps {
        val ch = l.chars
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: intArrayOf()
        val manual = CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        val iso = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val ev = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_RANGE)
        var minZoom = 1f
        var maxZoom = if (l.physicalId == null) (ch.get(CameraCharacteristics.SCALER_AVAILABLE_MAX_DIGITAL_ZOOM) ?: 1f).coerceIn(1f, 10f) else 1f
        if (l.zoomRatio != null && isLogical(l) && Build.VERSION.SDK_INT >= 30) {
            ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE)?.let { minZoom = it.lower; maxZoom = min(it.upper, 10f) }
        } else if (l.zoomRatio != null) {
            maxZoom = max(maxZoom, 8f).coerceAtMost(10f)
        }
        val recSizes = map?.getOutputSizes(MediaRecorder::class.java) ?: emptyArray()
        val uhd = recSizes.contains(Size(3840, 2160))
        val tm = ch.get(CameraCharacteristics.TONEMAP_AVAILABLE_TONE_MAP_MODES) ?: intArrayOf()
        return LensCaps(
            manualSensor = manual && iso != null && exp != null,
            isoRange = if (iso != null) iso.lower..iso.upper else 100..100,
            expRange = if (exp != null) exp.lower..min(exp.upper, 30_000_000_000L) else 1_000_000L..1_000_000L,
            minFocus = if (manual) ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f else 0f,
            evRange = if (ev != null) ev.lower..ev.upper else 0..0,
            evStep = ch.get(CameraCharacteristics.CONTROL_AE_COMPENSATION_STEP)?.toFloat() ?: 1f,
            flash = ch.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true,
            raw = l.physicalId == null && (l.zoomRatio == null || abs(l.zoomRatio - 1f) < 0.01f) &&
                CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW in caps &&
                map?.outputFormats?.contains(ImageFormat.RAW_SENSOR) == true,
            awbModes = (ch.get(CameraCharacteristics.CONTROL_AWB_AVAILABLE_MODES) ?: intArrayOf(CameraMetadata.CONTROL_AWB_MODE_AUTO)).toList(),
            minZoom = minZoom,
            maxZoom = maxZoom,
            uhd = uhd,
            fps60 = supports60(l, if (uhd && ui.videoRes == 2160) Size(3840, 2160) else Size(1920, 1080)),
            log = CameraMetadata.TONEMAP_MODE_CONTRAST_CURVE in tm,
            hdrVideo = HdrVideo.offered(ch, if (uhd && ui.videoRes == 2160) Size(3840, 2160) else Size(1920, 1080)),
        )
    }

    private fun cropRect(l: Lens, zoom: Float): Rect {
        val a = l.chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE) ?: return Rect(0, 0, 1, 1)
        val z = zoom.coerceAtLeast(1f)
        val w = (a.width() / z).roundToInt()
        val h = (a.height() / z).roundToInt()
        val left = (a.width() - w) / 2
        val top = (a.height() - h) / 2
        return Rect(left, top, left + w, top + h)
    }

    private fun meteringRect(l: Lens, nx: Float, ny: Float): MeteringRectangle {
        val so = l.chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val x = if (l.front) 1f - nx else nx
        val (sx, sy) = when (so) {
            90 -> ny to 1f - x
            180 -> 1f - x to 1f - ny
            270 -> 1f - ny to x
            else -> x to ny
        }
        val totalZ = requestValue(l)
        val crop = if (!(l.zoomRatio != null && isLogical(l)) && l.physicalId == null && totalZ > 1.001f) cropRect(l, totalZ)
        else l.chars.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)?.let { Rect(0, 0, it.width(), it.height()) } ?: Rect(0, 0, 1, 1)
        val half = (min(crop.width(), crop.height()) * 0.07f).roundToInt().coerceAtLeast(10)
        val cx = (crop.left + sx * crop.width()).roundToInt()
        val cy = (crop.top + sy * crop.height()).roundToInt()
        val r = Rect(
            (cx - half).coerceAtLeast(crop.left), (cy - half).coerceAtLeast(crop.top),
            (cx + half).coerceAtMost(crop.right - 1), (cy + half).coerceAtMost(crop.bottom - 1),
        )
        return MeteringRectangle(r, MeteringRectangle.METERING_WEIGHT_MAX - 1)
    }

    private fun sensorRotation(l: Lens): Int {
        val so = l.chars.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        val d = if (l.front) -orientation else orientation
        return (so + d + 360) % 360
    }

    private fun exifOrientation(deg: Int) = when (deg) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    private fun ratio(s: Size) = s.width.toFloat() / s.height

    private fun pick43(sizes: Array<Size>): Size {
        val fourThree = sizes.filter { abs(ratio(it) - 4f / 3f) < 0.02f }
        return (fourThree.ifEmpty { sizes.toList() }).maxBy { it.width.toLong() * it.height }
    }

    private fun pick169(sizes: Array<Size>): Size {
        val wide = sizes.filter { abs(ratio(it) - 16f / 9f) < 0.02f && it.width <= 1920 }
        return wide.maxByOrNull { it.width.toLong() * it.height } ?: sizes.maxByOrNull { it.width.toLong() * it.height } ?: Size(1280, 720)
    }

    private fun pickPreview(sizes: Array<Size>, target: Size): Size {
        val r = ratio(target)
        val same = sizes.filter { abs(ratio(it) - r) < 0.02f && it.width <= 2048 && it.height <= 1536 }
        if (same.isNotEmpty()) return same.maxBy { it.width.toLong() * it.height }
        return sizes.filter { it.width <= 1920 && it.height <= 1440 }.maxByOrNull { it.width.toLong() * it.height } ?: sizes.first()
    }

    private companion object {
        private const val BUSY = "Camera is busy. Close other camera apps and try again."
        /** Most processed and RAW frames the camera may be busy with at once. */
        const val MAX_BURST = 8
        const val MAX_RAW = 6
        /** RAW frames of an Astro run that may wait to be stacked. */
        const val ASTRO_IMAGES = 4
        /** Frames stacked in one go, see [Run]. */
        const val ASTRO_BATCH = 10
        /**
         * Photos are not made from RAW frames. On the S21 FE the colour matrix and vignetting map that come with
         * them are not usable, which gave washed-out photos with dark corners, and [RawDeveloper.compare] only
         * looks at the balance of the colours, so it let them through.
         */
        const val MERGE_RAW = false
        /** Photos on which a lens may fail the RAW colour check before RAW is left alone until the app restarts. */
        const val RAW_TRIES = 4
    }
}
