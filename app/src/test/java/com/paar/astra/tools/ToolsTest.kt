package com.paar.astra.tools

import com.paar.astra.data.AstraJson
import com.paar.astra.data.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCatalogTest {

    @Test
    fun namesAndSchemasFollowTheDeviceContract() {
        val specs = ToolCatalog.specs(notificationReading = true)
        assertEquals(specs.size, specs.map { it.name }.toSet().size)
        for (spec in specs) {
            assertTrue("bad name ${spec.name}", ToolNames.NAME_PATTERN.matches(spec.name))
            assertTrue(spec.description.isNotBlank())
            val schema = spec.inputSchema
            assertEquals("object", schema["type"]!!.jsonPrimitive.content)
            val props = schema["properties"]!!.jsonObject
            (schema["required"] as? JsonArray)?.forEach { req ->
                assertTrue("${spec.name}: required ${req.jsonPrimitive.content} not in properties", props.containsKey(req.jsonPrimitive.content))
            }
            assertEquals("false", schema["additionalProperties"]!!.jsonPrimitive.content)
        }
        // Round-trips as the heartbeat JSON.
        val encoded = AstraJson.encodeToString(ListSerializer(ToolSpec.serializer()), specs)
        assertTrue(encoded.contains("\"inputSchema\""))
    }

    @Test
    fun expectedToolsAreAdvertised() {
        val names = ToolCatalog.specs(notificationReading = true).map { it.name }.toSet()
        assertEquals(
            setOf("media_control", "now_playing", "play_music", "navigate", "open_app", "open_url", "recent_notifications", "phone_status"),
            names,
        )
    }

    @Test
    fun notificationReadingIsOptIn() {
        assertFalse(ToolCatalog.specs(notificationReading = false).any { it.name == ToolNames.RECENT_NOTIFICATIONS })
    }

    @Test
    fun enumValuesMatchValidator() {
        val media = ToolCatalog.specs(false).first { it.name == "media_control" }
        val values = media.inputSchema["properties"]!!.jsonObject["action"]!!.jsonObject["enum"] as JsonArray
        assertEquals(ToolCatalog.MEDIA_ACTIONS, values.map { it.jsonPrimitive.content })
    }
}

class ToolValidatorTest {
    private fun args(vararg pairs: Pair<String, Any?>): JsonObject = buildJsonObject {
        pairs.forEach { (k, v) ->
            when (v) {
                null -> put(k, kotlinx.serialization.json.JsonNull)
                is String -> put(k, v)
                is Number -> put(k, v)
                is Boolean -> put(k, v)
                else -> error("unsupported")
            }
        }
    }

    private fun ok(tool: String, a: JsonObject?) = ToolValidator.parse(tool, a).getOrThrow()
    private fun err(tool: String, a: JsonObject?) = ToolValidator.parse(tool, a).exceptionOrNull()!!.message!!

    @Test
    fun mediaControl() {
        assertEquals(ToolCall.MediaControl("play_pause"), ok("media_control", args("action" to "play_pause")))
        assertTrue(err("media_control", args()).contains("required"))
        assertTrue(err("media_control", args("action" to "rewind")).contains("one of"))
        assertTrue(err("media_control", args("action" to 1)).contains("one of"))
        assertTrue(err("media_control", args("action" to "play", "volume" to 3)).contains("unexpected"))
    }

    @Test
    fun nullOptionalArgsAreIgnored() {
        assertEquals(ToolCall.PlayMusic("Beatles", "spotify"), ok("play_music", args("query" to " Beatles ", "app" to null)))
    }

    @Test
    fun playMusicDefaultsAndLimits() {
        assertEquals(ToolCall.PlayMusic("lofi", "youtube_music"), ok("play_music", args("query" to "lofi", "app" to "youtube_music")))
        assertTrue(err("play_music", args("query" to "")).contains("empty"))
        assertTrue(err("play_music", args("query" to "x".repeat(201))).contains("longer"))
        assertTrue(err("play_music", args("query" to "a", "app" to "deezer")).contains("one of"))
        assertTrue(err("play_music", args("query" to "a\u0000b")).contains("control"))
    }

    @Test
    fun navigateDefaults() {
        assertEquals(ToolCall.Navigate("Tel Aviv", "driving", "google_maps"), ok("navigate", args("destination" to "Tel Aviv")))
        assertEquals(
            ToolCall.Navigate("חיפה", "walking", "waze"),
            ok("navigate", args("destination" to "חיפה", "mode" to "walking", "app" to "waze")),
        )
        assertTrue(err("navigate", args("destination" to "x", "mode" to "flying")).contains("one of"))
    }

