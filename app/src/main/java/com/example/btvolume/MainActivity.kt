package com.example.btvolume

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.widget.Toast
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

private val Mist = Color(0xFFEEF1F6)
private val Ink = Color(0xFF1B2233)
private val Slate = Color(0xFF6B7490)
private val Ultra = Color(0xFF3B4BDB)
private val Sage = Color(0xFF2F9E7A)

private data class Dev(val address: String, val name: String)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { Root() }
    }

    override fun onResume() {
        super.onResume()
        Resume.tick.intValue++
    }
}

private object Resume { val tick = mutableIntStateOf(0) }

private fun isIgnoringBattery(ctx: Context) =
    ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@SuppressLint("BatteryLife")
private fun requestIgnoreBattery(ctx: Context) {
    try {
        ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}")))
    } catch (_: Throwable) {
        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}

/** Opens the maker-specific autostart screen if it exists, otherwise the app's settings page. */
private fun openAutostart(ctx: Context) {
    val screens = listOf(
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.samsung.android.lool" to "com.samsung.android.sm.battery.ui.BatteryActivity"
    )
    for ((pkg, cls) in screens) {
        try {
            ctx.startActivity(Intent().setClassName(pkg, cls).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: Throwable) {}
    }
    ctx.startActivity(
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}

private fun neededPermissions(): Array<String> = buildList {
    if (Build.VERSION.SDK_INT >= 31) add(Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
}.toTypedArray()

private fun hasPermissions(ctx: Context) = neededPermissions().all {
    ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
}

private fun startService(ctx: Context) =
    ContextCompat.startForegroundService(ctx, Intent(ctx, BtVolumeService::class.java))

@Composable
private fun Root() {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(hasPermissions(ctx)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions(ctx)
    }
    LaunchedEffect(granted) { if (granted) startService(ctx) }

    MaterialTheme(
        colorScheme = lightColorScheme(primary = Ultra, background = Mist, surface = Color.White, onSurface = Ink)
    ) {
        Surface(color = Mist, modifier = Modifier.fillMaxSize()) {
            if (!granted) Onboarding { launcher.launch(neededPermissions()) } else DeviceList()
        }
    }
}

@Composable
private fun Onboarding(onAllow: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(28.dp), verticalArrangement = Arrangement.Center) {
        Text("Quieter than the lowest step", fontSize = 34.sp, fontWeight = FontWeight.Light, color = Ink, lineHeight = 40.sp)
        Spacer(Modifier.height(12.dp))
        Text("Allow Bluetooth access to see your devices and set a volume for each one.", color = Slate)
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAllow) { Text("Allow access") }
    }
}

@SuppressLint("MissingPermission")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeviceList() {
    val ctx = LocalContext.current
    val am = remember { ctx.getSystemService(AudioManager::class.java) }
    var connected by remember { mutableStateOf(Bt.connected(am).map { it.address }.toSet()) }
    DisposableEffect(Unit) {
        val cb = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(a: Array<out AudioDeviceInfo>) { connected = Bt.connected(am).map { it.address }.toSet() }
            override fun onAudioDevicesRemoved(r: Array<out AudioDeviceInfo>) { connected = Bt.connected(am).map { it.address }.toSet() }
        }
        am.registerAudioDeviceCallback(cb, null)
        onDispose { am.unregisterAudioDeviceCallback(cb) }
    }

    val bonded = remember {
        ctx.getSystemService(BluetoothManager::class.java).adapter?.bondedDevices
            ?.map { Dev(it.address, it.name ?: it.address) }.orEmpty()
    }
    val devices = bonded.sortedByDescending { it.address in connected }
    val values = remember { mutableStateMapOf<String, Float>().apply { bonded.forEach { put(it.address, Store.get(ctx, it.address)) } } }
    val attOn = remember { mutableStateMapOf<String, Boolean>().apply { bonded.forEach { put(it.address, Store.getAttOn(ctx, it.address)) } } }
    var selected by remember { mutableStateOf<Dev?>(null) }
    val tick = Resume.tick.intValue
    val ignoring = remember(tick) { isIgnoringBattery(ctx) }

    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(24.dp)) {
        item {
            Text("Bluetooth volume", fontSize = 34.sp, fontWeight = FontWeight.Light, color = Ink)
            Spacer(Modifier.height(4.dp))
            Text("Set an extra reduction for each device.", color = Slate)
            Spacer(Modifier.height(20.dp))
        }
        if (!ignoring) item {
            Surface(shape = RoundedCornerShape(24.dp), color = Color.White, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp)) {
                    Text("Keep running in the background", fontWeight = FontWeight.Medium, color = Ink)
                    Spacer(Modifier.height(4.dp))
                    Text("Without this, your phone may stop the app and your volume settings stop working.", color = Slate, fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    Button(onClick = { requestIgnoreBattery(ctx) }) { Text("Allow") }
                }
            }
            Spacer(Modifier.height(20.dp))
        }
        if (devices.isEmpty()) item { Text("No paired Bluetooth devices. Pair one in Android settings, then reopen the app.", color = Slate) }
        items(devices, key = { it.address }) { d ->
            val db = if (attOn[d.address] == false) 0f else (values[d.address] ?: 0f)
            Row(
                Modifier.fillMaxWidth().clickable { selected = d }.padding(vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(d.name, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = Ink)
                    val on = d.address in connected
                    Text(if (on) "Connected" else "Not connected", color = if (on) Sage else Slate, fontSize = 14.sp)
                }
                Text(if (db == 0f) "Off" else "${"%.1f".format(db)} dB", fontSize = 28.sp, fontWeight = FontWeight.Light, color = if (db == 0f) Slate else Ultra)
            }
            HorizontalDivider(color = Slate.copy(alpha = 0.2f))
        }
        item {
            Spacer(Modifier.height(16.dp))
            TextButton(onClick = { openAutostart(ctx) }) { Text("Autostart settings") }
            Text("Some phones (Xiaomi, Oppo, Vivo, Huawei, Samsung) need autostart allowed, or the app is stopped after a restart.", color = Slate, fontSize = 12.sp)
        }
    }

    selected?.let { d ->
        ModalBottomSheet(onDismissRequest = { selected = null }, containerColor = Color.White) {
            var db by remember(d.address) { mutableStateOf((values[d.address] ?: 0f).let { if (it == 0f) -15f else it }) }
            var on by remember(d.address) { mutableStateOf(attOn[d.address] ?: true) }
            var limit by remember(d.address) { mutableStateOf(Store.getLimit(ctx, d.address).toFloat()) }
            var balance by remember(d.address) { mutableStateOf(Store.getBalance(ctx, d.address).toFloat()) }
            var callLimit by remember(d.address) { mutableStateOf(Store.getCallLimit(ctx, d.address).toFloat()) }
            var limiter by remember(d.address) { mutableStateOf(Store.getLimiter(ctx, d.address)) }
            val g0 = remember(d.address) { Store.getGuard(ctx, d.address) }
            var guardOn by remember(d.address) { mutableStateOf(g0 != 0f) }
            var guardLevel by remember(d.address) { mutableStateOf(if (g0 != 0f) g0 else -12f) }
            var speedOn by remember(d.address) { mutableStateOf(Store.getSpeedOn(ctx, d.address)) }
            var speedBoost by remember(d.address) { mutableStateOf(Store.getSpeedBoost(ctx, d.address).toFloat()) }
            var speedFull by remember(d.address) { mutableStateOf(Store.getSpeedFull(ctx, d.address).toFloat()) }
            val locPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
                if (res[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
                    speedOn = true
                    startService(ctx)
                } else {
                    Toast.makeText(ctx, "Location permission is needed for speed-based volume", Toast.LENGTH_LONG).show()
                }
            }
            var dirtyDb by remember(d.address) { mutableStateOf(false) }
            var showEq by remember(d.address) { mutableStateOf(false) }
            val eqFlat = remember(d.address, showEq) { Store.getEq(ctx, d.address).all { it.gain == 0f } }
            val haptic = LocalHapticFeedback.current
            val showDb = dirtyDb || (values[d.address] ?: 0f) != 0f

            // Changes apply instantly: write whatever differs from what is stored.
            val commit = {
                if (on != Store.getAttOn(ctx, d.address)) { Store.setAttOn(ctx, d.address, on); attOn[d.address] = on }
                if (dirtyDb && db != Store.get(ctx, d.address)) { Store.set(ctx, d.address, db); values[d.address] = db }
                val lim = limit.toInt()
                if (lim != Store.getLimit(ctx, d.address)) Store.setLimit(ctx, d.address, lim)
                val cl = callLimit.roundToInt()
                if (cl != Store.getCallLimit(ctx, d.address)) Store.setCallLimit(ctx, d.address, cl)
                val bal = balance.roundToInt()
                if (bal != Store.getBalance(ctx, d.address)) Store.setBalance(ctx, d.address, bal)
                if (limiter != Store.getLimiter(ctx, d.address)) Store.setLimiter(ctx, d.address, limiter)
                val g = if (guardOn) guardLevel else 0f
                if (g != Store.getGuard(ctx, d.address)) Store.setGuard(ctx, d.address, g)
                if (speedOn != Store.getSpeedOn(ctx, d.address)) Store.setSpeedOn(ctx, d.address, speedOn)
                val sBoost = speedBoost.roundToInt()
                if (sBoost != Store.getSpeedBoost(ctx, d.address)) Store.setSpeedBoost(ctx, d.address, sBoost)
                val sFull = speedFull.roundToInt()
                if (sFull != Store.getSpeedFull(ctx, d.address)) Store.setSpeedFull(ctx, d.address, sFull)
            }
            LaunchedEffect(db, on, limit, callLimit, balance, limiter, guardOn, guardLevel, speedOn, speedBoost, speedFull) { delay(250); commit() }
            DisposableEffect(d.address) { onDispose { commit() } }

            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                    .padding(horizontal = 28.dp).padding(bottom = 32.dp)
            ) {
                Text(d.name, fontSize = 18.sp, fontWeight = FontWeight.Medium, color = Ink)
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Reduce volume", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Off keeps Bluetooth at normal volume", color = Slate, fontSize = 13.sp)
                    }
                    Switch(checked = on, onCheckedChange = { on = it })
                }
                Text(if (showDb) "${"%.1f".format(db)} dB" else "Off", fontSize = 56.sp, fontWeight = FontWeight.Light, color = if (on && showDb) Ultra else Slate)
                Slider(
                    value = db,
                    onValueChange = { if (it != db) { db = it; dirtyDb = true; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                    valueRange = -30f..-5f,
                    steps = 49,
                    enabled = on
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("-30 dB, quietest", color = Slate, fontSize = 13.sp)
                    Text("-5 dB", color = Slate, fontSize = 13.sp)
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("Volume limit", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Volume above this is lowered right away", color = Slate, fontSize = 13.sp)
                    }
                    Text(if (limit >= 100f) "Off" else "${limit.toInt()}%", fontSize = 22.sp, fontWeight = FontWeight.Light, color = if (limit >= 100f) Slate else Ultra)
                }
                Slider(
                    value = limit,
                    onValueChange = { if (it != limit) { limit = it; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                    valueRange = 10f..100f,
                    steps = 17
                )
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("Call volume limit", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Lowers call volume when it goes above this", color = Slate, fontSize = 13.sp)
                    }
                    Text(
                        if (callLimit >= 100f) "Off" else "${callLimit.roundToInt()}%",
                        fontSize = 22.sp, fontWeight = FontWeight.Light,
                        color = if (callLimit >= 100f) Slate else Ultra
                    )
                }
                Slider(
                    value = callLimit,
                    onValueChange = { if (it != callLimit) { callLimit = it; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                    valueRange = 10f..100f,
                    steps = 17
                )
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("Balance", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Left and right volume", color = Slate, fontSize = 13.sp)
                    }
                    Text(
                        when {
                            balance.roundToInt() == 0 -> "Center"
                            balance < 0f -> "L ${(-balance).roundToInt()}%"
                            else -> "R ${balance.roundToInt()}%"
                        },
                        fontSize = 22.sp, fontWeight = FontWeight.Light,
                        color = if (balance.roundToInt() == 0) Slate else Ultra
                    )
                }
                Slider(
                    value = balance,
                    onValueChange = { if (it != balance) { balance = it; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                    valueRange = -100f..100f,
                    steps = 39
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Left", color = Slate, fontSize = 13.sp)
                    Text("Right", color = Slate, fontSize = 13.sp)
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Anti-clipping limiter", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Stops distortion when the equalizer boosts loud music", color = Slate, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = limiter, onCheckedChange = { limiter = it })
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Loud sound guard", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Quickly lowers sudden loud sounds from the phone, such as horns or alerts", color = Slate, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = guardOn, onCheckedChange = { guardOn = it })
                }
                if (guardOn) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Level", color = Slate, fontSize = 13.sp)
                        Text("${guardLevel.roundToInt()} dB", color = Ultra, fontSize = 13.sp)
                    }
                    Slider(
                        value = guardLevel,
                        onValueChange = {
                            val v = it.roundToInt().toFloat()
                            if (v != guardLevel) { guardLevel = v; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) }
                        },
                        valueRange = -24f..-6f,
                        steps = 5
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Stronger", color = Slate, fontSize = 13.sp)
                        Text("Lighter", color = Slate, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Speed-based volume", color = Ink, fontWeight = FontWeight.Medium)
                        Text("Raises the volume above the level you set as your GPS speed goes up, and brings it back when you slow down.", color = Slate, fontSize = 13.sp)
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = speedOn, onCheckedChange = { want ->
                        if (!want) {
                            speedOn = false
                        } else if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                            speedOn = true
                        } else {
                            locPerm.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        }
                    })
                }
                if (speedOn) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Extra volume at full speed", color = Slate, fontSize = 13.sp)
                        Text("+${speedBoost.roundToInt()}%", color = Ultra, fontSize = 13.sp)
                    }
                    Slider(
                        value = speedBoost,
                        onValueChange = { val v = it.roundToInt().toFloat(); if (v != speedBoost) { speedBoost = v; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                        valueRange = 5f..60f,
                        steps = 10
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("Full speed reached at", color = Slate, fontSize = 13.sp)
                        Text("${speedFull.roundToInt()} km/h", color = Ultra, fontSize = 13.sp)
                    }
                    Slider(
                        value = speedFull,
                        onValueChange = { val v = it.roundToInt().toFloat(); if (v != speedFull) { speedFull = v; haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove) } },
                        valueRange = 40f..140f,
                        steps = 19
                    )
                    Text("To work with the screen off or after a restart, set Location to Allow all the time.", color = Slate, fontSize = 12.sp)
                    TextButton(onClick = {
                        ctx.startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }) { Text("Open app settings") }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedButton(onClick = { showEq = true }) { Text(if (eqFlat) "Equalizer" else "Equalizer: on") }
                Spacer(Modifier.height(8.dp))
                Text("Changes apply instantly.", color = Slate, fontSize = 12.sp)
                Spacer(Modifier.height(20.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Button(onClick = { selected = null }) { Text("Done") }
                    TextButton(onClick = {
                        Store.setEq(ctx, d.address, Store.flat())
                        Store.set(ctx, d.address, 0f)
                        Store.setAttOn(ctx, d.address, true)
                        Store.setLimit(ctx, d.address, 100)
                        Store.setCallLimit(ctx, d.address, 100)
                        Store.setBalance(ctx, d.address, 0)
                        Store.setLimiter(ctx, d.address, false)
                        Store.setGuard(ctx, d.address, 0f)
                        Store.setSpeedOn(ctx, d.address, false)
                        dirtyDb = false; on = true; limit = 100f; callLimit = 100f; balance = 0f; limiter = false; guardOn = false; guardLevel = -12f; speedOn = false; speedBoost = 30f; speedFull = 100f
                        values[d.address] = 0f
                        attOn[d.address] = true
                        selected = null
                    }) { Text("Reset all") }
                }
            }
            if (showEq) EqEditor(d.name, d.address) { showEq = false }
        }
    }
}
