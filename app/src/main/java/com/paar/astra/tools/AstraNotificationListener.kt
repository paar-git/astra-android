package com.paar.astra.tools

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.paar.astra.graph

/** One notification as cached for recent_notifications (content is untrusted third-party text). */
data class CachedNotification(val pkg: String, val app: String, val title: String, val text: String, val postedAt: Long)

/** In-memory ring buffer; filled only while the owner has opted in. Nothing is persisted. */
object NotificationCache {
    private const val CAPACITY = 50
    private val items = ArrayDeque<CachedNotification>()

    @Synchronized fun add(item: CachedNotification) {
        items.removeAll { it.pkg == item.pkg && it.title == item.title && it.text == item.text }
        items.addFirst(item)
        while (items.size > CAPACITY) items.removeLast()
    }

    @Synchronized fun recent(limit: Int, app: String?): List<CachedNotification> =
        items.asSequence()
            .filter { app == null || it.pkg.equals(app, true) || it.app.contains(app, true) }
            .take(limit)
            .toList()

    @Synchronized fun clear() = items.clear()
}

/**
 * Notification access is needed for two things: MediaSessionManager.getActiveSessions (media
 * control for Spotify etc.) and the opt-in recent_notifications tool. The system binds it only
 * after the owner grants access; BIND_NOTIFICATION_LISTENER_SERVICE protects it.
 */
class AstraNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        connected = true
        if (!applicationContext.graph.settings.current.readNotifications) return
        try {
            activeNotifications?.sortedBy { it.postTime }?.forEach { capture(it) }
        } catch (e: SecurityException) {
            // Access revoked between connect and read.
        }
    }

    override fun onListenerDisconnected() {
        connected = false
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (applicationContext.graph.settings.current.readNotifications) capture(sbn)
    }

    private fun capture(sbn: StatusBarNotification) {
        // Never expose Astra's own notifications (they may contain her replies or status).
        if (sbn.packageName == packageName) return
        val n = sbn.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (n.flags and Notification.FLAG_ONGOING_EVENT != 0) return
        val extras = n.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
        val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: extras.getCharSequence(Notification.EXTRA_TEXT))
            ?.toString().orEmpty()
        if (title.isBlank() && text.isBlank()) return
        NotificationCache.add(
            CachedNotification(
                pkg = sbn.packageName,
                app = appLabel(this, sbn.packageName),
                title = title.take(200),
                text = text.take(1000),
                postedAt = sbn.postTime,
            ),
        )
    }

    companion object {
        @Volatile var connected = false
            private set

        fun component(context: Context) = ComponentName(context, AstraNotificationListener::class.java)

        /** Whether the owner granted notification access in system settings. */
        fun isGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val me = component(context)
            return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
        }

        fun appLabel(context: Context, pkg: String): String = try {
            val pm = context.packageManager
            pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
        } catch (e: PackageManager.NameNotFoundException) {
            pkg
        }
    }
}
