package dev.phoneagent

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TrafficStats
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.StatFs
import android.os.SystemClock
import org.json.JSONObject

data class DeviceStats(
    val batteryPct: Int,
    val charging: Boolean,
    val tempC: Float,
    val voltageV: Float,
    val ramUsedMb: Long,
    val ramTotalMb: Long,
    val storageUsedGb: Float,
    val storageTotalGb: Float,
    val network: String,
    val downKBps: Long,
    val upKBps: Long,
    val thermal: String,
    val uptime: String,
    val device: String,
    val android: String,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("battery_percent", batteryPct).put("charging", charging)
        .put("battery_temp_c", tempC).put("battery_voltage_v", voltageV)
        .put("ram_used_mb", ramUsedMb).put("ram_total_mb", ramTotalMb)
        .put("storage_used_gb", storageUsedGb).put("storage_total_gb", storageTotalGb)
        .put("network", network).put("down_kb_s", downKBps).put("up_kb_s", upKBps)
        .put("thermal_status", thermal).put("uptime", uptime)
        .put("device", device).put("android_version", android)
}

class StatsReader(private val c: Context) {
    private var lastRx = TrafficStats.getTotalRxBytes()
    private var lastTx = TrafficStats.getTotalTxBytes()
    private var lastT = SystemClock.elapsedRealtime()

    fun read(): DeviceStats {
        val b = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = b?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = b?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val status = b?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val temp = (b?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10f
        val volt = (b?.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0) ?: 0) / 1000f

        val mi = ActivityManager.MemoryInfo()
        (c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)

        val sf = StatFs(Environment.getDataDirectory().path)
        val gb = 1024f * 1024f * 1024f

        val cm = c.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        val net = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Mobile data"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
            else -> "Other"
        }

        val now = SystemClock.elapsedRealtime()
        val rx = TrafficStats.getTotalRxBytes()
        val tx = TrafficStats.getTotalTxBytes()
        val dt = (now - lastT).coerceAtLeast(1) / 1000.0
        val down = if (rx >= 0 && lastRx >= 0) ((rx - lastRx) / dt / 1024).toLong().coerceAtLeast(0) else 0L
        val up = if (tx >= 0 && lastTx >= 0) ((tx - lastTx) / dt / 1024).toLong().coerceAtLeast(0) else 0L
        lastRx = rx; lastTx = tx; lastT = now

        val thermal = if (Build.VERSION.SDK_INT >= 29) {
            when ((c.getSystemService(Context.POWER_SERVICE) as PowerManager).currentThermalStatus) {
                0 -> "Normal"; 1 -> "Light"; 2 -> "Moderate"; 3 -> "Severe"
                4 -> "Critical"; 5 -> "Emergency"; else -> "Shutdown"
            }
        } else "n/a"

        val secs = SystemClock.elapsedRealtime() / 1000
        return DeviceStats(
            batteryPct = if (level >= 0) level * 100 / scale else -1,
            charging = charging,
            tempC = temp,
            voltageV = volt,
            ramUsedMb = (mi.totalMem - mi.availMem) / (1024 * 1024),
            ramTotalMb = mi.totalMem / (1024 * 1024),
            storageUsedGb = (sf.totalBytes - sf.availableBytes) / gb,
            storageTotalGb = sf.totalBytes / gb,
            network = net,
            downKBps = down,
            upKBps = up,
            thermal = thermal,
            uptime = "${secs / 3600}h ${(secs % 3600) / 60}m",
            device = "${Build.MANUFACTURER} ${Build.MODEL}",
            android = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
        )
    }
}
