package com.example.btvolume

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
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
        getSharedPreferences(Store.PREFS, MODE_PRIVATE).registerOnSharedPreferenceChangeListener(prefsListener)
        refresh()
    }

    /** Several preference writes arrive together on Save; wait briefly and apply once. */
    private fun refresh() {
        handler.removeCallbacks(refreshRunnable)
        handler.postDelayed(refreshRunnable, 150)
    }

    private fun doRefresh() {
        val dev = Bt.connected(am).firstOrNull()
        val text = if (dev == null) {
            GainEngine.release()
            "No Bluetooth audio connected"
        } else {
            val db = Store.get(this, dev.address)
            val eq = Store.getEq(this, dev.address)
            val flat = eq.all { it.gain == 0f }
            val ok = GainEngine.apply(db, eq)
            val name = dev.productName ?: dev.address
            when {
                !ok -> "$name: your phone blocked the volume effect"
                db == 0f && flat -> "$name: no changes"
                else -> "$name: ${"%.1f".format(db)} dB" + if (flat) "" else ", EQ on"
            }
        }
        getSystemService(NotificationManager::class.java).notify(ID, notification(text))
    }

    private fun notification(text: String): Notification =
        Notification.Builder(this, CH)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("BT Volume")
            .setContentText(text)
            .setOngoing(true)
            .build()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = START_STICKY

    override fun onDestroy() {
        handler.removeCallbacks(refreshRunnable)
        am.unregisterAudioDeviceCallback(deviceCallback)
        getSharedPreferences(Store.PREFS, MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(prefsListener)
        GainEngine.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object { const val CH = "active"; const val ID = 1 }
}
