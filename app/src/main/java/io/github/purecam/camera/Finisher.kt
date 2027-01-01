package io.github.purecam.camera

import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Receives finished rows: first row, number of rows, ARGB pixels. Called from several threads. */
fun interface PixelSink { fun put(y0: Int, rows: Int, px: IntArray) }

/** The last step from a merged picture to pixels: clean-up, light sharpening, highlights, tone, colour. */
class Finish(val base: Merged, val hdr: Hdr?, val luma: Float, val sharpen: Float)

/** The processor version of [Finish]; [GpuFinisher] does the same arithmetic on the graphics chip. */
object CpuFinisher {
    const val STRIP = 64

    fun render(f: Finish, sink: PixelSink) {
        f.base.clean(f.luma)
        f.hdr?.short?.clean(f.luma)
        val m = f.base
        val w = m.w
        val strips = (m.h + STRIP - 1) / STRIP
        Rows.run(strips) { from, to ->
            val px = IntArray(w * STRIP)
            val c = FloatArray(3)
            val s = FloatArray(3)
            val top = FloatArray(3)
            for (strip in from until to) {
                val y0 = strip * STRIP
                val n = min(STRIP, m.h - y0)
                for (j in y0 until y0 + n) for (i in 0 until w) {
                    colour(m, i, j, sharpened(m, i, j, f.sharpen), c)
                    val h = f.hdr
                    if (h != null || m.curve.toe > 0f) {
                        val lost = (level(m.y[j * w + i]) shr BIN_SHIFT) * 3
                        for (k in 0..2) { top[k] = c[k]; c[k] = light(c[k], m.curve) + m.missing[lost + k] }
                    }
                    if (h != null) tone(h, i, j, top, c, s)
                    else if (m.curve.toe > 0f) for (k in 0..2) c[k] = screen(c[k])
                    px[(j - y0) * w + i] = (255 shl 24) or (byte(c[0]) shl 16) or (byte(c[1]) shl 8) or byte(c[2])
                }
                sink.put(y0, n, px)
            }
        }
    }

    private fun byte(v: Float) = floor(v / FP + 0.5f).toInt().coerceIn(0, 255)

    private fun sharpened(m: Merged, i: Int, j: Int, amount: Float): Float {
        val s = m.y
        val w = m.w
        val p = j * w + i
        val v = s[p].toFloat()
        if (amount <= 0f || i == 0 || j == 0 || i == w - 1 || j == m.h - 1) return v
        val blur = (4 * v + 2 * (s[p - 1] + s[p + 1] + s[p - w] + s[p + w]) +
            s[p - w - 1] + s[p - w + 1] + s[p + w - 1] + s[p + w + 1]) / 16f
        var e = v - blur
        // leave differences alone that are only noise
        val noise = m.sigmaY[level(s[p]) shr BIN_SHIFT] / m.rootN[(j shr 1) * m.cw + (i shr 1)] * FP * 0.5f
        e = if (e > noise) e - noise else if (e < -noise) e + noise else 0f
        return v + (e * amount).coerceIn(-14f * FP, 14f * FP)
    }

    /** Colour of a pixel in 12-bit picture values; chroma is interpolated smoothly. */
    private fun colour(m: Merged, i: Int, j: Int, y: Float, out: FloatArray) {
        val ci = i shr 1
        val cj = j shr 1
        val ci2 = (if (i and 1 == 0) ci - 1 else ci + 1).coerceIn(0, m.cw - 1)
        val r1 = cj * m.cw
        val r2 = (if (j and 1 == 0) cj - 1 else cj + 1).coerceIn(0, m.ch - 1) * m.cw
        val u = (9 * m.u[r1 + ci] + 3 * m.u[r1 + ci2] + 3 * m.u[r2 + ci] + m.u[r2 + ci2]) / 16f - 128 * FP
        val v = (9 * m.v[r1 + ci] + 3 * m.v[r1 + ci2] + 3 * m.v[r2 + ci] + m.v[r2 + ci2]) / 16f - 128 * FP
        out[0] = y + 1.402f * v
        out[1] = y - 0.344136f * u - 0.714136f * v
        out[2] = y + 1.772f * u
    }

