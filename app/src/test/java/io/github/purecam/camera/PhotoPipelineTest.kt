package io.github.purecam.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.min
import java.util.Random
import kotlin.math.abs
import kotlin.math.sqrt

class PhotoPipelineTest {
    private val iso = 50..3200
    private val ns = 50_000L..500_000_000L
    private val ms = 1_000_000L

    // ---------------------------------------------------------------- exposure

    @Test fun nightUsesLongerExposuresAndLessGain() {
        val now = Exposure(3200, 33 * ms)
        val e = ShotPlan.night(now, iso, ns, steady = true, zoom = 1f)
        assertTrue("$e", e.ns > now.ns && e.ns <= 240 * ms && e.iso <= 3200)
        assertEquals("a little brighter than the viewfinder", 1.6, e.light / now.light, 0.1)
        assertEquals("whole 50 Hz periods", 0L, e.ns % (10 * ms))
        assertTrue(ShotPlan.nightFrames(e) in 6..15)
    }

    @Test fun nightHoldsShorterWhenZoomedOrUnsteady() {
        val now = Exposure(1600, 33 * ms)
        val a = ShotPlan.night(now, iso, ns, steady = true, zoom = 1f)
        assertTrue(ShotPlan.night(now, iso, ns, steady = false, zoom = 1f).ns < a.ns)
        assertTrue(ShotPlan.night(now, iso, ns, steady = true, zoom = 3f).ns < a.ns)
    }

    @Test fun nightInDaylightDoesNotOverexpose() {
        val now = Exposure(50, 1 * ms)
        val e = ShotPlan.night(now, iso, ns, steady = true, zoom = 1f)
        assertTrue("$e", e.light / now.light < 1.7 && e.iso == 50)
    }

    @Test fun darkFrameIsThreeStopsDown() {
        val (e, ratio) = ShotPlan.dark(Exposure(100, 10 * ms), iso, ns)!!
        assertEquals(8f, ratio, 0.1f)
        assertEquals("gain goes down first, the exposure stays longer", 50, e.iso)
        // a lamp on 50 Hz mains needs a whole 10 ms pulse
        val (room, q) = ShotPlan.dark(Exposure(800, 30 * ms), iso, ns)!!
        assertEquals(10 * ms, room.ns)
        assertEquals(300, room.iso)
        assertEquals(8f, q, 0.1f)
        // at the shortest exposure the gain has to go down instead
        val (f, r) = ShotPlan.dark(Exposure(400, 60_000), iso, ns)!!
        assertEquals(50_000L, f.ns)
        assertEquals(8f, r, 0.3f)
        assertNull("nothing darker is possible", ShotPlan.dark(Exposure(50, 60_000), iso, ns))
    }

    @Test fun framesAreJudgedByTheirRealExposure() {
        assertEquals(ShotPlan.Kind.NORMAL, ShotPlan.kind(100.0, 104.0))
        assertEquals(ShotPlan.Kind.DARK, ShotPlan.kind(100.0, 12.5))
        assertEquals(ShotPlan.Kind.UNUSABLE, ShotPlan.kind(100.0, 55.0))
        assertEquals(ShotPlan.Kind.UNUSABLE, ShotPlan.kind(100.0, 200.0))
    }

    @Test fun nightHintDoesNotFlicker() {
        val between = Exposure(500, 33 * ms)
        assertTrue(ShotPlan.dim(between, already = true))
        assertFalse(ShotPlan.dim(between, already = false))
    }

    // ---------------------------------------------------------------- RAW

    private val w = 192
    private val h = 160
    private val black = 64
    private val white = 1023

