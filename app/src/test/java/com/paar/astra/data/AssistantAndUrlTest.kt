package com.paar.astra.data

import com.paar.astra.device.Backoff
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantAndUrlTest {

    @Test
    fun baseUrlRequiresHttps() {
        assertEquals("https://181.214.214.64/", BaseUrls.parse("181.214.214.64").toString())
        assertEquals("https://astra.example.com/", BaseUrls.parse(" https://astra.example.com/ ").toString())
        assertNull(BaseUrls.parse("http://181.214.214.64"))
        assertNull(BaseUrls.parse("ftp://host"))
        assertNull(BaseUrls.parse(""))
        assertNull(BaseUrls.parse("https://user@host"))
        assertEquals(BaseUrls.DEFAULT + "/", BaseUrls.parse(BaseUrls.DEFAULT).toString())
    }

    @Test
    fun backoffDoublesAndCaps() {
        val b = Backoff(baseMs = 20_000, maxMs = 300_000)
        assertEquals(listOf(20_000L, 40_000L, 80_000L, 160_000L, 300_000L, 300_000L), List(6) { b.next() })
        b.reset()
        assertEquals(20_000L, b.next())
    }

    @Test
    fun runSourcePrefersTheHeadUnit() {
        assertEquals("car_unit", Sources.forRun(carUnit = true, androidAuto = false))
        assertEquals("car_unit", Sources.forRun(carUnit = true, androidAuto = true))
        assertEquals("android_auto", Sources.forRun(carUnit = false, androidAuto = true))
        assertEquals("android", Sources.forRun(carUnit = false, androidAuto = false))
    }

    @Test
    fun carUnitRunSendsCarContext() = runTest {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"runId":"r-9"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"completed","reply":"ok"}"""))
        val api = AstraApi(server.url("/"), { "t" })
        Assistant { api }.ask("hi", Sources.forRun(carUnit = true, androidAuto = false), inCar = true, pollMs = 1)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"source\":\"car_unit\""))
        assertTrue(body, body.contains("\"inCar\":true"))
        server.shutdown()
    }

    @Test
    fun askPollsUntilCompleted() = runTest {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"runId":"r-7"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"running"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"completed","reply":"בטח, הנה."}"""))
        val api = AstraApi(server.url("/"), { "t" })
        var seenRun: String? = null
        val outcome = Assistant { api }.ask("hi", Sources.ANDROID, inCar = false, pollMs = 1, onRunId = { seenRun = it })
        assertEquals("r-7", seenRun)
        assertEquals(RunOutcome.Reply("בטח, הנה."), outcome)
        server.shutdown()
    }

    @Test
    fun askReportsFailureAndMissingEndpoint() = runTest {
        val server = MockWebServer().apply { start() }
        server.enqueue(MockResponse().setBody("""{"runId":"r-8"}"""))
        server.enqueue(MockResponse().setBody("""{"status":"failed","error":"tool error"}"""))
        server.enqueue(MockResponse().setResponseCode(404))
        val api = AstraApi(server.url("/"), { "t" })
        val assistant = Assistant { api }
        assertEquals(RunOutcome.Failed("tool error"), assistant.ask("x", Sources.ANDROID, false, pollMs = 1))
        val missing = assistant.ask("x", Sources.ANDROID, false, pollMs = 1)
        assertTrue(missing is RunOutcome.Error && missing.failure.kind == ApiResult.Kind.NotAvailable)
        server.shutdown()
    }
}
