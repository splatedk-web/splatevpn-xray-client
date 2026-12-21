package com.danieldk.splatevpn.data

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class UpdateReleaseCheckTest {
    private val mirror = UpdateFilePolicy.PRIMARY_RELEASE_API_URL
    private val github = UpdateFilePolicy.FALLBACK_GITHUB_RELEASE_API_URL
    private val available = UpdateCheckResult.Available(
        UpdateInfo("1.3.5", "", "https://example.org/update.apk", "https://example.org/")
    )

    @Test fun healthyMirrorSkipsGithub() = runBlocking {
        val contacted = mutableListOf<String>()
        val result = checkReleaseSources { contacted.add(it); UpdateCheckResult.UpToDate }
        assertEquals(UpdateCheckResult.UpToDate, result)
        assertEquals(listOf(mirror), contacted)
    }

    @Test fun failedMirrorStartsGithubWithoutWaitingForDelay() = runBlocking {
        val result = checkReleaseSources(fallbackDelayMs = 10_000, deadlineMs = 1_000) {
            if (it == mirror) UpdateCheckResult.Failed else available
        }
        assertEquals(available, result)
    }

    @Test fun stalledMirrorIsCancelledWhenGithubWins() = runBlocking {
        val closed = CompletableDeferred<Unit>()
        val result = checkReleaseSources(fallbackDelayMs = 30, deadlineMs = 1_000) {
            if (it == mirror) try { awaitCancellation() } finally { closed.complete(Unit) }
            available
        }
        assertEquals(available, result)
        assertTrue(closed.isCompleted)
    }

    @Test fun failedGithubDoesNotHideSlowMirror() = runBlocking {
        val fallbackStarted = CompletableDeferred<Unit>()
        val result = checkReleaseSources(fallbackDelayMs = 30, deadlineMs = 1_000) {
            if (it == github) {
                fallbackStarted.complete(Unit)
                UpdateCheckResult.Failed
            } else {
                fallbackStarted.await()
                available
            }
        }
        assertEquals(available, result)
    }

    @Test fun deadlineCancelsBothStalledRequests() = runBlocking {
        val closed = mutableSetOf<String>()
        val result = checkReleaseSources(fallbackDelayMs = 20, deadlineMs = 300) {
            try { awaitCancellation() } finally { closed.add(it) }
        }
        assertEquals(UpdateCheckResult.Failed, result)
        assertEquals(setOf(mirror, github), closed)
    }

    @Test fun externalCancellationStopsBothRequests() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val closed = mutableSetOf<String>()
        val job = async {
            checkReleaseSources(fallbackDelayMs = 20) {
                if (it == github) started.complete(Unit)
                try { awaitCancellation() } finally { closed.add(it) }
            }
        }
        withTimeout(2_000) { started.await() }
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(setOf(mirror, github), closed)
    }

    @Test fun wifiLossCancelsBothRequestsAndIsReportedSeparately() = runBlocking {
        val allowed = AtomicBoolean(true)
        val closed = mutableSetOf<String>()
        val result = try {
            runWithNetworkPermission(allowed::get) {
                checkReleaseSources(fallbackDelayMs = 20, deadlineMs = 2_000) {
                    if (it == github) allowed.set(false)
                    try { awaitCancellation() } finally { closed.add(it) }
                }
            }
        } catch (_: WifiRequiredException) {
            UpdateCheckResult.WifiRequired
        }
        assertEquals(UpdateCheckResult.WifiRequired, result)
        assertEquals(setOf(mirror, github), closed)
    }
}
