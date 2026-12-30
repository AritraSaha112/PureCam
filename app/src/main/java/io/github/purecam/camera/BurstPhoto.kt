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

    fun fromImage(img: Image): YuvFrame {
        val f = YuvFrame(img.width and 1.inv(), img.height and 1.inv())
        val p = img.planes
        copyPlane(p[0].buffer, p[0].rowStride, p[0].pixelStride, f.w, f.h, f.y)
        copyPlane(p[1].buffer, p[1].rowStride, p[1].pixelStride, f.cw, f.ch, f.u)
        copyPlane(p[2].buffer, p[2].rowStride, p[2].pixelStride, f.cw, f.ch, f.v)
        return f
    }

    private fun copyPlane(src: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int, out: ByteArray) {
        val buf = src.duplicate()
        val base = buf.position()
        val row = ByteArray((w - 1) * pixelStride + 1)
        for (j in 0 until h) {
            buf.position(base + j * rowStride)
            if (pixelStride == 1) {
                buf.get(out, j * w, w)
            } else {
                buf.get(row, 0, row.size)
                var k = 0
                for (i in 0 until w) { out[j * w + i] = row[k]; k += pixelStride }
            }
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
                    f.y[(2 * cj + dy) * w + 2 * ci + dx] = ((19595 * cr + 38470 * cg + 7471 * cb + 32768) shr 16).toByte()
                    r += cr; g += cg; b += cb
                }
                f.u[cj * f.cw + ci] = (128 + ((-11059 * r - 21709 * g + 32768 * b) / 262144f).roundToInt()).coerceIn(0, 255).toByte()
                f.v[cj * f.cw + ci] = (128 + ((32768 * r - 27439 * g - 5329 * b) / 262144f).roundToInt()).coerceIn(0, 255).toByte()
            }
        }
        bmp.recycle()
        return f
    }

    /** Full-range BT.601, the encoding Android cameras use for YUV photos. Colour is interpolated smoothly. */
    fun toBitmap(f: YuvFrame): Bitmap {
        val bmp = Bitmap.createBitmap(f.w, f.h, Bitmap.Config.ARGB_8888)
        val w = f.w
        val strip = 64
        val strips = (f.h + strip - 1) / strip
        Rows.run(strips) { a, b ->
            val px = IntArray(w * strip)
            for (s in a until b) {
                val y0 = s * strip
                val n = min(strip, f.h - y0)
                for (j in y0 until y0 + n) {
                    val cj = j shr 1
                    val cj2 = (if (j and 1 == 0) cj - 1 else cj + 1).coerceIn(0, f.ch - 1)
                    val r1 = cj * f.cw
                    val r2 = cj2 * f.cw
                    for (i in 0 until w) {
                        val ci = i shr 1
                        val ci2 = (if (i and 1 == 0) ci - 1 else ci + 1).coerceIn(0, f.cw - 1)
                        val u = 9 * (f.u[r1 + ci].toInt() and 255) + 3 * (f.u[r1 + ci2].toInt() and 255) +
                            3 * (f.u[r2 + ci].toInt() and 255) + (f.u[r2 + ci2].toInt() and 255) - 2048
                        val v = 9 * (f.v[r1 + ci].toInt() and 255) + 3 * (f.v[r1 + ci2].toInt() and 255) +
                            3 * (f.v[r2 + ci].toInt() and 255) + (f.v[r2 + ci2].toInt() and 255) - 2048
                        val y = ((f.y[j * w + i].toInt() and 255) shl 16) + 32768
                        val r = ((y + 5743 * v) shr 16).coerceIn(0, 255)
                        val g = ((y - 1410 * u - 2925 * v) shr 16).coerceIn(0, 255)
                        val bl = ((y + 7258 * u) shr 16).coerceIn(0, 255)
                        px[(j - y0) * w + i] = (255 shl 24) or (r shl 16) or (g shl 8) or bl
                    }
                }
                // setPixels only touches its own rows, but keep bitmap access single-threaded
                synchronized(bmp) { bmp.setPixels(px, 0, w, 0, y0, w, n) }
            }
        }
        return bmp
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

    /** Merging needs up to about 16 bytes per pixel; checks that the app may use that much at all. */
    fun enoughMemory(w: Int, h: Int): Boolean = Runtime.getRuntime().maxMemory() > w.toLong() * h * 20
}
