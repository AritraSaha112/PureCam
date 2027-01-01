package io.github.purecam.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** One sensor setting: gain and exposure time. */
data class Exposure(val iso: Int, val ns: Long) {
    val light: Double get() = iso.toDouble() * ns
}

/** Decides how each photo is exposed. No Android classes, so it can be tested on a computer. */
object ShotPlan {
    private const val MS = 1_000_000L

    /** Night shows a little more than the viewfinder. */
    private const val NIGHT_GAIN = 1.6
    private const val NIGHT_TOTAL = 2_400 * MS

    /** How much darker the extra frames for highlights are: three stops. */
    const val DARK_RATIO = 8f

    /**
     * Night: exposures as long as a hand can hold, because more light beats more gain.
     * [zoom] magnifies shake, a stabilised lens ([steady]) reduces it.
     */
    fun night(now: Exposure, iso: IntRange, ns: LongRange, steady: Boolean, zoom: Float): Exposure {
        val want = now.light * NIGHT_GAIN
        val hold = ((if (steady) 120 else 60) * MS / max(1f, zoom)).toLong().coerceIn(20 * MS, 120 * MS)
        val top = min(iso.last, 6400).coerceAtLeast(iso.first)
        var t = min(want / iso.first, hold.toDouble())
        // Not even full gain is enough: go up to twice as long
        if (want / t > top) t = min(want / top, 2.0 * hold)
        val time = steadyLight(t.roundToLong()).coerceIn(ns.first, ns.last)
        return Exposure((want / time).roundToInt().coerceIn(iso.first, top), time)
    }

    /** Whole flicker periods of 50 Hz lamps (10 ms), so lamps don't cause stripes. */
    private fun steadyLight(ns: Long) = if (ns < 10 * MS) ns else (ns + 5 * MS) / (10 * MS) * (10 * MS)

    fun nightFrames(e: Exposure): Int = (NIGHT_TOTAL / max(e.ns, MS)).toInt().coerceIn(6, if (e.iso <= 200) 8 else 15)

    /** The darker exposure for highlights and how many times darker it is, or null if the camera can't go much darker. */
    fun dark(now: Exposure, iso: IntRange, ns: LongRange): Pair<Exposure, Float>? {
        val want = now.light / DARK_RATIO
        // Lamps on 50 Hz mains pulse every 10 ms. A shorter exposure catches them brighter in some rows than in others,
        // so indoors the gain is lowered and the exposure kept at one whole pulse.
        val pulse = 10 * MS
        val time = (if (now.ns >= pulse && want / pulse >= iso.first) pulse else (want / now.iso).roundToLong().let { t ->
            if (now.ns >= pulse) min(pulse, (want / iso.first).roundToLong()) else t
        }).coerceIn(ns.first, ns.last)
        val gain = (want / time).roundToInt().coerceIn(iso.first, iso.last)
        val e = Exposure(gain, time)
        val ratio = (now.light / e.light).toFloat()
        return if (ratio >= 3f) e to ratio else null
    }

    /** What a frame turned out to be, judged by how it was really exposed: some phones apply a change late. */
    enum class Kind { NORMAL, DARK, UNUSABLE }

    fun kind(first: Double, light: Double): Kind {
        val ratio = first / light
        return if (ratio in 0.75..1.34) Kind.NORMAL else if (ratio > 2.5) Kind.DARK else Kind.UNUSABLE
    }

    /** Dim enough that Night gives a clearly better photo. Different limits for on and off, so it doesn't flicker. */
    fun dim(e: Exposure, already: Boolean): Boolean = e.light > (if (already) 400.0 else 640.0) * 33 * MS
}
