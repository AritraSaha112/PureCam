package io.github.purecam.camera

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * What the zoom logic needs to know about a lens. [ratio] is its magnification next to the 1× lens;
 * [minZoom]/[maxZoom] are the limits of the value the camera accepts for it.
 */
data class ZoomLens(
    val key: String,
    val openId: String,
    val front: Boolean,
    val ratio: Float,
    val zoomRatio: Float?,
    val minZoom: Float = 1f,
    val maxZoom: Float = 1f,
) {
    /** Smallest and largest zoom (relative to the 1× lens) this lens's camera can show without reopening. */
    val minEff: Float get() = if (zoomRatio == null) ratio else minZoom
    val maxEff: Float get() = max(if (zoomRatio == null) ratio * maxZoom else maxZoom, minEff)

    /** True when both lenses are served by the same open camera. */
    fun sameCamera(o: ZoomLens) = key == o.key || (zoomRatio != null && o.zoomRatio != null && openId == o.openId)
}

/** What a zoom action needs from the camera: nothing new, a new request, or a different camera. */
enum class ZoomChange { NONE, SAME_CAMERA, REOPEN, REFUSED }

/**
 * The single source of truth for zoom. [zoom] is always relative to the 1× lens (0.5, 1, 2.4, 3 …);
 * the value sent to whichever camera is open is derived from it by [request].
 * Not thread safe: the app only changes it on the main thread.
 */
class ZoomModel {
    var lenses: List<ZoomLens> = emptyList()
        private set
    var lens: ZoomLens? = null
        private set
    var zoom = 1f
        private set

    private var from = 1f
    private var to = 1f
    private var startMs = 0L
    var animating = false
        private set

    private fun family(front: Boolean) = lenses.filter { it.front == front }
    private val family get() = lens?.let { family(it.front) } ?: emptyList()

    fun range(): Pair<Float, Float> {
        val f = family
        if (f.isEmpty()) return 1f to 1f
        val lo = f.minOf { it.ratio }
        val hi = f.maxOf { it.maxEff }.coerceAtMost(MAX_ZOOM)
        return lo to max(hi, lo)
    }

    /** Zoom buttons: one per lens, plus 2× when no lens is near it. */
    fun presets(): List<Float> {
        val f = family
        if (f.isEmpty()) return emptyList()
        val (lo, hi) = range()
        val out = f.map { it.ratio }.toMutableList()
        if (2f >= lo && 2f <= hi && out.none { abs(it - 2f) < 0.25f }) out += 2f
        return out.sorted()
    }

    private fun lensFor(f: List<ZoomLens>, z: Float) =
        f.filter { it.ratio <= z * 1.001f }.maxByOrNull { it.ratio } ?: f.minByOrNull { it.ratio }

    fun needsReopen(target: Float): Boolean {
        val cur = lens ?: return false
        val pick = lensFor(family, target) ?: return false
        return !cur.sameCamera(pick)
    }

    /** A zoom button: exact target, animated when the camera stays open. */
    fun tap(target: Float, recording: Boolean, nowMs: Long): ZoomChange {
        val cur = lens ?: return ZoomChange.NONE
        val (lo, hi) = range()
        val t = target.coerceIn(lo, hi)
        val pick = lensFor(family, t) ?: return ZoomChange.NONE
        val z = t.coerceIn(pick.minEff, pick.maxEff)
        if (!cur.sameCamera(pick)) {
            if (recording) return ZoomChange.REFUSED
            set(pick, z)
            return ZoomChange.REOPEN
        }
        lens = pick
        if (abs(z - zoom) < 0.001f) { zoom = z; animating = false; return ZoomChange.SAME_CAMERA }
        from = zoom; to = z; startMs = nowMs; animating = true
        return ZoomChange.SAME_CAMERA
    }

    /**
     * Continuous zoom (pinch or dial). Crossing to another camera reopens it once, with a little
     * hysteresis so it doesn't flip back and forth; while recording it stays on the open camera.
     */
    fun drag(target: Float, recording: Boolean): ZoomChange {
        val cur = lens ?: return ZoomChange.NONE
        val (lo, hi) = range()
        val t = target.coerceIn(lo, hi)
        var pick = lensFor(family, t) ?: return ZoomChange.NONE
        if (!cur.sameCamera(pick)) {
            val stay = recording ||
                (pick.ratio > cur.ratio && t <= cur.maxEff && t < pick.ratio * 1.05f) ||
                (pick.ratio < cur.ratio && t > cur.minEff * 0.97f)
            if (stay) pick = lensFor(family.filter { it.sameCamera(cur) }, t) ?: cur
        }
        val reopen = !cur.sameCamera(pick)
        set(pick, t.coerceIn(pick.minEff, pick.maxEff))
        return if (reopen) ZoomChange.REOPEN else ZoomChange.SAME_CAMERA
    }

    fun pinch(factor: Float, recording: Boolean) = drag(zoom * factor, recording)

    /** Advances a button animation; returns true while there is more to do. Ends exactly on the target. */
    fun tick(nowMs: Long): Boolean {
        if (!animating) return false
        val t = ((nowMs - startMs) / ANIM_MS.toFloat()).coerceIn(0f, 1f)
        if (t >= 1f) {
            zoom = to
            animating = false
        } else {
            val e = 1f - (1f - t) * (1f - t) * (1f - t)
            // in log space so the zoom feels even
            zoom = exp(ln(from) + (ln(to) - ln(from)) * e)
        }
        return animating
    }

    /** Switching cameras between front and back always starts at 1×. */
    fun flip(recording: Boolean): ZoomChange {
        val cur = lens ?: return ZoomChange.NONE
        if (recording) return ZoomChange.REFUSED
        val next = family(!cur.front).minByOrNull { abs(it.ratio - 1f) } ?: return ZoomChange.NONE
        set(next, next.ratio)
        return ZoomChange.REOPEN
    }

    /** Start-up, or falling back from a lens the phone refused: that lens at its own magnification. */
    fun select(l: ZoomLens) = set(l, l.ratio)

    /**
     * The lens list changed (photo ↔ video, or a lens was refused): keep the same zoom on whichever
     * lens now provides it.
     */
    fun setLenses(list: List<ZoomLens>): ZoomChange {
        lenses = list
        val cur = lens ?: return ZoomChange.NONE
        val f = family(cur.front).ifEmpty { list }
        val same = f.firstOrNull { it.key == cur.key }
        val z = if (animating) to else zoom
        val next = lensFor(f, z) ?: return ZoomChange.NONE
        // Stay on the current lens if it still exists and its camera can show this zoom
        val pick = if (same != null && z >= same.minEff * 0.97f && z <= same.maxEff && (next.sameCamera(same) || z < next.ratio * 1.05f)) {
            if (next.sameCamera(same)) next else same
        } else next
        set(pick, z.coerceIn(pick.minEff, pick.maxEff))
        return if (cur.sameCamera(pick)) ZoomChange.SAME_CAMERA else ZoomChange.REOPEN
    }

    private fun set(l: ZoomLens, z: Float) {
        lens = l
        zoom = z
        animating = false
    }

    companion object {
        const val MAX_ZOOM = 10f
        const val ANIM_MS = 200L

        /** The value to ask of the camera opened as [open] so the picture shows [zoom]. */
        fun request(open: ZoomLens, zoom: Float): Float = (open.zoomRatio ?: 1f) * zoom / open.ratio

        /** Index of the button that is lit for [zoom]: the last one at or below it. */
        fun activePreset(presets: List<Float>, zoom: Float): Int =
            presets.indexOfLast { it <= zoom * 1.005f }.coerceAtLeast(0)
    }
}
