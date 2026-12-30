package io.github.purecam

import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import io.github.purecam.camera.Look
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The app with the emulator's own cameras: photos, video, lifecycle. */
@RunWith(AndroidJUnit4::class)
class EmulatorTest : Harness() {
    @Before fun start() {
        device.executeShellCommand("dumpsys gfxinfo ${context.packageName} reset")
        launch()
        if (ui.lens?.front == true) {
            tapDesc("Switch camera")
            waitFor("back camera") { ui.ready && ui.lens?.front == false }
        }
        if (ui.mode.label != "PHOTO") mode("PHOTO")
    }

    @After fun stop() {
        note(device.executeShellCommand("dumpsys gfxinfo ${context.packageName}").lineSequence()
            .filter { l -> listOf("Total frames", "Janky", "percentile", "Missed Vsync", "Slow UI").any { it in l } }
            .joinToString("\n", prefix = "gfxinfo:\n"))
        close()
    }

    private fun pickLook(look: Look) {
        tapDesc("Look: ${ui.look.title}")
        // the chip itself shows the current look's name, so only tap a name that differs from it
        if (ui.look != look) tapText(look.title)
        waitFor("look") { ui.look == look }
        tapDesc("Look: ${look.title}")
    }

    @Test fun photosInEveryLookAndPortrait() {
        shot("emu_photo")
        pickLook(Look.NATURAL)
        val (w, h) = decode(takePhoto())
        assertTrue("upright photo expected, got ${w}x$h", h > w)
        shot("emu_after_photo")
        pickLook(Look.VIVID)
        decode(takePhoto())
        pickLook(Look.NATURAL)
        mode("PORTRAIT")
        decode(takePhoto())
        mode("PRO")
        shot("emu_pro")
        decode(takePhoto())
        mode("PHOTO")
    }

    @Test fun frontCameraPhoto() {
        tapDesc("Switch camera")
        waitFor("front") { ui.ready && ui.lens?.front == true }
        SystemClock.sleep(3000) // a lens the phone refuses is replaced, which takes a moment
        waitFor("front camera open") { ui.ready && ui.lens?.front == true }
        note("front camera: ${engine.openCameraId}, refused: ${ui.blocked}")
        shot("emu_front")
        decode(takePhoto())
        tapDesc("Switch camera")
    }

    @Test fun video() {
        mode("VIDEO")
        val before = ui.lastUri
        shutter("Start recording")
        waitFor("recording") { ui.recording }
        SystemClock.sleep(3000)
        shot("emu_recording")
        shutter("Stop recording")
        waitFor("video saved", 30_000) { !ui.recording && ui.lastUri != before }
        val ms = MediaMetadataRetriever().run {
            setDataSource(context, ui.lastUri)
            extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong().also { release() }
        }
        note("video saved, $ms ms")
        assertTrue(ms > 1000)
        mode("PHOTO")
    }

    @Test fun backgroundWhileRecordingSavesTheVideo() {
        mode("VIDEO")
        val before = ui.lastUri
        shutter("Start recording")
        waitFor("recording") { ui.recording }
        SystemClock.sleep(2500)
        background(2000)
        waitFor("stopped and saved") { !ui.recording && ui.lastUri != before }
        foreground()
        shot("emu_back_from_recording")
        mode("PHOTO")
    }

    @Test fun backgroundDuringProcessingStillSaves() {
        val count = imageCount()
        val before = ui.lastUri
        shutter()
        waitFor("processing", 60_000) { ui.processing || ui.lastUri != before }
        note("left the app while processing=${ui.processing}")
        background(500)
        waitFor("saved in background", 90_000) { ui.lastUri != before }
        assertEquals(count + 1, imageCount())
        decode(newestImage())
        foreground()
    }

    @Test fun secondShutterPressDoesNotQueueASecondShot() {
        val count = imageCount()
        val before = ui.lastUri
        onMain { engine.shutter(); engine.shutter() }
        waitFor("saved", 90_000) { ui.lastUri != before && !ui.capturing }
        SystemClock.sleep(3000)
        assertEquals(count + 1, imageCount())
    }

    @Test fun modeSwitchDuringProcessing() {
        val before = ui.lastUri
        shutter()
        waitFor("processing", 60_000) { ui.processing || ui.lastUri != before }
        mode("VIDEO")
        mode("PHOTO")
        waitFor("saved", 90_000) { ui.lastUri != before && !ui.capturing }
        decode(ui.lastUri!!)
    }

