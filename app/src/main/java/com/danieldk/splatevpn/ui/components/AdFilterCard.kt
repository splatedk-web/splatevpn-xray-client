package com.danieldk.splatevpn.ui.components

import com.danieldk.splatevpn.ui.components.SplateTextButton as TextButton
import com.danieldk.splatevpn.ui.components.SplateAlertDialog as AlertDialog
import com.danieldk.splatevpn.ui.components.SplateOutlinedButton as OutlinedButton

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.GppBad
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.data.AdFilterCompiler
import com.danieldk.splatevpn.data.AdFilterRepository
import com.danieldk.splatevpn.data.AdFilterState
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AdFilterCard(
    state: AdFilterState,
    allow: List<String>,
    update: () -> Unit,
    save: (List<String>) -> Unit,
    categories: com.danieldk.splatevpn.data.AdTrackerCategories? = null,
    onCategoriesChange: ((com.danieldk.splatevpn.data.AdTrackerCategories) -> Unit)? = null
) {
    val strings = LocalAppStrings.current
    val locale = LocalAppResources.current.configuration.locales[0]
    val colors = LocalAppThemeColors.current
    val context = LocalContext.current
    var dialog by remember { mutableStateOf(false) }
    var text by remember { mutableStateOf("") }

    val date = if (state.updatedAt == 0L) {
        strings.localized("База из приложения · работает без сети", "Bundled base · works offline")
    } else {
        val value = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(state.updatedAt))
        String.format(strings.localized("Обновлено: %s", "Updated: %s"), value)
    }

    Column(
        Modifier
            .fillMaxWidth()
            .liquidGlass(cornerRadius = 18, innerSheen = true)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(Modifier.weight(1f)) {
                SplateCardHeader(
                    icon = Icons.Default.Shield,
                    title = "AdGuard DNS",
                    subtitle = date
                )
            }
            Text(
                text = String.format(locale, "%,d", state.count),
                color = colors.accentEmerald,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.accentEmerald.copy(alpha = 0.14f))
                    .border(1.dp, colors.accentEmerald.copy(alpha = 0.35f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            )
        }

        Text(
            text = strings.localized(
                "Автообновление раз в сутки. Ручное обновление сразу перезагружает активный VPN.",
                "Updates daily. Manual updates reload the active VPN."
            ),
            color = colors.textSecondary,
            fontSize = 11.5.sp
        )
        if (state.failed) {
            Text(
                text = strings.localized(
                    "Не удалось обновить расширенную базу. Локальная защита сохранена.",
                    "Could not update extended list. Local protection is retained."
                ),
                color = colors.accentAmber,
                fontSize = 11.5.sp
            )
        }

        if (categories != null && onCategoriesChange != null) {
            val activeCount = listOf(
                categories.ads,
                categories.oemTelemetry,
                categories.socialTrackers,
                categories.phishingMalware
            ).count { it }
            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.55f))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = strings.localized("Категории блокировки", "Blocking categories"),
                    color = colors.textPrimary,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "$activeCount/4",
                    color = colors.accentCyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.accentCyan.copy(alpha = 0.14f))
                        .padding(horizontal = 6.dp, vertical = 1.dp)
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Block,
                    label = strings.localized("Реклама", "Ads"),
                    selected = categories.ads,
                    accentColor = colors.accentCyan,
                    tag = "adcat:ads",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onCategoriesChange(categories.copy(ads = !categories.ads)) }
                InteractiveOptionTile(
                    icon = Icons.Default.PhoneAndroid,
                    label = strings.localized("Телеметрия OEM", "OEM telemetry"),
                    selected = categories.oemTelemetry,
                    accentColor = colors.accentViolet,
                    tag = "adcat:oem",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onCategoriesChange(categories.copy(oemTelemetry = !categories.oemTelemetry)) }
            }
            Row(
                modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                InteractiveOptionTile(
                    icon = Icons.Default.Share,
                    label = strings.localized("Соцсети-трекеры", "Social trackers"),
                    selected = categories.socialTrackers,
                    accentColor = colors.accentAmber,
                    tag = "adcat:social",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onCategoriesChange(categories.copy(socialTrackers = !categories.socialTrackers)) }
                InteractiveOptionTile(
                    icon = Icons.Default.GppBad,
                    label = strings.localized("Фишинг и малварь", "Phishing & malware"),
                    selected = categories.phishingMalware,
                    accentColor = colors.accentEmerald,
                    tag = "adcat:malware",
                    modifier = Modifier.weight(1f).fillMaxHeight()
                ) { onCategoriesChange(categories.copy(phishingMalware = !categories.phishingMalware)) }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedButton(
                onClick = update,
                enabled = !state.updating,
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Refresh, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (state.updating) strings.localized("Обновление…", "Updating…")
                    else strings.localized("Обновить", "Update"),
                    fontSize = 12.sp
                )
            }
            OutlinedButton(
                onClick = { text = allow.joinToString("\n"); dialog = true },
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.Tune, null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(
                    String.format(strings.localized("Исключения (%d)", "Allowlist (%d)"), allow.size),
                    fontSize = 12.sp
                )
            }
        }

        TextButton(onClick = {
            val opened = runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AdFilterRepository.SOURCE))) }.isSuccess
            if (!opened) {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(android.content.ClipData.newPlainText("AdGuard DNS", AdFilterRepository.SOURCE))
                android.widget.Toast.makeText(context, strings.linkCopied, android.widget.Toast.LENGTH_SHORT).show()
            }
        }) {
            Text(strings.localized("Источник и лицензия: AdGuard · GPL-3.0", "Source and license: AdGuard · GPL-3.0"), fontSize = 10.5.sp)
        }
    }

    if (dialog) {
        val domains = text.lineSequence().map(String::trim).filter { it.isNotEmpty() }.toList()
        val valid = domains.size <= 100 && domains.all { AdFilterCompiler.normalizeDomain(it) != null }
        AlertDialog(
            onDismissRequest = { dialog = false },
            title = {
                SplateDialogHeader(
                    title = strings.localized("Исключения блокировщика", "Ad blocker exceptions"),
                    subtitle = strings.localized("До 100 доменов, по одному в строке", "Up to 100 domains, one per line"),
                    icon = Icons.Default.Shield,
                    accent = colors.accentCyan,
                    onClose = { dialog = false }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SplateDialogInsetCard(accentBorder = colors.accentCyan.copy(alpha = 0.35f), borderAlpha = 0.45f) {
                        Text(
                            text = strings.localized(
                                "Без https:// и путей. Разрешает домен и его поддомены только в блокировщике рекламы.",
                                "Without https:// or paths. Allows the domain and subdomains only in the ad blocker."
                            ),
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            lineHeight = 16.sp
                        )
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = { text = it },
                        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
                        shape = SplateDialogFieldShape,
                        colors = splateOutlinedTextFieldColors(),
                        isError = !valid,
                        minLines = 3
                    )
                    if (!valid) {
                        Text(
                            text = strings.localized("Проверьте домены и их количество", "Check domain names and count"),
                            color = colors.accentCrimson,
                            fontSize = 12.sp
                        )
                    }
                }
            },
            confirmButton = {
                SplateButton(enabled = valid, onClick = { save(domains); dialog = false }) {
                    Text(strings.localized("Сохранить", "Save"))
                }
            },
            dismissButton = {
                TextButton(onClick = { dialog = false }) { Text(strings.localized("Отмена", "Cancel")) }
            }
        )
    }
}
