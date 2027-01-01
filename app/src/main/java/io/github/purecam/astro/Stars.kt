package io.github.purecam.astro

import io.github.purecam.camera.Rows
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * One RAW frame: brightness of every sensor pixel above black, scaled so that a full pixel is [FULL].
 * [colour] of the four pixels of a 2×2 cell, row by row: 0 red, 1 green, 2 blue.
 */
class Mosaic(val w: Int, val h: Int, val colour: IntArray, val px: ShortArray) {
    companion object { const val FULL = 16000 }
}

class Star(val x: Float, val y: Float, val flux: Float, /** width at half height, in sensor pixels */ val width: Float)

/** Stars of a frame, brightest first, and what the sky between them looks like. */
class StarField(val stars: List<Star>, /** noise of a 2×2 cell */ val noise: Float, val sky: Float) {
    val width: Float get() = stars.take(60).map { it.width }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2] }
}

object StarFinder {
    private const val BLOCK = 64
    private const val MOST = 400

    /** Spread of a single pixel, from differences between neighbours of one colour. */
    fun noise(m: Mosaic): Float {
        val v = IntArray(4096) { k ->
            val p = (k * 7919L * 29 % (m.w * (m.h - 2L))).toInt()
            abs(m.px[p] - m.px[p + 2 * m.w])
        }.also { it.sort() }
        return max(2f, v[2048] * 1.05f)
    }

    fun find(m: Mosaic): StarField {
        val w = m.w / 2
        val h = m.h / 2
        val g = FloatArray(w * h)
        Rows.run(h) { from, to ->
            for (j in from until to) for (i in 0 until w) {
                val p = 2 * j * m.w + 2 * i
                g[j * w + i] = (m.px[p] + m.px[p + 1] + m.px[p + m.w] + m.px[p + m.w + 1]).toFloat()
            }
        }
        val bw = max(1, w / BLOCK)
        val bh = max(1, h / BLOCK)
        val level = FloatArray(bw * bh)
        val spread = FloatArray(bw * bh)
        Rows.run(bh) { from, to ->
            val v = FloatArray(256)
            for (b in from until to) for (a in 0 until bw) {
                for (k in 0 until 256) v[k] = g[(b * BLOCK + (k / 16) * 4) * w + a * BLOCK + (k % 16) * 4]
                v.sort()
                level[b * bw + a] = v[128]
                spread[b * bw + a] = (v[128] - v[41]) // one sigma below the middle; stars only pull the other side
            }
        }
        fun smooth(f: FloatArray, i: Int, j: Int): Float {
            val x = ((i - BLOCK / 2f) / BLOCK).coerceIn(0f, bw - 1f)
            val y = ((j - BLOCK / 2f) / BLOCK).coerceIn(0f, bh - 1f)
            val a = min(x.toInt(), max(0, bw - 2))
            val b = min(y.toInt(), max(0, bh - 2))
            val a1 = min(a + 1, bw - 1)
            val b1 = min(b + 1, bh - 1)
            val fx = x - a
            val fy = y - b
            return (f[b * bw + a] * (1 - fx) + f[b * bw + a1] * fx) * (1 - fy) + (f[b1 * bw + a] * (1 - fx) + f[b1 * bw + a1] * fx) * fy
        }
        val found = Rows.map(h) { from, to ->
            val out = ArrayList<Star>()
            for (j in max(4, from) until min(h - 4, to)) for (i in 4 until w - 4) {
                val p = j * w + i
                val c = g[p]
                if (c <= g[p - 1] || c < g[p + 1] || c <= g[p - w] || c < g[p + w] || c <= g[p - w - 1] || c < g[p + w + 1] || c <= g[p - w + 1] || c < g[p + w - 1]) continue
                val back = smooth(level, i, j)
                val s = max(smooth(spread, i, j), 2f)
                val top = c - back
                if (top < 6 * s) continue
                // light of a star reaches the neighbours and is gone a few pixels further; that of a hot pixel or a lamp isn't
                val near = (g[p - 1] + g[p + 1] + g[p - w] + g[p + w]) - 4 * back
                val far = (g[p - 4] + g[p + 4] + g[p - 4 * w] + g[p + 4 * w]) - 4 * back
                if (near < 0.28f * top || far > 1.6f * top) continue
                var sum = 0f
                var sx = 0f
                var sy = 0f
                for (dy in -2..2) for (dx in -2..2) {
                    val v = max(0f, g[p + dy * w + dx] - back - s)
                    sum += v; sx += v * dx; sy += v * dy
                }
                if (sum <= 0f) continue
                sx /= sum; sy /= sum
                var xx = 0f
                var yy = 0f
                var xy = 0f
                for (dy in -2..2) for (dx in -2..2) {
                    val v = max(0f, g[p + dy * w + dx] - back - s)
                    xx += v * (dx - sx) * (dx - sx); yy += v * (dy - sy) * (dy - sy); xy += v * (dx - sx) * (dy - sy)
                }
                // stars are round; pieces of a satellite's trail or of a roof edge are not
                val half = (xx + yy) / 2
                val lean = hypot((xx - yy) / 2, xy)
                if (half <= 0f || (half - lean) < 0.3f * (half + lean)) continue
                out += Star((i + sx) * 2 + 0.5f, (j + sy) * 2 + 0.5f, sum, 2.355f * sqrt(half / sum) * 2)
            }
            out
        }.flatten().sortedByDescending { it.flux }.take(MOST)
        fun mid(f: FloatArray) = f.sortedArray().let { it[it.size / 2] }
        return StarField(found, mid(spread), mid(level))
    }
}

