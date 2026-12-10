package com.example.btvolume

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

/** Starts the service after boot, after an app update, and when a Bluetooth device connects. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val wanted = action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED ||
            action == BluetoothDevice.ACTION_ACL_CONNECTED ||
            action == "android.intent.action.QUICKBOOT_POWERON" ||
            action == "com.htc.intent.action.QUICKBOOT_POWERON"
        if (!wanted) return
        // Without Bluetooth permission the service cannot start; the user opens the app once to grant it.
        if (Build.VERSION.SDK_INT >= 31 &&
            ContextCompat.checkSelfPermission(context, android.Manifest.permission.BLUETOOTH_CONNECT)
            != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, BtVolumeService::class.java))
        } catch (_: Throwable) {
            // Android may refuse a background start; the next boot or app open will start it.
        }
    }
}
