package io.github.purecam
import android.util.Log
import io.github.purecam.camera.*
import org.junit.Test
class GpuProbe {
    private fun frame(w: Int, h: Int, light: Float, seed: Long, none: Boolean = false) = YuvFrame(w, h).apply {
        val r = java.util.Random(seed)
        for (j in 0 until h) for (i in 0 until w) {
            val v = (if (i < w / 2) 0.02f + 0.2f * ((i / 20 + j / 20) and 1) else 1.5f + 2f * ((i / 30) and 1)) * light
            y[j * w + i] = (Curve.SRGB.fromLight(v) + r.nextInt(97) - 48).coerceIn(0, 4080).toShort()
        }
        for (c in u.indices) { u[c] = (1900 + r.nextInt(60)).toShort(); v[c] = (2150 + r.nextInt(60)).toShort() }
    }
    private fun go(name: String, w: Int, h: Int, hdr: Boolean, none: Boolean) {
        Log.i("Probe", "START $name")
        val base = FrameMerger(frame(w, h, 1f, 1)).result()
        val x = if (hdr) Hdr.combine(base, FrameMerger(frame(w, h, .125f, 3)).result(), 8f) else null
        if (none && x != null) for (p in 0 until w * 8) x.short.y[p] = Merged.NONE
        var sum = 0L
        val ok = GpuFinisher.render(Finish(base, x, 1f, .3f)) { _, n, px -> for (p in 0 until n * w) sum += px[p] and 255 }
        Log.i("Probe", "DONE $name ok=$ok hdr=${x != null} problem=${GpuFinisher.problem} mean=${sum / (w * h)}")
    }
    @Test fun all() {
        go("small plain", 640, 480, false, false); go("small plain again", 640, 480, false, false)
        go("small hdr", 640, 480, true, false); go("small hdr none", 640, 480, true, true)
        go("big plain", 1856, 1392, false, false); go("big hdr", 1856, 1392, true, false); go("big hdr none", 1856, 1392, true, true)
        for (k in 1..4) go("big hdr repeat $k", 1856, 1392, true, true)
    }
}
