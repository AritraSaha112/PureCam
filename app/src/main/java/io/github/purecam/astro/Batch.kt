package io.github.purecam.astro

import io.github.purecam.camera.Rows
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/** Reads [rows] rows of frame [k] from row [y0] on, as raw sensor values. Called from several threads. */
fun interface FrameRows { fun read(k: Int, y0: Int, rows: Int, out: ShortArray) }

/**
 * What a handful of frames have in common. The stars move on from frame to frame, the sensor and the lens don't:
 * the middle value of each pixel shows the sky's glow through the lens and the warm pixels, without any stars.
 */
class Common(/** calibrated like a frame */ val picture: Mosaic, /** sensor position and how much too bright, packed */ private val warm: LongArray) {
    val warmPixels: Int get() = warm.size

    /** Takes the warm pixels' surplus off a calibrated frame. */
    fun clean(m: Mosaic, noise: Float) {
        val px = m.px
        val w = m.w
        for (e in warm) {
            val p = (e shr 16).toInt()
            val d = (e and 0xffff).toShort().toInt()
            // a very hot pixel's noise drowns what it saw: its neighbours of the same colour know better
            px[p] = (if (d > 10 * noise || px[p] > 0.9f * Mosaic.FULL) (px[p - 2] + px[p + 2] + px[p - 2 * w] + px[p + 2 * w]) / 4 else px[p] - d).toShort()
        }
    }

    companion object {
        private const val STRIP = 32

        /** Middle value of each pixel over [n] frames. In raw units × [scale]. */
        fun middle(n: Int, w: Int, h: Int, scale: Int, from: FrameRows): ShortArray {
            val out = ShortArray(w * h)
            Rows.run((h + STRIP - 1) / STRIP) { a, b ->
                val part = Array(n) { ShortArray(w * STRIP) }
                val v = IntArray(n)
                val lo = n / 4
                val hi = n - lo
                for (s in a until b) {
                    val y0 = s * STRIP
                    val rows = min(STRIP, h - y0)
                    for (k in 0 until n) from.read(k, y0, rows, part[k])
                    for (p in 0 until rows * w) {
                        for (k in 0 until n) {
                            val x = part[k][p].toInt() and 0xffff
                            var j = k
                            while (j > 0 && v[j - 1] > x) { v[j] = v[j - 1]; j-- }
                            v[j] = x
                        }
                        var sum = 0
                        for (k in lo until hi) sum += v[k]
                        out[y0 * w + p] = ((sum * scale + (hi - lo) / 2) / (hi - lo)).toShort()
                    }
                }
            }
            return out
        }

        /** [warmth]: look for warm pixels too; needs several frames, or stars would be taken for them. */
        fun of(picture: Mosaic, warmth: Boolean): Common {
            if (!warmth) return Common(picture, LongArray(0))
            val w = picture.w
            val h = picture.h
            val px = picture.px
            // how far each pixel stands out from those of its own colour around it
            val out = ShortArray(w * h)
            Rows.run(h) { from, to ->
                val v = IntArray(8)
                for (j in max(2, from) until min(h - 2, to)) for (i in 2 until w - 2) {
                    val p = j * w + i
                    v[0] = px[p - 2 * w - 2].toInt(); v[1] = px[p - 2 * w].toInt(); v[2] = px[p - 2 * w + 2].toInt(); v[3] = px[p - 2].toInt()
                    v[4] = px[p + 2].toInt(); v[5] = px[p + 2 * w - 2].toInt(); v[6] = px[p + 2 * w].toInt(); v[7] = px[p + 2 * w + 2].toInt()
                    java.util.Arrays.sort(v)
                    out[p] = (px[p] - (v[3] + v[4]) / 2).coerceIn(-32768, 32767).toShort()
                }
            }
            val sample = IntArray(8192) { abs(out[((it * 7919L * 31) % (w.toLong() * h)).toInt()].toInt()) }.also { it.sort() }
            val limit = max(4f, 5f * 1.48f * sample[4096])
            val found = Rows.map(h) { from, to ->
                val list = ArrayList<Long>()
                for (j in max(4, from) until min(h - 4, to)) for (i in 4 until w - 4) {
                    val p = j * w + i
                    val d = out[p].toInt()
                    if (abs(d) < limit) continue
                    // light from outside falls on more than one pixel
                    val near = max(max(abs(out[p - 1].toInt()), abs(out[p + 1].toInt())), max(abs(out[p - w].toInt()), abs(out[p + w].toInt())))
                    if (near > 0.45f * abs(d)) continue
                    list += (p.toLong() shl 16) or (d and 0xffff).toLong()
                }
                list
            }.flatten()
            return Common(picture, found.toLongArray())
        }
    }
}

