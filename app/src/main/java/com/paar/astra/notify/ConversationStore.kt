package com.paar.astra.notify

import android.content.Context
import com.paar.astra.data.AstraJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class ConvMessage(val text: String, val at: Long, val fromAstra: Boolean)

/**
 * The single "Astra" conversation shown as a MessagingStyle notification (phone shade and
 * Android Auto). Unread messages are cleared by mark-as-read; Astra's recent replies are kept
 * separately for the car media browser ("Talk to Astra").
 */
class ConversationStore(context: Context) {
    private val prefs = context.getSharedPreferences("astra_conversation", Context.MODE_PRIVATE)
    private val serializer = ListSerializer(ConvMessage.serializer())

    @Synchronized fun unread(): List<ConvMessage> = load(K_UNREAD)

    @Synchronized fun recentReplies(): List<ConvMessage> = load(K_REPLIES)

    @Synchronized fun add(message: ConvMessage): List<ConvMessage> {
        val unread = (load(K_UNREAD) + message).takeLast(MAX_UNREAD)
        save(K_UNREAD, unread)
        if (message.fromAstra) save(K_REPLIES, (load(K_REPLIES) + message).takeLast(MAX_REPLIES))
        return unread
    }

    /** Keeps a reply for the car media browser without adding it to the unread conversation. */
    @Synchronized fun rememberReply(message: ConvMessage) =
        save(K_REPLIES, (load(K_REPLIES) + message).takeLast(MAX_REPLIES))

    @Synchronized fun markRead()= prefs.edit().remove(K_UNREAD).apply()

    @Synchronized fun clear() = prefs.edit().clear().apply()

    private fun load(key: String): List<ConvMessage> = try {
        prefs.getString(key, null)?.let { AstraJson.decodeFromString(serializer, it) } ?: emptyList()
    } catch (e: IllegalArgumentException) {
        emptyList()
    }

    private fun save(key: String, list: List<ConvMessage>) =
        prefs.edit().putString(key, AstraJson.encodeToString(serializer, list)).apply()

    private companion object {
        const val K_UNREAD = "unread"
        const val K_REPLIES = "replies"
        const val MAX_UNREAD = 12
        const val MAX_REPLIES = 10
    }
}
