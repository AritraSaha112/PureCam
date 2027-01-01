package io.github.purecam.astro

import io.github.purecam.camera.Rows
import kotlin.math.max
import kotlin.math.min

/**
 * Stacks a run in batches. A batch shows what belongs to the sensor and the lens (see [Common]), which one frame can't,
 * and lets the best frame, not the first, set the scale for all others.
 */
class Run(private val w: Int, private val h: Int, private val step: Int, private val colour: IntArray) {
    var stack: Stack? = null
        private set
    /** Stars of the frame that all others are matched to. */
    var best: StarField? = null
        private set
    /** Number of that frame in the run. */
    var reference = -1
        private set
    var cloudy = 0
        private set
    var shaken = 0
        private set
    var lost = 0
        private set
    var warmPixels = 0
        private set
    val skipped: Int get() = cloudy + shaken + lost
    val stars: List<Star> get() = best?.stars ?: emptyList()

    private var ahead: Tracker? = null
    private var common: Common? = null
    private var glow: Array<Glow>? = null

    /**
     * Stacks the frames number [index] of the run. [from] gives their raw values. [seconds]: how long the batch took;
     * the stars have to move on for warm pixels to be told apart. [always]: accept a frame without stars (for trial frames).
     */
    fun batch(index: IntArray, from: FrameRows, black: FloatArray, white: Float, dark: Dark?, seconds: Float, always: Boolean = false) {
        val n = index.size
        if (n == 0) return
        val buffer = ShortArray(w * h)
        // a last batch of few frames says less than the full one before it
        if (n >= 5 || common == null) {
            val scale = (30_000 / white).toInt().coerceAtLeast(1)
            val mid = Common.middle(n, w, h, scale, from)
            val m = Calibrate.run(mid, w, h, colour, black, white, dark, scale, repair = false)
            val c = Common.of(m, warmth = n >= 5 && seconds >= 25)
            common = c
            warmPixels = c.warmPixels
            val l = Levels.of(m)
            glow = Array(3) { Glow.fit(l.x, l.y, l.value[it], l.rough, Levels.COLS) }
        }

        fun frame(k: Int): Pair<Mosaic, StarField> {
            Rows.run((h + 63) / 64) { a, b ->
                val part = ShortArray(w * 64)
                for (s in a until b) { val rows = min(64, h - s * 64); from.read(k, s * 64, rows, part); System.arraycopy(part, 0, buffer, s * 64 * w, rows * w) }
            }
            val m = Calibrate.run(buffer, w, h, colour, black, white, dark)
            common!!.clean(m, StarFinder.noise(m))
            return m to StarFinder.find(m)
        }

        var first = 0
        if (best == null) {
            // many sharp stars make the best frame to match the others to
            val fields = (0 until n).map { frame(it).second }
            val at = fields.indices.maxByOrNull { fields[it].stars.size / max(1f, fields[it].width) }!!
            if (fields[at].stars.size < 8 && !always) { lost += n; return }
            best = fields[at]
            reference = index[at]
            stack = Stack(w, h, step, colour)
            ahead = Tracker(best!!, w, h)
            stack!!.add(frame(at).first, SkyMap.none(w, h), best!!.noise / 2, glow!!)
            // backwards in time from the best frame, then forwards
            val back = Tracker(best!!, w, h)
            for (k in at - 1 downTo 0) take(frame(k), back, reference - index[k])
            first = at + 1
        }
        for (k in first until n) take(frame(k), ahead!!, index[k] - reference)
    }

    private fun take(f: Pair<Mosaic, StarField>, tracker: Tracker, steps: Int) {
        val ref = best!!
        val (m, now) = f
        if (now.stars.size < ref.stars.size * 0.35f) { cloudy++; return }
        if (now.width > ref.width * 1.6f + 0.5f) { shaken++; return }
        val match = tracker.follow(now, steps) ?: run { lost++; return }
        stack!!.add(m, match.map, now.noise / 2, glow!!)
    }
}
