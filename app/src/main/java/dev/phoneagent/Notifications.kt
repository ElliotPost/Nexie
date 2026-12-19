package dev.phoneagent

import android.app.Notification
import android.app.RemoteInput
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService

/**
 * Lets Nexie read, dismiss and reply to notifications.
 * Needs "Notification access" (Settings > Notifications > Notification access).
 */
class NexieNotifications : NotificationListenerService() {

    companion object {
        @Volatile var instance: NexieNotifications? = null
    }

    private val keys = HashMap<Int, String>()

    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }

    private fun active() = runCatching { activeNotifications?.toList() }.getOrNull() ?: emptyList()

    fun snapshot(limit: Int): String {
        keys.clear()
        val list = active()
            .filter { it.packageName != packageName && !it.isOngoing && (it.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }
            .sortedByDescending { it.postTime }
            .take(limit.coerceIn(1, 20))
        if (list.isEmpty()) return "No notifications right now."
        return list.mapIndexed { i, sbn ->
            keys[i] = sbn.key
            val ex = sbn.notification.extras
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty()
            val canReply = sbn.notification.actions?.any { it.remoteInputs != null } == true
            "[$i] ${appName(sbn.packageName)} | $title: ${text.take(300)}${if (canReply) " (can reply)" else ""}"
        }.joinToString("\n")
    }

    private fun appName(pkg: String) = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    fun describe(id: Int): String? {
        val k = keys[id] ?: return null
        val sbn = active().firstOrNull { it.key == k } ?: return null
        val title = sbn.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        return "${appName(sbn.packageName)} | $title"
    }

    fun reply(id: Int, text: String): String {
        val k = keys[id] ?: return "No notification with that id. Call read_notifications again."
        val sbn = active().firstOrNull { it.key == k } ?: return "That notification is gone."
        for (a in sbn.notification.actions ?: emptyArray()) {
            val ris = a.remoteInputs ?: continue
            val fill = Intent()
            val results = Bundle()
            for (ri in ris) results.putCharSequence(ri.resultKey, text)
            RemoteInput.addResultsToIntent(ris, fill, results)
            return try { a.actionIntent.send(this, 0, fill); "Reply sent." } catch (e: Exception) { "Could not send the reply: ${e.message}" }
        }
        return "Cannot reply: that notification has no reply action."
    }

    fun dismiss(id: Int): String {
        val k = keys[id] ?: return "No notification with that id. Call read_notifications again."
        cancelNotification(k)
        return "Dismissed."
    }
}
