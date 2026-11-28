package com.paar.astra.notify

import android.app.Application
import android.app.Notification
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MessagingNotificationBuilderTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    private fun build(alert: Boolean = true): Notification = MessagingNotificationBuilder.build(
        context,
        listOf(
            ConvMessage("What's on my calendar?", 1_000, fromAstra = false),
            ConvMessage("You have a meeting at 10.", 2_000, fromAstra = true),
        ),
        alert,
    )

    @Test
    fun usesMessagingStyleWithAstraAsSender() {
        val n = build()
        val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)
        assertNotNull(style)
        style!!
        assertFalse(style.isGroupConversation)
        assertEquals("You", style.user.name)
        assertEquals(2, style.messages.size)
        assertEquals("Astra", style.messages[1].person?.name)
        assertEquals("You have a meeting at 10.", style.messages[1].text)
        assertEquals(Notifications.CHANNEL_MESSAGES, n.channelId)
        assertEquals(NotificationCompat.CATEGORY_MESSAGE, n.category)
    }

    @Test
    fun hasAndroidAutoReplyAction() {
        val n = build()
        val actions = (0 until NotificationCompat.getActionCount(n)).map { NotificationCompat.getAction(n, it)!! }
        val reply = actions.single { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_REPLY }
        assertFalse("reply must not show UI", reply.showsUserInterface)
        assertEquals(1, reply.remoteInputs!!.size)
        assertEquals(MessagingNotificationBuilder.REMOTE_INPUT_KEY, reply.remoteInputs!![0].resultKey)
        assertNotNull(reply.actionIntent)
    }

    @Test
    fun hasInvisibleMarkAsReadAction() {
        val n = build()
        val invisible = NotificationCompat.getInvisibleActions(n)
        val read = invisible.single { it.semanticAction == NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ }
        assertFalse(read.showsUserInterface)
        assertTrue(read.remoteInputs.isNullOrEmpty())
    }

    @Test
    fun silentUpdateOnlyAlertsOnce() {
        assertTrue(build(alert = false).flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
        assertEquals(0, build(alert = true).flags and Notification.FLAG_ONLY_ALERT_ONCE)
    }
}
