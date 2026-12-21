package com.danieldk.splatevpn.data

data class AdTrackerCategories(
    val ads: Boolean = true,
    val oemTelemetry: Boolean = true,
    val socialTrackers: Boolean = true,
    val phishingMalware: Boolean = true
) {
    fun extraDomains(): List<String> = buildList {
        if (oemTelemetry) addAll(OEM_TELEMETRY_DOMAINS)
        if (socialTrackers) addAll(SOCIAL_TRACKER_DOMAINS)
        if (phishingMalware) addAll(PHISHING_MALWARE_DOMAINS)
    }.distinct()

    companion object {
        val OEM_TELEMETRY_DOMAINS = listOf(
            "tracking.rus.miui.com",
            "tracking.intl.miui.com",
            "data.mistat.xiaomi.com",
            "data.mistat.rus.xiaomi.com",
            "sdkconfig.ad.xiaomi.com",
            "metrics.data.hicloud.com",
            "logservice.hicloud.com",
            "samsungads.com",
            "smetrics.samsung.com",
            "nmetrics.samsung.com",
            "mdp-appconf-row.heytapdl.com",
            "mdp-appconf-sg.heytapdl.com",
            "adsfs.oppomobile.com",
            "app-measurement.com"
        )

        val SOCIAL_TRACKER_DOMAINS = listOf(
            "pixel.facebook.com",
            "an.facebook.com",
            "ads-api.tiktok.com",
            "ads-sg.tiktok.com",
            "log.byteoversea.com",
            "analytics.tiktok.com",
            "ads-api.twitter.com",
            "analytics.twitter.com",
            "top-fwz1.mail.ru",
            "tracker-api.my.com",
            "stats.vk-portal.net"
        )

        val PHISHING_MALWARE_DOMAINS = listOf(
            "coinhive.com",
            "coin-hive.com",
            "jsecoin.com",
            "cryptoloot.pro",
            "minero.cc"
        )
    }
}
