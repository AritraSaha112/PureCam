package io.github.purecam.camera

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One photo as separate planes: full-size luma, half-size chroma. Width and height are even.
 * Values are 8-bit steps × [FP] (12 bits), so RAW frames and merged results keep their finer gradations.
 */
class YuvFrame(val w: Int, val h: Int, val curve: Curve = Curve.SRGB) {
    val cw = w / 2
    val ch = h / 2
    val y = ShortArray(w * h)
    val u = ShortArray(cw * ch)
    val v = ShortArray(cw * ch)

    /** Average luma gradient on a sparse grid; higher = sharper. Used to pick the reference frame. */
    fun sharpness(): Double {
        var s = 0L
        var n = 0
        var j = h / 8
        while (j < h * 7 / 8) {
            var i = w / 8
            while (i < w * 7 / 8) {
                val p = j * w + i
                // two pixels apart, so noise counts less than real edges
                val gx = y[p + 2] - y[p - 2]
                val gy = y[p + 2 * w] - y[p - 2 * w]
                s += (gx * gx + gy * gy).toLong()
                n++
                i += 3
            }
            j += 5
        }
        return if (n == 0) 0.0 else s.toDouble() / n
    }
}

/** 12-bit values are 8-bit steps × 16. */
internal const val FP = 16
/** Noise is measured for each of [BINS] brightness levels. */
internal const val BIN_SHIFT = 4
internal const val BINS = 256 shr BIN_SHIFT

/** Brightness 0..255 of a 12-bit value (RAW frames can be a little below black or above white). */
internal fun level(v: Short): Int = (v / FP).coerceIn(0, 255)

internal fun gray(y: ShortArray): ByteArray {
    val out = ByteArray(y.size)
    Rows.run(y.size) { a, b -> for (p in a until b) out[p] = level(y[p]).toByte() }
    return out
}

/** Small helper that splits row ranges over all processor cores. */
internal object Rows {
    private val cores = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
    private val pool = Executors.newFixedThreadPool(cores) { r -> Thread(r, "PureCam-merge").apply { isDaemon = true } }

    fun <T> map(n: Int, body: (Int, Int) -> T): List<T> {
        val parts = min(cores * 2, max(1, n))
        val jobs = (0 until parts).map { k ->
            Callable { body((n.toLong() * k / parts).toInt(), (n.toLong() * (k + 1) / parts).toInt()) }
        }
        return pool.invokeAll(jobs).map {
            try { it.get() } catch (e: ExecutionException) { throw e.cause ?: e }
        }
    }

    fun run(n: Int, body: (Int, Int) -> Unit) { map(n, body) }
}

/** Finds how far each part of one picture moved against another. */
internal object Align {
    /** Side of the tiles that move on their own, in pixels. */
    const val TILE = 32
    class Plane(val w: Int, val h: Int, val d: ByteArray)

    /** [gray] and four half-size steps below it. */
    fun pyramid(w: Int, h: Int, gray: ByteArray): List<Plane> {
        val out = mutableListOf(Plane(w, h, gray))
        repeat(4) {
            val s = out.last()
            val nw = s.w / 2
            val nh = s.h / 2
            if (nw < 48 || nh < 48) return out
            val d = ByteArray(nw * nh)
            Rows.run(nh) { a, b ->
                for (j in a until b) {
                    var p = 2 * j * s.w
                    for (i in 0 until nw) {
                        d[j * nw + i] = (((s.d[p].toInt() and 255) + (s.d[p + 1].toInt() and 255) +
                            (s.d[p + s.w].toInt() and 255) + (s.d[p + s.w + 1].toInt() and 255) + 2) shr 2).toByte()
                        p += 2
                    }
                }
            }
            out += Plane(nw, nh, d)
        }
        return out
    }