    @Test
    fun openUrlOnlyHttpAndHttps() {
        assertEquals(ToolCall.OpenUrl("https://example.com/a?b=1"), ok("open_url", args("url" to "https://example.com/a?b=1")))
        assertTrue(ok("open_url", args("url" to "http://example.com")) is ToolCall.OpenUrl)
        assertTrue(err("open_url", args("url" to "javascript:alert(1)")).contains("http"))
        assertTrue(err("open_url", args("url" to "file:///sdcard/x")).contains("http"))
        assertTrue(err("open_url", args("url" to "intent://scan#Intent;end")).contains("http"))
    }

    @Test
    fun recentNotificationsLimit() {
        assertEquals(ToolCall.RecentNotifications(10, null), ok("recent_notifications", null))
        assertEquals(ToolCall.RecentNotifications(5, "WhatsApp"), ok("recent_notifications", args("limit" to 5, "app" to "WhatsApp")))
        assertTrue(err("recent_notifications", args("limit" to 21)).contains("between"))
        assertTrue(err("recent_notifications", args("limit" to 0)).contains("between"))
        assertTrue(err("recent_notifications", args("limit" to "5")).contains("integer"))
        assertTrue(err("recent_notifications", args("limit" to 2.5)).contains("integer"))
    }

    @Test
    fun noArgTools() {
        assertEquals(ToolCall.PhoneStatus, ok("phone_status", JsonObject(emptyMap())))
        assertEquals(ToolCall.NowPlaying, ok("now_playing", null))
        assertTrue(err("phone_status", args("x" to 1)).contains("unexpected"))
    }

    @Test
    fun unknownToolsAndNonStringNames() {
        assertTrue(err("send_sms", args("to" to "1")).contains("unknown tool"))
        assertTrue(err("open_app", args("name" to 5)).contains("string"))
    }
}

class ToolExecutorTest {
    private class FakeActions : PhoneActions {
        val calls = mutableListOf<String>()
        override suspend fun mediaControl(action: String) = ToolResult.ok("media $action").also { calls += "media:$action" }
        override suspend fun nowPlaying() = ToolResult.ok("np")
        override suspend fun playMusic(query: String, app: String) = ToolResult.ok("play").also { calls += "play:$app:$query" }
        override suspend fun navigate(destination: String, mode: String, app: String) = ToolResult.uncertain("tap").also { calls += "nav:$app:$mode:$destination" }
        override suspend fun openApp(name: String): ToolResult = throw IllegalStateException("boom")
        override suspend fun openUrl(url: String): ToolResult = throw SecurityException("denied")
        override suspend fun recentNotifications(limit: Int, app: String?) = ToolResult.ok("x".repeat(9000)).also { calls += "notif:$limit" }
        override suspend fun phoneStatus() = ToolResult.ok("status")
    }

    @Test
    fun validCallsDispatch() = runTest {
        val fake = FakeActions()
        val exec = ToolExecutor(fake) { true }
        assertEquals(ToolResult.SUCCEEDED, exec.execute("media_control", buildJsonObject { put("action", "next") }).status)
        exec.execute("play_music", buildJsonObject { put("query", "Queen") })
        exec.execute("navigate", buildJsonObject { put("destination", "Home"); put("app", "waze") })
        assertEquals(listOf("media:next", "play:spotify:Queen", "nav:waze:driving:Home"), fake.calls)
    }

    @Test
    fun invalidArgsFailWithoutSideEffects() = runTest {
        val fake = FakeActions()
        val r = ToolExecutor(fake) { true }.execute("media_control", buildJsonObject { put("action", "louder") })
        assertEquals(ToolResult.FAILED, r.status)
        assertTrue(r.message.startsWith("Invalid arguments for media_control"))
        assertTrue(fake.calls.isEmpty())
    }

    @Test
    fun notificationReadingRespectsToggle() = runTest {
        val fake = FakeActions()
        val off = ToolExecutor(fake) { false }.execute("recent_notifications", null)
        assertEquals(ToolResult.FAILED, off.status)
        assertTrue(fake.calls.isEmpty())
        val on = ToolExecutor(fake) { true }.execute("recent_notifications", buildJsonObject { put("limit", 3) })
        assertEquals(listOf("notif:3"), fake.calls)
        assertTrue("message is capped at 8000 chars", on.message.length <= ToolResult.MAX_MESSAGE)
    }

    @Test
    fun exceptionsBecomeResults() = runTest {
        val exec = ToolExecutor(FakeActions()) { true }
        assertEquals(ToolResult.UNCERTAIN, exec.execute("open_app", buildJsonObject { put("name", "Maps") }).status)
        assertEquals(ToolResult.FAILED, exec.execute("open_url", buildJsonObject { put("url", "https://a.b") }).status)
    }

    @Test
    fun unknownToolFails() = runTest {
        val r = ToolExecutor(FakeActions()) { true }.execute("make_call", JsonObject(mapOf("to" to JsonPrimitive("1"))))
        assertEquals(ToolResult.FAILED, r.status)
    }
}
