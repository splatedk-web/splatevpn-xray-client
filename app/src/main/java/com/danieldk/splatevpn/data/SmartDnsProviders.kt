package com.danieldk.splatevpn.data

import java.util.Locale

data class SmartDnsProvider(
    val key: String,
    val label: String,
    val host: String,
    val bootstrapIpv4: List<String>
) {
    val dohUrl: String get() = "https://$host/dns-query"
}

/** Operator endpoints verified live; current reachability is still tested on the user's own route. */
object SmartDnsProviders {
    val all = listOf(
        SmartDnsProvider("dns_ai", "DNS-AI", "dns.dns-ai.ru", listOf("46.29.165.153", "45.15.184.29", "194.87.196.13", "45.151.102.219")),
        SmartDnsProvider("geohide", "GeoHide RU", "geohide.ru", listOf("45.13.237.213", "37.221.93.141", "5.175.161.3", "5.175.161.40")),
        SmartDnsProvider("geohide_eu", "GeoHide EU", "eu.geohide.ru", listOf("37.221.93.141", "5.175.161.3", "5.175.161.40", "45.13.237.213")),
        SmartDnsProvider("geohide_us", "GeoHide US", "us.geohide.ru", listOf("192.255.159.241", "107.175.76.134", "192.3.233.253", "192.255.159.240")),
        SmartDnsProvider("malw", "MALW", "dns.malw.link", listOf("164.5.224.81", "179.254.166.171")),
        SmartDnsProvider("malw_gateway", "MALW · CF", "5u35p8m9i7.cloudflare-gateway.com", listOf("162.159.36.20", "162.159.36.5")),
        SmartDnsProvider("zapret_dns", "Zapret DNS", "dns.zapret.moe", listOf("104.21.15.208", "172.67.164.60", "83.217.211.149")),
        SmartDnsProvider("dagami", "Dagami", "dns.dagami.ru", listOf("48.102.213.179")),
        SmartDnsProvider("wlrus", "WLRus", "dns.wlrus.cfd", listOf("95.85.240.254", "138.124.254.134"))
    )

    // Migrate removed/dead legacy presets safely to DNS-AI.
    fun find(key: String): SmartDnsProvider? {
        val normalized = key.lowercase(Locale.ROOT).let {
            if (it in setOf("comss", "comss_smart", "xbox", "geodema")) "dns_ai" else it
        }
        return all.firstOrNull { it.key == normalized }
    }

    fun forAi(key: String): SmartDnsProvider = find(key) ?: all.first()
}
