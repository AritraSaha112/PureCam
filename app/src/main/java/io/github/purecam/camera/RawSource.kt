package io.github.purecam.camera

import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.params.LensShadingMap
import android.media.Image
import java.nio.ByteOrder

/** Reads RAW camera images and the colour data that comes with them. */
object RawSource {

    /** Colours of the 2×2 filter cell, row by row: 0 red, 1 green, 2 blue. Null for unusual sensors. */
    fun colours(ch: CameraCharacteristics): IntArray? = when (ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT)) {
        CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_RGGB -> intArrayOf(0, 1, 1, 2)
        CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GRBG -> intArrayOf(1, 0, 2, 1)
        CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_GBRG -> intArrayOf(1, 2, 0, 1)
        CameraMetadata.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT_BGGR -> intArrayOf(2, 1, 1, 0)
        else -> null
    }

    fun black(ch: CameraCharacteristics, r: CaptureResult): FloatArray {
        val pattern = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        return r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.takeIf { it.size == 4 }?.copyOf()
            ?: FloatArray(4) { pattern?.getOffsetForIndex(it and 1, it shr 1)?.toFloat() ?: 0f }
    }

    fun white(ch: CameraCharacteristics, r: CaptureResult): Float =
        (r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: 1023).toFloat()

    /** Null when the phone doesn't supply everything that is needed. */
    fun format(ch: CameraCharacteristics, r: CaptureResult, w: Int, h: Int): RawFormat? {
        val colour = colours(ch) ?: return null
        val pattern = ch.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)
        val black = r.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.takeIf { it.size == 4 }?.copyOf()
            ?: FloatArray(4) { pattern?.getOffsetForIndex(it and 1, it shr 1)?.toFloat() ?: return null }
        val white = (r.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL) ?: ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL) ?: return null).toFloat()
        if (black.any { it >= white * 0.8f }) return null
        val wb = r.get(CaptureResult.COLOR_CORRECTION_GAINS) ?: return null
        val m = r.get(CaptureResult.COLOR_CORRECTION_TRANSFORM) ?: return null
        val boost = (r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100) / 100f
        val green = (wb.greenEven + wb.greenOdd) / 2
        if (green <= 0f || wb.red <= 0f || wb.blue <= 0f) return null
        val gains = floatArrayOf(wb.red, green, wb.blue)
        val matrix = FloatArray(9) { m.getElement(it % 3, it / 3).toFloat() }
        // each row should keep white white
        for (row in 0 until 3) if (matrix[row * 3] + matrix[row * 3 + 1] + matrix[row * 3 + 2] !in 0.7f..1.4f) return null

        val iso = r.get(CaptureResult.SENSOR_SENSITIVITY) ?: 100
        val noise = r.get(CaptureResult.SENSOR_NOISE_PROFILE)?.firstOrNull()
        val s = noise?.first ?: 0.0
        val floor = if (noise != null && s > 0) noise.second / s + 0.375 * s else 0.003 * iso / 100
        val toe = (floor * boost * 1.4).toFloat().coerceIn(0.0005f, 0.03f)

        val map = r.get(CaptureResult.STATISTICS_LENS_SHADING_CORRECTION_MAP)
            ?.takeIf { ch.get(CameraCharacteristics.SENSOR_INFO_LENS_SHADING_APPLIED) != true && it.columnCount > 1 && it.rowCount > 1 }
        return RawFormat(
            w, h, colour, black, white,
            FloatArray(4) { gains[colour[it]] * boost }, matrix, Curve(toe),
            map?.let { shading(it, colour) }, map?.columnCount ?: 0, map?.rowCount ?: 0,
        )
    }

    private fun shading(map: LensShadingMap, colour: IntArray) = Array(4) { position ->
        // the map's channels are red, green on even rows, green on odd rows, blue
        val channel = when (colour[position]) { 0 -> 0; 1 -> 1 + position / 2; else -> 3 }
        FloatArray(map.columnCount * map.rowCount) { map.getGainFactor(channel, it % map.columnCount, it / map.columnCount) }
    }

    fun rows(img: Image): RawRows {
        val plane = img.planes[0]
        val buffer = plane.buffer
        val stride = plane.rowStride
        return RawRows { row, out ->
            val b = buffer.duplicate().order(ByteOrder.nativeOrder())
            b.position(row * stride)
            b.asShortBuffer().get(out, 0, out.size)
        }
    }

    fun scaled(f: RawFormat, by: FloatArray) = RawFormat(
        f.w, f.h, f.colour, f.black, f.white, FloatArray(4) { f.gain[it] * by[f.colour[it]] },
        f.matrix, f.curve, f.shading, f.shadingCols, f.shadingRows,
    )
}
