package io.github.purecam.camera

import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES30
import android.util.Log
import java.io.File
import java.nio.Buffer
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Runs [Finish] on the graphics chip: clean-up, sharpening, highlights and colour of every pixel at once.
 * Gives the same picture as [CpuFinisher] to within one step out of 255. If anything goes wrong
 * the caller uses the processor instead, so a photo is never lost to a graphics driver.
 */
object GpuFinisher {
    private const val STRIP = 256
    private const val TAG = "PureCamGpu"

    /** Set after a failure; the graphics chip isn't tried again until the app restarts. */
    @Volatile var problem: String? = null
        private set

    private var marker: File? = null

    /**
     * A driver can crash the whole app, which no exception handler catches. [dir] holds a marker while the
     * graphics chip is at work. One left over from last time is a strike (the app may also just have been
     * closed at that moment); after two strikes the graphics chip isn't used again.
     */
    fun guard(dir: File) {
        val busy = File(dir, "gpu_busy")
        val strikes = File(dir, "gpu_strikes")
        marker = busy
        if (busy.exists()) runCatching { strikes.appendText("x"); busy.delete() }
        if (strikes.length() >= 2) problem = "it crashed the app twice"
    }

    /** False if nothing usable was produced. Rows are delivered in order on the calling thread. */
    @Synchronized
    fun render(f: Finish, sink: PixelSink): Boolean {
        if (problem != null) return false
        return try {
            marker?.createNewFile()
            Session().use { it.render(f, sink) }
            true
        } catch (e: Exception) {
            problem = e.message ?: e.javaClass.simpleName
            Log.w("PureCam", "Graphics chip not used: $problem")
            false
        } finally {
            marker?.delete()
        }
    }

    private class Session : AutoCloseable {
        private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private var context = EGL14.EGL_NO_CONTEXT
        private var surface = EGL14.EGL_NO_SURFACE
        private val programs = HashMap<String, Int>()
        private val upload: ByteBuffer = ByteBuffer.allocateDirect(4 shl 20).order(ByteOrder.nativeOrder())

