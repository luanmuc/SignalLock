package com.signallock.app

import android.content.Context
import org.json.JSONObject

object Prefs {
    private const val NAME = "signallock_prefs"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun simSlot(ctx: Context): Int = sp(ctx).getInt("sim", 1).coerceIn(1, 4)
    fun setSimSlot(ctx: Context, slot: Int) = sp(ctx).edit().putInt("sim", slot).apply()

    /** "" 或 "auto" 表示自动匹配策略；否则为 peak / balanced / coverage。 */
    fun strategyKey(ctx: Context): String = sp(ctx).getString("strategy", "auto") ?: "auto"
    fun setStrategyKey(ctx: Context, key: String) = sp(ctx).edit().putString("strategy", key).apply()

    fun manualCarrierId(ctx: Context): String? = sp(ctx).getString("manual_carrier", null)
    fun setManualCarrierId(ctx: Context, id: String?) {
        val e = sp(ctx).edit()
        if (id.isNullOrBlank()) e.remove("manual_carrier") else e.putString("manual_carrier", id)
        e.apply()
    }

    fun loadMeasured(ctx: Context): MutableMap<String, Double> {
        val out = LinkedHashMap<String, Double>()
        val raw = sp(ctx).getString("measured", null) ?: return out
        runCatching {
            val o = JSONObject(raw)
            for (k in o.keys()) {
                val v = o.optDouble(k, 0.0)
                if (v > 0.0) out[k] = v
            }
        }
        return out
    }

    fun putMeasured(ctx: Context, key: String, mbps: Double) {
        if (mbps <= 0.0) return
        val m = loadMeasured(ctx)
        m[key] = mbps
        val o = JSONObject()
        for ((k, v) in m) o.put(k, v)
        sp(ctx).edit().putString("measured", o.toString()).apply()
    }

    fun clearMeasured(ctx: Context) = sp(ctx).edit().remove("measured").apply()

    fun lastLock(ctx: Context): String? = sp(ctx).getString("last_lock", null)
    fun setLastLock(ctx: Context, text: String?) {
        val e = sp(ctx).edit()
        if (text == null) e.remove("last_lock") else e.putString("last_lock", text)
        e.apply()
    }
}