/** Brightness of the sky on a coarse grid, for each colour. */
class Levels(val x: FloatArray, val y: FloatArray, val value: Array<FloatArray>, /** how uneven each block is in itself */ val rough: FloatArray) {
    companion object {
        const val COLS = 32
        const val ROWS = 24
        private const val SIDE = 13

        fun of(m: Mosaic): Levels {
            val w = m.w
            val h = m.h
            val x = FloatArray(COLS * ROWS)
            val y = FloatArray(COLS * ROWS)
            val value = Array(3) { FloatArray(COLS * ROWS) }
            val rough = FloatArray(COLS * ROWS)
            // spacing of the samples: a block covers its share of the picture, so single stars hardly count
            val gap = (min(w / COLS, h / ROWS) / SIDE).coerceIn(2, 8) and 1.inv()
            val side = gap * SIDE
            Rows.run(ROWS) { from, to ->
                val v = Array(3) { IntArray(2 * SIDE * SIDE) }
                val n = IntArray(3)
                for (b in from until to) for (a in 0 until COLS) {
                    val k = b * COLS + a
                    val x0 = (w - side - 2) * a / (COLS - 1) and 1.inv()
                    val y0 = (h - side - 2) * b / (ROWS - 1) and 1.inv()
                    x[k] = (x0 + side / 2f) / w
                    y[k] = (y0 + side / 2f) / h
                    n.fill(0)
                    for (j in 0 until SIDE) for (i in 0 until SIDE) for (q in 0 until 4) {
                        val c = m.colour[q]
                        v[c][n[c]++] = m.px[(y0 + j * gap + (q shr 1)) * w + x0 + i * gap + (q and 1)].toInt()
                    }
                    for (c in 0 until 3) {
                        java.util.Arrays.sort(v[c], 0, n[c])
                        // sensor values are whole numbers: the mean of the middle ones is finer than the median
                        var sum = 0f
                        for (i in n[c] / 4 until n[c] * 3 / 4) sum += v[c][i]
                        value[c][k] = sum / (n[c] * 3 / 4 - n[c] / 4)
                    }
                    rough[k] = (v[1][n[1] * 9 / 10] - v[1][n[1] / 10]).toFloat()
                }
            }
            return Levels(x, y, value, rough)
        }
    }
}

/**
 * How bright the empty sky is at each point. Lenses of phones lose two thirds of the light and more towards the corners, and
 * not the same share of each colour; street lights and the Moon add a slope. The first is round and steep, so the fit
 * has high powers of the distance from the middle; what is left over is taken from the surroundings of each point.
 */
class Glow private constructor(private val cells: FloatArray) {
    /** [x], [y] in pixels of a [w]×[h] picture. */
    fun at(x: Int, y: Int, w: Int, h: Int): Float {
        val gx = (x.toFloat() / w * NX).coerceIn(0f, NX - 0.001f)
        val gy = (y.toFloat() / h * NY).coerceIn(0f, NY - 0.001f)
        val a = gx.toInt()
        val b = gy.toInt()
        val fx = gx - a
        val fy = gy - b
        val p = b * (NX + 1) + a
        return (cells[p] * (1 - fx) + cells[p + 1] * fx) * (1 - fy) + (cells[p + NX + 1] * (1 - fx) + cells[p + NX + 2] * fx) * fy
    }

    /** This glow for a frame whose sky is a little different: haze drifting by, the Moon rising. */
    fun adjusted(x: FloatArray, y: FloatArray, level: FloatArray): Glow {
        val off = FloatArray(level.size) { level[it] - at((x[it] * 4096).toInt(), (y[it] * 4096).toInt(), 4096, 4096) }
        val c = solve(x, y, off, FloatArray(off.size) { 1f }, 3) ?: return this
        return Glow(FloatArray(cells.size) { cells[it] + value(c, (it % (NX + 1)) / NX.toDouble(), (it / (NX + 1)) / NY.toDouble()) })
    }

