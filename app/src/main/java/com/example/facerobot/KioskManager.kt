package com.example.facerobot

import android.Manifest
import android.app.Activity
import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.UserManager
import android.provider.Settings
import androidx.activity.OnBackPressedCallback
import androidx.activity.ComponentActivity

/**
 * KIOSK MODE: ang RUSTECH app lang ang tatakbo sa phone.
 *  - Lock Task Mode: walang Home, Recents, status bar/notifications, power menu.
 *  - Ang app din ang Home launcher, kaya pag-restart ng phone ay ito agad ang bubukas.
 *  - Back button ay hindi na makakasara sa app.
 *
 * Kailangan na Device Owner ang app (isang beses lang, gamit ang PC: tools\kiosk-setup.bat).
 * Ang paglabas: Menu > Kiosk Mode (may PIN), o sa PC: tools\kiosk-exit.bat.
 */
object KioskManager {
    private const val PREFS = "facerobot_prefs"          // pareho ng ginagamit ng MainActivity
    private const val K_ENABLED = "kiosk_enabled"
    private const val K_PIN = "kiosk_pin"
    private const val K_AUTO_UPDATE = "auto_update_enabled"
    const val DEFAULT_PIN = "1234"

    /** Mga system app na kailangang makabukas ng screen habang naka-lock (file picker, permission, installer). */
    private val EXTRA_LOCK_PACKAGES = listOf(
        "com.android.documentsui", "com.google.android.documentsui",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller"
    )

    /**
     * Mga app na puwedeng itago para gumaan ang RAM (reversible - "Ibalik lahat" sa menu).
     * Ligtas na listahan lang. Ang mga wala sa phone ay lalaktawan.
     */
    private val BLOAT = listOf(
        "com.google.android.youtube", "com.google.android.apps.youtube.music", "com.google.android.videos",
        "com.google.android.apps.tachyon", "com.google.android.apps.docs", "com.google.android.apps.maps",
        "com.google.android.gm", "com.google.android.apps.photos", "com.netflix.mediaclient",
        "com.facebook.katana", "com.facebook.system", "com.facebook.appmanager", "com.facebook.services",
        "com.heytap.browser", "com.heytap.music", "com.heytap.cloud", "com.heytap.habit.analysis",
        "com.coloros.video", "com.coloros.gamespaces", "com.coloros.weather.service"
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun admin(ctx: Context) = ComponentName(ctx, KioskAdminReceiver::class.java)
    private fun dpm(ctx: Context) = ctx.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    fun isDeviceOwner(ctx: Context): Boolean = try { dpm(ctx).isDeviceOwnerApp(ctx.packageName) } catch (_: Throwable) { false }
    fun isEnabled(ctx: Context): Boolean = prefs(ctx).getBoolean(K_ENABLED, false)
    fun pin(ctx: Context): String = prefs(ctx).getString(K_PIN, DEFAULT_PIN) ?: DEFAULT_PIN
    fun setPin(ctx: Context, pin: String) { prefs(ctx).edit().putString(K_PIN, pin).apply() }
    fun isAutoUpdate(ctx: Context): Boolean = prefs(ctx).getBoolean(K_AUTO_UPDATE, false)
    fun setAutoUpdate(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(K_AUTO_UPDATE, on).apply() }

    fun isLockedNow(ctx: Context): Boolean = try {
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).lockTaskModeState != ActivityManager.LOCK_TASK_MODE_NONE
    } catch (_: Throwable) { false }

    private fun lockPackages(ctx: Context, withSettings: Boolean): Array<String> {
        val l = mutableListOf(ctx.packageName)
        l.addAll(EXTRA_LOCK_PACKAGES)
        if (withSettings) l.add("com.android.settings")
        return l.toTypedArray()
    }