    private fun light(c: Float, curve: Curve): Float {
        val x = min(c / Curve.WHITE, 1f)
        if (curve.toe == 0f) return Curve.srgbLight(max(x, 0f))
        val root = sqrt(curve.toe)
        val v = max(0f, x * (sqrt(1f + curve.toe) - root) + root)
        return max(0f, v * v - curve.toe)
    }

    private fun screen(v: Float) = Curve.srgb(v) * Curve.WHITE

    private fun tone(h: Hdr, i: Int, j: Int, was: FloatArray, c: FloatArray, s: FloatArray) {
        val gx = ((i + 0.5f) / Hdr.CELL - 0.5f).coerceIn(0f, h.gw - 1f)
        val gy = ((j + 0.5f) / Hdr.CELL - 0.5f).coerceIn(0f, h.gh - 1f)
        val x0 = gx.toInt()
        val y0 = gy.toInt()
        val x1 = min(x0 + 1, h.gw - 1)
        val y1 = min(y0 + 1, h.gh - 1)
        val fx = gx - x0
        val fy = gy - y0
        fun at(g: FloatArray, o: Int = 0) = (g[o + y0 * h.gw + x0] * (1 - fx) + g[o + y0 * h.gw + x1] * fx) * (1 - fy) +
            (g[o + y1 * h.gw + x0] * (1 - fx) + g[o + y1 * h.gw + x1] * fx) * fy
        val t = Hdr.trust(max(was[0], max(was[1], was[2])) / Curve.WHITE)
        val short = h.short
        val sy = short.y[j * short.w + i]
        if (t > 0f && sy != Merged.NONE) {
            colour(short, i, j, sy.toFloat(), s)
            val ratio = exp(at(h.ratio) * 0.6931472f)
            for (k in 0..2) s[k] = light(s[k], short.curve) * ratio
            val sure = Hdr.smooth(0.4f, 0.65f, max(s[0], max(s[1], s[2])) / max(c[0], max(c[1], max(c[2], 1f / 4096))))
            val tr = Hdr.trust(was[0] / Curve.WHITE)
            val tg = Hdr.trust(was[1] / Curve.WHITE)
            val tb = Hdr.trust(was[2] / Curve.WHITE)
            val fit = Hdr.fit(c[0], c[1], c[2], s[0], s[1], s[2], tr, tg, tb)
            // where the darker frames show something else, the light around it stands in
            val n = h.gw * h.gh
            c[0] += (s[0] * fit * sure + max(at(h.fill, 0), c[0]) * (1 - sure) - c[0]) * tr
            c[1] += (s[1] * fit * sure + max(at(h.fill, n), c[1]) * (1 - sure) - c[1]) * tg
            c[2] += (s[2] * fit * sure + max(at(h.fill, 2 * n), c[2]) * (1 - sure) - c[2]) * tb
        }
        // local brightness at this pixel
        val x = ln(max(0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2], 1f / 4096)) / 0.6931472f
        val b = at(h.a) * x + at(h.b)
        val gain = exp((Hdr.tone(b, h.press, h.lift) - b) * 0.6931472f)
        for (k in 0..2) c[k] *= gain
        // roll off softly into white, and let very bright colours fade towards it; strong ones (an orange cloth) stay themselves
        val top = max(c[0], max(c[1], c[2]))
        if (top > 0.8f) {
            val soft = 0.8f + 0.2f * (1f - exp(-(top - 0.8f) / 0.2f))
            val second = c[0] + c[1] + c[2] - top - min(c[0], min(c[1], c[2]))
            val fade = 0.25f * (1f - soft / top) * Hdr.smooth(0.3f, 0.8f, second / top)
            for (k in 0..2) { val v = c[k] * soft / top; c[k] = v + (soft - v) * fade }
        }
        for (k in 0..2) c[k] = screen(c[k])
    }
}
