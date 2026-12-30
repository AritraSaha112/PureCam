package io.github.purecam

import android.Manifest
import android.content.ContentUris
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import io.github.purecam.camera.CameraEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import java.io.File
import kotlin.math.abs

/** Drives the real app on an emulator through what is on screen. */
abstract class Harness {
    @get:Rule val permissions: GrantPermissionRule =
        GrantPermissionRule.grant(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

    private val inst = InstrumentationRegistry.getInstrumentation()
    val device: UiDevice = UiDevice.getInstance(inst)
    val context = inst.targetContext
    val app get() = context.applicationContext as PureCamApp
    val engine: CameraEngine get() = app.engine
    val ui get() = engine.ui
    private val tag = InstrumentationRegistry.getArguments().getString("tag") ?: ""
    private val dir = File(context.getExternalFilesDir(null), "shots").apply { mkdirs() }
    private var scenario: ActivityScenario<MainActivity>? = null

    fun note(text: String) {
        Log.i("PureCamTest", text)
        File(dir, "notes$tag.txt").appendText(text + "\n")
    }

    fun launch() {
        Configurator.getInstance().waitForIdleTimeout = 500
        scenario = ActivityScenario.launch(MainActivity::class.java)
        waitFor("camera ready") { ui.ready }
        SystemClock.sleep(800)
    }

    fun close() {
        scenario?.close()
        scenario = null
    }

    fun <T> onMain(block: () -> T): T {
        var out: T? = null
        inst.runOnMainSync { out = block() }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    fun waitFor(what: String, timeoutMs: Long = 20_000, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + timeoutMs
        while (!condition()) {
            val said = ui.message?.text
            assertTrue("while waiting for $what the app said: $said", said == null || "not saved" !in said)
            assertTrue("timed out waiting for $what", SystemClock.uptimeMillis() < end)
            SystemClock.sleep(50)
        }
    }

    /** A slow emulator can put up another app's "isn't responding" dialog. Ours must still fail the test. */
    private fun dismissForeignDialog() {
        val title = device.findObject(By.textContains("isn't responding")) ?: return
        assertTrue("PureCam stopped responding", !title.text.contains("PureCam"))
        note("dismissed a system dialog: ${title.text}")
        device.findObject(By.res("android", "aerr_wait"))?.click()
        SystemClock.sleep(500)
    }

    fun find(selector: BySelector): UiObject2 {
        dismissForeignDialog()
        var o = device.wait(Until.findObject(selector), 10_000)
        if (o == null) {
            dismissForeignDialog()
            o = device.wait(Until.findObject(selector), 5_000)
        }
        assertNotNull("not on screen: $selector", o)
        return o
    }

    /** The zoom area swaps between buttons and dial, so an element can go stale between find and use. */
    fun bounds(desc: String): android.graphics.Rect {
        repeat(5) {
            runCatching { return find(By.desc(desc)).visibleBounds }
            SystemClock.sleep(500)
        }
        return find(By.desc(desc)).visibleBounds
    }

    fun has(selector: BySelector) = device.hasObject(selector)
    /** The screen can change between finding and clicking (dial to buttons), so try again if it does. */
    fun tapDesc(desc: String) {
        try {
            find(By.desc(desc)).click()
        } catch (e: androidx.test.uiautomator.StaleObjectException) {
            SystemClock.sleep(1500)
            find(By.desc(desc)).click()
        }
        SystemClock.sleep(250)
    }
    fun tapText(text: String) { find(By.text(text)).click(); SystemClock.sleep(250) }
    /** Taps a card of the open look strip, scrolling to it if needed. The cards redraw all the time, so elements go stale. */
    fun tapLook(title: String) {
        val names = io.github.purecam.camera.Look.entries.map { it.title }
        fun cards(name: String) = runCatching { device.findObjects(By.text(name)).map { it.visibleBounds } }.getOrDefault(emptyList())
            .filter { it.centerY() > device.displayHeight / 3 }
        repeat(14) { k ->
            cards(title).firstOrNull()?.let { device.click(it.centerX(), it.centerY()); SystemClock.sleep(400); return }
            val y = names.firstNotNullOfOrNull { cards(it).firstOrNull() }?.centerY()
            if (y != null) {
                val (from, to) = if (k < 7) 0.3 to 0.8 else 0.8 to 0.3
                device.swipe((device.displayWidth * from).toInt(), y, (device.displayWidth * to).toInt(), y, 20)
            }
            SystemClock.sleep(600)
        }
        throw AssertionError("look not found: $title")
    }
    fun shot(name: String) { SystemClock.sleep(350); dismissForeignDialog(); capture(name) }

    /** A screenshot right now, for states that do not last. */
    fun capture(name: String) { device.takeScreenshot(File(dir, "$name$tag.png")) }

    /** Taps a zoom button and checks what the camera was actually asked for. */
    fun zoom(label: String, z: Float) {
        tapDesc("Zoom $label")
        expectZoom(z)
    }

    /** [z] relative to the 1× lens. Camera "0" is asked for z itself, the stand-in ultra-wide for z / 0.5. */
    fun expectZoom(z: Float, ultraWideRatio: Float? = null) {
        val request = if (ultraWideRatio != null && z < 1f) z / ultraWideRatio else z
        waitFor("zoom $z (UI ${ui.zoom}, asked ${engine.lastPreviewZoom} of camera ${engine.openCameraId})", 8_000) {
            ui.ready && abs(ui.zoom - z) < 0.01f && abs(engine.lastPreviewZoom - request) < 0.01f &&
                (ultraWideRatio == null || engine.openCameraId == if (z < 1f) "1" else "0")
        }
        note("zoom ${z}x -> camera ${engine.openCameraId} asked ${engine.lastPreviewZoom}")
    }

    fun mode(name: String) {
        tapText(name)
        waitFor("mode $name") { ui.mode.label == name && ui.ready }
        SystemClock.sleep(900)
    }

    fun shutter(desc: String = "Take photo") = tapDesc(desc)

    /** Presses the shutter and returns the file once it is saved. */
    fun takePhoto(): Uri {
        val before = ui.lastUri
        waitFor("shutter free") { ui.ready && !ui.capturing }
        val start = SystemClock.uptimeMillis()
        shutter()
        waitFor("photo saved", 90_000) { ui.lastUri != before && !ui.capturing }
        note("photo (${ui.mode}, ${ui.look}) saved after ${SystemClock.uptimeMillis() - start} ms; ${ui.lastMerge}")
        return ui.lastUri!!
    }

    /** Decodes the saved JPEG and returns width to height. */
    fun decode(uri: Uri): Pair<Int, Int> {
        val o = BitmapFactory.Options().apply { inSampleSize = 1 }
        val bmp = context.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, o) }
        assertNotNull("saved file does not decode: $uri", bmp)
        return bmp!!.width to bmp.height
    }

    fun imageCount(): Int = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), null, null, null,
    )!!.use { it.count }

    fun newestImage(): Uri = context.contentResolver.query(
        MediaStore.Images.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.MediaColumns._ID), null, null, "${MediaStore.MediaColumns._ID} DESC",
    )!!.use { it.moveToFirst(); ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, it.getLong(0)) }

    fun background(ms: Long) {
        device.pressHome()
        SystemClock.sleep(ms)
    }

    fun foreground() {
        device.executeShellCommand("am start -n ${context.packageName}/.MainActivity")
        waitFor("camera ready again") { ui.ready }
        SystemClock.sleep(800)
    }

    fun assertNear(expected: Float, actual: Float) = assertEquals(expected, actual, 0.01f)
}
