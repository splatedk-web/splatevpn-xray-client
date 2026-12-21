package com.danieldk.splatevpn.data

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.atomic.AtomicInteger

data class ServerPingSummary(val checked: Int, val available: Int)

/** Parallelism bounds for user-initiated bulk pings (UI). */
internal const val MIN_PING_CONCURRENCY = 2
internal const val REAL_DELAY_PARALLELISM = 6
internal const val MAX_PING_CONCURRENCY = 16
/** Dedicated slots for the balancer — isolated from bulk UI pings so auto-select is never starved. */
internal const val BALANCER_PROBE_PARALLELISM = 6

/** Core startups, small HTTP check, optional payload proof, and optional adaptive TLS-fragment retry belong to this operation. */
internal fun realDelayOperationBudget(
    timeoutMs: Int,
    adaptive: Boolean,
    requirePayload: Boolean = false
): Long =
    timeoutMs.toLong() + 2500L +
        (if (requirePayload) minOf(timeoutMs, 3500).toLong() else 0L) +
        if (adaptive) minOf(timeoutMs, 2000).toLong() + 2500L else 0L

/**
 * Share slots across batches; wait outside each individual probe's timeout.
 * UI-initiated bulk pings respect [maxParallelism] (2..16); the balancer gets its own pool via
 * [BalancerProbeGate] so they never compete for the same semaphore permits.
 */
internal class ServerProbeBatch(
    private val maxParallelism: () -> Int = { REAL_DELAY_PARALLELISM },
    private val reserveForBalancer: () -> Boolean = { false }
) {
    private val globalCap = Semaphore(MAX_PING_CONCURRENCY)
    private var sharedLimit: Int = -1
    private var sharedSlots: Semaphore = Semaphore(REAL_DELAY_PARALLELISM)
    private var sharedConnectedLimit: Int = -1
    private var sharedConnectedSlots: Semaphore = Semaphore((REAL_DELAY_PARALLELISM - 2).coerceAtLeast(1))

    @Synchronized
    private fun acquireSharedSlots(requested: Int): Pair<Semaphore, Semaphore> {
        if (sharedLimit != requested) {
            sharedLimit = requested
            sharedSlots = Semaphore(requested)
        }
        val connectedLimit = (requested - 2).coerceAtLeast(1)
        if (sharedConnectedLimit != connectedLimit) {
            sharedConnectedLimit = connectedLimit
            sharedConnectedSlots = Semaphore(connectedLimit)
        }
        return sharedSlots to sharedConnectedSlots
    }

    suspend fun <T> measure(
        servers: List<T>,
        onProgress: (Int, Int) -> Unit = { _, _ -> },
        probe: suspend (T) -> Unit
    ): Int = coroutineScope {
        if (servers.isEmpty()) return@coroutineScope 0
        val requested = maxParallelism().coerceIn(MIN_PING_CONCURRENCY, MAX_PING_CONCURRENCY)
        val (batchSlots, connectedSlots) = acquireSharedSlots(requested)
        val completed = AtomicInteger()
        val next = AtomicInteger()
        val workers = minOf(requested, servers.size)
        repeat(workers) {
            launch {
                while (true) {
                    val idx = next.getAndIncrement()
                    if (idx >= servers.size) break
                    val server = servers[idx]
                    try {
                        globalCap.withPermit {
                            batchSlots.withPermit {
                                if (reserveForBalancer()) connectedSlots.withPermit { probe(server) }
                                else probe(server)
                            }
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: WifiRequiredException) {
                        throw e
                    } catch (_: Exception) {
                        // Isolate single-server probe failures so one bad node never crashes bulk ping.
                    } finally {
                        // Always increment so the progress bar completes even on exception.
                        onProgress(completed.incrementAndGet(), servers.size)
                    }
                }
            }
        }
        servers.size
    }
}

/** Queue time says nothing about a server's reachability and must not consume its test budget. */
internal class ServerProbeGate(parallelism: Int = REAL_DELAY_PARALLELISM) {
    private val slots = Semaphore(parallelism)

    suspend fun measure(timeoutMs: Long, probe: suspend () -> Long): Long = slots.withPermit {
        withTimeoutOrNull(timeoutMs) { probe() } ?: -1L
    }

    suspend fun <T> withSlot(timeoutMs: Long, probe: suspend () -> T): T? = slots.withPermit {
        withTimeoutOrNull(timeoutMs) { probe() }
    }

    suspend fun <T> withPermit(block: suspend () -> T): T = slots.withPermit { block() }
}

/**
 * High-priority probe gate for the auto-balancer.
 * Uses a separate pool of [BALANCER_PROBE_PARALLELISM] permits that are never shared with
 * bulk UI pings, ensuring auto-select always has capacity even during mass ping operations.
 */
internal class BalancerProbeGate {
    private val slots = Semaphore(BALANCER_PROBE_PARALLELISM)

    suspend fun measure(timeoutMs: Long, probe: suspend () -> Long): Long = slots.withPermit {
        withTimeoutOrNull(timeoutMs) { probe() } ?: -1L
    }

    suspend fun <T> withSlot(timeoutMs: Long, probe: suspend () -> T): T? = slots.withPermit {
        withTimeoutOrNull(timeoutMs) { probe() }
    }

    suspend fun <T> withPermit(block: suspend () -> T): T = slots.withPermit { block() }
}
