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
            setOf("media_control", "now_playing", "play_music", "navigate", "open_app", "open_url", "recent_notifications", "phone_status", "set_volume"),
            names,
        )
    }

    @Test
    fun carUnitDescribesTheCarNotThePhone() {
        val car = ToolCatalog.specs(notificationReading = false, carUnit = true)
        val phone = ToolCatalog.specs(notificationReading = false)
        assertEquals(phone.map { it.name }, car.map { it.name })
        assertEquals(phone.map { it.inputSchema }, car.map { it.inputSchema })
        assertTrue(car.first { it.name == "set_volume" }.description.contains("car's multimedia system"))
        assertTrue(car.first { it.name == "media_control" }.description.contains("car's multimedia system"))
        assertFalse(car.any { it.description.contains("Android Auto") })
        assertTrue(phone.first { it.name == "set_volume" }.description.contains("on the phone"))
    }

    @Test
    fun setVolumeSchema() {
        val props = ToolCatalog.specs(false).first { it.name == "set_volume" }.inputSchema["properties"]!!.jsonObject
        assertEquals("integer", props["level"]!!.jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("0", props["level"]!!.jsonObject["minimum"]!!.jsonPrimitive.content)
        assertEquals("100", props["level"]!!.jsonObject["maximum"]!!.jsonPrimitive.content)
        val changes = props["change"]!!.jsonObject["enum"] as JsonArray
        assertEquals(ToolCatalog.VOLUME_CHANGES, changes.map { it.jsonPrimitive.content })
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
    fun setVolumeLevelOrChange() {
        assertEquals(ToolCall.SetVolume(40, null), ok("set_volume", args("level" to 40)))
        assertEquals(ToolCall.SetVolume(0, null), ok("set_volume", args("level" to 0)))
        assertEquals(ToolCall.SetVolume(100, null), ok("set_volume", args("level" to 100)))
        assertEquals(ToolCall.SetVolume(null, "up"), ok("set_volume", args("change" to "up")))
        assertEquals(ToolCall.SetVolume(null, "unmute"), ok("set_volume", args("change" to "unmute", "level" to null)))
        assertTrue(err("set_volume", args("level" to 101)).contains("between"))
        assertTrue(err("set_volume", args("level" to -1)).contains("between"))
        assertTrue(err("set_volume", args("level" to "50")).contains("integer"))
        assertTrue(err("set_volume", args("level" to 12.5)).contains("integer"))
        assertTrue(err("set_volume", args("change" to "louder")).contains("one of"))
        assertTrue(err("set_volume", args()).contains("exactly one"))
        assertTrue(err("set_volume", null).contains("exactly one"))
        assertTrue(err("set_volume", args("level" to 10, "change" to "up")).contains("exactly one"))
        assertTrue(err("set_volume", args("level" to 10, "stream" to "alarm")).contains("unexpected"))
    }

    @Test
    fun volumeMathMapsPercentToStreamIndex() {
        assertEquals(0, VolumeMath.toIndex(0, 15))
        assertEquals(15, VolumeMath.toIndex(100, 15))
        assertEquals(8, VolumeMath.toIndex(50, 15))
        assertEquals(15, VolumeMath.toIndex(250, 15))
        assertEquals(0, VolumeMath.toIndex(50, 0))
        assertEquals(53, VolumeMath.toPercent(8, 15))
        assertEquals(100, VolumeMath.toPercent(15, 15))
        assertEquals(0, VolumeMath.toPercent(3, 0))
        for (p in 0..100) assertTrue(kotlin.math.abs(VolumeMath.toPercent(VolumeMath.toIndex(p, 30), 30) - p) <= 2)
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
        override suspend fun setVolume(level: Int?, change: String?) =
            ToolResult.ok("volume").also { calls += "volume:${level ?: change}" }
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
    fun setVolumeDispatchesOnlyValidCalls() = runTest {
        val fake = FakeActions()
        val exec = ToolExecutor(fake) { false }
        assertEquals(ToolResult.SUCCEEDED, exec.execute("set_volume", buildJsonObject { put("level", 30) }).status)
        assertEquals(ToolResult.SUCCEEDED, exec.execute("set_volume", buildJsonObject { put("change", "mute") }).status)
        assertEquals(ToolResult.FAILED, exec.execute("set_volume", buildJsonObject { put("level", 300) }).status)
        assertEquals(listOf("volume:30", "volume:mute"), fake.calls)
    }

    @Test
    fun unknownToolFails() = runTest {
        val r = ToolExecutor(FakeActions()) { true }.execute("make_call", JsonObject(mapOf("to" to JsonPrimitive("1"))))
        assertEquals(ToolResult.FAILED, r.status)
    }
}
