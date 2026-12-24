package com.example.facerobot

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * LOW-END MODE para sa mga phone na 4GB RAM pababa.
 *
 * Kapag naka-ON:
 *  - 2 CPU threads lang ang AI models (YOLO, face embedder, depth) imbes na 4 - hindi naaagaw ang CPU ng UI, TTS at mic.
 *  - Mas madalang ang YOLO, face detection at face recognition (mas kaunting init at RAM churn).
 *  - Ang mata (RoboEyes) ay 30 fps imbes na 60.
 *  - Ang depth model ng Camera Nav (~66MB) ay HINDI na nilo-load pagbukas ng app - kapag gagamitin lang.
 *  - Mas maliit na larawan ang ipinapadala kay Gemini (mas mabilis i-upload, mas tipid sa RAM), parehong API key.
 *  - Mas madalang ang Kusang Paningin.
 *  - Kapag nagsabi si Android na kapos na sa RAM, pinapakawalan ang mga hindi ginagamit na model.
 *
 * Itinatakda ng MainActivity mula sa prefs ("low_end_mode") bago gumawa ng mga detector.
 */
object PerfMode {
    @Volatile var lowEnd: Boolean = false

    /**
     * THERMAL GUARD (para sa phone na nakasarado sa loob ng robot): kapag uminit ang phone, kusang pinapahaba
     * ang pagitan ng YOLO / face detection / hand gesture (x2 kapag MODERATE, x3 kapag SEVERE pataas)
     * para hindi mag-throttle o mag-shutdown. Bumabalik sa normal kapag lumamig.
     */
    @Volatile var thermalFactor: Int = 1
    @Volatile var thermalStatus: Int = 0
    private var thermalListener: Any? = null

    fun startThermalGuard(ctx: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || thermalListener != null) return
        try {
            val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
            val l = PowerManager.OnThermalStatusChangedListener { status ->
                thermalStatus = status
                thermalFactor = when {
                    status >= PowerManager.THERMAL_STATUS_SEVERE -> 3
                    status >= PowerManager.THERMAL_STATUS_MODERATE -> 2
                    else -> 1
                }
            }
            thermalListener = l
            pm.addThermalStatusListener(ctx.mainExecutor, l)
            thermalStatus = pm.currentThermalStatus
        } catch (_: Throwable) {}
    }

    /** Ilang CPU thread ang gagamitin ng TFLite (binabasa pag-load ng model - kailangan ng restart para magbago). */
    val tfliteThreads: Int get() = if (lowEnd) 2 else 4

    data class RamInfo(val totalMb: Long, val availMb: Long, val lowRamDevice: Boolean, val heapMb: Int)

    fun ramInfo(ctx: Context): RamInfo {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return RamInfo(mi.totalMem / (1024 * 1024), mi.availMem / (1024 * 1024), am.isLowRamDevice, am.memoryClass)
    }

    /** Default kapag hindi pa pinipili ni user: ON kung ~4GB pababa ang RAM ng phone. */
    fun recommended(ctx: Context): Boolean {
        val r = ramInfo(ctx)
        return r.lowRamDevice || r.totalMb <= 4608   // 4.5 GB (ang "4GB" na phone ay ~3.6-3.8 GB ang nakikita)
    }
}
