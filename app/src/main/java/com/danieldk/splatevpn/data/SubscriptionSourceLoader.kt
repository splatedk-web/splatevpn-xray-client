package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.SplateConstants
import kotlinx.coroutines.CancellationException
import java.net.URI
import java.net.URLDecoder

private val JSDELIVR_HOSTS = setOf("cdn.jsdelivr.net", "fastly.jsdelivr.net", "gcore.jsdelivr.net")

private fun jsDelivrMirrors(owner: String, repo: String, branch: String, filePath: String): List<String> = listOf(
    "https://cdn.jsdelivr.net/gh/$owner/$repo@$branch/$filePath",
    "https://fastly.jsdelivr.net/gh/$owner/$repo@$branch/$filePath",
    "https://gcore.jsdelivr.net/gh/$owner/$repo@$branch/$filePath"
)

private fun parseHttpsUri(url: String, allowQuery: Boolean = false): URI? = runCatching {
    val uri = URI(url)
    if (!uri.scheme.equals("https", true) || uri.rawUserInfo != null ||
        uri.port !in setOf(-1, 443) || uri.rawFragment != null ||
        (!allowQuery && uri.rawQuery != null)
    ) null else uri
}.getOrNull()

private fun matchesGitHubSource(uri: URI, owner: String, repo: String, branch: String, filePath: String): Boolean {
    val host = uri.host?.lowercase() ?: return false
    val path = uri.rawPath ?: return false
    return when (host) {
        "raw.githubusercontent.com" -> path in setOf(
            "/$owner/$repo/refs/heads/$branch/$filePath",
            "/$owner/$repo/$branch/$filePath"
        )
        "github.com" -> path in setOf(
            "/$owner/$repo/raw/refs/heads/$branch/$filePath",
            "/$owner/$repo/raw/$branch/$filePath"
        )
        in JSDELIVR_HOSTS -> path == "/gh/$owner/$repo@$branch/$filePath"
        else -> false
    }
}