        init {
            try {
                check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) { "no display" }
                val config = arrayOfNulls<EGLConfig>(1)
                val attributes = intArrayOf(EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE)
                check(EGL14.eglChooseConfig(display, attributes, 0, config, 0, 1, IntArray(1), 0) && config[0] != null) { "no OpenGL ES 3" }
                context = EGL14.eglCreateContext(display, config[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
                check(context != EGL14.EGL_NO_CONTEXT) { "no OpenGL ES 3 context" }
                surface = EGL14.eglCreatePbufferSurface(display, config[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
                check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "context refused" }
            } catch (e: Exception) {
                close()
                throw e
            }
        }

        /** Deleting the context frees all its textures and programs. */
        override fun close() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            EGL14.eglReleaseThread()
        }

        private inner class Clean(val m: Merged, luma: Float) {
            var y = shorts(GLES30.GL_R16I, m.w, m.h, 1) { row, out -> out.put(m.y, row * m.w, m.w) }
            var uv = shorts(GLES30.GL_RG16I, m.cw, m.ch, 2) { row, out ->
                for (p in row * m.cw until (row + 1) * m.cw) { out.put(m.u[p]); out.put(m.v[p]) }
            }
            val rootN = floats(GLES30.GL_R32F, m.cw, m.ch) { row, out -> out.put(m.rootN, row * m.cw, m.cw) }

            init {
                var other = empty(GLES30.GL_RG16I, m.cw, m.ch)
                for ((i, step) in Merged.CHROMA_STEPS.withIndex()) {
                    draw(Shaders.CHROMA, other, m.cw, m.ch, "uY" to y, "uUV" to uv, "uRootN" to rootN) { p ->
                        noise(p); GLES30.glUniform1i(at(p, "uStep"), step); GLES30.glUniform1f(at(p, "uShrink"), Merged.PASS[i])
                    }
                    val t = uv; uv = other; other = t
                }
                delete(other)
                if (luma > 0f) {
                    other = empty(GLES30.GL_R16I, m.w, m.h)
                    for ((i, step) in Merged.LUMA_STEPS.withIndex()) {
                        draw(Shaders.LUMA, other, m.w, m.h, "uY" to y, "uUV" to uv, "uRootN" to rootN) { p ->
                            noise(p); GLES30.glUniform1i(at(p, "uStep"), step); GLES30.glUniform1f(at(p, "uShrink"), Merged.PASS[i])
                            GLES30.glUniform1i(at(p, "uMix"), (luma.coerceIn(0f, 1f) * 256).roundToInt())
                        }
                        val t = y; y = other; other = t
                    }
                    delete(other)
                }
            }

            fun noise(p: Int) {
                GLES30.glUniform1fv(at(p, "uSigmaY"), BINS, m.sigmaY, 0)
                GLES30.glUniform1fv(at(p, "uSigmaC"), BINS, m.sigmaC, 0)
            }
        }

        fun render(f: Finish, sink: PixelSink) {
            val w = f.base.w
            val h = f.base.h
            val limit = IntArray(1)
            GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, limit, 0)
            check(limit[0] >= maxOf(w, h)) { "pictures over ${limit[0]} pixels don't fit" }
            val id = IntArray(1)
            GLES30.glGenVertexArrays(1, id, 0)
            GLES30.glBindVertexArray(id[0])
            GLES30.glGenFramebuffers(1, id, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, id[0])
            GLES30.glDisable(GLES30.GL_DITHER)

            val base = Clean(f.base, f.luma)
            Log.d(TAG, "normal frames cleaned")
            val hdr = f.hdr
            val short = hdr?.let { Clean(it.short, f.luma) }
            if (hdr != null) Log.d(TAG, "dark frames cleaned")
            // every sampler needs a texture of its own kind, even when it isn't read
            val grid = if (hdr != null) floats(GLES30.GL_R32F, 6 * hdr.gw, hdr.gh) { row, out ->
                out.put(hdr.a, row * hdr.gw, hdr.gw); out.put(hdr.b, row * hdr.gw, hdr.gw); out.put(hdr.ratio, row * hdr.gw, hdr.gw)
                for (c in 0..2) out.put(hdr.fill, (c * hdr.gh + row) * hdr.gw, hdr.gw)
            } else base.rootN
            val out = empty(GLES30.GL_RGBA8, w, h)
            draw(
                Shaders.FINISH, out, w, h, "uY" to base.y, "uUV" to base.uv, "uRootN" to base.rootN,
                "uShortY" to (short?.y ?: base.y), "uShortUV" to (short?.uv ?: base.uv), "uGrid" to grid,
            ) { p ->
                base.noise(p)
                GLES30.glUniform1f(at(p, "uSharpen"), f.sharpen)
                GLES30.glUniform1f(at(p, "uToe"), f.base.curve.toe)
                GLES30.glUniform3fv(at(p, "uMissing"), BINS, f.base.missing, 0)
                GLES30.glUniform1i(at(p, "uHdr"), if (hdr != null) 1 else 0)
                GLES30.glUniform1f(at(p, "uPress"), hdr?.press ?: 0f)
                GLES30.glUniform1f(at(p, "uLift"), hdr?.lift ?: 0f)
            }

            Log.d(TAG, "finished drawing, hdr ${hdr != null}")
            // Everything is read before any of it is used, so a failure half way leaves nothing behind
            val px = IntArray(w * STRIP)
            val read = ByteBuffer.allocateDirect(w * STRIP * 4).order(ByteOrder.LITTLE_ENDIAN)
            var y0 = 0
            while (y0 < h) {
                val n = min(STRIP, h - y0)
                read.clear()
                GLES30.glReadPixels(0, y0, w, n, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, read)
                ok("read")
                read.asIntBuffer().get(px, 0, w * n)
                plausible(f, y0, n, px)
                sink.put(y0, n, px)
                y0 += n
            }
        }

        /** Guards against drivers that draw nonsense without reporting an error. */
        private fun plausible(f: Finish, y0: Int, rows: Int, px: IntArray) {
            var off = 0f
            var k = 0
            for (j in 0 until rows step 16) for (i in 0 until f.base.w step 16) {
                val c = px[j * f.base.w + i]
                val got = 0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)
                val want = Curve.srgb(f.base.curve.light(f.base.y[(y0 + j) * f.base.w + i].toFloat())) * 255
                off += abs(got - want)
                k++
            }
            check(off / k < if (f.hdr != null) 90f else 24f) { "wrong picture" }
        }

