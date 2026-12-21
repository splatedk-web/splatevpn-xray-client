package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.data.ServiceVerdict
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.BalancerGoal
import com.danieldk.splatevpn.data.BalancerMetric
import com.danieldk.splatevpn.data.BalancerPreferences
import com.danieldk.splatevpn.data.ExitCountry
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized

@Composable
internal fun BalancerQuickControls(
    value: BalancerPreferences,
    onChange: (BalancerPreferences) -> Unit
) = BalancerQuickControls(value = value, availableCountryCounts = emptyMap(), onChange = onChange)

@Composable
internal fun BalancerQuickControls(
    value: BalancerPreferences,
    availableCountryCounts: Map<String, Int>,
    onChange: (BalancerPreferences) -> Unit,
    activeExitCountry: String? = null,
    isFallbackActive: Boolean = false,
    showGoal: Boolean = true,
    showMetric: Boolean = true,
    showCountry: Boolean = true,
    progress: com.danieldk.splatevpn.data.ServiceProgress? = null
) {
    val r = LocalAppResources.current
    val s = LocalAppStrings.current
    val goalLabels = mapOf(
        BalancerGoal.GENERAL to r.getString(R.string.bqc_goal_general),
        BalancerGoal.TELEGRAM to "Telegram",
        BalancerGoal.YOUTUBE to "YouTube",
        BalancerGoal.TIKTOK to "TikTok",
        BalancerGoal.YOUTUBE_RU to r.getString(R.string.bqc_goal_youtube_ru),
        BalancerGoal.INSTAGRAM to "Instagram",
        BalancerGoal.DISCORD to "Discord",
        BalancerGoal.WHATSAPP to "WhatsApp",
        BalancerGoal.TWITCH to "Twitch",
        BalancerGoal.AI to "AI (ChatGPT / Claude / Gemini)"
    )
    val metricLabels = mapOf(
        BalancerMetric.LATENCY to r.getString(R.string.bqc_metric_latency),
        BalancerMetric.STABILITY to r.getString(R.string.bqc_metric_stability),
        BalancerMetric.DOWNLOAD to r.getString(R.string.bqc_metric_download),
        BalancerMetric.GAMING to if (r.configuration.locales[0].language == "ru") "Игры" else "Gaming",
        BalancerMetric.VIDEO to if (r.configuration.locales[0].language == "ru") "Видео · замер скорости" else "Video · speed test",
        BalancerMetric.ECONOMY to if (r.configuration.locales[0].language == "ru") "Экономия трафика" else "Data saver",
        BalancerMetric.ADAPTIVE to if (r.configuration.locales[0].language == "ru") "Адаптивный" else "Adaptive"
    )
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showGoal || showMetric) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showGoal) {
                    QuickBalancerDropdown(r.getString(R.string.bqc_goal_title),
                        value.goals.sortedBy { it.ordinal }.joinToString(" + ") { goalLabels.getValue(it) }
                            .ifEmpty { goalLabels.getValue(BalancerGoal.GENERAL) },
                        goalIcon(value.goals.minByOrNull { it.ordinal } ?: BalancerGoal.GENERAL),
                        BalancerGoal.entries, BalancerGoal.GENERAL, goalLabels::getValue, "balancer_goal", Modifier.weight(1f).fillMaxHeight(),
                        optionIcon = { goalIcon(it) }, isSelected = { if (it == BalancerGoal.GENERAL) value.goals.isEmpty() else it in value.goals },
                        closeOnSelect = false) {
                        onChange(value.toggledGoal(it))
                    }
                }
                if (showMetric) {
                    QuickBalancerDropdown(r.getString(R.string.bqc_metric_title), metricLabels.getValue(value.metric), rememberVectorPainter(Icons.Default.Speed),
                        BalancerMetric.entries, value.metric, { metric ->
                            if (metric == BalancerMetric.DOWNLOAD) r.getString(R.string.bqc_metric_download_traffic) else metricLabels.getValue(metric)
                        }, "balancer_metric", Modifier.weight(1f).fillMaxHeight()) {
                        onChange(value.copy(metric = it))
                    }
                }
            }
        }
        val locale = r.configuration.locales[0]
        if (showCountry) {
            val countries = remember(locale, availableCountryCounts) {
                if (availableCountryCounts.isEmpty()) {
                    listOf("") + ExitCountry.codes.sortedBy { java.util.Locale("", it).getDisplayCountry(locale) }
                } else {
                    val present = ExitCountry.codes
                        .filter { (availableCountryCounts[it] ?: 0) > 0 }
                        .sortedWith(
                            compareByDescending<String> { availableCountryCounts[it] ?: 0 }
                                .thenBy { java.util.Locale("", it).getDisplayCountry(locale) }
                        )
                    val other = ExitCountry.codes
                        .filter { (availableCountryCounts[it] ?: 0) == 0 }
                        .sortedBy { java.util.Locale("", it).getDisplayCountry(locale) }
                    listOf("") + present + other
                }
            }
            fun countryLabel(code: String): String {
                if (code.isEmpty()) return s.localized("Любая страна", "Any country")
                val base = "${ExitCountry.flag(code)} ${java.util.Locale("", code).getDisplayCountry(locale)}"
                val count = availableCountryCounts[code]
                return if (count != null && count > 0) "$base · ✓ $count" else base
            }
            var pickingCountry by remember { mutableStateOf(false) }
            val countryMenuState = r.getString(if (pickingCountry) R.string.bqc_expanded else R.string.bqc_collapsed)
            Row(
                Modifier.fillMaxWidth().defaultMinSize(minHeight = 60.dp)
                    .liquidGlass(cornerRadius = 14, innerSheen = true)
                    .semantics(mergeDescendants = true) { role = Role.Button; stateDescription = countryMenuState }
                    .tactileClickable { pickingCountry = true }.testTag("balancer_country")
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(rememberVectorPainter(Icons.Default.Public), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.localized("Приоритет страны", "Preferred country"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(countryLabel(value.preferredCountry), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Icon(Icons.Default.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
            }
            if (pickingCountry) {
                BalancerCountryPickerDialog(
                    countries = countries,
                    current = value.preferredCountry,
                    verifiedCounts = availableCountryCounts,
                    locale = locale,
                    onDismiss = { pickingCountry = false },
                    onSelect = { code ->
                        pickingCountry = false
                        onChange(value.copy(preferredCountry = code))
                    }
                )
            }
        }
        val goalHint = if (!showGoal || value.goals.isEmpty()) {
            ""
        } else {
            value.goals.sortedBy { it.ordinal }.joinToString("\n") { goal -> when (goal) {
                BalancerGoal.GENERAL -> ""
                BalancerGoal.TELEGRAM -> r.getString(R.string.bqc_hint_telegram)
                BalancerGoal.YOUTUBE -> r.getString(R.string.bqc_hint_youtube)
                BalancerGoal.TIKTOK -> r.getString(R.string.bqc_hint_tiktok)
                BalancerGoal.YOUTUBE_RU -> r.getString(R.string.bqc_hint_youtube_ru)
                BalancerGoal.INSTAGRAM, BalancerGoal.DISCORD, BalancerGoal.WHATSAPP, BalancerGoal.TWITCH ->
                    r.getString(R.string.bqc_hint_https_service, goalLabels.getValue(goal))
                BalancerGoal.AI -> s.localized(
                    "Проверяет чистый выходной IP для ChatGPT/OpenAI без гео-блокировки и Cloudflare 403.",
                    "Verifies a clean exit IP for ChatGPT/OpenAI without geo-blocks or Cloudflare 403."
                )
            } }
        }
        val combinedHint = if (showGoal && value.goals.size > 1) {
            s.localized("Должны работать все выбранные сервисы. ", "All selected services must work. ") + goalHint
        } else goalHint
        val metricHint = when {
            !showMetric -> ""
            value.metric == BalancerMetric.GAMING -> s.localized("Приоритет низкой задержки и малого джиттера.", "Favor low latency and jitter.")
            value.metric == BalancerMetric.ECONOMY -> s.localized("Без фоновой оптимизации и прогрева резерва. Проверки не чаще раза в 45 с в штатном режиме.", "No optimization or warm standby. Routine checks at least 45 seconds apart.")
            value.metric == BalancerMetric.ADAPTIVE -> s.localized("При нестабильной связи надёжность важнее скорости.", "Prefer reliability over speed on unstable connections.")
            value.metric.measuresSpeed -> r.getString(R.string.bqc_hint_download, value.speedBudgetMiB)
            value.metric == BalancerMetric.STABILITY -> r.getString(R.string.bqc_hint_stability)
            else -> ""
        }
        val countryHint = when {
            !showCountry || value.preferredCountry.isEmpty() || isFallbackActive -> ""
            availableCountryCounts.isNotEmpty() && (availableCountryCounts[value.preferredCountry] ?: 0) == 0 ->
                s.localized("Нет проверенных серверов", "No verified servers")
            else -> s.localized("Сначала выбранная страна", "Try the preferred country first")
        }
        val status = listOf(metricHint, countryHint).filter { it.isNotBlank() }.joinToString(" · ")
        val summary = progress?.takeIf { showGoal && it.checked > 0 }?.let { stats ->
            val counts = s.localized("Проверено ${stats.checked} · Подходят ${stats.matched}",
                "Checked ${stats.checked} · Matched ${stats.matched}")
            val reasons = stats.failures.entries.sortedByDescending { it.value }.joinToString(" · ") { (failure, count) ->
                val reason = when (failure.second) {
                    ServiceVerdict.TIMEOUT -> s.localized("таймаут", "timeout")
                    ServiceVerdict.IO_ERROR -> s.localized("ошибка сети", "network error")
                    else -> s.localized("не прошли проверку", "failed verification")
                }
                "${goalLabels.getValue(failure.first)} — $reason ($count)"
            }
            listOf(counts, reasons).filter { it.isNotEmpty() }.joinToString("\n")
        }
        val hint = listOf(summary ?: combinedHint, status).filter { it.isNotBlank() }.joinToString("\n")
        if (showCountry && isFallbackActive && value.preferredCountry.isNotEmpty() && activeExitCountry != null) {
            val prefName = java.util.Locale("", value.preferredCountry).getDisplayCountry(locale)
            val activeName = "${ExitCountry.flag(activeExitCountry)} ${java.util.Locale("", activeExitCountry).getDisplayCountry(locale)}"
            val colors = LocalAppThemeColors.current
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .liquidGlass(
                        cornerRadius = 12,
                        accentBorder = colors.accentAmber.copy(alpha = 0.55f),
                        tint = colors.accentAmber.copy(alpha = 0.09f)
                    )
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = s.localized(
                        "Серверы «$prefName» не найдены или недоступны — сейчас работает резерв ($activeName).",
                        "No working $prefName servers found — using fallback ($activeName)."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    modifier = Modifier.fillMaxWidth().testTag("balancer_country_fallback_notice")
                )
            }
        }
        if (hint.isNotEmpty()) {
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = LocalAppThemeColors.current.textSecondary,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp)
                    .testTag("balancer_quick_hint")
            )
        }
    }
}