/** Implicit mirrors are limited to allowlisted public built-in subscriptions. */
internal fun subscriptionSourceCandidates(primaryUrl: String): List<String> {
    val uri = parseHttpsUri(primaryUrl)
    val yandexUri = if (uri == null) parseHttpsUri(primaryUrl, allowQuery = true) else null

    fun knownPublicBlackMobile(target: URI): Boolean =
        matchesGitHubSource(target, "igareck", "vpn-configs-for-russia", "main", "BLACK_VLESS_RUS_mobile.txt") ||
            (target.host?.lowercase() == "gitlab.com" && target.rawPath in setOf(
                "/igareck/vpn-configs-for-russia/-/raw/main/BLACK_VLESS_RUS_mobile.txt",
                "/igareck/vpn-configs-for-russia/raw/main/BLACK_VLESS_RUS_mobile.txt"
            ))

    fun knownPublicBlackLegacy(target: URI): Boolean =
        matchesGitHubSource(target, "igareck", "vpn-configs-for-russia", "main", "BLACK_VLESS_RUS.txt") ||
            (target.host?.lowercase() == "gitlab.com" && target.rawPath in setOf(
                "/igareck/vpn-configs-for-russia/-/raw/main/BLACK_VLESS_RUS.txt",
                "/igareck/vpn-configs-for-russia/raw/main/BLACK_VLESS_RUS.txt"
            ))

    if (uri != null && knownPublicBlackMobile(uri)) {
        return (listOf(
            primaryUrl,
            "https://gitlab.com/igareck/vpn-configs-for-russia/-/raw/main/BLACK_VLESS_RUS_mobile.txt"
        ) + jsDelivrMirrors("igareck", "vpn-configs-for-russia", "main", "BLACK_VLESS_RUS_mobile.txt") +
            listOf(SplateConstants.PRESET_SUB_BLACK_FALLBACK_URL)).distinct()
    }

    if (uri != null && knownPublicBlackLegacy(uri)) {
        return (listOf(
            primaryUrl,
            SplateConstants.PRESET_SUB_BLACK_FALLBACK_URL,
            SplateConstants.PRESET_SUB_BLACK_LEGACY_URL
        ) + jsDelivrMirrors("igareck", "vpn-configs-for-russia", "main", "BLACK_VLESS_RUS.txt")).distinct()
    }

    fun knownPublicCidr(target: URI): Boolean =
        (target.host?.lowercase() == "white.igareck.net" && target.rawPath == "/WHITE-CIDR-RU-all.txt") ||
            (target.host?.lowercase() == "gitlab.com" && target.rawPath in setOf(
                "/igareck/vpn-configs-for-russia/-/raw/main/WHITE-CIDR-RU-all.txt",
                "/igareck/vpn-configs-for-russia/raw/main/WHITE-CIDR-RU-all.txt"
            )) ||
            matchesGitHubSource(target, "igareck", "vpn-configs-for-russia", "main", "WHITE-CIDR-RU-all.txt")

    val knownCidr = (uri != null && knownPublicCidr(uri)) || (yandexUri != null && runCatching {
        if (yandexUri.host?.lowercase() !in setOf("translate.yandex.ru", "translate.yandex.com") ||
            yandexUri.rawPath != "/translate"
        ) return@runCatching false
        val targets = yandexUri.rawQuery.orEmpty().split('&').mapNotNull { part ->
            val key = URLDecoder.decode(part.substringBefore('='), "UTF-8")
            if (key != "url" || '=' !in part) null else URLDecoder.decode(part.substringAfter('='), "UTF-8")
        }
        targets.size == 1 && parseHttpsUri(targets.single())?.let(::knownPublicCidr) == true
    }.getOrDefault(false))

    if (knownCidr) {
        return (listOf(
            primaryUrl,
            SplateConstants.PRESET_SUB_CIDR_FALLBACK_URL,
            "https://gitlab.com/igareck/vpn-configs-for-russia/-/raw/main/WHITE-CIDR-RU-all.txt"
        ) + jsDelivrMirrors("igareck", "vpn-configs-for-russia", "main", "WHITE-CIDR-RU-all.txt")).distinct()
    }

    if (uri != null) {
        if (matchesGitHubSource(uri, "luxxuria", "harvester", "main", "ping_tested.txt")) {
            return (listOf(primaryUrl) +
                jsDelivrMirrors("luxxuria", "harvester", "main", "ping_tested.txt") +
                listOf(SplateConstants.PRESET_SUB_HARVESTER_URL)).distinct()
        }
        if (matchesGitHubSource(uri, "zieng2", "wl", "main", "vless_universal.txt")) {
            return (listOf(primaryUrl) +
                jsDelivrMirrors("zieng2", "wl", "main", "vless_universal.txt") +
                listOf(SplateConstants.PRESET_SUB_UNIVERSAL_URL)).distinct()
        }
        if (matchesGitHubSource(uri, "hussaroff", "lte-universal-checked", "main", "whitelist.txt")) {
            return (listOf(primaryUrl) +
                jsDelivrMirrors("hussaroff", "lte-universal-checked", "main", "whitelist.txt") +
                listOf(SplateConstants.PRESET_SUB_LTE_URL)).distinct()
        }
        if (matchesGitHubSource(uri, "splatedk-web", "vless-splate-configs-country", "main", "subscriptions/vless.txt")) {
            return (listOf(primaryUrl) +
                jsDelivrMirrors("splatedk-web", "vless-splate-configs-country", "main", "subscriptions/vless.txt") +
                listOf(SplateConstants.PRESET_SUB_SPLATE_VLESS_URL)).distinct()
        }
        if (matchesGitHubSource(uri, "splatedk-web", "vless-splate-configs-country", "main", "subscriptions/ai.txt")) {
            return (listOf(primaryUrl) +
                jsDelivrMirrors("splatedk-web", "vless-splate-configs-country", "main", "subscriptions/ai.txt") +
                listOf(SplateConstants.PRESET_SUB_SPLATE_AI_URL)).distinct()
        }
        if (uri.host?.lowercase() == "hub.mos.ru") {
            if (uri.rawPath in setOf("/rkp/sub-roskompozor/raw/main/wl", "/rkp/sub-roskompozor/-/raw/main/wl")) {
                return listOf(
                    primaryUrl,
                    "https://hub.mos.ru/rkp/sub-roskompozor/-/raw/main/wl",
                    SplateConstants.PRESET_SUB_RKP_WL_URL
                ).distinct()
            }
            if (uri.rawPath in setOf("/rkp/sub-roskompozor/raw/main/bl", "/rkp/sub-roskompozor/-/raw/main/bl")) {
                return listOf(
                    primaryUrl,
                    "https://hub.mos.ru/rkp/sub-roskompozor/-/raw/main/bl",
                    SplateConstants.PRESET_SUB_RKP_BL_URL
                ).distinct()
            }
        }
    }

    return listOf(primaryUrl)
}

