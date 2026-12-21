package com.danieldk.splatevpn.vpn.xray

import com.danieldk.splatevpn.data.AiDnsVpnRoute
import com.danieldk.splatevpn.data.ChainFrontOutbound
import com.danieldk.splatevpn.data.ChainProxyConfig
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.data.SmartDnsProviders
import com.danieldk.splatevpn.data.aiSmartDnsDomains
import com.danieldk.splatevpn.vpn.ImportedOutboundPolicy
import com.danieldk.splatevpn.vpn.LocalProxyCredentials
import com.danieldk.splatevpn.vpn.XrayConfigGenerator
import com.danieldk.splatevpn.vpn.buildDnsOutboundSettings
import com.danieldk.splatevpn.vpn.buildFragmentOutbound
import com.danieldk.splatevpn.vpn.buildTcpFragmentFinalMask
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Generates isolated Xray probe configurations (SmartDNS checks, single-node Real Delay,
 * and batched multi-inbound scans) using shared outbound builders from [XrayConfigGenerator].
 */
internal class XrayProbeConfigBuilder(
    private val generator: XrayConfigGenerator,
    private val gson: Gson
) {
    /** Isolated SmartDNS probe; VPN mode requires a complete immutable transport snapshot. */
    fun generateAiDnsProbeConfig(
        providerKey: String,
        fragment: Boolean,
        socksPort: Int,
        localProxyAccess: LocalProxyCredentials? = null,
        viaVpn: Boolean = false,
        vpnRoute: AiDnsVpnRoute? = null,
        chainFront: ChainFrontOutbound.LocalSocks? = null,
        routingRegion: String = "ru"
    ): String {
        require(socksPort in 1..65535)
        if (viaVpn) return generateAiDnsVpnProbeConfig(
            providerKey,
            socksPort,
            localProxyAccess,
            requireNotNull(vpnRoute) { "A connected VPN profile is required for SmartDNS via VPN" }
        )
        val provider = SmartDnsProviders.forAi(providerKey)
        val targetDomains = aiSmartDnsDomains
        val effectiveFragment = fragment && chainFront == null
        val bootstrapAddress = if (routingRegion.equals("ru", ignoreCase = true)) {
            "tcp://77.88.8.8:53"
        } else {
            "tcp://1.1.1.1:53"
        }
        return gson.toJson(JsonObject().apply {
            add("log", JsonObject().apply { addProperty("loglevel", "warning") })
            add("dns", JsonObject().apply {
                addProperty("queryStrategy", "UseIPv4")
                addProperty("disableFallbackIfMatch", true)
                add("servers", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("address", bootstrapAddress)
                        addProperty("tag", "dns-bootstrap-direct")
                        addProperty("skipFallback", true)
                        addProperty("finalQuery", true)
                        add("domains", JsonArray().apply { add("full:${provider.host}") })
                    })
                    add(JsonObject().apply {
                        addProperty("address", provider.dohUrl)
                        addProperty("skipFallback", true)
                        add("domains", JsonArray().apply { targetDomains.forEach { add(it) } })
                    })
                    // Browser scripts/fonts/sign-in resources need ordinary DNS. Matched AI
                    // names must never fall back from the selected SmartDNS resolver.
                    add(JsonObject().apply { addProperty("address", "https://1.1.1.1/dns-query") })
                })
            })
            add("inbounds", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("listen", "127.0.0.1")
                    addProperty("port", socksPort)
                    addProperty("protocol", "socks")
                    add("settings", localProxyAccess?.socksSettings(false)
                        ?: JsonObject().apply { addProperty("auth", "noauth"); addProperty("udp", false) })
                })
            })
            add("outbounds", JsonArray().apply {
                add(JsonObject().apply {
                    addProperty("tag", "ai-probe")
                    addProperty("protocol", "freedom")
                    add("settings", JsonObject())
                    add("streamSettings", JsonObject().apply {
                        if (effectiveFragment) {
                            add("finalmask", buildTcpFragmentFinalMask("tlshello", "10-20", "1-2"))
                        }
                        add("sockopt", JsonObject().apply {
                            addProperty("domainStrategy", "ForceIPv4")
                            if (chainFront != null) addProperty("dialerProxy", ChainProxyConfig.CHAIN_OUTBOUND_TAG)
                        })
                    })
                })
                if (effectiveFragment || chainFront != null) add(JsonObject().apply {
                    addProperty("tag", "provider-probe"); addProperty("protocol", "freedom")
                    add("settings", JsonObject())
                    add("streamSettings", JsonObject().apply {
                        if (effectiveFragment) {
                            add("finalmask", buildTcpFragmentFinalMask("tlshello", "10-20", "1-2"))
                        }
                        add("sockopt", JsonObject().apply {
                            addProperty("domainStrategy", "ForceIPv4")
                            if (chainFront != null) addProperty("dialerProxy", ChainProxyConfig.CHAIN_OUTBOUND_TAG)
                        })
                    })
                })
                if (chainFront != null) add(generator.buildChainFrontSocksOutbound(chainFront))
                add(JsonObject().apply {
                    addProperty("tag", "dns-probe")
                    addProperty("protocol", "freedom")
                    add("streamSettings", JsonObject().apply {
                        add("sockopt", JsonObject().apply { addProperty("domainStrategy", "ForceIPv4") })
                    })
                })
            })
            add("routing", JsonObject().apply {
                add("rules", JsonArray().apply {
                    add(JsonObject().apply {
                        addProperty("type", "field"); addProperty("port", "443"); addProperty("outboundTag", if (effectiveFragment || chainFront != null) "provider-probe" else "dns-probe")
                        add("domain", JsonArray().apply { add("full:${provider.host}") })
                    })
                    add(JsonObject().apply {
                        addProperty("type", "field"); addProperty("outboundTag", "ai-probe")
                        add("domain", JsonArray().apply { targetDomains.forEach { add(it) } })
                    })
                    add(JsonObject().apply {
                        addProperty("type", "field"); addProperty("network", "tcp,udp"); addProperty("outboundTag", "dns-probe")
                    })
                })
            })
        })
    }

    private fun generateAiDnsVpnProbeConfig(
        providerKey: String,
        socksPort: Int,
        localProxyAccess: LocalProxyCredentials?,
        route: AiDnsVpnRoute
    ): String {
        val config = JsonParser.parseString(
            generateAiDnsProbeConfig(
                providerKey,
                fragment = false,
                socksPort = socksPort,
                localProxyAccess = localProxyAccess
            )
        ).asJsonObject
        val transport = JsonParser.parseString(
            generateTestConfig(
                route.node,
                socksPort,
                xhttpModeOverride = route.xhttpMode,
                enableTlsFragment = route.tlsFragment,
                tlsFragmentLength = route.tlsFragmentLength,
                tlsFragmentInterval = route.tlsFragmentInterval,
                tlsFragmentPackets = route.tlsFragmentPackets,
                tlsMixedSni = route.tlsMixedSni,
                enableMux = route.mux,
                muxConcurrency = route.muxConcurrency,
                localProxyAccess = localProxyAccess,
                chainFront = route.chainFront
            )
        ).asJsonObject
        val aiOutbound = config.getAsJsonArray("outbounds")[0].asJsonObject.deepCopy()
        aiOutbound.getAsJsonObject("streamSettings").getAsJsonObject("sockopt").addProperty("dialerProxy", "proxy")
        val outbounds = transport.getAsJsonArray("outbounds").deepCopy()
        outbounds.add(aiOutbound)
        config.add("outbounds", outbounds)

        val dns = config.getAsJsonObject("dns")
        val transportHosts = transport.getAsJsonObject("dns").getAsJsonObject("hosts")
        if (transportHosts != null && transportHosts.size() > 0) {
            val hosts = dns.getAsJsonObject("hosts") ?: JsonObject().also { dns.add("hosts", it) }
            transportHosts.entrySet().forEach { (name, value) ->
                if (!hosts.has(name)) hosts.add(name, value.deepCopy())
            }
        }
        val servers = JsonArray()
        // Only VPN transport endpoints can use the pre-tunnel resolver. AI names cannot fall back to it.
        transport.getAsJsonObject("dns").getAsJsonArray("servers").filter {
            it.isJsonObject && it.asJsonObject["address"]?.asString == "localhost"
        }.forEach { servers.add(it.deepCopy()) }
        dns.getAsJsonArray("servers").forEach { element ->
            val copy = element.deepCopy()
            if (copy.isJsonObject && copy.asJsonObject["tag"]?.asString == "dns-bootstrap-direct" &&
                copy.asJsonObject["finalQuery"]?.asBoolean == true
            ) {
                copy.asJsonObject.addProperty("address", "https://1.1.1.1/dns-query")
                copy.asJsonObject.addProperty("tag", "dns-query")
            }
            servers.add(copy)
        }
        dns.add("servers", servers)
        config.getAsJsonObject("routing").getAsJsonArray("rules").forEach { element ->
            val rule = element.asJsonObject
            if (rule["outboundTag"]?.asString == "dns-probe") rule.addProperty("outboundTag", "proxy")
        }
        return gson.toJson(config)
    }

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
    ): String {
        val config = JsonObject()

        // 1. Silent logging
        val log = JsonObject().apply {
            addProperty("loglevel", "none")
        }
        config.add("log", log)

        // 2. Ephemeral SOCKS inbound
        val inbounds = JsonArray()
        val socksInbound = JsonObject().apply {
            addProperty("tag", "socks-test")
            addProperty("port", socksPort)
            addProperty("listen", "127.0.0.1")
            addProperty("protocol", "socks")
            val inSettings = localProxyAccess?.socksSettings(false) ?: JsonObject().apply {
                addProperty("auth", "noauth")
                addProperty("udp", false)
            }
            add("settings", inSettings)
        }
        inbounds.add(socksInbound)
        config.add("inbounds", inbounds)

        // 3. Outbounds: Target node proxy outbound + fragment + direct + dns-out
        val outbounds = JsonArray()
        val rawSec = node.security.lowercase().trim()
        val security: String = when {
            rawSec == "reality"           -> "reality"
            rawSec == "tls"               -> "tls"
            rawSec == "none"              -> "none"
            node.publicKey.isNotEmpty()   -> "reality"
            node.port == 443              -> "tls"
            else                          -> "none"
        }

        val activeChainFront = generator.resolveActiveChainFront(node, chainFront)
        val forceIpv4ChainDial = activeChainFront is ChainFrontOutbound.LocalSocks && activeChainFront.forceIpv4Targets
        val hasTls = generator.nodeHasTlsSecurity(node)
        val effectiveTlsFragment = activeChainFront == null && enableTlsFragment && hasTls
        val proxyOutbound = generator.buildProxyOutbound(
            node = node,
            xhttpModeOverride = xhttpModeOverride,
            enableTlsFragment = effectiveTlsFragment,
            enableMux = enableMux,
            muxConcurrency = muxConcurrency,
            dialerProxyOverride = if (activeChainFront != null) ChainProxyConfig.CHAIN_OUTBOUND_TAG else null,
            forceIpv4Dialer = forceIpv4ChainDial
        )
        outbounds.add(proxyOutbound)

        if (activeChainFront is ChainFrontOutbound.LocalSocks) {
            outbounds.add(generator.buildChainFrontSocksOutbound(activeChainFront))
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

        val dnsOutbound = JsonObject().apply {
            addProperty("tag", "dns-out")
            addProperty("protocol", "dns")
            add("settings", buildDnsOutboundSettings())
        }
        outbounds.add(dnsOutbound)

        config.add("outbounds", outbounds)

        // 4. Robust DNS configuration matching production
        val dns = JsonObject().apply {
            val servers = JsonArray().apply {
                add("localhost")
                if (routingRegion == "ru") {
                    add("tcp://77.88.8.8:53")
                    add("77.88.8.8")
                }
                add("tcp://1.1.1.1:53")
                add("1.1.1.1")
                add("tcp://8.8.8.8:53")
                add("8.8.8.8")
                add("https://1.1.1.1/dns-query")
                add("https://8.8.8.8/dns-query")
            }
            add("servers", servers)

            val hosts = JsonObject().apply {
                addProperty("cloudflare-dns.com", "1.1.1.1")
                addProperty("dns.google", "8.8.8.8")
            }
            add("hosts", hosts)
            addProperty("queryStrategy", "UseIPv4")
        }
        config.add("dns", dns)

        // 5. Routing rules with valid Xray string types (AsIs routes test domain directly to proxy without blocking on local DNS)
        val routing = JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            val rules = JsonArray()

            // 5.1 Intercept DNS queries → internal Xray DNS resolver
            val dnsInterceptionRule = JsonObject().apply {
                addProperty("type", "field")
                val inboundArr = JsonArray().apply { add("socks-test") }
                add("inboundTag", inboundArr)
                addProperty("port", "53")
                addProperty("outboundTag", "dns-out")
            }
            rules.add(dnsInterceptionRule)

            // 5.2 Direct DNS servers → direct freedom outbound
            val directDnsRule = JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", "direct")
                val ipArr = JsonArray().apply {
                    if (routingRegion == "ru") {
                        add("77.88.8.8")
                        add("77.88.8.1")
                    }
                    add("1.1.1.1")
                    add("8.8.8.8")
                }
                add("ip", ipArr)
                addProperty("port", "53")
            }
            rules.add(directDnsRule)

            // The isolated core dials its transport directly, without routing it through
            // this inbound. A server-address bypass could falsely verify a dead candidate
            // when the HTTP test target shares that address.
            // 5.3 Default rule: route incoming probe traffic to the proxy outbound
            val defaultProxyRule = JsonObject().apply {
                addProperty("type", "field")
                addProperty("outboundTag", "proxy")
                addProperty("network", "tcp,udp")
            }
            rules.add(defaultProxyRule)

            add("rules", rules)
        }
        config.add("routing", routing)

        ImportedOutboundPolicy.apply(config, node?.fullConfigJson, enableMux, effectiveTlsFragment, xhttpModeOverride)
        if (tlsMixedSni) generator.applyMixedSni(config)
        generator.addProxyBootstrapDns(config)
        return gson.toJson(config)
    }

    /**
     * Generates a single Xray configuration hosting N isolated SOCKS5 probe inbounds mapped 1:1
     * to N distinct proxy outbounds. Avoids spawning N separate Go runtimes during batch Real Delay scans.
     */
    fun generateBatchTestConfig(
        entries: List<XrayConfigGenerator.BatchProbeEntry>,
        xhttpModeOverride: String = "auto",
        enableMux: Boolean = false,
        muxConcurrency: Int = 8,
        routingRegion: String = "ru",
        tlsMixedSni: Boolean = false
    ): String {
        require(entries.isNotEmpty()) { "Batch probe entries must not be empty" }
        val config = JsonObject()
        config.add("log", JsonObject().apply { addProperty("loglevel", "none") })

        val inbounds = JsonArray()
        val outbounds = JsonArray()
        val rules = JsonArray()
        var sharedChainAdded = false

        entries.forEachIndexed { idx, entry ->
            val inboundTag = "socks-batch-$idx"
            val outboundTag = "proxy-batch-$idx"
            inbounds.add(JsonObject().apply {
                addProperty("tag", inboundTag)
                addProperty("port", entry.socksPort)
                addProperty("listen", "127.0.0.1")
                addProperty("protocol", "socks")
                add("settings", entry.localProxyAccess.socksSettings(false))
            })

            val activeChainFront = generator.resolveActiveChainFront(entry.node, entry.chainFront)
            val forceIpv4ChainDial = activeChainFront is ChainFrontOutbound.LocalSocks && activeChainFront.forceIpv4Targets
            val hasTls = generator.nodeHasTlsSecurity(entry.node)
            val effectiveTlsFragment = activeChainFront == null && entry.enableTlsFragment && hasTls
            val fragmentTag = if (effectiveTlsFragment) "fragment-batch-$idx" else null
            val dialerOverride = when {
                activeChainFront != null -> ChainProxyConfig.CHAIN_OUTBOUND_TAG
                fragmentTag != null -> fragmentTag
                else -> null
            }

            outbounds.add(
                generator.buildProxyOutbound(
                    node = entry.node,
                    xhttpModeOverride = xhttpModeOverride,
                    enableTlsFragment = false,
                    enableMux = enableMux,
                    muxConcurrency = muxConcurrency,
                    tag = outboundTag,
                    dialerProxyOverride = dialerOverride,
                    forceIpv4Dialer = forceIpv4ChainDial
                )
            )

            if (activeChainFront is ChainFrontOutbound.LocalSocks && !sharedChainAdded) {
                outbounds.add(generator.buildChainFrontSocksOutbound(activeChainFront))
                sharedChainAdded = true
            }
            if (fragmentTag != null) {
                outbounds.add(
                    buildFragmentOutbound(
                        tag = fragmentTag,
                        tlsFragmentPackets = entry.tlsFragmentPackets,
                        tlsFragmentLength = entry.tlsFragmentLength,
                        tlsFragmentInterval = entry.tlsFragmentInterval
                    )
                )
            }

            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add(inboundTag) })
                addProperty("port", "53")
                addProperty("outboundTag", "dns-out")
            })
            rules.add(JsonObject().apply {
                addProperty("type", "field")
                add("inboundTag", JsonArray().apply { add(inboundTag) })
                addProperty("network", "tcp,udp")
                addProperty("outboundTag", outboundTag)
            })
        }

        outbounds.add(JsonObject().apply {
            addProperty("tag", "direct")
            addProperty("protocol", "freedom")
            add("streamSettings", JsonObject().apply {
                add("sockopt", JsonObject().apply { addProperty("domainStrategy", "UseIP") })
            })
        })
        outbounds.add(JsonObject().apply {
            addProperty("tag", "dns-out")
            addProperty("protocol", "dns")
            add("settings", buildDnsOutboundSettings())
        })

        config.add("inbounds", inbounds)
        config.add("outbounds", outbounds)
        config.add("dns", JsonObject().apply {
            add("servers", JsonArray().apply {
                add("localhost")
                if (routingRegion == "ru") {
                    add("tcp://77.88.8.8:53")
                    add("77.88.8.8")
                }
                add("tcp://1.1.1.1:53")
                add("1.1.1.1")
                add("tcp://8.8.8.8:53")
                add("8.8.8.8")
                add("https://1.1.1.1/dns-query")
                add("https://8.8.8.8/dns-query")
            })
            add("hosts", JsonObject().apply {
                addProperty("cloudflare-dns.com", "1.1.1.1")
                addProperty("dns.google", "8.8.8.8")
            })
            addProperty("queryStrategy", "UseIPv4")
        })

        rules.add(JsonObject().apply {
            addProperty("type", "field")
            addProperty("outboundTag", "direct")
            add("ip", JsonArray().apply {
                if (routingRegion == "ru") {
                    add("77.88.8.8")
                    add("77.88.8.1")
                }
                add("1.1.1.1")
                add("8.8.8.8")
            })
            addProperty("port", "53")
        })

        config.add("routing", JsonObject().apply {
            addProperty("domainStrategy", "AsIs")
            add("rules", rules)
        })

        if (tlsMixedSni) generator.applyMixedSni(config)
        generator.addProxyBootstrapDns(config)
        return gson.toJson(config)
    }
}
