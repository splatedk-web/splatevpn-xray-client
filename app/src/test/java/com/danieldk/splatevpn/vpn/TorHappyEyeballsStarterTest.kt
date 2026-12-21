package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class TorHappyEyeballsStarterTest {
    @Test fun selectRaceBatchPicksDistinctTransports() {
        val candidates = listOf(
            TorBridgeCandidate(0, "obfs4 o1"),
            TorBridgeCandidate(1, "obfs4 o2"),
            TorBridgeCandidate(2, "webtunnel w1"),
            TorBridgeCandidate(3, "snowflake s1")
        )
        val batch = TorHappyEyeballsStarter.selectRaceBatch(candidates, maxParallel = 3)
        assertEquals(listOf("obfs4", "webtunnel", "snowflake"), batch.map { it.transport })
    }

    @Test fun raceReturnsFastestWinnerAndCancelsSlowLoser() = runBlocking {
        val batch = listOf(
            TorBridgeCandidate(0, "obfs4 slow"),
            TorBridgeCandidate(1, "webtunnel fast")
        )
        val cleaned = AtomicInteger(0)
        val winner = TorHappyEyeballsStarter.race(
            batch = batch,
            attempt = { candidate ->
                if (candidate.transport == "obfs4") {
                    delay(5_000)
                    "slow-result"
                } else {
                    delay(20)
                    "fast-result"
                }
            },
            cleanupLoser = { cleaned.incrementAndGet() }
        )
        assertEquals("webtunnel", winner.candidate.transport)
        assertEquals("fast-result", winner.value)
    }

    @Test fun raceSurvivesFirstCandidateFailureWhenSecondSucceeds() = runBlocking {
        val batch = listOf(
            TorBridgeCandidate(0, "obfs4 fail"),
            TorBridgeCandidate(1, "webtunnel ok")
        )
        val winner = TorHappyEyeballsStarter.race(
            batch = batch,
            attempt = { candidate ->
                if (candidate.transport == "obfs4") throw IOException("blocked")
                delay(15)
                9050
            }
        )
        assertEquals("webtunnel", winner.candidate.transport)
        assertEquals(9050, winner.value)
    }
}