    companion object {
        private const val NX = 96
        private const val NY = 72
        private const val ALL = 15

        private fun terms(x: Double, y: Double, out: DoubleArray) {
            val u = 2 * x - 1
            val v = (2 * y - 1) * 0.75
            val r = (u * u + v * v) / 1.5625 // 1 in the corners
            out[0] = 1.0
            if (out.size > 2) { out[1] = u; out[2] = v }
            if (out.size < ALL) return
            out[3] = u * u; out[4] = u * v; out[5] = v * v
            out[6] = u * u * u; out[7] = u * u * v; out[8] = u * v * v; out[9] = v * v * v
            out[10] = r * r; out[11] = r * r * r; out[12] = r * r * r * r
            out[13] = u * r * r; out[14] = v * r * r
        }

        private fun value(c: DoubleArray, x: Double, y: Double): Float {
            val t = DoubleArray(c.size)
            terms(x, y, t)
            var s = 0.0
            for (i in c.indices) s += c[i] * t[i]
            return s.toFloat()
        }

        /** Robust least squares: blocks that don't fit (trees, lamps, large nebulae) lose their say. */
        private fun solve(x: FloatArray, y: FloatArray, z: FloatArray, trust: FloatArray, n: Int, weight: FloatArray = trust.copyOf(), fine: Float = 0.05f): DoubleArray? {
            var c: DoubleArray? = null
            val t = DoubleArray(n)
            // start from the middle value, so that trees along the bottom don't bend the very first fit
            repeat(14) { round ->
                val a = Array(n) { DoubleArray(n) }
                val b = DoubleArray(n)
                var sum = 0.0
                for (k in z.indices) {
                    terms(x[k].toDouble(), y[k].toDouble(), t)
                    val w = weight[k].toDouble()
                    sum += w
                    for (r in 0 until n) { b[r] += w * t[r] * z[k]; for (s in 0 until n) a[r][s] += w * t[r] * t[s] }
                }
                if (sum < 2.0 * n) return c
                for (r in 1 until n) a[r][r] += 1e-5 * sum
                c = SkyMap.solve(a, b) ?: return c
                val off = FloatArray(z.size) { z[it] - value(c!!, x[it].toDouble(), y[it].toDouble()) }
                val s = off.indices.filter { trust[it] > 0.5f }.map { abs(off[it]) }.sorted().let { if (it.isEmpty()) 1f else it[it.size / 2] }.coerceAtLeast(fine)
                val reach = s * max(3f, 9f - round)
                for (k in z.indices) { val e = off[k] / reach; weight[k] = trust[k] / (1 + e * e * e * e) }
            }
            return c
        }

        /** [x], [y]: middles of the blocks, 0..1 across the picture; [cols] of them per row. */
        fun fit(x: FloatArray, y: FloatArray, z: FloatArray, rough: FloatArray, cols: Int): Glow {
            // The lens takes a share of the light, and the glow over a town fades by a share per degree: as logarithms
            // both become simple sums. That needs a sky well above zero, which a finished stack no longer has.
            val s = z.sortedArray()
            val middle = s[s.size / 2]
            if (middle > 20f && s[s.size / 10] > 0.05f * middle) {
                val low = 0.02f * middle
                val g = surface(x, y, FloatArray(z.size) { ln(max(z[it], low)) }, rough, cols, 0.002f)
                return Glow(FloatArray(g.size) { exp(g[it].coerceAtMost(11f)) })
            }
            return Glow(surface(x, y, z, rough, cols, 0.05f))
        }

        private fun surface(x: FloatArray, y: FloatArray, z: FloatArray, rough: FloatArray, cols: Int, fine: Float): FloatArray {
            val usual = rough.sortedArray()[rough.size / 2].coerceAtLeast(1f)
            // a block with an edge in it (a roof, a palm) isn't sky
            val trust = FloatArray(z.size) { if (rough[it] > 2.2f * usual) 0.05f else 1f }
            val weight = trust.copyOf()
            val c = solve(x, y, z, trust, ALL, weight, fine) ?: DoubleArray(1) { z.sortedArray()[z.size / 2].toDouble() }
            val rows = z.size / cols
            val rest = FloatArray(z.size) { (z[it] - value(c, x[it].toDouble(), y[it].toDouble())) * weight[it] }
            val near = smooth(rest, cols, rows)
            val n = smooth(weight, cols, rows)
            val left = FloatArray(z.size) { near[it] / max(n[it], 0.25f) }
            return FloatArray((NX + 1) * (NY + 1)) { i ->
                val px = (i % (NX + 1)) / NX.toFloat()
                val py = (i / (NX + 1)) / NY.toFloat()
                val gx = ((px - x[0]) / (x[cols - 1] - x[0]) * (cols - 1)).coerceIn(0f, cols - 1.001f)
                val gy = ((py - y[0]) / (y[z.size - 1] - y[0]) * (rows - 1)).coerceIn(0f, rows - 1.001f)
                val a = gx.toInt()
                val b = gy.toInt()
                val fx = gx - a
                val fy = gy - b
                val p = b * cols + a
                value(c, px.toDouble(), py.toDouble()) + (left[p] * (1 - fx) + left[p + 1] * fx) * (1 - fy) + (left[p + cols] * (1 - fx) + left[p + cols + 1] * fx) * fy
            }
        }

        /** Two passes of a box 5 blocks wide: a sixth of the picture, far wider than anything worth photographing. */
        private fun smooth(f: FloatArray, cols: Int, rows: Int): FloatArray {
            var s = f
            repeat(2) {
                val t = s
                s = FloatArray(f.size) { p ->
                    val i = p % cols
                    val j = p / cols
                    var sum = 0f
                    for (b in j - 2..j + 2) for (a in i - 2..i + 2) if (a in 0 until cols && b in 0 until rows) sum += t[b * cols + a]
                    sum / 25
                }
            }
            return s
        }
    }
}
