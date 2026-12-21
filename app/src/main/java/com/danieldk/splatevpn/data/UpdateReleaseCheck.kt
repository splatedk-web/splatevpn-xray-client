package com.danieldk.splatevpn.data

import kotlinx.coroutines.async
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** Give the mirror a head start, but bound DNS, connection retries and both response bodies together. */
internal suspend fun checkReleaseSources(
    fallbackDelayMs: Long = 1_500,
    deadlineMs: Long = 8_000,
    fetch: suspend (String) -> UpdateCheckResult
): UpdateCheckResult = withTimeoutOrNull(deadlineMs) {
    val (mirrorUrl, githubUrl) = UpdateFilePolicy.RELEASE_API_URLS
    val mirror = async { fetch(mirrorUrl) }
    val early = withTimeoutOrNull(fallbackDelayMs) { mirror.await() }
    if (early != null && early != UpdateCheckResult.Failed) {
        early
    } else {
        val github = async { fetch(githubUrl) }
        try {
            select {
                mirror.onAwait { if (it == UpdateCheckResult.Failed) github.await() else it }
                github.onAwait { if (it == UpdateCheckResult.Failed) mirror.await() else it }
            }
        } finally {
            mirror.cancel()
            github.cancel()
        }
    }
} ?: UpdateCheckResult.Failed
