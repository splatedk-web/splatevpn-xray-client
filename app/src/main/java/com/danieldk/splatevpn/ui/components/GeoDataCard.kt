package com.danieldk.splatevpn.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Update
import androidx.compose.material.icons.filled.VpnLock
import com.danieldk.splatevpn.ui.screens.SettingToggleRow
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.danieldk.splatevpn.R
import com.danieldk.splatevpn.data.GeoDataUpdateWorker
import com.danieldk.splatevpn.data.GeoDataFailure
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.ui.theme.LocalAppResources
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import java.text.DateFormat
import java.util.Date

@Composable
internal fun GeoDataCard(viewModel: MainViewModel) {
    val status by viewModel.geoDataStatus.collectAsState()
    val r = LocalAppResources.current
    val colors = LocalAppThemeColors.current
    val context = LocalContext.current
    val busy = status.busy
    var automatic by remember { mutableStateOf(GeoDataUpdateWorker.enabled(context)) }
    val viaVpn by viewModel.sourceDownloadsViaVpnState.collectAsState()
    GlassSettingsCard {
        SplateCardHeader(
            icon = Icons.Default.Public,
            title = r.getString(R.string.geodata_title),
            subtitle = status.revision
        )
        GlassSettingsHelp(r.getString(R.string.geodata_help))
        if (status.checkedAt > 0) Text("${r.getString(R.string.geodata_checked)}: ${DateFormat.getDateTimeInstance().format(Date(status.checkedAt))}", style = MaterialTheme.typography.bodySmall, color = colors.textTertiary)
        SettingToggleRow(Icons.Default.Update, r.getString(R.string.geodata_auto), "", automatic,
            onCheckedChange = { automatic = it; GeoDataUpdateWorker.setEnabled(context, it) })
        if (busy) GlassShimmerBar(Modifier.fillMaxWidth(), height = 8.dp)
        val resultText = when (status.result) {
            com.danieldk.splatevpn.data.GeoDataResult.UPDATED -> r.getString(R.string.geodata_result_updated, status.revision)
            com.danieldk.splatevpn.data.GeoDataResult.CURRENT -> r.getString(R.string.geodata_result_current)
            com.danieldk.splatevpn.data.GeoDataResult.ROLLED_BACK -> r.getString(R.string.geodata_result_rollback, status.revision)
            com.danieldk.splatevpn.data.GeoDataResult.NO_PREVIOUS -> r.getString(R.string.geodata_result_no_previous)
            com.danieldk.splatevpn.data.GeoDataResult.FAILED -> r.getString(when (status.failure) {
                GeoDataFailure.WIFI_REQUIRED -> R.string.geodata_wifi_required
                GeoDataFailure.VPN_REQUIRED -> R.string.geodata_vpn_required
                null -> R.string.geodata_failed
            })
            null -> null
        }
        resultText?.let {
            Text(it, color = if (status.error) colors.accentCrimson else colors.accentEmerald,
                style = MaterialTheme.typography.bodySmall)
        }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            SplateButton(onClick = viewModel::updateGeoData, enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("geodataUpdate")) {
                Text(r.getString(R.string.geodata_check))
            }
            SplateOutlinedButton(onClick = viewModel::rollbackGeoData, enabled = !busy,
                modifier = Modifier.fillMaxWidth().testTag("geodataRollback")) {
                Text(r.getString(R.string.geodata_rollback))
            }
        }
        HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.6f))
        SettingToggleRow(Icons.Default.VpnLock, r.getString(R.string.source_access_vpn), "", viaVpn,
            onCheckedChange = { viewModel.setSourceDownloadsViaVpn(it) })
        GlassSettingsHelp(r.getString(R.string.source_access_help) + "\n\n" + r.getString(R.string.source_offline_help))
    }
}
