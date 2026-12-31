package io.github.purecam.astro

import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Where something is above the horizon, in degrees. [az] is counted from north through east. */
class Spot(val alt: Double, val az: Double)

/** Where something is among the stars, in degrees. */
class Place(val ra: Double, val dec: Double)

/**
 * Positions in the sky, worked out on the phone. Good to a few hundredths of a degree for stars and the Sun and
 * about a third of a degree for the Moon, which is plenty for finding things with a camera.
 */
object Sky {
    private const val D = PI / 180
    private fun norm(a: Double) = a - 360 * floor(a / 360)

    /** Days since noon on 1 January 2000. */
    fun days(ms: Long) = ms / 86_400_000.0 - 10957.5

    /** The part of the sky that is due south (or overhead) now, as right ascension in degrees. */
    fun siderealTime(ms: Long, lon: Double) = norm(280.46061837 + 360.98564736629 * days(ms) + lon)

    /** Catalogues give positions for the year 2000; the Earth's axis has moved a little since. */
    fun today(p: Place, ms: Long): Place {
        val y = days(ms) / 365.25
        val ra = p.ra * D
        val dec = p.dec * D
        // close to the poles the simple formula breaks down, and so does the need for it
        if (kotlin.math.abs(p.dec) > 88) return p
        val dRa = (3.0749 + 1.3362 * sin(ra) * tan(dec)) * 15 / 3600 * y
        val dDec = 20.043 * cos(ra) / 3600 * y
        return Place(norm(p.ra + dRa), p.dec + dDec)
    }

    fun spot(p: Place, lat: Double, lon: Double, ms: Long): Spot {
        val h = (siderealTime(ms, lon) - p.ra) * D
        val la = lat * D
        val de = p.dec * D
        val alt = asin((sin(la) * sin(de) + cos(la) * cos(de) * cos(h)).coerceIn(-1.0, 1.0))
        val az = atan2(-cos(de) * sin(h), sin(de) * cos(la) - cos(de) * sin(la) * cos(h))
        return Spot(alt / D, norm(az / D))
    }

    fun sun(ms: Long): Place {
        val n = days(ms)
        val g = norm(357.528 + 0.9856003 * n) * D
        val l = norm(280.460 + 0.9856474 * n + 1.915 * sin(g) + 0.020 * sin(2 * g))
        return ecliptic(l, 0.0, n)
    }

    fun moon(ms: Long): Place {
        val n = days(ms)
        val l = 218.316 + 13.176396 * n
        val m = (134.963 + 13.064993 * n) * D
        val f = (93.272 + 13.229350 * n) * D
        val d = (297.850 + 12.190749 * n) * D
        val s = (357.529 + 0.98560028 * n) * D
        val lon = l + 6.289 * sin(m) + 1.274 * sin(2 * d - m) + 0.658 * sin(2 * d) + 0.214 * sin(2 * m) - 0.186 * sin(s) - 0.114 * sin(2 * f)
        val lat = 5.128 * sin(f) + 0.281 * sin(m + f) + 0.278 * sin(m - f) + 0.173 * sin(2 * d - f)
        return ecliptic(norm(lon), lat, n)
    }

    private fun ecliptic(lon: Double, lat: Double, n: Double): Place {
        val e = (23.439 - 0.0000004 * n) * D
        val l = lon * D
        val b = lat * D
        val ra = atan2(sin(l) * cos(e) - tan(b) * sin(e), cos(l))
        val dec = asin(sin(b) * cos(e) + cos(b) * sin(e) * sin(l))
        return Place(norm(ra / D), dec / D)
    }

    /** Angle between two places, in degrees. */
    fun apart(a: Place, b: Place): Double {
        val c = sin(a.dec * D) * sin(b.dec * D) + cos(a.dec * D) * cos(b.dec * D) * cos((a.ra - b.ra) * D)
        return acos(c.coerceIn(-1.0, 1.0)) / D
    }

    /** Lit share of the Moon, 0 (new) to 1 (full). */
    fun moonlight(ms: Long): Double = (1 - cos(apart(sun(ms), moon(ms)) * D)) / 2

    fun nextNewMoon(ms: Long): Long {
        var t = ms
        // the lit share falls until the new moon, then rises
        while (moonlight(t + HOUR) > moonlight(t)) t += 6 * HOUR
        while (moonlight(t + HOUR) < moonlight(t)) t += HOUR
        return t
    }

    const val HOUR = 3_600_000L

    private val WINDS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    fun wind(az: Double) = WINDS[((az + 22.5) / 45).toInt() % 8]
}

/** The coming (or current) night at one place. */
class Night(val lat: Double, val lon: Double, now: Long) {
    /** Times every [STEP] while the sky is dark; empty if it never gets dark. */
    val times: List<Long>
    /** The Sun is less than 18° below the horizon even at midnight, as in northern summers. */
    val twilight: Boolean
    val start: Long? get() = times.firstOrNull()
    val end: Long? get() = times.lastOrNull()

