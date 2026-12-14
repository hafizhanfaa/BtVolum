package com.example.btvolume

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock

class BtVolumeService : Service() {
    private lateinit var am: AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { doRefresh() }
    private val releaseRunnable = Runnable { GainEngine.release() }

    private var expected = -1
    private var expectedUntil = 0L
    private var baseIdx = -1
    private var lastAutoAt = 0L
    private var speedKmh = 0f
    private var listening = false
    private var lastText = "Starting"

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val type = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            if (type == AudioManager.STREAM_MUSIC) {
                val newV = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1)
                val now = SystemClock.uptimeMillis()
                if (newV == expected && now < expectedUntil) expected = -1
                else rebase(newV) // the user changed the volume: that becomes the new starting level
            }
            // 6 is the Bluetooth call (SCO) volume stream.
            if (type == AudioManager.STREAM_MUSIC || type == AudioManager.STREAM_VOICE_CALL || type == 6) enforceLimit()
        }
    }

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (location.hasSpeed()) onSpeed(location.speed * 3.6f)
        }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private fun hasLocation() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Listen to GPS only while a device with speed-based volume is connected. */
    private fun updateLocationListening(wanted: Boolean) {
        val lm = getSystemService(LocationManager::class.java)
        if (wanted && hasLocation() && !listening) {
            try {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 2000L, 0f, locationListener, Looper.getMainLooper())
                listening = true
            } catch (_: Throwable) {}
        } else if ((!wanted || !hasLocation()) && listening) {
            try { lm.removeUpdates(locationListener) } catch (_: Throwable) {}
            listening = false
            speedKmh = 0f
        }
    }

    private fun onSpeed(kmh: Float) {
        speedKmh = if (speedKmh == 0f) kmh else speedKmh * 0.7f + kmh * 0.3f
        applySpeedVolume()
    }

    /** Extra volume steps for the current speed: 0 below 10 km/h, full boost at the chosen full speed. */
    private fun boostSteps(address: String, max: Int): Int {
        val boostPct = Store.getSpeedBoost(this, address)
        val full = Store.getSpeedFull(this, address)
        val t = ((speedKmh - 10f) / (full - 10f)).coerceIn(0f, 1f)
        return (max * boostPct / 100f * t).roundToInt()
    }

    /** The user set a new volume by hand: treat it as the starting level for the current speed. */
    private fun rebase(newV: Int) {
        val dev = Bt.connected(am).firstOrNull() ?: return
        if (!Store.getSpeedOn(this, dev.address)) return
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        baseIdx = (newV - boostSteps(dev.address, max)).coerceIn(1, max)
        Store.setSpeedBase(this, dev.address, baseIdx)
    }

    /** Speed-based volume was turned off: go back to the starting level the user had chosen. */
    private fun restoreBase(address: String) {
        val target = if (baseIdx >= 0) baseIdx else Store.getSpeedBase(this, address)
        baseIdx = -1
        Store.setSpeedBase(this, address, -1)
        if (target >= 1 && am.getStreamVolume(AudioManager.STREAM_MUSIC) != target) {
            expected = target
            expectedUntil = SystemClock.uptimeMillis() + 500
            try { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) } catch (_: Throwable) {}
        }
    }

    /** Moves the phone volume one step toward (starting level + speed boost), at most once every 3 seconds. */
    private fun applySpeedVolume() {
        val dev = Bt.connected(am).firstOrNull() ?: return
        if (!Store.getSpeedOn(this, dev.address)) return
        val now = SystemClock.uptimeMillis()
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        val boost = boostSteps(dev.address, max)
        if (baseIdx < 0) {
            baseIdx = Store.getSpeedBase(this, dev.address)
            if (baseIdx < 0) {
                baseIdx = (cur - boost).coerceIn(1, max)
                Store.setSpeedBase(this, dev.address, baseIdx)
            }
        }
        if (now - lastAutoAt < 3000) return
        var target = (baseIdx + boost).coerceIn(1, max)
        val limitPct = Store.getLimit(this, dev.address)
        if (limitPct < 100) target = minOf(target, maxOf(1, (max * limitPct / 100f).roundToInt()))
        if (target == cur) return
        val next = if (target > cur) cur + 1 else cur - 1
        expected = next
        expectedUntil = now + 500
        lastAutoAt = now
        try { am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0) } catch (_: Throwable) {}
    }

    /** Foreground service type includes location only when location permission is granted. */
    private fun promote(text: String) {
        val base = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        try {
            val type = if (hasLocation()) base or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else base
            startForeground(ID, notification(text), type)
        } catch (_: Throwable) {
            startForeground(ID, notification(text), base)
        }
    }

    /** If the system volume is above this device's limit, bring it straight back down. */
    private fun enforceLimit() {
        val dev = Bt.connected(am).firstOrNull() ?: return
        clampStream(AudioManager.STREAM_MUSIC, Store.getLimit(this, dev.address))
        clampStream(AudioManager.STREAM_VOICE_CALL, Store.getCallLimit(this, dev.address))
    }

    private fun clampStream(stream: Int, pct: Int) {
        if (pct >= 100) return
        try {
            val max = am.getStreamMaxVolume(stream)
            val cap = maxOf(1, (max * pct / 100f).roundToInt())
            if (am.getStreamVolume(stream) > cap) {
                if (stream == AudioManager.STREAM_MUSIC) {
                    expected = cap
                    expectedUntil = SystemClock.uptimeMillis() + 500
                }
                am.setStreamVolume(stream, cap, 0)
            }
        } catch (_: Throwable) {
            // Some phones refuse to change the call volume at certain moments; try again on the next change.
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) = refresh()
        override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) = refresh()
    }
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> refresh() }

    override fun onCreate() {
        super.onCreate()
        am = getSystemService(AudioManager::class.java)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "Active device", NotificationManager.IMPORTANCE_LOW))
        promote("Starting")
        am.registerAudioDeviceCallback(deviceCallback, null)
        ContextCompat.registerReceiver(
            this, volumeReceiver, IntentFilter("android.media.VOLUME_CHANGED_ACTION"), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        getSharedPreferences(Store.PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        refresh()
    }

    /** Several preference writes arrive together on Save; wait briefly and apply once. */
    private fun refresh() {
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, 150)
    }

    private fun doRefresh() {
        enforceLimit()
        val dev = Bt.connected(am).firstOrNull()
        updateLocationListening(dev != null && Store.getSpeedOn(this, dev.address))
        if (dev != null && !Store.getSpeedOn(this, dev.address) &&
            (baseIdx >= 0 || Store.getSpeedBase(this, dev.address) >= 0)
        ) restoreBase(dev.address)
        val text = if (dev == null) {
            // Wait a moment before letting go: switching between music and call mode briefly shows no device.
            handler.removeCallbacks(releaseRunnable)
            handler.postDelayed(releaseRunnable, 2000)
            "No Bluetooth audio connected"
        } else {
            handler.removeCallbacks(releaseRunnable)
            val on = Store.getAttOn(this, dev.address)
            val db = if (on) Store.get(this, dev.address) else 0f
            val eq = Store.getEq(this, dev.address)
            val flat = eq.all { it.gain == 0f }
            val bal = Store.getBalance(this, dev.address)
            val lim = Store.getLimiter(this, dev.address)
            val guard = Store.getGuard(this, dev.address)
            val speedOn = Store.getSpeedOn(this, dev.address)
            val ok = GainEngine.apply(db, eq, bal, lim, guard)
            val name = dev.productName ?: dev.address
            when {
                !ok -> "$name: your phone blocked the volume effect"
                db == 0f && flat && bal == 0 && !lim && guard == 0f && !speedOn -> "$name: no changes"
                else -> "$name: ${"%.1f".format(db)} dB" + (if (flat) "" else ", EQ on") +
                    (if (bal == 0) "" else ", balance ${if (bal < 0) "L" else "R"} ${kotlin.math.abs(bal)}%") + (if (lim) ", limiter" else "") + (if (guard != 0f) ", guard" else "") + (if (speedOn) ", speed volume" else "")
            }
        }
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    private fun notification(text: String): Notification {
        lastText = text
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("BT Volume")
            .setContentText(text)
            .setOngoing(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promote(lastText) // lets the service pick up the location type after permission is granted
        refresh()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        handler.removeCallbacks(releaseRunnable)
        try { unregisterReceiver(volumeReceiver) } catch (_: Throwable) {}
        try { getSystemService(LocationManager::class.java).removeUpdates(locationListener) } catch (_: Throwable) {}
        am.unregisterAudioDeviceCallback(deviceCallback)
        getSharedPreferences(Store.PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        GainEngine.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object { const val CH = "active"; const val ID = 1 }
}
