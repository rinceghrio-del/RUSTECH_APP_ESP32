package com.example.facerobot

import android.app.admin.DeviceAdminReceiver

/**
 * Ang "Device Owner" ng phone. Kapag ito ang Device Owner, puwedeng i-lock ng app ang phone
 * sa sarili lang (Lock Task Mode) at puwede itong mag-update ng sarili nang tahimik.
 *
 * Isang beses lang itatakda gamit ang PC (tools\kiosk-setup.bat):
 *   adb shell dpm set-device-owner com.example.facerobot/.KioskAdminReceiver
 */
class KioskAdminReceiver : DeviceAdminReceiver()
