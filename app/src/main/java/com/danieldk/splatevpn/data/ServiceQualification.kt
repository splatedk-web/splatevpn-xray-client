package com.danieldk.splatevpn.data

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap

enum class ServiceVerdict { PASSED, REJECTED, TIMEOUT, IO_ERROR }

internal fun serviceBudgetMs(count: Int) = 14_000L * ((count + 1) / 2)

private class GoalFailed : Exception(null, null, false, false)

// Only two checks per verified tunnel. A failed requirement cancels sibling calls.
internal suspend fun checkServices(
    goals: Set<BalancerGoal>,
    check: suspend (BalancerGoal) -> Boolean?
): Map<BalancerGoal, ServiceVerdict> {
    val results = ConcurrentHashMap<BalancerGoal, ServiceVerdict>()
    val lanes = Semaphore(2)
    try {
        coroutineScope {
            goals.sortedBy { it.ordinal }.map { goal ->
                async {
                    lanes.withPermit {
                        val verdict = try {
                            when (withTimeoutOrNull(14_000) { check(goal) }) {
                                true -> ServiceVerdict.PASSED
                                false -> ServiceVerdict.REJECTED
                                null -> ServiceVerdict.TIMEOUT
                            }
                        } catch (wifi: WifiRequiredException) {
                            throw wifi
                        } catch (_: InterruptedIOException) {
                            ServiceVerdict.TIMEOUT
                        } catch (_: IOException) {
                            ServiceVerdict.IO_ERROR
                        }
                        results[goal] = verdict
                        if (verdict != ServiceVerdict.PASSED) throw GoalFailed()
                    }
                }
            }.awaitAll()
        }
    } catch (_: GoalFailed) {
        // Keep only completed checks. Untested goals must never count as passed.
    }
    return results.toMap()
}

internal data class ServiceProgress(
    val goals: Set<BalancerGoal>,
    val checked: Int = 0,
    val matched: Int = 0,
    val failures: Map<Pair<BalancerGoal, ServiceVerdict>, Int> = emptyMap()
)

// Propagate only through this search. Background and manual probes cannot update its counters.
internal class ServiceSearch(
    private val goals: Set<BalancerGoal>,
    private val progress: MutableStateFlow<ServiceProgress?>
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<ServiceSearch>
    private val outcomes = mutableMapOf<String, Pair<BalancerGoal, ServiceVerdict>?>()

    private val failures = mutableMapOf<Pair<BalancerGoal, ServiceVerdict>, Int>()
    private var matched = 0

    @Synchronized fun record(id: String, result: CandidateMeasurement) {
        if (goals.isEmpty() || result.goals != goals) return
        if (id in outcomes) {
            val previous = outcomes[id]
            if (previous == null) matched-- else {
                val count = failures.getValue(previous) - 1
                if (count == 0) failures.remove(previous) else failures[previous] = count
            }
        }
        val failure = result.serviceFailure
        outcomes[id] = failure
        if (failure == null) matched++ else failures[failure] = failures.getOrDefault(failure, 0) + 1
        progress.value = ServiceProgress(goals, outcomes.size, matched, failures.toMap())
    }

    @Synchronized fun rejected(id: String) = outcomes[id]?.second == ServiceVerdict.REJECTED
}