/**
 * Where each point of the first frame lies in another one. The sky turns and the lens bends straight lines a
 * little, so a plain shift is not enough: x and y each follow a curved surface.
 */
class SkyMap(private val c: DoubleArray, private val w: Int, private val h: Int) {
    fun x(px: Double, py: Double) = at(0, px, py)
    fun y(px: Double, py: Double) = at(6, px, py)

    private fun at(o: Int, px: Double, py: Double): Double {
        val u = px / w - 0.5
        val v = py / w - 0.5 * h / w
        return c[o] + u * (c[o + 1] + u * c[o + 3] + v * c[o + 4]) + v * (c[o + 2] + v * c[o + 5])
    }

    /** Coefficients of x and y along row [py]: value = a + b·px + c·px². */
    fun row(o: Int, py: Double, out: DoubleArray) {
        val v = py / w - 0.5 * h / w
        val a0 = c[o] + v * (c[o + 2] + v * c[o + 5])
        val a1 = c[o + 1] + v * c[o + 4]
        val a2 = c[o + 3]
        out[0] = a0 - 0.5 * a1 + 0.25 * a2
        out[1] = (a1 - a2) / w
        out[2] = a2 / w / w
    }

    fun shifted(dx: Double, dy: Double) = SkyMap(c.copyOf().also { it[0] += dx; it[6] += dy }, w, h)

    /** Carries the movement from [before] to this one on by [steps] frames. */
    fun onward(before: SkyMap, steps: Double) = SkyMap(DoubleArray(12) { c[it] + (c[it] - before.c[it]) * steps }, w, h)

    companion object {
        fun none(w: Int, h: Int) = SkyMap(doubleArrayOf(0.5 * w, w.toDouble(), 0.0, 0.0, 0.0, 0.0, 0.5 * h, 0.0, w.toDouble(), 0.0, 0.0, 0.0), w, h)

        /** Best fit through pairs of points; the more pairs, the more freedom it gets. Null if they don't determine one. */
        fun fit(from: List<Star>, to: List<Star>, w: Int, h: Int, guess: SkyMap): SkyMap? {
            val n = from.size
            if (n < 3) return null
            val terms = if (n >= 24) 6 else if (n >= 8) 3 else 1
            val a = Array(terms) { DoubleArray(terms) }
            val bx = DoubleArray(terms)
            val by = DoubleArray(terms)
            val t = DoubleArray(6)
            for (k in 0 until n) {
                val u = from[k].x.toDouble() / w - 0.5
                val v = from[k].y.toDouble() / w - 0.5 * h / w
                t[0] = 1.0; t[1] = u; t[2] = v; t[3] = u * u; t[4] = u * v; t[5] = v * v
                // fits the difference to the guess, so what the pairs don't determine stays as it was
                val dx = to[k].x - guess.x(from[k].x.toDouble(), from[k].y.toDouble())
                val dy = to[k].y - guess.y(from[k].x.toDouble(), from[k].y.toDouble())
                for (r in 0 until terms) { bx[r] += t[r] * dx; by[r] += t[r] * dy; for (s in 0 until terms) a[r][s] += t[r] * t[s] }
            }
            for (r in 1 until terms) a[r][r] += n * (if (r < 3) 1e-5 else 2e-4)
            val sx = solve(a, bx) ?: return null
            val sy = solve(a, by) ?: return null
            return SkyMap(DoubleArray(12) { i -> guess.c[i] + (if (i % 6 < terms) (if (i < 6) sx else sy)[i % 6] else 0.0) }, w, h)
        }

        fun solve(m: Array<DoubleArray>, b: DoubleArray): DoubleArray? {
            val n = b.size
            val a = Array(n) { m[it].copyOf(n + 1).also { r -> r[n] = b[it] } }
            for (i in 0 until n) {
                val p = (i until n).maxByOrNull { abs(a[it][i]) }!!
                if (abs(a[p][i]) < 1e-12) return null
                val s = a[p]; a[p] = a[i]; a[i] = s
                for (r in 0 until n) if (r != i) {
                    val f = a[r][i] / a[i][i]
                    for (k in i..n) a[r][k] -= f * a[i][k]
                }
            }
            return DoubleArray(n) { a[it][n] / a[it][it] }
        }
    }
}