@Composable
private fun goalIcon(goal: BalancerGoal): Painter = when (goal) {
    BalancerGoal.GENERAL -> rememberVectorPainter(Icons.Default.TrackChanges)
    BalancerGoal.TELEGRAM -> painterResource(R.drawable.ic_service_telegram)
    BalancerGoal.YOUTUBE, BalancerGoal.YOUTUBE_RU -> painterResource(R.drawable.ic_service_youtube)
    BalancerGoal.TIKTOK -> painterResource(R.drawable.ic_service_tiktok)
    BalancerGoal.INSTAGRAM -> painterResource(R.drawable.ic_service_instagram)
    BalancerGoal.DISCORD -> painterResource(R.drawable.ic_service_discord)
    BalancerGoal.WHATSAPP -> painterResource(R.drawable.ic_service_whatsapp)
    BalancerGoal.TWITCH -> painterResource(R.drawable.ic_service_twitch)
    BalancerGoal.AI -> rememberVectorPainter(Icons.Default.AutoAwesome)
}

@Composable
private fun <T> QuickBalancerDropdown(
    title: String, selection: String, icon: Painter,
    options: List<T>, current: T, optionLabel: (T) -> String,
    tag: String, modifier: Modifier, optionIcon: (@Composable (T) -> Painter)? = null,
    isSelected: (T) -> Boolean = { it == current }, closeOnSelect: Boolean = true, onSelect: (T) -> Unit
) {
    val r = LocalAppResources.current
    var expanded by remember { mutableStateOf(false) }
    val menuState = r.getString(if (expanded) R.string.bqc_expanded else R.string.bqc_collapsed)
    Box(modifier) {
        Row(Modifier.fillMaxSize().defaultMinSize(minHeight = 60.dp)
            .liquidGlass(cornerRadius = 14, innerSheen = true)
            .semantics(mergeDescendants = true) { role = Role.Button; stateDescription = menuState }
            .tactileClickable { expanded = !expanded }.testTag(tag)
            .padding(horizontal = 10.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(selection, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
            }
            Icon(Icons.Default.ExpandMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp))
        }
        SplateDropdownMenu(expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            options.forEachIndexed { index, option ->
                SplateDropdownMenuItem(text = { Text(optionLabel(option), style = MaterialTheme.typography.bodyMedium) },
                    modifier = Modifier.testTag("${tag}_option_$index").semantics { selected = isSelected(option) },
                    leadingIcon = optionIcon?.let { iconFor ->
                        { Icon(iconFor(option), null, modifier = Modifier.size(18.dp)) }
                    },
                    trailingIcon = if (isSelected(option)) ({ Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary) }) else null,
                    onClick = { if (closeOnSelect) expanded = false; onSelect(option) })
            }
        }
    }
}

