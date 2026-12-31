package io.github.purecam

import android.hardware.camera2.CameraCharacteristics
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import io.github.purecam.camera.Lens
import io.github.purecam.camera.LensSet
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

/**
 * The Galaxy S21 FE's lens layout built on the emulator's two cameras: 1× and 3× share camera 0
 * through a zoom ratio, the "ultra-wide" is another camera (camera 1), so switching to it really
 * reopens. Run on its own (the lens list is fixed when the app process starts).
 */
@RunWith(AndroidJUnit4::class)
class S21LayoutTest : Harness() {
    companion object {
        @BeforeClass @JvmStatic fun fakeLenses() {
            val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext as PureCamApp
            app.lensSource = { cm ->
                val c0 = cm.getCameraCharacteristics("0")
                val c1 = cm.getCameraCharacteristics("1")
                val back = CameraCharacteristics.LENS_FACING_BACK
                val front = CameraCharacteristics.LENS_FACING_FRONT
                val uw = Lens("1", null, back, c1, 13f, 12f, 0.5f, ".5")
                val main = Lens("0", null, back, c0, 26f, 12f, 1f, "1", zoomRatio = 1f)
                val tele = main.copy(equivMm = 78f, ratio = 3f, label = "3", zoomRatio = 3f)
                val selfie = Lens("1", null, front, c1, 26f, 10f, 1f, "1", zoomRatio = 1f)
                val all = listOf(uw, main, tele, selfie)
                LensSet(all, all)
            }
        }
    }

    @Before fun start() {
        launch()
        if (ui.lens?.front == true) tapDesc("Switch camera")
        if (ui.mode.label != "Photo") mode("Photo")
        zoomTo("1×", 1f)
    }

    @After fun stop() = close()

    private fun zoomTo(label: String, z: Float) {
        tapDesc("Zoom $label")
        expectZoom(z, ultraWideRatio = 0.5f)
    }

    private fun label(z: Float) = when (z) { 0.5f -> ".5×"; 1f -> "1×"; 2f -> "2×"; else -> "3×" }

    /** The reported bug: 3× and then 2× must give 2×. */
    @Test fun everyZoomButtonAsksTheCameraForThatZoom() {
        for (z in listOf(1f, 3f, 2f, 1f, 2f, 3f, 1f, 0.5f, 1f, 0.5f, 3f, 0.5f, 2f, 3f, 2f)) {
            zoomTo(label(z), z)
            shot("s21_zoom_${label(z).removeSuffix("×").replace(".", "p")}")
        }
    }

    @Test fun rapidTapsEndOnTheLastOne() {
        for (z in listOf(3f, 0.5f, 2f, 1f, 3f, 0.5f, 3f, 2f)) find(By.desc("Zoom ${label(z)}")).click()
        expectZoom(2f, ultraWideRatio = 0.5f)
    }

    @Test fun pinchDuringAnimationAndDial() {
        val vf = find(By.desc("Viewfinder"))
        onMain { engine.tapZoom(3f) }
        SystemClock.sleep(60)
        vf.pinchOpen(0.4f)
        SystemClock.sleep(600)
        val after = ui.zoom
        assertTrue("pinch open should zoom in, got $after", after > 1.2f)
        assertNear(after, engine.lastPreviewZoom)
        SystemClock.sleep(600)
        assertNear(after, ui.zoom)
        shot("s21_after_pinch")
        // drag along the zoom buttons: the dial appears and zoom follows
        zoomTo("1×", 1f)
        val area = bounds("Zoom 2×")
        val before = ui.zoom
        device.swipe(area.centerX() + 250, area.centerY(), area.centerX() - 150, area.centerY(), 40)
        assertTrue("drag should zoom in, got ${ui.zoom}", ui.zoom > before + 0.3f)
        shot("s21_dial")
        SystemClock.sleep(2000)
        assertNear(ui.zoom, engine.lastPreviewZoom)
        shot("s21_between_presets")
        vf.pinchClose(0.8f)
        SystemClock.sleep(1500)
        note("after pinch close: ui ${ui.zoom}, camera ${engine.openCameraId} asked ${engine.lastPreviewZoom}")
        zoomTo("2×", 2f)
    }

    @Test fun zoomSurvivesModesAndBackground() {
        zoomTo("3×", 3f)
        mode("Video"); expectZoom(3f, 0.5f); shot("s21_video_3x")
        zoomTo("2×", 2f)
        mode("Photo"); expectZoom(2f, 0.5f)
        zoomTo("3×", 3f)
        background(1500); foreground()
        expectZoom(3f, 0.5f)
        zoomTo("2×", 2f)
        zoomTo(".5×", 0.5f)
        mode("Portrait"); expectZoom(0.5f, 0.5f)
        mode("Photo")
    }

