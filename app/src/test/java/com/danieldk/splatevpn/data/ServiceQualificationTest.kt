package com.danieldk.splatevpn.data

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class ServiceQualificationTest {
    private val goals = setOf(BalancerGoal.TELEGRAM, BalancerGoal.YOUTUBE, BalancerGoal.WHATSAPP)

    @Test fun allThreeRequiredWithOnlyTwoConcurrentChecks() = runBlocking {
        var active = 0
        var peak = 0
        val results = checkServices(goals) {
            peak = maxOf(peak, ++active)
            yield()
            active--
            true
        }
        assertEquals(2, peak)
        assertEquals(goals.associateWith { ServiceVerdict.PASSED }, results)
        assertEquals(28000L, serviceBudgetMs(goals.size))
        assertTrue(checkServices(emptySet()) { error("general must skip checks") }.isEmpty())
    }

    @Test fun rejectedRequirementCancelsSlowSibling() = runBlocking {
        val started = CompletableDeferred<Unit>()
        var closed = false
        val results = withTimeout(2000) {
            checkServices(goals) {
                if (it == BalancerGoal.TELEGRAM) {
                    started.await()
                    false
                } else {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { closed = true }
                }
            }
        }
        assertTrue(closed)
        assertEquals(ServiceVerdict.REJECTED, results[BalancerGoal.TELEGRAM])
        assertFalse(results.values.contains(ServiceVerdict.PASSED))
    }

    @Test fun timeoutAndIoRemainDistinctFromRejection() = runBlocking {
        val goal = BalancerGoal.WHATSAPP
        assertEquals(ServiceVerdict.TIMEOUT, checkServices(setOf(goal)) { null }[goal])
        assertEquals(ServiceVerdict.IO_ERROR, checkServices(setOf(goal)) { throw IOException() }[goal])
        assertEquals(ServiceVerdict.REJECTED, checkServices(setOf(goal)) { false }[goal])
    }

    @Test fun progressCountsUniqueServersAndRetriesTransientErrors() {
        val state = kotlinx.coroutines.flow.MutableStateFlow<ServiceProgress?>(null)
        val session = ServiceSearch(goals, state)
        val node = ServerNode("a", "fixture", "vless", "192.0.2.1", 443, uuid = "fixture")
        val ok = CandidateMeasurement(node, 1L, emptyList(), 100L, goals, true)
        val failed = ok.copy(qualified = false, passedGoals = emptySet(),
            serviceFailure = BalancerGoal.WHATSAPP to ServiceVerdict.TIMEOUT)
        session.record("a", failed)
        assertFalse(session.rejected("a"))
        session.record("a", ok)
        session.record("b", failed.copy(serviceFailure = BalancerGoal.YOUTUBE to ServiceVerdict.REJECTED))
        assertTrue(session.rejected("b"))
        assertEquals(2, state.value?.checked)
        assertEquals(1, state.value?.matched)
        assertEquals(mapOf((BalancerGoal.YOUTUBE to ServiceVerdict.REJECTED) to 1), state.value?.failures)
    }

    @Test fun wifiPolicyAndCancellationPropagate() = runBlocking {
        assertTrue(runCatching { checkServices(goals) { throw WifiRequiredException() } }.exceptionOrNull() is WifiRequiredException)
        assertTrue(runCatching { checkServices(goals) { throw CancellationException() } }.exceptionOrNull() is CancellationException)
    }
}
