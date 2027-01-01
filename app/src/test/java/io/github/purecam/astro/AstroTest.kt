package io.github.purecam.astro

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.sin

class AstroTest {
    private val lat = 22.9
    private val lon = 88.5

    // ---------------------------------------------------------------- the sky; reference values from PyEphem

    @Test fun positionsMatchAnEphemeris() {
        // time, Sun ra dec, Moon ra dec, lit share, Orion Nebula height and direction seen from West Bengal
        val truth = listOf(
            listOf(1798725000.0, 280.758, -23.069, 196.054, -11.573, 0.420, 35.131, 114.929),
            listOf(1799000000.0, 284.268, -22.790, 235.153, -24.848, 0.145, 55.167, 218.281),
            listOf(1810000000.0, 47.735, 17.787, 114.237, 23.593, 0.266, -11.612, 90.973),
            listOf(1786000000.0, 136.324, 16.667, 42.396, 21.651, 0.479, 19.793, 254.931),
        )
        for (r in truth) {
            val t = (r[0] * 1000).toLong()
            val s = Sky.sun(t)
            val m = Sky.moon(t)
            val o = Sky.spot(Sky.today(Place(83.8187, -5.3897), t), lat, lon, t)
            assertTrue("sun", Sky.apart(s, Place(r[1], r[2])) < 0.05)
            assertTrue("moon", Sky.apart(m, Place(r[3], r[4])) < 0.4)
            assertEquals("moonlight", r[5], Sky.moonlight(t), 0.01)
            assertEquals("height", r[6], o.alt, 0.05)
            assertEquals("direction", r[7], o.az, 0.05)
        }
        // new moon on 7 January 2027, 20:24 UTC
        assertEquals(1799353440.0, Sky.nextNewMoon(1798725000000) / 1000.0, 3 * 3600.0)
    }

    @Test fun theNightIsTheComingOne() {
        val day = 24 * Sky.HOUR
        for (h in 0 until 24) {
            val now = 1798725000000 + h * Sky.HOUR
            val n = Night(lat, lon, now)
            assertTrue("hour $h: not over yet", n.end!! >= now)
            assertTrue("hour $h: not a day too late", n.start!! < now + day)
            assertEquals("hour $h: about 10.5 hours long", 10.5, (n.end!! - n.start!!) / Sky.HOUR.toDouble(), 0.7)
        }
        // no real night in Stockholm in June
        assertTrue(Night(59.3, 18.1, 1782000000000).twilight)
    }

    @Test fun ratingsMakeSense() {
        val all = DeepSky.parse(File("src/main/assets/deepsky.csv").readText())
        assertTrue(all.size > 300)
        assertTrue("every position is on the sky", all.all { it.place.ra in 0.0..360.0 && it.place.dec in -90.0..90.0 && it.major > 0 })
        assertEquals("no object twice", all.size, all.map { it.id }.toSet().size)
        val now = 1798725000000
        val guide = Guide(all, Optics())
        fun rate(bortle: Int) = guide.tonight(lat, lon, now, bortle, Night(lat, lon, now)).associateBy { it.target.id }
        val country = rate(4)
        for (id in listOf("M42", "M45", "M31")) assertEquals(id, Chance.EASY, country[id]?.best)
        assertTrue("whirlpool galaxy is no easy target for a 3 mm lens", country["M51"]?.best != Chance.EASY)
        assertTrue("never rises here", "NGC 292" !in country)
        assertTrue("a city hides things", rate(8).values.count { it.best <= Chance.GOOD } < country.values.count { it.best <= Chance.GOOD } * 0.8)
    }

