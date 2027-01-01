package io.github.purecam.astro

import io.github.purecam.camera.PixelSink
import io.github.purecam.camera.Rows
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Average of frames taken with the lens covered: the sensor's own glow and hot pixels. In raw sensor units × [scale]. */
class Dark(val w: Int, val h: Int, val scale: Int, val px: ShortArray)

/** Turns sensor values into a [Mosaic]: takes off black (or a dark frame) and repairs single hot pixels. */
object Calibrate {
    /** [raw]: sensor values × [scale] as unsigned shorts, overwritten with the result. [repair]: remove single hot pixels. */
    fun run(raw: ShortArray, w: Int, h: Int, colour: IntArray, black: FloatArray, white: Float, dark: Dark?, scale: Int = 1, repair: Boolean = true): Mosaic {
        val k = Mosaic.FULL / (white - black.min())
        val d = dark?.takeIf { it.w == w && it.h == h }
        Rows.run(h) { from, to ->
            for (j in from until to) for (i in 0 until w) {
                val p = j * w + i
                val v = (raw[p].toInt() and 0xffff) / scale.toFloat()
                val zero = if (d != null) (d.px[p].toInt() and 0xffff) / d.scale.toFloat() else black[(j and 1) * 2 + (i and 1)]
                // room is left below zero: cutting noise off there would brighten the sky unevenly
                raw[p] = ((v - zero) * k).toInt().coerceIn(-Mosaic.FULL, 2 * Mosaic.FULL).toShort()
            }
        }
        if (repair) hotPixels(raw, w, h)
        return Mosaic(w, h, colour, raw)
    }

    /** A hot pixel stands out from its neighbours of the same colour while the pixels right next to it don't; a star lights those too. */
    private fun hotPixels(px: ShortArray, w: Int, h: Int) {
        val sample = IntArray(4096) { k ->
            val p = ((k * 7919L * 13) % (w * (h - 4L))).toInt() + 2 * w
            abs(px[p] - px[if (p % w < w - 2) p + 2 else p - 2])
        }.also { it.sort() }
        val s = max(8f, sample[2048] * 1.05f) // spread of single pixels, whatever the glow of the sky
        fun around(p: Int) = (px[p - 2] + px[p + 2] + px[p - 2 * w] + px[p + 2 * w]) / 4f
        // rows are repaired from their neighbours, which must still be the original ones: collect first, then write
        val fixes = Rows.map(h) { from, to ->
            val out = ArrayList<Long>()
            for (j in max(3, from) until min(h - 3, to)) for (i in 3 until w - 3) {
                val p = j * w + i
                val a = px[p - 2].toInt(); val b = px[p + 2].toInt(); val c = px[p - 2 * w].toInt(); val d = px[p + 2 * w].toInt()
                val high = max(max(a, b), max(c, d))
                if (px[p] - high < 5 * s) continue
                val up = px[p] - (a + b + c + d) / 4f
                if (high - min(min(a, b), min(c, d)) > 0.35f * up + 4 * s) continue
                val near = (px[p - 1] + px[p + 1] + px[p - w] + px[p + w] - around(p - 1) - around(p + 1) - around(p - w) - around(p + w)) / 4
                if (near > 0.14f * up) continue
                out += (p.toLong() shl 16) or ((a + b + c + d) / 4 and 0xffff).toLong()
            }
            out
        }
        for (part in fixes) for (f in part) px[(f shr 16).toInt()] = (f and 0xffff).toShort()
    }
}

/**
 * Adds up frames of a turning sky. Every colour is taken straight from the sensor pixels of that colour, placed
 * where the stars say they belong, so nothing is interpolated twice. Light that shows up in one frame only
 * (satellites, aircraft) is left out. [step] 2 keeps half the width and height, for phones short of memory.
 */
