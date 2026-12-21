package com.danieldk.splatevpn.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ServerProbeBatchTest {
    @Test fun adaptiveProbeHasTimeForBothCoreStartupsAndBothHttpAttempts() {
        assertEquals(8500L, realDelayOperationBudget(6000, false))
        assertEquals(13000L, realDelayOperationBudget(6000, true))
        assertEquals(15000L, realDelayOperationBudget(8000, true))
        assertEquals(12000L, realDelayOperationBudget(6000, false, requirePayload = true))
        assertEquals(14300L, realDelayOperationBudget(3800, true, requirePayload = true))
    }

    @Test fun verifiedDelayGivesPayloadItsOwnBudgetInsteadOfSubtractingSmallRtt() = runBlocking {
        val observedBudgets = mutableListOf<Int>()
        val outcome = measureVerifiedTunnelDelay(
            timeoutMs = 3800,
            requirePayload = true,
            measureSmall = { budget ->
                observedBudgets += budget
                2100L
            },
            verifyPayload = { budget ->
                observedBudgets += budget
                true
            }
        )
        assertEquals(listOf(3800, 3500), observedBudgets)
        assertEquals(VerifiedDelayOutcome(2100L, smallResponsePassed = true), outcome)

        var payloadCalls = 0
        val fastUiPing = measureVerifiedTunnelDelay(
            timeoutMs = 4000,
            requirePayload = false,
            measureSmall = { 145L },
            verifyPayload = { payloadCalls++; false }
        )
        assertEquals(0, payloadCalls)
        assertEquals(VerifiedDelayOutcome(145L, smallResponsePassed = true), fastUiPing)
    }

    @Test fun adaptiveTlsFragmentRetryIsSkippedWhen204SucceededButPayloadFailed() = runBlocking {
        var adaptiveAttempts = 0
        val cutoff = runAdaptiveProbe(
            adaptive = true,
            primary = { VerifiedDelayOutcome(-1L, smallResponsePassed = true) },
            retryAdaptive = {
                adaptiveAttempts++
                VerifiedDelayOutcome(120L, smallResponsePassed = true)
            }
        )
        assertEquals(0, adaptiveAttempts)
        assertEquals(VerifiedDelayOutcome(-1L, smallResponsePassed = true), cutoff)

        val recovered = runAdaptiveProbe(
            adaptive = true,
            primary = { VerifiedDelayOutcome(-1L, smallResponsePassed = false) },
            retryAdaptive = {
                adaptiveAttempts++
                VerifiedDelayOutcome(180L, smallResponsePassed = true)
            }
        )
        assertEquals(1, adaptiveAttempts)
        assertEquals(VerifiedDelayOutcome(180L, smallResponsePassed = true), recovered)
    }
    @Test fun connectedBulkLeavesTwoSlotsForBalancer() = runBlocking {
        val batch = ServerProbeBatch { true }
        val gate = ServerProbeGate()
        val active = AtomicInteger()
        val bulkReady = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val bulk = launch {
            batch.measure((1..40).toList()) {
                gate.measure(5000) {
                    if (active.incrementAndGet() == 4) bulkReady.complete(Unit)
                    try { release.await(); 1L } finally { active.decrementAndGet() }
                }
            }
        }
        withTimeout(2000) { bulkReady.await() }
        val balancerReady = CompletableDeferred<Unit>()
        val balancing = List(2) {
            async {
                gate.measure(5000) {
                    if (active.incrementAndGet() == 6) balancerReady.complete(Unit)
                    try { release.await(); 1L } finally { active.decrementAndGet() }
                }
            }
        }
        withTimeout(2000) { balancerReady.await() }
        assertEquals(6, active.get())
        release.complete(Unit)
        balancing.forEach { assertEquals(1L, it.await()) }
        bulk.join()
        assertEquals(0, active.get())
    }

    @Test fun queueWaitDoesNotMarkAnUntestedServerUnreachable() = runBlocking {
        val gate = ServerProbeGate(parallelism = 1)
        val occupied = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = async { gate.measure(5000) { occupied.complete(Unit); release.await(); 1L } }
        occupied.await()
        val queued = async(start = CoroutineStart.UNDISPATCHED) { gate.measure(20) { 7L } }
        delay(100)
        assertFalse(queued.isCompleted)
        release.complete(Unit)
        assertEquals(1L, first.await())
        assertEquals(7L, queued.await())
    }

    @Test fun timedOutAndCancelledProbesReleaseTheirSlots() = runBlocking {
        val gate = ServerProbeGate(parallelism = 1)
        assertEquals(-1L, gate.measure(20) { awaitCancellation() })
        val started = CompletableDeferred<Unit>()
        val cancelled = launch { gate.measure(5000) { started.complete(Unit); awaitCancellation() } }
        started.await()
        cancelled.cancelAndJoin()
        assertEquals(9L, withTimeout(1000) { gate.measure(20) { 9L } })
    }

    @Test fun fortyServersUseSixSlotsAndCompleteExactlyOnce() = runBlocking {
        val batch = ServerProbeBatch()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val firstWave = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val visited = mutableListOf<Int>()
        val progress = mutableListOf<Int>()
        val job = async {
            batch.measure((1..40).toList(), { done, total ->
                assertEquals(40, total)
                progress.add(done)
            }) { node ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                if (count == 6) firstWave.complete(Unit)
                try {
                    release.await()
                    delay(1)
                    visited.add(node)
                } finally { active.decrementAndGet() }
            }
        }
        withTimeout(2000) { firstWave.await() }
        assertEquals(6, active.get())
        release.complete(Unit)
        assertEquals(40, withTimeout(2000) { job.await() })
        assertEquals(6, peak.get())
        assertEquals((1..40).toList(), visited.sorted())
        assertEquals((1..40).toList(), progress)
    }

    @Test fun concurrentBatchesShareSixSlotsAndCancellationReleasesThem() = runBlocking {
        val batch = ServerProbeBatch()
        val active = AtomicInteger()
        val firstWave = CompletableDeferred<Unit>()
        val jobs = List(2) {
            launch {
                batch.measure((1..40).toList()) {
                    val count = active.incrementAndGet()
                    assertTrue(count <= 6)
                    if (count == 6) firstWave.complete(Unit)
                    try { awaitCancellation() } finally { active.decrementAndGet() }
                }
            }
        }
        withTimeout(2000) { firstWave.await() }
        jobs.forEach { it.cancelAndJoin() }
        assertEquals(0, active.get())
        val completed = AtomicInteger()
        assertEquals(40, withTimeout(2000) {
            batch.measure((1..40).toList()) { completed.incrementAndGet() }
        })
        assertEquals(40, completed.get())
    }

    @Test fun highConcurrencyBatchAndAntiDpiCapReachMaxParallelism() = runBlocking {
        assertEquals(MAX_PING_CONCURRENCY, ANTI_DPI_PING_PARALLELISM)
        val batch = ServerProbeBatch(maxParallelism = { MAX_PING_CONCURRENCY })
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val fullWave = CompletableDeferred<Unit>()
        val job = async {
            batch.measure((1..24).toList()) {
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                if (count == MAX_PING_CONCURRENCY) fullWave.complete(Unit)
                try { release.await() } finally { active.decrementAndGet() }
            }
        }
        withTimeout(2000) { fullWave.await() }
        release.complete(Unit)
        assertEquals(24, withTimeout(2000) { job.await() })
        assertEquals(MAX_PING_CONCURRENCY, peak.get())
    }

    @Test fun tenThousandServersUseBoundedWorkerPoolWithoutCoroutineExplosion() = runBlocking {
        val batch = ServerProbeBatch(maxParallelism = { 8 })
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val visited = AtomicInteger()
        val total = 10_000
        val count = withTimeout(5_000) {
            batch.measure((1..total).toList()) {
                val cur = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, cur) }
                visited.incrementAndGet()
                active.decrementAndGet()
            }
        }
        assertEquals(total, count)
        assertEquals(total, visited.get())
        assertTrue("Peak concurrency ${peak.get()} must not exceed 8", peak.get() <= 8)
    }

    @Test fun singleServerFailureDoesNotAbortOrCrashRemainingBatch() = runBlocking {
        val batch = ServerProbeBatch(maxParallelism = { 4 })
        val succeeded = AtomicInteger()
        val progress = AtomicInteger()
        val count = batch.measure((1..20).toList(), { _, _ -> progress.incrementAndGet() }) { id ->
            if (id == 7 || id == 13) throw IllegalStateException("simulated node error")
            succeeded.incrementAndGet()
        }
        assertEquals(20, count)
        assertEquals(18, succeeded.get())
        assertEquals(20, progress.get())
    }

    @Test fun batchRealDelayLayoutRespectsConfiguredConcurrencyAndCaps() {
        assertEquals(6 to 1, ServerProbeRepository.batchRealDelayLayout(6, isLocalSocks = false, vpnActive = false))
        assertEquals(2 to 1, ServerProbeRepository.batchRealDelayLayout(2, isLocalSocks = false, vpnActive = false))
        assertEquals(8 to 1, ServerProbeRepository.batchRealDelayLayout(8, isLocalSocks = false, vpnActive = false))
        assertEquals(6 to 2, ServerProbeRepository.batchRealDelayLayout(12, isLocalSocks = false, vpnActive = false))
        assertEquals(8 to 2, ServerProbeRepository.batchRealDelayLayout(16, isLocalSocks = false, vpnActive = false))
        assertEquals(4 to 1, ServerProbeRepository.batchRealDelayLayout(16, isLocalSocks = true, vpnActive = false))
        assertEquals(2 to 1, ServerProbeRepository.batchRealDelayLayout(2, isLocalSocks = true, vpnActive = false))
        assertEquals(6 to 1, ServerProbeRepository.batchRealDelayLayout(16, isLocalSocks = false, vpnActive = true))
        assertEquals(3 to 2, ServerProbeRepository.batchRealDelayLayout(6, isLocalSocks = false, vpnActive = false, isTv = true))
    }
}
