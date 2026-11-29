package com.paar.astra.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.paar.astra.R
import com.paar.astra.graph
import com.paar.astra.ui.MainActivity

object Notifications {
    const val CHANNEL_STATUS = "astra_status"
    const val CHANNEL_MESSAGES = "astra_messages"
    const val CHANNEL_ACTIONS = "astra_actions"
    const val CHANNEL_ALERTS = "astra_alerts"

    const val ID_STATUS = 1
    private const val ID_REPAIR = 2
    private const val ID_UPDATE = 3
    private var nextActionId = 2000

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_STATUS, context.getString(R.string.channel_status), NotificationManager.IMPORTANCE_MIN),
                NotificationChannel(CHANNEL_MESSAGES, context.getString(R.string.channel_messages), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CHANNEL_ACTIONS, context.getString(R.string.channel_actions), NotificationManager.IMPORTANCE_HIGH),
                NotificationChannel(CHANNEL_ALERTS, context.getString(R.string.channel_alerts), NotificationManager.IMPORTANCE_DEFAULT),
            ),
        )
    }

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    private fun post(context: Context, id: Int, notification: Notification): Boolean {
        if (!canPost(context)) return false
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }

    private fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /** Ongoing notification of the foreground device service. */
    fun status(context: Context, text: String): Notification =
        NotificationCompat.Builder(context, CHANNEL_STATUS)
            .setSmallIcon(R.drawable.ic_stat_astra)
            .setContentTitle(context.getString(R.string.status_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openApp(context))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()

    fun updateStatus(context: Context, text: String) {
        post(context, ID_STATUS, status(context, text))
    }

    fun showRepairNeeded(context: Context) {
        post(
            context, ID_REPAIR,
            NotificationCompat.Builder(context, CHANNEL_ALERTS)
                .setSmallIcon(R.drawable.ic_stat_astra)
                .setContentTitle(context.getString(R.string.repair_title))
                .setContentText(context.getString(R.string.repair_body))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build(),
        )
    }

    /** "Astra update available (0.1.x)". Tap opens the app, which has the Update button. Never installs. */
    fun showUpdateAvailable(context: Context, version: String): Boolean = post(
        context, ID_UPDATE,
        NotificationCompat.Builder(context, CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_stat_astra)
            .setContentTitle(context.getString(R.string.update_available_title, version))
            .setContentText(context.getString(R.string.update_available_body))
            .setContentIntent(openApp(context))
            .setOnlyAlertOnce(true)
            // In the car: no sound for this, it can wait until he's parked.
            .setSilent(context.graph.settings.current.carUnit)
            .setAutoCancel(true)
            .build(),
    )

    /** Fallback when a background activity start is blocked: the owner taps to open it. */
    fun showTapToOpen(context: Context, description: String, intent: Intent): Boolean {
        val id = synchronized(this) { nextActionId++.also { if (nextActionId > 2999) nextActionId = 2000 } }
        val pending = PendingIntent.getActivity(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return post(
            context, id,
            NotificationCompat.Builder(context, CHANNEL_ACTIONS)
                .setSmallIcon(R.drawable.ic_stat_astra)
                .setContentTitle(context.getString(R.string.tap_to_open_title))
                .setContentText(description)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .setContentIntent(pending)
                .setAutoCancel(true)
                .build(),
        )
    }

    /** Adds a message to the Astra conversation and (re)posts the car-compatible notification. */
    fun postConversation(context: Context, message: ConvMessage, alert: Boolean): Boolean {
        val messages = context.graph.conversation.add(message)
        return post(context, MessagingNotificationBuilder.NOTIFICATION_ID, MessagingNotificationBuilder.build(context, messages, alert))
    }

    fun cancelConversation(context: Context) {
        NotificationManagerCompat.from(context).cancel(MessagingNotificationBuilder.NOTIFICATION_ID)
    }
}