@Composable
private fun BalancerCountryPickerDialog(
    countries: List<String>,
    current: String,
    verifiedCounts: Map<String, Int>,
    locale: java.util.Locale,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit
) {
    val s = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    var query by remember { mutableStateOf("") }
    val filtered = remember(countries, query, locale) {
        val q = query.trim()
        if (q.isEmpty()) countries
        else countries.filter { code ->
            if (code.isEmpty()) {
                s.localized("Любая страна", "Any country").contains(q, ignoreCase = true)
            } else {
                val localizedName = java.util.Locale("", code).getDisplayCountry(locale)
                val englishName = java.util.Locale("", code).getDisplayCountry(java.util.Locale.ENGLISH)
                code.equals(q, ignoreCase = true) ||
                    code.contains(q, ignoreCase = true) ||
                    localizedName.contains(q, ignoreCase = true) ||
                    englishName.contains(q, ignoreCase = true)
            }
        }
    }
    ToolDialog(onDismissRequest = onDismiss, maxWidth = 420.dp, maxHeight = 560.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .liquidGlass(cornerRadius = 11, accentBorder = colors.accentCyan.copy(alpha = 0.55f), innerSheen = true),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Public, contentDescription = null, tint = colors.accentCyan, modifier = Modifier.size(19.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = s.localized("Приоритет страны", "Preferred country"),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary
                    )
                    Text(
                        text = s.localized(
                            "Проверяется реальный выходной IP, а не имя сервера",
                            "Verified by real exit IP, not server name"
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                }
                SplateIconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Close, contentDescription = s.cancel, tint = colors.textSecondary, modifier = Modifier.size(20.dp))
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = { Text(s.localized("Поиск страны или кода (DE, BE, GB…)", "Search country or code (DE, BE, GB…)"), fontSize = 13.sp) },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp)) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Default.Close, contentDescription = null, tint = colors.textSecondary, modifier = Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = colors.accentCyan,
                    unfocusedBorderColor = colors.borderSubtle,
                    focusedTextColor = colors.textPrimary,
                    unfocusedTextColor = colors.textPrimary
                ),
                modifier = Modifier.fillMaxWidth().testTag("balancer_country_search")
            )
            if (filtered.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .liquidGlass(cornerRadius = 14, innerSheen = false, borderAlpha = 0.4f)
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = s.localized("Страна не найдена", "No matching country"),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textSecondary
                    )
                }
            } else {
                val hasVerified = verifiedCounts.values.any { it > 0 }
                val indexByCode = remember(filtered) {
                    filtered.withIndex().associate { (idx, code) -> code to idx }
                }
                val anyList = filtered.filter { it.isEmpty() }
                val verifiedList = filtered.filter { it.isNotEmpty() && (verifiedCounts[it] ?: 0) > 0 }
                val otherList = filtered.filter { it.isNotEmpty() && (verifiedCounts[it] ?: 0) == 0 }

                @Composable
                fun CountryOptionRow(code: String, muted: Boolean) {
                    val index = indexByCode[code] ?: 0
                    val isSelected = code == current
                    val count = if (code.isEmpty()) 0 else (verifiedCounts[code] ?: 0)
                    val title = if (code.isEmpty()) {
                        s.localized("Любая страна", "Any country")
                    } else {
                        "${ExitCountry.flag(code)} ${java.util.Locale("", code).getDisplayCountry(locale)}"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(
                                cornerRadius = 12,
                                innerSheen = isSelected,
                                accentBorder = if (isSelected) colors.accentEmerald.copy(alpha = 0.6f) else null,
                                tint = if (isSelected) colors.accentEmerald.copy(alpha = 0.10f) else null,
                                borderAlpha = if (muted && !isSelected) 0.25f else 0.4f
                            )
                            .testTag("balancer_country_option_$index")
                            .semantics { selected = isSelected }
                            .clickable(role = Role.Button) { onSelect(code) }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = when {
                                isSelected -> colors.accentEmerald
                                muted -> colors.textSecondary
                                else -> colors.textPrimary
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (code.isNotEmpty()) {
                            Text(
                                text = code,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = colors.textTertiary
                            )
                        }
                        if (count > 0) {
                            Text(
                                text = "✓ $count",
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.accentEmerald,
                                modifier = Modifier
                                    .background(colors.accentEmerald.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                        } else if (hasVerified && code.isNotEmpty()) {
                            Text(
                                text = s.localized("нет", "0"),
                                fontSize = 10.sp,
                                color = colors.textTertiary,
                                modifier = Modifier
                                    .background(colors.textTertiary.copy(alpha = 0.10f), RoundedCornerShape(8.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                        if (isSelected) {
                            Icon(Icons.Default.Check, contentDescription = null, tint = colors.accentEmerald, modifier = Modifier.size(16.dp))
                        }
                    }
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(anyList, key = { _, code -> "any_$code" }) { _, code ->
                        CountryOptionRow(code = code, muted = false)
                    }
                    if (hasVerified && verifiedList.isNotEmpty()) {
                        item(key = "header_verified") {
                            Text(
                                text = s.localized("Проверенные в подписках", "Verified in subscriptions"),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.accentEmerald,
                                modifier = Modifier.padding(top = 4.dp, start = 2.dp)
                            )
                        }
                    }
                    itemsIndexed(verifiedList, key = { _, code -> "v_$code" }) { _, code ->
                        CountryOptionRow(code = code, muted = false)
                    }
                    if (hasVerified && otherList.isNotEmpty()) {
                        item(key = "header_other") {
                            Text(
                                text = s.localized("Другие страны (пока нет проверенных)", "Other countries (none verified yet)"),
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textTertiary,
                                modifier = Modifier.padding(top = 6.dp, start = 2.dp)
                            )
                        }
                    }
                    itemsIndexed(otherList, key = { _, code -> "o_$code" }) { _, code ->
                        CountryOptionRow(code = code, muted = hasVerified)
                    }
                }
            }
            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.35f))
            SplateOutlinedButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End)) {
                Text(s.cancel)
            }
        }
    }
}