    @Test fun timerCountsDownAndRotatedPhotoIsLandscape() {
        tapDesc("Timer off")
        assertEquals(3, ui.timer)
        val before = ui.lastUri
        shutter()
        waitFor("countdown") { ui.countdown > 0 }
        shot("emu_countdown")
        waitFor("saved", 90_000) { ui.lastUri != before && !ui.capturing }
        tapDesc("Timer 3 seconds"); tapDesc("Timer 10 seconds")
        assertEquals(0, ui.timer)
        // the app is locked to portrait; turning the phone only rotates icons and the saved photo
        onMain { engine.setDeviceOrientation(90) }
        SystemClock.sleep(600)
        shot("emu_turned")
        val (w, h) = decode(takePhoto())
        assertTrue("landscape photo expected, got ${w}x$h", w > h)
        onMain { engine.setDeviceOrientation(0) }
        device.setOrientationLeft(); SystemClock.sleep(1000); device.setOrientationNatural(); SystemClock.sleep(500)
        waitFor("still running") { ui.ready }
    }

    @Test fun leavingDuringCountdownCancels() {
        tapDesc("Timer off")
        val count = imageCount()
        shutter()
        waitFor("countdown") { ui.countdown > 0 }
        background(5000)
        foreground()
        assertEquals(count, imageCount())
        assertEquals(0, ui.countdown)
        tapDesc("Timer 3 seconds"); tapDesc("Timer 10 seconds")
    }

    @Test fun rawSwitch() {
        if (!has(By.desc("RAW off"))) { note("this emulator camera offers no RAW"); return }
        tapDesc("RAW off")
        waitFor("ready") { ui.raw && ui.ready }
        SystemClock.sleep(1000)
        val before = ui.lastUri
        takePhoto()
        assertNotEquals(before, ui.lastUri)
        tapDesc("RAW on")
    }

    @Test fun brightnessSliderAtTheFocusBox() {
        val vf = find(By.desc("Viewfinder")).visibleBounds
        val range = ui.caps.evRange
        note("exposure compensation: $range steps of ${ui.caps.evStep}")
        fun drag(dy: Int) = device.swipe(vf.centerX(), vf.centerY(), vf.centerX(), vf.centerY() + dy, 20)
        drag(-150)
        assertEquals("no focus box, no brightness change", 0, ui.ev)
        if (!engine.brightnessAvailable) { note("this emulator camera has no exposure compensation"); return }
        device.click(vf.centerX(), vf.centerY())
        waitFor("slider") { ui.focusPoint != null && has(By.desc("Brightness")) }
        shot("emu_brightness")
        val zoom = ui.zoom
        drag(-250)
        waitFor("brighter") { ui.ev > 0 }
        val set = ui.ev
        waitFor("camera got it") { engine.lastPreviewEv == set }
        shot("emu_brightness_up")
        assertEquals("PHOTO", ui.mode.label)
        assertEquals(zoom, ui.zoom)
        SystemClock.sleep(6000)
        assertEquals("kept while framing", set, ui.ev)
        decode(takePhoto())
        assertEquals("kept for the next photo", set, ui.ev)
        drag(500)
        waitFor("darker") { ui.ev < 0 && engine.lastPreviewEv == ui.ev }
        shot("emu_brightness_down")
        device.click(vf.left + 40, vf.centerY() - 200)
        waitFor("new spot starts normal") { ui.ev == 0 && engine.lastPreviewEv == 0 }
        waitFor("box disappears", 15_000) { ui.focusPoint == null && !has(By.desc("Brightness")) }
        mode("VIDEO")
        device.click(vf.centerX(), vf.centerY())
        waitFor("slider in video") { has(By.desc("Brightness")) }
        drag(-250)
        waitFor("brighter video") { ui.ev > 0 && engine.lastPreviewEv == ui.ev }
        shot("emu_brightness_video")
        mode("PHOTO")
        waitFor("mode change resets") { ui.ev == 0 && ui.focusPoint == null }
    }

    @Test fun swipeChangesMode() {
        val vf = find(By.desc("Viewfinder")).visibleBounds
        device.swipe(vf.centerX() + 300, vf.centerY(), vf.centerX() - 300, vf.centerY(), 15)
        waitFor("portrait") { ui.mode.label == "PORTRAIT" && ui.ready }
        device.click(vf.centerX(), vf.centerY())
        waitFor("focus ring") { ui.focusPoint != null }
        shot("emu_focus")
        device.swipe(vf.centerX() - 300, vf.centerY(), vf.centerX() + 300, vf.centerY(), 15)
        waitFor("photo") { ui.mode.label == "PHOTO" && ui.ready }
    }
}
