package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/**
 * Happy Eyeballs parallel race for diverse Tor bridge transports.
 * Launches up to `maxParallel` distinct-transport candidates simultaneously; the first one to
 * succeed wins and all losing attempts are cancelled immediately.
 */
internal object TorHappyEyeballsStarter {
    data class RaceResult<T>(
        val candidate: TorBridgeCandidate,
        val value: T
    )

    /** Selects up to [maxParallel] candidates covering distinct transports from the ordered plan. */
    fun selectRaceBatch(candidates: List<TorBridgeCandidate>, maxParallel: Int = 2): List<TorBridgeCandidate> {
        if (candidates.size <= 1 || maxParallel <= 1) return candidates.take(1)
        val picked = mutableListOf<TorBridgeCandidate>()
        val seenTransports = hashSetOf<String>()
        for (candidate in candidates) {
            if (candidate.transport !in seenTransports) {
                picked += candidate
                seenTransports += candidate.transport
                if (picked.size >= maxParallel) break
            }
        }
        return picked.ifEmpty { candidates.take(1) }
    }

    suspend fun <T> race(
        batch: List<TorBridgeCandidate>,
        attempt: suspend (TorBridgeCandidate) -> T,
        cleanupLoser: suspend (T) -> Unit = {}
    ): RaceResult<T> = coroutineScope {
        require(batch.isNotEmpty()) { "Race batch must not be empty" }
        if (batch.size == 1) {
            val single = batch.first()
            return@coroutineScope RaceResult(single, attempt(single))
        }
        val outcomes = Channel<Result<RaceResult<T>>>(capacity = batch.size)
        val jobs = batch.map { candidate ->
            launch(Dispatchers.IO) {
                val res = try {
                    Result.success(RaceResult(candidate, attempt(candidate)))
                } catch (c: CancellationException) {
                    throw c
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                val sent = outcomes.trySend(res)
                if (!sent.isSuccess && res.isSuccess) {
                    res.getOrNull()?.value?.let { runCatching { cleanupLoser(it) } }
                }
            }
        }
        var lastFailure: Throwable? = null
        var winner: RaceResult<T>? = null
        try {
            for (i in batch.indices) {
                val next = outcomes.receive()
                val ok = next.getOrNull()
                if (ok != null) {
                    winner = ok
                    break
                } else {
                    lastFailure = next.exceptionOrNull()
                }
            }
        } finally {
            jobs.forEach { it.cancel() }
            outcomes.close()
            while (true) {
                val leftover = outcomes.tryReceive().getOrNull() ?: break
                leftover.getOrNull()?.value?.let { value ->
                    if (winner == null || value !== winner?.value) {
                        runCatching { cleanupLoser(value) }
                    }
                }
            }
        }
        winner ?: throw (lastFailure ?: IllegalStateException("All parallel Tor bridge attempts failed"))
    }
}
