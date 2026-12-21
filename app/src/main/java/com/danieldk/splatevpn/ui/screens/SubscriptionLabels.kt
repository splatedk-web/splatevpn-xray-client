package com.danieldk.splatevpn.ui.screens

import com.danieldk.splatevpn.SplateConstants
import com.danieldk.splatevpn.ui.theme.AppStrings
import com.danieldk.splatevpn.ui.theme.localized

internal fun subscriptionDisplayName(id: String, name: String, strings: AppStrings): String = when {
    id == SplateConstants.PRESET_SUB_HARVESTER_ID && name in setOf(
        SplateConstants.PRESET_SUB_HARVESTER_NAME,
        "Harvester (Рабочие узлы)"
    ) -> strings.uiPresetHarvester
    id == SplateConstants.PRESET_SUB_CIDR_ID && name in setOf(
        SplateConstants.PRESET_SUB_CIDR_NAME,
        "Белый список (CIDR RU)"
    ) -> strings.uiPresetCidr
    id == SplateConstants.PRESET_SUB_UNIVERSAL_ID && name in setOf(
        SplateConstants.PRESET_SUB_UNIVERSAL_NAME,
        "Белый список (Universal)"
    ) -> strings.uiPresetUniversal
    id == SplateConstants.PRESET_SUB_LTE_ID && name in setOf(
        SplateConstants.PRESET_SUB_LTE_NAME,
        "Белый список (LTE Checked)"
    ) ->
        if (strings is com.danieldk.splatevpn.ui.theme.ResourceAppStrings)
            strings.resources.getString(com.danieldk.splatevpn.R.string.preset_lte_name)
        else strings.localized(SplateConstants.PRESET_SUB_LTE_NAME, "hussaroff · Allowlist (LTE)")
    id == SplateConstants.PRESET_SUB_BLACK_ID && name in setOf(
        SplateConstants.PRESET_SUB_BLACK_NAME,
        "Черный список (Black VLESS)",
        "Чёрный список (Black VLESS)"
    ) ->
        if (strings is com.danieldk.splatevpn.ui.theme.ResourceAppStrings)
            strings.resources.getString(com.danieldk.splatevpn.R.string.preset_black_name)
        else strings.localized(SplateConstants.PRESET_SUB_BLACK_NAME, "Igareck · Blacklist")
    id == SplateConstants.PRESET_SUB_RKP_WL_ID && name in setOf(
        SplateConstants.PRESET_SUB_RKP_WL_NAME,
        "🏳#РосКомПозор | Белые списки"
    ) ->
        if (strings is com.danieldk.splatevpn.ui.theme.ResourceAppStrings)
            strings.resources.getString(com.danieldk.splatevpn.R.string.preset_rkp_wl_name)
        else strings.localized(SplateConstants.PRESET_SUB_RKP_WL_NAME, "RKP · Allowlist")
    id == SplateConstants.PRESET_SUB_RKP_BL_ID && name in setOf(
        SplateConstants.PRESET_SUB_RKP_BL_NAME,
        "РКП · Черный список",
        "🏴#РосКомПозор | Чёрные списки"
    ) ->
        if (strings is com.danieldk.splatevpn.ui.theme.ResourceAppStrings)
            strings.resources.getString(com.danieldk.splatevpn.R.string.preset_rkp_bl_name)
        else strings.localized(SplateConstants.PRESET_SUB_RKP_BL_NAME, "RKP · Blacklist")
    else -> name
}
