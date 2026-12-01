package com.paar.astra.data

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AstraApiTest {
    private lateinit var server: MockWebServer
    private var token: String? = "secret-token"
    private var unauthorizedCalls = 0
    private lateinit var api: AstraApi

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        api = AstraApi(server.url("/"), tokenProvider = { token }, onUnauthorized = { unauthorizedCalls++ })
    }

    @After
    fun tearDown() = server.shutdown()

    private fun json(body: String, code: Int = 200) =
        MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)

    private fun bodyOf(recorded: okhttp3.mockwebserver.RecordedRequest): JsonObject =
        AstraJson.parseToJsonElement(recorded.body.readUtf8()).jsonObject

    @Test
    fun pairStartIsPublicAndSendsKindAndroid() = runTest {
        server.enqueue(json("""{"pairingId":"p-1","expiresAt":"2026-11-28T12:00:00Z"}"""))
        val r = api.pairStart("Pixel 9")
        assertEquals("p-1", (r as ApiResult.Ok).value.pairingId)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/pair/start", req.path)
        assertNull("pairing must not send the token", req.getHeader("Authorization"))
        val body = bodyOf(req)
        assertEquals("Pixel 9", body["name"]!!.jsonPrimitive.content)
        assertEquals("android", body["kind"]!!.jsonPrimitive.content)
    }

    @Test
    fun pairFinishWrongCodeIsHttp403NotRevocation() = runTest {
        server.enqueue(json("""{"error":"wrong code"}""", 403))
        val r = api.pairFinish("p-1", "123456") as ApiResult.Failure
        assertEquals(ApiResult.Kind.Http, r.kind)
        assertEquals(403, r.code)
        assertEquals("wrong code", r.detail)
        assertEquals(0, unauthorizedCalls)
    }

    @Test
    fun pairFinishReturnsToken() = runTest {
        server.enqueue(json("""{"deviceId":"d-1","token":"t-1","name":"Phone"}"""))
        val r = api.pairFinish("p-1", "123456") as ApiResult.Ok
        assertEquals("d-1", r.value.deviceId)
        assertEquals("t-1", r.value.token)
        assertEquals("""{"pairingId":"p-1","code":"123456"}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun pairFinishExpiredAndRateLimited() = runTest {
        server.enqueue(json("{}", 410))
        server.enqueue(json("{}", 429))
        assertEquals(410, (api.pairFinish("p", "000000") as ApiResult.Failure).code)
        assertEquals(429, (api.pairFinish("p", "000000") as ApiResult.Failure).code)
    }

    @Test
    fun heartbeatSendsBearerTokenToolsAndContext() = runTest {
        server.enqueue(json("{}"))
        val ctx = DeviceContext(inCar = true, foreground = false, battery = 80, charging = true, appVersion = "0.1.1")
        val tools = com.paar.astra.tools.ToolCatalog.specs(notificationReading = false)
        assertTrue(api.heartbeat(HeartbeatRequest(tools, ctx)) is ApiResult.Ok)
        val req = server.takeRequest()
        assertEquals("/api/device/heartbeat", req.path)
        assertEquals("Bearer secret-token", req.getHeader("Authorization"))
        val body = bodyOf(req)
        val context = body["context"]!!.jsonObject
        assertEquals("true", context["inCar"]!!.jsonPrimitive.content)
        assertEquals("80", context["battery"]!!.jsonPrimitive.content)
        assertEquals("0.1.1", context["appVersion"]!!.jsonPrimitive.content)
        assertEquals("false", context["headUnit"]!!.jsonPrimitive.content)
        val first = (body["tools"] as kotlinx.serialization.json.JsonArray)[0].jsonObject
        assertEquals("object", first["inputSchema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun heartbeatMarksTheCarHeadUnit() = runTest {
        server.enqueue(json("{}"))
        val ctx = DeviceContext(inCar = true, foreground = true, battery = 100, charging = true, appVersion = "0.1.1", headUnit = true)
        api.heartbeat(HeartbeatRequest(com.paar.astra.tools.ToolCatalog.specs(false, carUnit = true), ctx))
        val context = bodyOf(server.takeRequest())["context"]!!.jsonObject
        assertEquals("true", context["headUnit"]!!.jsonPrimitive.content)
        assertEquals("true", context["inCar"]!!.jsonPrimitive.content)
    }

    @Test
    fun transcribeSendsBase64WavWithDeviceToken() = runTest {
        server.enqueue(json("""{"text":"מה מזג האוויר","language":"he"}"""))
        val wav = com.paar.astra.voice.Wav.encode(ByteArray(320) { it.toByte() })
        val r = (api.transcribe(wav) as ApiResult.Ok).value
        assertEquals("מה מזג האוויר", r.text)
        assertEquals("he", r.language)
        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals("/api/assistant/transcribe", req.path)
        assertEquals("Bearer secret-token", req.getHeader("Authorization"))
        val body = bodyOf(req)
        assertEquals("audio/wav", body["mime"]!!.jsonPrimitive.content)
        assertArrayEquals(wav, java.util.Base64.getDecoder().decode(body["audio"]!!.jsonPrimitive.content))
        assertEquals(setOf("audio", "mime"), body.keys)
    }

    @Test
    fun transcribeToleratesMissingFieldsAndReportsErrors() = runTest {
        server.enqueue(json("""{}"""))
        server.enqueue(json("{}", 501))
        server.enqueue(json("{}", 401))
        val empty = (api.transcribe(ByteArray(44)) as ApiResult.Ok).value
        assertEquals("", empty.text)
        assertNull(empty.language)
        assertEquals(ApiResult.Kind.NotAvailable, (api.transcribe(ByteArray(44)) as ApiResult.Failure).kind)
        assertEquals(ApiResult.Kind.Unauthorized, (api.transcribe(ByteArray(44)) as ApiResult.Failure).kind)
        assertEquals(1, unauthorizedCalls)
    }

    @Test
    fun unauthorizedOnAuthenticatedCallTriggersRevocation() = runTest {
        server.enqueue(json("{}", 401))
        server.enqueue(json("{}", 403))
        assertEquals(ApiResult.Kind.Unauthorized, (api.device() as ApiResult.Failure).kind)
        assertEquals(ApiResult.Kind.Unauthorized, (api.autonomy() as ApiResult.Failure).kind)
        assertEquals(2, unauthorizedCalls)
    }

    @Test
    fun notDeployedEndpointsAreNotAvailable() = runTest {
        server.enqueue(json("{}", 404))
        server.enqueue(MockResponse().setResponseCode(501))
        assertEquals(ApiResult.Kind.NotAvailable, (api.inbox(null) as ApiResult.Failure).kind)
        assertEquals(ApiResult.Kind.NotAvailable, (api.speech("hi") as ApiResult.Failure).kind)
        assertEquals(0, unauthorizedCalls)
    }

    @Test
    fun serverErrorIsHttp() = runTest {
        server.enqueue(json("""{"message":"boom"}""", 500))
        val f = api.autonomy() as ApiResult.Failure
        assertEquals(ApiResult.Kind.Http, f.kind)
        assertEquals("boom", f.detail)
    }

    @Test
    fun claimParsesTaskWithSnakeCaseLease() = runTest {
        server.enqueue(
            json(
                """{"task":{"id":"7b0c2a8e-1111-2222-3333-444455556666","kind":"action","lease_id":"l-9",
                   "payload":{"tool":"media_control","args":{"action":"pause"}}}}""",
            ),
        )
        val r = (api.claim(25) as ApiResult.Ok).value
        val task = r.task!!
        assertEquals("l-9", task.leaseId)
        assertEquals("action", task.kind)
        assertEquals("media_control", task.payload!!["tool"]!!.jsonPrimitive.content)
        assertNull(r.blocked)
        assertEquals("""{"waitSeconds":25}""", server.takeRequest().body.readUtf8())
    }

    @Test
    fun claimReportsEmergencyStop() = runTest {
        server.enqueue(json("""{"task":null,"blocked":"emergencyStop"}"""))
        val r = (api.claim() as ApiResult.Ok).value
        assertNull(r.task)
        assertEquals("emergencyStop", r.blocked)
    }

    @Test
    fun taskLifecycleUsesLeaseIdAndEncodedPaths() = runTest {
        repeat(3) { server.enqueue(json("{}")) }
        api.startTask("t 1", "l-1")
        api.renewTask("t-1", "l-1")
        api.completeTask("t-1", CompleteRequest("l-1", "succeeded", "ok", JsonObject(mapOf("a" to JsonPrimitive(1)))))
        val start = server.takeRequest()
        assertEquals("/api/tasks/t%201/start", start.path)
        assertEquals("""{"leaseId":"l-1"}""", start.body.readUtf8())
        assertEquals("/api/tasks/t-1/renew", server.takeRequest().path)
        val complete = server.takeRequest()
        assertEquals("/api/tasks/t-1/complete", complete.path)
        val body = bodyOf(complete)
        assertEquals("succeeded", body["status"]!!.jsonPrimitive.content)
        assertEquals("l-1", body["leaseId"]!!.jsonPrimitive.content)
    }

    @Test
    fun assistantRunFlow() = runTest {
        server.enqueue(json("""{"runId":"r-1"}"""))
        server.enqueue(json("""{"status":"completed","reply":"Hello"}"""))
        val created = api.createRun("hi", RunContext("android_auto", true, "he-IL")) as ApiResult.Ok
        assertEquals("r-1", created.value.runId)
        val body = bodyOf(server.takeRequest())
        assertEquals("android_auto", body["context"]!!.jsonObject["source"]!!.jsonPrimitive.content)
        val status = (api.getRun("r-1") as ApiResult.Ok).value
        assertEquals("completed", status.status)
        assertEquals("Hello", status.reply)
        assertEquals("/api/assistant/runs/r-1", server.takeRequest().path)
    }

    @Test
    fun speechReturnsAudioBytes() = runTest {
        val audio = byteArrayOf(0x49, 0x44, 0x33, 0x04)
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/mpeg").setBody(okio.Buffer().write(audio)))
        val r = api.speech("שלום") as ApiResult.Ok
        assertArrayEquals(audio, r.value)
        assertEquals("audio/mpeg", server.takeRequest().getHeader("Accept"))
    }

    @Test
    fun inboxPassesCursor() = runTest {
        server.enqueue(json("""{"items":[{"id":"1","title":"Hi","text":"Body","at":"2026-11-28","kind":"message"}],"cursor":42}"""))
        val r = (api.inbox("c-1") as ApiResult.Ok).value
        assertEquals(1, r.items.size)
        assertEquals("42", r.cursor)
        assertEquals("/api/device/inbox?after=c-1", server.takeRequest().path)
    }

    @Test
    fun connectStartsOnTheServerAndPollsItsOwnSignIn() = runTest {
        server.enqueue(json("""{"configured":true,"providers":[{"id":"spotify","label":"Spotify (music and playback)","kind":"oauth","appConfigured":false,
            "setup":{"console":"https://developer.spotify.com/dashboard/create","needsSecret":true,"steps":["Create app"],"redirectUri":"https://h/oauth/callback/spotify"}}],
            "accounts":[{"id":"a-1","provider":"spotify","account":"me@x.com","status":"connected","scopes":[]}]}"""))
        val view = (api.integrationsView() as ApiResult.Ok).value
        assertEquals("Spotify", view.providers.single().shortName)
        assertEquals("https://h/oauth/callback/spotify", view.providers.single().setup!!.redirectUri)
        assertEquals("a-1", view.accounts.single().id)

        server.enqueue(json("{}"))
        assertTrue(api.saveAppCodes("spotify", " id ", " secret ") is ApiResult.Ok)
        server.takeRequest()
        val put = server.takeRequest()
        assertEquals("PUT", put.method)
        assertEquals("/api/integrations/apps/spotify", put.path)
        val codes = bodyOf(put)
        assertEquals("id", codes["clientId"]!!.jsonPrimitive.content)
        assertEquals("secret", codes["clientSecret"]!!.jsonPrimitive.content)

        server.enqueue(json("""{"url":"https://accounts.spotify.com/authorize?x=1","state":"st-123","expiresInSeconds":600}"""))
        val started = (api.startSignIn("spotify") as ApiResult.Ok).value
        assertEquals("st-123", started.state)
        val start = server.takeRequest()
        assertEquals("POST", start.method)
        assertEquals("/api/integrations/start/spotify", start.path)
        assertEquals("Bearer secret-token", start.getHeader("Authorization"))

        server.enqueue(json("""{"provider":"spotify","status":"done","account":"me@x.com","error":null}"""))
        val status = (api.signInStatus("st/../x") as ApiResult.Ok).value
        assertEquals("done", status.status)
        assertEquals("/api/integrations/pending/st%2F..%2Fx", server.takeRequest().path)

        server.enqueue(json("{}"))
        assertTrue(api.disconnectAccount("a-1") is ApiResult.Ok)
        val del = server.takeRequest()
        assertEquals("DELETE", del.method)
        assertEquals("/api/integrations/accounts/a-1", del.path)
    }

    @Test
    fun listsAcceptArrayOrWrappedObject() = runTest {
        server.enqueue(json("""[{"provider":"google","account":"me@example.com","status":"connected"}]"""))
        server.enqueue(json("""{"devices":[{"id":"d","kind":"android","name":"Phone","online":true}]}"""))
        val integrations = (api.integrations() as ApiResult.Ok).value
        assertEquals("google", integrations.single().provider)
        val devices = (api.devices() as ApiResult.Ok).value
        assertTrue(devices.single().online)
    }

    @Test
    fun historyToleratesDeviceObject() = runTest {
        server.enqueue(json("""{"items":[{"id":"1","title":"Paused music","device":{"name":"Phone"},"status":"succeeded"}]}"""))
        val item = (api.activity() as ApiResult.Ok).value.items.single()
        assertEquals("Phone", item.deviceLabel)
        assertEquals("/api/history?limit=100", server.takeRequest().path)
    }

    @Test
    fun malformedBodyIsBadResponse() = runTest {
        server.enqueue(json("not json"))
        assertEquals(ApiResult.Kind.BadResponse, (api.autonomy() as ApiResult.Failure).kind)
    }

    @Test
    fun connectionDropIsNetwork() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        assertTrue((api.autonomy() as ApiResult.Failure).kind.isConnectivity)
    }

    @Test
    fun noTokenMeansNoAuthorizationHeader() = runTest {
        token = null
        server.enqueue(json("""{"mode":"full","stopped":true}"""))
        val a = (api.autonomy() as ApiResult.Ok).value
        assertEquals("full", a.mode)
        assertTrue(a.stopped)
        assertFalse(server.takeRequest().headers.names().contains("Authorization"))
    }

    // ---- In-app updates ----

    @Test
    fun latestAndroidReleaseParsesManifestWithDeviceToken() = runTest {
        val sha = "a".repeat(64)
        server.enqueue(
            json("""{"version":"0.1.9","versionCode":9,"file":"astra-android-0.1.9.apk","sha256":"$sha","size":123,"notes":"Car updates"}"""),
        )
        val m = (api.latestAndroidRelease() as ApiResult.Ok).value
        assertEquals(ReleaseManifest("0.1.9", 9, "astra-android-0.1.9.apk", sha, 123, "Car updates"), m)
        val req = server.takeRequest()
        assertEquals("GET", req.method)
        assertEquals("/api/releases/android/latest", req.path)
        assertEquals("Bearer secret-token", req.getHeader("Authorization"))
    }

    @Test
    fun latestAndroidReleaseNothingPublishedIsNotAvailable() = runTest {
        server.enqueue(json("""{"error":"no release"}""", 404))
        server.enqueue(json("not json"))
        assertEquals(ApiResult.Kind.NotAvailable, (api.latestAndroidRelease() as ApiResult.Failure).kind)
        assertEquals(ApiResult.Kind.BadResponse, (api.latestAndroidRelease() as ApiResult.Failure).kind)
        assertEquals(0, unauthorizedCalls)
    }

    @Test
    fun downloadAndroidReleaseStreamsBytesToFile() = runTest {
        val apk = ByteArray(200_000) { (it * 31).toByte() }
        server.enqueue(MockResponse().setHeader("Content-Type", AstraApi.APK_MIME).setBody(okio.Buffer().write(apk)))
        val dest = java.io.File.createTempFile("astra-download", ".apk")
        try {
            var lastProgress = 0L
            val r = api.downloadAndroidRelease("astra-android-0.1.9.apk", dest) { lastProgress = it }
            assertEquals(apk.size.toLong(), (r as ApiResult.Ok).value)
            assertEquals(apk.size.toLong(), lastProgress)
            assertArrayEquals(apk, dest.readBytes())
            val req = server.takeRequest()
            assertEquals("GET", req.method)
            assertEquals("/api/releases/android/files/astra-android-0.1.9.apk", req.path)
            assertEquals("Bearer secret-token", req.getHeader("Authorization"))
            assertEquals(AstraApi.APK_MIME, req.getHeader("Accept"))
            assertEquals(com.paar.astra.update.UpdateRules.sha256Hex(apk.inputStream()), com.paar.astra.update.UpdateRules.sha256Hex(dest))
        } finally {
            dest.delete()
        }
    }

    @Test
    fun downloadAndroidReleaseRefusesBadNamesWithoutRequesting() = runTest {
        val dest = java.io.File.createTempFile("astra-download", ".apk")
        try {
            for (name in listOf("../secrets", "astra-android-0.1.9.apk/../x", "evil.apk")) {
                assertEquals(ApiResult.Kind.BadResponse, (api.downloadAndroidRelease(name, dest) as ApiResult.Failure).kind)
            }
            assertEquals(0, server.requestCount)
        } finally {
            dest.delete()
        }
    }

    @Test
    fun downloadAndroidReleaseErrors() = runTest {
        server.enqueue(json("{}", 404))
        server.enqueue(json("{}", 401))
        val dest = java.io.File.createTempFile("astra-download", ".apk")
        try {
            val name = "astra-android-0.1.9.apk"
            assertEquals(ApiResult.Kind.NotAvailable, (api.downloadAndroidRelease(name, dest) as ApiResult.Failure).kind)
            assertEquals(ApiResult.Kind.Unauthorized, (api.downloadAndroidRelease(name, dest) as ApiResult.Failure).kind)
            assertEquals(1, unauthorizedCalls)
        } finally {
            dest.delete()
        }
    }

    @Test
    fun downloadAndroidReleaseConnectionDropIsNetwork() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val dest = java.io.File.createTempFile("astra-download", ".apk")
        try {
            assertTrue((api.downloadAndroidRelease("astra-android-0.1.9.apk", dest) as ApiResult.Failure).kind.isConnectivity)
        } finally {
            dest.delete()
        }
    }
}
