@file:OptIn(ExperimentalSerializationApi::class)

package com.paar.astra.data

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Shared JSON settings: tolerant of extra/missing fields and numbers-as-strings from the VPS. */
val AstraJson = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
    encodeDefaults = true
    isLenient = true
    coerceInputValues = true
}

// ---- Pairing -------------------------------------------------------------------------------

@Serializable
data class PairStartRequest(val name: String, val kind: String = "android")

@Serializable
data class PairStartResponse(val pairingId: String, val expiresAt: JsonElement? = null)

@Serializable
data class PairFinishRequest(val pairingId: String, val code: String)

@Serializable
data class PairFinishResponse(val deviceId: String, val token: String, val name: String? = null)

// ---- Device protocol -----------------------------------------------------------------------

@Serializable
data class ToolSpec(val name: String, val description: String, val inputSchema: JsonObject)

@Serializable
data class DeviceContext(
    val inCar: Boolean,
    val foreground: Boolean,
    val battery: Int,
    val charging: Boolean,
    val appVersion: String,
    /** This device is the car's own multimedia system (standalone head unit). */
    val headUnit: Boolean = false,
)

@Serializable
data class HeartbeatRequest(val tools: List<ToolSpec>, val context: DeviceContext)

@Serializable
data class ClaimRequest(val waitSeconds: Int = 25)

@Serializable
data class ClaimResponse(val task: Task? = null, val blocked: String? = null)

@Serializable
data class Task(
    val id: String,
    val kind: String = "",
    @SerialName("lease_id") @JsonNames("leaseId") val leaseId: String,
    val payload: JsonObject? = null,
)

@Serializable
data class LeaseRequest(val leaseId: String)

@Serializable
data class CompleteRequest(
    val leaseId: String,
    val status: String,
    val message: String,
    val data: JsonElement? = null,
)

@Serializable
data class DeviceInfo(
    val id: String? = null,
    val name: String? = null,
    val kind: String? = null,
    val online: Boolean? = null,
)

@Serializable
data class DeviceResponse(val device: DeviceInfo? = null, val tasks: List<JsonObject> = emptyList())

// ---- Assistant -----------------------------------------------------------------------------

@Serializable
data class RunContext(val source: String, val inCar: Boolean, val locale: String)

@Serializable
data class RunRequest(val text: String, val context: RunContext)

@Serializable
data class RunCreated(val runId: String)

@Serializable
data class RunStatus(val status: String, val reply: String? = null, val error: String? = null)

@Serializable
data class ChatMessage(val role: String, val text: String, val at: String? = null)

@Serializable
data class ChatHistory(val messages: List<ChatMessage> = emptyList())

@Serializable
data class SpeechRequest(val text: String)

/** Speech-to-text on the server: [audio] is a base64 WAV (16 kHz mono PCM). */
@Serializable
data class TranscribeRequest(val audio: String, val mime: String = "audio/wav")

@Serializable
data class Transcription(val text: String = "", val language: String? = null)

@Serializable
data class InboxItem(
    val id: String,
    val title: String? = null,
    val text: String = "",
    val at: String? = null,
    val kind: String = "notification",
)

@Serializable
data class InboxResponse(val items: List<InboxItem> = emptyList(), val cursor: String? = null)

// ---- Owner controls ------------------------------------------------------------------------

@Serializable
data class Autonomy(val mode: String = "standard", val stopped: Boolean = false)

@Serializable
data class StopRequest(val stopped: Boolean)

@Serializable
data class Integration(
    val id: String = "",
    val provider: String = "",
    val account: String? = null,
    val status: String = "",
)

/** One-time registration of a service's sign-in app (steps, developer page, exact link). */
@Serializable
data class SetupGuide(
    val console: String? = null,
    val needsSecret: Boolean = true,
    val steps: List<String> = emptyList(),
    val redirectUri: String? = null,
)

@Serializable
data class AccountProvider(
    val id: String = "",
    val label: String = "",
    val kind: String = "oauth",
    val appConfigured: Boolean = false,
    val setup: SetupGuide? = null,
) {
    /** "Google (Gmail, Calendar, Drive)" -> "Google". */
    val shortName: String get() = label.substringBefore(" (").ifBlank { id }
}

@Serializable
data class IntegrationsView(
    val providers: List<AccountProvider> = emptyList(),
    val accounts: List<Integration> = emptyList(),
)

@Serializable
data class AppCodes(val clientId: String, val clientSecret: String)

@Serializable
data class SignInStart(val url: String = "", val state: String = "")

@Serializable
data class SignInStatus(val status: String = "", val account: String? = null, val error: String? = null)

@Serializable
data class DeviceSummary(
    val id: String? = null,
    val kind: String = "",
    val name: String = "",
    val online: Boolean = false,
    val context: JsonObject? = null,
)

@Serializable
data class ActivityItem(
    val id: String = "",
    val at: String? = null,
    val source: String? = null,
    val device: JsonElement? = null,
    val title: String = "",
    val status: String? = null,
    val detail: String? = null,
) {
    /** `device` may be a name string or a device object; show something readable either way. */
    val deviceLabel: String?
        get() = when (val d = device) {
            null -> null
            is JsonPrimitive -> d.content
            is JsonObject -> (d["name"] as? JsonPrimitive)?.content
            else -> null
        }
}

@Serializable
data class ActivityHistory(val items: List<ActivityItem> = emptyList())

// ---- In-app updates -----------------------------------------------------------------------

/** `GET /api/releases/android/latest`: the newest APK the VPS publishes for this app. */
@Serializable
data class ReleaseManifest(
    val version: String = "",
    val versionCode: Long = 0,
    val file: String = "",
    val sha256: String = "",
    val size: Long = 0,
    val notes: String? = null,
)
