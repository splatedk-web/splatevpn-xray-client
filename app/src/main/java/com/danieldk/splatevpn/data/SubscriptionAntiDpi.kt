package com.danieldk.splatevpn.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/** Borrows a running strategy or starts a temporary proxy using the selected engine. */
@Singleton
class SubscriptionAntiDpi @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsManager,
    private val controller: Provider<IgareckController>
) {
    internal suspend fun <T> withProxy(block: suspend (ChainFrontOutbound.LocalSocks) -> T): T {
        val igareck = controller.get()
        return igareck.serialized {
            withContext(Dispatchers.IO) {
                if (settings.getChainProxyConfig().mode != ChainProxyMode.IGARECK) throw IOException("Anti-DPI route was disabled")
                val initial = IgareckRuntime.status(context)
                val engine = initial.activeEngine ?: igareck.effectiveEngine()
                val currentProxy = AtomicReference<(() -> Boolean)?>(null)
                var release: (suspend () -> Unit)? = null
                var failure: Throwable? = null
                try {
                    withSubscriptionAntiDpiRoute(current = {
                        settings.getChainProxyConfig().mode == ChainProxyMode.IGARECK &&
                            currentProxy.get()?.invoke() != false
                    }) {
                        val endpoint = try {
                            when (engine) {
                                HybridBypassEngine.SOCKET_ZERO_ROOT -> {
                                    val proxy = SocketDesyncRuntime.runningInstance() ?: run {
                                        val profile = igareck.profileFor(igareck.tuningNetwork(), engine)
                                        SocketDesyncRuntime.createInstance(SocketDesyncCatalog.resolve(profile), port = 0)
                                            .also {
                                                release = { it.close() }
                                                it.start()
                                            }
                                    }
                                    currentProxy.set { proxy.isRunning }
                                    ChainFrontOutbound.LocalSocks(
                                        host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                                        port = proxy.boundPort,
                                        username = proxy.credentials?.username.orEmpty(),
                                        password = proxy.credentials?.password.orEmpty(),
                                        forceIpv4Targets = true
                                    )
                                }
                                HybridBypassEngine.ROOT_NFQWS2 -> {
                                    val profile = initial.rootProfile.takeIf { initial.rootRunning } ?: run {
                                        if (!initial.rootActivated) throw IOException("Root Anti-DPI is not activated")
                                        val saved = igareck.profileFor(igareck.tuningNetwork(), engine)
                                        release = {
                                            if (IgareckRuntime.status(context).rootProfile == saved) IgareckRuntime.rootStop(context)
                                        }
                                        IgareckRuntime.rootApply(context, saved)
                                        saved
                                    }
                                    val liveStatus = IgareckRuntime.status(context)
                                    val livePort = liveStatus.rootPort
                                    if (!liveStatus.rootRunning || livePort !in 1..65535) {
                                        throw IOException("Anti-DPI proxy is not ready")
                                    }
                                    currentProxy.set {
                                        IgareckRuntime.isRootRunningProfile(profile)
                                    }
                                    ChainFrontOutbound.LocalSocks(
                                        host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                                        port = livePort,
                                        forceIpv4Targets = true
                                    )
                                }
                                HybridBypassEngine.ADB_NFQWS2 -> {
                                    val previous = awaitAdbWorker(initial)
                                    if (!previous.running) {
                                        val profile = igareck.profileFor(igareck.tuningNetwork(), engine)
                                        IgareckRuntime.apply(context, profile, timeoutMs = 12_000L) { ownedRequest ->
                                            release = { stopOwnedAdbRequest(ownedRequest) }
                                        }
                                    }
                                    val liveStatus = IgareckRuntime.status(context)
                                    val livePort = liveStatus.adbPort
                                    if (!liveStatus.running || livePort !in 1..65535) {
                                        throw IOException("Anti-DPI proxy is not ready")
                                    }
                                    val request = liveStatus.startRequest
                                    currentProxy.set {
                                        IgareckRuntime.isAdbRunningRequest(request)
                                    }
                                    ChainFrontOutbound.LocalSocks(
                                        host = ChainProxyConfig.DEFAULT_SOCKS_HOST,
                                        port = livePort,
                                        forceIpv4Targets = true
                                    )
                                }
                                HybridBypassEngine.AUTO -> error("Anti-DPI engine has not been resolved")
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            throw IOException("Anti-DPI strategy could not start", error)
                        }
                        if (currentProxy.get()?.invoke() != true || endpoint.port !in 1..65535) throw IOException("Anti-DPI proxy is not ready")
                        block(endpoint)
                    }
                } catch (error: Throwable) {
                    failure = error
                    throw error
                } finally {
                    release?.let { stop ->
                        withContext(NonCancellable + Dispatchers.IO) {
                            try {
                                stop()
                            } catch (error: Exception) {
                                val originalFailure = failure
                                if (originalFailure != null) originalFailure.addSuppressed(error)
                                else throw IOException("Temporary Anti-DPI strategy cleanup failed", error)
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun awaitAdbWorker(initial: IgareckRuntime.Status): IgareckRuntime.Status {
        val ready = if (initial.activated) initial else {
            // Only reconnect to an already authenticated worker.
            IgareckRuntime.reattach(context)
            withTimeoutOrNull(1_500L) {
                var status = IgareckRuntime.status(context)
                while (!status.activated) {
                    delay(100)
                    status = IgareckRuntime.status(context)
                }
                status
            }
        }
        if (ready == null || !ready.startComplete) throw IOException("Anti-DPI network module is not ready")
        return ready
    }

    private suspend fun stopOwnedAdbRequest(request: Long) {
        if (IgareckRuntime.status(context).startRequest != request) return
        IgareckRuntime.stopAdbAndWait(context)
        val stopped = withTimeoutOrNull(4_000L) {
            while (IgareckRuntime.status(context).let { it.startRequest == request && it.running }) delay(100)
            true
        }
        check(stopped == true) { "Temporary Anti-DPI strategy did not stop" }
    }
}
