package com.paar.astra.road

import com.paar.astra.data.ApiResult
import com.paar.astra.data.AstraApi
import kotlinx.serialization.Serializable

/**
 * One position, taken for one road check. The age is measured with the device's monotonic clock:
 * car units often have a wrong date.
 */
@Serializable
data class RoadLocation(
    val lat: Double,
    val lng: Double,
    val ageMs: Long,
    val accuracyM: Double? = null,
    val headingDeg: Double? = null,
    val speedMps: Double? = null,
) {
    /** Never printed by accident (logs, crash reports). */
    override fun toString() = "RoadLocation(hidden)"
}

@Serializable
data class RoadCheckRequest(val lang: String, val focus: String = "all", val location: RoadLocation? = null)

/** [spoken] is the whole answer: composed by the server, uncertainty included. */
@Serializable
data class RoadCheckResponse(val status: String, val spoken: String)

sealed interface RoadFix {
    data class Found(val location: RoadLocation) : RoadFix
    /** Location is switched off in the system settings. */
    data object Off : RoadFix
    /** No fix in time (garage, tunnel), or VOID isn't on the screen. */
    data object None : RoadFix
}

sealed interface RoadOutcome {
    data class Answer(val spoken: String) : RoadOutcome
    data object NeedsPermission : RoadOutcome
    data object LocationOff : RoadOutcome
    data object NoFix : RoadOutcome
    data class Error(val failure: ApiResult.Failure) : RoadOutcome
}

/**
 * The road check: the server is asked first without a location, so while it has no source of road
 * reports the position (and the permission) isn't touched at all. The fix lives only in [run].
 */
class RoadCheck(
    private val api: () -> AstraApi?,
    private val hasPermission: () -> Boolean,
    private val locate: suspend () -> RoadFix,
) {
    suspend fun run(request: RoadCheckRequest): RoadOutcome {
        val client = api() ?: return RoadOutcome.Error(ApiResult.Failure(ApiResult.Kind.Unauthorized))
        val first = when (val r = client.roadCheck(request.copy(location = null))) {
            is ApiResult.Failure -> return RoadOutcome.Error(r)
            is ApiResult.Ok -> r.value
        }
        if (first.status != "need_location") return RoadOutcome.Answer(first.spoken)
        if (!hasPermission()) return RoadOutcome.NeedsPermission
        val fix = when (val f = locate()) {
            is RoadFix.Found -> f.location
            RoadFix.Off -> return RoadOutcome.LocationOff
            RoadFix.None -> return RoadOutcome.NoFix
        }
        return when (val r = client.roadCheck(request.copy(location = fix))) {
            is ApiResult.Failure -> RoadOutcome.Error(r)
            is ApiResult.Ok -> RoadOutcome.Answer(r.value.spoken)
        }
    }
}
