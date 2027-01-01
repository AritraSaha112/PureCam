package io.github.purecam.camera

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What the darker frames add to a picture: the highlights the normal frames lost, and how to fit
 * the larger range of brightness on a screen.
 *
 * @param short the darker picture, already moved to match the normal one
 * @param k how many times brighter the normal picture was exposed
 * @param a,b for each [CELL]×[CELL] block, local brightness = a·x + b, where x is a pixel's own brightness (log2).
 *   Fitting the *local* brightness and keeping what differs from it is what keeps detail and avoids halos.
 * @param range how many stops brighter than white the scene goes
 * @param ratio like [k], but for each block and as log2: phones brighten dark pictures unevenly, and lamps pulse
 * @param fill for each block the restored red, green and blue light around it (three pictures in a row), for spots where the
 *   darker frames show something else, such as a leaf that has moved
 */
class Hdr private constructor(
    val short: Merged, val k: Float, val ratio: FloatArray, val fill: FloatArray, val a: FloatArray, val b: FloatArray, val gw: Int, val gh: Int, val range: Float,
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

        /** Share of blocks that have to fit for the darker frames to be used. */
        private const val ENOUGH = 0.6f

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
            val gw = (base.w + CELL - 1) / CELL
            val gh = (base.h + CELL - 1) / CELL
            // Match brightness first, then movement. Blocks are large against hand shake, so a first match works unaligned.
            val first = match(base, dark, nominal, gw, gh).field
            val seen = ByteArray(dark.y.size)
            Rows.run(base.h) { f, t ->
                for (j in f until t) for (i in 0 until base.w) {
                    val p = j * base.w + i
                    val light = dark.curve.light(dark.y[p].toFloat()) * 2f.pow(first[j / CELL * gw + i / CELL])
                    seen[p] = (base.curve.fromLight(min(1f, light)) / FP).toByte()
                }
            }
            val motion = steady(Align.motion(Align.pyramid(base.w, base.h, gray(base.y)), Align.pyramid(base.w, base.h, seen)), base)
            val short = move(dark, motion)
            val match = match(base, short, nominal, gw, gh)
            val k = match.middle
            val field = match.field
            // Phones brighten dark pictures on their own, differently in every corner; [match] follows that. What can't be
            // followed (something moved, or the picture shows something else) gives wrong colours and grey patches.
            if (abs(ln(k / nominal)) > ln(4f)) { why = String.format(Locale.US, "dark frames came out x%.1f instead of x%.1f", k, nominal); return null }
            if (match.agree < ENOUGH) { why = "dark frames match only ${(match.agree * 100).toInt()}%"; return null }
            why = null

            val fill = surroundings(base, short, field, gw, gh)

            // Local brightness, on a coarse grid
            val x = FloatArray(gw * gh)
            val recovered = Rows.map(gh) { from, to ->
                var hit = 0
                for (gj in from until to) for (gi in 0 until gw) {
                    var sum = 0f
                    var n = 0
                    var used = 0f
                    val g = gj * gw + gi
                    val here = 2f.pow(field[g])
                    for (cj in gj * CELL / 2 until min(base.ch, (gj + 1) * CELL / 2)) for (ci in gi * CELL / 2 until min(base.cw, (gi + 1) * CELL / 2)) {
                        val light = blend(base, short, here, fill, g, ci, cj)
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
            return Hdr(short, k, field, fill, box(a, gw, gh, r), box(b, gw, gh, r), gw, gh, range)
        }

        private val LN2 = ln(2f)

        /**
         * Where only one or two colours are burnt out, the others say exactly how the two pictures relate at this very
         * pixel. Without this the restored colour and the kept ones drift apart, and lamps get a coloured rim.
         */
        fun fit(r: Float, g: Float, b: Float, sr: Float, sg: Float, sb: Float, tr: Float, tg: Float, tb: Float): Float {
            val top = 0.1f * max(sr, max(sg, sb)) + FLOOR
            return (((1 - tr) * r + (1 - tg) * g + (1 - tb) * b + top) / ((1 - tr) * sr + (1 - tg) * sg + (1 - tb) * sb + top)).coerceIn(0.6f, 1.6f)
        }

        /** Luminance of one cell with its highlights restored; 1 = white of the normal frames. */
        private fun blend(m: Merged, s: Merged, k: Float, fill: FloatArray, at: Int, ci: Int, cj: Int): Float {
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
            val t = trust(max(r, max(g, b)) / Curve.WHITE)
            if (t <= 0f || s.y[p] == Merged.NONE) return lum
            val sy = s.y[p].toFloat()
            val su = s.u[c] - 128f * FP
            val sv = s.v[c] - 128f * FP
            val sr = s.curve.light(sy + 1.402f * sv) * k
            val sg = s.curve.light(sy - 0.344136f * su - 0.714136f * sv) * k
            val sb = s.curve.light(sy + 1.772f * su) * k
            val sure = smooth(0.5f, 0.8f, max(sr, max(sg, sb)) / max(lr, max(lg, max(lb, FLOOR))))
            // only the colours that are burnt out: an orange cloth has lost its red, its green is still right
            val tr = trust(r / Curve.WHITE)
            val tg = trust(g / Curve.WHITE)
            val tb = trust(b / Curve.WHITE)
            val f = fit(lr, lg, lb, sr, sg, sb, tr, tg, tb)
            val n = fill.size / 3
            fun put(s: Float, was: Float, c: Int) = s * f * sure + max(fill[c * n + at], was) * (1 - sure) - was
            return lum + 0.2126f * put(sr, lr, 0) * tr + 0.7152f * put(sg, lg, 1) * tg + 0.0722f * put(sb, lb, 2) * tb
        }

        /** Mean restored light in and around each block, from the places where both pictures agree; white if there are none near. */
        private fun surroundings(m: Merged, s: Merged, field: FloatArray, gw: Int, gh: Int): FloatArray {
            val n = gw * gh
            val sum = Array(3) { FloatArray(n) }
            val count = FloatArray(n)
            Rows.run(gh) { from, to ->
                val c = FloatArray(3)
                for (gj in from until to) for (gi in 0 until gw) {
                    val g = gj * gw + gi
                    val k = 2f.pow(field[g])
                    for (cj in gj * CELL / 2 until min(m.ch, (gj + 1) * CELL / 2)) for (ci in gi * CELL / 2 until min(m.cw, (gi + 1) * CELL / 2)) {
                        if (top(m, ci, cj) < 0.96f * Curve.WHITE) continue
                        val y = s.y[2 * cj * m.w + 2 * ci].toFloat()
                        val u = s.u[cj * m.cw + ci] - 128f * FP
                        val v = s.v[cj * m.cw + ci] - 128f * FP
                        c[0] = s.curve.light(y + 1.402f * v) * k
                        c[1] = s.curve.light(y - 0.344136f * u - 0.714136f * v) * k
                        c[2] = s.curve.light(y + 1.772f * u) * k
                        if (max(c[0], max(c[1], c[2])) < 0.85f) continue
                        for (q in 0..2) sum[q][g] += c[q]
                        count[g]++
                    }
                }
            }
            val out = FloatArray(3 * n) { 1f }
            // from wide to narrow, as in [spread]
            var r = max(8, gw / 12)
            while (r >= 1) {
                val near = box(count, gw, gh, r)
                for (q in 0..2) {
                    val light = box(sum[q], gw, gh, r)
                    for (g in 0 until n) if (near[g] > 0.01f) { val sure = min(1f, near[g] / 2f); out[q * n + g] += (light[g] / near[g] - out[q * n + g]) * sure }
                }
                r /= 2
            }
            return out
        }

        /**
         * The darker frames show the lamp, a bare wall, an empty sky: places without anything to hold on to, where single
         * tiles slide. The hand moved the whole picture, so its shift, turn and stretch are worked out from the tiles
         * with real detail and applied everywhere.
         */
        private fun steady(motion: Array<IntArray>, m: Merged): Array<IntArray> {
            val cols = (m.w + Align.TILE - 1) / Align.TILE
            val n = motion[0].size
            val weight = FloatArray(n) { t ->
                val x0 = t % cols * Align.TILE
                val y0 = t / cols * Align.TILE
                var across = 0f
                var down = 0f
                var j = y0 + 1
                while (j < min(m.h - 2, y0 + Align.TILE)) {
                    var i = x0 + 1
                    while (i < min(m.w - 2, x0 + Align.TILE)) {
                        val p = j * m.w + i
                        if (m.y[p] < 0.85f * Curve.WHITE) {
                            val a = abs(m.y[p + 1] - m.y[p - 1]) - 10f * FP
                            val b = abs(m.y[p + m.w] - m.y[p - m.w]) - 10f * FP
                            if (a > 0) across += a
                            if (b > 0) down += b
                        }
                        i += 2
                    }
                    j += 2
                }
                // edges in both directions are needed; along a single straight edge a tile can slide
                min(min(across, down), 20_000f)
            }
            // Between two frames a hand shifts and turns the picture a little; it can't shear it. Starting from the shift that most
            // tiles agree on, and with the turn limited, things that moved by themselves can't tilt the whole frame.
            val rows = n / cols
            val cx = (cols - 1) / 2.0
            val cy = (rows - 1) / 2.0
            fun middle(v: IntArray): Double {
                val order = v.indices.filter { weight[it] > 0f }.sortedBy { v[it] }
                var rest = order.sumOf { weight[it].toDouble() } / 2
                for (t in order) { rest -= weight[t]; if (rest <= 0) return v[t].toDouble() }
                return 0.0
            }
            if (weight.all { it <= 0f }) return motion
            var mx = middle(motion[0])
            var my = middle(motion[1])
            var turn = 0.0
            var grow = 0.0
            repeat(12) { round ->
                val reach = max(1.5, 12.0 / (1 + round))
                var sw = 0.0; var sx = 0.0; var sy = 0.0; var ax = 0.0; var ay = 0.0
                val w = DoubleArray(n)
                for (t in 0 until n) if (weight[t] > 0f) {
                    val x = (t % cols - cx) * Align.TILE
                    val y = (t / cols - cy) * Align.TILE
                    val e = hypot(motion[0][t] - mx - grow * x + turn * y, motion[1][t] - my - turn * x - grow * y) / reach
                    w[t] = weight[t] / (1 + e * e * e * e)
                    sw += w[t]; sx += w[t] * x; sy += w[t] * y; ax += w[t] * motion[0][t]; ay += w[t] * motion[1][t]
                }
                if (sw <= 0.0) return@repeat
                val x0 = sx / sw; val y0 = sy / sw; val a0 = ax / sw; val b0 = ay / sw
                var size = 0.0; var t1 = 0.0; var g1 = 0.0
                for (t in 0 until n) if (w[t] > 0.0) {
                    val x = (t % cols - cx) * Align.TILE - x0
                    val y = (t / cols - cy) * Align.TILE - y0
                    val dx = motion[0][t] - a0
                    val dy = motion[1][t] - b0
                    size += w[t] * (x * x + y * y)
                    t1 += w[t] * (x * dy - y * dx)
                    g1 += w[t] * (x * dx + y * dy)
                }
                // pulled towards none where there is little to measure it by
                size += sw * 100.0 * 100.0
                turn = (t1 / size).coerceIn(-0.012, 0.012)
                grow = (g1 / size).coerceIn(-0.004, 0.004)
                mx = a0 - grow * x0 + turn * y0
                my = b0 - turn * x0 - grow * y0
            }
            return Array(2) { axis ->
                IntArray(n) { t ->
                    val x = (t % cols - cx) * Align.TILE
                    val y = (t / cols - cy) * Align.TILE
                    (if (axis == 0) mx + grow * x - turn * y else my + turn * x + grow * y).roundToInt()
                }
            }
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
                    // beyond the edge its last pixels go on: better than a strip without highlights
                    val sx = (2 * i + mx[t]).coerceIn(0, w - 2)
                    val sy = (2 * j + my[t]).coerceIn(0, d.h - 2)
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

        private fun addColour(m: Merged, ci: Int, cj: Int, out: FloatArray) {
            val y = m.y[2 * cj * m.w + 2 * ci].toFloat()
            val u = m.u[cj * m.cw + ci] - 128f * FP
            val v = m.v[cj * m.cw + ci] - 128f * FP
            out[0] += m.curve.light(y + 1.402f * v)
            out[1] += m.curve.light(y - 0.344136f * u - 0.714136f * v)
            out[2] += m.curve.light(y + 1.772f * u)
        }

        /** How the darker frames' brightness relates to that of the normal ones. */
        private class Match(val middle: Float, /** log2 of the ratio for each block */ val field: FloatArray, /** share of blocks that fit */ val agree: Float)

        /**
         * Measures, block by block, how many times brighter the normal frames are, wherever both show something, and
         * carries that on into the burnt areas from their edges. That makes the two fit together without a seam even if
         * the phone brightened the darker frames by itself. Whole blocks are compared, so noise doesn't count.
         */
        private fun match(m: Merged, s: Merged, nominal: Float, gw: Int, gh: Int): Match {
            val q = FloatArray(gw * gh)
            val weight = FloatArray(gw * gh)
            Rows.run(m.h / CELL) { from, to ->
                val qa = FloatArray(4)
                val qb = FloatArray(4)
                val ca = FloatArray(3)
                val cb = FloatArray(3)
                for (gj in from until to) for (gi in 0 until m.w / CELL) {
                    var a = 0f
                    var b = 0f
                    var ok = true
                    qa.fill(0f); qb.fill(0f); ca.fill(0f); cb.fill(0f)
                    for (j in gj * CELL until (gj + 1) * CELL) for (i in gi * CELL until (gi + 1) * CELL) {
                        val p = j * m.w + i
                        // one burnt-out colour is enough to make a pixel darker than it should be
                        if (s.y[p] == Merged.NONE || (i and 1 == 0 && j and 1 == 0 && top(m, i / 2, j / 2) > 0.9f * Curve.WHITE)) ok = false
                        val la = m.curve.light(m.y[p].toFloat())
                        val lb = s.curve.light(s.y[p].toFloat())
                        a += la
                        b += lb
                        val part = (i / (CELL / 2) and 1) + 2 * (j / (CELL / 2) and 1)
                        qa[part] += la
                        qb[part] += lb
                        if (i and 1 == 0 && j and 1 == 0) { addColour(m, i / 2, j / 2, ca); addColour(s, i / 2, j / 2, cb) }
                    }
                    a /= CELL * CELL
                    b /= CELL * CELL
                    // in the dark parts of the darker frames there is nothing but noise
                    if (!ok || a < 0.05f || b < 0.0008f) continue
                    q[gj * gw + gi] = ln(a / b) / LN2
                    // brighter blocks say more about what lies beyond white
                    val say = 0.05f + smooth(0.05f, 0.5f, a)
                    // A phone changes the brightness of a place, not its colour, and not one corner of a block against another.
                    // If that differs, the block shows two different things.
                    val sa = ca[0] + ca[1] + ca[2] + FLOOR
                    val sb = cb[0] + cb[1] + cb[2] + FLOOR / 8
                    val hue = (abs(ca[0] / sa - cb[0] / sb) + abs(ca[1] / sa - cb[1] / sb) + abs(ca[2] / sa - cb[2] / sb)) / 0.12f
                    var lo = Float.MAX_VALUE
                    var hi = 0f
                    for (t in 0..3) { val f = qa[t] / max(qb[t], 1e-6f); lo = min(lo, f); hi = max(hi, f) }
                    val torn = ln(hi / max(lo, 1e-6f)) / LN2 / 0.6f
                    weight[gj * gw + gi] = say / ((1 + hue * hue * hue * hue) * (1 + torn * torn * torn * torn)) + 1e-5f
                }
            }
            val known = q.indices.filter { weight[it] > 0f }
            if (known.size < 40) return Match(nominal, FloatArray(q.size) { ln(nominal) / LN2 }, 1f)
            val middle = known.map { q[it] }.sorted()[known.size / 2]
            // single blocks with a moving edge in them are far off: pull them in before they spread
            for (i in known) q[i] = q[i].coerceIn(middle - 2f, middle + 2f)
            // Where something moved, a block compares two different things. Such blocks differ from those around them, while
            // what the phone or a lamp does changes gently. They lose their say, round by round, so they don't cast shadows.
            val said = weight.copyOf()
            val size = max(gw, gh)
            val row = lines(q, said, gw, gh, middle)
            for (i in known) q[i] -= row[i / gw]
            // Strict first: small areas that contradict the rest have moved. If much of the picture contradicts the rest, it is the
            // phone that brightened whole regions, and those are followed as they are.
            fun settle(strict: Boolean): FloatArray {
                for (i in known) weight[i] = said[i]
                var even = spread(q, weight, said, gw, gh, if (strict) size / 3 else size / 12, strict)
                for ((reach, finest) in listOf(0.6f to if (strict) size / 6 else size / 24, 0.5f to if (strict) size / 12 else size / 24, 0.4f to size / 24, 0.3f to 2, 0.2f to 2)) {
                    for (i in known) { val e = (q[i] - even[i]) / reach; weight[i] = said[i] / (1 + e * e * e * e) }
                    even = spread(q, weight, said, gw, gh, finest, strict)
                }
                return even
            }
            fun fits(even: FloatArray) = known.count { abs(q[it] - even[it]) < 0.35f } / known.size.toFloat()
            var even = settle(strict = true)
            var agree = fits(even)
            if (agree < ENOUGH) { even = settle(strict = false); agree = fits(even) }
            for (i in even.indices) even[i] += row[i / gw]
            return Match(2f.pow(middle), even, agree)
        }

        /**
         * The sensor is read row by row, so a pulsing lamp changes whole rows at once, and nothing that moves does. The
         * middle value of each row's blocks, over a few rows; rows that show too little take it from the nearest that don't.
         */
        private fun lines(q: FloatArray, said: FloatArray, w: Int, h: Int, middle: Float): FloatArray {
            val near = max(1, h / 60)
            val out = FloatArray(h) { j ->
                val v = ArrayList<Float>()
                val from = max(0, j - near)
                val to = min(h - 1, j + near)
                for (y in from..to) for (x in 0 until w) if (said[y * w + x] > 0.02f) v += q[y * w + x]
                if (v.size < w * (to - from + 1) / 4) Float.NaN else { v.sort(); v[v.size / 2] }
            }
            val full = out.indices.filter { !out[it].isNaN() }
            if (full.isEmpty()) return FloatArray(h) { middle }
            val filled = FloatArray(h) { j ->
                val a = full.lastOrNull { it <= j } ?: full.first()
                val b = full.firstOrNull { it >= j } ?: full.last()
                if (a == b) out[a] else out[a] + (out[b] - out[a]) * (j - a) / (b - a)
            }
            return box(filled, 1, h, near)
        }

        /** Smooths [q] and fills its gaps from the nearest known places, the nearer the better. */
        private fun spread(q: FloatArray, weight: FloatArray, said: FloatArray, w: Int, h: Int, finest: Int, strict: Boolean): FloatArray {
            var out = FloatArray(q.size)
            // from wide to narrow: each round overrules the one before where it has something to go by
            var r = max(w, h) / 3
            while (r >= max(2, finest)) {
                val sum = box(FloatArray(q.size) { q[it] * weight[it] }, w, h, r)
                val n = box(weight, w, h, r)
                val all = box(said, w, h, r)
                val before = out
                out = FloatArray(q.size) { i ->
                    // a place where most blocks have lost their say keeps what its wider surroundings tell
                    val sure = (n[i] / 0.06f).coerceAtMost(1f) * if (strict) smooth(0.2f, 0.6f, n[i] / max(all[i], 1e-6f)) else 1f
                    if (n[i] > 1e-6f) before[i] + (sum[i] / n[i] - before[i]) * sure else before[i]
                }
                r /= 2
            }
            return box(out, w, h, 2)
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
