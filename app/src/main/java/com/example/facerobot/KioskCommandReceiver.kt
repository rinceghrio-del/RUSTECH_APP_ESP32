package com.example.facerobot

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Para sa PC (adb) - panlaban sa "na-lock ako sa labas". May PIN.
 *
 *   adb shell am broadcast -n com.example.facerobot/.KioskCommandReceiver -a com.example.facerobot.KIOSK --es cmd status  --es pin 1234
 *   cmd = enable | disable | release (alisin ang Device Owner) | update (i-check at i-install ang bagong build) | status
 */
class KioskCommandReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val app = ctx.applicationContext
        val cmd = intent.getStringExtra("cmd") ?: "status"
        val pin = intent.getStringExtra("pin") ?: ""
        fun reply(s: String) { if (isOrderedBroadcast) setResultData(s) }

        if (pin != KioskManager.pin(app)) { reply("MALI ANG PIN"); return }
        when (cmd) {
            "enable" -> reply(KioskManager.enableFromReceiver(app))
            "disable" -> reply(KioskManager.disableFromReceiver(app))
            "release" -> reply(KioskManager.release(app))
            "update" -> {
                val pending = goAsync()
                SelfUpdater.checkNow(app, install = true) { msg, done ->
                    if (done) {
                        try { if (isOrderedBroadcast) pending.setResultData(msg) } catch (_: Throwable) {}
                        try { pending.finish() } catch (_: Throwable) {}
                    }
                }
            }
            else -> reply(
                "owner=${KioskManager.isDeviceOwner(app)} enabled=${KioskManager.isEnabled(app)} " +
                    "locked=${KioskManager.isLockedNow(app)} version=${SelfUpdater.installedVersion(app)}"
            )
        }
    }
}
