package com.danieldk.splatevpn.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.danieldk.splatevpn.ui.MainViewModel
import com.danieldk.splatevpn.data.ServerNode
import com.danieldk.splatevpn.ui.components.SplateAlertDialog
import com.danieldk.splatevpn.ui.components.SplateButton
import com.danieldk.splatevpn.ui.components.SplateDialogHeader
import com.danieldk.splatevpn.ui.components.SplateTextButton
import com.danieldk.splatevpn.ui.theme.LocalAppStrings
import com.danieldk.splatevpn.ui.theme.LocalAppThemeColors
import com.danieldk.splatevpn.ui.theme.contentColorOn
import com.danieldk.splatevpn.ui.theme.localized

internal const val PERSONAL_SERVER_FOLDER = "__personal__"

internal fun serverManagementName(server: ServerNode): String =
    if (server.address.isBlank()) server.name else server.name.replace(server.address, "••••")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FolderSelectionBar(
    selected: Set<String>,
    folders: Map<String, Boolean>,
    onSelectionChanged: (Set<String>) -> Unit,
    onClose: () -> Unit,
    viewModel: MainViewModel
) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    val targets = selected.intersect(folders.keys)
    val subscriptionIds = targets - PERSONAL_SERVER_FOLDER
    val personal = PERSONAL_SERVER_FOLDER in targets
    val canDisable = targets.any { folders[it] == true }
    val canEnable = targets.any { folders[it] == false }
    var deleteTargets by remember { mutableStateOf<Set<String>?>(null) }

    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp).testTag("serverFolderSelection")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(strings.localized("Выбрано папок: %d", "Folders selected: %d").format(targets.size),
                Modifier.weight(1f), color = colors.textPrimary, fontWeight = FontWeight.SemiBold)
            SplateTextButton(onClick = onClose) { Text(strings.cancel, color = colors.textSecondary) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SplateTextButton(onClick = { onSelectionChanged(if (targets == folders.keys) emptySet() else folders.keys.toSet()) },
                enabled = folders.isNotEmpty()) {
                Text(if (targets == folders.keys) strings.localized("Снять все", "Clear all")
                    else strings.localized("Выбрать все", "Select all"), color = colors.accentCyan)
            }
            if (canDisable) SplateTextButton(onClick = {
                viewModel.setServerFoldersEnabled(subscriptionIds, personal, enabled = false)
                onClose()
            }, modifier = Modifier.testTag("disableServerFolders")) {
                Text(strings.localized("Отключить", "Disable"), color = colors.textPrimary)
            }
            if (canEnable) SplateTextButton(onClick = {
                viewModel.setServerFoldersEnabled(subscriptionIds, personal, enabled = true)
                onClose()
            }, modifier = Modifier.testTag("enableServerFolders")) {
                Text(strings.localized("Включить", "Enable"), color = colors.textPrimary)
            }
            SplateTextButton(onClick = { deleteTargets = targets }, enabled = targets.isNotEmpty(),
                modifier = Modifier.testTag("deleteServerFolders")) {
                Text(strings.delete, color = if (targets.isNotEmpty()) colors.accentCrimson else colors.textTertiary)
            }
        }
    }

    deleteTargets?.let { deletion ->
        ConfirmServerManagementDelete(
            title = strings.localized("Удалить выбранные папки?", "Delete selected folders?"),
            message = strings.localized("Будет удалено папок вместе с их серверами: %d.",
                "%d folders and their servers will be deleted.").format(deletion.size),
            onDismiss = { deleteTargets = null },
            onDelete = {
                viewModel.deleteServerFolders(deletion - PERSONAL_SERVER_FOLDER, PERSONAL_SERVER_FOLDER in deletion)
                deleteTargets = null
                onClose()
            }
        )
    }
}

@Composable
internal fun ConfirmServerManagementDelete(title: String, message: String, onDismiss: () -> Unit, onDelete: () -> Unit) {
    val colors = LocalAppThemeColors.current
    val strings = LocalAppStrings.current
    SplateAlertDialog(
        onDismissRequest = onDismiss,
        title = {
            SplateDialogHeader(
                title = title,
                icon = Icons.Default.DeleteOutline,
                accent = colors.accentCrimson
            )
        },
        text = { Text(message, color = colors.textSecondary, fontSize = 13.sp) },
        confirmButton = {
            SplateButton(onClick = onDelete, modifier = Modifier.testTag("confirmServerManagementDelete"),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accentCrimson, contentColor = contentColorOn(colors.accentCrimson))) {
                Text(strings.delete)
            }
        },
        dismissButton = { SplateTextButton(onClick = onDismiss) { Text(strings.cancel, color = colors.textSecondary) } }
    )
}
