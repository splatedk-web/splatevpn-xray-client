package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import net.freehaven.tor.control.RawEventListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/**
 * Lock-free swappable proxy registered once on a [net.freehaven.tor.control.TorControlConnection]
 * before `SETEVENTS` starts, allowing warm-handoff ownership transfer without mutating jtorctl's
 * unsynchronized listener list from another thread.
 */
internal class TorControlEventRelay(initial: RawEventListener? = null) : RawEventListener {
    private val target = AtomicReference(initial)

    fun rebind(listener: RawEventListener?) {
        target.set(listener)
    }

    override fun onEvent(keyword: String?, data: String?) {
        target.get()?.onEvent(keyword, data)
    }
}

data class TorBandwidthSample(
    val bytesReadPerSec: Long = 0L,
    val bytesWrittenPerSec: Long = 0L,
    val timestampMs: Long = 0L
)

data class TorOrConnEvent(
    val status: String,
    val target: String,
    val timestampMs: Long = System.nanoTime() / 1_000_000L
)

data class TorCircuitInfo(
    val id: String,
    val status: String,
    val path: List<String>
)

/**
 * Event-driven listener over Tor's ControlPort (`SETEVENTS STATUS_CLIENT CIRC ORCONN BW`).
 * Replaces tight polling loops and feeds bootstrap progress, ORCONN health, circuit state,
 * and passive bandwidth telemetry into the runtime.
 */
internal class TorControlEventStream(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) : RawEventListener {

    private val _bootstrapEvents = MutableSharedFlow<TorBootstrapStatus>(
        replay = 1,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val bootstrapEvents: SharedFlow<TorBootstrapStatus> = _bootstrapEvents.asSharedFlow()

    private val _circuitEstablished = MutableStateFlow(false)
    val circuitEstablished: StateFlow<Boolean> = _circuitEstablished.asStateFlow()

    private val _bandwidth = MutableStateFlow(TorBandwidthSample())
    val bandwidth: StateFlow<TorBandwidthSample> = _bandwidth.asStateFlow()

    private val _orConnEvents = MutableSharedFlow<TorOrConnEvent>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val orConnEvents: SharedFlow<TorOrConnEvent> = _orConnEvents.asSharedFlow()

    private val circuits = ConcurrentHashMap<String, TorCircuitInfo>()
    private val _activeCircuits = MutableStateFlow<List<TorCircuitInfo>>(emptyList())
    val activeCircuits: StateFlow<List<TorCircuitInfo>> = _activeCircuits.asStateFlow()

    @Volatile
    var lastOrConnConnectedAtMs: Long = 0L
        private set

    @Volatile
    var lastOrConnFailureAtMs: Long = 0L
        private set

    override fun onEvent(keyword: String?, data: String?) {
        val type = keyword?.trim()?.uppercase() ?: return
        val payload = data.orEmpty()
        when (type) {
            "CIRC" -> {
                val tokens = payload.trim().split(WHITESPACE).filter { it.isNotEmpty() }
                if (tokens.size < 2) return
                val circId = tokens[0]
                val status = tokens[1]
                val path = if (status.equals("LAUNCHED", ignoreCase = true) || tokens.size < 3 || tokens[2].contains('=')) {
                    ""
                } else {
                    tokens[2]
                }
                circuitStatus(status = status, circID = circId, path = path)
            }
            "ORCONN" -> {
                val tokens = payload.trim().split(WHITESPACE).filter { it.isNotEmpty() }
                if (tokens.size < 2) return
                orConnStatus(status = tokens[1], orName = tokens[0])
            }
            "BW" -> {
                val tokens = payload.trim().split(WHITESPACE).filter { it.isNotEmpty() }
                if (tokens.size < 2) return
                val read = tokens[0].toLongOrNull() ?: return
                val written = tokens[1].toLongOrNull() ?: return
                bandwidthUsed(read, written)
            }
            "STATUS_CLIENT" -> if (payload.isNotBlank()) handleStatusClient(payload)
        }
    }

    internal fun circuitStatus(status: String?, circID: String?, path: String?) {
        val id = circID?.takeIf { it.isNotBlank() } ?: return
        val normalizedStatus = status?.uppercase().orEmpty()
        if (normalizedStatus == "CLOSED" || normalizedStatus == "FAILED") {
            circuits.remove(id)
        } else {
            val hops = path.orEmpty()
                .split(',')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            circuits[id] = TorCircuitInfo(id = id, status = normalizedStatus, path = hops)
            if (normalizedStatus == "BUILT") {
                _circuitEstablished.value = true
            }
        }
        _activeCircuits.value = circuits.values.toList()
    }

    internal fun orConnStatus(status: String?, orName: String?) {
        val normalized = status?.uppercase().orEmpty()
        if (normalized.isEmpty()) return
        val now = clockMs()
        if (normalized == "CONNECTED") {
            lastOrConnConnectedAtMs = now
        } else if (normalized == "FAILED" || normalized == "CLOSED") {
            lastOrConnFailureAtMs = now
        }
        // Redact raw relay/bridge address before emitting to observers.
        val redactedTarget = if (orName.isNullOrBlank()) "or" else "or#${orName.hashCode().toUInt().toString(16)}"
        _orConnEvents.tryEmit(TorOrConnEvent(status = normalized, target = redactedTarget, timestampMs = now))
    }

    internal fun bandwidthUsed(read: Long, written: Long) {
        _bandwidth.value = TorBandwidthSample(
            bytesReadPerSec = read.coerceAtLeast(0L),
            bytesWrittenPerSec = written.coerceAtLeast(0L),
            timestampMs = clockMs()
        )
    }

    internal fun handleStatusClient(raw: String) {
        TorBootstrapStatus.parse(raw)?.let { status ->
            _bootstrapEvents.tryEmit(status)
            if (status.progress >= 100 && status.stage == TorBootstrapStage.READY) {
                _circuitEstablished.value = true
            }
            return
        }
        val tokens = raw.trim().split(WHITESPACE)
        val action = tokens.getOrNull(1)?.uppercase() ?: return
        when (action) {
            "CIRCUIT_ESTABLISHED" -> _circuitEstablished.value = true
            "CIRCUIT_NOT_ESTABLISHED" -> _circuitEstablished.value = false
        }
    }

    fun reset() {
        circuits.clear()
        _activeCircuits.value = emptyList()
        _circuitEstablished.value = false
        _bandwidth.value = TorBandwidthSample()
        lastOrConnConnectedAtMs = 0L
        lastOrConnFailureAtMs = 0L
    }

    companion object {
        private val WHITESPACE = Regex("\\s+")
        val SUBSCRIBED_EVENTS = listOf("STATUS_CLIENT", "CIRC", "ORCONN", "BW")
    }
}