    /** Sum of absolute differences between a reference window and the shifted other frame. */
    private fun sad(r: Plane, a: Plane, x0: Int, y0: Int, x1: Int, y1: Int, dx: Int, dy: Int, step: Int, limit: Int): Int {
        // keep the shifted window inside the other frame
        val xs = max(x0, -dx)
        val xe = min(x1, a.w - dx)
        val ys = max(y0, -dy)
        val ye = min(y1, a.h - dy)
        val full = (x1 - x0) * ((y1 - y0 + step - 1) / step)
        val area = max(0, xe - xs) * ((max(0, ye - ys) + step - 1) / step)
        if (area < full / 2) return Int.MAX_VALUE
        var s = 0
        var j = ys
        while (j < ye) {
            var p = j * r.w + xs
            var q = (j + dy) * a.w + xs + dx
            for (i in xs until xe) {
                s += abs((r.d[p++].toInt() and 255) - (a.d[q++].toInt() and 255))
            }
            if (area == full && s >= limit) return s
            j += step
        }
        return if (area == full) s else (s.toLong() * full / area).toInt()
    }

    /** Motion of each [TILE]-pixel tile, in full-size pixels: x in the low half, y in the high half. */
    fun motion(refPyr: List<Plane>, ap: List<Plane>): Array<IntArray> {
        val top = refPyr.size - 1

        // whole-image shift at the coarsest level
        val r = refPyr[top]
        val a = ap[top]
        val reach = min(8, min(r.w, r.h) / 6)
        val best = Rows.map(2 * reach + 1) { from, to ->
            var bs = Int.MAX_VALUE
            var bx = 0
            var by = 0
            for (dy in from - reach until to - reach) for (dx in -reach..reach) {
                val s = sad(r, a, reach, reach, r.w - reach, r.h - reach, dx, dy, 1, Int.MAX_VALUE)
                if (s < bs) { bs = s; bx = dx; by = dy }
            }
            Triple(bs, bx, by)
        }.minByOrNull { it.first }.let { b ->
            // Nothing to hold on to (plain sky, darkness): don't invent a movement
            val still = sad(r, a, reach, reach, r.w - reach, r.h - reach, 0, 0, 1, Int.MAX_VALUE)
            if (b == null || b.first >= still * 0.98f) Triple(still, 0, 0) else b
        }

        var px = IntArray(1) { best.second }
        var py = IntArray(1) { best.third }
        var pcols = 1
        var prows = 1
        for (level in top downTo 0) {
            val rp = refPyr[level]
            val al = ap[level]
            val tile = if (level == 0) TILE else 16
            val pad = tile / 2
            val cols = (rp.w + tile - 1) / tile
            val rows = (rp.h + tile - 1) / tile
            val nx = IntArray(cols * rows)
            val ny = IntArray(cols * rows)
            val first = level == top
            val radius = if (level == 0) 1 else 2
            val step = if (level == 0) 4 else 2
            val ppx = px
            val ppy = py
            val pc = pcols
            val pr = prows
            Rows.run(rows) { from, to ->
                for (tj in from until to) for (ti in 0 until cols) {
                    val x0 = max(0, ti * tile - pad)
                    val y0 = max(0, tj * tile - pad)
                    val x1 = min(rp.w, (ti + 1) * tile + pad)
                    val y1 = min(rp.h, (tj + 1) * tile + pad)
                    val mul = if (first) 1 else 2
                    val ci = if (first) 0 else (ti * pc / cols).coerceAtMost(pc - 1)
                    val cj = if (first) 0 else (tj * pr / rows).coerceAtMost(pr - 1)
                    val sx = ppx[cj * pc + ci] * mul
                    val sy = ppy[cj * pc + ci] * mul
                    var bx = sx
                    var by = sy
                    val centre = sad(rp, al, x0, y0, x1, y1, sx, sy, step, Int.MAX_VALUE)
                    // A different shift must be clearly better. Otherwise flat areas would lock on to the noise itself.
                    var bs = if (centre == Int.MAX_VALUE) centre else (centre * 0.96f).toInt()
                    for (dy in -radius..radius) for (dx in -radius..radius) {
                        if (dx == 0 && dy == 0) continue
                        val s = sad(rp, al, x0, y0, x1, y1, sx + dx, sy + dy, step, bs)
                        if (s < bs) { bs = s; bx = sx + dx; by = sy + dy }
                    }
                    nx[tj * cols + ti] = bx
                    ny[tj * cols + ti] = by
                }
            }
            px = nx; py = ny; pcols = cols; prows = rows
        }
        return arrayOf(px, py)
    }
}

