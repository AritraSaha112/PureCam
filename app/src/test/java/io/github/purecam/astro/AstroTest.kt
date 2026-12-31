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

    @Test fun stackingRemovesNoiseAndSatellites() {
        fun picture(frames: Int, satellites: Set<Int>, step: Int): Triple<IntArray, Int, Int> {
            val sky = Heaven(3)
            val first = StarFinder.find(sky.frame(0, 0 in satellites))
            val t = Tracker(first, w, h)
            val s = Stack(w, h, step, intArrayOf(0, 1, 1, 2))
            for (k in 0 until frames) {
                val m = sky.frame(k, k in satellites)
                val f = StarFinder.find(m)
                s.add(m, if (k == 0) SkyMap.none(w, h) else t.follow(f, k)!!.map, f.noise / 2)
            }
            assertEquals(frames, s.frames)
            val d = s.develop(first.stars)
            val out = IntArray(d.w * d.h)
            d.draw { y0, rows, px -> System.arraycopy(px, 0, out, y0 * d.w, rows * d.w) }
            return Triple(out, d.w, d.h)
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
