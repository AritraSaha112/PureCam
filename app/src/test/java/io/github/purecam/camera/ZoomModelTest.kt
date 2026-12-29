package io.github.purecam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private const val EPS = 0.0005f

// Galaxy S21 FE: ultra-wide is its own camera (ID 2); 1× and 3× both ask camera 0 for a zoom ratio.
private val UW = ZoomLens("2//", "2", false, 0.5f, null, 1f, 8f)
private val MAIN = ZoomLens("0//1.0", "0", false, 1f, 1f, 1f, 10f)
private val TELE = ZoomLens("0//3.0", "0", false, 3f, 3f, 1f, 10f)
private val FRONT = ZoomLens("1//", "1", true, 1f, null, 1f, 4f)
private val S21 = listOf(UW, MAIN, TELE, FRONT)

/** Does what CameraEngine does: reopens on REOPEN and sends [ZoomModel.request] to the open camera. */
private class Rig(start: ZoomLens = MAIN, lenses: List<ZoomLens> = S21) {
    val model = ZoomModel().apply { setLenses(lenses); select(start) }
    var open = start
    var reopens = 0
    var recording = false
    var now = 0L
    val sent = mutableListOf<Float>()

    init { send() }

    fun send() { sent += ZoomModel.request(open, model.zoom) }

    fun apply(c: ZoomChange): ZoomChange {
        if (c == ZoomChange.REOPEN) {
            assertTrue("reopened while recording", !recording)
            open = model.lens!!
            reopens++
        }
        if (c != ZoomChange.REFUSED) {
            assertTrue("lens ${model.lens!!.key} is not served by the open camera ${open.key}", open.sameCamera(model.lens!!))
            send()
        }
        return c
    }

    fun tap(z: Float) = apply(model.tap(z, recording, now))
    fun pinch(f: Float) = apply(model.pinch(f, recording))
    fun drag(z: Float) = apply(model.drag(z, recording))
    fun frame(ms: Long = 16) { now += ms; model.tick(now); send() }
    fun settle() { var n = 0; while (model.animating && n++ < 100) frame() }

    /** What the camera was last asked for, expressed relative to the 1× lens. */
    val total get() = sent.last() / (open.zoomRatio ?: 1f) * open.ratio
}

class ZoomModelTest {
    private val presets = listOf(0.5f, 1f, 2f, 3f)

    @Test fun s21PresetsAndRange() {
        val r = Rig()
        assertEquals(presets, r.model.presets())
        assertEquals(0.5f to 10f, r.model.range())
    }

    /** The reported bug: tap 3× then 2× (or anything) and the camera must get exactly that. */
    @Test fun everyOrderedPairFromEveryStartingLens() {
        for (start in listOf(UW, MAIN, TELE)) for (a in presets) for (b in presets) {
            val r = Rig(start)
            r.tap(a); r.settle()
            assertEquals("start ${start.key}: tap $a", a, r.total, EPS)
            r.tap(b); r.settle()
            assertEquals("start ${start.key}: $a then $b", b, r.total, EPS)
            assertEquals(b, r.model.zoom, EPS)
            assertEquals(presets.indexOf(b), ZoomModel.activePreset(r.model.presets(), r.model.zoom))
        }
    }

    @Test fun cameraValuesOnTheS21() {
        val r = Rig(MAIN)
        r.tap(3f); r.settle(); assertEquals(3f, r.sent.last(), EPS)
        r.tap(2f); r.settle(); assertEquals(2f, r.sent.last(), EPS)
        r.tap(1f); r.settle(); assertEquals(1f, r.sent.last(), EPS)
        assertEquals(0, r.reopens)
        r.tap(0.5f); assertEquals("2", r.open.openId); assertEquals(1f, r.sent.last(), EPS)
        r.tap(3f); assertEquals("0", r.open.openId); assertEquals(3f, r.sent.last(), EPS)
        assertEquals(2, r.reopens)
    }

    /** Opened at 3× (last used lens), going down must not stay at 3×. */
    @Test fun openedAtTele() {
        val r = Rig(TELE)
        assertEquals(3f, r.sent.last(), EPS)
        r.tap(2f); r.settle(); assertEquals(2f, r.sent.last(), EPS)
        r.tap(1f); r.settle(); assertEquals(1f, r.sent.last(), EPS)
    }

