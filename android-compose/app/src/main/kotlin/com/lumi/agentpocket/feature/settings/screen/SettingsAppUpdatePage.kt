@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R

@Composable
internal fun SettingsAppUpdatePage(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onOpenPermissionSettings: () -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val release = update.availableRelease
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.dialog_update_current_version, update.currentVersionName), Modifier.weight(1f),
                color = tokens.inkMain, fontWeight = FontWeight.SemiBold
            )
            TextButton(enabled = !update.checking && !update.downloading, onClick = onCheck) {
                Text(
                    stringResource(if (update.checking) R.string.dialog_update_checking else R.string.dialog_update_check),
                    color = tokens.accent
                )
            }
        }
        if (release != null) {
            SettingsCardGroup(night, tokens.edge) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.dialog_update_available, release.versionName),
                        color = tokens.inkMain,
                        fontWeight = FontWeight.Bold
                    )
                    val bytes = AppUpdater.formatBytes(update.delta?.bytes ?: release.bytes)
                    Text(
                        stringResource(R.string.dialog_update_download_info, bytes),
                        fontSize = 12.sp,
                        color = tokens.inkSub
                    )
                    if (release.notes.isNotBlank()) {
                        Text(release.notes, fontSize = 12.5.sp, color = tokens.inkMain, lineHeight = 19.sp)
                    }
                }
            }
        }
        if (update.downloading && update.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { (update.downloadedBytes.toFloat() / update.totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = tokens.accent
            )
            Text(
                "${AppUpdater.formatBytes(update.downloadedBytes)} / ${AppUpdater.formatBytes(update.totalBytes)}",
                color = tokens.inkSub, fontSize = 12.sp
            )
        }
        val status = update.errorMessage.ifBlank { update.statusMessage }
        if (status.isNotBlank()) Text(status, color = tokens.inkSub, fontSize = 12.sp)
        if (update.needsInstallPermission) {
            TextButton(onClick = onOpenPermissionSettings) {
                Text(stringResource(R.string.dialog_update_allow_install), color = tokens.accent)
            }
        }
        if (release != null) {
            Button(
                onClick = onInstall,
                enabled = !update.downloading,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.accent,
                    contentColor = tokens.onAccent
                )
            ) {
                Text(
                    stringResource(
                        when {
                            update.downloading -> R.string.dialog_update_downloading
                            update.readyToInstall -> R.string.dialog_update_install_now
                            else -> R.string.dialog_update_download_install
                        }
                    )
                )
            }
        }
    }
}
