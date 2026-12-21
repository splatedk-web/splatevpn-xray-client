package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withTimeout
import okhttp3.Headers
import org.junit.Assert.*
import org.junit.Test
import java.io.EOFException
import java.io.IOException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException

class SubscriptionRouteFallbackTest {
    private val response = SubscriptionResponse(200, "nodes", Headers.Builder().build())

    @Test fun directSuccessDoesNotStartAntiDpiOrVpn() = runBlocking {
        val routes = mutableListOf<String>()
        val result = fetchSubscriptionWithFallback(false, {},
            direct = { routes += "direct"; response },
            antiDpi = { routes += "antidpi"; error("unnecessary") },
            vpn = { routes += "vpn"; error("unnecessary") }, vpnAvailable = { true })
        assertSame(response, result)
        assertEquals(listOf("direct"), routes)
    }

    @Test fun transportCutoffFallsBackToAntiDpiBeforeVpn() = runBlocking {
        val routes = mutableListOf<String>()
        var policyChecks = 0
        val result = fetchSubscriptionWithFallback(false, { policyChecks++ },
            direct = { routes += "direct"; throw EOFException("cut off after 16 KiB") },
            antiDpi = { routes += "antidpi"; response },
            vpn = { routes += "vpn"; error("unnecessary") }, vpnAvailable = { true })
        assertSame(response, result)
        assertEquals(listOf("direct", "antidpi"), routes)
        assertEquals(2, policyChecks)
    }

    @Test fun failedAntiDpiFallsBackToAnActiveVpnOnce() = runBlocking {
        val routes = mutableListOf<String>()
        fetchSubscriptionWithFallback(false, {},
            direct = { routes += "direct"; throw IOException("blocked") },
            antiDpi = { routes += "antidpi"; throw IOException("blocked too") },
            vpn = { routes += "vpn"; response }, vpnAvailable = { true })
        assertEquals(listOf("direct", "antidpi", "vpn"), routes)
    }

    @Test fun vpnOnlyPreferenceNeverTriesDirectOrAntiDpi() {
        val routes = mutableListOf<String>()
        assertThrows(IOException::class.java) {
            runBlocking {
                fetchSubscriptionWithFallback(true, {},
                    direct = { routes += "direct"; response }, antiDpi = { routes += "antidpi"; response },
                    vpn = { routes += "vpn"; throw IOException("VPN off") }, vpnAvailable = { false })
            }
        }
        assertEquals(listOf("vpn"), routes)
    }

    @Test fun certificateDenialPolicyAndCancellationCannotSwitchRoutes() {
        val terminal = listOf(
            SSLPeerUnverifiedException("Hostname mismatch"),
            SSLHandshakeException("Handshake failed").apply { initCause(java.security.cert.CertificateException("untrusted")) },
            SubscriptionHttpException(403), SubscriptionDowngradeException(), WifiRequiredException(),
            SubscriptionHwidException(SubscriptionHwidFailure.DEVICE_LIMIT, 200),
            IllegalArgumentException("Too large"), CancellationException("User stopped update")
        )
        for (failure in terminal) {
            var fallbackCalls = 0
            val thrown = assertThrows(failure.javaClass) {
                runBlocking {
                    fetchSubscriptionWithFallback(false, {}, direct = { throw failure },
                        antiDpi = { fallbackCalls++; response }, vpn = { fallbackCalls++; response }, vpnAvailable = { true })
                }
            }
            assertEquals(failure.javaClass, thrown.javaClass)
            assertEquals(failure.message, thrown.message)
            assertTrue("Coroutine recovery must retain the original failure", generateSequence(thrown as Throwable) { it.cause }.take(12).any { it === failure })
            assertEquals(0, fallbackCalls)
        }
    }

    @Test fun httpResponseNeverTriggersTransportFallback() = runBlocking {
        var fallbackCalls = 0
        val denied = response.copy(code = 403)
        assertSame(denied, fetchSubscriptionWithFallback(false, {}, direct = { denied },
            antiDpi = { fallbackCalls++; response }, vpn = { fallbackCalls++; response }, vpnAvailable = { true }))
        assertEquals(0, fallbackCalls)
    }

    @Test fun disablingAntiDpiCancelsStalledDownloadAndReleasesBorrow() = runBlocking {
        val enabled = java.util.concurrent.atomic.AtomicBoolean(true)
        val started = CompletableDeferred<Unit>()
        val closed = CompletableDeferred<Unit>()
        val borrow = async {
            try {
                withSubscriptionAntiDpiRoute(enabled::get) {
                    started.complete(Unit)
                    try { awaitCancellation() } finally { closed.complete(Unit) }
                }
            } catch (error: IOException) { error }
        }
        started.await()
        enabled.set(false)
        withTimeout(3_000) { closed.await(); assertEquals("Anti-DPI route changed", borrow.await().message) }
    }
}
