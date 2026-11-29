package com.paar.astra.tools

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** A validated tool invocation. Only these shapes ever reach the Android side effects. */
sealed interface ToolCall {
    data class MediaControl(val action: String) : ToolCall
    data object NowPlaying : ToolCall
    data class PlayMusic(val query: String, val app: String) : ToolCall
    data class Navigate(val destination: String, val mode: String, val app: String) : ToolCall
    data class OpenApp(val name: String) : ToolCall
    data class OpenUrl(val url: String) : ToolCall
    data class RecentNotifications(val limit: Int, val app: String?) : ToolCall
    data object PhoneStatus : ToolCall
    /** Exactly one of [level] (0-100) or [change] is set. */
    data class SetVolume(val level: Int?, val change: String?) : ToolCall
    /** Astra says [text] out loud on this device. */
    data class Speak(val text: String) : ToolCall
    data class WebSearch(val query: String) : ToolCall
    data class CloseApp(val name: String) : ToolCall
    /** go_home / go_back / show_recents: [action] is one of [ACTIONS]. */
    data class GlobalAction(val action: String) : ToolCall {
        companion object {
            const val HOME = "home"
            const val BACK = "back"
            const val RECENTS = "recents"
            val ACTIONS = listOf(HOME, BACK, RECENTS)
        }
    }
    data class TapText(val text: String) : ToolCall
    data object ScreenText : ToolCall
    data class SetBrightness(val level: Int) : ToolCall
}

class InvalidArgs(message: String) : Exception(message)

/** Strict argument validation against the schemas in [ToolCatalog]. */
object ToolValidator {

    fun parse(tool: String, args: JsonObject?): Result<ToolCall> = runCatching {
        val a = args ?: JsonObject(emptyMap())
        when (tool) {
            ToolNames.MEDIA_CONTROL -> {
                allowOnly(a, "action")
                ToolCall.MediaControl(enumOf(a, "action", ToolCatalog.MEDIA_ACTIONS, default = null)!!)
            }
            ToolNames.NOW_PLAYING -> {
                allowOnly(a)
                ToolCall.NowPlaying
            }
            ToolNames.PLAY_MUSIC -> {
                allowOnly(a, "query", "app")
                ToolCall.PlayMusic(
                    query = string(a, "query", 200)!!,
                    app = enumOf(a, "app", ToolCatalog.MUSIC_APPS, default = "spotify")!!,
                )
            }
            ToolNames.NAVIGATE -> {
                allowOnly(a, "destination", "mode", "app")
                ToolCall.Navigate(
                    destination = string(a, "destination", 300)!!,
                    mode = enumOf(a, "mode", ToolCatalog.NAV_MODES, default = "driving")!!,
                    app = enumOf(a, "app", ToolCatalog.NAV_APPS, default = "google_maps")!!,
                )
            }
            ToolNames.OPEN_APP -> {
                allowOnly(a, "name")
                ToolCall.OpenApp(string(a, "name", 100)!!)
            }
            ToolNames.OPEN_URL -> {
                allowOnly(a, "url")
                val raw = string(a, "url", 2048)!!
                val url = raw.toHttpUrlOrNull()
                if (url == null || (url.scheme != "http" && url.scheme != "https") || url.host.isBlank()) {
                    throw InvalidArgs("url must be an absolute http or https URL")
                }
                ToolCall.OpenUrl(url.toString())
            }
            ToolNames.RECENT_NOTIFICATIONS -> {
                allowOnly(a, "limit", "app")
                val limit = integer(a, "limit", 1, ToolCatalog.MAX_NOTIFICATIONS) ?: 10
                ToolCall.RecentNotifications(limit, string(a, "app", 100, required = false))
            }
            ToolNames.PHONE_STATUS -> {
                allowOnly(a)
                ToolCall.PhoneStatus
            }
            ToolNames.SET_VOLUME -> {
                allowOnly(a, "level", "change")
                val level = integer(a, "level", 0, 100)
                val change = if (present(a, "change") == null) null else enumOf(a, "change", ToolCatalog.VOLUME_CHANGES, default = null)
                if ((level == null) == (change == null)) throw InvalidArgs("pass exactly one of level or change")
                ToolCall.SetVolume(level, change)
            }
            ToolNames.SPEAK -> {
                allowOnly(a, "text")
                // Spoken text may be several sentences: line breaks and tabs become plain spaces.
                ToolCall.Speak(string(a, "text", ToolCatalog.MAX_SPEAK_CHARS, flattenWhitespace = true)!!)
            }
            ToolNames.WEB_SEARCH -> {
                allowOnly(a, "query")
                ToolCall.WebSearch(string(a, "query", ToolCatalog.MAX_SEARCH_CHARS, flattenWhitespace = true)!!)
            }
            ToolNames.CLOSE_APP -> {
                allowOnly(a, "name")
                ToolCall.CloseApp(string(a, "name", 100)!!)
            }
            ToolNames.GO_HOME -> {
                allowOnly(a)
                ToolCall.GlobalAction(ToolCall.GlobalAction.HOME)
            }
            ToolNames.GO_BACK -> {
                allowOnly(a)
                ToolCall.GlobalAction(ToolCall.GlobalAction.BACK)
            }
            ToolNames.SHOW_RECENTS -> {
                allowOnly(a)
                ToolCall.GlobalAction(ToolCall.GlobalAction.RECENTS)
            }
            ToolNames.TAP_TEXT -> {
                allowOnly(a, "text")
                ToolCall.TapText(string(a, "text", ToolCatalog.MAX_TAP_CHARS, flattenWhitespace = true)!!)
            }
            ToolNames.SCREEN_TEXT -> {
                allowOnly(a)
                ToolCall.ScreenText
            }
            ToolNames.SET_BRIGHTNESS -> {
                allowOnly(a, "level")
                ToolCall.SetBrightness(integer(a, "level", 0, 100) ?: throw InvalidArgs("level is required"))
            }
            else -> throw InvalidArgs("unknown tool \"$tool\"")
        }
    }

