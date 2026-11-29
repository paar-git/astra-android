package com.paar.astra.data

import kotlinx.coroutines.delay
import java.util.Locale

/** Result of asking Astra something and waiting for her answer. */
sealed interface RunOutcome {
    data class Reply(val text: String) : RunOutcome
    data class Failed(val error: String?) : RunOutcome
    data object Cancelled : RunOutcome
    data object TimedOut : RunOutcome
    data class Error(val failure: ApiResult.Failure) : RunOutcome
}

object Sources {
    const val ANDROID = "android"
    const val ANDROID_AUTO = "android_auto"
    const val CAR_UNIT = "car_unit"

    /** The run source: the car's own head unit wins over Android Auto projection. */
    fun forRun(carUnit: Boolean, androidAuto: Boolean): String = when {
        carUnit -> CAR_UNIT
        androidAuto -> ANDROID_AUTO
        else -> ANDROID
    }
}

/** Creates an assistant run and polls it every second until it settles. */
class Assistant(private val api: () -> AstraApi?) {

    suspend fun ask(
        text: String,
        source: String,
        inCar: Boolean,
        timeoutMs: Long = 180_000,
        pollMs: Long = 1_000,
        onRunId: (String) -> Unit = {},
    ): RunOutcome {
        val client = api() ?: return RunOutcome.Error(ApiResult.Failure(ApiResult.Kind.Unauthorized))
        val context = RunContext(source = source, inCar = inCar, locale = Locale.getDefault().toLanguageTag())
        val runId = when (val created = client.createRun(text, context)) {
            is ApiResult.Ok -> created.value.runId
            is ApiResult.Failure -> return RunOutcome.Error(created)
        }
        onRunId(runId)
        val deadline = System.currentTimeMillis() + timeoutMs
        var networkErrors = 0
        while (System.currentTimeMillis() < deadline) {
            delay(pollMs)
            when (val status = client.getRun(runId)) {
                is ApiResult.Ok -> {
                    networkErrors = 0
                    when (status.value.status) {
                        "completed" -> return RunOutcome.Reply(status.value.reply.orEmpty())
                        "failed" -> return RunOutcome.Failed(status.value.error)
                        "cancelled" -> return RunOutcome.Cancelled
                    }
                }
                is ApiResult.Failure -> {
                    // A dropped connection mid-run is retried; anything else ends the wait.
                    if (status.kind != ApiResult.Kind.Network || ++networkErrors > 10) return RunOutcome.Error(status)
                }
            }
        }
        client.stopRun(runId)
        return RunOutcome.TimedOut
    }
}