    /** Ilapat ang lahat ng patakaran. Ligtas ulit-ulitin. */
    fun applyPolicies(ctx: Context, withSettings: Boolean = false) {
        if (!isDeviceOwner(ctx)) return
        val d = dpm(ctx)
        val a = admin(ctx)
        runCatching { d.setLockTaskPackages(a, lockPackages(ctx, withSettings)) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // NONE = walang Home, Recents, notifications, power menu habang naka-lock
            runCatching { d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_NONE) }
        }
        runCatching { d.setStatusBarDisabled(a, true) }
        runCatching { d.setKeyguardDisabled(a, true) }
        runCatching { d.setGlobalSetting(a, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "7") }
        runCatching { d.addUserRestriction(a, UserManager.DISALLOW_SAFE_BOOT) }
        runCatching { d.addUserRestriction(a, UserManager.DISALLOW_ADD_USER) }
        // Walang permission popup habang naka-lock: ibigay nang direkta
        for (p in listOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)) {
            runCatching { d.setPermissionGrantState(a, ctx.packageName, p, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) }
        }
        // Ang app ang Home: pag-restart ng phone, ito agad ang bubukas
        val f = IntentFilter(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_HOME); addCategory(Intent.CATEGORY_DEFAULT)
        }
        runCatching { d.addPersistentPreferredActivity(a, f, ComponentName(ctx, MainActivity::class.java)) }
    }

    /** Alisin ang lahat ng patakaran (hindi pa inaalis ang Device Owner). */
    private fun clearPolicies(ctx: Context) {
        if (!isDeviceOwner(ctx)) return
        val d = dpm(ctx)
        val a = admin(ctx)
        runCatching { d.setLockTaskPackages(a, emptyArray()) }      // kusang lalabas sa lock ang task
        runCatching { d.setStatusBarDisabled(a, false) }
        runCatching { d.setKeyguardDisabled(a, false) }
        runCatching { d.setGlobalSetting(a, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, "0") }
        runCatching { d.clearUserRestriction(a, UserManager.DISALLOW_SAFE_BOOT) }
        runCatching { d.clearUserRestriction(a, UserManager.DISALLOW_ADD_USER) }
        runCatching { d.clearPackagePersistentPreferredActivities(a, ctx.packageName) }
    }

    private fun startLock(act: Activity) {
        if (!isDeviceOwner(act) || isLockedNow(act)) return
        if (runCatching { dpm(act).isLockTaskPermitted(act.packageName) }.getOrDefault(false)) {
            runCatching { act.startLockTask() }
        }
    }

    /** I-ON ang kiosk. Ibinabalik ang error text kung hindi pa puwede, o null kapag okay. */
    fun enable(act: Activity): String? {
        if (!isDeviceOwner(act)) {
            return "Hindi pa Device Owner ang app. I-run muna sa PC ang tools\\kiosk-setup.bat (isang beses lang)."
        }
        prefs(act).edit().putBoolean(K_ENABLED, true).apply()
        applyPolicies(act)
        startLock(act)
        return null
    }

    fun disable(act: Activity) {
        prefs(act).edit().putBoolean(K_ENABLED, false).apply()
        runCatching { act.stopLockTask() }
        clearPolicies(act)
    }

    /** Para sa adb broadcast (walang Activity): itatakda lang ang patakaran; ang MainActivity ang magla-lock pag-resume. */
    fun enableFromReceiver(ctx: Context): String {
        if (!isDeviceOwner(ctx)) return "HINDI Device Owner"
        prefs(ctx).edit().putBoolean(K_ENABLED, true).apply()
        applyPolicies(ctx)
        return "kiosk ON"
    }

    fun disableFromReceiver(ctx: Context): String {
        prefs(ctx).edit().putBoolean(K_ENABLED, false).apply()
        clearPolicies(ctx)
        return "kiosk OFF"
    }

    /** Tuluyang alisin ang Device Owner (balik sa normal na phone). */
    fun release(ctx: Context): String {
        prefs(ctx).edit().putBoolean(K_ENABLED, false).apply()
        showBloat(ctx)
        clearPolicies(ctx)
        return try {
            clearOwner(ctx)
            "Device Owner inalis"
        } catch (t: Throwable) { "Hindi maalis: ${t.message}" }
    }

    @Suppress("DEPRECATION")
    private fun clearOwner(ctx: Context) { dpm(ctx).clearDeviceOwnerApp(ctx.packageName) }

    /** Tawagin sa onResume ng MainActivity. */
    fun onResume(act: Activity) {
        backGuard?.isEnabled = isEnabled(act)
        if (!isEnabled(act) || !isDeviceOwner(act)) return
        applyPolicies(act)     // ibinabalik din nito ang whitelist na walang Settings
        startLock(act)
    }

    private var backGuard: OnBackPressedCallback? = null

    /** Sa kiosk, ang Back button ay walang gagawin (hindi masasara ang app). */
    fun attachBackGuard(act: ComponentActivity) {
        backGuard?.remove()
        val enabledNow = isEnabled(act)
        val cb = object : OnBackPressedCallback(enabledNow) {
            override fun handleOnBackPressed() { /* nilulunok sa kiosk mode */ }
        }
        act.onBackPressedDispatcher.addCallback(act, cb)
        backGuard = cb
    }

    /** Buksan ang Android Settings (Wi-Fi, atbp.) habang naka-lock. Babalik sa app pag-Back. */
    fun openSettings(act: Activity) {
        if (isEnabled(act) && isDeviceOwner(act)) applyPolicies(act, withSettings = true)
        act.startActivity(Intent(Settings.ACTION_SETTINGS))
    }

    // ---------------- Bloatware (reversible) ----------------

    fun hideBloat(ctx: Context): Int {
        if (!isDeviceOwner(ctx)) return 0
        var n = 0
        for (p in BLOAT) if (runCatching { dpm(ctx).setApplicationHidden(admin(ctx), p, true) }.getOrDefault(false)) n++
        return n
    }

    fun showBloat(ctx: Context): Int {
        if (!isDeviceOwner(ctx)) return 0
        var n = 0
        for (p in BLOAT) if (runCatching { dpm(ctx).setApplicationHidden(admin(ctx), p, false) }.getOrDefault(false)) n++
        return n
    }
}