    @Test fun finderPointsTheRightWay() {
        // phone upright, looking north at the horizon: right is east, up is up, the screen faces south
        val r = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 1f, 0f)
        val ahead = Finder.aim(r, Spot(0.0, 0.0), 1f, 0f)
        assertTrue(ahead.ahead && abs(ahead.x) < 0.01 && abs(ahead.y) < 0.01 && ahead.off < 0.5)
        val right = Finder.aim(r, Spot(0.0, 20.0), 1f, 0f)
        assertTrue("east is to the right", right.x > 0.3 && abs(right.turn - 90) < 1)
        val up = Finder.aim(r, Spot(20.0, 0.0), 1f, 0f)
        assertTrue("higher is up", up.y > 0.3 && abs(up.turn) < 1)
        val behind = Finder.aim(r, Spot(10.0, 180.0), 1f, 0f)
        assertTrue(!behind.ahead && behind.off > 160)
    }

    // ---------------------------------------------------------------- stacking

    private val w = 800
    private val h = 600

    /** A turning star field with noise; frame [k] can carry a satellite. */
    private inner class Heaven(seed: Long) {
        private val r = Random(seed)
        val x = DoubleArray(160) { 20 + r.nextDouble() * (w - 40) }
        val y = DoubleArray(160) { 20 + r.nextDouble() * (h - 40) }
        val light = DoubleArray(160) { 1500 + 30000 * Math.pow(r.nextDouble(), 4.0) }

        fun place(i: Int, k: Int): Pair<Double, Double> {
            val a = k * 0.0008
            val dx = x[i] - 300
            val dy = y[i] + 200
            val jolt = if (k >= 12) 37.4 else 0.0
            return (300 + dx * cos(a) - dy * sin(a) + jolt) to (-200 + dx * sin(a) + dy * cos(a) - jolt / 2)
        }

        fun frame(k: Int, satellite: Boolean): Mosaic {
            val n = Random(100L + k)
            val v = DoubleArray(w * h) { 400 + 100.0 * (it / w) / h + n.nextGaussian() * 60 }
            for (i in x.indices) {
                val (px, py) = place(i, k)
                for (j in (py - 5).toInt()..(py + 5).toInt()) for (q in (px - 5).toInt()..(px + 5).toInt()) {
                    if (q !in 0 until w || j !in 0 until h) continue
                    v[j * w + q] += light[i] / 9 * exp(-((q - px) * (q - px) + (j - py) * (j - py)) / 2.6)
                }
            }
            if (satellite) for (q in 50 until 750) for (d in 0..2) v[(100 + q / 2 + d) * w + q] += 6000.0
            return Mosaic(w, h, intArrayOf(0, 1, 1, 2), ShortArray(w * h) { v[it].toInt().coerceIn(-16000, 32000).toShort() })
        }
    }

    @Test fun starsAreFoundWhereTheyAre() {
        val sky = Heaven(1)
        val f = StarFinder.find(sky.frame(0, true))
        assertTrue("found ${f.stars.size}", f.stars.size > 85) // about 100 of the 160 are bright enough
        val real = f.stars.count { s -> sky.x.indices.any { hypot(sky.x[it] - s.x, sky.y[it] - s.y) < 1.0 } }
        assertTrue("$real of ${f.stars.size} are real, the satellite is not a star", real > f.stars.size * 0.93)
    }

    @Test fun aTurningAndJoltedSkyIsFollowed() {
        val sky = Heaven(2)
        val t = Tracker(StarFinder.find(sky.frame(0, false)), w, h)
        for (k in 1 until 24) {
            val m = t.follow(StarFinder.find(sky.frame(k, false)), k)
            assertNotNull("frame $k", m)
            for (i in 0 until 40) {
                val (px, py) = sky.place(i, k)
                val e = hypot(m!!.map.x(sky.x[i], sky.y[i]) - px, m.map.y(sky.x[i], sky.y[i]) - py)
                assertTrue("frame $k star $i is off by $e", e < 0.6)
            }
        }
        // a frame of nothing but noise is refused
        val empty = Mosaic(w, h, intArrayOf(0, 1, 1, 2), Random(9).let { r -> ShortArray(w * h) { (400 + r.nextGaussian() * 60).toInt().toShort() } })
        assertEquals(null, t.follow(StarFinder.find(empty), 24))
    }

    private val bayer = intArrayOf(0, 1, 1, 2)

    /** Runs frames through batches the way the app does. [lens]: what reaches the sensor at a place, for each colour. */
    private fun stacked(frames: Int, satellites: Set<Int>, step: Int, sky: Heaven = Heaven(3), lens: (Int, Int, Int) -> Float = { _, _, _ -> 1f }): Pair<Run, Triple<IntArray, Int, Int>> {
        val run = Run(w, h, step, bayer)
        for (from in 0 until frames step 10) {
            val raw = (from until minOf(frames, from + 10)).map { k ->
                val m = sky.frame(k, k in satellites)
                ShortArray(w * h) { p -> (64 + m.px[p] * lens(p % w, p / w, bayer[(p / w and 1) * 2 + (p % w and 1)]) * 959 / 16000f + 0.5f).toInt().coerceIn(0, 1023).toShort() }
            }
            run.batch(IntArray(raw.size) { from + it }, { k, y0, rows, out -> System.arraycopy(raw[k], y0 * w, out, 0, rows * w) }, FloatArray(4) { 64f }, 1023f, null, raw.size * 10f)
        }
        val d = run.stack!!.develop(run.stars)
        val out = IntArray(d.w * d.h)
        d.draw { y0, rows, px -> System.arraycopy(px, 0, out, y0 * d.w, rows * d.w) }
        return run to Triple(out, d.w, d.h)
    }

    /** Middle brightness of each colour in 12 × 9 blocks, without the stars. */
    private fun blocks(p: Triple<IntArray, Int, Int>): List<IntArray> = List(108) { k ->
        val (px, pw, ph) = p
        IntArray(3) { c ->
            val v = ArrayList<Int>()
            for (j in 0 until 30) for (i in 0 until 30) v += (px[(ph * (k / 12 * 30 + j) / 270) * pw + pw * (k % 12 * 30 + i) / 360] shr (16 - 8 * c)) and 255
            v.sorted()[450]
        }
    }

    private fun corner(x: Int, y: Int, c: Int): Float {
        val r = ((x - w / 2f) * (x - w / 2f) + (y - h / 2f) * (y - h / 2f)) / (w * w / 4f + h * h / 4f)
        return floatArrayOf(1 / (1 + 1.5f * r + 1.5f * r * r), 0.9f / (1 + 1.15f * r + 1.1f * r * r), 0.8f / (1 + 1.4f * r + 1.25f * r * r))[c]
    }

    /** Lenses darken towards the corners, each colour differently. That once came out as coloured rings. */
    @Test fun noRingsFromTheLens() {
        val b = blocks(stacked(20, emptySet(), 1, lens = ::corner).second)
        for (c in 0 until 3) assertTrue("colour $c from ${b.minOf { it[c] }} to ${b.maxOf { it[c] }}", b.maxOf { it[c] } - b.minOf { it[c] } <= 16)
        assertTrue("no tint", b.all { it.max() - it.min() <= 16 })
        assertTrue("the sky is dark, not black", b.all { it.average() in 12.0..60.0 })
    }

    /** A glow over the horizon and trees in front of it must not upset the rest of the sky. */
    @Test fun treesAndHorizonGlow() {
        fun lens(x: Int, y: Int, c: Int): Float {
            val tree = y > h * 0.84 && (x / 40) % 3 == 0
            return if (tree) 0.02f else corner(x, y, c) * (1 + 5 * exp((y - h) / 90f))
        }
        val b = blocks(stacked(20, emptySet(), 1, lens = ::lens).second).take(72)
        for (c in 0 until 3) assertTrue("colour $c from ${b.minOf { it[c] }} to ${b.maxOf { it[c] }}", b.maxOf { it[c] } - b.minOf { it[c] } <= 22)
    }

    /** Warm pixels stay put while the stars move on: they are found in a batch and don't leave coloured dots. */
    @Test fun warmPixelsAreFound() {
        val r = Random(8)
        val warm = HashMap<Int, Int>()
        repeat(1500) { warm[(4 + r.nextInt(h - 8)) * w + 4 + r.nextInt(w - 8)] = 25 + r.nextInt(60) }
        val sky = Heaven(5)
        val raw = List(10) { k -> sky.frame(k, false).let { m -> ShortArray(w * h) { p -> (64 + m.px[p] * 959 / 16000f + 0.5f + (warm[p] ?: 0)).toInt().coerceIn(0, 1023).toShort() } } }
        val from = FrameRows { k, y0, rows, out -> System.arraycopy(raw[k], y0 * w, out, 0, rows * w) }
        val m = Calibrate.run(Common.middle(10, w, h, 29, from), w, h, bayer, FloatArray(4) { 64f }, 1023f, null, 29, repair = false)
        val c = Common.of(m, true)
        assertTrue("found ${c.warmPixels} of ${warm.size}", c.warmPixels > warm.size * 0.85 && c.warmPixels < warm.size * 1.3)
        val f = Calibrate.run(raw[3].copyOf(), w, h, bayer, FloatArray(4) { 64f }, 1023f, null)
        c.clean(f, StarFinder.noise(f))
        val real = StarFinder.find(f).stars.count { s -> sky.x.indices.any { i -> sky.place(i, 3).let { (x, y) -> hypot(x - s.x, y - s.y) < 1.0 } } }
        assertTrue("stars survive: $real", real > 80)
    }

    /** Near the pole stars stand still for a whole batch. They are wider than one pixel and must not be taken for warm pixels. */
    @Test fun starsNearThePoleAreKept() {
        val sky = Heaven(9)
        val still = sky.frame(0, false)
        val r = Random(1)
        val raw = List(10) { ShortArray(w * h) { p -> (64 + (still.px[p] + r.nextGaussian() * 60) * 959 / 16000 + 0.5).toInt().coerceIn(0, 1023).toShort() } }
        val from = FrameRows { k, y0, rows, out -> System.arraycopy(raw[k], y0 * w, out, 0, rows * w) }
        val c = Common.of(Calibrate.run(Common.middle(10, w, h, 29, from), w, h, bayer, FloatArray(4) { 64f }, 1023f, null, 29, repair = false), true)
        val f = Calibrate.run(raw[3].copyOf(), w, h, bayer, FloatArray(4) { 64f }, 1023f, null)
        val before = StarFinder.find(f).stars
        c.clean(f, StarFinder.noise(f))
        val after = StarFinder.find(f).stars
        assertTrue("${after.size} of ${before.size} stars left", after.size > before.size * 0.9)
        assertEquals("their light too", before.take(40).sumOf { it.flux.toDouble() }, after.take(40).sumOf { it.flux.toDouble() }, before.take(40).sumOf { it.flux.toDouble() } * 0.1)
    }

    /** The first frame may be a bad one. */
    @Test fun theBestFrameSetsTheScale() {
        val (run, _) = stacked(10, emptySet(), 1, Heaven(6)) { _, _, _ -> 1f }
        assertEquals(10, run.stack!!.frames)
        val sky = Heaven(6)
        val blurred = Run(w, h, 1, bayer)
        val r = Random(2)
        // haze takes light from the stars, not from the noise
        val raw = List(10) { k -> sky.frame(k, false).let { m -> ShortArray(w * h) { p -> (64 + (if (k == 0) 400 + (m.px[p] - 400) / 6 + (r.nextGaussian() * 60).toInt() else m.px[p].toInt()) * 959 / 16000f).toInt().toShort() } } }
        blurred.batch(IntArray(10) { it }, { k, y0, rows, out -> System.arraycopy(raw[k], y0 * w, out, 0, rows * w) }, FloatArray(4) { 64f }, 1023f, null, 100f)
        assertTrue("reference is ${blurred.reference}", blurred.reference > 0)
        assertEquals("only the hazy first frame is left out", 9, blurred.stack!!.frames)
    }

    @Test fun stackingRemovesNoiseAndSatellites() {
        fun picture(frames: Int, satellites: Set<Int>, step: Int): Triple<IntArray, Int, Int> {
            val (run, p) = stacked(frames, satellites, step)
            assertEquals(frames, run.stack!!.frames)
            return p
        }
        val (px, pw, ph) = picture(12, setOf(0, 5), 1)
        fun g(x: Int, y: Int) = (px[y * pw + x] shr 8) and 255
        // brightness along the satellite's path against that next to it
        var on = 0
        var off = 0
        for (q in 100 until 700 step 3) if (100 + q / 2 + 26 < ph && q < pw) { on += g(q, 100 + q / 2 + 1); off += g(q, 100 + q / 2 + 25) }
        assertTrue("trail gone: $on against $off", abs(on - off) < 0.2 * off)
        val (small, sw, sh) = picture(4, emptySet(), 2)
        assertTrue(sw in 350..400 && sh in 260..300 && small.any { (it and 255) > 200 })
    }

    @Test fun darkFramesAndHotPixels() {
        val raw = ShortArray(w * h) { 164 }
        val hot = 300 * w + 301
        raw[hot] = 900
        val black = FloatArray(4) { 64f }
        val repaired = Calibrate.run(raw.copyOf(), w, h, intArrayOf(0, 1, 1, 2), black, 1023f, null)
        assertEquals("hot pixel repaired", repaired.px[hot + 2].toFloat(), repaired.px[hot].toFloat(), 5f)
        val dark = Dark(w, h, 8, ShortArray(w * h) { ((if (it == hot) 800 else 64) * 8).toShort() })
        val clean = Calibrate.run(raw.copyOf(), w, h, intArrayOf(0, 1, 1, 2), black, 1023f, dark)
        assertEquals("dark frame taken off", clean.px[hot + 2].toFloat(), clean.px[hot].toFloat(), 40f)
    }
}
