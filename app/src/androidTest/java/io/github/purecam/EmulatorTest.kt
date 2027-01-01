package io.github.purecam

import android.media.MediaMetadataRetriever
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import io.github.purecam.camera.Look
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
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
        if (ui.mode.label != "Photo") mode("Photo")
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
        if (ui.look != look) tapLook(look.title)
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
        mode("Portrait")
        decode(takePhoto())
        mode("Pro")
        shot("emu_pro")
        decode(takePhoto())
        mode("Photo")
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
        mode("Video")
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
        mode("Photo")
    }

    @Test fun shutterPressedWhileSwitchingModeCounts() {
        onMain { engine.setMode(io.github.purecam.camera.Mode.VIDEO) }
        waitFor("camera switching") { !ui.ready }
        onMain { engine.shutter() }
        waitFor("recording") { ui.recording }
        SystemClock.sleep(2500)
        val before = ui.lastUri
        shutter("Stop recording")
        waitFor("video saved", 30_000) { !ui.recording && ui.lastUri != before }
        mode("Photo")
    }

    @Test fun backgroundWhileRecordingSavesTheVideo() {
        mode("Video")
        val before = ui.lastUri
        shutter("Start recording")
        waitFor("recording") { ui.recording }
        SystemClock.sleep(2500)
        background(2000)
        waitFor("stopped and saved") { !ui.recording && ui.lastUri != before }
        foreground()
        shot("emu_back_from_recording")
        mode("Photo")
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
        mode("Video")
        mode("Photo")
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
        // warm-up: the first photo may still be settling
        takePhoto()
        val off = colours(takePhoto())
        val offInfo = ui.lastMerge
        val files = rawCount()
        tapDesc("RAW off")
        waitFor("ready") { ui.raw && ui.ready }
        SystemClock.sleep(1000)
        val before = ui.lastUri
        val on = colours(takePhoto())
        note("RAW off: ${off.joinToString()} $offInfo")
        note("RAW on: ${on.joinToString()} ${ui.lastMerge}")
        assertNotEquals(before, ui.lastUri)
        waitFor("DNG saved") { rawCount() == files + 1 }
        // the switch adds a file; it must not change the photo
        for (k in on.indices) assertEquals("RAW on changed the photo", off[k], on[k], 8f)
        assertTrue("photo made from RAW: ${ui.lastMerge}", "RAW" !in ui.lastMerge)
        // two photos in a row, to catch anything that only starts after the first one
        val again = colours(takePhoto())
        for (k in on.indices) assertEquals("second RAW photo differs", off[k], again[k], 8f)
        tapDesc("RAW on")
    }

    /** A run takes, saves and counts its frames, can be stopped, and hands the camera back. */
    @Test fun astroRun() {
        val a = engine.astro
        mode("Astro")
        waitFor("astro camera") { ui.mode.label == "Astro" && ui.ready }
        SystemClock.sleep(1500)
        onMain { a.plan(seconds = 0.1f, iso = 400, frames = 4, keepRaw = true); a.kind = io.github.purecam.astro.FrameKind.DARK }
        val files = rawCount()
        engineShutter()
        waitFor("run started", 10_000) { a.running }
        waitFor("run finished", 240_000) { !a.running }
        note("astro darks: ${a.report}")
        assertEquals("frames taken", 4, a.taken)
        assertEquals("darks averaged", 4, a.stacked)
        waitFor("DNG files") { rawCount() == files + 4 }

        // one full batch and a rest. This scene has no stars: nothing to stack, but the run must end cleanly and say so
        onMain { a.kind = io.github.purecam.astro.FrameKind.LIGHT; a.plan(frames = 12, keepRaw = false) }
        engineShutter()
        waitFor("run started", 10_000) { a.running }
        waitFor("run finished", 240_000) { !a.running }
        note("astro lights: ${a.report} / ${a.note}")
        assertEquals("frames taken", 12, a.taken)
        assertEquals("every frame is accounted for", 12, a.stacked + a.skipped)
        val left = waitingFrames()
        assertTrue("left in the cache: $left", left.isEmpty())

        onMain { engine.startAstro(test = true) }
        waitFor("test frame", 120_000) { !a.running && a.taken == 1 }
        note("astro test: ${a.report} / ${a.note}")

        onMain { a.picture = null; a.plan(seconds = 1f, frames = 100) }
        engineShutter()
        waitFor("a few frames", 60_000) { a.taken >= 1 }
        engineShutter()
        waitFor("stopped early", 60_000) { !a.running }
        note("astro stopped after ${a.taken}: ${a.note}")
        assertTrue("stopped early", a.taken < 60)

        onMain { a.picture = null }
        mode("Photo")
        waitFor("photo camera") { ui.mode.label == "Photo" && ui.ready }
        takePhoto()
    }

    private fun waitingFrames() = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext.cacheDir.list().orEmpty().filter { it.startsWith("astro_") }

    private fun engineShutter() = onMain { engine.shutter() }

    /** The list of targets for a place, and a choice from it. */
    @Test fun tonightsSky() {
        val a = engine.astro
        mode("Astro")
        waitFor("astro") { ui.mode.label == "Astro" }
        onMain { a.place(22.9, 88.5); a.darkness(4) }
        tapDesc("Tonight's sky")
        assertNotNull("night", device.wait(Until.findObject(By.textContains("New moon")), 20_000))
        assertNotNull("ratings", device.wait(Until.findObject(By.text("Easy")), 20_000))
        shot("astro_sky")
        device.findObject(By.text("Easy")).click()
        waitFor("target chosen") { a.target != null }
        SystemClock.sleep(1500)
        shot("astro_target")
        note("astro target ${a.target?.title}: ${a.frames} x ${a.seconds} s")
        onMain { a.target = null }
        mode("Photo")
    }

    /** A zoomed photo must show exactly the middle of an unzoomed one, in the same colours. */
    @Test fun digitalZoomShowsTheMiddle() {
        takePhoto()
        val wide = gridOf(takePhoto(), 1f)
        val before = ui.zoom
        device.waitForIdle()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { engine.dragZoom(before * 3f) }
        SystemClock.sleep(1500)
        if (ui.zoom < before * 2.9f) { note("this emulator camera zooms only to ${ui.zoom}"); return }
        val uri = takePhoto()
        val near = gridOf(uri, 1f)
        val middle = gridOf(lastWide!!, 3f)
        val off = near.indices.map { kotlin.math.abs(near[it] - middle[it]) }.average()
        val wrong = near.indices.map { kotlin.math.abs(near[it] - wide[it]) }.average()
        note("zoom 3x against the middle of 1x: difference $off (against the whole picture: $wrong); size ${decode(uri)}")
        InstrumentationRegistry.getInstrumentation().runOnMainSync { engine.dragZoom(before) }
        assertTrue("merged at sensor size: ${ui.lastMerge}", "sensor pixels" in ui.lastMerge)
        assertTrue("zoomed photo shows something else: $off", off < 14)
    }

    private var lastWide: android.net.Uri? = null

    /** Average brightness of 12 × 12 blocks of the middle 1/[zoom] of a photo. */
    private fun gridOf(uri: android.net.Uri, zoom: Float): List<Float> {
        if (zoom == 1f && lastWide == null) lastWide = uri
        val b = context.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it) }
        val w = b.width / zoom
        val h = b.height / zoom
        return List(144) { k ->
            var s = 0f
            for (j in 0 until 6) for (i in 0 until 6) {
                val p = b.getPixel(((b.width - w) / 2 + w * (k % 12 + (i + .5f) / 6) / 12).toInt(), ((b.height - h) / 2 + h * (k / 12 + (j + .5f) / 6) / 12).toInt())
                s += (((p shr 16) and 255) + ((p shr 8) and 255) * 2 + (p and 255)) / 144f
            }
            s
        }
    }

    /** Mean red, green, blue and mean colourfulness of a photo. */
    private fun colours(uri: android.net.Uri): List<Float> {
        val b = context.contentResolver.openInputStream(uri)!!.use { android.graphics.BitmapFactory.decodeStream(it) }
        val sums = FloatArray(4)
        for (j in 0 until 40) for (i in 0 until 40) {
            val p = b.getPixel((i * 2 + 1) * b.width / 80, (j * 2 + 1) * b.height / 80)
            val c = intArrayOf((p shr 16) and 255, (p shr 8) and 255, p and 255)
            for (k in 0 until 3) sums[k] += c[k] / 1600f
            sums[3] += (c.max() - c.min()) / 1600f
        }
        return sums.toList()
    }

    private fun rawCount(): Int = context.contentResolver.query(
        android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf("_id"), "_display_name LIKE '%.dng'", null, null,
    )?.use { it.count } ?: 0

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
        assertEquals("Photo", ui.mode.label)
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
        mode("Video")
        device.click(vf.centerX(), vf.centerY())
        waitFor("slider in video") { has(By.desc("Brightness")) }
        drag(-250)
        waitFor("brighter video") { ui.ev > 0 && engine.lastPreviewEv == ui.ev }
        shot("emu_brightness_video")
        mode("Photo")
        waitFor("mode change resets") { ui.ev == 0 && ui.focusPoint == null }
    }

    @Test fun nightPhoto() {
        mode("Night")
        shot("emu_night")
        val before = ui.lastUri
        shutter()
        waitFor("frames being taken", 20_000) { ui.capturing || ui.lastUri != before }
        SystemClock.sleep(150)
        capture("emu_night_shooting")
        waitFor("photo saved", 120_000) { ui.lastUri != before && !ui.capturing }
        note("night: ${ui.lastMerge}")
        assertTrue(ui.lastMerge, "at night" in ui.lastMerge)
        decode(ui.lastUri!!)
        mode("Photo")
    }

    /** The graphics chip must give the same picture as the processor. */
    @Test fun graphicsChipMatchesProcessor() {
        val w = 640
        val h = 480
        fun scene(light: Float, seed: Long) = io.github.purecam.camera.YuvFrame(w, h).apply {
            val r = java.util.Random(seed)
            for (j in 0 until h) for (i in 0 until w) {
                val v = (if (i < w / 2) 0.02f + 0.2f * ((i / 20 + j / 20) and 1) else 1.5f + 2f * ((i / 30) and 1)) * light
                y[j * w + i] = (io.github.purecam.camera.Curve.SRGB.fromLight(v) + r.nextInt(97) - 48).coerceIn(0, 4080).toShort()
            }
            for (c in u.indices) { u[c] = (1900 + r.nextInt(60)).toShort(); v[c] = (2150 + r.nextInt(60)).toShort() }
        }
        fun finish(): io.github.purecam.camera.Finish {
            val base = io.github.purecam.camera.FrameMerger(scene(1f, 1)).also { it.add(scene(1f, 2)) }.result()
            val dark = io.github.purecam.camera.FrameMerger(scene(0.125f, 3)).result()
            return io.github.purecam.camera.Finish(base, io.github.purecam.camera.Hdr.combine(base, dark, 8f)!!, 1f, 0.3f)
        }
        val a = IntArray(w * h)
        val b = IntArray(w * h)
        val ok = io.github.purecam.camera.GpuFinisher.render(finish()) { y0, n, px -> px.copyInto(a, y0 * w, 0, n * w) }
        note("graphics chip: ok=$ok problem=${io.github.purecam.camera.GpuFinisher.problem}")
        if (!ok) return // the app falls back to the processor
        io.github.purecam.camera.CpuFinisher.render(finish()) { y0, n, px -> synchronized(b) { px.copyInto(b, y0 * w, 0, n * w) } }
        var most = 0
        for (p in a.indices) for (s in intArrayOf(0, 8, 16)) most = maxOf(most, Math.abs(((a[p] shr s) and 255) - ((b[p] shr s) and 255)))
        note("graphics chip against processor: largest difference $most of 255")
        assertTrue("differs by $most", most <= 3)
    }

    @Test fun swipeChangesMode() {
        val vf = find(By.desc("Viewfinder")).visibleBounds
        device.swipe(vf.centerX() + 300, vf.centerY(), vf.centerX() - 300, vf.centerY(), 15)
        waitFor("portrait") { ui.mode.label == "Portrait" && ui.ready }
        device.click(vf.centerX(), vf.centerY())
        waitFor("focus ring") { ui.focusPoint != null }
        shot("emu_focus")
        device.swipe(vf.centerX() - 300, vf.centerY(), vf.centerX() + 300, vf.centerY(), 15)
        waitFor("photo") { ui.mode.label == "Photo" && ui.ready }
    }
}