/** Follows the stars from frame to frame. */
class Tracker(private val first: StarField, private val w: Int, private val h: Int) {
    private var last = SkyMap.none(w, h)
    private var before: SkyMap? = null
    private var lastIndex = 0
    private var stepSize = 1.0

    class Match(val map: SkyMap, val stars: Int, val error: Float)

    /** [index]: number of the frame in the run, which tells how far the sky has moved on. */
    fun follow(field: StarField, index: Int): Match? {
        val gap = (index - lastIndex).coerceAtLeast(1)
        val guess = before?.let { last.onward(it, gap / stepSize) } ?: last
        val m = refine(field, guess, 12f) ?: jump(field, guess)?.let { refine(field, it, 14f) } ?: jump(field, last)?.let { refine(field, it, 14f) } ?: return null
        before = last
        last = m.map
        stepSize = gap.toDouble()
        lastIndex = index
        return m
    }

    private fun refine(field: StarField, start: SkyMap, reach: Float): Match? {
        val grid = Grid(field.stars, w, h)
        var map = start
        var a: List<Star> = emptyList()
        var b: List<Star> = emptyList()
        var r = reach
        repeat(6) {
            val from = ArrayList<Star>()
            val to = ArrayList<Star>()
            for (s in first.stars) grid.nearest(map.x(s.x.toDouble(), s.y.toDouble()).toFloat(), map.y(s.x.toDouble(), s.y.toDouble()).toFloat(), r)?.let { from += s; to += it }
            map = SkyMap.fit(from, to, w, h, map) ?: return null
            a = from; b = to
            r = max(2.5f, r * 0.6f)
        }
        val few = min(first.stars.size, field.stars.size)
        if (a.size < max(5, few / 4)) return null
        val e = a.indices.map { hypot(map.x(a[it].x.toDouble(), a[it].y.toDouble()) - b[it].x, map.y(a[it].x.toDouble(), a[it].y.toDouble()) - b[it].y) }.sorted()
        val mid = e[e.size / 2].toFloat()
        // chance pairs lie anywhere within reach, real ones close to the middle
        return if (mid < 1.3f) Match(map, a.size, mid) else null
    }

    /** The phone was nudged: finds the shift that most bright stars agree on. */
    private fun jump(field: StarField, guess: SkyMap): SkyMap? {
        val votes = HashMap<Int, Int>()
        val reach = 600
        val cell = 10
        val from = first.stars.take(70)
        val to = field.stars.take(70)
        fun key(dx: Double, dy: Double) = (floor((dx + reach) / cell).toInt() shl 12) or floor((dy + reach) / cell).toInt()
        for (s in from) {
            val x = guess.x(s.x.toDouble(), s.y.toDouble())
            val y = guess.y(s.x.toDouble(), s.y.toDouble())
            for (t in to) {
                val dx = t.x - x
                val dy = t.y - y
                if (abs(dx) >= reach - cell || abs(dy) >= reach - cell) continue
                // half-overlapping cells, so a cluster of votes is never split
                for (o in 0 until 4) votes.merge(key(dx + (o and 1) * cell / 2, dy + (o shr 1) * cell / 2) or (o shl 28), 1, Int::plus)
            }
        }
        val best = votes.maxByOrNull { it.value } ?: return null
        if (best.value < 5) return null
        val o = best.key ushr 28 and 3
        val k = best.key and 0x0fffffff
        val dx = ((k shr 12) + 0.5) * cell - reach - (o and 1) * cell / 2
        val dy = ((k and 4095) + 0.5) * cell - reach - (o shr 1) * cell / 2
        return guess.shifted(dx, dy)
    }

    private class Grid(stars: List<Star>, w: Int, h: Int) {
        private val cell = 32
        private val cols = w / cell + 1
        private val rows = h / cell + 1
        private val cells = arrayOfNulls<ArrayList<Star>>(cols * rows)
        init {
            for (s in stars) {
                val k = (s.y / cell).toInt().coerceIn(0, rows - 1) * cols + (s.x / cell).toInt().coerceIn(0, cols - 1)
                (cells[k] ?: ArrayList<Star>().also { cells[k] = it }) += s
            }
        }
        fun nearest(x: Float, y: Float, r: Float): Star? {
            var best: Star? = null
            var d = r
            val c0 = ((x - r) / cell).toInt().coerceIn(0, cols - 1); val c1 = ((x + r) / cell).toInt().coerceIn(0, cols - 1)
            val r0 = ((y - r) / cell).toInt().coerceIn(0, rows - 1); val r1 = ((y + r) / cell).toInt().coerceIn(0, rows - 1)
            for (j in r0..r1) for (i in c0..c1) cells[j * cols + i]?.forEach { s ->
                val e = hypot(s.x - x, s.y - y)
                if (e < d) { d = e; best = s }
            }
            return best
        }
    }
}
