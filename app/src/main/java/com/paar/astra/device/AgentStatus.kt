package com.paar.astra.device

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Live state of the device link, shown in the UI and the service notification. */
data class AgentState(
    val running: Boolean = false,
    val online: Boolean = false,
    val lastSync: Long? = null,
    /** VPS reports the emergency stop is active: no phone actions run. */
    val emergencyStopped: Boolean = false,
    /** Some device endpoint isn't deployed on the VPS yet (404/501). */
    val endpointMissing: Boolean = false,
    val currentTool: String? = null,
)

object AgentStatus {
    private val _state = MutableStateFlow(AgentState())
    val state: StateFlow<AgentState> = _state.asStateFlow()

    fun update(block: (AgentState) -> AgentState) = _state.update(block)
    fun reset() { _state.value = AgentState() }
}

/** Exponential backoff for offline/erroring loops: 20 s, 40 s, 80 s ... capped at 5 minutes. */
class Backoff(private val baseMs: Long = 20_000, private val maxMs: Long = 300_000) {
    private var attempt = 0

    fun next(): Long {
        val delay = (baseMs shl attempt.coerceAtMost(10)).coerceAtMost(maxMs)
        attempt++
        return delay
    }

    fun reset() { attempt = 0 }
}