/** Implicit mirrors for the built-in public Tor TOP-100 bridge subscription. */
internal fun torBridgeSubscriptionCandidates(primaryUrl: String): List<String> {
    val uri = parseHttpsUri(primaryUrl) ?: return listOf(primaryUrl)
    val isTop100 = matchesGitHubSource(
        uri,
        "igareck",
        "vpn-configs-for-russia",
        "main",
        "TOR-BRIDGES/TOR_BRIDGES_TOP100.txt"
    ) || (uri.host?.lowercase() == "gitlab.com" && uri.rawPath in setOf(
        "/igareck/vpn-configs-for-russia/-/raw/main/TOR-BRIDGES/TOR_BRIDGES_TOP100.txt",
        "/igareck/vpn-configs-for-russia/raw/main/TOR-BRIDGES/TOR_BRIDGES_TOP100.txt"
    ))
    return if (isTop100) {
        (listOf(
            primaryUrl,
            "https://gitlab.com/igareck/vpn-configs-for-russia/-/raw/main/TOR-BRIDGES/TOR_BRIDGES_TOP100.txt"
        ) + jsDelivrMirrors("igareck", "vpn-configs-for-russia", "main", "TOR-BRIDGES/TOR_BRIDGES_TOP100.txt") +
            listOf(TOR_TOP100_SUBSCRIPTION)).distinct()
    } else {
        listOf(primaryUrl)
    }
}

internal data class LoadedSubscription<T>(
    val response: SubscriptionResponse,
    val nodes: List<T>,
    val usedFallback: Boolean,
    val resolvedUserAgent: SubscriptionUserAgent? = null
)

/** Import and refresh accept an endpoint only after its response yields valid nodes. */
internal class SubscriptionSourceLoader(
    private val fetch: suspend (url: String, userAgent: String, viaVpn: Boolean) -> SubscriptionResponse,
    private val deviceBound: Boolean = false,
    private val userAgent: SubscriptionUserAgent = SubscriptionUserAgent.AUTO,
    private val candidates: (String) -> List<String> = ::subscriptionSourceCandidates
) {
    suspend fun <T> load(
        primaryUrl: String,
        viaVpn: Boolean,
        parse: (SubscriptionResponse) -> List<T>
    ): LoadedSubscription<T> {
        val agents = userAgent.takeIf { it != SubscriptionUserAgent.AUTO }?.let(::listOf)
            ?: SubscriptionUserAgent.autoFallbackOrder(deviceBound)
        var lastFailure: Exception? = null
        for ((index, url) in candidates(primaryUrl).withIndex()) {
            var retryWithNextAgent = true
            var denied = false
            for (candidateAgent in agents) {
                if (!retryWithNextAgent) break
                val agentHeader = requireNotNull(candidateAgent.header)
                try {
                    val response = fetch(url, agentHeader, viaVpn)
                    response.checkHwidAccess()
                    // Preserve the compatibility retry for 4xx and valid but unreadable bodies.
                    retryWithNextAgent = response.isSuccessful || response.code in 400..499
                    if (!response.isSuccessful) throw SubscriptionHttpException(response.code)
                    require(response.content.isNotBlank()) { "Пустой ответ от сервера подписки" }
                    val nodes = parse(response)
                    require(nodes.size <= SubscriptionTransport.MAX_NODES) { "Too many subscription nodes" }
                    require(nodes.isNotEmpty()) { "В подписке не найдено подходящих узлов" }
                    return LoadedSubscription(response, nodes, usedFallback = index > 0, resolvedUserAgent = candidateAgent)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: SubscriptionHwidException) {
                    // Retrying a different client or mirror must not evade the panel's device policy.
                    throw error
                } catch (error: Exception) {
                    if (isSubscriptionCertificateFailure(error) || error is SubscriptionDowngradeException || error is SecurityException) throw error
                    if (error is SubscriptionHttpException && error.status in setOf(401, 403, 407, 451)) denied = true
                    lastFailure = error
                    // Repeating the same failed network request under a different UA does not
                    // help; move to the explicitly allowlisted mirror with the same route.
                    if (error !is IllegalArgumentException && error !is SubscriptionHttpException) break
                }
            }
            if (denied) throw checkNotNull(lastFailure)
        }
        throw lastFailure ?: IllegalArgumentException("У подписки нет адреса загрузки")
    }
}
