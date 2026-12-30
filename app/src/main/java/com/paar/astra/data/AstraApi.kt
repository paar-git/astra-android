package com.paar.astra.data

import com.paar.astra.road.RoadCheckRequest
import com.paar.astra.road.RoadCheckResponse
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * Client for the VOID VPS queue API. Never logs requests, headers or tokens.
 *
 * @param tokenProvider returns the device token (null before pairing).
 * @param onUnauthorized called when an authenticated call gets 401/403 (token revoked).
 */
class AstraApi(
    private val baseUrl: HttpUrl,
    private val tokenProvider: () -> String?,
    private val onUnauthorized: () -> Unit = {},
    private val client: OkHttpClient = defaultClient,
) {
    // ---- Pairing (public) ----

    suspend fun pairStart(name: String): ApiResult<PairStartResponse> =
        post("api/pair/start", PairStartRequest(name, "android"), PairStartRequest.serializer(), PairStartResponse.serializer(), auth = false)

    suspend fun pairFinish(pairingId: String, code: String): ApiResult<PairFinishResponse> =
        post("api/pair/finish", PairFinishRequest(pairingId, code), PairFinishRequest.serializer(), PairFinishResponse.serializer(), auth = false)

    // ---- Device protocol ----

    suspend fun heartbeat(body: HeartbeatRequest): ApiResult<Unit> =
        post("api/device/heartbeat", body, HeartbeatRequest.serializer(), null)

    suspend fun claim(waitSeconds: Int = 25): ApiResult<ClaimResponse> =
        post("api/device/claim", ClaimRequest(waitSeconds), ClaimRequest.serializer(), ClaimResponse.serializer())

    suspend fun startTask(taskId: String, leaseId: String): ApiResult<Unit> =
        post(listOf("api", "tasks", taskId, "start"), LeaseRequest(leaseId), LeaseRequest.serializer(), null)

    suspend fun renewTask(taskId: String, leaseId: String): ApiResult<Unit> =
        post(listOf("api", "tasks", taskId, "renew"), LeaseRequest(leaseId), LeaseRequest.serializer(), null)

    suspend fun completeTask(taskId: String, body: CompleteRequest): ApiResult<Unit> =
        post(listOf("api", "tasks", taskId, "complete"), body, CompleteRequest.serializer(), null)

    suspend fun device(): ApiResult<DeviceResponse> = get(url("api/device"), DeviceResponse.serializer())

    // ---- Assistant ----

    suspend fun createRun(text: String, context: RunContext): ApiResult<RunCreated> =
        post("api/assistant/runs", RunRequest(text, context), RunRequest.serializer(), RunCreated.serializer())

    suspend fun getRun(runId: String): ApiResult<RunStatus> =
        get(url(listOf("api", "assistant", "runs", runId)), RunStatus.serializer())

    suspend fun stopRun(runId: String): ApiResult<Unit> =
        post(listOf("api", "assistant", "runs", runId, "stop"), JsonObject(emptyMap()), JsonObject.serializer(), null)

    suspend fun chatHistory(limit: Int = 50): ApiResult<ChatHistory> =
        get(url("api/assistant/history").newBuilder().addQueryParameter("limit", limit.toString()).build(), ChatHistory.serializer())

    /** Checks the road once; the request may carry one fresh location, which the server doesn't keep. */
    suspend fun roadCheck(request: RoadCheckRequest): ApiResult<RoadCheckResponse> =
        post("api/road-check", request, RoadCheckRequest.serializer(), RoadCheckResponse.serializer())

    /** VOID's voice as MP3 bytes. 501/404 = not configured: the caller falls back to on-device TTS. */
    suspend fun speech(text: String): ApiResult<ByteArray> {
        val body = AstraJson.encodeToString(SpeechRequest.serializer(), SpeechRequest(text))
        val request = request(url("api/assistant/speech"), auth = true)
            .header("Accept", "audio/mpeg")
            .post(body.toRequestBody(JSON))
            .build()
        return execute(request, auth = true) { response -> response.body?.bytes() ?: ByteArray(0) }
    }

    /**
     * Server speech-to-text, for devices without Google speech services (car head units).
     * [wav] is sent base64-encoded; the response carries the text and its language.
     */
    suspend fun transcribe(wav: ByteArray, mime: String = "audio/wav"): ApiResult<Transcription> =
        post(
            "api/assistant/transcribe",
            TranscribeRequest(java.util.Base64.getEncoder().encodeToString(wav), mime),
            TranscribeRequest.serializer(),
            Transcription.serializer(),
        )

    suspend fun inbox(after: String?): ApiResult<InboxResponse> {
        val builder = url("api/device/inbox").newBuilder()
        if (!after.isNullOrEmpty()) builder.addQueryParameter("after", after)
        return get(builder.build(), InboxResponse.serializer())
    }

    // ---- Owner controls ----

    suspend fun autonomy(): ApiResult<Autonomy> = get(url("api/autonomy"), Autonomy.serializer())

    suspend fun setStopped(stopped: Boolean): ApiResult<Unit> =
        post<StopRequest, Unit>("api/autonomy/stop", StopRequest(stopped), StopRequest.serializer(), null)

    suspend fun integrations(): ApiResult<List<Integration>> =
        getList(url("api/integrations"), Integration.serializer(), listOf("integrations", "accounts", "items"))

    /** Services that can be connected, their one-time setup, and the connected accounts. */
    suspend fun integrationsView(): ApiResult<IntegrationsView> =
        get(url("api/integrations"), IntegrationsView.serializer())

    /** Starts "Connect": the server returns the provider page to open and a sign-in id. */
    suspend fun startSignIn(provider: String): ApiResult<SignInStart> =
        post(listOf("api", "integrations", "start", provider), JsonObject(emptyMap()), JsonObject.serializer(), SignInStart.serializer())

    /** pending / working / done / error / expired. */
    suspend fun signInStatus(state: String): ApiResult<SignInStatus> =
        get(url(listOf("api", "integrations", "pending", state)), SignInStatus.serializer())

    suspend fun saveAppCodes(provider: String, clientId: String, clientSecret: String): ApiResult<Unit> =
        send("PUT", listOf("api", "integrations", "apps", provider), AstraJson.encodeToString(AppCodes.serializer(), AppCodes(clientId.trim(), clientSecret.trim())))

    suspend fun disconnectAccount(id: String): ApiResult<Unit> =
        send("DELETE", listOf("api", "integrations", "accounts", id), null)

    suspend fun devices(): ApiResult<List<DeviceSummary>> =
        getList(url("api/devices"), DeviceSummary.serializer(), listOf("devices", "items"))

    suspend fun activity(limit: Int = 100): ApiResult<ActivityHistory> =
        get(url("api/history").newBuilder().addQueryParameter("limit", limit.toString()).build(), ActivityHistory.serializer())

    // ---- In-app updates (the APKs come from the VPS: the GitHub repo is private) ----

    /** The newest published APK; 404 (= [ApiResult.Kind.NotAvailable]) when nothing is published. */
    suspend fun latestAndroidRelease(): ApiResult<ReleaseManifest> =
        get(url("api/releases/android/latest"), ReleaseManifest.serializer())

    /**
     * Streams the APK [file] into [dest] (overwritten) and returns the bytes written. Only
     * well-formed release names are requested. [onProgress] gets the bytes so far. Verifying
     * size and SHA-256 is the caller's job.
     */
    suspend fun downloadAndroidRelease(file: String, dest: File, onProgress: (Long) -> Unit = {}): ApiResult<Long> {
        if (!com.paar.astra.update.UpdateRules.isValidFileName(file)) return ApiResult.Failure(ApiResult.Kind.BadResponse)
        val request = request(url(listOf("api", "releases", "android", "files", file)), auth = true)
            .header("Accept", APK_MIME)
            .get()
            .build()
        return withContext(Dispatchers.IO) {
            val job = coroutineContext[Job]
            execute(request, auth = true) { response ->
                val body = response.body ?: throw IOException("empty body")
                var total = 0L
                body.byteStream().use { input ->
                    dest.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            if (job?.isActive == false) throw InterruptedIOException("cancelled")
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            total += n
                            onProgress(total)
                        }
                    }
                }
                total
            }
        }
    }

    // ---- Plumbing ----

    private fun url(path: String): HttpUrl = baseUrl.newBuilder().addPathSegments(path).build()

    /** Path segments are individually encoded, so server-supplied ids cannot change the route. */
    private fun url(segments: List<String>): HttpUrl {
        val builder = baseUrl.newBuilder()
        segments.forEach { builder.addPathSegment(it) }
        return builder.build()
    }

    private fun request(url: HttpUrl, auth: Boolean): Request.Builder {
        val builder = Request.Builder().url(url).header("Accept", "application/json")
        if (auth) {
            tokenProvider()?.let { builder.header("Authorization", "Bearer $it") }
        }
        return builder
    }

    private suspend fun <B, T> post(
        path: String,
        body: B,
        bodySerializer: KSerializer<B>,
        responseSerializer: KSerializer<T>?,
        auth: Boolean = true,
    ): ApiResult<T> = post(path.split('/'), body, bodySerializer, responseSerializer, auth)

    @Suppress("UNCHECKED_CAST")
    private suspend fun <B, T> post(
        segments: List<String>,
        body: B,
        bodySerializer: KSerializer<B>,
        responseSerializer: KSerializer<T>?,
        auth: Boolean = true,
    ): ApiResult<T> {
        val json = AstraJson.encodeToString(bodySerializer, body)
        val request = request(url(segments), auth).post(json.toRequestBody(JSON)).build()
        return execute(request, auth) { response ->
            val text = response.body?.string().orEmpty()
            if (responseSerializer == null) Unit as T else AstraJson.decodeFromString(responseSerializer, text)
        }
    }

    private suspend fun send(method: String, segments: List<String>, json: String?): ApiResult<Unit> {
        val request = request(url(segments), auth = true).method(method, json?.toRequestBody(JSON)).build()
        return execute(request, auth = true) { }
    }

    private suspend fun <T> get(url: HttpUrl, serializer: KSerializer<T>): ApiResult<T> {
        val request = request(url, auth = true).get().build()
        return execute(request, auth = true) { AstraJson.decodeFromString(serializer, it.body?.string().orEmpty()) }
    }

    /** Accepts either a bare JSON array or an object wrapping the array under one of [keys]. */
    private suspend fun <T> getList(url: HttpUrl, serializer: KSerializer<T>, keys: List<String>): ApiResult<List<T>> {
        val request = request(url, auth = true).get().build()
        return execute(request, auth = true) { response ->
            val element: JsonElement = AstraJson.parseToJsonElement(response.body?.string().orEmpty())
            val array = when (element) {
                is JsonArray -> element
                is JsonObject -> keys.firstNotNullOfOrNull { element[it] as? JsonArray }
                    ?: element.values.firstOrNull { it is JsonArray } as? JsonArray
                    ?: JsonArray(emptyList())
                else -> JsonArray(emptyList())
            }
            AstraJson.decodeFromJsonElement(ListSerializer(serializer), array)
        }
    }

    private suspend fun <T> execute(request: Request, auth: Boolean, read: (Response) -> T): ApiResult<T> {
        val call = client.newCall(request)
        val outcome: Result<Response> = suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) cont.resume(Result.failure(e))
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) cont.resume(Result.success(response)) else response.close()
                }
            })
        }
        val response = outcome.getOrElse { return diagnose(it, request) }
        return response.use { r ->
            when {
                r.isSuccessful -> try {
                    ApiResult.Ok(read(r))
                } catch (e: IOException) {
                    ApiResult.Failure(ApiResult.Kind.Network)
                } catch (e: IllegalArgumentException) {
                    // kotlinx.serialization errors extend IllegalArgumentException.
                    ApiResult.Failure(ApiResult.Kind.BadResponse, r.code)
                }
                auth && (r.code == 401 || r.code == 403) -> {
                    onUnauthorized()
                    ApiResult.Failure(ApiResult.Kind.Unauthorized, r.code)
                }
                r.code == 404 || r.code == 501 -> ApiResult.Failure(ApiResult.Kind.NotAvailable, r.code, errorDetail(r))
                else -> ApiResult.Failure(ApiResult.Kind.Http, r.code, errorDetail(r))
            }
        }
    }

    /**
     * Turns a failed call into something the owner can fix: no internet, a wrong clock (checked
     * against the server's own time), or an untrusted certificate.
     */
    private suspend fun diagnose(e: Throwable, request: Request): ApiResult.Failure {
        val kind = NetDiagnosis.classify(e)
        if (kind != ApiResult.Kind.ClockWrong && kind != ApiResult.Kind.TlsUntrusted) return ApiResult.Failure(kind)
        val server = withContext(Dispatchers.IO) { NetDiagnosis.serverTime(request.url.host) }
        val device = System.currentTimeMillis()
        return when {
            server != null && NetDiagnosis.clockIsWrong(device, server) ->
                ApiResult.Failure(ApiResult.Kind.ClockWrong, detail = "$device|$server")
            kind == ApiResult.Kind.ClockWrong -> ApiResult.Failure(ApiResult.Kind.ClockWrong, detail = "$device|")
            else -> ApiResult.Failure(ApiResult.Kind.TlsUntrusted, detail = e.javaClass.simpleName)
        }
    }

    /** Pulls a short `error`/`message` string out of an error body, if there is one. */
    private fun errorDetail(response: Response): String? = try {
        val text = response.peekBody(4096).string()
        val obj = AstraJson.parseToJsonElement(text) as? JsonObject
        val value = (obj?.get("error") ?: obj?.get("message")) as? JsonPrimitive
        value?.content?.take(300)
    } catch (e: Exception) {
        null
    }

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
        const val APK_MIME = "application/vnd.android.package-archive"

        /** Long-poll claims wait 25 s server-side, so the read timeout must exceed that. */
        val defaultClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(45, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}
