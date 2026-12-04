package com.example.btvolume

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.os.Build

/** Per-device attenuation in dB. 0f = off, otherwise -30f..-5f. */
object Store {
    const val PREFS = "profiles"
    fun clamp(db: Float): Float = if (db == 0f) 0f else db.coerceIn(-30f, -5f)
    fun get(ctx: Context, address: String): Float =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(address, 0f)
    fun set(ctx: Context, address: String, db: Float) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(address, clamp(db)).apply()
    }
}

object Bt {
    fun connected(am: AudioManager): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_HEARING_AID ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
}

/** Applies a negative input gain on the global output mix. May be blocked on some phones. */
object GainEngine {
    private var dp: DynamicsProcessing? = null

    fun apply(db: Float): Boolean {
        release()
        if (db == 0f) return true
        return try {
            val cfg = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2, false, 0, false, 0, false, 0, false
            ).build()
            val p = DynamicsProcessing(0, 0, cfg)
            p.setInputGainAllChannelsTo(db)
            p.enabled = true
            dp = p
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun release() {
        try { dp?.release() } catch (_: Throwable) {}
        dp = null
    }
}