        // ---------------------------------------------------------------- small OpenGL helpers

        private fun at(p: Int, name: String) = GLES30.glGetUniformLocation(p, name)

        private fun ok(what: String) {
            val e = GLES30.glGetError()
            check(e == GLES30.GL_NO_ERROR) { "$what failed (0x${Integer.toHexString(e)})" }
        }

        private fun delete(t: Int) = GLES30.glDeleteTextures(1, intArrayOf(t), 0)

        private fun empty(format: Int, w: Int, h: Int): Int {
            val id = IntArray(1)
            GLES30.glGenTextures(1, id, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, id[0])
            GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, format, w, h)
            for (p in intArrayOf(GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_TEXTURE_MAG_FILTER)) {
                GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, p, GLES30.GL_NEAREST)
            }
            ok("texture")
            return id[0]
        }

        private fun fill(format: Int, w: Int, h: Int, layout: Int, type: Int, rowBytes: Int, write: (Int, ByteBuffer) -> Unit): Int {
            val t = empty(format, w, h)
            GLES30.glPixelStorei(GLES30.GL_UNPACK_ALIGNMENT, 1)
            val rows = upload.capacity() / rowBytes
            var y0 = 0
            while (y0 < h) {
                val n = min(rows, h - y0)
                for (j in 0 until n) { upload.clear(); upload.position(j * rowBytes); write(y0 + j, upload) }
                upload.clear()
                GLES30.glTexSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, y0, w, n, layout, type, upload as Buffer)
                y0 += n
            }
            ok("upload")
            Log.d(TAG, "uploaded ${w}x$h")
            return t
        }

        private fun shorts(format: Int, w: Int, h: Int, channels: Int, write: (Int, java.nio.ShortBuffer) -> Unit) = fill(
            format, w, h, if (channels == 1) GLES30.GL_RED_INTEGER else GLES30.GL_RG_INTEGER, GLES30.GL_SHORT, w * channels * 2,
        ) { row, b -> write(row, b.asShortBuffer()) }

        private fun floats(format: Int, w: Int, h: Int, write: (Int, java.nio.FloatBuffer) -> Unit) = fill(
            format, w, h, GLES30.GL_RED, GLES30.GL_FLOAT, w * 4,
        ) { row, b -> write(row, b.asFloatBuffer()) }

        private fun program(fragment: String): Int = programs.getOrPut(fragment) {
            val p = GLES30.glCreateProgram()
            for ((type, source) in listOf(GLES30.GL_VERTEX_SHADER to Shaders.VERTEX, GLES30.GL_FRAGMENT_SHADER to fragment)) {
                val s = GLES30.glCreateShader(type)
                GLES30.glShaderSource(s, source)
                GLES30.glCompileShader(s)
                val done = IntArray(1)
                GLES30.glGetShaderiv(s, GLES30.GL_COMPILE_STATUS, done, 0)
                check(done[0] != 0) { "shader: ${GLES30.glGetShaderInfoLog(s)?.take(200)}" }
                GLES30.glAttachShader(p, s)
            }
            GLES30.glLinkProgram(p)
            val done = IntArray(1)
            GLES30.glGetProgramiv(p, GLES30.GL_LINK_STATUS, done, 0)
            check(done[0] != 0) { "program: ${GLES30.glGetProgramInfoLog(p)?.take(200)}" }
            p
        }

        private fun draw(fragment: String, target: Int, w: Int, h: Int, vararg textures: Pair<String, Int>, values: (Int) -> Unit) {
            val p = program(fragment)
            GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, target, 0)
            check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "format not drawable" }
            GLES30.glViewport(0, 0, w, h)
            GLES30.glUseProgram(p)
            for ((i, t) in textures.withIndex()) {
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + i)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, t.second)
                GLES30.glUniform1i(at(p, t.first), i)
            }
            values(p)
            Log.d(TAG, "draw ${w}x$h")
            GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            // one pass at a time: phones stop a graphics job that takes too long
            GLES30.glFinish()
            ok("drawing")
        }
    }
}
