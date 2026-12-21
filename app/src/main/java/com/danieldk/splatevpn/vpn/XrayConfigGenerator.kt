package com.danieldk.splatevpn.vpn

import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.LinkParser
import com.danieldk.splatevpn.data.XdnsProfile
import com.danieldk.splatevpn.data.VpnOverTorConfig
import com.danieldk.splatevpn.data.SmartDnsProviders
import com.danieldk.splatevpn.data.aiSmartDnsDomains
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class XrayConfigGenerator @Inject constructor() {

    private val gson = Gson()
    private val probeBuilder by lazy { com.danieldk.splatevpn.vpn.xray.XrayProbeConfigBuilder(this, gson) }

    /** Isolated SmartDNS probe; VPN mode requires a complete immutable transport snapshot. */
    fun generateAiDnsProbeConfig(
        providerKey: String,
        fragment: Boolean,
        socksPort: Int,
        localProxyAccess: LocalProxyCredentials? = null,
        viaVpn: Boolean = false,
        vpnRoute: com.danieldk.splatevpn.data.AiDnsVpnRoute? = null,
        chainFront: ChainFrontOutbound.LocalSocks? = null,
        routingRegion: String = "ru"
    ): String = probeBuilder.generateAiDnsProbeConfig(
        providerKey = providerKey,
        fragment = fragment,
        socksPort = socksPort,
        localProxyAccess = localProxyAccess,
        viaVpn = viaVpn,
        vpnRoute = vpnRoute,
        chainFront = chainFront,
        routingRegion = routingRegion
    )

    fun generateConfig(
        node: ServerNode?,
        mode: String = "smart_ru",
        enableSniffing: Boolean = true,
        routeOnlySniffing: Boolean = false,
        blockQuic: Boolean = true,
        blockIpv6: Boolean = true,
        adBlocker: Boolean = true,
        dnsProvider: String = "cloudflare",
        customDohUrl: String = "",
        isFakeDns: Boolean = false,
        xhttpModeOverride: String = "auto",
        bypassAi: Boolean = true,
        aiRoutingMode: String = "dns_ai",
        customRoutes: List<Pair<String, String>> = emptyList(),
        enableTlsFragment: Boolean = false,
        tlsFragmentLength: String = "100-200",
        tlsFragmentInterval: String = "10-20",
        tlsFragmentPackets: String = "tlshello",
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        shareLan: Boolean = false,
        lanHttpPort: Int = SplateConstants.XRAY_LAN_HTTP_PORT,
        aiDnsProvider: String = "dns_ai",
        aiTlsFragment: Boolean = false,
        adBlockMatcher: String? = null,
        adBlockAllowlist: List<String> = emptyList(),
        lanAccess: LanAccess? = null,
        routingRegion: String = "ru",
        diagnosticLogging: Boolean = node?.security.equals("reality", ignoreCase = true) || !node?.publicKey.isNullOrBlank(),
        dnsProbePort: Int? = null,
        dnsCheckCredentials: LocalProxyCredentials? = null,
        localProxyAccess: LocalProxyCredentials? = null,
        subscriptionRules: List<JsonObject> = emptyList(),
        advancedRules: List<com.danieldk.splatevpn.data.AdvancedRouteRule> = emptyList(),
        appIdentityAccess: AppIdentityAccess? = null,
        allAvailableServers: List<ServerNode> = emptyList(),
        tlsMixedSni: Boolean = false,
        socksPort: Int = SplateConstants.XRAY_SOCKS_PORT,
        chainFront: ChainFrontOutbound? = null,
        vpnOverTor: VpnOverTorConfig? = null
    ): String = generate(
        com.danieldk.splatevpn.vpn.xray.XrayConfigRequest(
            node = node,
            mode = mode,
            enableSniffing = enableSniffing,
            routeOnlySniffing = routeOnlySniffing,
            blockQuic = blockQuic,
            blockIpv6 = blockIpv6,
            adBlocker = adBlocker,
            dnsProvider = dnsProvider,
            customDohUrl = customDohUrl,
            isFakeDns = isFakeDns,
            xhttpModeOverride = xhttpModeOverride,
            bypassAi = bypassAi,
            aiRoutingMode = aiRoutingMode,
            customRoutes = customRoutes,
            enableTlsFragment = enableTlsFragment,
            tlsFragmentLength = tlsFragmentLength,
            tlsFragmentInterval = tlsFragmentInterval,
            tlsFragmentPackets = tlsFragmentPackets,
            enableMux = enableMux,
            muxConcurrency = muxConcurrency,
            shareLan = shareLan,
            lanHttpPort = lanHttpPort,
            aiDnsProvider = aiDnsProvider,
            aiTlsFragment = aiTlsFragment,
            adBlockMatcher = adBlockMatcher,
            adBlockAllowlist = adBlockAllowlist,
            lanAccess = lanAccess,
            routingRegion = routingRegion,
            diagnosticLogging = diagnosticLogging,
            dnsProbePort = dnsProbePort,
            dnsCheckCredentials = dnsCheckCredentials,
            localProxyAccess = localProxyAccess,
            subscriptionRules = subscriptionRules,
            advancedRules = advancedRules,
            appIdentityAccess = appIdentityAccess,
            allAvailableServers = allAvailableServers,
            tlsMixedSni = tlsMixedSni,
            socksPort = socksPort,
            chainFront = chainFront,
            vpnOverTor = vpnOverTor
        )
    ).json

    fun generate(request: com.danieldk.splatevpn.vpn.xray.XrayConfigRequest): com.danieldk.splatevpn.vpn.xray.GeneratedXrayConfig {
        val node = request.node
        val mode = request.mode
        val enableSniffing = request.enableSniffing
        val routeOnlySniffing = request.routeOnlySniffing
        val blockQuic = request.blockQuic
        val blockIpv6 = request.blockIpv6
        val adBlocker = request.adBlocker
        val dnsProvider = request.dnsProvider
        val customDohUrl = request.customDohUrl
        val isFakeDns = request.isFakeDns
        val xhttpModeOverride = request.xhttpModeOverride
        val bypassAi = request.bypassAi
        val aiRoutingMode = request.aiRoutingMode
        val customRoutes = request.customRoutes
        val enableTlsFragment = request.enableTlsFragment
        val tlsFragmentLength = request.tlsFragmentLength
        val tlsFragmentInterval = request.tlsFragmentInterval
        val tlsFragmentPackets = request.tlsFragmentPackets
        val enableMux = request.enableMux
        val muxConcurrency = request.muxConcurrency
        val shareLan = request.shareLan
        val lanHttpPort = request.lanHttpPort
        val aiDnsProvider = request.aiDnsProvider
        val aiTlsFragment = request.aiTlsFragment
        val adBlockMatcher = request.adBlockMatcher
        val adBlockAllowlist = request.adBlockAllowlist
        val lanAccess = request.lanAccess
        val routingRegion = request.routingRegion
        val diagnosticLogging = request.diagnosticLogging
        val dnsProbePort = request.dnsProbePort
        val dnsCheckCredentials = request.dnsCheckCredentials
        val localProxyAccess = request.localProxyAccess
        val subscriptionRules = request.subscriptionRules
        val advancedRules = request.advancedRules
        val appIdentityAccess = request.appIdentityAccess
        val allAvailableServers = request.allAvailableServers
        val tlsMixedSni = request.tlsMixedSni
        val socksPort = request.socksPort
        val requestedChainFront = request.chainFront
        val vpnOverTor = request.vpnOverTor
        val aiEgressNode = request.aiEgressNode
        val videoEgressNode = request.videoEgressNode
        val discordEgressNode = request.discordEgressNode
        val telegramEgressNode = request.telegramEgressNode
        val streamingEgressNode = request.streamingEgressNode
        val hotStandbyNodes = request.hotStandbyNodes
        val statsApiPort = request.statsApiPort?.takeIf { it in 1..65535 && it != socksPort && it != dnsProbePort }

        require(socksPort in 1..65535) { "Invalid local SOCKS port" }
        val region = com.danieldk.splatevpn.data.RoutingRegion.fromId(if (mode == "smart_ru") "ru" else routingRegion)
        val localRouting = mode in setOf("smart_ru", "smart")
        val config = JsonObject()

        val appPackages = com.danieldk.splatevpn.data.AdvancedRoutingRules.packageNames(advancedRules).toSet()
        require(appPackages.isEmpty() || appIdentityAccess != null && appIdentityAccess.packages == appPackages) {
            "Для правил приложений требуется отдельный внутренний TUN-вход с определением Android UID"
        }
        val sharedAppIdentityInbound = appIdentityAccess != null && appIdentityAccess.port == socksPort
        if (appIdentityAccess != null) {
            require(appIdentityAccess.port != dnsProbePort &&
                (!shareLan || appIdentityAccess.port !in setOf(lanHttpPort, SplateConstants.XRAY_LAN_SOCKS_PORT))) {
                "Private app identity port conflicts with another listener"
            }
            if (sharedAppIdentityInbound) {
                require(localProxyAccess != null) { "Shared TUN app identity inbound requires authenticated local proxy" }
                require(localProxyAccess.username !in appIdentityAccess.usernames &&
                    localProxyAccess.username != appIdentityAccess.fallback.username) {
                    "Local proxy username must differ from app identity usernames"
                }
            }
        }
        if (dnsCheckCredentials != null) {
            require(localProxyAccess != null) { "DNS check credentials require authenticated local proxy" }
            require(dnsCheckCredentials.username != localProxyAccess.username) {
                "DNS check username must differ from local proxy username"
            }
            if (sharedAppIdentityInbound) {
                require(dnsCheckCredentials.username !in appIdentityAccess.usernames &&
                    dnsCheckCredentials.username != appIdentityAccess.fallback.username) {
                    "DNS check username must differ from app identity usernames"
                }
            }
        }
        val appInboundTag = if (sharedAppIdentityInbound) "socks-in" else AppIdentityAccess.INBOUND_TAG
        val compiledAdvancedRules = com.danieldk.splatevpn.data.AdvancedRoutingRules.compile(advancedRules).map { rule ->
            if (rule.has("user")) rule.apply {
                // Even a manually chosen Mixed/LAN username must not impersonate a TUN app.
                add("inboundTag", JsonArray().apply { add(appInboundTag) })
            } else rule
        }
        require(enableSniffing || !com.danieldk.splatevpn.data.AdvancedRoutingRules.requiresDomainSniffing(advancedRules)) {
            "Для составных доменных правил включите определение доменов (sniffing)"
        }
        val targetServerIds = advancedRules.filter { it.enabled && it.outbound == "proxy" && !it.targetServerId.isNullOrBlank() }
            .mapNotNull { it.targetServerId }
            .distinct()

        // Transport failures are info-level in Xray; retain them when diagnosing a profile.
        val log = JsonObject().apply {
            addProperty("loglevel", if (diagnosticLogging) "info" else "warning")
            addProperty("access", "")
            addProperty("dnsLog", true)
        }
        config.add("log", log)

        // Remote DNS endpoint (tunneled via proxy)
        // Standard DNS (UDP/TCP) is more reliable over Xray proxy than DoH
        val selectedSmartDns = SmartDnsProviders.forAi(aiDnsProvider)
        val generalSmartDns = SmartDnsProviders.find(dnsProvider)
        val remoteDnsUrl = generalSmartDns?.dohUrl ?: when (dnsProvider.lowercase()) {
            "google"  -> "https://8.8.8.8/dns-query"
            "quad9"   -> "https://9.9.9.9/dns-query"
            "adguard" -> "https://94.140.14.14/dns-query"
            "yandex"  -> "tcp://77.88.8.8:53"
            "custom"  -> if (customDohUrl.isNotBlank()) customDohUrl.trim() else "https://1.1.1.1/dns-query"
            else      -> "https://1.1.1.1/dns-query" // Cloudflare default
        }
        val customDnsBootstrapHost = if (dnsProvider.equals("custom", ignoreCase = true)) {
            runCatching { java.net.URI(customDohUrl.trim()).host }.getOrNull()
                ?.takeIf { it.isNotBlank() && !isIpAddress(it) }
        } else null

        val useSmartDns = aiEgressNode == null && bypassAi && aiRoutingMode != "vpn"
        val smartDnsViaVpn = useSmartDns && aiRoutingMode == "dns_vpn"
        val directAntiDpiFront = requestedChainFront as? ChainFrontOutbound.LocalSocks
        val aiLocalSocks = if (!smartDnsViaVpn) directAntiDpiFront else null
        val generalSmartDnsAntiDpi = localRouting && generalSmartDns != null && directAntiDpiFront != null
        val smartDnsInUse = (listOfNotNull(generalSmartDns) + if (useSmartDns) listOf(selectedSmartDns) else emptyList()).distinctBy { it.key }
        fun smartDnsOutbound(provider: com.danieldk.splatevpn.data.SmartDnsProvider): String = when {
            smartDnsViaVpn && provider.key == selectedSmartDns.key -> "proxy"
            useSmartDns && !smartDnsViaVpn && (aiTlsFragment || aiLocalSocks != null) && provider.key == selectedSmartDns.key -> "ai-direct"
            !localRouting && generalSmartDns != null && provider.key == generalSmartDns.key &&
                !(useSmartDns && !smartDnsViaVpn && provider.key == selectedSmartDns.key) -> "proxy"
            generalSmartDnsAntiDpi && provider.key == generalSmartDns?.key ->
                if (useSmartDns && !smartDnsViaVpn) "ai-direct" else "smartdns-antidpi"
            else -> "direct"
        }
        val directBootstrapHosts = smartDnsInUse
            .filter { smartDnsOutbound(it) != "proxy" }
            .map { it.host }
            .distinct()
        val proxyBootstrapHosts = (
            smartDnsInUse.filter { smartDnsOutbound(it) == "proxy" }.map { it.host } +
                listOfNotNull(customDnsBootstrapHost)
        ).distinct()
        val directBootstrapAddress = if (region == com.danieldk.splatevpn.data.RoutingRegion.RUSSIA) {
            "tcp://77.88.8.8:53"
        } else {
            "tcp://1.1.1.1:53"
        }
        // Keep the direct exception limited to AI hosts, not entire vendor domains.
        val aiDirectDomainList = aiSmartDnsDomains

        // These services use the VPN and ordinary remote DNS. Do not resolve them
        // to Smart DNS proxy addresses before sending them through the VPN.
        val aiProxyDomainList = listOf(
            "domain:openai.com",
            "domain:chatgpt.com",
            "domain:oaistatic.com",
            "domain:oaiusercontent.com",
            "domain:sora.com",
            "domain:ai.com",
            "domain:claude.ai",
            "domain:claude.com",
            "domain:anthropic.com",
            "domain:anthropic.ai",
            "domain:perplexity.ai",
            "domain:x.ai",
            "domain:grok.com",
            "domain:poe.com",
            "domain:cursor.sh",
            "domain:cursor.com",
            "domain:midjourney.com",
            "domain:suno.com",
            "domain:suno.ai",
            "domain:elevenlabs.io",
            "domain:character.ai",
            "domain:duck.ai",
            "domain:githubcopilot.com",
            "full:copilot-proxy.githubusercontent.com",
            "full:search.brave.com",
            "full:leo.brave.com",
            "full:ai-chat.bsg.brave.com",
            "domain:lumo.proton.me",
            "full:lumo-api.proton.me",
            "geosite:openai"
        )

        val scopedResolvers = buildMap {
            fun scoped(tag: String, active: Boolean, domains: List<String>) {
                if (!active) return
                val selected = com.danieldk.splatevpn.data.DnsProviderCatalog.encrypted
                    .firstOrNull { it.key == request.egressDns[tag] }
                val url = selected?.address ?: if (generalSmartDns == null) remoteDnsUrl else "https://1.1.1.1/dns-query"
                put(tag, url to domains)
            }
            with(com.danieldk.splatevpn.data.MultiEgressConfig) {
                scoped(AI_OUTBOUND_TAG, aiEgressNode != null, aiDirectDomainList + aiProxyDomainList)
                scoped(VIDEO_OUTBOUND_TAG, videoEgressNode != null, VIDEO_DOMAINS)
                scoped(DISCORD_OUTBOUND_TAG, discordEgressNode != null, DISCORD_DOMAINS)
                scoped(TELEGRAM_OUTBOUND_TAG, telegramEgressNode != null, TELEGRAM_DOMAINS)
                scoped(STREAMING_OUTBOUND_TAG, streamingEgressNode != null, STREAMING_DOMAINS)
            }
        }
        // 2. DNS Configuration
        // RU domains -> Yandex directly; direct AI domains -> DNS-AI DoH directly;
        // VPN AI domains and other traffic → remote DNS through the VPN.
        val dns = JsonObject().apply {
            val servers = JsonArray().apply {
                if (isFakeDns) {
                    add("fakedns")
                }

                // Dynamic IP-bootstrap for SmartDNS & custom DoH hostnames (replaces static dns.hosts IPs).
                if (directBootstrapHosts.isNotEmpty()) {
                    add(JsonObject().apply {
                        addProperty("address", directBootstrapAddress)
                        addProperty("tag", "dns-bootstrap-direct")
                        addProperty("skipFallback", true)
                        addProperty("finalQuery", true)
                        add("domains", JsonArray().apply { directBootstrapHosts.forEach { add("full:$it") } })
                    })
                }
                if (proxyBootstrapHosts.isNotEmpty()) {
                    add(JsonObject().apply {
                        addProperty("address", "https://1.1.1.1/dns-query")
                        addProperty("tag", "dns-query")
                        addProperty("skipFallback", true)
                        addProperty("finalQuery", true)
                        add("domains", JsonArray().apply { proxyBootstrapHosts.forEach { add("full:$it") } })
                    })
                }

                scopedResolvers.forEach { (tag, resolver) ->
                    add(JsonObject().apply {
                        addProperty("address", resolver.first)
                        addProperty("tag", "dns-$tag")
                        addProperty("skipFallback", true)
                        addProperty("finalQuery", true)
                        add("domains", JsonArray().apply { resolver.second.forEach { add(it) } })
                    })
                }

                // Regional DNS is scoped to local exceptions. Other regions keep DNS in the tunnel.
                if (localRouting && region == com.danieldk.splatevpn.data.RoutingRegion.RUSSIA) {
                    add(JsonObject().apply {
                        addProperty("address", "tcp://77.88.8.8:53")
                        addProperty("skipFallback", true)
                        add("domains", JsonArray().apply { region.domains.forEach { add(it) } })
                    })
                }

                // A user proxy override must not inherit a Smart DNS relay address.
                val proxyDnsDomains = customRoutes.filter { it.second == "proxy" }.map { it.first } +
                    if (bypassAi && !useSmartDns && aiEgressNode == null) aiProxyDomainList + aiDirectDomainList else emptyList()
                if (proxyDnsDomains.isNotEmpty()) {
                    add(JsonObject().apply {
                        addProperty("address", if (generalSmartDns != null) "https://1.1.1.1/dns-query" else remoteDnsUrl)
                        addProperty("skipFallback", true)
                        add("domains", JsonArray().apply { proxyDnsDomains.forEach { add(it) } })
                    })
                }

                // Keep Smart DNS answers scoped to services routed directly.
                if (useSmartDns) {
                    val aiDns = JsonObject().apply {
                        addProperty("address", selectedSmartDns.dohUrl)
                        addProperty("port", 443)
                        addProperty("skipFallback", true)
                        val domains = JsonArray().apply {
                            aiDirectDomainList.forEach { add(it) }
                        }
                        add("domains", domains)
                    }
                    add(aiDns)
                }

                // Remote DNS for all other domains — routed through proxy tunnel.
                add(remoteDnsUrl)
                // Retain TCP support for VPN servers without UDP, without silently
                // switching to a different provider (including for custom/SmartDNS).
                if (!remoteDnsUrl.contains("://") && isIpAddress(remoteDnsUrl)) {
                    val host = if (remoteDnsUrl.contains(':')) "[${remoteDnsUrl.removeSurrounding("[", "]")}]" else remoteDnsUrl
                    add("tcp://$host:53")
                }
            }
            add("servers", servers)

            val hosts = JsonObject().apply {
                if (adBlocker) AdBlockingPolicy.addDnsHosts(this, adBlockMatcher, adBlockAllowlist, request.adTrackerCategories)
                // Bootstrap permanent anycast DoH server IPs to avoid chicken-and-egg DNS resolution
                addProperty("cloudflare-dns.com", "1.1.1.1")
                addProperty("dns.google", "8.8.8.8")
                addProperty("dns.quad9.net", "9.9.9.9")
                addProperty("dns.adguard.com", "94.140.14.14")
            }
            add("hosts", hosts)
            addProperty("queryStrategy", if (blockIpv6) "UseIPv4" else "UseIP")
            // Keep scoped RU/bootstrap, explicit routes and AI DNS isolated even
            // when their resolver fails. Unmatched names use the selected provider.
            addProperty("disableFallbackIfMatch", true)
        }
        config.add("dns", dns)

        if (isFakeDns) {
            val fakedns = JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("ipPool", "198.18.0.0/15")
                    addProperty("poolSize", 65535)
                })
                if (!blockIpv6) {
                    add(JsonObject().apply {
                        addProperty("ipPool", "fc00::/18")
                        addProperty("poolSize", 65535)
                    })
                }
            }
            config.add("fakedns", fakedns)
        }

        // 3. Inbounds: SOCKS5 for hev-socks5-tunnel + optional HTTP & SOCKS LAN sharing
        val inbounds = JsonArray()
        val socksInbound = JsonObject().apply {
            addProperty("tag", "socks-in")
            addProperty("port", socksPort)
            addProperty("listen", SplateConstants.XRAY_SOCKS_ADDRESS)
            addProperty("protocol", "socks")
            val settings = localProxyAccess?.socksSettings(true) ?: JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", true)
            }
            if (localProxyAccess != null) {
                val accounts = settings.getAsJsonArray("accounts")
                if (dnsCheckCredentials != null) {
                    accounts.add(JsonObject().apply {
                        addProperty("user", dnsCheckCredentials.username)
                        addProperty("pass", dnsCheckCredentials.password)
                    })
                }
                if (sharedAppIdentityInbound) {
                    settings.addProperty("ip", "127.0.0.1")
                    (appIdentityAccess.usernames + appIdentityAccess.fallback.username).forEach { name ->
                        accounts.add(JsonObject().apply {
                            addProperty("user", name)
                            addProperty("pass", appIdentityAccess.fallback.password)
                        })
                    }
                }
            }
            add("settings", settings)

            if (enableSniffing || isFakeDns || useSmartDns || adBlocker) {
                val sniffing = JsonObject().apply {
                    addProperty("enabled", true)
                    val destOverride = JsonArray().apply {
                        if (isFakeDns) add("fakedns")
                        add("http")
                        add("tls")
                        if (!blockQuic) add("quic")
                    }
                    add("destOverride", destOverride)
                    addProperty("metadataOnly", false)
                    addProperty("routeOnly", routeOnlySniffing && !isFakeDns)
                }
                add("sniffing", sniffing)
            }
        }
        inbounds.add(socksInbound)

        if (dnsProbePort != null) {
            require(dnsProbePort in 1..65535 && dnsProbePort != socksPort &&
                (!shareLan || dnsProbePort != lanHttpPort))
            inbounds.add(JsonObject().apply {
                addProperty("tag", "dns-check-in")
                addProperty("listen", SplateConstants.XRAY_SOCKS_ADDRESS)
                addProperty("port", dnsProbePort)
                addProperty("protocol", "socks")
                add("settings", localProxyAccess?.socksSettings(false)
                    ?: JsonObject().apply { addProperty("auth", "noauth"); addProperty("udp", false) })
            })
        }

        // The tunnel keeps its private listener; shared listeners bind only the selected address.
        if (shareLan) {
            val access = requireNotNull(lanAccess) { "LAN interface and credentials are required" }
            val accounts = JsonArray().apply { add(JsonObject().apply {
                addProperty("user", access.username); addProperty("pass", access.password)
            }) }
            inbounds.add(socksInbound.deepCopy().apply {
                addProperty("tag", "socks-lan")
                addProperty("listen", access.bindAddress)
                addProperty("port", SplateConstants.XRAY_LAN_SOCKS_PORT)
                getAsJsonObject("settings").apply {
                    addProperty("auth", if (access.authentication) "password" else "noauth")
                    if (access.authentication) add("accounts", accounts.deepCopy()) else remove("accounts")
                    addProperty("ip", access.bindAddress)
                }
            })
            val httpLanInbound = JsonObject().apply {
                addProperty("tag", "http-in")
                addProperty("port", lanHttpPort)
                addProperty("listen", access.bindAddress)
                addProperty("protocol", "http")
                val settings = JsonObject().apply {
                    addProperty("timeout", 300)
                    addProperty("allowTransparent", false)
                    if (access.authentication) add("accounts", accounts.deepCopy())
                }
                add("settings", settings)

                if (enableSniffing || isFakeDns || useSmartDns || adBlocker) {
                    val sniffing = JsonObject().apply {
                        addProperty("enabled", true)
                        val destOverride = JsonArray().apply {
                            if (isFakeDns) add("fakedns")
                            add("http")
                            add("tls")
                            if (!blockQuic) add("quic")
                        }
                        add("destOverride", destOverride)
                        addProperty("metadataOnly", false)
                        addProperty("routeOnly", routeOnlySniffing && !isFakeDns)
                    }
                    add("sniffing", sniffing)
                }
            }
            inbounds.add(httpLanInbound)
        }
        if (appIdentityAccess != null && !sharedAppIdentityInbound) inbounds.add(socksInbound.deepCopy().apply {
            addProperty("tag", AppIdentityAccess.INBOUND_TAG)
            addProperty("port", appIdentityAccess.port)
            addProperty("listen", "127.0.0.1")
            add("settings", appIdentityAccess.settings())
        })
        if (statsApiPort != null) {
            inbounds.add(JsonObject().apply {
                addProperty("tag", "api-in")
                addProperty("listen", "127.0.0.1")
                addProperty("port", statsApiPort)
                addProperty("protocol", "dokodemo-door")
                add("settings", JsonObject().apply {
                    addProperty("address", "127.0.0.1")
                })
            })
        }
        config.add("inbounds", inbounds)

        // 4. Outbounds
        val outbounds = JsonArray()
        val rawSec = node?.security?.lowercase()?.trim() ?: "none"
        val security: String = when {
            rawSec == "reality"              -> "reality"
            rawSec == "tls"                  -> "tls"
            rawSec == "none"                 -> "none"
            !node?.publicKey.isNullOrEmpty() -> "reality"
            node?.port == 443                -> "tls"
            else                             -> "none"
        }
        val activeChainFront = resolveActiveChainFront(node, requestedChainFront)
        val forceIpv4ChainDial = activeChainFront is ChainFrontOutbound.LocalSocks && activeChainFront.forceIpv4Targets
        val hasTls = nodeHasTlsSecurity(node)
        val effectiveTlsFragment = activeChainFront == null && enableTlsFragment && hasTls

        val warpOutNode = request.warpOutNode?.takeIf { node != null && it.id != node.id }
        if (warpOutNode != null) {
            val warpProxyOutbound = buildProxyOutbound(
                node = warpOutNode,
                xhttpModeOverride = xhttpModeOverride,
                enableTlsFragment = false,
                enableMux = false,
                muxConcurrency = muxConcurrency,
                resolveTargets = dnsProvider == "custom" || generalSmartDns != null,
                tag = "proxy",
                dialerProxyOverride = "warp-entry"
            )
            val entryOutbound = buildProxyOutbound(
                node = node,
                xhttpModeOverride = xhttpModeOverride,
                enableTlsFragment = effectiveTlsFragment,
                enableMux = enableMux,
                muxConcurrency = muxConcurrency,
                resolveTargets = dnsProvider == "custom" || generalSmartDns != null,
                tag = "warp-entry",
                dialerProxyOverride = if (activeChainFront != null) ChainProxyConfig.CHAIN_OUTBOUND_TAG else null,
                forceIpv4Dialer = forceIpv4ChainDial
            )
            outbounds.add(warpProxyOutbound)
            outbounds.add(entryOutbound)
        } else {
            val proxyOutbound = buildProxyOutbound(
                node = node,
                xhttpModeOverride = xhttpModeOverride,
                enableTlsFragment = effectiveTlsFragment,
                enableMux = enableMux,
                muxConcurrency = muxConcurrency,
                resolveTargets = dnsProvider == "custom" || generalSmartDns != null,
                dialerProxyOverride = if (activeChainFront != null) ChainProxyConfig.CHAIN_OUTBOUND_TAG else null,
                forceIpv4Dialer = forceIpv4ChainDial
            )
            outbounds.add(proxyOutbound)
        }

        val serviceEgress = listOf(
            aiEgressNode to com.danieldk.splatevpn.data.MultiEgressConfig.AI_OUTBOUND_TAG,
            videoEgressNode to com.danieldk.splatevpn.data.MultiEgressConfig.VIDEO_OUTBOUND_TAG,
            discordEgressNode to com.danieldk.splatevpn.data.MultiEgressConfig.DISCORD_OUTBOUND_TAG,
            telegramEgressNode to com.danieldk.splatevpn.data.MultiEgressConfig.TELEGRAM_OUTBOUND_TAG,
            streamingEgressNode to com.danieldk.splatevpn.data.MultiEgressConfig.STREAMING_OUTBOUND_TAG
        )
        serviceEgress.forEach { (egressNode, egressTag) ->
            if (egressNode != null && egressNode.id != node?.id && egressNode.fullConfigJson.isNullOrBlank()) {
                outbounds.add(
                    buildProxyOutbound(
                        node = egressNode,
                        xhttpModeOverride = xhttpModeOverride,
                        enableTlsFragment = effectiveTlsFragment,
                        enableMux = enableMux,
                        muxConcurrency = muxConcurrency,
                        resolveTargets = dnsProvider == "custom" || generalSmartDns != null,
                        tag = egressTag,
                        dialerProxyOverride = if (activeChainFront != null) ChainProxyConfig.CHAIN_OUTBOUND_TAG else null,
                        forceIpv4Dialer = forceIpv4ChainDial
                    )
                )
            }
        }

        var chainFrontAdded = false
        if (activeChainFront is ChainFrontOutbound.LocalSocks) {
            outbounds.add(buildChainFrontSocksOutbound(activeChainFront))
            chainFrontAdded = true
        }

        if (effectiveTlsFragment) {
            outbounds.add(
                buildFragmentOutbound(
                    tag = "fragment",
                    tlsFragmentPackets = tlsFragmentPackets,
                    tlsFragmentLength = tlsFragmentLength,
                    tlsFragmentInterval = tlsFragmentInterval
                )
            )
        }

        val directOutbound = JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            val sockopt = JsonObject().apply {
                addProperty("domainStrategy", "UseIP")
            }
            val streamSettings = JsonObject().apply {
                add("sockopt", sockopt)
            }
            add("streamSettings", streamSettings)
        }
        outbounds.add(directOutbound)

        if (useSmartDns) {
            if (aiLocalSocks != null && !chainFrontAdded) {
                outbounds.add(buildChainFrontSocksOutbound(aiLocalSocks))
                chainFrontAdded = true
            }
            outbounds.add(JsonObject().apply {
                addProperty("tag", "ai-direct")
                addProperty("protocol", "freedom")
                add("settings", JsonObject())
                add("streamSettings", JsonObject().apply {
                    if (aiTlsFragment && !smartDnsViaVpn && aiLocalSocks == null) {
                        add("finalmask", buildTcpFragmentFinalMask("tlshello", "10-20", "1-2"))
                    }
                    // Preserve the relay selection: never fall back to OS DNS after a SmartDNS failure.
                    add("sockopt", JsonObject().apply {
                        addProperty("domainStrategy", "ForceIPv4")
                        // Resolve the SmartDNS relay here, before the VPN outbound can
                        // resolve the original AI hostname using ordinary remote DNS.
                        when {
                            smartDnsViaVpn -> addProperty("dialerProxy", "proxy")
                            aiLocalSocks != null -> addProperty("dialerProxy", ChainProxyConfig.CHAIN_OUTBOUND_TAG)
                        }
                    })
                })
            })
        }

        if (directAntiDpiFront != null && generalSmartDnsAntiDpi && (!useSmartDns || smartDnsViaVpn)) {
            if (!chainFrontAdded) {
                outbounds.add(buildChainFrontSocksOutbound(directAntiDpiFront))
                chainFrontAdded = true
            }
            outbounds.add(JsonObject().apply {
                addProperty("tag", "smartdns-antidpi")
                addProperty("protocol", "freedom")
                add("streamSettings", JsonObject().apply {
                    add("sockopt", JsonObject().apply {
                        addProperty("domainStrategy", "ForceIPv4")
                        addProperty("dialerProxy", ChainProxyConfig.CHAIN_OUTBOUND_TAG)
                    })
                })
            })
        }

        val dnsOutbound = JsonObject().apply {
            addProperty("tag", "dns-out")
            addProperty("protocol", "dns")
            add("settings", buildDnsOutboundSettings())
        }
        outbounds.add(dnsOutbound)

        val blockOutbound = JsonObject().apply {
            addProperty("tag", "block")
            addProperty("protocol", "blackhole")
        }
        outbounds.add(blockOutbound)

        // Hot-standby outbounds for zero-restart failover via Xray burstObservatory + leastPing balancer.
        val activeHotStandby = if (node != null && activeChainFront == null && request.warpOutNode == null &&
            vpnOverTor == null && node.fullConfigJson.isNullOrBlank()
        ) {
            hotStandbyNodes
                .filter {
                    it.id != node.id &&
                        com.danieldk.splatevpn.data.MultiEgressConfig.isXrayCompatible(it) &&
                        it.fullConfigJson.isNullOrBlank()
                }
                .distinctBy { it.id }
                .take(2)
        } else {
            emptyList()
        }
        activeHotStandby.forEachIndexed { idx, standbyNode ->
            outbounds.add(buildProxyOutbound(
                node = standbyNode,
                xhttpModeOverride = xhttpModeOverride,
                enableTlsFragment = effectiveTlsFragment,
                enableMux = enableMux,
                muxConcurrency = muxConcurrency,
                tag = "proxy-standby-${idx + 1}"
            ))
        }
        config.add("outbounds", outbounds)

        if (activeHotStandby.isNotEmpty()) {
            config.add("burstObservatory", JsonObject().apply {
                add("subjectSelector", JsonArray().apply {
                    add("proxy")
                    // Xray matches prefixes. "proxy" already includes proxy-standby-*.
                })
                add("pingConfig", JsonObject().apply {
                    addProperty("destination", TunnelProbe.PRIMARY_URL)
                    addProperty("interval", "15s")
                    addProperty("sampling", 3)
                    addProperty("timeout", "4s")
                })
            })
        }

        // Native Xray per-outbound traffic stats + optional local StatsService API.
        if (statsApiPort != null) {
            config.add("stats", JsonObject())
            config.add("api", JsonObject().apply {
                addProperty("tag", "splate-api")
                add("services", JsonArray().apply { add("StatsService") })
            })
        }

        // 5. Routing
        val useHotStandbyBalancer = activeHotStandby.isNotEmpty()
        fun JsonObject.setPrimaryProxyTarget() {
            if (useHotStandbyBalancer) {
                addProperty("balancerTag", HOT_STANDBY_BALANCER_TAG)
            } else {
                addProperty("outboundTag", "proxy")
            }
        }
        val routing = JsonObject().apply {
            addProperty("domainStrategy", if (com.danieldk.splatevpn.data.AdvancedRoutingRules.requiresIpResolution(advancedRules)) "IPOnDemand" else "IPIfNonMatch")
            if (useHotStandbyBalancer) {
                add("balancers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("tag", HOT_STANDBY_BALANCER_TAG)
                        add("selector", JsonArray().apply {
                            add("proxy")
                            // Xray matches prefixes. "proxy" already includes proxy-standby-*.
                        })
                        add("strategy", JsonObject().apply {
                            addProperty("type", "leastPing")
                        })
                        addProperty("fallbackTag", "proxy")
                    })
                })
            }
            val rules = JsonArray()

            if (statsApiPort != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("api-in") })
                    addProperty("outboundTag", "splate-api")
                })
            }

            scopedResolvers.keys.forEach { tag ->
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("dns-$tag") })
                    addProperty("outboundTag", "resolver-$tag")
                })
            }

            // Resolver comparisons must use the VPN even when user routes send DNS directly.
            if (dnsProbePort != null) rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("dns-check-in") })
                addProperty("outboundTag", "dns-check-proxy")
            })
            if (dnsCheckCredentials != null) rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add("socks-in") })
                add("user", JsonArray().apply { add(dnsCheckCredentials.username) })
                addProperty("outboundTag", "dns-check-proxy")
            })

            // 5.1 Prevent proxy loop: primary + hot-standby server addresses must go direct
            (listOfNotNull(node) + activeHotStandby).map { it.address.trim() }.filter { it.isNotBlank() }.distinct().forEach { addr ->
                val nodeAddrRule = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "direct")
                    if (isIpAddress(addr)) {
                        val ipArr = JsonArray().apply { add(addr) }
                        add("ip", ipArr)
                    } else {
                        val domainArr = JsonArray().apply { add("domain:$addr") }
                        add("domain", domainArr)
                    }
                }
                rules.add(nodeAddrRule)
            }

            targetServerIds.forEach { targetId ->
                if (node?.id != targetId) {
                    val targetNode = allAvailableServers.firstOrNull { it.id == targetId && com.danieldk.splatevpn.data.MultiEgressConfig.isXrayCompatible(it) }
                    if (targetNode != null && !targetNode.address.isNullOrBlank()) {
                        val targetAddrRule = JsonObject().apply {
                            addProperty("type", "field")
                            addProperty("outboundTag", "direct")
                            if (isIpAddress(targetNode.address)) {
                                val ipArr = JsonArray().apply { add(targetNode.address) }
                                add("ip", ipArr)
                            } else {
                                val domainArr = JsonArray().apply { add("domain:${targetNode.address}") }
                                add("domain", domainArr)
                            }
                        }
                        rules.add(targetAddrRule)
                    }
                }
            }

            // 5.1b XDrive cloud-storage API endpoints must bypass the VPN (they form the tunnel itself).
            if (node?.network?.lowercase() == "xdrive") {
                val xdriveApiRule = runCatching {
                    val root = com.google.gson.JsonParser.parseString(node.fullConfigJson.orEmpty())
                        .takeIf { it.isJsonObject }?.asJsonObject ?: return@runCatching null
                    val outboundsArr = root["outbounds"]?.takeIf { it.isJsonArray }?.asJsonArray
                        ?: return@runCatching null
                    val xdriveOutbound = outboundsArr
                        .mapNotNull { it.takeIf { el -> el.isJsonObject }?.asJsonObject }
                        .firstOrNull { ob ->
                            ob["streamSettings"]?.takeIf { it.isJsonObject }?.asJsonObject
                                ?.get("network")?.takeIf { it.isJsonPrimitive }?.asString
                                ?.equals("xdrive", ignoreCase = true) == true
                        } ?: return@runCatching null
                    val template = xdriveOutbound["streamSettings"]?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("xdriveSettings")?.takeIf { it.isJsonObject }?.asJsonObject
                        ?.get("template")?.takeIf { it.isJsonObject }?.asJsonObject
                        ?: return@runCatching null
                    val hosts = template.entrySet()
                        .mapNotNull { (_, v) ->
                            v.takeIf { it.isJsonObject }?.asJsonObject
                                ?.get("url")?.takeIf { it.isJsonPrimitive }?.asString
                        }
                        .mapNotNull { url ->
                            runCatching {
                                java.net.URI(url.substringBefore("{")).host
                                    ?.takeIf { it.isNotBlank() && !isIpAddress(it) }
                            }.getOrNull()
                        }
                        .distinct()
                    if (hosts.isEmpty()) null else JsonObject().apply {
                        addProperty("type", "field")
                        addProperty("outboundTag", "direct")
                        add("domain", JsonArray().apply { hosts.forEach { add("domain:$it") } })
                    }
                }.getOrNull()
                if (xdriveApiRule != null) rules.add(xdriveApiRule)
            }

            // Filter before DNS/IP/direct exceptions; never allow ads through a RU bypass.
            if (adBlocker) AdBlockingPolicy.rule("block", adBlockMatcher, adBlockAllowlist, request.adTrackerCategories)
                .takeIf { it.getAsJsonArray("domain").size() > 0 }?.let { rules.add(it) }

            // 5.2 Intercept DNS queries from TUN and LAN SOCKS → internal Xray DNS resolver
            val dnsInterceptionRule = JsonObject().apply {
                addProperty("type", "field")
                val inboundArr = JsonArray().apply {
                    add("socks-in")
                    if (shareLan) add("socks-lan")
                    if (appIdentityAccess != null && !sharedAppIdentityInbound) add(AppIdentityAccess.INBOUND_TAG)
                }
                add("inboundTag", inboundArr)
                addProperty("port", "53")
                addProperty("outboundTag", "dns-out")
            }
            rules.add(dnsInterceptionRule)

            // The virtual resolver supports intercepted DNS, not DoT. Reject Android's
            // opportunistic TLS probe immediately so it falls back to port 53.
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("ip", JsonArray().apply { add(SplateConstants.TUN_DNS_ADDRESS) })
                addProperty("port", "853")
                addProperty("outboundTag", "block")
            })

            // 5.25 Dynamic DNS bootstrap routing (direct SmartDNS bootstrap vs tunneled bootstrap)
            if (directBootstrapHosts.isNotEmpty()) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("dns-bootstrap-direct") })
                    addProperty("outboundTag", "direct")
                })
            }
            if (proxyBootstrapHosts.isNotEmpty()) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    add("inboundTag", JsonArray().apply { add("dns-query") })
                    setPrimaryProxyTarget()
                })
            }

            // 5.3 Regional direct DNS (Yandex port 53) only when regional RU split routing is active.
            // Server hostname bootstrapping uses Xray's localhost resolver (addProxyBootstrapDns),
            // so public DNS resolvers (1.1.1.1 / 8.8.8.8) stay inside the tunnel and never leak.
            if (localRouting && region == com.danieldk.splatevpn.data.RoutingRegion.RUSSIA) {
                val directRegionalDnsRule = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "direct")
                    val ipArr = JsonArray().apply {
                        add("77.88.8.8")
                        add("77.88.8.1")
                    }
                    add("ip", ipArr)
                    addProperty("port", "53")
                }
                rules.add(directRegionalDnsRule)
            }

            // Route DoH by hostname alone: Xray combines domain and IP fields with AND.
            if (smartDnsInUse.isNotEmpty()) {
                smartDnsInUse.groupBy { provider ->
                    smartDnsOutbound(provider)
                }.forEach { (outbound, providers) ->
                    val aiDnsRule = JsonObject().apply {
                        addProperty("type", "field")
                        if (outbound == "proxy") setPrimaryProxyTarget() else addProperty("outboundTag", outbound)
                        addProperty("port", "443")
                        addProperty("network", "tcp")
                        val domainArr = JsonArray().apply {
                            providers.forEach { add("full:${it.host}") }
                        }
                        add("domain", domainArr)
                    }
                    rules.add(aiDnsRule)
                }
            }

            // 5.5 Remote DoH DNS servers → proxy / proxy-pool (encrypted DNS via VPN tunnel)
            val remoteDnsRule = JsonObject().apply {
                addProperty("type", "field")
                setPrimaryProxyTarget()
                val ipArr = JsonArray().apply {
                    add("8.8.8.8")
                    add("8.8.4.4")
                    add("1.1.1.1")
                    add("1.0.0.1")
                    add("9.9.9.9")
                    add("149.112.112.112")
                    add("94.140.14.14")
                    add("94.140.15.15")
                }
                add("ip", ipArr)
            }
            rules.add(remoteDnsRule)

            // Custom DoH host routing via proxy tunnel
            if (dnsProvider.lowercase() == "custom" && customDohUrl.isNotBlank()) {
                try {
                    val customDnsHost = java.net.URI(customDohUrl.trim()).host
                    if (!customDnsHost.isNullOrBlank() && !isIpAddress(customDnsHost)) {
                        val customDnsHostRule = JsonObject().apply {
                            addProperty("type", "field")
                            addProperty("outboundTag", "dns-bootstrap")
                            val domainArr = JsonArray().apply { add("full:$customDnsHost") }
                            add("domain", domainArr)
                        }
                        rules.add(customDnsHostRule)
                    }
                } catch (e: Exception) {
                    // Ignore URI parse exceptions
                }
            }

            // 5.6 Android captive portal, connectivity & speedtest endpoints → proxy
            val captivePortalRule = JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", "proxy")
                val domainArr = JsonArray().apply {
                    add("domain:connectivitycheck.gstatic.com")
                    add("domain:cp.cloudflare.com")
                    add("domain:msftconnecttest.com")
                    add("domain:clients3.google.com")
                    add("domain:www.gstatic.com")
                    add("domain:speed.cloudflare.com")
                    add("domain:cachefly.net")
                    add("domain:cachefly.cachefly.net")
                    add("domain:proof.ovh.net")
                    add("domain:ash-speed.hetzner.com")
                }
                add("domain", domainArr)
            }
            rules.add(captivePortalRule)

            // 5.8 Block IPv6 if configured
            if (blockIpv6) {
                val blockIpv6Rule = JsonObject().apply {
                    addProperty("type", "field")
                    val ipArr = JsonArray().apply { add("::/0") }
                    add("ip", ipArr)
                    addProperty("outboundTag", "block")
                }
                rules.add(blockIpv6Rule)
            }

            // 5.9 Block QUIC if configured (reduces UDP 443 issues on some servers)
            if (blockQuic) {
                val blockQuicRule = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "udp")
                    addProperty("port", "443")
                    addProperty("outboundTag", "block")
                }
                rules.add(blockQuicRule)
            }

            // 5.10 NTP time sync → direct (must not go through proxy to avoid time drift issues)
            val ntpRule = JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "udp")
                addProperty("port", "123")
                addProperty("outboundTag", "direct")
            }
            if (localRouting) rules.add(ntpRule)

            // 5.11 User custom domain routes (highest priority after DNS rules)
            // Preserve rule order, including expiring overrides placed before permanent rules.
            customRoutes.forEach { (domain, outbound) ->
                if (outbound in setOf("direct", "proxy", "block")) rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    if (outbound == "proxy") setPrimaryProxyTarget() else addProperty("outboundTag", outbound)
                    add("domain", JsonArray().apply { add(domain) })
                })
            }

            // Validated subscription rules follow explicit user overrides, before broad presets.
            compiledAdvancedRules.forEach { rules.add(it.deepCopy()) }
            subscriptionRules.forEach { rules.add(it.deepCopy()) }

            // 5.12 Smart Multi-Egress: dedicated Xray outbounds for AI and YouTube/Video
            if (aiEgressNode != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.AI_OUTBOUND_TAG)
                    add("domain", JsonArray().apply {
                        aiDirectDomainList.forEach { add(it) }
                        aiProxyDomainList.forEach { add(it) }
                    })
                })
            }
            if (videoEgressNode != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.VIDEO_OUTBOUND_TAG)
                    add("domain", JsonArray().apply {
                        com.danieldk.splatevpn.data.MultiEgressConfig.VIDEO_DOMAINS.forEach { add(it) }
                    })
                })
            }
            if (discordEgressNode != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.DISCORD_OUTBOUND_TAG)
                    add("domain", JsonArray().apply {
                        com.danieldk.splatevpn.data.MultiEgressConfig.DISCORD_DOMAINS.forEach { add(it) }
                    })
                })
            }
            if (telegramEgressNode != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.TELEGRAM_OUTBOUND_TAG)
                    add("domain", JsonArray().apply {
                        com.danieldk.splatevpn.data.MultiEgressConfig.TELEGRAM_DOMAINS.forEach { add(it) }
                    })
                })
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.TELEGRAM_OUTBOUND_TAG)
                    add("ip", JsonArray().apply {
                        com.danieldk.splatevpn.data.MultiEgressConfig.TELEGRAM_CIDRS.forEach { add(it) }
                    })
                })
            }
            if (streamingEgressNode != null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", com.danieldk.splatevpn.data.MultiEgressConfig.STREAMING_OUTBOUND_TAG)
                    add("domain", JsonArray().apply {
                        com.danieldk.splatevpn.data.MultiEgressConfig.STREAMING_DOMAINS.forEach { add(it) }
                    })
                })
            }

            // 5.13 AI services bypass:
            // Smart DNS uses a separate direct outbound, independent of server TLS.
            if (useSmartDns && aiEgressNode == null) {
                rules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "udp")
                    addProperty("port", "443")
                    addProperty("outboundTag", "block")
                    add("domain", JsonArray().apply { aiDirectDomainList.forEach { add(it) } })
                })
                val directAiRule = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "ai-direct")
                    val domainArr = JsonArray().apply {
                        aiDirectDomainList.forEach { add(it) }
                    }
                    add("domain", domainArr)
                }
                rules.add(directAiRule)
            }

            // Explicit VPN mode also covers Google AI before broad Google/RU rules.
            if (bypassAi && aiEgressNode == null) {
                val proxyAiRule = JsonObject().apply {
                    addProperty("type", "field")
                    setPrimaryProxyTarget()
                    val domainArr = JsonArray().apply {
                        aiProxyDomainList.forEach { add(it) }
                        if (!useSmartDns) aiDirectDomainList.forEach { add(it) }
                    }
                    add("domain", domainArr)
                }
                rules.add(proxyAiRule)
            }


            if (localRouting) {
                // Telegram MUST precede geoip:ru so Telegram IPs from geoip:telegram never match direct regional rules.
                val proxyTelegramIps = JsonObject().apply {
                    addProperty("type", "field")
                    setPrimaryProxyTarget()
                    val ipArr = JsonArray().apply { add("geoip:telegram") }
                    add("ip", ipArr)
                }
                rules.add(proxyTelegramIps)

                val proxyTelegramDomains = JsonObject().apply {
                    addProperty("type", "field")
                    setPrimaryProxyTarget()
                    val domainArr = JsonArray().apply { add("geosite:telegram") }
                    add("domain", domainArr)
                }
                rules.add(proxyTelegramDomains)

                // RU domains → direct (no VPN overhead for local services)
                val directRuDomains = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "direct")
                    val domainArr = JsonArray().apply {
                        region.domains.forEach { add(it) }
                    }
                    add("domain", domainArr)
                }
                if (region.domains.isNotEmpty()) rules.add(directRuDomains)

                // RU IPs & private LAN → direct
                val directRuIps = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "direct")
                    val ipArr = JsonArray().apply {
                        region.geoIp?.let { add(it) }
                        add("geoip:private")
                    }
                    add("ip", ipArr)
                }
                rules.add(directRuIps)

                // Popular blocked/foreign services → proxy / proxy-pool
                val proxyTargetDomains = JsonObject().apply {
                    addProperty("type", "field")
                    setPrimaryProxyTarget()
                    val domainArr = JsonArray().apply {
                        add("geosite:youtube")
                        add("geosite:google")
                        add("geosite:discord")
                        add("geosite:instagram")
                        add("geosite:twitter")
                        add("geosite:facebook")
                        add("geosite:notion")
                        add("geosite:spotify")
                        add("geosite:netflix")
                        add("domain:rutracker.org")
                        add("domain:nnmclub.to")
                        add("domain:kinozal.tv")
                        add("domain:linkedin.com")
                        add("domain:pinterest.com")
                    }
                    add("domain", domainArr)
                }
                rules.add(proxyTargetDomains)
            } else {
                // Global mode: only private/LAN is direct, everything else → proxy
                val privateRule = JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("outboundTag", "direct")
                    val ipArr = JsonArray().apply { add("geoip:private") }
                    add("ip", ipArr)
                }
                rules.add(privateRule)
            }

            // Default fallback → hot-standby balancer pool when warm reserves are loaded, else primary proxy
            val defaultProxyRule = JsonObject().apply {
                addProperty("type", "field")
                addProperty("network", "tcp,udp")
                setPrimaryProxyTarget()
            }
            rules.add(defaultProxyRule)

            add("rules", rules)
        }
        config.add("routing", routing)

        // 6. Policy — tune connection lifecycle and buffer sizes for Xray 26.x
        val policy = JsonObject().apply {
            val levels = JsonObject().apply {
                val level0 = JsonObject().apply {
                    addProperty("handshake", 8)
                    addProperty("connIdle", 300)
                    addProperty("uplinkOnly", 5)
                    addProperty("downlinkOnly", 30)
                    addProperty("bufferSize", 2048)
                }
                add("0", level0)
            }
            add("levels", levels)
            if (statsApiPort != null) {
                val system = JsonObject().apply {
                    addProperty("statsOutboundUplink", true)
                    addProperty("statsOutboundDownlink", true)
                }
                add("system", system)
            }
        }
        config.add("policy", policy)

        ImportedOutboundPolicy.apply(config, node?.fullConfigJson, enableMux, effectiveTlsFragment, xhttpModeOverride)
        // Copy the effective imported transport/chain as well. Resolver probes and the
        // custom resolver's own hostname must not depend on that resolver to connect.
        val effectiveOutbounds = config.getAsJsonArray("outbounds")
        val effectiveProxy = effectiveOutbounds.first { it.asJsonObject["tag"].asString == "proxy" }.asJsonObject
        fun addDnsProxy(tag: String) = effectiveOutbounds.add(effectiveProxy.deepCopy().apply {
            addProperty("tag", tag)
            addProperty("targetStrategy", "AsIs")
        })
        if (dnsProbePort != null || dnsCheckCredentials != null) addDnsProxy("dns-check-proxy")
        if (customDnsBootstrapHost != null) addDnsProxy("dns-bootstrap")

        serviceEgress.forEach { (server, tag) ->
            if (server != null && server.id == node?.id) {
                effectiveOutbounds.add(effectiveProxy.deepCopy().apply { addProperty("tag", tag) })
            } else ImportedOutboundPolicy.applySecondary(config, server?.fullConfigJson, tag)
            if (tag in scopedResolvers) {
                val transport = effectiveOutbounds.first { it.asJsonObject["tag"]?.asString == tag }
                effectiveOutbounds.add(transport.asJsonObject.deepCopy().apply { addProperty("tag", "resolver-$tag") })
            }
        }
        targetServerIds.forEach { targetId ->
            val targetTag = "dedicated-server-$targetId"
            if (node != null && node.id == targetId) {
                effectiveOutbounds.add(effectiveProxy.deepCopy().apply {
                    addProperty("tag", targetTag)
                })
            } else {
                val targetNode = allAvailableServers.firstOrNull { it.id == targetId && com.danieldk.splatevpn.data.MultiEgressConfig.isXrayCompatible(it) }
                if (targetNode != null) {
                    val imported = if (!targetNode.fullConfigJson.isNullOrBlank()) {
                        ImportedOutboundPolicy.applySecondary(config, targetNode.fullConfigJson, targetTag)
                    } else false

                    if (!imported) {
                        effectiveOutbounds.add(buildProxyOutbound(
                            node = targetNode,
                            xhttpModeOverride = "auto",
                            enableTlsFragment = false,
                            tag = targetTag
                        ))
                    }
                } else {
                    effectiveOutbounds.add(effectiveProxy.deepCopy().apply {
                        addProperty("tag", targetTag)
                    })
                }
            }
        }
        if (tlsMixedSni) applyMixedSni(config)
        addProxyBootstrapDns(config)
        if (vpnOverTor != null) applyVpnOverTor(config, vpnOverTor)
        return com.danieldk.splatevpn.vpn.xray.GeneratedXrayConfig(
            json = gson.toJson(config),
            root = config,
            socksPort = socksPort,
            dnsProbePort = dnsProbePort
        )
    }

    private fun isIpAddress(address: String): Boolean =
        com.danieldk.splatevpn.vpn.xray.XrayBootstrapHelper.isIpAddress(address)

    internal fun applyMixedSni(config: JsonObject) =
        com.danieldk.splatevpn.vpn.xray.XrayBootstrapHelper.applyMixedSni(config)

    internal fun nodeHasTlsSecurity(node: ServerNode?): Boolean =
        com.danieldk.splatevpn.vpn.xray.XrayOutboundBuilder.nodeHasTlsSecurity(node)

    internal fun resolveActiveChainFront(node: ServerNode?, requested: ChainFrontOutbound?): ChainFrontOutbound? =
        com.danieldk.splatevpn.vpn.xray.XrayOutboundBuilder.resolveActiveChainFront(node, requested)

    /**
     * Layers Tor on top of the active VPN outbound (`VPN -> Tor`):
     * - Tor dials out through dedicated authenticated inbound [ChainProxyConfig.TOR_UPSTREAM_INBOUND_TAG] -> `"proxy"` (VPN server).
     * - User traffic that would normally exit via `"proxy"` exits via [ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG] (Tor relay).
     * - FakeDNS is ensured so `.onion` and hostnames are preserved until Tor resolves them.
     * - Non-DNS user UDP is blocked because Tor only carries TCP.
     */
    private fun applyVpnOverTor(config: JsonObject, vpnOverTor: VpnOverTorConfig) {
        val inbounds = config.getAsJsonArray("inbounds")
        // Ensure FakeDNS sniffing on user inbounds so .onion & domain names reach Tor intact.
        inbounds.forEach { element ->
            val inbound = element.asJsonObject
            val sniffing = inbound.getAsJsonObject("sniffing") ?: JsonObject().also { inbound.add("sniffing", it) }
            sniffing.addProperty("enabled", true)
            sniffing.addProperty("routeOnly", false)
            val overrides = sniffing.getAsJsonArray("destOverride") ?: JsonArray().also { sniffing.add("destOverride", it) }
            if (overrides.none { it.isJsonPrimitive && it.asString == "fakedns" }) {
                overrides.add("fakedns")
            }
        }
        inbounds.add(JsonObject().apply {
            addProperty("tag", ChainProxyConfig.TOR_UPSTREAM_INBOUND_TAG)
            addProperty("listen", "127.0.0.1")
            addProperty("port", vpnOverTor.upstreamPort)
            addProperty("protocol", "socks")
            add("settings", vpnOverTor.upstreamCredentials.socksSettings(false))
        })

        // Ensure FakeDNS pool & server entry (preserving any leading localhost bootstrap entry).
        if (!config.has("fakedns")) {
            config.add("fakedns", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("ipPool", "198.18.0.0/15")
                    addProperty("poolSize", 65535)
                })
            })
        }
        val dns = config.getAsJsonObject("dns")
        val dnsServers = dns?.getAsJsonArray("servers")
        if (dnsServers != null && dnsServers.none { it.isJsonPrimitive && it.asString == "fakedns" }) {
            val updated = JsonArray()
            var inserted = false
            dnsServers.forEach { server ->
                val isBootstrap = server.isJsonObject && server.asJsonObject["address"]?.asString == "localhost"
                if (isBootstrap) {
                    updated.add(server)
                } else {
                    if (!inserted) {
                        updated.add("fakedns")
                        inserted = true
                    }
                    updated.add(server)
                }
            }
            if (!inserted) updated.add("fakedns")
            dns.add("servers", updated)
        }

        // Add Tor exit outbound (authenticated local TorSocksAuthRelay).
        val outbounds = config.getAsJsonArray("outbounds")
        outbounds.add(JsonObject().apply {
            addProperty("tag", ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG)
            addProperty("protocol", "socks")
            addProperty("targetStrategy", "AsIs")
            add("settings", JsonObject().apply {
                add("servers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("address", "127.0.0.1")
                        addProperty("port", vpnOverTor.exitPort)
                        add("users", JsonArray().apply {
                            add(JsonObject().apply {
                                addProperty("user", vpnOverTor.exitCredentials.username)
                                addProperty("pass", vpnOverTor.exitCredentials.password)
                            })
                        })
                    })
                })
            })
        })

        // Rewrite routing rules: Tor's own upstream inbound always goes to the VPN server (`proxy`);
        // user proxy traffic goes to `tor-exit`, and non-DNS user UDP is blocked.
        val routing = config.getAsJsonObject("routing")
        val existingRules = routing.getAsJsonArray("rules")
        val newRules = JsonArray()
        newRules.add(JsonObject().apply {
            addProperty("type", "field")
            add("inboundTag", JsonArray().apply { add(ChainProxyConfig.TOR_UPSTREAM_INBOUND_TAG) })
            addProperty("outboundTag", "proxy")
        })
        existingRules.forEachIndexed { index, element ->
            val rule = element.asJsonObject.deepCopy()
            val isDefaultCatchAll = index == existingRules.size() - 1 &&
                rule["outboundTag"]?.asString == "proxy" &&
                rule["network"]?.asString == "tcp,udp"
            if (isDefaultCatchAll) {
                newRules.add(JsonObject().apply {
                    addProperty("type", "field")
                    addProperty("network", "udp")
                    addProperty("outboundTag", "block")
                })
                rule.addProperty("network", "tcp")
                rule.addProperty("outboundTag", ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG)
                newRules.add(rule)
            } else {
                if (rule["outboundTag"]?.asString == "proxy") {
                    rule.addProperty("outboundTag", ChainProxyConfig.TOR_EXIT_OUTBOUND_TAG)
                }
                newRules.add(rule)
            }
        }
        routing.add("rules", newRules)
    }

    internal fun buildChainFrontSocksOutbound(socks: ChainFrontOutbound.LocalSocks): JsonObject =
        com.danieldk.splatevpn.vpn.xray.XrayOutboundBuilder.buildChainFrontSocksOutbound(socks)

    internal fun buildProxyOutbound(
        node: ServerNode?,
        xhttpModeOverride: String,
        enableTlsFragment: Boolean = false,
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        resolveTargets: Boolean = false,
        tag: String = "proxy",
        dialerProxyOverride: String? = null,
        forceIpv4Dialer: Boolean = false
    ): JsonObject = com.danieldk.splatevpn.vpn.xray.XrayOutboundBuilder.buildProxyOutbound(
        node = node,
        xhttpModeOverride = xhttpModeOverride,
        enableTlsFragment = enableTlsFragment,
        enableMux = enableMux,
        muxConcurrency = muxConcurrency,
        resolveTargets = resolveTargets,
        tag = tag,
        dialerProxyOverride = dialerProxyOverride,
        forceIpv4Dialer = forceIpv4Dialer
    )

    /**
     * Generates an isolated, ephemeral lightweight test config for measuring Real Delay (HTTP 204).
     * Binds a local SOCKS5 inbound strictly on 127.0.0.1:[socksPort], routes through [node],
     * and bypasses TUN / system routing entirely.
     *
     * Transport parameters ([xhttpModeOverride], TLS fragment, Mux) must mirror the production config
     * produced by [generateConfig], otherwise the probe may pass while the real tunnel fails (or vice versa).
     */
    internal fun addProxyBootstrapDns(config: JsonObject) =
        com.danieldk.splatevpn.vpn.xray.XrayBootstrapHelper.addProxyBootstrapDns(config)

    fun generateTestConfig(
        node: ServerNode,
        socksPort: Int,
        xhttpModeOverride: String = "auto",
        enableTlsFragment: Boolean = false,
        tlsFragmentLength: String = "100-200",
        tlsFragmentInterval: String = "10-20",
        tlsFragmentPackets: String = "tlshello",
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        routingRegion: String = "ru",
        localProxyAccess: LocalProxyCredentials? = null,
        tlsMixedSni: Boolean = false,
        chainFront: ChainFrontOutbound? = null
    ): String = probeBuilder.generateTestConfig(
        node = node,
        socksPort = socksPort,
        xhttpModeOverride = xhttpModeOverride,
        enableTlsFragment = enableTlsFragment,
        tlsFragmentLength = tlsFragmentLength,
        tlsFragmentInterval = tlsFragmentInterval,
        tlsFragmentPackets = tlsFragmentPackets,
        enableMux = enableMux,
        muxConcurrency = muxConcurrency,
        routingRegion = routingRegion,
        localProxyAccess = localProxyAccess,
        tlsMixedSni = tlsMixedSni,
        chainFront = chainFront
    )

    data class BatchProbeEntry(
        val node: ServerNode,
        val socksPort: Int,
        val localProxyAccess: LocalProxyCredentials,
        val enableTlsFragment: Boolean = false,
        val tlsFragmentLength: String = "100-200",
        val tlsFragmentInterval: String = "10-20",
        val tlsFragmentPackets: String = "tlshello",
        val chainFront: ChainFrontOutbound? = null
    )

    /**
     * Generates a single Xray configuration hosting N isolated SOCKS5 probe inbounds mapped 1:1
     * to N distinct proxy outbounds. Avoids spawning N separate Go runtimes during batch Real Delay scans.
     */
    fun generateBatchTestConfig(
        entries: List<BatchProbeEntry>,
        xhttpModeOverride: String = "auto",
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        routingRegion: String = "ru",
        tlsMixedSni: Boolean = false
    ): String = probeBuilder.generateBatchTestConfig(
        entries = entries,
        xhttpModeOverride = xhttpModeOverride,
        enableMux = enableMux,
        muxConcurrency = muxConcurrency,
        routingRegion = routingRegion,
        tlsMixedSni = tlsMixedSni
    )

    companion object {
        const val HOT_STANDBY_BALANCER_TAG = "proxy-pool"
    }

}

