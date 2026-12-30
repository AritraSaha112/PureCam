package io.github.purecam.camera

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * How light (0..1 = black..white) is stored as 12-bit picture values.
 *
 * With [toe] 0 it is the usual sRGB curve. RAW frames use a square-root curve that starts [toe] below black:
 * noise is then equally strong at every brightness, and averaging frames doesn't darken the shadows.
 */
class Curve(val toe: Float) {
    private val root = sqrt(toe)
    private val span = sqrt(1f + toe) - root

    private val lights = FloatArray(WHITE + 1) { i ->
        val c = i / WHITE.toFloat()
        if (toe == 0f) srgbLight(c) else (c * span + root).let { it * it } - toe
    }
    private val table = ShortArray(N + 1) { i ->
        val x = i / N.toFloat() * (1f + toe) - toe
        ((if (toe == 0f) srgb(x) else (sqrt(max(0f, x + toe)) - root) / span) * WHITE).roundToInt().toShort()
    }

    fun light(value: Float): Float = lights[(value + 0.5f).toInt().coerceIn(0, WHITE)]

    fun fromLight(x: Float): Int = if (x >= 1f) WHITE else table[(max(0f, x + toe) * (N / (1f + toe))).toInt()].toInt()

    companion object {
        const val WHITE = 255 * FP
        private const val N = 65536
        val SRGB = Curve(0f)

        fun srgb(x: Float) = if (x <= 0.0031308f) 12.92f * x else 1.055f * x.pow(1 / 2.4f) - 0.055f
        fun srgbLight(c: Float) = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    }
}

/** Supplies one row of sensor values; called from several threads at once. */
fun interface RawRows { fun read(row: Int, out: ShortArray) }

/**
 * What is needed to turn sensor values into colour. Arrays of four are for the pixel positions
 * (even row even column, even row odd column, odd row even column, odd row odd column).
 *
 * @param colour 0 red, 1 green, 2 blue
 * @param gain white balance times any extra brightening the phone applies
 * @param matrix camera colour to linear sRGB, row by row
 * @param curve see [Curve]; its toe should be the sensor's noise floor
 * @param shading vignetting correction, [shadingCols] × [shadingRows] values for each position; null = already corrected
 */
class RawFormat(
    val w: Int, val h: Int,
    val colour: IntArray, val black: FloatArray, val white: Float,
    val gain: FloatArray, val matrix: FloatArray, val curve: Curve,
    val shading: Array<FloatArray>? = null, val shadingCols: Int = 0, val shadingRows: Int = 0,
)

/**
 * Develops one RAW frame into a 12-bit picture: black level, vignetting, white balance,
 * colour interpolation (Malvar, He, Cutler 2004), colour matrix and [RawFormat.curve].
 * No noise reduction, sharpening or local brightening. Frames are merged afterwards.
 */
object RawDeveloper {
    fun develop(rows: RawRows, f: RawFormat): YuvFrame {
        val out = YuvFrame(f.w and 1.inv(), f.h and 1.inv(), f.curve)
        val w = out.w
        val h = out.h
        val scale = FloatArray(4) { f.gain[it] / (f.white - f.black[it]) }
        val m = f.matrix
        val curve = f.curve
        Rows.run(out.ch) { from, to ->
            // five rows of normalised values, with two extra pixels each side
            val raw = ShortArray(f.w)
            val ring = Array(5) { FloatArray(w + 4) }
            val shade = FloatArray(w)
            fun load(j: Int, into: FloatArray) {
                val row = mirror(j, h)
                rows.read(row, raw)
                val a = (row and 1) * 2
                if (f.shading != null) shadeRow(f, row, w, shade)
                for (i in 0 until w) {
                    val k = a + (i and 1)
                    var v = ((raw[i].toInt() and 0xFFFF) - f.black[k]) * scale[k]
                    if (f.shading != null) v *= shade[i]
                    into[i + 2] = min(v, 1f)
                }
                into[0] = into[4]; into[1] = into[3]
                into[w + 2] = into[w]; into[w + 3] = into[w - 1]
            }
            val first = 2 * from
            for (k in 0 until 5) load(first - 2 + k, ring[k])
            val rgb = FloatArray(3)
            val su = FloatArray(out.cw)
            val sv = FloatArray(out.cw)
            for (j in first until 2 * to) {
                if (j > first) {
                    val t = ring[0]
                    ring[0] = ring[1]; ring[1] = ring[2]; ring[2] = ring[3]; ring[3] = ring[4]; ring[4] = t
                    load(j + 2, t)
                }
                val r0 = ring[0]
                val r1 = ring[1]
                val r2 = ring[2]
                val r3 = ring[3]
                val r4 = ring[4]
                val a = (j and 1) * 2
                if (j and 1 == 0) { su.fill(0f); sv.fill(0f) }
                for (i in 0 until w) {
                    val x = i + 2
                    val c = r2[x]
                    val here = f.colour[a + (i and 1)]
                    val cross = r1[x] + r3[x] + r2[x - 1] + r2[x + 1]
                    val far = r0[x] + r4[x] + r2[x - 2] + r2[x + 2]
                    if (here == 1) {
                        rgb[1] = c
                        val diag = r1[x - 1] + r1[x + 1] + r3[x - 1] + r3[x + 1]
                        val side = r2[x - 1] + r2[x + 1]
                        val up = r1[x] + r3[x]
                        val side2 = r2[x - 2] + r2[x + 2]
                        val up2 = r0[x] + r4[x]
                        rgb[f.colour[a + ((i + 1) and 1)]] = (5f * c + 4f * side - side2 - diag + 0.5f * up2) * 0.125f
                        rgb[f.colour[(a xor 2) + (i and 1)]] = (5f * c + 4f * up - up2 - diag + 0.5f * side2) * 0.125f
                    } else {
                        rgb[here] = c
                        rgb[1] = (4f * c + 2f * cross - far) * 0.125f
                        val diag = r1[x - 1] + r1[x + 1] + r3[x - 1] + r3[x + 1]
                        rgb[2 - here] = (6f * c + 2f * diag - 1.5f * far) * 0.125f
                    }
                    // interpolation must not go past white, or clipped highlights would turn pink
                    val r = min(rgb[0], 1f)
                    val g = min(rgb[1], 1f)
                    val b = min(rgb[2], 1f)
                    val rr = curve.fromLight(m[0] * r + m[1] * g + m[2] * b)
                    val gg = curve.fromLight(m[3] * r + m[4] * g + m[5] * b)
                    val bb = curve.fromLight(m[6] * r + m[7] * g + m[8] * b)
                    out.y[j * w + i] = ((19595 * rr + 38470 * gg + 7471 * bb + 32768) shr 16).toShort()
                    val ci = i shr 1
                    su[ci] += -0.168736f * rr - 0.331264f * gg + 0.5f * bb
                    sv[ci] += 0.5f * rr - 0.418688f * gg - 0.081312f * bb
                }
                if (j and 1 == 1) {
                    val o = (j shr 1) * out.cw
                    for (ci in 0 until out.cw) {
                        out.u[o + ci] = (128 * FP + su[ci] / 4).roundToInt().toShort()
                        out.v[o + ci] = (128 * FP + sv[ci] / 4).roundToInt().toShort()
                    }
                }
            }
        }
        return out
    }

