package dev.phoneagent

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** Every permission Nexie can use, and how to open the right Android screen for each. */
data class PermState(
    val mic: Boolean, val contacts: Boolean, val postNotif: Boolean,
    val notifAccess: Boolean, val battery: Boolean, val exactAlarm: Boolean,
    val writeSettings: Boolean, val dnd: Boolean,
) {
    val runtime get() = mic && contacts && postNotif
    val grantedCount get() = listOf(runtime, notifAccess, battery, exactAlarm, writeSettings, dnd).count { it }
    val total get() = 6
}

object Perms {
    private fun granted(c: Context, p: String) = c.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED

    fun read(c: Context) = PermState(
        mic = granted(c, Manifest.permission.RECORD_AUDIO),
        contacts = granted(c, Manifest.permission.READ_CONTACTS),
        postNotif = Build.VERSION.SDK_INT < 33 || granted(c, Manifest.permission.POST_NOTIFICATIONS),
        notifAccess = NotificationManagerCompat.getEnabledListenerPackages(c).contains(c.packageName),
        battery = (c.getSystemService(Context.POWER_SERVICE) as PowerManager).isIgnoringBatteryOptimizations(c.packageName),
        exactAlarm = Build.VERSION.SDK_INT < 31 || (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms(),
        writeSettings = Settings.System.canWrite(c),
        dnd = (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).isNotificationPolicyAccessGranted,
    )

    fun runtimePermissions(): Array<String> {
        val l = arrayListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.READ_CONTACTS)
        if (Build.VERSION.SDK_INT >= 33) l.add(Manifest.permission.POST_NOTIFICATIONS)
        return l.toTypedArray()
    }

    private fun pkg(c: Context) = Uri.parse("package:${c.packageName}")
    private fun go(c: Context, i: Intent) {
        runCatching { c.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun openOverlay(c: Context) = go(c, Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, pkg(c)))
    fun openAccessibility(c: Context) = go(c, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    fun openNotifAccess(c: Context) = go(c, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    fun openBattery(c: Context) = go(c, Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, pkg(c)))
    fun openExactAlarm(c: Context) {
        if (Build.VERSION.SDK_INT >= 31) go(c, Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, pkg(c)))
    }
    fun openWriteSettings(c: Context) = go(c, Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, pkg(c)))
    fun openDnd(c: Context) = go(c, Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
    fun openAppInfo(c: Context) = go(c, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, pkg(c)))

    val isHuawei: Boolean
        get() = Build.MANUFACTURER.equals("HUAWEI", true) || Build.MANUFACTURER.equals("HONOR", true)

    /** Huawei/EMUI kills background apps unless they're set to "Manage manually". Try its screens, then fall back. */
    fun openHuaweiKeepAlive(c: Context) {
        val candidates = listOf(
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            ComponentName("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            ComponentName("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
        )
        for (cn in candidates) {
            val i = Intent().setComponent(cn).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (c.packageManager.resolveActivity(i, 0) != null && runCatching { c.startActivity(i) }.isSuccess) return
        }
        openBattery(c)
    }
}