class Stack(private val w: Int, private val h: Int, val step: Int, private val colour: IntArray) {
    val outW = w / step
    val outH = h / step
    private val mean = FloatArray(outW * outH * 3)
    private val count = ShortArray(outW * outH)
    var frames = 0
        private set
    /** Values left out as satellites and the like, as a share of all. */
    var rejected = 0f
        private set

    /** [noise]: spread of one sensor pixel in the dark sky. The frame's sky glow is taken off, so frames with haze or moonlight fit the others. */
    fun add(m: Mosaic, map: SkyMap, noise: Float, common: Array<Glow>) {
        val px = m.px
        val sky = 0f
        val now = Levels.of(m)
        val glow = Array(3) { common[it].adjusted(now.x, now.y, now.value[it]) }
        // for each colour, the one or two places it has in a cell
        val spots = Array(3) { c -> (0 until 4).filter { colour[it] == c }.toIntArray() }
        val drops = Rows.map(outH) { from, to ->
            val rx = DoubleArray(3)
            val ry = DoubleArray(3)
            val v = FloatArray(3)
            var out = 0L
            val near = FloatArray(3)
            val far = FloatArray(3)
            for (oy in from until to) {
                val py = (oy + 0.5) * step - 0.5
                map.row(0, py, rx)
                map.row(6, py, ry)
                for (ox in 0 until outW) {
                    if (ox % 32 == 0) for (q in 0..1) {
                        val gx = (ox + q * 32 + 0.5) * step - 0.5
                        val ax = (rx[0] + gx * (rx[1] + gx * rx[2])).toInt()
                        val ay = (ry[0] + gx * (ry[1] + gx * ry[2])).toInt()
                        for (c in 0 until 3) (if (q == 0) near else far)[c] = glow[c].at(ax, ay, w, h)
                    }
                    val part = (ox % 32) / 32f
                    val x = (ox + 0.5) * step - 0.5
                    val sx = (rx[0] + x * (rx[1] + x * rx[2])).toFloat()
                    val sy = (ry[0] + x * (ry[1] + x * ry[2])).toFloat()
                    if (sx < 2f || sy < 2f || sx > w - 4f || sy > h - 4f) continue
                    for (c in 0 until 3) {
                        val at = spots[c]
                        var s = 0f
                        for (q in at) {
                            val qx = (sx - (q and 1)) * 0.5f
                            val qy = (sy - (q shr 1)) * 0.5f
                            val ix = qx.toInt()
                            val iy = qy.toInt()
                            val fx = qx - ix
                            val fy = qy - iy
                            val p = (iy * 2 + (q shr 1)) * w + ix * 2 + (q and 1)
                            s += (px[p] * (1 - fx) + px[p + 2] * fx) * (1 - fy) + (px[p + 2 * w] * (1 - fx) + px[p + 2 * w + 2] * fx) * fy
                        }
                        v[c] = s / at.size - near[c] - (far[c] - near[c]) * part
                    }
                    val o = oy * outW + ox
                    val n = count[o].toInt()
                    if (n == 0) {
                        for (c in 0 until 3) mean[o * 3 + c] = v[c]
                        count[o] = 1
                        continue
                    }
                    var high = false
                    var low = false
                    val slack = 4f * noise * sqrt(1f + 1f / n)
                    for (c in 0 until 3) {
                        val a = mean[o * 3 + c]
                        val d = v[c] - a
                        // stars flicker and are never placed perfectly: the brighter, the more may change
                        val t = slack + 0.4f * max(0f, min(a, v[c].coerceAtLeast(a * 0.5f)) - sky)
                        if (d > t) high = true else if (-d > t && n <= 3) low = true
                    }
                    if (high && !low) { out++; continue }
                    if (low && !high) {
                        // the earlier frames had the satellite: start again from this one
                        for (c in 0 until 3) mean[o * 3 + c] = v[c]
                        count[o] = 1
                        out++
                        continue
                    }
                    val k = 1f / (n + 1)
                    for (c in 0 until 3) mean[o * 3 + c] += (v[c] - mean[o * 3 + c]) * k
                    count[o] = (n + 1).toShort()
                }
            }
            out
        }
        frames++
        val share = drops.sum() / (outW.toFloat() * outH)
        rejected += (share - rejected) / frames
    }

