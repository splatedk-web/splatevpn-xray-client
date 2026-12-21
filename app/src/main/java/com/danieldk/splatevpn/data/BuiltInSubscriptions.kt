package com.danieldk.splatevpn.data

import com.danieldk.splatevpn.SplateConstants as C

internal enum class PresetGroup { LEGACY, UNIVERSAL, EXPANDED_WHITELISTS, BLACK_LISTS, RKP, SPLATE }

internal data class BuiltInSubscription(
    val id: String, val name: String, val url: String, val asset: String, val group: PresetGroup
)

/** Different publishers may aggregate some of the same public servers. */
internal val builtInSubscriptions = listOf(
    BuiltInSubscription(C.PRESET_SUB_CIDR_ID, C.PRESET_SUB_CIDR_NAME, C.PRESET_SUB_CIDR_URL,
        "preset_white_cidr.txt", PresetGroup.LEGACY),
    BuiltInSubscription(C.PRESET_SUB_HARVESTER_ID, C.PRESET_SUB_HARVESTER_NAME, C.PRESET_SUB_HARVESTER_URL,
        "preset_harvester.txt", PresetGroup.LEGACY),
    BuiltInSubscription(C.PRESET_SUB_UNIVERSAL_ID, C.PRESET_SUB_UNIVERSAL_NAME, C.PRESET_SUB_UNIVERSAL_URL,
        "preset_white_universal.txt", PresetGroup.UNIVERSAL),
    BuiltInSubscription(C.PRESET_SUB_LTE_ID, C.PRESET_SUB_LTE_NAME, C.PRESET_SUB_LTE_URL,
        "preset_white_lte_checked.txt", PresetGroup.EXPANDED_WHITELISTS),
    BuiltInSubscription(C.PRESET_SUB_BLACK_ID, C.PRESET_SUB_BLACK_NAME, C.PRESET_SUB_BLACK_URL,
        "preset_black_vless.txt", PresetGroup.BLACK_LISTS),
    BuiltInSubscription(C.PRESET_SUB_RKP_WL_ID, C.PRESET_SUB_RKP_WL_NAME,
        C.PRESET_SUB_RKP_WL_URL, "", PresetGroup.RKP),
    BuiltInSubscription(C.PRESET_SUB_RKP_BL_ID, C.PRESET_SUB_RKP_BL_NAME,
        C.PRESET_SUB_RKP_BL_URL, "", PresetGroup.RKP),
    BuiltInSubscription(C.PRESET_SUB_SPLATE_VLESS_ID, C.PRESET_SUB_SPLATE_VLESS_NAME, C.PRESET_SUB_SPLATE_VLESS_URL,
        "", PresetGroup.SPLATE),
    BuiltInSubscription(C.PRESET_SUB_SPLATE_AI_ID, C.PRESET_SUB_SPLATE_AI_NAME, C.PRESET_SUB_SPLATE_AI_URL,
        "", PresetGroup.SPLATE)
)


internal fun BuiltInSubscription.findExisting(subscriptions: List<SubscriptionEntity>): SubscriptionEntity? {
    subscriptions.firstOrNull { it.id == id }?.let { return it }
    val normalized = LinkParser.normalizeSubscriptionUrl(url) ?: return null
    return subscriptions.firstOrNull { LinkParser.normalizeSubscriptionUrl(it.url) == normalized }
}

internal fun hasMissingBuiltInSubscriptions(subscriptions: List<SubscriptionEntity>): Boolean =
    builtInSubscriptions.any { it.findExisting(subscriptions) == null }

internal fun replacementPresetUrl(id: String, url: String): String? = when {
    id == C.PRESET_SUB_BLACK_ID && url == C.PRESET_SUB_BLACK_LEGACY_URL -> C.PRESET_SUB_BLACK_URL
    else -> null
}

internal fun isProtectedWtpn(id: String, url: String? = null): Boolean =
    id == C.PRESET_SUB_SPONSOR_ID || url?.let {
        val canonical = SubscriptionHwidPolicy.canonicalUrl(it)?.toString()
        canonical == C.PRESET_SUB_SPONSOR_URL || canonical in C.PRESET_SUB_SPONSOR_LEGACY_URLS
    } == true

internal fun retiredWtpnIds(subscriptions: List<SubscriptionEntity>): Set<String> =
    subscriptions.filter { isProtectedWtpn(it.id, it.url) }
        .mapTo(mutableSetOf(C.PRESET_SUB_SPONSOR_ID)) { it.id }

enum class RuSubscriptionListMode { BLACKLIST, WHITELIST }

internal val RU_WHITELIST_PRESET_IDS: Set<String> = setOf(
    C.PRESET_SUB_CIDR_ID,
    C.PRESET_SUB_UNIVERSAL_ID,
    C.PRESET_SUB_LTE_ID,
    C.PRESET_SUB_RKP_WL_ID
)

internal val RU_BLACKLIST_PRESET_IDS: Set<String> = setOf(
    C.PRESET_SUB_BLACK_ID,
    C.PRESET_SUB_RKP_BL_ID,
    C.PRESET_SUB_HARVESTER_ID,
    C.PRESET_SUB_SPLATE_VLESS_ID,
    C.PRESET_SUB_SPLATE_AI_ID
)

internal fun hasRuListPresets(subscriptions: List<SubscriptionEntity>): Boolean =
    subscriptions.any { it.id in RU_WHITELIST_PRESET_IDS || it.id in RU_BLACKLIST_PRESET_IDS }

/**
 * Returns BLACKLIST (ЧС — default) when blocklists are active (all RU presets work on normal internet),
 * WHITELIST (БС) when only allowlists are enabled (blocklists off to avoid probing blocked nodes),
 * or null when both groups are off.
 */
internal fun resolveRuListMode(subscriptions: List<SubscriptionEntity>): RuSubscriptionListMode? {
    val whitelistEnabled = subscriptions.any { it.id in RU_WHITELIST_PRESET_IDS && it.enabled }
    val blacklistEnabled = subscriptions.any { it.id in RU_BLACKLIST_PRESET_IDS && it.enabled }
    return when {
        blacklistEnabled -> RuSubscriptionListMode.BLACKLIST
        whitelistEnabled -> RuSubscriptionListMode.WHITELIST
        else -> null
    }
}