    private fun format(colour: IntArray, toe: Float = 0.002f): RawFormat {
        val wb = floatArrayOf(2f, 1f, 1.6f)
        return RawFormat(
            w, h, colour, FloatArray(4) { black.toFloat() }, white.toFloat(), FloatArray(4) { wb[colour[it]] },
            floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), Curve(toe),
        )
    }

    /** [scene] gives red, green, blue light at a position. */
    private fun shoot(f: RawFormat, noise: Double = 0.0, seed: Long = 1, scene: (Int, Int) -> FloatArray): RawRows {
        val r = Random(seed)
        val data = Array(h) { j ->
            ShortArray(w) { i ->
                val k = (j and 1) * 2 + (i and 1)
                val v = scene(i, j)[f.colour[k]] / f.gain[k]
                (black + minOf(v, 1f) * (white - black) + r.nextGaussian() * noise).toInt().coerceIn(0, white).toShort()
            }
        }
        return RawRows { row, out -> data[row].copyInto(out) }
    }

    private fun rgb(f: Finish): Array<IntArray> {
        val out = Array(h) { IntArray(w) }
        CpuFinisher.render(f) { y0, rows, px -> for (j in 0 until rows) px.copyInto(out[y0 + j], 0, j * w, (j + 1) * w) }
        return out
    }

    private fun flat(y: Int, u: Int = 128, v: Int = 128) = YuvFrame(w, h).apply {
        this.y.fill((y * FP).toShort()); this.u.fill((u * FP).toShort()); this.v.fill((v * FP).toShort())
    }

    @Test fun rawColoursAreRightForEveryFilterLayout() {
        val light = floatArrayOf(0.5f, 0.2f, 0.1f)
        for (layout in listOf(intArrayOf(0, 1, 1, 2), intArrayOf(1, 0, 2, 1), intArrayOf(1, 2, 0, 1), intArrayOf(2, 1, 1, 0))) {
            val f = format(layout)
            val frame = RawDeveloper.develop(shoot(f) { _, _ -> light }, f)
            val px = rgb(Finish(FrameMerger(frame).result(), null, 0f, 0f))
            for ((j, i) in listOf(0 to 0, 80 to 90, 81 to 91, 159 to 191)) for (c in 0..2) {
                val got = (px[j][i] shr (16 - 8 * c)) and 255
                assertEquals("layout ${layout.toList()} at $i,$j channel $c", Curve.srgb(light[c]) * 255, got.toFloat(), 2f)
            }
        }
    }

    @Test fun darkNoiseDoesNotShiftBrightness() {
        val f = format(intArrayOf(0, 1, 1, 2), toe = 0.01f)
        val grey = floatArrayOf(0.01f, 0.01f, 0.01f)
        val m = FrameMerger(RawDeveloper.develop(shoot(f, 6.0, 1) { _, _ -> grey }, f))
        for (k in 2L..8L) m.add(RawDeveloper.develop(shoot(f, 6.0, k) { _, _ -> grey }, f))
        val px = rgb(Finish(m.result(), null, 1f, 0f))
        val green = px.sumOf { row -> row.sumOf { (it shr 8) and 255 } } / (w * h).toFloat()
        assertEquals(Curve.srgb(0.01f) * 255, green, 2.5f)
    }

    @Test fun rawIsRefusedWhenItShowsSomethingElse() {
        val f = format(intArrayOf(0, 1, 1, 2))
        val scene = { i: Int, j: Int -> FloatArray(3) { 0.05f + 0.4f * i / w } }
        val raw = RawDeveloper.develop(shoot(f, scene = scene), f)
        val same = YuvFrame(w, h).apply {
            for (j in 0 until h) for (i in 0 until w) y[j * w + i] = Curve.SRGB.fromLight(scene(i, j)[0] * 1.2f).toShort()
            u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
        }
        val gain = RawDeveloper.compare(RawDeveloper.patches(raw), RawDeveloper.patches(same))!!
        gain.forEach { assertEquals(1.2f, it, 0.05f) }
        val mirrored = YuvFrame(w, h).apply {
            for (j in 0 until h) for (i in 0 until w) y[j * w + i] = same.y[j * w + w - 1 - i]
            u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
        }
        assertNull(RawDeveloper.compare(RawDeveloper.patches(raw), RawDeveloper.patches(mirrored)))
    }

    // ---------------------------------------------------------------- HDR

    /** Left half: a dim room. Right half: a window [stops] times brighter than white, with a pattern in it. */
    private fun window(exposure: Float) = YuvFrame(w, h).apply {
        val r = Random(3)
        for (j in 0 until h) for (i in 0 until w) {
            val light = if (i < w / 2) 0.05f + 0.1f * ((i / 8 + j / 8) and 1) else if ((i / 16 + j / 16) and 1 == 0) 2f else 5f
            y[j * w + i] = (Curve.SRGB.fromLight(light * exposure) + r.nextInt(17) - 8).coerceIn(0, Curve.WHITE).toShort()
        }
        u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
    }

    @Test fun burntWindowGetsItsDetailBack() {
        val base = FrameMerger(window(1f)).result()
        assertTrue(Hdr.burnt(base) > 0.4f)
        val hdr = Hdr.combine(base, FrameMerger(window(1 / 8f)).result(), 8f)
        assertNotNull(hdr)
        assertEquals("exposure ratio", 8f, hdr!!.k, 1f)
        val px = rgb(Finish(base, hdr, 0f, 0f))
        val a = (px[72][w / 2 + 40] shr 8) and 255
        val b = (px[72][w / 2 + 56] shr 8) and 255
        assertTrue("window pattern visible again: $a and $b", abs(a - b) > 12)
        assertTrue("window still brighter than the room", minOf(a, b) > ((px[72][20] shr 8) and 255) + 40)
    }

    /** 0..1, different for each patch of a wall. A regular pattern could be matched one patch off. */
    private fun patch(a: Int, b: Int) = ((a * 73856093) xor (b * 19349663)).let { (it xor (it ushr 9)) and 255 } / 255f

    /** A room with a burnt lamp; [help] is what the phone did to the brightness of a picture, by place. */
    private fun room(exposure: Float, shift: Int = 0, power: Float = 1.3f, help: (Int, Int) -> Float = { _, _ -> 1f }) = YuvFrame(w, h).apply {
        for (j in 0 until h) for (i in 0 until w) {
            val x = i + shift
            val lamp = if (j in h / 5..h / 4 && x in w / 4..w * 3 / 4) power else 0f
            val glow = 2.2f * kotlin.math.exp(-((j - h * 0.22f) / (h * 0.12f)).let { it * it })
            val light = lamp + glow + 0.15f + 0.3f * patch((x + 80) / 8, j / 8)
            y[j * w + i] = Curve.SRGB.fromLight(light * exposure * help(i, j)).coerceIn(0, Curve.WHITE).toShort()
        }
        u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
    }

    /** Whatever the phone or a pulsing lamp does to the darker frames, the light around the lamp comes back, and evenly. */
    @Test fun lampsDontBloom() {
        fun finished(dark: YuvFrame, power: Float = 1.3f): IntArray {
            val base = FrameMerger(room(1f, power = power)).result()
            val hdr = Hdr.combine(base, FrameMerger(dark).result(), 8f)
            assertNotNull("dark frames used: ${Hdr.why}", hdr)
            val out = IntArray(w * h)
            CpuFinisher.render(Finish(base, hdr, 1f, 0f)) { y0, n, px -> System.arraycopy(px, 0, out, y0 * w, n * w) }
            return out
        }
        fun g(a: IntArray, j: Int) = (w / 3 until w * 2 / 3).map { (a[j * w + it] shr 8) and 255 }.average()
        val plain = finished(room(1 / 8f))
        val cases = mapOf(
            "brightened everywhere" to finished(room(1 / 8f) { _, _ -> 1.9f }),
            "brightened on one side" to finished(room(1 / 8f) { i, _ -> 1f + 0.9f * i / w }),
            "lamp pulses" to finished(room(1 / 8f) { _, j -> 1f + 0.4f * kotlin.math.sin(j * 7f / h) }),
            "hand moved" to finished(room(1 / 8f, shift = 5)),
        )
        // well beside the lamp, where the normal frames are pure white
        val beside = (h * 0.30f).toInt()
        assertTrue("burnt in the normal frames", room(1f).y[beside * w + w / 2] >= Curve.WHITE - 1)
        assertTrue("glow isn't white: ${g(plain, beside)}", g(plain, beside) < 245)
        // so bright that the tube itself is burnt in the dark frames too: the wall beside it still has to come back
        val glaring = finished(room(1 / 8f, power = 7f) { _, _ -> 1.9f }, 7f)
        assertTrue("glaring lamp: ${g(glaring, beside)}", g(glaring, beside) < 245)
        // inside a burnt patch a fast pulse can't be measured, only estimated from its edge; still no bloom
        val fast = finished(room(1 / 8f) { _, j -> 1f + 0.4f * kotlin.math.sin(j * 15f / h) })
        assertTrue("fast pulse: ${g(fast, beside)}", g(fast, beside) in 190.0..245.0)
        for ((name, a) in cases) for (j in listOf(beside, (h * 0.33f).toInt(), h / 2, h * 3 / 4)) assertEquals("$name, row $j", g(plain, j), g(a, j), 14.0)
    }

    /** Dark frames that show something else are left out. */
    @Test fun strangeDarkFramesAreRefused() {
        val base = FrameMerger(room(1f)).result()
        val r = Random(4)
        val other = room(1 / 8f).apply { for (b in 0 until h / 16) for (a in 0 until w / 16) { val f = 0.3f + 2.2f * r.nextFloat(); for (j in 0 until 16) for (i in 0 until 16) { val p = (b * 16 + j) * w + a * 16 + i; y[p] = (y[p] * f).toInt().coerceAtMost(Curve.WHITE).toShort() } } }
        assertNull(Hdr.combine(base, FrameMerger(other).result(), 8f))
        assertNotNull(Hdr.why)
    }

    /** Leaves in the wind, and a hand that moved: no shadows, ghosts or grey edges in the bright sky behind. */
    @Test fun movingThingsLeaveTheSkyAlone() {
        fun scene(exposure: Float, sway: Int, shift: Int) = YuvFrame(w, h).apply {
            val r = Random(6)
            val light = FloatArray(w * h) { p -> if (p / w < h / 2) 2f else if (((p % w + shift) / 8 + p / w / 8) and 1 == 0) 0.15f else 0.3f }
            repeat(60) { val x = w / 4 + r.nextInt(w / 4); val y = h / 8 + r.nextInt(h / 4); for (j in y until y + 7) for (i in x + sway + shift until x + sway + shift + 7) if (i in 0 until w) light[j * w + i] = 0.08f }
            for (p in light.indices) y[p] = Curve.SRGB.fromLight(min(1f, light[p] * exposure)).toShort()
            u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
        }
        val base = FrameMerger(scene(1f, 0, 0)).result()
        fun sky(sway: Int, shift: Int): List<Int> {
            val hdr = Hdr.combine(base, FrameMerger(scene(1 / 8f, sway, shift)).result(), 8f)
            assertNotNull(Hdr.why, hdr)
            val out = IntArray(w * h)
            CpuFinisher.render(Finish(base, hdr, 0f, 0f)) { y0, n, px -> System.arraycopy(px, 0, out, y0 * w, n * w) }
            return (0 until w * (h / 2 - 12)).filter { base.y[it] >= Curve.WHITE - 1 }.map { (out[it] shr 8) and 255 }.sorted()
        }
        for ((sway, shift) in listOf(0 to 0, 10 to 0, 10 to 6, -12 to -6)) {
            val g = sky(sway, shift)
            assertTrue("sway $sway, shift $shift: sky from ${g[g.size / 200]} to ${g[g.size - 1 - g.size / 200]}", g[g.size - 1 - g.size / 200] - g[g.size / 200] < 16)
        }
    }

    /** A plain patch beside the sky that changed between the frames, both ways: it must not tint the sky around it. */
    @Test fun aChangedPatchCastsNoShadow() {
        fun scene(exposure: Float, patch: Float) = YuvFrame(w, h).apply {
            for (j in 0 until h) for (i in 0 until w) {
                val light = if (i in 40 until 72 && j in 48 until 80) patch else if (j < h / 2) 2f else 0.15f + 0.3f * patch((i + 80) / 8, j / 8)
                y[j * w + i] = Curve.SRGB.fromLight(min(1f, light * exposure)).toShort()
            }
            u.fill((128 * FP).toShort()); v.fill((128 * FP).toShort())
        }
        for ((before, after) in listOf(0.3f to 0.62f, 0.62f to 0.3f)) {
            val base = FrameMerger(scene(1f, before)).result()
            val hdr = Hdr.combine(base, FrameMerger(scene(1 / 8f, after)).result(), 8f)
            assertNotNull(Hdr.why, hdr)
            val out = IntArray(w * h)
            CpuFinisher.render(Finish(base, hdr, 0f, 0f)) { y0, n, px -> System.arraycopy(px, 0, out, y0 * w, n * w) }
            val g = (0 until w * (h / 2 - 8)).filter { it % w !in 32 until 80 || it / w < 40 }.map { (out[it] shr 8) and 255 }
            assertTrue("$before to $after: sky from ${g.min()} to ${g.max()}", g.max() - g.min() < 10)
        }
    }

    /** One colour burnt out: if the block's ratio is a little off, the pixel's other colours put it right. */
    @Test fun restoredColoursKeepTheirHue() {
        // true light 0.5 0.6 1.3; the dark frames came out 20% too bright
        val f = Hdr.fit(0.5f, 0.6f, 1f, 0.6f, 0.72f, 1.56f, 0f, 0f, 1f)
        assertEquals(1.3f, 1.56f * f, 0.05f)
        // nothing left to compare with: the block's ratio stands
        assertEquals(1f, Hdr.fit(1f, 1f, 1f, 2f, 2f, 2f, 1f, 1f, 1f), 0.001f)
    }

    /** Only red is lost in a bright orange: it must come back orange, not pink. */
    @Test fun orangeStaysOrange() {
        fun cloth(exposure: Float) = YuvFrame(w, h).apply {
            val r = Curve.SRGB.fromLight(min(1f, 1.5f * exposure)); val g = Curve.SRGB.fromLight(0.5f * exposure); val b = Curve.SRGB.fromLight(0.06f * exposure)
            val l = 0.299f * r + 0.587f * g + 0.114f * b
            y.fill(l.toInt().toShort()); u.fill(((b - l) * 0.564f + 128 * FP).toInt().toShort()); v.fill(((r - l) * 0.713f + 128 * FP).toInt().toShort())
            for (j in h * 2 / 3 until h) for (i in 0 until w) { y[j * w + i] = Curve.SRGB.fromLight(0.2f * exposure).toInt().toShort(); u[(j / 2) * (w / 2) + i / 2] = (128 * FP).toShort(); v[(j / 2) * (w / 2) + i / 2] = (128 * FP).toShort() }
        }
        val base = FrameMerger(cloth(1f)).result()
        val hdr = Hdr.combine(base, FrameMerger(cloth(1 / 8f)).result(), 8f) ?: return
        var c = 0
        CpuFinisher.render(Finish(base, hdr, 1f, 0f)) { y0, n, px -> if (h / 3 in y0 until y0 + n) c = px[(h / 3 - y0) * w + w / 2] }
        val r = (c shr 16) and 255; val g = (c shr 8) and 255; val b = c and 255
        assertTrue("orange: $r $g $b", r > g + 50 && g > b + 50)
    }

    // ---------------------------------------------------------------- digital zoom

    @Test fun zoomRegionIsTheMiddle() {
        for (z in listOf(1f, 1.2f, 2f, 4.4f, 10f)) for ((a, b) in listOf(4000 to 3000, 4032 to 3024, 3264 to 2448)) {
            val r = Region.of(a, b, z)
            assertEquals("width at $z", a / z, r.iw.toFloat(), 2f)
            assertEquals("centre x at $z", a / 2f, r.x + r.left + r.iw / 2f, 2f)
            assertEquals("centre y at $z", b / 2f, r.y + r.top + r.ih / 2f, 2f)
            assertTrue(r.x >= 0 && r.y >= 0 && r.x + r.w <= a && r.y + r.h <= b)
            assertTrue(r.left + r.iw <= r.w && r.top + r.ih <= r.h)
            for (even in listOf(r.x, r.y, r.w, r.h)) assertEquals(0, even and 1)
        }
    }

    @Test fun enlargingKeepsPositionsAndAddsNoRims() {
        val sw = 100
        val src = IntArray(sw * 80) { i -> val g = if (i % sw < 50) 40 else 200; (255 shl 24) or (g shl 16) or (g shl 8) or g }
        val r = Region(0, 0, sw, 80, 10, 10, 80, 60)
        val out = IntArray(240 * 180)
        Enlarge.draw(src, sw, r, 240, 180) { y0, rows, px -> System.arraycopy(px, 0, out, y0 * 240, rows * 240) }
        val row = out.copyOfRange(90 * 240, 91 * 240).map { it and 255 }
        assertEquals("edge stays in place", 120, row.indexOfFirst { it > 120 })
        assertTrue("no bright or dark rim: ${row.min()} ${row.max()}", row.min() == 40 && row.max() == 200)
    }

    @Test fun nothingChangesWithoutBurntHighlights() {
        val base = FrameMerger(flat(120)).result()
        assertTrue(Hdr.burnt(base) < Hdr.WORTH_IT)
        assertNull(Hdr.combine(base, FrameMerger(flat(45)).result(), 8f))
    }

    @Test fun toneKeepsTheOrderOfBrightness() {
        for (press in listOf(0f, 0.5f, 1f)) for (lift in listOf(0f, 0.9f)) {
            var last = -100f
            for (k in -120..50) {
                val t = Hdr.tone(k / 10f, press, lift)
                assertTrue("$press $lift ${k / 10f}", t > last)
                last = t
            }
        }
        assertTrue("fits on the screen", Hdr.tone(4f, 1f, 0f) < 0f)
    }

    @Test fun curvesAreInverses() {
        for (toe in listOf(0f, 0.001f, 0.03f)) for (x in listOf(0f, 0.001f, 0.02f, 0.2f, 0.7f, 1f)) {
            val c = Curve(toe)
            assertEquals(x, c.light(c.fromLight(x).toFloat()), 0.0006f + x * 0.002f)
        }
        assertTrue(sqrt(1f) == 1f && Curve(0.01f).fromLight(-0.005f) < 0)
    }

    @Test fun mergingManyFramesStaysInRange() {
        val m = FrameMerger(flat(255))
        repeat(14) { m.add(flat(255)) }
        assertEquals(15, m.frames)
        assertEquals(15f, m.averageFrames(), 0.01f)
        val r = m.result()
        assertTrue(r.y.all { it == (255 * FP).toShort() })
    }
}
