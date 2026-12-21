package com.danieldk.splatevpn.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.XrayCoreManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

@Singleton
class AiDnsAutoSelector @Inject constructor(
    @ApplicationContext private val context: Context,
    private val core: XrayCoreManager,
    private val generator: XrayConfigGenerator,
    private val logs: AppLogManager,
    private val settings: SettingsManager
) {
    private val gate = Mutex()
    private val _state = MutableStateFlow(AiDnsSelectionState())
    val state = _state.asStateFlow()
    private val cm get() = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val baseClient by lazy { com.danieldk.splatevpn.di.SharedNetworkPools.baseOkHttpClient.newBuilder()
        .connectTimeout(6, TimeUnit.SECONDS).readTimeout(7, TimeUnit.SECONDS)
        .callTimeout(14, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build() }

    companion object {
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        val targets = listOf(
            "ChatGPT" to "https://chatgpt.com/",
            "Gemini" to "https://gemini.google.com/",
            "Claude" to "https://claude.ai/",
            "Copilot" to "https://copilot.microsoft.com/",
            "Perplexity" to "https://www.perplexity.ai/"
        )
    }

    suspend fun run(viaVpn: Boolean = false, vpnRoute: AiDnsVpnRoute? = null,
        applyChoice: (AiDnsChoice) -> Boolean) = withContext(Dispatchers.IO) {
        if (!gate.tryLock()) return@withContext
        val skipFragment = viaVpn || settings.getChainProxyConfig().isLocalSocksActive
        val candidates = aiDnsCandidates(viaVpn, skipFragment = skipFragment)
        _state.value = AiDnsSelectionState(phase = AiDnsSelectionPhase.TESTING, total = candidates.size)
        try {
            if (viaVpn && vpnRoute == null) throw IOException("vpn_route_missing")
            val network = cm.activeNetwork ?: throw IOException("network_missing")
            core.ensureAssetsExtracted()
            val binary = core.getXrayBinary()?.takeIf { it.exists() } ?: throw IOException("core_missing")
            // Three isolated workers speed up SmartDNS discovery without saturating mobile links;
            // a local AntiDPI proxy handles fewer simultaneous desync connections.
            val workers = if (!viaVpn && settings.getChainProxyConfig().isLocalSocksActive) 2 else 3
            for (batch in candidates.chunked(workers)) {
                currentCoroutineContext().ensureActive()
                requireSameNetwork(network)
                _state.value = _state.value.copy(current = batch.first())
                val results = coroutineScope { batch.map { choice -> async {
                    probeCandidate(binary, choice, viaVpn = viaVpn, vpnRoute = vpnRoute)
                } }.awaitAll() }
                for (candidate in results) {
                    val details = candidate.targets.joinToString(", ") { target ->
                        val status = target.httpCode?.let { " HTTP $it" }.orEmpty()
                        "${target.service}=${target.outcome}/${target.detail ?: "-"}$status (${target.elapsedMs} ms)"
                    }
                    logs.i("SmartDNS", "${candidate.choice.providerKey} viaVpn=$viaVpn fragment=${candidate.choice.tlsFragment}: $details")
                }
                _state.value = _state.value.copy(completed = _state.value.completed + results.size, results = _state.value.results + results)
            }
            _state.value = _state.value.copy(phase = AiDnsSelectionPhase.VERIFYING)
            val winner = confirmBestAiDns(
                _state.value.results,
                requiredService = null,
                allowLimitedFallback = true
            ) { choice ->
                requireSameNetwork(network)
                _state.value = _state.value.copy(current = choice)
                probeCandidate(binary, choice, renderGemini = false, viaVpn = viaVpn, vpnRoute = vpnRoute).also { verified ->
                    _state.value = _state.value.copy(results = _state.value.results.map { if (it.choice == choice) verified else it })
                }
            }
            currentCoroutineContext().ensureActive()
            requireSameNetwork(network)
            if (winner == null) {
                _state.value = _state.value.copy(phase = AiDnsSelectionPhase.NO_MATCH, current = null)
            } else {
                // Serialize the final preference change with manual UI changes and cancellation.
                withContext(Dispatchers.Main.immediate) {
                    ensureActive()
                    requireSameNetwork(network)
                    if (applyChoice(winner.choice)) {
                        _state.value = _state.value.copy(phase = AiDnsSelectionPhase.APPLIED, winner = winner, current = null)
                        logs.i("AiDns", "Selected ${winner.choice.providerKey}, fragment=${winner.choice.tlsFragment}, accessible=${winner.accessible}/${targets.size}")
                    } else _state.value = _state.value.copy(phase = AiDnsSelectionPhase.CANCELLED, current = null)
                }
            }
        } catch (e: CancellationException) {
            if (_state.value.phase != AiDnsSelectionPhase.APPLIED) _state.value = _state.value.copy(phase = AiDnsSelectionPhase.CANCELLED, current = null)
            throw e
        } catch (e: Exception) {
            _state.value = _state.value.copy(phase = AiDnsSelectionPhase.ERROR, current = null,
                error = when (e.message) {
                    "network_changed", "network_missing", "vpn_route_missing" -> e.message
                    else -> "probe_failed"
                })
        } finally {
            gate.unlock()
        }
    }

    private fun requireSameNetwork(original: Network) {
        if (cm.activeNetwork != original) throw IOException("network_changed")
    }

    internal suspend fun findFailover(choice: AiDnsChoice, viaVpn: Boolean = false,
        vpnRoute: AiDnsVpnRoute? = null): AiDnsCandidateResult? = withContext(Dispatchers.IO) {
        if (viaVpn && vpnRoute == null) return@withContext null
        if (state.value.running) return@withContext null
        val network = cm.activeNetwork ?: return@withContext null
        core.ensureAssetsExtracted()
        val binary = core.getXrayBinary()?.takeIf { it.exists() } ?: return@withContext null
        val skipFragment = viaVpn || settings.getChainProxyConfig().isLocalSocksActive
        findAiDnsReplacement(if (skipFragment) choice.copy(tlsFragment = false) else choice,
            candidates = aiDnsCandidates(viaVpn, skipFragment = skipFragment)) { candidate ->
            requireSameNetwork(network)
            if (state.value.running) throw IOException("manual_selection")
            probeCandidate(binary, candidate, viaVpn = viaVpn, vpnRoute = vpnRoute).also { requireSameNetwork(network) }
        }
    }

    internal fun clearAutomaticSwitchResult() {
        if (!state.value.running) _state.value = AiDnsSelectionState()
    }

    internal suspend fun probeCandidate(binary: File, choice: AiDnsChoice, renderGemini: Boolean = false,
        viaVpn: Boolean = false, vpnRoute: AiDnsVpnRoute? = null): AiDnsCandidateResult = coroutineScope {
        val port = ServerSocket(0, 0, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val file = File.createTempFile("ai_dns_", ".json", context.cacheDir)
        val localAccess = com.danieldk.splatevpn.vpn.LocalProxyCredentials.generate()
        var process: Process? = null
        var prepared: com.danieldk.splatevpn.vpn.PreparedTransports? = null
        var client: OkHttpClient? = null
        try {
            val generated = generator.generateAiDnsProbeConfig(
                providerKey = choice.providerKey,
                fragment = choice.tlsFragment,
                socksPort = port,
                localProxyAccess = localAccess,
                viaVpn = viaVpn,
                vpnRoute = vpnRoute,
                chainFront = if (viaVpn) null else settings.getChainProxyConfig().localSocksOrNull(),
                routingRegion = settings.getRoutingRegion()
            )
            val transports = com.danieldk.splatevpn.vpn.PreparedTransports.prepare(context, generated)
            prepared = transports
            file.writeText(transports.json)
            val builder = ProcessBuilder(binary.absolutePath, "run", "-c", file.absolutePath)
                .directory(context.filesDir).redirectErrorStream(true)
            builder.environment()["XRAY_LOCATION_ASSET"] = context.filesDir.absolutePath
            val child = builder.start()
            process = child
            Thread {
                try { child.inputStream.bufferedReader().use { reader -> while (reader.readLine() != null) { /* Drain only this child's output. */ } } }
                catch (_: IOException) { }
            }.apply { name = "ai-dns-core-$port"; isDaemon = true; start() }
            val ready = withTimeoutOrNull(5_000) {
                while (child.isAlive) {
                    val listening = try {
                        Socket().use { socket ->
                            socket.connect(InetSocketAddress("127.0.0.1", port), 150)
                            socket.soTimeout = 200
                            socket.getOutputStream().write(byteArrayOf(5, 1, 2))
                            socket.getInputStream().read() == 5 && socket.getInputStream().read() == 2
                        }
                    } catch (_: IOException) { false }
                    if (listening && child.isAlive) return@withTimeoutOrNull true
                    delay(50)
                }
                false
            } == true
            if (!ready) throw IOException("probe_core_startup")
            val probeClient = com.danieldk.splatevpn.vpn.LocalProxyAccess.socksClient(baseClient, port, localAccess).newBuilder()
                // Manual selection and the service monitor must not cancel each other's calls.
                .dispatcher(Dispatcher())
                .connectionPool(ConnectionPool())
                .apply {
                    // An external AntiDPI hop adds handshake delay; widen read/call timeouts so healthy relays do not time out.
                    if (!viaVpn && settings.getChainProxyConfig().isLocalSocksActive) {
                        connectTimeout(9, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).callTimeout(20, TimeUnit.SECONDS)
                    }
                }.build()
            client = probeClient
            val results = targets.map { (name, url) -> async {
                val first = request(probeClient, choice, name, url)
                if (first.isTransientFailure()) { delay(300); request(probeClient, choice, name, url) } else first
            } }.awaitAll().toMutableList()
            val geminiIndex = targets.indexOfFirst { it.first == "Gemini" }
            if (renderGemini && geminiIndex >= 0 && results[geminiIndex].canVerifyInBrowser()) {
                results[geminiIndex] = verifyGeminiPage(context, port, localAccess)
            }
            AiDnsCandidateResult(choice, results)
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            AiDnsCandidateResult(choice, targets.map { AiDnsTargetResult(it.first, AiDnsOutcome.FAILED, detail = AiDnsDetail.CONNECTION) })
        } finally {
            client?.dispatcher?.cancelAll()
            client?.connectionPool?.evictAll()
            client?.dispatcher?.executorService?.shutdown()
            withContext(NonCancellable + Dispatchers.IO) {
                process?.let { child ->
                    child.destroy()
                    if (!child.waitFor(500, TimeUnit.MILLISECONDS)) child.destroyForcibly()
                    runCatching { child.inputStream.close() }
                }
                prepared?.close()
                file.delete()
            }
        }
    }

    private suspend fun request(client: OkHttpClient, choice: AiDnsChoice, name: String, url: String): AiDnsTargetResult {
        val started = System.nanoTime()
        fun result(outcome: AiDnsOutcome, detail: AiDnsDetail, code: Int? = null) = AiDnsTargetResult(name, outcome, (System.nanoTime() - started) / 1_000_000, detail, code)
        var detail = AiDnsDetail.CONNECTION
        try {
            val query = AiDnsWire.query(java.net.URI(url).host)
            detail = AiDnsDetail.DNS_CONNECTION
            val dns = Request.Builder().url(SmartDnsProviders.forAi(choice.providerKey).dohUrl)
                .post(query.toRequestBody("application/dns-message".toMediaType())).header("Accept", "application/dns-message").build()
            val dnsFailure = execute(client, dns) { reply ->
                detail = AiDnsDetail.DNS_HTTP
                if (!reply.isSuccessful) return@execute result(AiDnsOutcome.FAILED, detail, reply.code)
                detail = AiDnsDetail.DNS_CONTENT
                if (reply.body?.contentType()?.let { "${it.type}/${it.subtype}" } != "application/dns-message") return@execute result(AiDnsOutcome.FAILED, detail, reply.code)
                detail = AiDnsDetail.DNS_INVALID
                val bytes = readLimited(reply, 65536)
                AiDnsWire.addresses(bytes, query)
                null
            }
            if (dnsFailure != null) return dnsFailure
            detail = AiDnsDetail.CONNECTION
            var currentUrl = url
            val originHost = java.net.URI(url).host.orEmpty().removePrefix("www.").lowercase()
            for (hop in 0..2) {
                val hopResult = execute(
                    client,
                    Request.Builder().url(currentUrl)
                        .header("User-Agent", BROWSER_UA)
                        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                        .header("Accept-Language", "en-US,en;q=0.9")
                        .header("Cache-Control", "no-cache")
                        .build()
                ) { reply ->
                    detail = AiDnsDetail.HTTP_REPLY
                    val location = reply.header("Location")
                    if (reply.code in 300..399 && !location.isNullOrBlank() && hop < 2) {
                        val redirectOutcome = classifyAiDnsResponse(reply.code, "", location)
                        if (redirectOutcome == AiDnsOutcome.GEO_BLOCKED) {
                            return@execute EitherOutcome.Final(result(AiDnsOutcome.GEO_BLOCKED, detail, reply.code))
                        }
                        val resolved = runCatching { reply.request.url.resolve(location) }.getOrNull()
                        val resolvedHost = resolved?.host?.removePrefix("www.")?.lowercase()
                        if (resolved != null && resolved.isHttps && resolvedHost == originHost) {
                            return@execute EitherOutcome.NextUrl(resolved.toString())
                        }
                    }
                    val body = String(readLimited(reply, 512 * 1024), Charsets.UTF_8)
                    val outcome = classifyAiDnsServiceResponse(
                        name, reply.code, body, location,
                        reply.header("cf-mitigated") == "challenge"
                    )
                    EitherOutcome.Final(result(outcome, detail, reply.code))
                }
                when (hopResult) {
                    is EitherOutcome.Final -> return hopResult.target
                    is EitherOutcome.NextUrl -> currentUrl = hopResult.url
                }
            }
            return result(AiDnsOutcome.LIMITED, AiDnsDetail.HTTP_REPLY)
        } catch (e: CancellationException) { throw e }
        catch (e: IOException) {
            android.util.Log.w("AiDnsProbe", "${choice.providerKey} fragment=${choice.tlsFragment} $name $detail: ${e.javaClass.simpleName}: ${e.message}")
            val failureDetail = when {
                detail == AiDnsDetail.DNS_CONNECTION && e is java.io.InterruptedIOException -> AiDnsDetail.DNS_TIMEOUT
                detail == AiDnsDetail.CONNECTION && e is java.io.InterruptedIOException -> AiDnsDetail.CONNECTION_TIMEOUT
                detail == AiDnsDetail.CONNECTION && e is javax.net.ssl.SSLException -> AiDnsDetail.TLS_FAILURE
                else -> detail
            }
            return result(AiDnsOutcome.FAILED, failureDetail)
        }
    }

    private sealed interface EitherOutcome {
        data class Final(val target: AiDnsTargetResult) : EitherOutcome
        data class NextUrl(val url: String) : EitherOutcome
    }

    private fun readLimited(response: Response, limit: Int): ByteArray {
        val buffer = Buffer()
        val source = response.body?.source() ?: throw IOException("empty_body")
        while (buffer.size < limit) {
            if (source.read(buffer, minOf(8192L, limit - buffer.size)) < 0) break
        }
        return buffer.readByteArray()
    }

    private suspend fun <T> execute(client: OkHttpClient, request: Request, consume: (Response) -> T): T = suspendCancellableCoroutine { continuation ->
        val call = client.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (continuation.isActive) continuation.resumeWith(Result.failure(e))
            }
            override fun onResponse(call: Call, response: Response) {
                // Keep cancellation attached until the bounded body has been consumed.
                val result = runCatching { response.use(consume) }
                if (continuation.isActive) continuation.resumeWith(result)
            }
        })
    }
}