    @Test fun tenTimesPreset() {
        val x10 = ZoomLens("0//10.0", "0", false, 10f, 10f, 1f, 10f)
        val all = listOf(0.5f, 1f, 2f, 3f, 10f)
        for (a in all) for (b in all) {
            val r = Rig(MAIN, S21 + x10)
            assertEquals(all, r.model.presets())
            r.tap(a); r.settle(); r.tap(b); r.settle()
            assertEquals("$a then $b", b, r.total, EPS)
        }
    }

    @Test fun tapDuringAnimationRetargets() {
        for (a in listOf(1f, 2f, 3f)) for (b in listOf(1f, 2f, 3f)) for (frames in 0..12) {
            val r = Rig()
            r.tap(a)
            repeat(frames) { r.frame() }
            r.tap(b); r.settle()
            assertEquals("$a, $frames frames, $b", b, r.total, EPS)
        }
    }

    @Test fun pinchDuringAnimationStartsFromWhatIsOnScreen() {
        val r = Rig()
        r.tap(3f)
        repeat(4) { r.frame() }
        val mid = r.model.zoom
        assertTrue(mid > 1f && mid < 3f)
        r.pinch(1.1f)
        assertEquals(mid * 1.1f, r.total, EPS)
        r.frame(); r.frame(500)
        assertEquals("the cancelled animation must not come back", mid * 1.1f, r.total, EPS)
    }

    @Test fun rapidTaps() {
        val r = Rig()
        val order = listOf(3f, 0.5f, 2f, 1f, 3f, 2f, 0.5f, 0.5f, 3f, 1f, 2f)
        for (z in order) { r.tap(z); r.frame() }
        r.settle()
        assertEquals(2f, r.total, EPS)
    }

    @Test fun animationEndsExactlyAndTakesAbout200ms() {
        val r = Rig()
        r.tap(3f)
        var frames = 0
        while (r.model.animating) { r.frame(); frames++ }
        assertEquals(3f, r.sent.last(), 0f)
        assertTrue(frames in 12..14)
    }

    @Test fun modeSwitchKeepsZoom() {
        // A phone with a multi-camera group: the video list is a different set of lenses
        val video = listOf(
            ZoomLens("0//0.5", "0", false, 0.5f, 0.5f, 0.5f, 10f),
            ZoomLens("0//1.0", "0", false, 1f, 1f, 0.5f, 10f),
            ZoomLens("0//3.0", "0", false, 3f, 3f, 0.5f, 10f),
            FRONT,
        )
        for (list in listOf(S21, video)) for (z in presets + 2.4f + 7f) {
            val r = Rig()
            r.drag(z)
            r.apply(r.model.setLenses(list).let { if (it == ZoomChange.SAME_CAMERA) ZoomChange.REOPEN else it })
            assertEquals("to video at $z", z, r.total, EPS)
            r.apply(r.model.setLenses(S21).let { if (it == ZoomChange.SAME_CAMERA) ZoomChange.REOPEN else it })
            assertEquals("back to photo at $z", z, r.total, EPS)
        }
    }

    @Test fun modeSwitchDuringAnimationUsesTheTarget() {
        val r = Rig()
        r.tap(3f); r.frame()
        r.apply(r.model.setLenses(S21))
        assertEquals(3f, r.total, EPS)
    }

    @Test fun flipResetsToOne() {
        for (z in presets + 4.5f) {
            val r = Rig()
            r.drag(z)
            r.apply(r.model.flip(false))
            assertTrue(r.open.front)
            assertEquals(1f, r.total, EPS)
            assertEquals(listOf(1f, 2f), r.model.presets())
            r.tap(2f); r.settle()
            r.apply(r.model.flip(false))
            assertEquals("back camera after front", 1f, r.total, EPS)
        }
    }

