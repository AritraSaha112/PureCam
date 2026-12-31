package io.github.purecam.camera

import android.content.Context
import android.os.Build

enum class Flash { OFF, AUTO, ON, TORCH }

enum class Mode(val label: String) {
    ASTRO("Astro"), NIGHT("Night"), VIDEO("Video"), PHOTO("Photo"), PORTRAIT("Portrait"), PRO("Pro");

    val video: Boolean get() = this == VIDEO
}

enum class VideoProfile(val short: String, val title: String, val detail: String) {
    STANDARD("STD", "Standard", "Stabilised, clean, ready to share."),
    NATURAL("NAT", "Natural", "Processing off: no noise reduction or sharpening."),
    LOG("LOG", "PureLog", "Flat log curve for grading. Apply the PureLog LUT when editing."),
    HDR("HDR", "HDR 10-bit", "Brighter highlights and smoother colour (HLG, HEVC)."),
}

enum class Codec(val title: String, val detail: String) {
    H264("H.264", "Plays everywhere"),
    HEVC("HEVC (H.265)", "About 30% smaller files"),
}

class Settings(context: Context) {
    private val sp = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private fun bool(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun put(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()
    private fun int(k: String, d: Int) = sp.getInt(k, d)
    private fun put(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun str(k: String) = sp.getString(k, null)
    private fun put(k: String, v: String?) = sp.edit().putString(k, v).apply()

    var raw: Boolean
        get() = bool("raw", false)
        set(v) = put("raw", v)
    var clean: Boolean
        get() = bool("clean", true)
        set(v) = put("clean", v)
    var hdr: Boolean
        get() = bool("hdr", true)
        set(v) = put("hdr", v)
    /** Colour correction of each lens' RAW frames, once checked; checked again after a system update. */
    var rawGain: Map<String, FloatArray>
        get() = if (str("rawGainBuild") != Build.DISPLAY) emptyMap() else sp.getStringSet("rawGain", null).orEmpty().mapNotNull { line ->
            val g = line.substringAfterLast('=').split(' ').mapNotNull { it.toFloatOrNull() }
            if (g.size == 3) line.substringBeforeLast('=') to g.toFloatArray() else null
        }.toMap()
        set(v) {
            put("rawGainBuild", Build.DISPLAY)
            sp.edit().putStringSet("rawGain", v.map { (k, g) -> "$k=" + g.joinToString(" ") }.toSet()).apply()
        }
    var grid: Boolean
        get() = bool("grid", true)
        set(v) = put("grid", v)
    var sound: Boolean
        get() = bool("sound", true)
        set(v) = put("sound", v)
    var volumeShutter: Boolean
        get() = bool("volumeShutter", true)
        set(v) = put("volumeShutter", v)
    var uwCorrection: Boolean
        get() = bool("uwCorrection", false)
        set(v) = put("uwCorrection", v)
    var stabilization: Boolean
        get() = bool("stabilization", true)
        set(v) = put("stabilization", v)
    var timer: Int
        get() = int("timer", 0)
        set(v) = put("timer", v)
    var videoRes: Int
        get() = int("videoRes", 2160)
        set(v) = put("videoRes", v)
    var videoFps: Int
        get() = int("videoFps", 30)
        set(v) = put("videoFps", v)
    var lastLens: String?
        get() = str("lastLens")
        set(v) = put("lastLens", v)
    var aperture: Float
        get() = sp.getFloat("aperture", 2.8f)
        set(v) = sp.edit().putFloat("aperture", v).apply()
    var flash: Flash
        get() = runCatching { Flash.valueOf(str("flash")!!) }.getOrDefault(Flash.OFF)
        set(v) = put("flash", v.name)
    var look: Look
        get() = runCatching { Look.valueOf(str("look")!!) }.getOrDefault(Look.NATURAL)
        set(v) = put("look", v.name)
    var videoProfile: VideoProfile
        get() = runCatching { VideoProfile.valueOf(str("videoProfile")!!) }.getOrDefault(VideoProfile.STANDARD)
        set(v) = put("videoProfile", v.name)
    var codec: Codec
        get() = runCatching { Codec.valueOf(str("codec")!!) }.getOrDefault(Codec.H264)
        set(v) = put("codec", v.name)
}