    init {
        // last solar noon; nights run from noon to noon
        val day = 24 * Sky.HOUR
        val noon = (now + (lon / 15 * Sky.HOUR).toLong() - day / 2).floorDiv(day) * day + day / 2 - (lon / 15 * Sky.HOUR).toLong()
        fun dark(from: Long, below: Double) = (0 until (day / STEP).toInt()).map { from + it * STEP }.filter { Sky.spot(Sky.sun(it), lat, lon, it).alt < below }
        var deep = dark(noon, -18.0)
        var used = deep.ifEmpty { dark(noon, -12.0) }
        if (used.isEmpty() || used.last() < now) {
            deep = dark(noon + day, -18.0)
            used = deep.ifEmpty { dark(noon + day, -12.0) }
        }
        times = used
        twilight = deep.isEmpty()
    }

    fun isDark(now: Long) = start?.let { now >= it && now <= end!! + STEP } == true

    companion object { const val STEP = 600_000L }
}

enum class Kind(val label: String) { GALAXY("Galaxy"), GLOBULAR("Globular cluster"), CLUSTER("Star cluster"), NEBULA("Nebula"), PLANETARY("Planetary nebula") }

class DeepSky(
    val id: String, val other: String, val name: String, val kind: Kind, val place: Place, val constellation: String,
    /** Size in arc minutes. */
    val major: Double, val minor: Double, val magnitude: Double,
    /** Shines mostly in deep red, which a phone's infrared filter dims a lot. */
    val red: Boolean,
) {
    val title: String get() = name.ifEmpty { id }

    companion object {
        fun parse(csv: String): List<DeepSky> = csv.lineSequence().filter { it.isNotBlank() && it[0] != '#' }.map { line ->
            val c = line.split(';')
            DeepSky(c[0], c[1], c[2], Kind.valueOf(c[3]), Place(c[4].toDouble(), c[5].toDouble()), c[6], c[7].toDouble(), c[8].toDouble(), c[9].toDouble(), c[10] == "1")
        }.toList()
    }
}

enum class Chance(val label: String) { EASY("Easy"), GOOD("Good"), HARD("Hard"), NO("Not tonight") }

/** The camera that looks at the sky. Defaults: the main lens of the S21 FE. */
class Optics(val focalMm: Double = 5.4, val aperture: Double = 1.8, val pixelUm: Double = 1.8, val widthPx: Int = 4000) {
    /** Arc minutes per pixel. */
    val scale: Double get() = pixelUm / 1000 / focalMm * 3437.75
    /** Electrons per second from a star of magnitude 0, all colours together. */
    val zero: Double get() { val d = focalMm / aperture / 10; return 6.0e5 * PI / 4 * d * d * 1.0 }

    /** Longest exposure in which stars stay round (they drift about 1.5 pixels). */
    fun longest(dec: Double): Double = (2.2 * scale / (0.25 * cos(dec * PI / 180).coerceAtLeast(0.1))).coerceIn(2.0, 30.0)
}

/** How well something shows up right now or tonight. */
class Outlook(val target: DeepSky, val now: Spot, val chanceNow: Chance, val best: Chance, val bestTime: Long?, val bestSpot: Spot?, val score: Double)

/**
 * Judges what a phone can record: the object's light against the glow of the sky over the pixels it covers, for
 * twenty minutes of exposure. An estimate, but one from numbers rather than from a list of "famous objects".
 */
class Guide(private val targets: List<DeepSky>, private val optics: Optics) {

    /** Brightness of the sky in magnitudes per square arc second for the nine Bortle classes. */
    private val glow = doubleArrayOf(22.0, 21.9, 21.6, 21.1, 20.3, 19.5, 18.9, 18.3, 17.6)

    class Conditions(val bortle: Int, val moonSpot: Spot, val moon: Place, val moonlight: Double)

    fun conditions(bortle: Int, lat: Double, lon: Double, t: Long) =
        Sky.moon(t).let { Conditions(bortle, Sky.spot(it, lat, lon, t), it, Sky.moonlight(t)) }