/** Equivalent to legacy Xray `nonIPQuery: "reject"` using the Xray 26+ DNS outbound `rules` format. */
internal fun buildDnsOutboundSettings(): JsonObject = JsonObject().apply {
    add("rules", JsonArray().apply {
        add(JsonObject().apply {
            addProperty("action", "hijack")
            addProperty("qType", "1,28")
        })
        add(JsonObject().apply {
            addProperty("action", "return")
            addProperty("rCode", 5)
        })
    })
}

/** Xray 26+ TCP fragment finalmask replacing deprecated `freedom.settings.fragment`. */
internal fun buildTcpFragmentFinalMask(
    packets: String,
    length: String,
    interval: String,
    maxSplit: String? = null
): JsonObject = JsonObject().apply {
    add("tcp", JsonArray().apply {
        add(JsonObject().apply {
            addProperty("type", "fragment")
            add("settings", JsonObject().apply {
                addProperty("packets", packets)
                add("lengths", JsonArray().apply { add(length) })
                add("delays", JsonArray().apply { add(interval) })
                if (!maxSplit.isNullOrBlank()) addProperty("maxSplit", maxSplit)
            })
        })
    })
}

/** Builds a freedom outbound carrying TCP fragmentation in `streamSettings.finalmask.tcp`. */
internal fun buildFragmentOutbound(
    tag: String,
    tlsFragmentPackets: String,
    tlsFragmentLength: String,
    tlsFragmentInterval: String
): JsonObject = JsonObject().apply {
    val twoParts = tlsFragmentPackets == com.danieldk.splatevpn.data.TLS_HELLO_TWO_PARTS
    addProperty("tag", tag)
    addProperty("protocol", "freedom")
    add("settings", JsonObject().apply {
        addProperty("domainStrategy", "AsIs")
    })
    add("streamSettings", JsonObject().apply {
        add(
            "finalmask",
            buildTcpFragmentFinalMask(
                packets = if (twoParts) "tlshello" else tlsFragmentPackets.ifBlank { "tlshello" },
                length = tlsFragmentLength.ifBlank { "100-200" },
                interval = tlsFragmentInterval.ifBlank { "10-20" },
                maxSplit = if (twoParts) "2" else null
            )
        )
    })
}
