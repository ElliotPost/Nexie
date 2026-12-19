package dev.phoneagent

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object Scheduler {
    private fun pending(c: Context, id: Int) = PendingIntent.getBroadcast(
        c, id, Intent(c, ScheduleReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    fun nextTrigger(s: Schedule, now: Long = System.currentTimeMillis()): Long? {
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, s.hour); set(Calendar.MINUTE, s.minute)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        repeat(8) {
            if (cal.timeInMillis > now) {
                val bit = 1 shl ((cal.get(Calendar.DAY_OF_WEEK) + 5) % 7) // Mon = bit 0 ... Sun = bit 6
                if (s.days == 0 || (s.days and bit) != 0) return cal.timeInMillis
            }
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return null
    }

    fun schedule(c: Context, s: Schedule) {
        cancel(c, s.id)
        if (!s.enabled) return
        val t = nextTrigger(s) ?: return
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms())
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(c, s.id))
        else
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, t, pending(c, s.id)) // inexact fallback
    }

    fun cancel(c: Context, id: Int) {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pending(c, id))
    }

    fun rescheduleAll(c: Context) = Store.schedules(c).forEach { schedule(c, it) }

    fun parseDays(s: String): Int {
        val t = s.trim().lowercase()
        if (t.isEmpty() || t == "once" || t == "today" || t == "tomorrow") return 0
        if (t in setOf("daily", "everyday", "every day")) return 127
        if (t == "weekdays") return 31
        if (t == "weekends") return 96
        val names = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
        var mask = 0
        names.forEachIndexed { i, n -> if (t.contains(n)) mask = mask or (1 shl i) }
        return mask
    }

    fun daysLabel(mask: Int): String {
        if (mask == 0) return "Once"
        if (mask == 127) return "Every day"
        if (mask == 31) return "Weekdays"
        if (mask == 96) return "Weekends"
        val names = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        return names.filterIndexed { i, _ -> (mask and (1 shl i)) != 0 }.joinToString(", ")
    }
}

class ScheduleReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Scheduler.rescheduleAll(c); return
        }
        val id = i.getIntExtra("id", -1)
        val s = Store.schedules(c).firstOrNull { it.id == id } ?: return
        if (s.days == 0) Store.saveSchedules(c, Store.schedules(c).map { if (it.id == id) it.copy(enabled = false) else it })
        else Scheduler.schedule(c, s) // arm the next occurrence
        AgentService.onSchedule(c, s)
    }
}

object Notifier {
    private const val CH = "nexie_alerts"

    fun post(c: Context, title: String, text: String) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH, "Nexie alerts", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = android.app.Notification.Builder(c, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text).setContentIntent(open).setAutoCancel(true).build()
        runCatching { nm.notify((System.currentTimeMillis() % 100000).toInt(), n) }
    }

    fun isLocked(c: Context) = (c.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager).isKeyguardLocked
}