    /** Keeps the colour pattern when reading past the edge. */
    private fun mirror(j: Int, h: Int) = if (j < 0) -j else if (j >= h) 2 * h - 2 - j else j

    private fun shadeRow(f: RawFormat, row: Int, w: Int, out: FloatArray) {
        val maps = f.shading!!
        val y = row.toFloat() / (f.h - 1) * (f.shadingRows - 1)
        val y0 = min(y.toInt(), f.shadingRows - 2)
        val fy = y - y0
        val a = (row and 1) * 2
        val step = (f.shadingCols - 1f) / (f.w - 1)
        for (i in 0 until w) {
            val map = maps[a + (i and 1)]
            val x = i * step
            val x0 = min(x.toInt(), f.shadingCols - 2)
            val fx = x - x0
            val p = y0 * f.shadingCols + x0
            out[i] = (map[p] * (1 - fx) + map[p + 1] * fx) * (1 - fy) +
                (map[p + f.shadingCols] * (1 - fx) + map[p + f.shadingCols + 1] * fx) * fy
        }
    }

    /**
     * Compares the phone's own version of a frame with the developed RAW one, in light, on coarse blocks.
     * Returns how much red, green and blue must be multiplied to agree, or null if the two do not show the
     * same picture (wrong size, rotation, colour data …), in which case RAW must not be used.
     */
    fun compare(raw: YuvFrame, phone: YuvFrame): FloatArray? {
        val n = 24
        val a = Array(3) { FloatArray(n * n) }
        val b = Array(3) { FloatArray(n * n) }
        blocks(raw, n, a)
        blocks(phone, n, b)
        val gain = FloatArray(3)
        for (c in 0 until 3) {
            val ratios = (0 until n * n).filter { i -> (0..2).all { a[it][i] < 0.75f && b[it][i] < 0.75f } && a[c][i] > 0.004f && b[c][i] > 0.004f }
                .map { b[c][it] / a[c][it] }.sorted()
            if (ratios.size < n) return null
            gain[c] = ratios[ratios.size / 2]
            // the same picture gives nearly the same ratio everywhere
            // (green carries the picture; red and blue may differ more, because every phone mixes them its own way)
            val slack = if (c == 1) 1.67f else 2.2f
            val off = ratios.count { it < gain[c] / slack || it > gain[c] * slack }
            if (off > ratios.size * 0.3f) return null
        }
        return gain
    }

    /** Red/green/blue in percent of white on a 4×4 grid, for the log. */
    fun sample(f: YuvFrame): String {
        val a = Array(3) { FloatArray(16) }
        blocks(f, 4, a)
        return (0 until 16).joinToString(" ") { i -> (0..2).joinToString("/") { "%.0f".format(a[it][i] * 100) } }
    }

    private fun blocks(f: YuvFrame, n: Int, out: Array<FloatArray>) {
        for (bj in 0 until n) for (bi in 0 until n) {
            var r = 0f
            var g = 0f
            var b = 0f
            var k = 0
            for (sj in 0 until 8) for (si in 0 until 8) {
                val ci = ((bi + (si + 0.5f) / 8) / n * f.cw).toInt().coerceAtMost(f.cw - 1)
                val cj = ((bj + (sj + 0.5f) / 8) / n * f.ch).toInt().coerceAtMost(f.ch - 1)
                val y = f.y[2 * cj * f.w + 2 * ci].toFloat()
                val u = f.u[cj * f.cw + ci] - 128f * FP
                val v = f.v[cj * f.cw + ci] - 128f * FP
                r += f.curve.light(y + 1.402f * v); g += f.curve.light(y - 0.344136f * u - 0.714136f * v); b += f.curve.light(y + 1.772f * u)
                k++
            }
            out[0][bj * n + bi] = r / k; out[1][bj * n + bi] = g / k; out[2][bj * n + bi] = b / k
        }
    }
}
