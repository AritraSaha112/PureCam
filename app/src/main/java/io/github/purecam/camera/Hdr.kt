package io.github.purecam.camera

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * What the darker frames add to a picture: the highlights the normal frames lost, and how to fit
 * the larger range of brightness on a screen.
 *
 * @param short the darker picture, already moved to match the normal one
 * @param k how many times brighter the normal picture was exposed
 * @param a,b for each [CELL]×[CELL] block, local brightness = a·x + b, where x is a pixel's own brightness (log2).
 *   Fitting the *local* brightness and keeping what differs from it is what keeps detail and avoids halos.
 * @param range how many stops brighter than white the scene goes
 */
class Hdr private constructor(
    val short: Merged, val k: Float, val a: FloatArray, val b: FloatArray, val gw: Int, val gh: Int, val range: Float,
) {
    /** 0..1: how strongly highlights are pressed together. */
    val press = (range / 2.5f).coerceIn(0f, 1f)

    /** Stops by which dark areas are raised at most. */
    val lift = min(0.9f, 0.4f * range)

    companion object {
        const val CELL = 8
        private const val FLOOR = 1f / 4096

        /** Share of the picture that is burnt out. Below [WORTH_IT] the darker frames are not needed. */
        fun burnt(m: Merged): Float {
            var n = 0
            var hit = 0
            for (cj in 0 until m.ch step 4) for (ci in 0 until m.cw step 4) {
                n++
                if (top(m, ci, cj) > 0.95f * Curve.WHITE) hit++
            }
            return hit / n.toFloat()
        }

        const val WORTH_IT = 0.003f

        private fun top(m: Merged, ci: Int, cj: Int): Float {
            val y = m.y[2 * cj * m.w + 2 * ci].toFloat()
            val u = m.u[cj * m.cw + ci] - 128f * FP
            val v = m.v[cj * m.cw + ci] - 128f * FP
            return max(y + 1.402f * v, max(y - 0.344136f * u - 0.714136f * v, y + 1.772f * u))
        }

        /** How much to trust the darker frame at this base value (0..1 of white). */
        fun trust(top: Float): Float = smooth(0.80f, 0.96f, top)

        fun smooth(lo: Float, hi: Float, x: Float): Float {
            val t = ((x - lo) / (hi - lo)).coerceIn(0f, 1f)
            return t * t * (3 - 2 * t)
        }

        /** New local brightness for a local brightness [b] (log2 of light, 0 = white). */
        fun tone(b: Float, press: Float, lift: Float): Float {
            var t = b
            if (b > -2f) t += press * (-2f + 1.75f * (1f - exp(-(b + 2f) / 1.75f)) - b)
            return t + lift * smooth(2.5f, 4.5f, -b) * (1f - smooth(8f, 11f, -b))
        }

        /** Null when the darker frame has nothing to add. [nominal] is the exposure ratio that was asked for. */
        fun combine(base: Merged, dark: Merged, nominal: Float): Hdr? {
            require(base.w == dark.w && base.h == dark.h) { "Frame sizes differ" }
            // Match brightness first, then movement
            val brighten = ByteArray(Curve.WHITE + 1) { (base.curve.fromLight(min(1f, dark.curve.light(it.toFloat()) * nominal)) / FP).toByte() }
            val seen = ByteArray(dark.y.size)
            Rows.run(seen.size) { f, t -> for (p in f until t) seen[p] = brighten[dark.y[p].toInt().coerceIn(0, Curve.WHITE)] }
            val motion = Align.motion(Align.pyramid(base.w, base.h, gray(base.y)), Align.pyramid(base.w, base.h, seen))
            val short = move(dark, motion)
            val k = ratio(base, short, nominal)
            // Phones can brighten a dark picture on their own, differently in every corner. Its light can't be
            // compared with the normal one then, and mixing them gives wrong colours, grey patches and noise.
            if (abs(ln(k / nominal)) > ln(1.3f)) { why = String.format(Locale.US, "dark frames came out x%.1f instead of x%.1f", k, nominal); return null }
            val agree = agreement(base, short, k)
            if (agree < 0.75f) { why = "dark frames match only ${(agree * 100).toInt()}%"; return null }
            why = null

            // Local brightness, on a coarse grid
            val gw = (base.w + CELL - 1) / CELL
            val gh = (base.h + CELL - 1) / CELL
            val x = FloatArray(gw * gh)
            val recovered = Rows.map(gh) { from, to ->
                var hit = 0
                for (gj in from until to) for (gi in 0 until gw) {
                    var sum = 0f
                    var n = 0
                    var used = 0f
                    for (cj in gj * CELL / 2 until min(base.ch, (gj + 1) * CELL / 2)) for (ci in gi * CELL / 2 until min(base.cw, (gi + 1) * CELL / 2)) {
                        val light = blend(base, short, k, ci, cj)
                        sum += ln(max(light, FLOOR))
                        if (light > 1.05f) used++
                        n++
                    }
                    x[gj * gw + gi] = if (n == 0) 0f else sum / n / LN2
                    if (used > n / 2) hit++
                }
                hit
            }.sum()
            if (recovered < x.size * WORTH_IT) return null
            val range = x.sortedArray()[((x.size - 1) * 0.997f).toInt()].coerceIn(0f, 5f)
            if (range < 0.25f) return null

            // Guided filter (He, Sun, Tang): follows real edges, ignores texture
            val r = max(3, gw / 32)
            val mean = box(x, gw, gh, r)
            val sq = box(FloatArray(x.size) { x[it] * x[it] }, gw, gh, r)
            val a = FloatArray(x.size)
            val b = FloatArray(x.size)
            for (i in x.indices) {
                val v = max(0f, sq[i] - mean[i] * mean[i])
                a[i] = v / (v + 0.3f)
                b[i] = mean[i] * (1 - a[i])
            }
            return Hdr(short, k, box(a, gw, gh, r), box(b, gw, gh, r), gw, gh, range)
        }

        private val LN2 = ln(2f)

        /** Luminance of one cell with its highlights restored; 1 = white of the normal frames. */
        private fun blend(m: Merged, s: Merged, k: Float, ci: Int, cj: Int): Float {
            val c = cj * m.cw + ci
            val p = 2 * cj * m.w + 2 * ci
            val y = m.y[p].toFloat()
            val u = m.u[c] - 128f * FP
            val v = m.v[c] - 128f * FP
            val r = y + 1.402f * v
            val g = y - 0.344136f * u - 0.714136f * v
            val b = y + 1.772f * u
            val lr = m.curve.light(r)
            val lg = m.curve.light(g)
            val lb = m.curve.light(b)
            val lum = 0.2126f * lr + 0.7152f * lg + 0.0722f * lb
            var t = trust(max(r, max(g, b)) / Curve.WHITE)
            if (t <= 0f || s.y[p] == Merged.NONE) return lum
            val sy = s.y[p].toFloat()
            val su = s.u[c] - 128f * FP
            val sv = s.v[c] - 128f * FP
            val sr = s.curve.light(sy + 1.402f * sv) * k
            val sg = s.curve.light(sy - 0.344136f * su - 0.714136f * sv) * k
            val sb = s.curve.light(sy + 1.772f * su) * k
            t *= smooth(0.55f, 0.85f, max(sr, max(sg, sb)) / max(lr, max(lg, max(lb, FLOOR))))
            return lum + (0.2126f * sr + 0.7152f * sg + 0.0722f * sb - lum) * t
        }

        private fun move(d: Merged, motion: Array<IntArray>): Merged {
            val (mx, my) = motion
            val w = d.w
            val cols = (w + Align.TILE - 1) / Align.TILE
            val half = Align.TILE / 2
            val y = ShortArray(d.y.size)
            val u = ShortArray(d.u.size)
            val v = ShortArray(d.v.size)
            val n = FloatArray(d.rootN.size)
            Rows.run(d.ch) { from, to ->
                for (j in from until to) for (i in 0 until d.cw) {
                    val t = (j / half) * cols + i / half
                    val c = j * d.cw + i
                    val p = 2 * j * w + 2 * i
                    val sx = 2 * i + mx[t]
                    val sy = 2 * j + my[t]
                    if (sx < 0 || sy < 0 || sx + 1 >= w || sy + 1 >= d.h) {
                        y[p] = Merged.NONE; y[p + 1] = Merged.NONE; y[p + w] = Merged.NONE; y[p + w + 1] = Merged.NONE
                        u[c] = (128 * FP).toShort(); v[c] = u[c]; n[c] = 1f
                        continue
                    }
                    val q = sy * w + sx
                    y[p] = d.y[q]; y[p + 1] = d.y[q + 1]; y[p + w] = d.y[q + w]; y[p + w + 1] = d.y[q + w + 1]
                    val cq = min((sy + 1) shr 1, d.ch - 1) * d.cw + min((sx + 1) shr 1, d.cw - 1)
                    u[c] = d.u[cq]; v[c] = d.v[cq]; n[c] = d.rootN[cq]
                }
            }
            return Merged(w, d.h, y, u, v, n, d.sigmaY, d.sigmaC, d.curve)
        }

        /** Why the darker frames were not used, for the report; null if they were usable. */
        @Volatile var why: String? = null
            private set

        /**
         * Share of the picture where the darker frames, made [k] times brighter, show the same light as the normal ones.
         * Looks at whole blocks, so noise doesn't count; 1 if there is too little to compare.
         */
        private fun agreement(m: Merged, s: Merged, k: Float): Float {
            val n = Rows.map(m.h / CELL) { from, to ->
                var all = 0
                var good = 0
                for (gj in from until to) for (gi in 0 until m.w / CELL) {
                    var a = 0f
                    var b = 0f
                    var ok = true
                    for (j in gj * CELL until (gj + 1) * CELL) for (i in gi * CELL until (gi + 1) * CELL) {
                        val p = j * m.w + i
                        // one burnt-out colour is enough to make a pixel darker than it should be
                        if (s.y[p] == Merged.NONE || (i and 1 == 0 && j and 1 == 0 && top(m, i / 2, j / 2) > 0.9f * Curve.WHITE)) ok = false
                        a += m.curve.light(m.y[p].toFloat())
                        b += s.curve.light(s.y[p].toFloat())
                    }
                    // mid tones only: in the dark parts of the darker frames there is nothing but noise
                    if (!ok || a < 0.08f * CELL * CELL) continue
                    all++
                    if (abs(ln(b * k / a)) < 0.4f * LN2) good++
                }
                intArrayOf(all, good)
            }
            val all = n.sumOf { it[0] }
            return if (all < 40) 1f else n.sumOf { it[1] } / all.toFloat()
        }

        /** Measured exposure ratio, from mid-bright areas both pictures show well. */
        private fun ratio(m: Merged, s: Merged, nominal: Float): Float {
            val hist = IntArray(400)
            var n = 0
            for (j in 0 until m.h step 6) for (i in 0 until m.w step 6) {
                val p = j * m.w + i
                val y = m.y[p].toInt()
                if (y < 0.5f * Curve.WHITE || y > 0.8f * Curve.WHITE || s.y[p] <= 8 * FP) continue
                val q = ln(m.curve.light(y.toFloat()) / max(s.curve.light(s.y[p].toFloat()), 1e-5f)) / LN2
                hist[(q * 50).toInt().coerceIn(0, 399)]++
                n++
            }
            if (n < 200) return nominal
            var c = 0
            val mid = hist.indexOfFirst { c += it; c >= n / 2 }
            return 2f.pow((mid + 0.5f) / 50)
        }

        private fun box(s: FloatArray, w: Int, h: Int, r: Int): FloatArray {
            val t = FloatArray(s.size)
            val o = FloatArray(s.size)
            for (j in 0 until h) {
                var sum = 0f
                var n = 0
                for (i in 0 until min(r, w)) { sum += s[j * w + i]; n++ }
                for (i in 0 until w) {
                    if (i + r < w) { sum += s[j * w + i + r]; n++ }
                    if (i - r - 1 >= 0) { sum -= s[j * w + i - r - 1]; n-- }
                    t[j * w + i] = sum / n
                }
            }
            for (i in 0 until w) {
                var sum = 0f
                var n = 0
                for (j in 0 until min(r, h)) { sum += t[j * w + i]; n++ }
                for (j in 0 until h) {
                    if (j + r < h) { sum += t[(j + r) * w + i]; n++ }
                    if (j - r - 1 >= 0) { sum -= t[(j - r - 1) * w + i]; n-- }
                    o[j * w + i] = sum / n
                }
            }
            return o
        }
    }
}