/**
 * Multi-frame noise reduction. Sensor noise is random from frame to frame while the scene is not,
 * so averaging N aligned frames lowers noise by √N without inventing or smearing detail.
 *
 *  1. Every extra frame is aligned to [ref] tile by tile (coarse to fine), which removes hand shake.
 *  2. Each small area is averaged in only if it matches the reference within the measured noise.
 *     Anything that moved (people, leaves, traffic) keeps the reference only, so there are no ghosts.
 *  3. What noise is left is cleaned with an edge-preserving filter: light on brightness, firm on
 *     colour blotches, and stronger exactly where fewer frames could be used.
 *
 * Pure Kotlin with no Android classes, so it can be tested on a computer.
 */
class FrameMerger(private val ref: YuvFrame) {
    private val w = ref.w
    private val h = ref.h
    private val cw = ref.cw
    private val ch = ref.ch

    private var accY = IntArray(w * h)
    private var accU = IntArray(cw * ch)
    private var accV = IntArray(cw * ch)
    private val weight = ShortArray(cw * ch)
    private var refPyr = Align.pyramid(w, h, gray(ref.y))

    /** Per-brightness noise of a single frame (standard deviation, in 8-bit steps). */
    private var sigmaY = spatialNoise(ref.y, w, h)
    private var sigmaC = FloatArray(BINS).also { out ->
        val a = spatialNoise(ref.u, cw, ch, ref.y, w)
        val b = spatialNoise(ref.v, cw, ch, ref.y, w)
        for (i in 0 until BINS) out[i] = (a[i] + b[i]) / 2
    }
    var frames = 1
        private set

    init {
        Rows.run(ch) { a, b ->
            for (p in 2 * a * w until 2 * b * w) accY[p] = ref.y[p] * ONE
            for (p in a * cw until b * cw) {
                accU[p] = ref.u[p] * ONE
                accV[p] = ref.v[p] * ONE
                weight[p] = ONE.toShort()
            }
        }
    }

    /**
     * Noise of each block relative to the typical noise at its brightness. Phones brighten dark areas
     * locally, which multiplies their noise, so equal brightness does not mean equal noise.
     */
    private var local = FloatArray((cw / BLOCK) * (ch / BLOCK)) { 1f }

