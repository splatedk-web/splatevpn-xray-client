package com.danieldk.splatevpn.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Both VPN and Tor subscriptions use the same configured routes and update-network policy. */
internal suspend fun SubscriptionTransport.fetchWithFallback(
    url: String,
    userAgent: String,
    viaVpn: Boolean,
    settings: SettingsManager,
    antiDpi: SubscriptionAntiDpi? = null,
    identity: SubscriptionRequestIdentity? = null
): SubscriptionResponse = settings.withUpdateNetwork {
    val config = settings.getChainProxyConfig()
    val proxyFetch: (suspend () -> SubscriptionResponse)? = when {
        config.mode == ChainProxyMode.LOCAL_SOCKS && config.isLocalSocksActive -> {
            {
                if (settings.getChainProxyConfig() != config) throw IOException("Anti-DPI route settings changed")
                fetchViaProxy(url, userAgent, requireNotNull(config.localSocksOrNull()), identity)
            }
        }
        config.mode == ChainProxyMode.IGARECK && antiDpi != null -> {
            { antiDpi.withProxy { proxy -> fetchViaProxy(url, userAgent, proxy, identity) } }
        }
        else -> null
    }
    fetchSubscriptionWithFallback(viaVpn, settings::requireUpdatesNetwork,
        direct = { fetch(url, userAgent, false, identity) }, antiDpi = proxyFetch,
        vpn = { fetch(url, userAgent, true, identity) },
        vpnAvailable = { com.danieldk.splatevpn.vpn.LocalProxyAccess.isAvailable })
}

/** A route is attempted once. An explicit VPN-only preference never falls back to direct access. */
internal suspend fun fetchSubscriptionWithFallback(
    viaVpn: Boolean,
    beforeAttempt: () -> Unit,
    direct: suspend () -> SubscriptionResponse,
    antiDpi: (suspend () -> SubscriptionResponse)?,
    vpn: suspend () -> SubscriptionResponse,
    vpnAvailable: () -> Boolean
): SubscriptionResponse = withTimeoutOrNull(65_000L) {
    suspend fun attempt(fetch: suspend () -> SubscriptionResponse): SubscriptionResponse {
        coroutineContext.ensureActive()
        beforeAttempt()
        return fetch()
    }
    if (viaVpn) return@withTimeoutOrNull attempt(vpn)
    var failure: Exception
    try {
        return@withTimeoutOrNull attempt(direct)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (!isSubscriptionRouteFailure(error)) throw error
        failure = error
    }
    if (antiDpi != null) {
        try {
            return@withTimeoutOrNull attempt(antiDpi)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            if (!isSubscriptionRouteFailure(error)) throw error
            error.addSuppressed(failure)
            failure = error
        }
    }
    if (vpnAvailable()) {
        try {
            return@withTimeoutOrNull attempt(vpn)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            error.addSuppressed(failure)
            throw error
        }
    }
    throw failure
} ?: throw SocketTimeoutException("Subscription route attempts timed out")

private class SubscriptionRouteChanged : CancellationException("Anti-DPI route changed")

/** Disabling the shared route must close the download before waiting for its ownership lock. */
internal suspend fun <T> withSubscriptionAntiDpiRoute(current: () -> Boolean, block: suspend () -> T): T = coroutineScope {
    if (!current()) throw IOException("Anti-DPI route changed")
    val operation = async { block() }
    val watcher = launch {
        while (operation.isActive) {
            delay(200)
            if (!current()) { operation.cancel(SubscriptionRouteChanged()); break }
        }
    }
    try {
        operation.await().also { if (!current()) throw IOException("Anti-DPI route changed") }
    } catch (_: SubscriptionRouteChanged) {
        throw IOException("Anti-DPI route changed")
    } finally {
        watcher.cancel()
    }
}
