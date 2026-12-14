package com.example.btvolume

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
import android.content.pm.ServiceInfo
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper

class BtVolumeService : Service() {
    private lateinit var am: AudioManager
    private val handler = Handler(Looper.getMainLooper())
    private val refreshRunnable = Runnable { doRefresh() }
    private val releaseRunnable = Runnable { GainEngine.release() }

    private val volumeReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val type = i.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1)
            // 6 is the Bluetooth call (SCO) volume stream.
            if (type == AudioManager.STREAM_MUSIC || type == AudioManager.STREAM_VOICE_CALL || type == 6) enforceLimit()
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
            if (am.getStreamVolume(stream) > cap) am.setStreamVolume(stream, cap, 0)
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
        startForeground(ID, notification("Starting"), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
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
            val ok = GainEngine.apply(db, eq, bal, lim, guard)
            val name = dev.productName ?: dev.address
            when {
                !ok -> "$name: your phone blocked the volume effect"
                db == 0f && flat && bal == 0 && !lim && guard == 0f -> "$name: no changes"
                else -> "$name: ${"%.1f".format(db)} dB" + (if (flat) "" else ", EQ on") +
                    (if (bal == 0) "" else ", balance ${if (bal < 0) "L" else "R"} ${kotlin.math.abs(bal)}%") + (if (lim) ", limiter" else "") + (if (guard != 0f) ", guard" else "")
            }
        }
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    private fun notification(text: String): Notification =
        Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("BT Volume")
            .setContentText(text)
            .setOngoing(true)
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        handler.removeCallbacks(releaseRunnable)
        try { unregisterReceiver(volumeReceiver) } catch (_: Throwable) {}
        am.unregisterAudioDeviceCallback(deviceCallback)
        getSharedPreferences(Store.PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        GainEngine.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object { const val CH = "active"; const val ID = 1 }
}
