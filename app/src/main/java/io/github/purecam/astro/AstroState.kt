package io.github.purecam.astro

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

enum class FrameKind(val label: String, val folder: String, val help: String) {
    LIGHT("Lights", "lights", "Pictures of the sky. Stacked on the phone as they come in."),
    DARK("Darks", "darks", "Same settings with the lens covered. Removes hot pixels and sensor glow from later stacks."),
    BIAS("Bias", "bias", "Shortest exposure with the lens covered. For Siril or DeepSkyStacker."),
    FLAT("Flats", "flats", "An evenly lit white surface, such as a pale screen. For Siril or DeepSkyStacker."),
}

/** Everything the Astro screen shows. Set on the main thread. */
class AstroState(context: Context) {
    private val sp = context.getSharedPreferences("astro", Context.MODE_PRIVATE)

    // ---- the plan
    var kind by mutableStateOf(FrameKind.LIGHT)
    var seconds by mutableFloatStateOf(sp.getFloat("seconds", 10f))
        private set
    var iso by mutableIntStateOf(sp.getInt("iso", 1600))
        private set
    var frames by mutableIntStateOf(sp.getInt("frames", 100))
        private set
    /** Dioptres: 0 is infinity. */
    var focus by mutableFloatStateOf(sp.getFloat("focus", 0f))
        private set
    var keepRaw by mutableStateOf(sp.getBoolean("keepRaw", true))
        private set
    var target by mutableStateOf<DeepSky?>(null)

    fun plan(seconds: Float = this.seconds, iso: Int = this.iso, frames: Int = this.frames, focus: Float = this.focus, keepRaw: Boolean = this.keepRaw) {
        this.seconds = seconds; this.iso = iso; this.frames = frames; this.focus = focus; this.keepRaw = keepRaw
        sp.edit().putFloat("seconds", seconds).putInt("iso", iso).putInt("frames", frames).putFloat("focus", focus).putBoolean("keepRaw", keepRaw).apply()
    }

    // ---- the place
    var lat by mutableStateOf(if (sp.contains("lat")) sp.getFloat("lat", 0f).toDouble() else null)
        private set
    var lon by mutableStateOf(if (sp.contains("lon")) sp.getFloat("lon", 0f).toDouble() else null)
        private set
    /** Bortle class of the sky: 1 is a desert, 9 a city centre. */
    var bortle by mutableIntStateOf(sp.getInt("bortle", 6))
        private set

    fun place(lat: Double, lon: Double) {
        this.lat = lat; this.lon = lon
        sp.edit().putFloat("lat", lat.toFloat()).putFloat("lon", lon.toFloat()).apply()
    }

    fun darkness(b: Int) { bortle = b; sp.edit().putInt("bortle", b).apply() }

    // ---- the run
    var running by mutableStateOf(false)
    var stopping by mutableStateOf(false)
    /** A single trial frame rather than a run. */
    var testing by mutableStateOf(false)
    var taken by mutableIntStateOf(0)
    var stacked by mutableIntStateOf(0)
    var skipped by mutableIntStateOf(0)
    var stars by mutableIntStateOf(0)
    /** Middle star width in sensor pixels: the smaller, the better the focus. */
    var starWidth by mutableFloatStateOf(0f)
    /** Seconds per frame the sensor really exposed; 0 until known. */
    var realSeconds by mutableFloatStateOf(0f)
    var note by mutableStateOf("")
    var startedAt by mutableLongStateOf(0L)
    var picture by mutableStateOf<Bitmap?>(null)
    /** The brightest star, enlarged, for focusing. */
    var closeUp by mutableStateOf<Bitmap?>(null)
    /** What the last run did, for the camera report. */
    var report by mutableStateOf("no run yet")

    val integration: Float get() = stacked * (if (realSeconds > 0) realSeconds else seconds)
}

fun formatSeconds(s: Float): String = when {
    s < 0.95f -> "1/" + Math.round(1 / s) + " s"
    s < 10 && s != Math.round(s).toFloat() -> String.format(Locale.US, "%.1f s", s)
    else -> "${Math.round(s)} s"
}

fun formatSpan(seconds: Float): String {
    val s = Math.round(seconds)
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min" + if (s < 600 && s % 60 != 0) " ${s % 60} s" else ""
        else -> "${s / 3600} h ${s / 60 % 60} min"
    }
}