    /** What the stack shows so far, stretched so that faint things become visible. [every]: use each n-th pixel. */
    fun develop(stars: List<Star>, every: Int = 1): Developed {
        // cut off borders that the turning sky left with few frames
        val enough = max(1, (frames * 0.5f).toInt())
        fun rowOk(y: Int) = (0 until outW step 16).count { count[y * outW + it] >= enough } > outW / 16 * 0.8f
        fun colOk(x: Int) = (0 until outH step 16).count { count[it * outW + x] >= enough } > outH / 16 * 0.8f
        var top = 0
        var bottom = outH - 1
        var left = 0
        var right = outW - 1
        while (top < outH / 3 && !rowOk(top)) top++
        while (bottom > outH * 2 / 3 && !rowOk(bottom)) bottom--
        while (left < outW / 3 && !colOk(left)) left++
        while (right > outW * 2 / 3 && !colOk(right)) right--

        // what is left of the sky's glow after all frames came together
        val cols = Levels.COLS
        val rows = Levels.ROWS
        val gx = FloatArray(cols * rows)
        val gy = FloatArray(cols * rows)
        val level = Array(3) { FloatArray(cols * rows) }
        val spread = Array(3) { FloatArray(cols * rows) }
        val rough = FloatArray(cols * rows)
        val gap = (min((right - left) / cols, (bottom - top) / rows) / 13).coerceIn(1, 8)
        val side = gap * 13
        Rows.run(rows) { from, to ->
            val v = FloatArray(169)
            for (b in from until to) for (a in 0 until cols) {
                val k = b * cols + a
                val x0 = left + (right - left - side) * a / (cols - 1)
                val y0 = top + (bottom - top - side) * b / (rows - 1)
                gx[k] = (x0 + side / 2f) / outW
                gy[k] = (y0 + side / 2f) / outH
                for (c in 0 until 3) {
                    for (i in 0 until 169) v[i] = mean[((y0 + i / 13 * gap) * outW + x0 + i % 13 * gap) * 3 + c]
                    v.sort()
                    level[c][k] = v[84]
                    spread[c][k] = v[84] - v[27]
                    if (c == 1) rough[k] = v[152] - v[17]
                }
            }
        }
        val glow = Array(3) { Glow.fit(gx, gy, level[it], rough, cols) }
        // the noise of the picture, and how far the sky still is from even: neither may be stretched into view
        val usual = rough.sortedArray()[rough.size / 3] * 2.2f
        val sky = rough.indices.filter { rough[it] <= usual }
        val sigma = FloatArray(3) { c ->
            val fine = spread[c].sortedArray()[cols * rows / 3].coerceAtLeast(0.05f)
            val off = sky.map { abs(level[c][it] - glow[c].at((gx[it] * outW).toInt(), (gy[it] * outH).toInt(), outW, outH)) }.sorted()
            val uneven = if (off.isEmpty()) 0f else off[off.size * 7 / 10]
            sqrt(fine * fine + 2.5f * uneven * uneven)
        }

        // starlight is white on average
        val sums = Array(3) { ArrayList<Float>() }
        for (s in stars.take(150)) {
            val x = ((s.x + 0.5f) / step).toInt()
            val y = ((s.y + 0.5f) / step).toInt()
            if (x < left + 4 || y < top + 4 || x > right - 4 || y > bottom - 4) continue
            val f = FloatArray(3)
            var peak = 0f
            for (dy in -3..3) for (dx in -3..3) for (c in 0 until 3) {
                val p = mean[((y + dy) * outW + x + dx) * 3 + c]
                f[c] += p - glow[c].at(x, y, outW, outH)
                peak = max(peak, p)
            }
            if (peak < 0.7f * Mosaic.FULL && f[1] > 0 && f[0] > 0.1f * f[1] && f[2] > 0.1f * f[1]) for (c in 0 until 3) sums[c] += f[c] / f[1]
        }
        fun mid(l: List<Float>) = l.sorted()[l.size / 2]
        val gain = if (sums[1].size >= 8) floatArrayOf((1 / mid(sums[0])).coerceIn(0.8f, 4f), 1f, (1 / mid(sums[2])).coerceIn(0.8f, 4f)) else floatArrayOf(1.9f, 1f, 1.7f)

        // brightest light worth keeping apart: only star centres are above it
        val lum = FloatArray(20_000) { k ->
            val p = (k.toLong() * (outW.toLong() * outH) / 20_000).toInt()
            val x = p % outW
            val y = p / outW
            var s = 0f
            for (c in 0 until 3) s += (mean[p * 3 + c] - glow[c].at(x, y, outW, outH)) * gain[c]
            s / 3
        }.also { it.sort() }
        val sg = sqrt((0 until 3).sumOf { (sigma[it] * gain[it]).toDouble().let { q -> q * q } } / 9).toFloat()
        val white = max(lum[19_960], 60 * sg)
        val base = 2.6f * sg
        // softness of the stretch: puts the sky at a dark, not black, grey
        var lo = 1e-6f
        var hi = 10f
        repeat(40) {
            val m = sqrt(lo * hi)
            if (asinh(base / white / m) / asinh((1 + base / white) / m) > SKY) lo = m else hi = m
        }
        val soft = sqrt(lo * hi)
        return Developed(left, top, right - left + 1, bottom - top + 1, every, glow, gain, base, white, soft)
    }

