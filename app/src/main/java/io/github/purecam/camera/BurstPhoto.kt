package io.github.purecam.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureResult
import android.media.Image
import android.os.Build
import androidx.exifinterface.media.ExifInterface
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.min
import kotlin.math.roundToInt

/** Converts between camera images, [YuvFrame]s and bitmaps, and writes the photo details (EXIF). */
object BurstPhoto {

    /**
     * How many frames to merge. Always as many as possible: even in sunshine the dark parts of a
     * high-contrast scene are noisy. Low sensor gain needs slightly fewer.
     */
    fun frameCount(iso: Int, exposureNs: Long): Int {
        val byIso = if (iso <= 80) 6 else 8
        // Long manual exposures: keep the whole burst under about two seconds
        val byTime = (2_000_000_000L / exposureNs.coerceAtLeast(1L)).coerceIn(1L, 8L).toInt()
        return min(byIso, byTime)
    }

    /** Copies the picture, or only the part [r] of it. */
    fun fromImage(img: Image, r: Region? = null): YuvFrame {
        val f = if (r == null) YuvFrame(img.width and 1.inv(), img.height and 1.inv()) else YuvFrame(r.w, r.h)
        val x = r?.x ?: 0
        val y = r?.y ?: 0
        val p = img.planes
        copyPlane(p[0].buffer, p[0].rowStride, p[0].pixelStride, x, y, f.w, f.h, f.y)
        copyPlane(p[1].buffer, p[1].rowStride, p[1].pixelStride, x / 2, y / 2, f.cw, f.ch, f.u)
        copyPlane(p[2].buffer, p[2].rowStride, p[2].pixelStride, x / 2, y / 2, f.cw, f.ch, f.v)
        return f
    }

    private fun copyPlane(src: ByteBuffer, rowStride: Int, pixelStride: Int, x: Int, y: Int, w: Int, h: Int, out: ShortArray) {
        val buf = src.duplicate()
        val base = buf.position() + y * rowStride + x * pixelStride
        val row = ByteArray((w - 1) * pixelStride + 1)
        for (j in 0 until h) {
            buf.position(base + j * rowStride)
            buf.get(row, 0, row.size)
            var k = 0
            for (i in 0 until w) { out[j * w + i] = ((row[k].toInt() and 255) * FP).toShort(); k += pixelStride }
        }
    }

    /** For phones that can't deliver full-size YUV: decodes a full-quality JPEG frame instead. */
    fun fromJpeg(jpeg: ByteArray): YuvFrame {
        val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: error("Could not read a frame")
        val f = YuvFrame(bmp.width and 1.inv(), bmp.height and 1.inv())
        val w = f.w
        val px = IntArray(w * 2)
        for (cj in 0 until f.ch) {
            bmp.getPixels(px, 0, w, 0, 2 * cj, w, 2)
            for (ci in 0 until f.cw) {
                var r = 0
                var g = 0
                var b = 0
                for (k in 0 until 4) {
                    val dx = k and 1
                    val dy = k shr 1
                    val c = px[dy * w + 2 * ci + dx]
                    val cr = (c shr 16) and 255
                    val cg = (c shr 8) and 255
                    val cb = c and 255
                    f.y[(2 * cj + dy) * w + 2 * ci + dx] = ((19595 * cr + 38470 * cg + 7471 * cb + 2048) shr 12).toShort()
                    r += cr; g += cg; b += cb
                }
                f.u[cj * f.cw + ci] = (128 * FP + ((-11059 * r - 21709 * g + 32768 * b) / 16384f).roundToInt()).toShort()
                f.v[cj * f.cw + ci] = (128 * FP + ((32768 * r - 27439 * g - 5329 * b) / 16384f).roundToInt()).toShort()
            }
        }
        bmp.recycle()
        return f
    }

    /** Turns a merged picture into a bitmap, on the graphics chip if possible. The second value tells whether it was. */
    fun finish(f: Finish): Pair<Bitmap, Boolean> {
        val bmp = Bitmap.createBitmap(f.base.w, f.base.h, Bitmap.Config.ARGB_8888)
        // keep bitmap access to one thread at a time
        val sink = PixelSink { y0, rows, px -> synchronized(bmp) { bmp.setPixels(px, 0, bmp.width, 0, y0, bmp.width, rows) } }
        val gpu = GpuFinisher.render(f, sink)
        if (!gpu) CpuFinisher.render(f, sink)
        return bmp to gpu
    }

    /** Cuts the zoomed part out of a finished picture and enlarges it. Recycles [b]. */
    fun enlarge(b: Bitmap, r: Region, zoom: Float): Bitmap {
        val src = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val w = b.width
        b.recycle()
        val s = Enlarge.scale(zoom)
        val out = Bitmap.createBitmap((r.iw * s).roundToInt(), (r.ih * s).roundToInt(), Bitmap.Config.ARGB_8888)
        Enlarge.draw(src, w, r, out.width, out.height) { y0, rows, px ->
            synchronized(out) { out.setPixels(px, 0, out.width, 0, y0, out.width, rows) }
        }
        return out
    }

    fun writeExif(to: ExifInterface, r: CaptureResult, ch: CameraCharacteristics, time: Date) {
        val stamp = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(time)
        val sub = String.format(Locale.US, "%03d", time.time % 1000)
        val mins = TimeZone.getDefault().getOffset(time.time) / 60_000
        val zone = String.format(Locale.US, "%s%02d:%02d", if (mins < 0) "-" else "+", Math.abs(mins) / 60, Math.abs(mins) % 60)
        to.setAttribute(ExifInterface.TAG_DATETIME, stamp)
        to.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, stamp)
        to.setAttribute(ExifInterface.TAG_DATETIME_DIGITIZED, stamp)
        to.setAttribute(ExifInterface.TAG_SUBSEC_TIME, sub)
        to.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, sub)
        to.setAttribute(ExifInterface.TAG_OFFSET_TIME, zone)
        to.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, zone)
        to.setAttribute(ExifInterface.TAG_MAKE, Build.MANUFACTURER)
        to.setAttribute(ExifInterface.TAG_MODEL, Build.MODEL)
        r.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { to.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
        r.get(CaptureResult.SENSOR_SENSITIVITY)?.let {
            val boost = r.get(CaptureResult.CONTROL_POST_RAW_SENSITIVITY_BOOST) ?: 100
            to.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, (it.toLong() * boost / 100).toString())
        }
        r.get(CaptureResult.LENS_APERTURE)?.let { to.setAttribute(ExifInterface.TAG_F_NUMBER, it.toDouble().toString()) }
        r.get(CaptureResult.LENS_FOCAL_LENGTH)?.let { mm ->
            to.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, "${(mm * 1000).roundToInt()}/1000")
            ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.let { s ->
                if (s.width > 0f) to.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, (mm * 36f / s.width).roundToInt().toString())
            }
        }
        to.setAttribute(ExifInterface.TAG_FLASH, if (r.get(CaptureResult.FLASH_STATE) == CaptureResult.FLASH_STATE_FIRED) "1" else "0")
    }

    /** Merging needs up to about 24 bytes per pixel, highlights about 8 more; checks that the app may use that much at all. */
    fun enoughMemory(w: Int, h: Int, highlights: Boolean = false): Boolean =
        Runtime.getRuntime().maxMemory() > w.toLong() * h * (if (highlights) 34 else 25)
}