    /**
     * Compares the measured difference of every block with the typical one. Only the random part counts:
     * movement shifts whole patches the same way, and misaligned texture grows with its contrast.
     */
    private fun localNoise(dY: ShortArray, dA: ShortArray): FloatArray {
        val bw = cw / BLOCK
        val bh = ch / BLOCK
        val g = refPyr[min(2, refPyr.size - 1)]
        val step = w / g.w
        val raw = FloatArray(bw * bh)
        Rows.run(bh) { from, to ->
            for (bj in from until to) for (bi in 0 until bw) {
                var a = 0
                var m = 0
                var patches = 0f
                var ok = true
                for (pj in 0 until 2) for (pi in 0 until 2) {
                    var signed = 0
                    for (j in bj * BLOCK + pj * BLOCK / 2 until bj * BLOCK + (pj + 1) * BLOCK / 2)
                        for (i in bi * BLOCK + pi * BLOCK / 2 until bi * BLOCK + (pi + 1) * BLOCK / 2) {
                            val c = j * cw + i
                            if (dY[c] == OUTSIDE) { ok = false; continue }
                            signed += dY[c]
                            a += dA[c]
                            m += level(ref.y[2 * j * w + 2 * i])
                        }
                    patches += abs(signed)
                }
                if (!ok) { raw[bj * bw + bi] = 1f; continue }
                val pixels = 4f * BLOCK * BLOCK
                val diff = a / pixels
                val shift = patches / pixels
                // contrast of the noise-reduced picture, per full-size pixel
                var grad = 0
                var n = 0
                val gx = 2 * bi * BLOCK / step
                val gy = 2 * bj * BLOCK / step
                val span = max(1, 2 * BLOCK / step)
                for (j in gy until min(gy + span, g.h - 1)) for (i in gx until min(gx + span, g.w - 1)) {
                    val v = g.d[j * g.w + i].toInt() and 255
                    grad += abs((g.d[j * g.w + i + 1].toInt() and 255) - v) + abs((g.d[(j + 1) * g.w + i].toInt() and 255) - v)
                    n++
                }
                val texture = if (n == 0) 0f else 0.8f * grad / n / step * 2f
                val noise = diff * diff - 5f * shift * shift - texture * texture
                val typical = sigmaY[m / (BLOCK * BLOCK) shr BIN_SHIFT] * 1.128f
                raw[bj * bw + bi] = (sqrt(max(noise, 0f)) / typical).coerceIn(1f, 5f)
            }
        }
        // Noise changes slowly across a picture: average neighbours, so no single block stands out
        val out = FloatArray(raw.size)
        for (bj in 0 until bh) for (bi in 0 until bw) {
            var sum = 0f
            var n = 0
            for (j in max(0, bj - 1)..min(bh - 1, bj + 1)) for (i in max(0, bi - 1)..min(bw - 1, bi + 1)) { sum += raw[j * bw + i]; n++ }
            out[bj * bw + bi] = min(sum / n, raw[bj * bw + bi] * 1.6f)
        }
        return out
    }

    /** Local noise factor of the 2×2 cell ([i], [j]), blended between blocks. */
    private fun localAt(i: Int, j: Int): Float {
        val bw = cw / BLOCK
        val bh = ch / BLOCK
        if (bw < 2 || bh < 2) return 1f
        val x = ((i + 0.5f) / BLOCK - 0.5f).coerceIn(0f, bw - 1.001f)
        val y = ((j + 0.5f) / BLOCK - 0.5f).coerceIn(0f, bh - 1.001f)
        val x0 = x.toInt()
        val y0 = y.toInt()
        val fx = x - x0
        val fy = y - y0
        val p = y0 * bw + x0
        return (local[p] * (1 - fx) + local[p + 1] * fx) * (1 - fy) + (local[p + bw] * (1 - fx) + local[p + bw + 1] * fx) * fy
    }

    /** Typical noise of one frame, for diagnostics. */
    fun noise(): Float = sigmaY.sorted()[BINS / 2]

    /** How much noisier the noisiest tenth of the picture is than usual for its brightness, for diagnostics. */
    fun unevenness(): Float = if (local.isEmpty()) 1f else local.sortedArray()[local.size * 9 / 10]

    /** Average number of frames that ended up in each pixel. */
    fun averageFrames(): Float = weight.sumOf { it.toInt().toLong() }.toFloat() / weight.size / ONE

    // ------------------------------------------------------------------ merging

