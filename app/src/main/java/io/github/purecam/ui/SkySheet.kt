package io.github.purecam.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.github.purecam.astro.Chance
import io.github.purecam.astro.DeepSky
import io.github.purecam.astro.Guide
import io.github.purecam.astro.Night
import io.github.purecam.astro.Optics
import io.github.purecam.astro.Outlook
import io.github.purecam.astro.Sky
import io.github.purecam.astro.formatSeconds
import io.github.purecam.camera.CameraEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val SKIES = listOf(
    "Desert or open sea", "Remote countryside", "Countryside", "Edge of a village", "Outer suburbs", "Suburbs", "Bright suburbs", "City", "City centre",
)

private class Tonight(val time: Long, val night: Night, val list: List<Outlook>, val moon: String, val dark: String)

/** What is in the sky tonight, and what this phone can record of it. Everything is worked out on the phone. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SkySheet(engine: CameraEngine, onDismiss: () -> Unit) {
    val a = engine.astro
    val ctx = LocalContext.current
    var onlyNow by remember { mutableStateOf(false) }
    val lat = a.lat
    val lon = a.lon
    val bortle = a.bortle
    val sky by produceState<Tonight?>(null, lat, lon, bortle) {
        if (lat == null || lon == null) { value = null; return@produceState }
        while (true) {
            value = withContext(Dispatchers.Default) { lookUp(ctx, lat, lon, bortle, System.currentTimeMillis()) }
            delay(30_000)
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.statusBarsPadding(),
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Surface1,
    ) {
        LazyColumn(
            Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item { Text("Tonight's sky", Modifier.padding(start = 8.dp), color = Color.White, style = HeadlineStyle) }
            item { PlaceCard(engine) }
            val s = sky
            if (lat != null && s != null) {
                item {
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Surface2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(s.dark, color = Color.White, style = TitleStyle)
                        Text(s.moon, color = Dim, style = CaptionStyle)
                        Text("Sky: ${SKIES[bortle - 1]} (Bortle $bortle)", Modifier.padding(top = 8.dp), color = Color.White, style = LabelStyle)
                        PureSlider(bortle.toFloat(), { v -> v.roundToInt().let { if (it != a.bortle) a.darkness(it) } }, 1f..9f, 7)
                    }
                }
                item {
                    Row {
                        Chip("All night", active = !onlyNow) { onlyNow = false }
                        Chip("Up now", active = onlyNow) { onlyNow = true }
                        if (a.target != null) Chip("No target") { a.target = null; onDismiss() }
                    }
                }
                val list = if (onlyNow) s.list.filter { it.chanceNow != Chance.NO }.sortedBy { it.chanceNow } else s.list
                if (list.isEmpty()) item {
                    Text(if (onlyNow) "Nothing this phone can record is up right now. It has to be dark." else "Nothing within reach of this phone tonight.", Modifier.padding(16.dp), color = Dim, style = LabelStyle)
                }
                items(list, key = { it.target.id }) { o ->
                    TargetRow(o, onlyNow, chosen = a.target?.id == o.target.id) { choose(engine, o); onDismiss() }
                }
            }
            item {
                Text(
                    "Object data: OpenNGC by Mattia Verga (CC BY-SA 4.0). Chances are estimates for 20 minutes of light with this lens. Clouds and haze are not included.",
                    Modifier.padding(horizontal = 8.dp, vertical = 16.dp), color = Dim, style = TinyStyle,
                )
            }
        }
    }
}

private fun choose(engine: CameraEngine, o: Outlook) {
    val a = engine.astro
    a.target = o.target
    val longest = Optics().longest(o.target.place.dec)
    val seconds = listOf(5f, 6f, 8f, 10f, 13f, 15f).last { it <= longest.coerceAtLeast(5.0) + 0.5 }
    val frames = when (o.best) { Chance.EASY -> 100; Chance.GOOD -> 200; else -> 300 }
    a.plan(seconds = seconds, frames = frames)
    engine.toast("${o.target.title}: set to $frames frames of ${formatSeconds(seconds)}")
}

private var catalogue: List<DeepSky>? = null

private fun lookUp(ctx: Context, lat: Double, lon: Double, bortle: Int, now: Long): Tonight {
    val all = catalogue ?: DeepSky.parse(ctx.assets.open("deepsky.csv").bufferedReader().use { it.readText() }).also { catalogue = it }
    val night = Night(lat, lon, now)
    val clock = SimpleDateFormat("HH:mm", Locale.getDefault())
    val start = night.start
    val dark = when {
        start == null -> "It doesn't get dark at this time of year"
        night.isDark(now) -> "Dark now, until ${clock.format(Date(night.end!!))}"
        else -> "Dark from ${clock.format(Date(start))} to ${clock.format(Date(night.end!!))}"
    } + if (start != null && night.twilight) " (twilight)" else ""
    val lit = (Sky.moonlight(now) * 100).roundToInt()
    fun up(t: Long) = Sky.spot(Sky.moon(t), lat, lon, t).alt > 0
    val moonUp = night.times.filter(::up)
    val moon = when {
        night.times.isEmpty() -> "Moon $lit% lit"
        moonUp.isEmpty() -> "Moon $lit% lit, not up while it is dark"
        moonUp.size == night.times.size -> "Moon $lit% lit, up all night"
        up(night.times.first()) -> "Moon $lit% lit, sets at ${clock.format(Date(moonUp.last()))}"
        else -> "Moon $lit% lit, rises at ${clock.format(Date(moonUp.first()))}"
    } + ". New moon ${SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(Sky.nextNewMoon(now)))}"
    return Tonight(now, night, Guide(all, Optics()).tonight(lat, lon, now, bortle, night), moon, dark)
}

@Composable
private fun TargetRow(o: Outlook, now: Boolean, chosen: Boolean, onPick: () -> Unit) {
    val accent = LocalAccent.current
    val t = o.target
    val chance = if (now) o.chanceNow else o.best
    val colour = when (chance) { Chance.EASY -> Color(0xFF7ED682); Chance.GOOD -> accent.main; else -> Color(0xFFE8B53B) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(if (chosen) Surface3 else Surface2)
            .clickable(role = Role.Button, onClick = onPick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(t.title, color = Color.White, style = TitleStyle)
            Text(listOfNotNull(t.id.takeIf { it != t.title }, t.kind.label, t.constellation).joinToString(" · "), color = Dim, style = CaptionStyle)
            val spot = if (now) o.now else o.bestSpot
            if (spot != null) Text(
                (if (now) "Now" else "Best at " + SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(o.bestTime!!))) +
                    ", ${spot.alt.roundToInt()}° high in the ${Sky.wind(spot.az)}",
                color = Dim, style = CaptionStyle,
            )
        }
        Text(chance.label, Modifier.clip(CircleShape).background(colour).padding(horizontal = 12.dp, vertical = 5.dp), color = Ink, style = CaptionStyle)
    }
}

@Composable
private fun PlaceCard(engine: CameraEngine) {
    val a = engine.astro
    val ctx = LocalContext.current
    var edit by remember { mutableStateOf(a.lat == null) }
    var busy by remember { mutableStateOf(false) }
    fun find() {
        busy = true
        locate(ctx) { l ->
            busy = false
            if (l == null) engine.toast("No location found. Type in your coordinates instead.") else { a.place(l.latitude, l.longitude); edit = false }
        }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) find() else engine.toast("Without location, type in your coordinates")
    }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Surface2).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val lat = a.lat
        val lon = a.lon
        if (lat != null && lon != null && !edit) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(String.format(Locale.US, "%.2f°, %.2f°", lat, lon), Modifier.weight(1f), color = Color.White, style = LabelStyle)
                Chip("Change") { edit = true }
            }
            return@Column
        }
        Text("Where are you?", color = Color.White, style = TitleStyle)
        Text("What is up depends on your place on Earth. A rough position is enough, and it stays on this phone.", color = Dim, style = CaptionStyle)
        Chip(if (busy) "Searching" else "Use my location", icon = Icons.Rounded.MyLocation, active = true, enabled = !busy) {
            if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED) find()
            else ask.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        var north by remember { mutableStateOf(lat?.let { String.format(Locale.US, "%.2f", it) } ?: "") }
        var east by remember { mutableStateOf(lon?.let { String.format(Locale.US, "%.2f", it) } ?: "") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Coordinate("Latitude", north, Modifier.weight(1f)) { north = it }
            Coordinate("Longitude", east, Modifier.weight(1f)) { east = it }
        }
        val n = north.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
        val e = east.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
        Chip("Use these", enabled = n != null && e != null) { a.place(n!!, e!!); edit = false }
    }
}

@Composable
private fun Coordinate(label: String, value: String, modifier: Modifier, onChange: (String) -> Unit) = OutlinedTextField(
    value, onChange, modifier, label = { Text(label, style = CaptionStyle) }, singleLine = true, textStyle = LabelStyle.copy(color = Color.White),
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Text),
)

/** The last known position if there is one, otherwise a fresh rough one. */
@SuppressLint("MissingPermission")
private fun locate(ctx: Context, done: (Location?) -> Unit) {
    val lm = ctx.getSystemService(LocationManager::class.java)
    val names = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
    val known = names.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
    if (known != null) { done(known); return }
    val name = names.firstOrNull { it == LocationManager.NETWORK_PROVIDER } ?: names.firstOrNull { it != LocationManager.PASSIVE_PROVIDER }
    if (name == null) { done(null); return }
    val main = android.os.Handler(Looper.getMainLooper())
    var over = false
    val listener = object : LocationListener {
        override fun onLocationChanged(l: Location) { if (!over) { over = true; lm.removeUpdates(this); done(l) } }
        @Deprecated("Needed on Android 10") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
        override fun onProviderEnabled(p: String) {}
        override fun onProviderDisabled(p: String) {}
    }
    runCatching { lm.requestLocationUpdates(name, 0L, 0f, listener, Looper.getMainLooper()) }.onFailure { over = true; done(null); return }
    main.postDelayed({ if (!over) { over = true; lm.removeUpdates(listener); done(null) } }, 20_000)
}
