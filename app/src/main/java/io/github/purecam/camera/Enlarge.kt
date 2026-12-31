package io.github.purecam.camera

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The part of a full sensor picture that a zoomed photo shows, plus a [MARGIN] for hand shake.
 * [x], [y], [w], [h] are read from the camera; the photo itself starts [left], [top] inside and is [iw]×[ih].
 */
class Region(val x: Int, val y: Int, val w: Int, val h: Int, val left: Int, val top: Int, val iw: Int, val ih: Int) {
    companion object {
        private const val MARGIN = 32

        /** The middle of a [w]×[h] picture, magnified [zoom] times. */
        fun of(w: Int, h: Int, zoom: Float): Region {
            val z = max(1f, zoom)
            val iw = ((w / z).roundToInt() and 1.inv()).coerceAtLeast(64)
            val ih = ((h / z).roundToInt() and 1.inv()).coerceAtLeast(64)
            val ix = ((w - iw) / 2) and 1.inv()
            val iy = ((h - ih) / 2) and 1.inv()
            val x = max(0, ix - MARGIN)
            val y = max(0, iy - MARGIN)
            return Region(x, y, (min(w, ix + iw + MARGIN) - x) and 1.inv(), (min(h, iy + ih + MARGIN) - y) and 1.inv(), ix - x, iy - y, iw, ih)
        }
    }
}

/**
 * Enlarges a finished picture (Lanczos). Zoomed photos are merged at the sensor's own size and enlarged last:
 * enlarging first turns fine noise into blotches that look like detail to everything that comes after.
 */
object Enlarge {
    /** More than this only makes the file bigger. */
    private const val MOST = 3f

    fun scale(zoom: Float) = min(zoom, MOST).coerceAtLeast(1f)

    /** [src] is ARGB, [sw] wide; the part [r] of it is drawn [ow]×[oh] large into [sink]. */
    fun draw(src: IntArray, sw: Int, r: Region, ow: Int, oh: Int, sink: PixelSink) {
        val sh = src.size / sw
        val across = Taps(r.left, r.iw, ow, sw)
        val down = Taps(r.top, r.ih, oh, sh)
        // rows that are needed, enlarged sideways: three channels, 8 bits × 16
        val wide = ShortArray(ow * 3 * sh)
        Rows.run(sh) { from, to ->
            for (j in from until to) for (i in 0 until ow) for (c in 0 until 3) {
                val shift = 16 - 8 * c
                wide[(j * ow + i) * 3 + c] = across.at(i) { x -> ((src[j * sw + x] shr shift) and 255) * 16f }.roundToInt().toShort()
            }
        }
        val strip = 32
        Rows.run((oh + strip - 1) / strip) { from, to ->
            val px = IntArray(ow * strip)
            for (s in from until to) {
                val y0 = s * strip
                val n = min(strip, oh - y0)
                for (j in 0 until n) for (i in 0 until ow) {
                    var p = 255 shl 24
                    for (c in 0 until 3) {
                        val v = down.at(y0 + j) { y -> wide[(y * ow + i) * 3 + c].toFloat() }
                        p = p or ((v / 16f).roundToInt().coerceIn(0, 255) shl (16 - 8 * c))
                    }
                    px[j * ow + i] = p
                }
                sink.put(y0, n, px)
            }
        }
    }

    /** Which source pixels make up each output pixel, and how much each counts. */
    private class Taps(start: Int, len: Int, private val out: Int, size: Int) {
        val index = IntArray(out * 6)
        val weight = FloatArray(out * 6)

        init {
            for (i in 0 until out) {
                val x = start + (i + 0.5f) * len / out - 0.5f
                val x0 = floor(x).toInt()
                var sum = 0f
                for (k in 0 until 6) {
                    index[i * 6 + k] = (x0 - 2 + k).coerceIn(0, size - 1)
                    weight[i * 6 + k] = lanczos(x - (x0 - 2 + k)).also { sum += it }
                }
                for (k in 0 until 6) weight[i * 6 + k] /= sum
            }
        }

        /** Never brighter or darker than the four nearest pixels, so edges get no bright or dark rims. */
        inline fun at(i: Int, value: (Int) -> Float): Float {
            var v = 0f
            var lo = Float.MAX_VALUE
            var hi = -Float.MAX_VALUE
            for (k in 0 until 6) {
                val s = value(index[i * 6 + k])
                v += s * weight[i * 6 + k]
                if (k in 1..4) { if (s < lo) lo = s; if (s > hi) hi = s }
            }
            return if (v < lo) lo else if (v > hi) hi else v
        }

        private fun lanczos(x: Float): Float {
            if (abs(x) < 1e-4f) return 1f
            if (abs(x) >= 3f) return 0f
            val p = PI.toFloat() * x
            return 3f * sin(p) * sin(p / 3f) / (p * p)
        }
    }
}
