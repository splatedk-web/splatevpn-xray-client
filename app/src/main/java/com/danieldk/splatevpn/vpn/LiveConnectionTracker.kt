package com.danieldk.splatevpn.vpn

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LiveConnectionTracker @Inject constructor() {

    private val maxConnections = 400
    private val activeWindowMs = 45_000L

    private val scope = CoroutineScope(
        Dispatchers.Default + SupervisorJob() + kotlinx.coroutines.CoroutineExceptionHandler { _, throwable ->
            if (throwable !is kotlinx.coroutines.CancellationException) {
                android.util.Log.w("LiveConnections", "Uncaught connection tracker failure", throwable)
            }
        }
    )
    private val lock = Any()
    private val hasPendingUpdates = AtomicBoolean(false)
    private val publishWakeup = Channel<Unit>(Channel.CONFLATED)

    // Map of unique endpoints: key = "$network:$cleanDest:$port"
    private val endpointMap = LinkedHashMap<String, LiveConnection>()
    private var totalRequestsCount = 0
    private var sequenceCounter = 0
    @Volatile
    private var activeServerName: String = ""

    private val _connections = MutableStateFlow<List<LiveConnection>>(emptyList())
    val connections: StateFlow<List<LiveConnection>> = _connections.asStateFlow()

    // Total unique endpoints in session history
    private val _totalCount = MutableStateFlow(0)
    val totalCount: StateFlow<Int> = _totalCount.asStateFlow()

    // Currently active endpoints (activity within last 45s)
    private val _activeCount = MutableStateFlow(0)
    val activeCount: StateFlow<Int> = _activeCount.asStateFlow()

    // Completed/inactive endpoints kept in session history
    private val _historyCount = MutableStateFlow(0)
    val historyCount: StateFlow<Int> = _historyCount.asStateFlow()

    // Total requests/packets processed (e.g. 352)
    private val _totalHits = MutableStateFlow(0)
    val totalHits: StateFlow<Int> = _totalHits.asStateFlow()

    private val _proxyCount = MutableStateFlow(0)
    val proxyCount: StateFlow<Int> = _proxyCount.asStateFlow()

    private val _directCount = MutableStateFlow(0)
    val directCount: StateFlow<Int> = _directCount.asStateFlow()

    private val _blockCount = MutableStateFlow(0)
    val blockCount: StateFlow<Int> = _blockCount.asStateFlow()

    private val _dnsCount = MutableStateFlow(0)
    val dnsCount: StateFlow<Int> = _dnsCount.asStateFlow()

    private val _isPaused = MutableStateFlow(false)
    val isPaused: StateFlow<Boolean> = _isPaused.asStateFlow()

    // Regex matching Xray access logs:
    // Format examples:
    // 2026/10/04 16:40:00 127.0.0.1:54321 accepted tcp:api.telegram.org:443 [socks-in -> proxy]
    // 127.0.0.1:54321 accepted tcp:api.telegram.org:443 [proxy]
    // 2026/10/04 16:40:00 127.0.0.1:54321 rejected udp:adservice.google.com:53 [socks-in -> block]
    private val accessLogPattern = Regex(
        """(?:^\d{4}/\d{2}/\d{2}\s+\d{2}:\d{2}:\d{2}(?:\.\d+)?\s+)?(\S+)\s+(accepted|rejected)\s+([a-zA-Z0-9]+):(.+):(\d+)\s+\[([^\]]+)\]"""
    )

    // Matches Xray dnsLog lines:
    // 2026/12/02 10:52:00 [Info] app/dns: got answer: browserleaks.com. type A -> [104.22.44.75 104.22.45.75]
    // 2026/12/02 10:52:00 [Info] app/dns: cache HIT browserleaks.com. -> [104.22.44.75]
    private val dnsAnswerPattern = Regex(
        """(?:got answer:|cache HIT)\s+([A-Za-z0-9._-]+)\.?\s+.*?->\s+\[([^\]]+)\]"""
    )

    private val ipv4Pattern = Regex("""^\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}$""")
    private val ipSplitPattern = Regex("[\\s,]+")

    val hasObservers: Boolean
        get() = _connections.subscriptionCount.value > 0

    private val internalProbeDomains = setOf(
        "cp.cloudflare.com",
        "www.gstatic.com",
        "speed.cloudflare.com",
        "cachefly.cachefly.net",
        "api.ip.sb",
        "ipwho.is",
        "ipinfo.io",
        "check.torproject.org"
    )

    init {
        scope.launch {
            _connections.subscriptionCount.collect { count ->
                if (count > 0) {
                    hasPendingUpdates.set(true)
                    publishWakeup.trySend(Unit)
                }
            }
        }
        // Event-driven batched publisher: sleeps with 0 wakeups when paused, unobserved, or no active connections remain.
        scope.launch {
            var refreshTickCounter = 0
            while (isActive) {
                val observed = _connections.subscriptionCount.value > 0
                if (!observed) {
                    refreshTickCounter = 0
                    publishWakeup.receive()
                    continue
                }
                val hasPending = hasPendingUpdates.compareAndSet(true, false)
                val hasActive = synchronized(lock) { endpointMap.values.any { it.isActive } }
                val shouldRefreshActivity = refreshTickCounter >= 10 && hasActive && !_isPaused.value
                if (hasPending || shouldRefreshActivity) {
                    refreshTickCounter = 0
                    publishSnapshot()
                }
                val stillActive = synchronized(lock) { endpointMap.values.any { it.isActive } }
                if ((_isPaused.value || !stillActive) && !hasPendingUpdates.get()) {
                    refreshTickCounter = 0
                    publishWakeup.receive()
                } else {
                    delay(350L)
                    refreshTickCounter++
                }
            }
        }
    }

    private data class FlowAppAttribution(
        val packageName: String,
        val appName: String,
        val seenAt: Long
    )

    private data class CachedDomain(
        val domain: String,
        val seenAt: Long
    )

    private val flowAppByEndpoint = java.util.concurrent.ConcurrentHashMap<String, FlowAppAttribution>()
    private val domainByIp = java.util.concurrent.ConcurrentHashMap<String, CachedDomain>()
    private val dnsCacheTtlMs = 10 * 60_000L

    fun recordFlowApp(remoteAddress: String, remotePort: Int, packageName: String, appName: String) {
        if (packageName.isBlank() || remotePort <= 0) return
        val now = System.currentTimeMillis()
        val entry = FlowAppAttribution(packageName, appName.ifBlank { packageName }, now)
        val cleanRemote = remoteAddress.trim().removeSurrounding("[", "]")
        if (cleanRemote.isNotEmpty()) {
            flowAppByEndpoint["$cleanRemote:$remotePort"] = entry
            if (flowAppByEndpoint.size > 512) {
                val cutoff = now - 30_000L
                flowAppByEndpoint.entries.removeIf { it.value.seenAt < cutoff }
                if (flowAppByEndpoint.size > 512) {
                    val toDrop = flowAppByEndpoint.size - 384
                    flowAppByEndpoint.entries.sortedBy { it.value.seenAt }.take(toDrop).forEach { flowAppByEndpoint.remove(it.key) }
                }
            }
        }
    }

    private fun recordDnsLine(trimmed: String): Boolean {
        if (!trimmed.contains("got answer:") && !trimmed.contains("cache HIT")) return false
        val match = dnsAnswerPattern.find(trimmed) ?: return false
        val domain = match.groupValues[1].trim().lowercase().removeSuffix(".")
        if (domain.isEmpty() || ipv4Pattern.matches(domain) || domain.contains(":")) return true
        val rawIps = match.groupValues[2]
        val now = System.currentTimeMillis()
        val cached = CachedDomain(domain, now)
        rawIps.split(ipSplitPattern).forEach { token ->
            val ip = token.trim().removeSurrounding("[", "]")
            if (ip.isNotEmpty() && (ipv4Pattern.matches(ip) || ip.contains(":"))) {
                domainByIp[ip] = cached
            }
        }
        if (domainByIp.size > 1024) {
            val cutoff = now - dnsCacheTtlMs
            domainByIp.entries.removeIf { it.value.seenAt < cutoff }
            if (domainByIp.size > 1024) {
                val toDrop = domainByIp.size - 768
                domainByIp.entries.sortedBy { it.value.seenAt }.take(toDrop).forEach { domainByIp.remove(it.key) }
            }
        }
        return true
    }

    private fun lookupFlowApp(rawDest: String, port: Int, rawIsDomain: Boolean, now: Long): FlowAppAttribution? {
        if (!rawIsDomain) {
            return flowAppByEndpoint["$rawDest:$port"]?.takeIf { now - it.seenAt in 0..15_000L }
        }
        if (rawDest.lowercase() in internalProbeDomains) {
            return FlowAppAttribution("com.danieldk.splatevpn", "Splate VPN", now)
        }
        return null
    }

    @Volatile internal var onRoute: ((Long, String, String) -> Unit)? = null

    internal fun trafficHost(ip: String): String = domainByIp[ip]?.takeIf {
        System.currentTimeMillis() - it.seenAt in 0..dnsCacheTtlMs
    }?.domain ?: ip

    fun setActiveServerName(name: String) {
        activeServerName = name.trim()
    }

    fun recordLine(line: String): Boolean {
        val trimmed = line.trim()
        if (recordDnsLine(trimmed)) return true
        if (!trimmed.contains("accepted") && !trimmed.contains("rejected")) return false
        val match = accessLogPattern.find(trimmed) ?: return false

        val source = match.groupValues[1]
        val action = match.groupValues[2].lowercase()
        val network = match.groupValues[3].uppercase()
        val dest = match.groupValues[4]
        val port = match.groupValues[5].toIntOrNull() ?: 0
        val rawTags = match.groupValues[6]

        val cleanDest = dest.removeSurrounding("[", "]")

        // Filter out internal loopback/health checks from user-facing monitor
        if (cleanDest == "127.0.0.1" ||
            cleanDest == "localhost" ||
            cleanDest == "::1" ||
            cleanDest == "0.0.0.0" ||
            cleanDest.startsWith("127.0.0.")
        ) {
            return true
        }

        val tags = if (rawTags.contains("->")) {
            val split = rawTags.split("->", limit = 2)
            Pair(split[0].trim(), split[1].trim())
        } else {
            Pair("", rawTags.trim())
        }

        val inboundTag = tags.first
        val outboundTag = tags.second
        val outboundLower = outboundTag.lowercase()

        val ruleType = when {
            outboundLower.contains("block") || outboundLower.contains("blackhole") || action == "rejected" -> OutboundRuleType.BLOCK
            outboundLower.contains("direct") -> OutboundRuleType.DIRECT
            outboundLower.contains("dns") -> OutboundRuleType.DNS
            outboundLower.contains("proxy") || outboundLower.contains("fragment") -> OutboundRuleType.PROXY
            else -> OutboundRuleType.OTHER
        }

        val rawIsDomain = !ipv4Pattern.matches(cleanDest) && !cleanDest.contains(":")
        val now = System.currentTimeMillis()
        val flowApp = lookupFlowApp(cleanDest, port, rawIsDomain, now)
        val resolvedDest = if (!rawIsDomain) {
            domainByIp[cleanDest]?.takeIf { now - it.seenAt in 0..dnsCacheTtlMs }?.domain ?: cleanDest
        } else {
            cleanDest
        }
        val isDomain = rawIsDomain || resolvedDest != cleanDest
        val status = if (action == "rejected") ConnectionStatus.REJECTED else ConnectionStatus.ACCEPTED
        val protocolHint = inferProtocolHint(network, port, ruleType)
        val routedServer = if (ruleType == OutboundRuleType.PROXY) activeServerName else ""

        onRoute?.invoke(now, "$network $resolvedDest:$port", outboundTag.ifBlank { ruleType.label() })
        val endpointKey = "$network:$resolvedDest:$port"

        synchronized(lock) {
            totalRequestsCount += 1

            if (!_isPaused.value) {
                val existing = endpointMap[endpointKey]
                if (existing != null) {
                    val updated = existing.copy(
                        lastSeen = now,
                        source = source,
                        status = status,
                        inboundTag = inboundTag,
                        outboundTag = outboundTag,
                        ruleType = ruleType,
                        hitCount = existing.hitCount + 1,
                        isActive = true,
                        protocolHint = protocolHint,
                        serverName = routedServer.ifBlank { existing.serverName },
                        appPackage = flowApp?.packageName ?: existing.appPackage,
                        appName = flowApp?.appName ?: existing.appName
                    )
                    // Move to latest in LRU order
                    endpointMap.remove(endpointKey)
                    endpointMap[endpointKey] = updated
                } else {
                    if (endpointMap.size >= maxConnections) {
                        val oldestKey = endpointMap.keys.firstOrNull()
                        if (oldestKey != null) {
                            endpointMap.remove(oldestKey)
                        }
                    }
                    sequenceCounter += 1
                    val newConnection = LiveConnection(
                        sequenceNumber = sequenceCounter,
                        timestamp = now,
                        lastSeen = now,
                        source = source,
                        status = status,
                        network = network,
                        destination = resolvedDest,
                        port = port,
                        inboundTag = inboundTag,
                        outboundTag = outboundTag,
                        ruleType = ruleType,
                        isDomain = isDomain,
                        hitCount = 1,
                        isActive = true,
                        protocolHint = protocolHint,
                        serverName = routedServer,
                        appPackage = flowApp?.packageName.orEmpty(),
                        appName = flowApp?.appName.orEmpty()
                    )
                    endpointMap[endpointKey] = newConnection
                }
                hasPendingUpdates.set(true)
                publishWakeup.trySend(Unit)
            }
        }

        return true
    }

    private fun inferProtocolHint(network: String, port: Int, ruleType: OutboundRuleType): String = when {
        ruleType == OutboundRuleType.DNS || port == 53 || port == 853 -> "dns"
        network == "UDP" && port == 443 -> "quic"
        port == 443 || port == 8443 -> "tls"
        port == 80 || port == 8080 -> "http"
        port == 3478 || port == 5349 -> "stun"
        port == 5353 -> "mdns"
        else -> network.lowercase()
    }

    private fun publishSnapshot() {
        var proxies = 0
        var directs = 0
        var blocks = 0
        var dns = 0
        var active = 0
        var history = 0

        val now = System.currentTimeMillis()

        synchronized(lock) {
            if (_isPaused.value) return

            // Keep completed connections in session history instead of deleting them after 45s.
            val iterator = endpointMap.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val conn = entry.value
                val stillActive = now - conn.lastSeen <= activeWindowMs
                if (conn.isActive != stillActive) {
                    entry.setValue(conn.copy(isActive = stillActive))
                }
            }

            // Most recently seen endpoints first
            val snapshot = endpointMap.values.toList().asReversed()
            for (conn in snapshot) {
                if (conn.isActive) active++ else history++
                when (conn.ruleType) {
                    OutboundRuleType.PROXY -> proxies++
                    OutboundRuleType.DIRECT -> directs++
                    OutboundRuleType.BLOCK -> blocks++
                    OutboundRuleType.DNS -> dns++
                    OutboundRuleType.OTHER -> {}
                }
            }
            _connections.value = snapshot
            _totalCount.value = snapshot.size
            _activeCount.value = active
            _historyCount.value = history
            _totalHits.value = totalRequestsCount
            _proxyCount.value = proxies
            _directCount.value = directs
            _blockCount.value = blocks
            _dnsCount.value = dns
        }
    }

    fun clear() {
        flowAppByEndpoint.clear()
        domainByIp.clear()
        synchronized(lock) {
            endpointMap.clear()
            totalRequestsCount = 0
            sequenceCounter = 0
            hasPendingUpdates.set(false)
            _connections.value = emptyList()
            _totalCount.value = 0
            _activeCount.value = 0
            _historyCount.value = 0
            _totalHits.value = 0
            _proxyCount.value = 0
            _directCount.value = 0
            _blockCount.value = 0
            _dnsCount.value = 0
        }
    }

    fun setPaused(paused: Boolean) {
        synchronized(lock) {
            _isPaused.value = paused
            if (!paused) {
                hasPendingUpdates.set(true)
                publishWakeup.trySend(Unit)
            }
        }
    }

    fun togglePause() {
        synchronized(lock) {
            setPaused(!_isPaused.value)
        }
    }
}
