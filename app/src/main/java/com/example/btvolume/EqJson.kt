package com.example.btvolume

import org.json.JSONArray
import org.json.JSONObject

/** Text format for sharing an equalizer: 10 bands of frequency (Hz) and gain (dB). */
object EqJson {
    fun encode(bands: List<Band>): String {
        val arr = JSONArray()
        bands.forEach { arr.put(JSONObject().put("freq", it.freq.toDouble()).put("gain", it.gain.toDouble())) }
        return JSONObject().put("app", "btvolume").put("version", 1).put("bands", arr).toString(2)
    }

    /** Returns null if the text is not a valid 10-band equalizer. */
    fun decode(text: String): List<Band>? = try {
        val arr = JSONObject(text).getJSONArray("bands")
        if (arr.length() != 10) {
            null
        } else {
            val list = (0 until 10).map { i ->
                val o = arr.getJSONObject(i)
                Band(o.getDouble("freq").toFloat(), o.getDouble("gain").toFloat())
            }
            val valid = list.all { it.freq in 20f..20000f && it.gain in -12f..12f } &&
                list.zipWithNext().all { (a, b) -> b.freq >= a.freq * Store.MIN_RATIO }
            if (valid) list else null
        }
    } catch (_: Throwable) {
        null
    }
}
