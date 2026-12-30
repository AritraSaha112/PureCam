package io.github.purecam.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The average of several frames, with what is known about the noise that is left in it.
 * Planes are 12-bit (see [YuvFrame]); a luma value of [NONE] means "nothing known here".
 *
 * @param rootN how many times lower the noise of each 2×2 cell is than [sigmaY]/[sigmaC] say
 * @param sigmaY noise of a single frame for each brightness level, in 8-bit steps
 */
class Merged(
    val w: Int, val h: Int,
    var y: ShortArray, var u: ShortArray, var v: ShortArray,
    val rootN: FloatArray, val sigmaY: FloatArray, val sigmaC: FloatArray, val curve: Curve,
) {
    val cw = w / 2
    val ch = h / 2

    /**
     * Light missing from red, green and blue at each brightness level. Averaging square roots gives slightly
     * less than the root of the average; the difference is exactly the variance of the noise.
     */
    val missing: FloatArray by lazy {
        FloatArray(BINS * 3) { i ->
            val span = (sqrt(1f + curve.toe) - sqrt(curve.toe)) / 255f
            // chroma was averaged over four pixels, so its real noise per pixel was higher
            val colour = floatArrayOf(1.97f, 0.63f, 3.14f)[i % 3] * CHROMA_LOSS
            val y = sigmaY[i / 3]
            val c = sigmaC[i / 3]
            if (curve.toe == 0f) 0f else (y * y + c * c * colour) * span * span
        }
    }

    /**
     * Removes the noise that is left with an edge-preserving filter: firm on colour blotches,
     * [luma] (0..1) on brightness. The same filter runs on the graphics chip in [GpuFinisher].
     */
    fun clean(luma: Float) {
        cleanChroma()
        cleanLuma(luma)
    }

    private fun cleanChroma() {
        var su = u
        var sv = v
        var tu = ShortArray(cw * ch)
        var tv = ShortArray(cw * ch)
        for ((pass, d) in CHROMA_STEPS.withIndex()) {
            val a = su
            val b = sv
            val oa = tu
            val ob = tv
            val shrink = PASS[pass]
            Rows.run(ch) { from, to ->
                for (j in from until to) for (i in 0 until cw) {
                    val c = j * cw + i
                    val y0 = y[2 * j * w + 2 * i].toInt()
                    val bin = level(y0.toShort()) shr BIN_SHIFT
                    val n = rootN[c]
                    val sc = sigmaC[bin] / n * shrink
                    if (sc < 0.12f) { oa[c] = a[c]; ob[c] = b[c]; continue }
                    val ic = 256f / (3.2f * sc * FP)
                    val iy = 256f / ((4.5f * sigmaY[bin] / n + 3f) * FP)
                    val u0 = a[c].toInt()
                    val v0 = b[c].toInt()
                    var wt = 4 * 256
                    var uu = u0 * wt
                    var vv = v0 * wt
                    for (k in 0 until 8) {
                        val x = i + DX[k] * d
                        val yy = j + DY[k] * d
                        if (x < 0 || yy < 0 || x >= cw || yy >= ch) continue
                        val q = yy * cw + x
                        val e = ((abs(a[q] - u0) + abs(b[q] - v0)) * ic * 0.6f + abs(y[2 * yy * w + 2 * x] - y0) * iy).toInt()
                        if (e >= 1024) continue
                        val g = GK[k] * GAUSS[e]
                        wt += g; uu += a[q] * g; vv += b[q] * g
                    }
                    oa[c] = ((uu + wt / 2) / wt).toShort()
                    ob[c] = ((vv + wt / 2) / wt).toShort()
                }
            }
            tu = a; tv = b; su = oa; sv = ob
        }
        u = su
        v = sv
    }

    private fun cleanLuma(strength: Float) {
        if (strength <= 0f) return
        var src = y
        var dst = ShortArray(w * h)
        val mix = (strength.coerceIn(0f, 1f) * 256).roundToInt()
        for ((pass, d) in LUMA_STEPS.withIndex()) {
            val a = src
            val o = dst
            val shrink = PASS[pass]
            Rows.run(h) { from, to ->
                val off = IntArray(8) { DY[it] * d * w + DX[it] * d }
                for (j in from until to) {
                    val inner = j >= d && j < h - d
                    for (i in 0 until w) {
                        val p = j * w + i
                        val y0 = a[p].toInt()
                        val s = sigmaY[level(a[p]) shr BIN_SHIFT] / rootN[(j shr 1) * cw + (i shr 1)] * shrink
                        if (!inner || i < d || i >= w - d || s < 0.3f) { o[p] = a[p]; continue }
                        val inv = (256f * 256f / (2.4f * s * FP)).toInt()
                        var wt = 4 * 256
                        var sum = y0 * wt
                        for (k in 0 until 8) {
                            val q = a[p + off[k]].toInt()
                            val e = (abs(q - y0) * inv) shr 8
                            if (e >= 1024) continue
                            val g = GK[k] * GAUSS[e]
                            wt += g; sum += q * g
                        }
                        val f = (sum + wt / 2) / wt
                        o[p] = (y0 + (((f - y0) * mix) shr 8)).toShort()
                    }
                }
            }
            src = o; dst = a
        }
        y = src
    }

    companion object {
        private const val CHROMA_LOSS = 1f
        const val NONE: Short = Short.MIN_VALUE

        val CHROMA_STEPS = intArrayOf(1, 2, 4, 8)
        val LUMA_STEPS = intArrayOf(1, 2, 4)

        /** How much noise is left going into each successive, wider filter pass. */
        val PASS = floatArrayOf(1f, 0.6f, 0.4f, 0.3f)

        private val DX = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
        private val DY = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)
        private val GK = intArrayOf(1, 2, 1, 2, 2, 1, 2, 1)
        private val GAUSS = IntArray(1024) { (256 * exp(-0.5 * (it / 256.0 * 2) * (it / 256.0 * 2))).roundToInt() }
    }
}
