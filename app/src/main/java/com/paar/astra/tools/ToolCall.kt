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
                val limit = when (val v = present(a, "limit")) {
                    null -> 10
                    else -> {
                        val n = (v as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
                            ?: throw InvalidArgs("limit must be an integer")
                        if (n !in 1..ToolCatalog.MAX_NOTIFICATIONS) throw InvalidArgs("limit must be between 1 and ${ToolCatalog.MAX_NOTIFICATIONS}")
                        n
                    }
                }
                ToolCall.RecentNotifications(limit, string(a, "app", 100, required = false))
            }
            ToolNames.PHONE_STATUS -> {
                allowOnly(a)
                ToolCall.PhoneStatus
            }
            else -> throw InvalidArgs("unknown tool \"$tool\"")
        }
    }

    private fun present(a: JsonObject, key: String): JsonElement? = a[key]?.takeIf { it !is JsonNull }

    private fun allowOnly(a: JsonObject, vararg keys: String) {
        val extra = a.keys.filter { it !in keys && a[it] !is JsonNull }
        if (extra.isNotEmpty()) throw InvalidArgs("unexpected argument(s): ${extra.joinToString()}")
    }

    private fun string(a: JsonObject, key: String, maxLength: Int, required: Boolean = true): String? {
        val v = present(a, key) ?: if (required) throw InvalidArgs("$key is required") else return null
        val p = v as? JsonPrimitive
        if (p == null || !p.isString) throw InvalidArgs("$key must be a string")
        val s = p.content.trim()
        if (s.isEmpty()) {
            if (required) throw InvalidArgs("$key must not be empty") else return null
        }
        if (s.length > maxLength) throw InvalidArgs("$key is longer than $maxLength characters")
        if (s.any { it.isISOControl() }) throw InvalidArgs("$key contains control characters")
        return s
    }

    private fun enumOf(a: JsonObject, key: String, allowed: List<String>, default: String?): String? {
        val v = present(a, key) ?: return default ?: throw InvalidArgs("$key is required")
        val p = v as? JsonPrimitive
        if (p == null || !p.isString || p.content !in allowed) {
            throw InvalidArgs("$key must be one of: ${allowed.joinToString()}")
        }
        return p.content
    }
}