    /** Aligns [alt] to the reference and averages in every part that matches. */
    fun add(alt: YuvFrame) {
        require(alt.w == w && alt.h == h) { "Frame sizes differ" }
        val (mx, my) = Align.motion(refPyr, Align.pyramid(w, h, gray(alt.y)))
        val cols = (w + TILE - 1) / TILE
        val half = TILE / 2

        // Differences per 2×2 cell: luma (sum of four pixels) and both chroma channels
        val dY = ShortArray(cw * ch)
        val dA = ShortArray(cw * ch)
        val dU = ByteArray(cw * ch)
        val dV = ByteArray(cw * ch)
        Rows.run(ch) { from, to ->
            for (j in from until to) for (i in 0 until cw) {
                val t = (j / half) * cols + i / half
                val dx = mx[t]
                val dy = my[t]
                val x = 2 * i + dx
                val y = 2 * j + dy
                val c = j * cw + i
                if (x < 0 || y < 0 || x + 1 >= w || y + 1 >= h) { dY[c] = OUTSIDE; continue }
                val p = 2 * j * w + 2 * i
                val q = y * w + x
                val d0 = ref.y[p] - alt.y[q]
                val d1 = ref.y[p + 1] - alt.y[q + 1]
                val d2 = ref.y[p + w] - alt.y[q + w]
                val d3 = ref.y[p + w + 1] - alt.y[q + w + 1]
                dY[c] = ((d0 + d1 + d2 + d3 + FP / 2) shr 4).toShort()
                dA[c] = ((abs(d0) + abs(d1) + abs(d2) + abs(d3) + FP / 2) shr 4).toShort()
                val cq = chroma(x, y)
                dU[c] = ((ref.u[c] - alt.u[cq]) / (2 * FP)).toByte()
                dV[c] = ((ref.v[c] - alt.v[cq]) / (2 * FP)).toByte()
            }
        }
        // The calmest blocks at each brightness differ only by noise. Textured or moving ones differ more,
        // so measuring there would mistake detail for noise.
        val bw = cw / BLOCK
        val bh = ch / BLOCK
        val calm = IntArray(bw * bh) // (difference / 32) with the brightness level in the top bits
        val hist = Rows.map(bh) { from, to ->
            val hh = Array(BINS) { IntArray(2048) }
            for (bj in from until to) for (bi in 0 until bw) {
                var a = 0
                var m = 0
                var ok = true
                for (j in bj * BLOCK until (bj + 1) * BLOCK) for (i in bi * BLOCK until (bi + 1) * BLOCK) {
                    val c = j * cw + i
                    if (dY[c] == OUTSIDE) ok = false
                    a += dA[c]
                    m += level(ref.y[2 * j * w + 2 * i])
                }
                val b = m / (BLOCK * BLOCK) shr BIN_SHIFT
                val q = if (ok) min(2047, a / 32) else 2047
                calm[bj * bw + bi] = (b shl 16) or q
                if (ok) hh[b][q]++
            }
            hh
        }
        val least = FloatArray(BINS) { b -> quantile(hist.map { it[b] }, 0.08f, 40) }
        val limit = fill(least)
        if (frames == 1) {
            // mean |difference| of two frames = σ·√2·0.8; the calmest blocks sit about 10% under the average
            val pixels = 4f * BLOCK * BLOCK
            sigmaY = fill(FloatArray(BINS) { if (least[it].isNaN()) Float.NaN else (least[it] * 32f / pixels / 1.128f * 1.1f).coerceAtLeast(0.35f) })
        }

        // Movement rarely hits the same spot in every frame, so the lowest estimate so far is the noise
        val now = localNoise(dY, dA)
        local = if (frames == 1) now else FloatArray(now.size) { min(now[it], local[it]) }

        // 3×3 box statistics per cell, and their typical value in areas that match
        val sS = ShortArray(cw * ch)
        val sA = ShortArray(cw * ch)
        val sC = ShortArray(cw * ch)
        val stats = Rows.map(ch) { from, to ->
            val hs = Array(BINS) { IntArray(512) }
            val ha = Array(BINS) { IntArray(1024) }
            val hc = Array(BINS) { IntArray(512) }
            for (j in from until to) for (i in 0 until cw) {
                val c = j * cw + i
                if (dY[c] == OUTSIDE) { sS[c] = OUTSIDE; continue }
                var s = 0
                var a = 0
                var u = 0
                var v = 0
                var n = 0
                for (jj in max(0, j - 1)..min(ch - 1, j + 1)) for (ii in max(0, i - 1)..min(cw - 1, i + 1)) {
                    val k = jj * cw + ii
                    if (dY[k] == OUTSIDE) continue
                    s += dY[k]; a += dA[k]; u += dU[k]; v += dV[k]; n++
                }
                if (n < 9) { s = s * 9 / n; a = a * 9 / n; u = u * 9 / n; v = v * 9 / n }
                s = abs(s)
                val uv = 2 * (abs(u) + abs(v))
                sS[c] = min(s, 32000).toShort()
                sA[c] = min(a, 32000).toShort()
                sC[c] = min(uv, 32000).toShort()
                val bi = i / BLOCK
                val bj = j / BLOCK
                if (bi >= bw || bj >= bh) continue
                val info = calm[bj * bw + bi]
                val b = info shr 16
                if ((info and 0xFFFF) <= limit[b] + 0.5f) {
                    hs[b][min(511, s)]++
                    ha[b][min(1023, a / 4)]++
                    hc[b][min(511, uv)]++
                }
            }
            Triple(hs, ha, hc)
        }
        val mS = fill(FloatArray(BINS) { b -> quantile(stats.map { it.first[b] }, 0.5f) })
        val mA = fill(FloatArray(BINS) { b -> quantile(stats.map { it.second[b] }, 0.5f) * 4f })
        val mC = fill(FloatArray(BINS) { b -> quantile(stats.map { it.third[b] }, 0.5f) })
        // Never accept more difference than the noise level can explain, even if most of the picture moved
        val iS = FloatArray(BINS) { 1f / mS[it].coerceIn(4f, 40f * sigmaY[it] + 6f) }
        val iA = FloatArray(BINS) { 1f / mA[it].coerceIn(18f, 60f * sigmaY[it] + 18f) }
        val iC = FloatArray(BINS) { 1f / mC[it].coerceIn(8f, 40f * sigmaC[it] + 10f) }

        Rows.run(ch) { from, to ->
            for (j in from until to) for (i in 0 until cw) {
                val c = j * cw + i
                if (sS[c] == OUTSIDE) continue
                val p = 2 * j * w + 2 * i
                val b = level(ref.y[p]) shr BIN_SHIFT
                val q0 = 1f / localAt(i, j)
                val e1 = (sS[c] * iS[b] * q0 - 3f) / 3f
                val e2 = (sA[c] * iA[b] * q0 - 1.45f) / 0.75f
                val e3 = (sC[c] * iC[b] * q0 - 2.6f) / 2.4f
                val k = ((1f - max(e1, max(e2, e3))).coerceIn(0f, 1f) * ONE).roundToInt()
                if (k == 0) continue
                val t = (j / half) * cols + i / half
                val x = 2 * i + mx[t]
                val y = 2 * j + my[t]
                val q = y * w + x
                accY[p] += k * alt.y[q]
                accY[p + 1] += k * alt.y[q + 1]
                accY[p + w] += k * alt.y[q + w]
                accY[p + w + 1] += k * alt.y[q + w + 1]
                val cq = chroma(x, y)
                accU[c] += k * alt.u[cq]
                accV[c] += k * alt.v[cq]
                weight[c] = (weight[c] + k).toShort()
            }
        }
        frames++
    }

