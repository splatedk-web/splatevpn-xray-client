package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Gavel
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.localized
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

private const val IGARECK_PROJECT = "https://github.com/igareck/anti-dpi-for-russia"
private const val IGARECK_GPL = "licenses/Igareck-Android-GPL-3.0-or-later.txt"
private const val IGARECK_NOTICES = "THIRD_PARTY_NOTICES.md"

@Composable
internal fun IgareckAboutDialog(onDismiss: () -> Unit) {
    val assets = LocalContext.current.assets
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    val uriHandler = LocalUriHandler.current
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var license by rememberSaveable { mutableStateOf<String?>(null) }
    var linkFailed by rememberSaveable { mutableStateOf(false) }
    var version by remember(assets) { mutableStateOf<String?>(null) }
    LaunchedEffect(assets) {
        version = withContext(Dispatchers.IO) {
            runCatching {
                val info = assets.open("BUILD_INFO.json").bufferedReader().use { it.readText() }
                JSONObject(info).getString("version")
            }.getOrNull()
        }
    }
    val mainDocuments = listOf(IGARECK_GPL, IGARECK_NOTICES)
    var documents by remember(assets) { mutableStateOf(mainDocuments) }
    LaunchedEffect(assets) {
        documents = mainDocuments + withContext(Dispatchers.IO) {
            runCatching { assets.list("licenses").orEmpty() }.getOrDefault(emptyArray())
                .sorted().map { "licenses/$it" }
                .filter { it.endsWith(".txt") && it !in mainDocuments }
        }
    }

    fun licenseTitle(path: String): String = when (path) {
        IGARECK_GPL -> "Igareck AntiDPI · GPL-3.0-or-later"
        IGARECK_NOTICES -> strings.localized("Сторонние компоненты и изменения", "Third-party notices and changes")
        else -> path.substringAfterLast('/').removeSuffix(".txt")
    }

    fun licenseSubtitle(path: String): String = when (path) {
        IGARECK_GPL -> "GNU General Public License v3"
        IGARECK_NOTICES -> "Markdown · ${strings.localized("Уведомления и интеграция", "Notices & changes")}"
        else -> path.substringAfterLast('/')
    }

    fun back() {
        when {
            license != null -> license = null
            showLicenses -> showLicenses = false
            else -> onDismiss()
        }
    }

    val currentLicense = license
    val inSubView = currentLicense != null || showLicenses

    ToolDialog(::back, maxWidth = 460.dp, maxHeight = 640.dp) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (inSubView) {
                    SplateIconButton(onClick = ::back, modifier = Modifier.size(36.dp)) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = strings.localized("Назад", "Back"),
                            tint = colors.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .liquidGlass(cornerRadius = 12, accentBorder = colors.accentCyan.copy(alpha = 0.55f), innerSheen = true),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Shield, contentDescription = null, tint = colors.accentCyan, modifier = Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = when {
                            currentLicense != null -> licenseTitle(currentLicense)
                            showLicenses -> strings.localized("Лицензии Anti-DPI", "Anti-DPI licenses")
                            else -> version?.let { "Igareck AntiDPI · $it" } ?: "Igareck AntiDPI"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = when {
                            currentLicense != null -> licenseSubtitle(currentLicense)
                            showLicenses -> strings.localized(
                                "Компоненты и лицензии (%d)",
                                "Components & licenses (%d)"
                            ).format(documents.size)
                            else -> "© 2026 Igor Krauch · GPL-3.0-or-later"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SplateIconButton(onClick = onDismiss, modifier = Modifier.size(36.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = strings.localized("Закрыть", "Close"),
                        tint = colors.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.45f))

            when {
                currentLicense != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .liquidGlass(cornerRadius = 16, innerSheen = false, borderAlpha = 0.45f)
                    ) {
                        IgareckLicenseText(
                            path = currentLicense,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp)
                        )
                    }
                }
                showLicenses -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        contentPadding = PaddingValues(vertical = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(documents, key = { it }) { path ->
                            val icon = when (path) {
                                IGARECK_GPL -> Icons.Default.Gavel
                                IGARECK_NOTICES -> Icons.Default.Info
                                else -> Icons.Default.Description
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .liquidGlass(cornerRadius = 14, innerSheen = false, borderAlpha = 0.45f)
                                    .tvFocusOutline()
                                    .clickable(role = Role.Button) { license = path }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .background(colors.accentCyan.copy(alpha = 0.12f), RoundedCornerShape(10.dp)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(icon, contentDescription = null, tint = colors.accentCyan, modifier = Modifier.size(18.dp))
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = licenseTitle(path),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = colors.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = licenseSubtitle(path),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                    contentDescription = null,
                                    tint = colors.textTertiary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
                else -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .liquidGlass(cornerRadius = 16, innerSheen = true, borderAlpha = 0.5f)
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = strings.localized(
                                "SplateVPN использует исходный код и стратегии из проекта igareck.",
                                "SplateVPN uses source code and strategies from igareck's project."
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.textPrimary
                        )
                        Text(
                            text = strings.localized(
                                "Без гарантий. Распространение на условиях лицензии GPL.",
                                "No warranty. Redistribution is permitted under the terms of the GPL."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SplateOutlinedButton(
                            onClick = { linkFailed = runCatching { uriHandler.openUri(IGARECK_PROJECT) }.isFailure },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.localized("Исходный проект на GitHub", "Original project on GitHub"))
                        }
                        if (linkFailed) {
                            SelectionContainer {
                                Text(
                                    text = IGARECK_PROJECT,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = colors.accentCyan,
                                    modifier = Modifier.padding(horizontal = 4.dp)
                                )
                            }
                        }
                        SplateOutlinedButton(
                            onClick = { showLicenses = true },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Default.Description, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(strings.localized("Лицензии", "Licenses"))
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.35f))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                SplateOutlinedButton(onClick = ::back) {
                    Text(
                        if (inSubView) strings.localized("Назад", "Back")
                        else strings.localized("Закрыть", "Close")
                    )
                }
            }
        }
    }
}

@Composable
private fun IgareckLicenseText(path: String, modifier: Modifier) {
    val assets = LocalContext.current.assets
    val strings = LocalAppStrings.current
    val colors = LocalAppThemeColors.current
    var document by remember(path, assets) { mutableStateOf<Result<String>?>(null) }
    LaunchedEffect(path, assets) {
        document = withContext(Dispatchers.IO) {
            runCatching { assets.open(path).bufferedReader().use { it.readText() } }
        }
    }
    val text = document?.getOrNull()
    Column(modifier.verticalScroll(rememberScrollState())) {
        when {
            text == null -> Text(
                text = if (document == null) strings.localized("Загрузка…", "Loading…")
                else strings.localized("Не удалось открыть текст лицензии.", "Could not open the license text."),
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            path == IGARECK_NOTICES -> MarkdownContent(text)
            else -> SelectionContainer {
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    lineHeight = 16.sp,
                    color = colors.textPrimary,
                    modifier = Modifier.horizontalScroll(rememberScrollState())
                )
            }
        }
    }
}