    /** Signal to noise, and the size in pixels. */
    fun signal(o: DeepSky, spot: Spot, c: Conditions, seconds: Double = 1200.0): Pair<Double, Double> {
        val size = sqrt(o.major * o.minor) / optics.scale
        if (spot.alt < 10) return 0.0 to size
        val air = 1 / sin(spot.alt * PI / 180)
        var sky = 10.0.pow(-0.4 * glow[c.bortle.coerceIn(1, 9) - 1]) * (0.5 + 0.5 * air)
        if (c.moonSpot.alt > 0) {
            val near = Sky.apart(o.place, c.moon).coerceAtLeast(5.0)
            sky += 10.0.pow(-0.4 * 18.3) * c.moonlight.pow(1.8) * (0.3 + sin(c.moonSpot.alt * PI / 180)) * (0.7 + (30 / near).pow(2))
        }
        val light = optics.zero * 10.0.pow(-0.4 * (o.magnitude + (if (o.red) 1.7 else 0.0) + 0.25 * (air - 1)))
        // star clusters put their light into few pixels, globular clusters and galaxies most of it into the middle
        val area = size * size * PI / 4
        val (share, pixels) = when (o.kind) {
            Kind.CLUSTER -> 0.8 to minOf(area, 250.0)
            Kind.GLOBULAR -> 0.5 to (area / 8)
            Kind.GALAXY -> 0.4 to (area / 8)
            Kind.PLANETARY -> 0.8 to area
            Kind.NEBULA -> 0.5 to (area / 6)
        }.let { (s, p) -> s to p.coerceAtLeast(8.0) }
        val signal = light * share * seconds
        val back = (optics.zero * sky * (optics.scale * 60).pow(2) + 0.5) * seconds * pixels
        // a glow that differs from the sky by less than about a percent drowns in uneven sky, however long one waits
        val uneven = if (o.kind == Kind.CLUSTER) 0.0 else 0.004 * back
        return signal / sqrt(signal + back + uneven * uneven) to size
    }

    fun chance(o: DeepSky, spot: Spot, c: Conditions): Chance {
        if (spot.alt < 15) return Chance.NO
        val (snr, size) = signal(o, spot, c)
        return when {
            snr >= 100 && size >= 10 -> Chance.EASY
            snr >= 40 && size >= 5 -> Chance.GOOD
            snr >= 15 && size >= 3 -> Chance.HARD
            else -> Chance.NO
        }
    }

    /** Nebulae and galaxies make better pictures than loose groups of stars that are brighter on paper. */
    private fun appeal(o: DeepSky, v: Double) = sqrt(v) * (if (o.name.isEmpty()) 1.0 else 1.5) * when (o.kind) {
        Kind.NEBULA -> 6.0
        Kind.GALAXY -> 5.0
        Kind.PLANETARY -> 2.0
        Kind.GLOBULAR -> 1.5
        Kind.CLUSTER -> 1.0
    }

    /** Everything worth trying tonight, best first. */
    fun tonight(lat: Double, lon: Double, now: Long, bortle: Int, night: Night): List<Outlook> {
        val here = conditions(bortle, lat, lon, now)
        val hours = night.times.filterIndexed { i, t -> i % 3 == 0 && t >= now - Night.STEP }.map { it to conditions(bortle, lat, lon, it) }
        val dark = night.isDark(now)
        return targets.mapNotNull { o ->
            val p = Sky.today(o.place, now)
            val spot = Sky.spot(p, lat, lon, now)
            var best: Triple<Double, Long, Spot>? = null
            var bestChance = Chance.NO
            for ((t, c) in hours) {
                val s = Sky.spot(p, lat, lon, t)
                if (s.alt < 15) continue
                val (snr, size) = signal(o, s, c)
                // big and bright first; height decides between equal times
                val v = snr * size.coerceIn(3.0, 60.0).pow(0.4) * (0.6 + 0.4 * sin(s.alt * PI / 180))
                if (best == null || v > best.first) { best = Triple(v, t, s); bestChance = chance(o, s, c) }
            }
            if (best == null || bestChance == Chance.NO) return@mapNotNull null
            Outlook(o, spot, if (dark) chance(o, spot, here) else Chance.NO, bestChance, best.second, best.third, appeal(o, best.first))
        }.sortedWith(compareBy({ it.best }, { -it.score }))
    }
}

/** Where a target appears in the viewfinder, from the way the phone is held. */
object Finder {
    /** [x], [y]: −0.5…0.5 across the width of the picture, y upwards, only meaningful when [ahead]. [off]: degrees from the middle. */
    class Aim(val x: Float, val y: Float, val ahead: Boolean, val off: Double, /** direction to move, degrees clockwise from up */ val turn: Double)

    /**
     * [r]: rotation matrix of the phone (phone axes to east, north, up), [f]: focal length in picture widths.
     * [declination]: how far the compass is off true north, in degrees.
     */
    fun aim(r: FloatArray, spot: Spot, f: Float, declination: Float): Aim {
        val az = (spot.az - declination) * PI / 180
        val alt = spot.alt * PI / 180
        val e = cos(alt) * sin(az)
        val n = cos(alt) * cos(az)
        val u = sin(alt)
        val x = r[0] * e + r[3] * n + r[6] * u
        val y = r[1] * e + r[4] * n + r[7] * u
        val z = -(r[2] * e + r[5] * n + r[8] * u) // the camera looks out of the back
        val off = acos(z.coerceIn(-1.0, 1.0)) * 180 / PI
        val turn = atan2(x, y) * 180 / PI
        return if (z > 0.05) Aim((f * x / z).toFloat(), (f * y / z).toFloat(), true, off, turn) else Aim(0f, 0f, false, off, turn)
    }
}
