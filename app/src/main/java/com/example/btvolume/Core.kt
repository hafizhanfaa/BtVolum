package com.example.btvolume

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.os.Handler
import android.os.Looper

data class Band(val freq: Float, val gain: Float)

/** Per-device attenuation in dB (0f = off, otherwise -30f..-5f) and a 10-band equalizer. */
object Store {
    const val PREFS = "profiles"
    const val MIN_RATIO = 1.15f
    val DEFAULT_FREQS = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)

    fun flat(): List<Band> = DEFAULT_FREQS.map { Band(it, 0f) }

    fun clamp(db: Float): Float = if (db == 0f) 0f else db.coerceIn(-30f, -5f)

    fun get(ctx: Context, address: String): Float =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(address, 0f)

    fun set(ctx: Context, address: String, db: Float) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat(address, clamp(db)).apply()
    }

    fun getAttOn(ctx: Context, address: String): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(address + "_att_on", true)

    fun setAttOn(ctx: Context, address: String, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(address + "_att_on", on).apply()
    }

    /** Maximum system volume in percent (10..100). 100 means no limit. */
    fun getLimit(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_limit", 100)

    fun setLimit(ctx: Context, address: String, pct: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_limit", pct.coerceIn(10, 100)).apply()
    }

    /** Left/right balance in percent: -100 (left only) .. 0 (center) .. +100 (right only). */
    fun getBalance(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_bal", 0)

    fun setBalance(ctx: Context, address: String, pct: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_bal", pct.coerceIn(-100, 100)).apply()
    }

    /** Anti-clipping limiter on the output (after the equalizer). */
    fun getLimiter(ctx: Context, address: String): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(address + "_limiter", false)

    fun setLimiter(ctx: Context, address: String, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(address + "_limiter", on).apply()
    }

    /** Loud sound guard threshold in dB (-24..-6). 0 means off. */
    fun getGuard(ctx: Context, address: String): Float =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getFloat(address + "_guard", 0f)

    fun setGuard(ctx: Context, address: String, db: Float) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat(address + "_guard", if (db == 0f) 0f else db.coerceIn(-24f, -6f)).apply()
    }

    /** Maximum phone-call volume in percent (10..100). 100 means no limit. */
    fun getCallLimit(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_calllimit", 100)

    fun setCallLimit(ctx: Context, address: String, pct: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_calllimit", pct.coerceIn(10, 100)).apply()
    }

    /** Speed-based volume: volume follows GPS speed between a low and a high volume. */
    fun getSpeedOn(ctx: Context, address: String): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(address + "_speed_on", false)

    fun setSpeedOn(ctx: Context, address: String, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(address + "_speed_on", on).apply()
    }

    /** Extra volume at full speed, in percent of the whole volume range, added on top of the level you set. */
    fun getSpeedBoost(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_speed_boost", 30)

    fun setSpeedBoost(ctx: Context, address: String, pct: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_speed_boost", pct.coerceIn(5, 60)).apply()
    }

    /** The volume step you chose at low speed (the starting level). -1 when not known yet. */
    fun getSpeedBase(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_speed_base", -1)

    fun setSpeedBase(ctx: Context, address: String, idx: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_speed_base", idx).apply()
    }

    /** Speed in km/h at which the volume reaches its high value. */
    fun getSpeedFull(ctx: Context, address: String): Int =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(address + "_speed_full", 100)

    fun setSpeedFull(ctx: Context, address: String, kmh: Int) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(address + "_speed_full", kmh.coerceIn(40, 140)).apply()
    }

    fun getEq(ctx: Context, address: String): List<Band> {
        val raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(address + "_eq10", null)
            ?: return flat()
        val bands = raw.split(",").mapNotNull { part ->
            val kv = part.split(":")
            val f = kv.getOrNull(0)?.toFloatOrNull()
            val g = kv.getOrNull(1)?.toFloatOrNull()
            if (kv.size == 2 && f != null && g != null) Band(f.coerceIn(20f, 20000f), g.coerceIn(-12f, 12f)) else null
        }
        return if (bands.size == 10) bands else flat()
    }

    fun setEq(ctx: Context, address: String, bands: List<Band>) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(address + "_eq10", bands.joinToString(",") { "${it.freq}:${it.gain}" }).apply()
    }
}

object Bt {
    fun connected(am: AudioManager): List<AudioDeviceInfo> =
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_HEARING_AID ||
                (Build.VERSION.SDK_INT >= 31 && it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
}

/**
 * Applies negative input gain, left/right balance and a 10-band EQ on the global output mix.
 * The effect instance is kept alive and updated in place, and gain changes are ramped,
 * so saving never causes a loud gap or a sudden jump. May be blocked on some phones.
 */
object GainEngine {
    private var dp: DynamicsProcessing? = null
    private var curL = 0f
    private var curR = 0f
    private val handler = Handler(Looper.getMainLooper())
    private var ramp: Runnable? = null

    /** Extra gain in dB for (left, right). Balance > 0 moves the sound right by quieting the left channel. */
    private fun balanceDb(balance: Int): Pair<Float, Float> {
        val amp = 1f - kotlin.math.abs(balance) / 100f
        val cut = if (amp <= 0.001f) -60f else (20f * kotlin.math.log10(amp)).coerceAtLeast(-60f)
        return when {
            balance > 0 -> cut to 0f
            balance < 0 -> 0f to cut
            else -> 0f to 0f
        }
    }

    private fun setBands(p: DynamicsProcessing, eq: List<Band>) {
        eq.forEachIndexed { i, b ->
            p.setPreEqBandAllChannelsTo(i, DynamicsProcessing.EqBand(true, b.freq, b.gain))
        }
    }

    private fun rampTo(p: DynamicsProcessing, tl: Float, tr: Float) {
        ramp?.let { handler.removeCallbacks(it) }
        val sl = curL
        val sr = curR
        if (sl == tl && sr == tr) return
        val steps = 8
        var n = 0
        val r = object : Runnable {
            override fun run() {
                n++
                val l = sl + (tl - sl) * n / steps
                val rr = sr + (tr - sr) * n / steps
                try {
                    p.setInputGainbyChannel(0, l)
                    p.setInputGainbyChannel(1, rr)
                } catch (_: Throwable) {}
                curL = l
                curR = rr
                if (n < steps) handler.postDelayed(this, 20)
            }
        }
        ramp = r
        handler.post(r)
    }

    /**
     * One limiter stage serves two purposes. Guard on: threshold at the guard level with a fast attack and strong
     * ratio, so sudden loud sounds are pushed down. Guard off: gentle anti-clipping at -1 dB when requested.
     */
    private fun setLimiter(p: DynamicsProcessing, antiClip: Boolean, guard: Float) {
        val l = if (guard < 0f) {
            DynamicsProcessing.Limiter(true, true, 0, 1f, 150f, 20f, guard, 0f)
        } else {
            DynamicsProcessing.Limiter(true, antiClip, 0, 1f, 60f, 10f, -1f, 0f)
        }
        p.setLimiterAllChannelsTo(l)
    }

    fun apply(db: Float, eq: List<Band>, balance: Int, limiter: Boolean, guard: Float): Boolean {
        val (bl, br) = balanceDb(balance)
        val tl = db + bl
        val tr = db + br
        val existing = dp
        if (existing == null) {
            if (db == 0f && balance == 0 && !limiter && guard == 0f && eq.all { it.gain == 0f }) return true
            return try {
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                    2, true, 10, false, 0, false, 0, true
                ).build()
                val p = DynamicsProcessing(0, 0, cfg)
                p.setInputGainbyChannel(0, tl)
                p.setInputGainbyChannel(1, tr)
                setBands(p, eq)
                setLimiter(p, limiter, guard)
                p.enabled = true
                dp = p
                curL = tl
                curR = tr
                true
            } catch (e: Throwable) {
                false
            }
        }
        return try {
            setBands(existing, eq)
            setLimiter(existing, limiter, guard)
            rampTo(existing, tl, tr)
            true
        } catch (e: Throwable) {
            false
        }
    }

    fun release() {
        ramp?.let { handler.removeCallbacks(it) }
        ramp = null
        try { dp?.release() } catch (_: Throwable) {}
        dp = null
        curL = 0f
        curR = 0f
    }
}
