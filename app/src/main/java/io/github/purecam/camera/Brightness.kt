package io.github.purecam.camera

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** The brightness slider next to the focus box. Values are in stops (EV); the camera counts in its own steps. */
object Brightness {
    /** More than this rarely looks good, and a shorter range makes the slider easier to set. */
    private const val LIMIT = 2f

    fun available(range: IntRange, step: Float) = step > 0f && range.first < range.last

    fun limits(range: IntRange, step: Float): ClosedFloatingPointRange<Float> =
        max(-LIMIT, range.first * step)..min(LIMIT, range.last * step)

    /** Camera steps for [stops], with a small catch at zero so the normal exposure is easy to find again. */
    fun steps(stops: Float, range: IntRange, step: Float): Int =
        if (abs(stops) < 0.12f) 0 else (stops / step).roundToInt().coerceIn(range)

    /** How long the focus box stays after the last touch; null = until something else is tapped. */
    fun holdMs(adjusted: Boolean, video: Boolean): Long? = when {
        // The picture must not change brightness by itself in the middle of a video
        video -> if (adjusted) null else 8_000
        else -> if (adjusted) 20_000 else 5_000
    }

    /** Whether a drag of ([dx], [dy]) goes along the slider of a phone whose interface is turned by [rotation]°. */
    fun along(dx: Float, dy: Float, rotation: Int): Float = when (quarter(rotation)) {
        0 -> -dy
        1 -> dx
        2 -> dy
        else -> -dx
    }

    fun quarter(rotation: Int): Int = Math.floorMod((rotation / 90f).roundToInt(), 4)

    /**
     * Centre of the slider for a focus box at ([x], [y]) in a [w]×[h] picture: beside the box, on the
     * other side when there is no room, and moved along so it is never cut off or under the zoom buttons.
     */
    fun place(x: Float, y: Float, w: Float, h: Float, rotation: Int, offset: Float, halfLength: Float, halfWidth: Float, bottom: Float): Pair<Float, Float> {
        val q = quarter(rotation)
        val upright = q % 2 == 0
        val dir = if (q == 0 || q == 1) 1 else -1
        val hx = if (upright) halfWidth else halfLength
        val hy = if (upright) halfLength else halfWidth
        fun side(at: Float, lo: Float, hi: Float): Float =
            (at + dir * offset).let { if (it in lo..hi) it else at - dir * offset }.coerceIn(lo, max(lo, hi))
        val loX = hx
        val hiX = w - hx
        val loY = hy
        val hiY = h - hy - bottom
        return if (upright) side(x, loX, hiX) to y.coerceIn(loY, max(loY, hiY))
        else x.coerceIn(loX, max(loX, hiX)) to side(y, loY, hiY)
    }
}
