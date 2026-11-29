package com.paar.astra.tools

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What a tool reports back to the queue (`POST /api/tasks/{id}/complete`). */
data class ToolResult(val status: String, val message: String, val data: JsonElement? = null) {
    companion object {
        const val SUCCEEDED = "succeeded"
        const val FAILED = "failed"
        const val UNCERTAIN = "uncertain"
        const val MAX_MESSAGE = 8000

        fun ok(message: String, data: JsonElement? = null) = ToolResult(SUCCEEDED, message, data)
        fun failed(message: String, data: JsonElement? = null) = ToolResult(FAILED, message, data)
        fun uncertain(message: String, data: JsonElement? = null) = ToolResult(UNCERTAIN, message, data)
    }

    /** The queue accepts at most 8000 characters of message. */
    fun bounded(): ToolResult = if (message.length <= MAX_MESSAGE) this else copy(message = message.take(MAX_MESSAGE - 1) + "…")
}

/** The Android side effects behind each tool; faked in unit tests. */
interface PhoneActions {
    suspend fun mediaControl(action: String): ToolResult
    suspend fun nowPlaying(): ToolResult
    suspend fun playMusic(query: String, app: String): ToolResult
    suspend fun navigate(destination: String, mode: String, app: String): ToolResult
    suspend fun openApp(name: String): ToolResult
    suspend fun openUrl(url: String): ToolResult
    suspend fun recentNotifications(limit: Int, app: String?): ToolResult
    suspend fun phoneStatus(): ToolResult
    suspend fun setVolume(level: Int?, change: String?): ToolResult
    /** Starts saying [text] in Astra's voice; returns once playback has started. */
    suspend fun speak(text: String): ToolResult
    suspend fun webSearch(query: String): ToolResult
    suspend fun closeApp(name: String): ToolResult
    /** [action] is one of [ToolCall.GlobalAction.ACTIONS]. */
    suspend fun globalAction(action: String): ToolResult
    suspend fun tapText(text: String): ToolResult
    suspend fun screenText(): ToolResult
    suspend fun setBrightness(level: Int): ToolResult
}

class ToolExecutor(
    private val actions: PhoneActions,
    /** Whether the "Astra control" accessibility service is connected right now. */
    private val controlEnabled: () -> Boolean = { false },
    private val notificationReadingEnabled: () -> Boolean,
) {
    suspend fun execute(tool: String, args: JsonObject?): ToolResult {
        val call = ToolValidator.parse(tool, args).getOrElse {
            return ToolResult.failed("Invalid arguments for $tool: ${it.message}")
        }
        if (tool in ToolNames.NEEDS_CONTROL && !controlEnabled()) return CONTROL_OFF
        return try {
            dispatch(call).bounded()
        } catch (e: SecurityException) {
            ToolResult.failed("Android denied the permission this tool needs on the phone.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            ToolResult.uncertain("The phone hit an unexpected error (${e.javaClass.simpleName}); check the result before retrying.")
        }
    }

    private suspend fun dispatch(call: ToolCall): ToolResult = when (call) {
        is ToolCall.MediaControl -> actions.mediaControl(call.action)
        ToolCall.NowPlaying -> actions.nowPlaying()
        is ToolCall.PlayMusic -> actions.playMusic(call.query, call.app)
        is ToolCall.Navigate -> actions.navigate(call.destination, call.mode, call.app)
        is ToolCall.OpenApp -> actions.openApp(call.name)
        is ToolCall.OpenUrl -> actions.openUrl(call.url)
        is ToolCall.RecentNotifications ->
            if (!notificationReadingEnabled()) {
                ToolResult.failed("Notification reading is turned off on the phone. The owner can enable it in Astra's Android settings.")
            } else {
                actions.recentNotifications(call.limit, call.app)
            }
        ToolCall.PhoneStatus -> actions.phoneStatus()
        is ToolCall.SetVolume -> actions.setVolume(call.level, call.change)
        is ToolCall.Speak -> actions.speak(call.text)
        is ToolCall.WebSearch -> actions.webSearch(call.query)
        is ToolCall.CloseApp -> actions.closeApp(call.name)
        is ToolCall.GlobalAction -> actions.globalAction(call.action)
        is ToolCall.TapText -> actions.tapText(call.text)
        ToolCall.ScreenText -> actions.screenText()
        is ToolCall.SetBrightness -> actions.setBrightness(call.level)
    }

    companion object {
        /** The message every Astra-control tool returns while the accessibility service is off. */
        val CONTROL_OFF = ToolResult.failed(
            "\"Astra control\" is off on this device. The owner must turn it on in Android Settings > Accessibility > Astra control " +
                "(or Astra > Settings > Phone access > Astra control). Astra can't turn it on herself.",
        )
    }
}