    @Test fun recordingNeverReopens() {
        val r = Rig()
        r.recording = true
        assertEquals(ZoomChange.REFUSED, r.tap(0.5f))
        r.tap(3f); r.settle(); assertEquals(3f, r.total, EPS)
        r.tap(1f); r.settle(); assertEquals(1f, r.total, EPS)
        r.drag(0.5f); assertEquals(1f, r.total, EPS)
        r.pinch(0.1f); assertEquals(1f, r.total, EPS)
        r.drag(6f); assertEquals(6f, r.total, EPS)
        assertEquals(ZoomChange.REFUSED, r.model.flip(true))
        assertEquals(0, r.reopens)
    }

    @Test fun recordingOnUltraWideStaysThere() {
        val r = Rig(UW)
        r.recording = true
        assertEquals(ZoomChange.REFUSED, r.tap(1f))
        assertEquals(ZoomChange.REFUSED, r.tap(3f))
        r.drag(2f); assertEquals(2f, r.total, EPS)
        r.drag(9f); assertEquals(4f, r.total, EPS) // ultra-wide tops out at 0.5 × 8
        assertEquals(0, r.reopens)
    }

    @Test fun halfAndTripleReopenBothWays() {
        val r = Rig(UW)
        repeat(5) {
            assertEquals(ZoomChange.REOPEN, r.tap(3f)); assertEquals(3f, r.total, EPS)
            assertEquals(ZoomChange.REOPEN, r.tap(0.5f)); assertEquals(0.5f, r.total, EPS)
        }
    }

    @Test fun pinchCrossingCamerasHasHysteresis() {
        val r = Rig()
        r.drag(0.98f); assertEquals(0, r.reopens); assertEquals(1f, r.total, EPS)
        r.drag(0.9f); assertEquals(1, r.reopens); assertEquals(0.9f, r.total, EPS)
        r.drag(1.02f); assertEquals(1, r.reopens); assertEquals(1.02f, r.total, EPS)
        r.drag(1.2f); assertEquals(2, r.reopens); assertEquals(1.2f, r.total, EPS)
    }

    @Test fun pinchFromTeleToUltraWide() {
        val r = Rig(TELE)
        r.drag(0.99f); assertEquals(0, r.reopens)
        r.drag(0.6f); assertEquals("2", r.open.openId); assertEquals(0.6f, r.total, EPS)
    }

    @Test fun clamping() {
        val r = Rig()
        r.drag(100f); assertEquals(10f, r.total, EPS)
        r.drag(0.01f); assertEquals(0.5f, r.total, EPS)
        r.tap(50f); r.settle(); assertEquals(10f, r.total, EPS)
        val f = Rig(FRONT)
        f.drag(100f); assertEquals(4f, f.total, EPS)
        f.drag(0.1f); assertEquals(1f, f.total, EPS)
    }

    @Test fun blockedLensIsDroppedAndZoomStaysReachable() {
        val r = Rig(UW)
        assertEquals(ZoomChange.REOPEN, r.apply(r.model.setLenses(S21 - UW)))
        assertEquals(1f, r.total, EPS)
        assertEquals(listOf(1f, 2f, 3f), r.model.presets())
        r.tap(0.5f); r.settle(); assertEquals(1f, r.total, EPS)
    }

    @Test fun fallbackSelectsThatLensAtItsMagnification() {
        val r = Rig(UW)
        r.model.select(MAIN); r.open = MAIN; r.send()
        assertEquals(1f, r.total, EPS)
    }

    @Test fun requestDependsOnOpenCameraNotSelectedLens() {
        // Same camera, either way of opening it: identical values
        for (z in listOf(1f, 2f, 3f, 5f)) assertEquals(ZoomModel.request(MAIN, z), ZoomModel.request(TELE, z), EPS)
        assertEquals(4f, ZoomModel.request(UW, 2f), EPS)
    }

    @Test fun activePreset() {
        val p = listOf(0.5f, 1f, 2f, 3f)
        assertEquals(2, ZoomModel.activePreset(p, 2.4f))
        assertEquals(1, ZoomModel.activePreset(p, 1.99f - 0.05f))
        assertEquals(3, ZoomModel.activePreset(p, 10f))
        assertEquals(0, ZoomModel.activePreset(p, 0.7f))
    }
}