    private fun asinh(x: Float) = ln(x + sqrt(x * x + 1f))

    /** A picture of the stack; [draw] fills it row by row. */
    inner class Developed(
        private val x0: Int, private val y0: Int, wide: Int, high: Int, private val every: Int,
        private val glow: Array<Glow>, private val gain: FloatArray, private val base: Float, private val white: Float, private val soft: Float,
    ) {
        val w = wide / every
        val h = high / every

        fun draw(sink: PixelSink) {
            val strip = 32
            val norm = asinh((1 + base / white) / soft)
            Rows.run((h + strip - 1) / strip) { from, to ->
                val px = IntArray(w * strip)
                val c = FloatArray(3)
                for (s in from until to) {
                    val n = min(strip, h - s * strip)
                    for (j in 0 until n) for (i in 0 until w) {
                        val x = x0 + i * every
                        val y = y0 + (s * strip + j) * every
                        val p = (y * outW + x) * 3
                        var l = 0f
                        for (q in 0 until 3) { c[q] = (mean[p + q] - glow[q].at(x, y, outW, outH)) * gain[q] + base; l += c[q] / 3 }
                        l = max(l, 1e-3f)
                        val bright = asinh(l / white / soft) / norm
                        var top = 0f
                        // colour is trusted only where there is light: in the bare sky it is noise
                        val trust = ((l - 1.5f * base) / (4 * base)).coerceIn(0f, 1f)
                        val sat = 0.35f + 0.95f * trust
                        for (q in 0 until 3) { c[q] = bright * max(0f, 1 + (c[q] / l - 1) * sat); top = max(top, c[q]) }
                        if (top > 1f) for (q in 0 until 3) c[q] = 1f - (1f - c[q] / top) / top
                        px[j * w + i] = (255 shl 24) or (byte(c[0]) shl 16) or (byte(c[1]) shl 8) or byte(c[2])
                    }
                    sink.put(s * strip, n, px)
                }
            }
        }

        private fun byte(v: Float) = (v * 255 + 0.5f).toInt().coerceIn(0, 255)
    }

    private companion object { const val SKY = 0.11f }
}