    private fun chroma(x: Int, y: Int) = min((y + 1) shr 1, ch - 1).let { if (y and 1 == 0) y shr 1 else it } * cw +
        (if (x and 1 == 0) x shr 1 else min((x + 1) shr 1, cw - 1))

    // ------------------------------------------------------------------ result

    /** Turns the sums into one picture. It reuses the reference frame's memory; the merger is done afterwards. */
    fun result(): Merged {
        val rootN = FloatArray(cw * ch)
        val aY = accY
        val aU = accU
        val aV = accV
        Rows.run(ch) { from, to ->
            for (j in from until to) for (i in 0 until cw) {
                val c = j * cw + i
                val k = weight[c].toInt()
                val p = 2 * j * w + 2 * i
                ref.y[p] = Math.floorDiv(aY[p] + k / 2, k).toShort()
                ref.y[p + 1] = Math.floorDiv(aY[p + 1] + k / 2, k).toShort()
                ref.y[p + w] = Math.floorDiv(aY[p + w] + k / 2, k).toShort()
                ref.y[p + w + 1] = Math.floorDiv(aY[p + w + 1] + k / 2, k).toShort()
                ref.u[c] = Math.floorDiv(aU[c] + k / 2, k).toShort()
                ref.v[c] = Math.floorDiv(aV[c] + k / 2, k).toShort()
                // how much lower the noise here is than one typical frame's
                rootN[c] = sqrt(k / ONE.toFloat()) / localAt(i, j)
            }
        }
        accY = IntArray(0); accU = accY; accV = accY; refPyr = emptyList()
        return Merged(w, h, ref.y, ref.u, ref.v, rootN, sigmaY, sigmaC, ref.curve)
    }

