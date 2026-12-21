package com.danieldk.splatevpn.data

internal data class VerifiedTunnelContext(val network: Long, val configuration: List<Any>)

/** Settings used by both standalone test tunnels and the active tunnel's proof. */
internal fun SettingsManager.probeConfiguration(): List<Any> = listOf(
    getXhttpMode(), isTlsFragmentEnabled(), getTlsFragmentLength(), getTlsFragmentInterval(),
    getTlsFragmentPackets(), isTlsMixedSniEnabled(), isMuxEnabled(), getMuxConcurrency(),
    getRoutingRegion(), getChainProxyConfig()
)