    @Test fun flipStartsAtOneTimes() {
        zoomTo("3×", 3f)
        tapDesc("Switch camera")
        waitFor("front") { ui.ready && ui.lens?.front == true && engine.openCameraId == "1" }
        assertNear(1f, ui.zoom)
        assertEquals("1", engine.openCameraId)
        assertFalse(has(By.desc("Zoom 3×")))
        shot("s21_front")
        tapDesc("Switch camera")
        expectZoom(1f, 0.5f)
    }

    @Test fun recordingNeverReopens() {
        mode("Video")
        shot("s21_video")
        shutter("Start recording")
        waitFor("recording") { ui.recording }
        zoomTo("3×", 3f)
        zoomTo("2×", 2f)
        // .5× is another camera: its button must do nothing while recording
        tapDesc("Zoom .5×")
        SystemClock.sleep(1500)
        expectZoom(2f, 0.5f)
        assertTrue(ui.recording)
        shot("s21_recording")
        SystemClock.sleep(1500)
        shutter("Stop recording")
        waitFor("stopped") { !ui.recording }
        assertEquals("0", engine.openCameraId)
        mode("Photo")
    }

    @Test fun zoomStaysLiveWhileAPhotoIsProcessed() {
        zoomTo("2×", 2f)
        val before = ui.lastUri
        val zoomButton = bounds("Zoom 2×")
        val flip = bounds("Switch camera")
        shutter()
        waitFor("frames being taken", 20_000) { ui.capturing || ui.lastUri != before }
        SystemClock.sleep(100)
        capture("s21_hold_still")
        note("hold still screenshot: frames still being taken after it=${ui.capturing && !ui.processing}")
        // the hint takes the mode row's place without moving anything
        assertEquals(zoomButton, bounds("Zoom 2×"))
        assertEquals(flip, bounds("Switch camera"))
        waitFor("processing", 60_000) { ui.processing || ui.lastUri != before }
        val wasProcessing = ui.processing
        onMain { engine.tapZoom(1f) }
        waitFor("zoom applied", 5_000) { abs(engine.lastPreviewZoom - 1f) < 0.01f }
        note("zoom changed during processing: started while processing=$wasProcessing, still processing after=${ui.processing}")
        shot("s21_processing")
        waitFor("saved", 90_000) { ui.lastUri != before && !ui.capturing }
        // saved photo is the 2x one, whatever happened meanwhile
        decode(ui.lastUri!!)
    }

    @Test fun screensForReview() {
        shot("s21_photo")
        tapDesc("Look: ${ui.look.title}")
        shot("s21_looks")
        tapLook("Vivid"); shot("s21_look_vivid")
        tapLook("Natural")
        tapDesc("Look: Natural")
        mode("Portrait"); shot("s21_portrait")
        tapDesc("Background blur, aperture ƒ${if (ui.aperture == 2.8f) "2.8" else ui.aperture.toString()}")
        shot("s21_aperture")
        mode("Pro"); shot("s21_pro")
        for (c in listOf("ISO", "SPEED", "FOCUS", "WB", "EV")) {
            if (has(By.text(c))) { tapText(c); shot("s21_pro_${c.lowercase()}"); tapText(c) }
        }
        mode("Video"); shot("s21_video_idle")
        mode("Astro")
        SystemClock.sleep(1500)
        shot("s21_astro")
        tapDesc("Exposure ${io.github.purecam.astro.formatSeconds(engine.astro.seconds)}"); shot("s21_astro_time")
        tapDesc("${engine.astro.frames} frames"); shot("s21_astro_frames")
        tapDesc("${engine.astro.frames} frames")
        tapDesc("Tonight's sky"); SystemClock.sleep(1500); shot("s21_astro_place")
        onMain { engine.astro.place(22.9, 88.5) }
        SystemClock.sleep(5000); shot("s21_astro_sky")
        device.pressBack()
        SystemClock.sleep(800)
        mode("Photo")
        find(By.desc("Zoom 1×")).longClick()
        shot("s21_longpress_dial")
        SystemClock.sleep(2000)
        tapDesc("Settings")
        SystemClock.sleep(600)
        shot("s21_settings")
        device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 4, 20)
        shot("s21_settings_bottom")
        // large text needs more than one swipe
        repeat(3) {
            if (!has(By.text("Camera diagnostics"))) device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 4, 20)
        }
        tapText("Camera diagnostics")
        SystemClock.sleep(500)
        shot("s21_diagnostics")
        tapText("Close")
        device.pressBack()
    }
}
