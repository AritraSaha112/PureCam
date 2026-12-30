package io.github.purecam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrightnessTest {
    private val samsung = -20..20 // steps of 0.1 EV

    @Test fun limitsNeverExceedTheCamera() {
        assertEquals(-2f..2f, Brightness.limits(samsung, 0.1f))
        assertEquals(-1f..1f, Brightness.limits(-2..2, 0.5f))
        assertFalse(Brightness.available(0..0, 1f))
    }

    @Test fun stopsBecomeCameraSteps() {
        assertEquals(10, Brightness.steps(1f, samsung, 0.1f))
        assertEquals(-3, Brightness.steps(-1f, -6..6, 1 / 3f))
        assertEquals(20, Brightness.steps(9f, samsung, 0.1f))
        assertEquals(0, Brightness.steps(0.1f, samsung, 0.1f))
    }

    @Test fun upIsBrighterHoweverThePhoneIsHeld() {
        assertTrue(Brightness.along(0f, -50f, 0) > 0)
        assertTrue(Brightness.along(50f, 0f, 90) > 0)
        assertTrue(Brightness.along(0f, 50f, 180) > 0)
        assertTrue(Brightness.along(-50f, 0f, 270) > 0)
        assertTrue(Brightness.along(-50f, 0f, -90) > 0)
        assertTrue(Brightness.along(50f, 0f, 450) > 0)
    }

    @Test fun sliderIsAlwaysFullyInsideThePicture() {
        val w = 1080f; val h = 1440f; val halfL = 250f; val halfW = 60f; val bottom = 200f
        for (r in listOf(0, 90, 180, 270)) for (i in 0..20) for (j in 0..20) {
            val (x, y) = Brightness.place(w * i / 20, h * j / 20, w, h, r, 160f, halfL, halfW, bottom)
            val hx = if (r % 180 == 0) halfW else halfL
            val hy = if (r % 180 == 0) halfL else halfW
            assertTrue("$r $i $j: $x,$y", x - hx >= 0 && x + hx <= w && y - hy >= 0 && y + hy <= h - bottom)
        }
        assertEquals(700f to 600f, Brightness.place(540f, 600f, w, h, 0, 160f, halfL, halfW, bottom))
        assertEquals(840f to 600f, Brightness.place(1000f, 600f, w, h, 0, 160f, halfL, halfW, bottom))
    }

    @Test fun aChosenBrightnessIsNotLostTooSoon() {
        assertNull(Brightness.holdMs(adjusted = true, video = true))
        assertTrue(Brightness.holdMs(true, false)!! > Brightness.holdMs(false, false)!!)
    }
}
