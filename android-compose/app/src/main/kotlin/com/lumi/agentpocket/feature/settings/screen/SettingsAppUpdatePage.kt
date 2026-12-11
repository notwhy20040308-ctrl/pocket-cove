@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private const val DEFAULT_VISIBLE_RELEASES = 5

@Composable
internal fun SettingsAppUpdatePage(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onCheck: () -> Unit,
    onInstall: () -> Unit,
    onOpenPermissionSettings: () -> Unit
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val context = LocalContext.current
    val release = update.availableRelease
    val changelogEntries = remember(context) { loadBundledReleaseChangelog(context) }
    var showAllReleases by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.dialog_update_current_version, update.currentVersionName), Modifier.weight(1f),
                color = tokens.colors.inkPrimary, fontWeight = FontWeight.SemiBold
            )
            TextButton(enabled = !update.checking && !update.downloading, onClick = onCheck) {
                Text(
                    stringResource(if (update.checking) R.string.dialog_update_checking else R.string.dialog_update_check),
                    color = tokens.colors.accent
                )
            }
        }
        if (release != null) {
            SettingsCardGroup(night, tokens.colors.divider) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        stringResource(R.string.dialog_update_available, release.versionName),
                        color = tokens.colors.inkPrimary,
                        fontWeight = FontWeight.Bold
                    )
                    val bytes = AppUpdater.formatBytes(update.delta?.bytes ?: release.bytes)
                    Text(
                        stringResource(R.string.dialog_update_download_info, bytes),
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary
                    )
                    if (release.notes.isNotBlank()) {
                        Text(release.notes, fontSize = 12.5.sp, color = tokens.colors.inkPrimary, lineHeight = 19.sp)
                    }
                }
            }
        }
        if (update.downloading && update.totalBytes > 0) {
            LinearProgressIndicator(
                progress = { (update.downloadedBytes.toFloat() / update.totalBytes).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = tokens.colors.accent
            )
            Text(
                "${AppUpdater.formatBytes(update.downloadedBytes)} / ${AppUpdater.formatBytes(update.totalBytes)}",
                color = tokens.colors.inkSecondary, fontSize = 12.sp
            )
        }
        val status = update.errorMessage.ifBlank { update.statusMessage }
        if (status.isNotBlank()) Text(status, color = tokens.colors.inkSecondary, fontSize = 12.sp)
        if (update.needsInstallPermission) {
            TextButton(onClick = onOpenPermissionSettings) {
                Text(stringResource(R.string.dialog_update_allow_install), color = tokens.colors.accent)
            }
        }
        if (release != null) {
            Button(
                onClick = onInstall,
                enabled = !update.downloading,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.colors.accent,
                    contentColor = tokens.colors.onAccent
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

        Spacer(Modifier.height(4.dp))
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.dialog_update_history_title),
                color = tokens.colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.dialog_update_history_subtitle),
                color = tokens.colors.inkSecondary,
                fontSize = 12.sp
            )
        }

        if (changelogEntries.isEmpty()) {
            SettingsCardGroup(night, tokens.colors.divider) {
                Text(
                    stringResource(R.string.dialog_update_history_empty),
                    modifier = Modifier.padding(14.dp),
                    color = tokens.colors.inkSecondary,
                    fontSize = 12.5.sp
                )
            }
        } else {
            val visibleEntries = if (showAllReleases || changelogEntries.size <= DEFAULT_VISIBLE_RELEASES) {
                changelogEntries
            } else {
                changelogEntries.take(DEFAULT_VISIBLE_RELEASES)
            }
            SettingsCardGroup(night, tokens.colors.divider) {
                visibleEntries.forEachIndexed { index, entry ->
                    val isInstalled = (update.currentVersionCode > 0L && entry.versionCode == update.currentVersionCode) ||
                        (update.currentVersionCode <= 0L && entry.versionName == update.currentVersionName)
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 14.dp),
                            color = tokens.colors.divider.copy(alpha = 0.55f)
                        )
                    }
                    ReleaseChangelogEntryBlock(
                        entry = entry,
                        isInstalled = isInstalled,
                        tokens = tokens
                    )
                }
            }
            if (changelogEntries.size > DEFAULT_VISIBLE_RELEASES) {
                val hiddenCount = changelogEntries.size - DEFAULT_VISIBLE_RELEASES
                TextButton(
                    onClick = { showAllReleases = !showAllReleases },
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                ) {
                    Text(
                        if (showAllReleases) {
                            stringResource(R.string.dialog_update_history_show_less)
                        } else {
                            stringResource(R.string.dialog_update_history_show_more, hiddenCount)
                        },
                        color = tokens.colors.accent,
                        fontSize = 12.5.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ReleaseChangelogEntryBlock(
    entry: ReleaseChangelogEntry,
    isInstalled: Boolean,
    tokens: UiSkinTokens,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "v${entry.versionName}",
                color = tokens.colors.inkPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = stringResource(R.string.dialog_update_history_build_code, entry.versionCode),
                color = tokens.colors.inkSecondary,
                fontSize = 11.5.sp
            )
            if (isInstalled) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(tokens.colors.accent.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.dialog_update_history_current_badge),
                        color = tokens.colors.accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (entry.date.isNotBlank()) {
                Text(
                    text = entry.date,
                    color = tokens.colors.inkSecondary,
                    fontSize = 11.5.sp
                )
            }
        }
        Text(
            text = entry.title,
            color = tokens.colors.inkPrimary,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            entry.highlights.forEach { bullet ->
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Text("•", color = tokens.colors.accent, fontSize = 12.5.sp, lineHeight = 18.sp)
                    Text(
                        text = bullet,
                        color = tokens.colors.inkSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}