    private fun present(a: JsonObject, key: String): JsonElement? = a[key]?.takeIf { it !is JsonNull }

    /** An optional JSON integer within [min]..[max]; strings and fractions are rejected. */
    private fun integer(a: JsonObject, key: String, min: Int, max: Int): Int? {
        val v = present(a, key) ?: return null
        val n = (v as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
            ?: throw InvalidArgs("$key must be an integer")
        if (n !in min..max) throw InvalidArgs("$key must be between $min and $max")
        return n
    }

    private fun allowOnly(a: JsonObject, vararg keys: String) {
        val extra = a.keys.filter { it !in keys && a[it] !is JsonNull }
        if (extra.isNotEmpty()) throw InvalidArgs("unexpected argument(s): ${extra.joinToString()}")
    }

    private fun string(
        a: JsonObject,
        key: String,
        maxLength: Int,
        required: Boolean = true,
        flattenWhitespace: Boolean = false,
    ): String? {
        val v = present(a, key) ?: if (required) throw InvalidArgs("$key is required") else return null
        val p = v as? JsonPrimitive
        if (p == null || !p.isString) throw InvalidArgs("$key must be a string")
        val raw = if (flattenWhitespace) p.content.replace(WHITESPACE_CONTROLS, " ") else p.content
        val s = raw.trim()
        if (s.isEmpty()) {
            if (required) throw InvalidArgs("$key must not be empty") else return null
        }
        if (s.length > maxLength) throw InvalidArgs("$key is longer than $maxLength characters")
        if (s.any { it.isISOControl() }) throw InvalidArgs("$key contains control characters")
        return s
    }

    private val WHITESPACE_CONTROLS = Regex("[\r\n\t]+")

    private fun enumOf(a: JsonObject, key: String, allowed: List<String>, default: String?): String? {
        val v = present(a, key) ?: return default ?: throw InvalidArgs("$key is required")
        val p = v as? JsonPrimitive
        if (p == null || !p.isString || p.content !in allowed) {
            throw InvalidArgs("$key must be one of: ${allowed.joinToString()}")
        }
        return p.content
    }
}
