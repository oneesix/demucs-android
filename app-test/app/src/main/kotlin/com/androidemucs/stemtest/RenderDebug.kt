package com.androidemucs.stemtest

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log

/**
 * Timing report for one render: how long each phase took, when the separation
 * reached 25/50/75 %, when the progress bar showed 50 %, plus battery
 * temperature, thermal state and free RAM (signs of throttling or memory
 * pressure). Shown under the player when the render finishes and written to
 * Logcat with the tag "StemDebug".
 */
class RenderDebug(private val ctx: Context) {
    private val t0 = SystemClock.elapsedRealtime()
    private var last = t0
    private val phases = ArrayList<Pair<String, Long>>()
    private val sepAt = LongArray(3) // ms from separation start to 25, 50, 75 %
    @Volatile private var sepStart = 0L
    @Volatile private var bar50 = 0L // ms from tap to 50 % on the bar
    private val tempStart = batteryTemp()
    private val thermalStart = thermal()
    private val freeRamStart = freeRamGb()

    /** Ends the current phase. */
    @Synchronized fun mark(name: String) {
        val now = SystemClock.elapsedRealtime()
        phases.add(name to now - last)
        last = now
    }

    fun separationStarted() {
        sepStart = SystemClock.elapsedRealtime()
    }

    /** f: separation progress 0-1; bar: overall progress bar 0-1. */
    fun onProgress(f: Float, bar: Float) {
        val now = SystemClock.elapsedRealtime()
        val marks = floatArrayOf(0.25f, 0.5f, 0.75f)
        for (i in marks.indices) {
            if (sepAt[i] == 0L && f >= marks[i] && sepStart > 0) sepAt[i] = now - sepStart
        }
        if (bar50 == 0L && bar >= 0.5f) bar50 = now - t0
    }

    /** The report; [header] holds the settings, [audioSec] the song length. */
    @Synchronized fun report(header: String, audioSec: Double, sepPhase: String): String {
        val total = SystemClock.elapsedRealtime() - t0
        val sb = StringBuilder("DEBUG RENDER\n").append(header).append('\n')
        for ((n, ms) in phases) {
            sb.append("%-16s %6.1f dtk".format(n, ms / 1000.0))
            if (n == sepPhase && audioSec > 0) sb.append("  (RTF %.2f)".format(ms / 1000.0 / audioSec))
            sb.append('\n')
            if (n == sepPhase) {
                sb.append("  stem 25%%: %s · 50%%: %s · 75%%: %s\n".format(s(sepAt[0]), s(sepAt[1]), s(sepAt[2])))
            }
        }
        sb.append("Bar 50%% tercapai: %s\n".format(s(bar50)))
        sb.append("Total            %6.1f dtk\n".format(total / 1000.0))
        sb.append("Suhu baterai %s → %s · thermal %s → %s\n".format(
            tempStart, batteryTemp(), thermalStart, thermal()))
        sb.append("RAM bebas awal %s → akhir %s".format(freeRamStart, freeRamGb()))
        val text = sb.toString()
        Log.i("StemDebug", text)
        return text
    }

    private fun s(ms: Long) = if (ms == 0L) "-" else "%.1f dtk".format(ms / 1000.0)

    private fun batteryTemp(): String = try {
        val i: Intent? = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val t = i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE
        if (t == Int.MIN_VALUE) "?" else "%.1f°C".format(t / 10.0)
    } catch (e: Exception) {
        "?"
    }

    private fun thermal(): String = try {
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        when (pm.currentThermalStatus) {
            PowerManager.THERMAL_STATUS_NONE -> "normal"
            PowerManager.THERMAL_STATUS_LIGHT -> "ringan"
            PowerManager.THERMAL_STATUS_MODERATE -> "sedang"
            PowerManager.THERMAL_STATUS_SEVERE -> "berat"
            PowerManager.THERMAL_STATUS_CRITICAL -> "kritis"
            else -> "darurat"
        }
    } catch (e: Exception) {
        "?"
    }

    private fun freeRamGb(): String = try {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        "%.1f GB".format(mi.availMem / 1e9)
    } catch (e: Exception) {
        "?"
    }
}
