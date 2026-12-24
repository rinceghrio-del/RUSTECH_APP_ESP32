package com.example.facerobot

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * OTA UPDATE: ang phone na naka-built-in sa robot ay hindi na kailangang saksakan ng PC.
 *
 * Pagka-push mo sa GitHub (main), gumagawa ang GitHub Actions ng APK at inilalagay sa Release na "latest"
 * (RUSTECH.apk + version.txt). Ang app na ito ang titingin doon, magda-download, at mag-i-install ng sarili.
 * Kapag Device Owner ang app, TAHIMIK ang install (walang pindutan). Kailangang parehong keystore ang pirma,
 * kaya hindi makakapag-install ng pekeng APK ang iba.
 */
object SelfUpdater {
    private const val BASE = "https://github.com/rinceghrio-del/RUSTECH_APP_ESP32/releases/download/latest/"
    const val ACTION_RESULT = "com.example.facerobot.UPDATE_RESULT"
    private const val PREFS = "facerobot_prefs"

    private const val FIRST_CHECK_MS = 90_000L          // 1.5 min pagkabukas ng app
    private const val CHECK_EVERY_MS = 20 * 60_000L     // tuwing 20 minuto

    /** Itinatakda ng MainActivity: huwag mag-install habang nagsasalita ang robot. */
    @Volatile var canInstallNow: () -> Boolean = { true }
    @Volatile private var busy = false

    private val main = Handler(Looper.getMainLooper())
    private var autoRunnable: Runnable? = null

    private val http: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }

    @Suppress("DEPRECATION")
    fun installedVersion(ctx: Context): Int = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) pi.longVersionCode.toInt() else pi.versionCode
    } catch (_: Throwable) { 0 }

    private fun fetchRemoteVersion(): Int? = try {
        val req = Request.Builder().url(BASE + "version.txt").header("Cache-Control", "no-cache").build()
        http.newCall(req).execute().use { r -> if (r.isSuccessful) r.body?.string()?.trim()?.toIntOrNull() else null }
    } catch (_: Throwable) { null }

    /**
     * I-check kung may bagong build. install=true: i-download at i-install agad kapag mas bago.
     * onStatus(mensahe, tapos na ba) - tinatawag sa background thread.
     */
    fun checkNow(ctx: Context, install: Boolean, onStatus: (String, Boolean) -> Unit) {
        val app = ctx.applicationContext
        if (busy) { onStatus("⏳ May ginagawa pang update...", true); return }
        busy = true
        Thread {
            try {
                val mine = installedVersion(app)
                onStatus("⏳ Chine-check ang GitHub...", false)
                val remote = fetchRemoteVersion()
                if (remote == null) { onStatus("❌ Hindi makuha ang version sa GitHub (walang internet o wala pang build).", true); return@Thread }
                if (remote <= mine) { onStatus("Updated na (build $mine).", true); return@Thread }
                if (!install) { onStatus("May bagong build: $remote (ngayon: $mine).", true); return@Thread }
                if (!canInstallNow()) { onStatus("May bagong build $remote pero abala ang robot, mamaya na.", true); return@Thread }

                onStatus("⏳ Dina-download ang build $remote...", false)
                val apk = File(app.cacheDir, "update.apk")
                val req = Request.Builder().url(BASE + "RUSTECH.apk").header("Cache-Control", "no-cache").build()
                http.newCall(req).execute().use { r ->
                    if (!r.isSuccessful) { onStatus("❌ Hindi ma-download ang APK (HTTP ${r.code}).", true); return@Thread }
                    r.body!!.byteStream().use { input -> apk.outputStream().use { out -> input.copyTo(out) } }
                }
                if (apk.length() < 1_000_000L) { onStatus("❌ Sira ang na-download na APK.", true); return@Thread }

                onStatus("⏳ Ini-install ang build $remote... (magre-restart ang app)", false)
                installApk(app, apk)
                onStatus("⏳ Ini-install ang build $remote... (magre-restart ang app)", true)
            } catch (t: Throwable) {
                onStatus("❌ Update error: ${t.message}", true)
            } finally {
                busy = false
            }
        }.start()
    }

    private fun installApk(ctx: Context, apk: File) {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(ctx.packageName)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }
        val id = pi.createSession(params)
        pi.openSession(id).use { session ->
            apk.inputStream().use { input ->
                session.openWrite("rustech.apk", 0, apk.length()).use { out ->
                    input.copyTo(out)
                    session.fsync(out)
                }
            }
            val intent = Intent(ctx, UpdateResultReceiver::class.java).setAction(ACTION_RESULT)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            session.commit(PendingIntent.getBroadcast(ctx, id, intent, flags).intentSender)
        }
    }

    // ---------------- Awtomatikong pag-check ----------------

    fun startAuto(ctx: Context) {
        stopAuto()
        if (!KioskManager.isAutoUpdate(ctx)) return
        val app = ctx.applicationContext
        val r = object : Runnable {
            override fun run() {
                if (!KioskManager.isAutoUpdate(app)) return
                checkNow(app, install = true) { msg, done ->
                    if (done) app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("update_last_status", msg).apply()
                }
                main.postDelayed(this, CHECK_EVERY_MS)
            }
        }
        autoRunnable = r
        main.postDelayed(r, FIRST_CHECK_MS)
    }

    fun stopAuto() {
        autoRunnable?.let { main.removeCallbacks(it) }
        autoRunnable = null
    }

    fun lastStatus(ctx: Context): String =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("update_last_status", "") ?: ""
}

/** Sagot ng Android sa install. Sa Device Owner, tahimik lang. Kung may hinihinging pindot, ipapakita. */
class UpdateResultReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val prefs = ctx.getSharedPreferences("facerobot_prefs", Context.MODE_PRIVATE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                // Hindi Device Owner: kailangang pindutin ang "Install"
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { if (confirm != null) ctx.startActivity(confirm) } catch (_: Throwable) {}
            }
            PackageInstaller.STATUS_SUCCESS -> prefs.edit().putString("update_last_status", "✅ Na-install na ang bagong build").apply()
            else -> prefs.edit().putString("update_last_status", "❌ Hindi na-install ($status) $msg").apply()
        }
    }
}

/** Pagkatapos ng update namamatay ang app; subukang buksan ulit agad. (Kung hinarang ng Android, ang Home launcher ang magbubukas.) */
class AppReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        try {
            ctx.startActivity(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {}
    }
}