    companion object {
        private const val TILE = Align.TILE
        private const val ONE = 8

        /** Side of a noise-measuring block, in 2×2 cells. */
        private const val BLOCK = 8
        private const val OUTSIDE: Short = Short.MIN_VALUE

        /** Value below which the fraction [q] of all counts lies (interpolated); NaN if there are too few. */
        private fun quantile(parts: List<IntArray>, q: Float, need: Int = 200): Float {
            val n = parts[0].size
            val sum = LongArray(n)
            for (p in parts) for (i in 0 until n) sum[i] += p[i].toLong()
            val total = sum.sum()
            if (total < need) return Float.NaN
            val want = total * q.toDouble()
            var c = 0.0
            for (i in 0 until n) {
                if (c + sum[i] >= want) {
                    val f = ((want - c) / sum[i]).toFloat()
                    // |difference| 0 covers half a step, every other value a whole one
                    return if (i == 0) 0.5f * f else i - 0.5f + f
                }
                c += sum[i]
            }
            return n.toFloat()
        }

        /** Replaces brightness levels without data by their nearest neighbour, then smooths a little. */
        private fun fill(v: FloatArray): FloatArray {
            val known = v.indices.filter { !v[it].isNaN() }
            if (known.isEmpty()) return FloatArray(v.size) { 1f }
            val f = FloatArray(v.size) { i -> v[known.minBy { abs(it - i) }] }
            return FloatArray(v.size) { i -> (f[max(0, i - 1)] + 2 * f[i] + f[min(v.size - 1, i + 1)]) / 4 }
        }

        /** Noise estimate from a single plane, using its calmest blocks. */
        private fun spatialNoise(d: ShortArray, w: Int, h: Int, luma: ShortArray = d, lw: Int = w): FloatArray {
            val m = lw / w
            val size = 16
            val hist = Rows.map(h / size) { from, to ->
                val hh = Array(BINS) { IntArray(2048) }
                for (bj in from until to) for (bi in 0 until (w - 4) / size) {
                    var e = 0
                    var l = 0
                    for (j in bj * size until (bj + 1) * size) for (i in bi * size + 2 until (bi + 1) * size + 2) {
                        val p = j * w + i
                        e += abs(2 * d[p] - d[p - 2] - d[p + 2])
                        l += level(luma[m * j * lw + m * i])
                    }
                    hh[l / (size * size) shr BIN_SHIFT][min(2047, e / (32 * FP))]++
                }
                hh
            }
            // mean of |N(0, √6 σ)| = 1.954 σ; the calmest blocks sit about 10% under the average
            return fill(FloatArray(BINS) { b ->
                val q = quantile(hist.map { it[b] }, 0.08f, 40)
                if (q.isNaN()) q else (q * 32f / (size * size) / 1.954f * 1.1f).coerceAtLeast(0.3f)
            })
        }
    }
}
