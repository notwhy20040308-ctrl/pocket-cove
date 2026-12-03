@file:JvmName("PaperStationerySheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Dedicated Paper Journal Settings Folio (zero Liquid Glass calls).
 */
@Composable
internal fun PaperSettingsPage(
    state: SettingsProjection,
    taskNotifications: Boolean,
    systemAllowsNotifications: Boolean,
    onTaskNotifications: (Boolean) -> Unit,
    onSystemNotifications: () -> Unit,
    onTestNotification: () -> Unit,
    onConnection: () -> Unit,
    onScanPairingQr: () -> Unit = {},
    onUpdates: () -> Unit,
    onNight: () -> Unit,
    onPalette: () -> Unit,
    onSelectTheme: (Boolean, String) -> Unit,
    onSelectSkin: (String) -> Unit = {},
    onPaperJournal: (Boolean) -> Unit,
    onSelectStreamPace: (StreamingRenderPacer.PacePreset) -> Unit,
    onSelectEdgeHandleSide: (Boolean) -> Unit = {},
    onSelectRichMediaCacheQuota: (Int) -> Unit = {},
    onSelectSessionCacheRetention: (Int) -> Unit = {},
    onClearRichMediaCache: () -> Unit = {},
    onRestorePreviousUiVersion: () -> Unit = {},
    onRestoreBuiltinUiVersion: () -> Unit = {},
    onFollowStableUiVersion: () -> Unit = {},
    @Suppress("UNUSED_PARAMETER") onSelectReleaseChannel: (ReleaseChannel) -> Unit = {},
    onTelemetry: () -> Unit,
    onFixtures: () -> Unit,
    onToggleDeveloperArchitecture: (Boolean) -> Unit,
    onOpenArchitecture: () -> Unit,
    onAntigravityPermissions: () -> Unit = {},
    onToggleOfflineDemo: () -> Unit = {},
    onResetOfflineDemo: () -> Unit = {},
    scrollState: ScrollState,
    onDiagnostics: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onDismiss: () -> Unit,
    appLanguage: AppLanguage = LocalAppLanguageController.current.current,
    onSelectAppLanguage: (AppLanguage) -> Unit = LocalAppLanguageController.current.onSelect,
    engineeringHubEnabled: Boolean = LocalEngineeringHubController.current.checked,
    onToggleEngineeringHub: (Boolean) -> Unit = LocalEngineeringHubController.current.onToggle,
    fullscreenModeEnabled: Boolean = LocalFullscreenModeController.current.enabled,
    onToggleFullscreenMode: (Boolean) -> Unit = LocalFullscreenModeController.current.onToggle,
    onAbout: () -> Unit = LocalOpenAboutLicenses.current
) {
    val night = state.nightMode
    val palette = state.themePalette
    val ink = JournalPaper.ink(night)
    val inkMuted = JournalPaper.inkMuted(night)
    val rule = JournalPaper.rule(night)
    val stamp = JournalPaper.stamp(palette, night)
    val context = LocalContext.current
    var logSummary by remember { mutableStateOf<AppLogManager.LogSummary?>(null) }

    LaunchedEffect(context) {
        logSummary = withContext(Dispatchers.IO) {
            runCatching { AppLogManager.readSummary(context) }.getOrNull()
        }
    }
    val hasLogAlerts = (logSummary?.anrCount ?: 0) > 0 || (logSummary?.crashCount ?: 0) > 0
    val diagnosticsBadge = localizedDiagnosticsBadge(logSummary)
    val showRail by remember(scrollState) {
        derivedStateOf { ScrollStateFastScrollMath.shouldShow(scrollState.maxValue) }
    }
    Box(modifier = Modifier.fillMaxSize()) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(start = 18.dp, end = if (showRail) 26.dp else 18.dp)
            .padding(top = 8.dp, bottom = 26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {

        PaperSettingsSection(label = stringResource(R.string.settings_paper_section_hub_version), night = night) {
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_connection),
                value = localizedConnectionStatus(state, state.connectionStatus),
                ink = ink,
                inkMuted = inkMuted,
                onClick = onConnection
            ) {
                Icon(Icons.Rounded.Settings, null, tint = stamp, modifier = Modifier.size(18.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_scan_qr_pair),
                value = stringResource(R.string.settings_scan_qr_pair_value),
                ink = ink,
                inkMuted = stamp,
                onClick = onScanPairingQr
            ) {
                QrScanIcon(tint = stamp, size = 17.dp)
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_updates),
                value = localizedVersionStatus(state, state.versionStatus),
                ink = ink,
                inkMuted = if (state.appUpdate.availableRelease != null) stamp else inkMuted,
                onClick = onUpdates
            ) {
                Icon(Icons.Rounded.Refresh, null, tint = stamp, modifier = Modifier.size(18.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_dest_telemetry),
                value = state.linkStatus,
                ink = ink,
                inkMuted = inkMuted,
                onClick = onTelemetry
            ) {
                Icon(Icons.Rounded.Info, null, tint = inkMuted, modifier = Modifier.size(18.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_dest_diagnostics),
                value = diagnosticsBadge,
                ink = ink,
                inkMuted = if (hasLogAlerts) DreamColors.Warn else inkMuted,
                onClick = onDiagnostics
            ) {
                Icon(Icons.Rounded.Build, null, tint = if (hasLogAlerts) DreamColors.Warn else inkMuted, modifier = Modifier.size(17.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_agy_global_permissions),
                value = stringResource(R.string.settings_agy_global_permissions_value),
                ink = ink,
                inkMuted = stamp,
                onClick = onAntigravityPermissions
            ) {
                ComposerPermissionShieldIcon(locked = false, tint = stamp, size = 17.dp)
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_offline_demo_title),
                value = stringResource(
                    if (state.offlineDemoMode) R.string.settings_offline_demo_value_active
                    else R.string.settings_offline_demo_value_idle
                ),
                ink = ink,
                inkMuted = if (state.offlineDemoMode) stamp else inkMuted,
                onClick = onToggleOfflineDemo
            ) {
                Icon(
                    Icons.Rounded.PlayArrow,
                    null,
                    tint = if (state.offlineDemoMode) stamp else inkMuted,
                    modifier = Modifier.size(18.dp)
                )
            }
            if (state.offlineDemoMode) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                PaperSettingsActionRow(
                    title = stringResource(R.string.settings_offline_demo_reset_title),
                    value = stringResource(R.string.settings_offline_demo_reset_value),
                    ink = ink,
                    inkMuted = stamp,
                    onClick = onResetOfflineDemo
                ) {
                    Icon(
                        Icons.Rounded.Refresh,
                        null,
                        tint = stamp,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }

        PaperSettingsSection(label = stringResource(R.string.settings_section_appearance), night = night) {
            SettingsAppearanceQuickSwitch(
                state = state,
                onSelectSkin = onSelectSkin,
                onNight = onNight,
                onSelectPalette = { onSelectTheme(false, it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperLanguageRow(
                selectedLanguage = appLanguage,
                night = night,
                ink = ink,
                inkMuted = inkMuted,
                rule = rule,
                stamp = stamp,
                onSelectLanguage = onSelectAppLanguage,
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsToggleRow(
                title = stringResource(R.string.fullscreen_settings_toggle_title),
                subtitle = stringResource(R.string.fullscreen_settings_toggle_subtitle),
                checked = fullscreenModeEnabled,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onCheckedChange = onToggleFullscreenMode
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsToggleRow(
                title = stringResource(R.string.hub_settings_toggle_title),
                subtitle = stringResource(LocalEngineeringHubController.current.subtitle),
                enabled = LocalEngineeringHubController.current.interactive,
                checked = engineeringHubEnabled,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onCheckedChange = onToggleEngineeringHub
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperEdgeHandleSideRow(
                left = state.edgeHandleLeft,
                night = night,
                ink = ink,
                inkMuted = inkMuted,
                rule = rule,
                stamp = stamp,
                onSelectSide = onSelectEdgeHandleSide,
            )
        }

        PaperSettingsSection(label = stringResource(R.string.settings_paper_section_reading_ui), night = night) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_stream_pace_paper),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = ink,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = localizedStreamPaceSummary(state.streamPacePreset),
                        fontSize = 11.5.sp,
                        color = inkMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    StreamingRenderPacer.PacePreset.entries.forEach { preset ->
                        val selected = state.streamPacePreset == preset
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .journalStamp(night = night, tint = stamp, selected = selected, cornerRadius = 6.dp)
                                .clickable { onSelectStreamPace(preset) }
                                .padding(vertical = 7.5.dp, horizontal = 4.dp)
                        ) {
                            Text(
                                text = localizedStreamPaceLabel(preset),
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) stamp else ink,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperUiVersionSection(
                release = state.uiRelease,
                mainlineMode = localizedMainlineMode(state.uiRelease),
                mainlineNotice = localizedMainlineNotice(state),
                night = night,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onRestorePrevious = onRestorePreviousUiVersion,
                onRestoreBuiltin = onRestoreBuiltinUiVersion,
                onFollowStable = onFollowStableUiVersion
            )
        }

        PaperSettingsSection(label = stringResource(R.string.settings_preview_cache), night = night) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.settings_preview_cache_limit),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = ink,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${RichMediaCache.formatBytes(state.richMediaCacheUsedBytes)} / ${state.richMediaCacheQuotaMb} MB",
                        fontSize = 11.5.sp,
                        color = inkMuted,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    RichMediaCacheQuota.entries.forEach { tier ->
                        val selected = state.richMediaCacheQuotaMb == tier.mb
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .journalStamp(night = night, tint = stamp, selected = selected, cornerRadius = 6.dp)
                                .clickable { onSelectRichMediaCacheQuota(tier.mb) }
                                .padding(vertical = 7.5.dp, horizontal = 4.dp)
                        ) {
                            Text(
                                text = "${tier.mb} MB",
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) stamp else ink,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                    }
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            val activeRetention = SessionCacheRetention.fromDays(state.sessionCacheRetentionDays)
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.settings_session_cache_retention),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = ink,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = localizedSessionCacheRetentionLabel(activeRetention),
                        fontSize = 11.5.sp,
                        color = inkMuted,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    SessionCacheRetention.entries.forEach { tier ->
                        val selected = activeRetention == tier
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .journalStamp(night = night, tint = stamp, selected = selected, cornerRadius = 6.dp)
                                .clickable { onSelectSessionCacheRetention(tier.days) }
                                .padding(vertical = 7.5.dp, horizontal = 4.dp)
                        ) {
                            Text(
                                text = localizedSessionCacheRetentionLabel(tier),
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) stamp else ink,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                    }
                }
                Text(
                    text = stringResource(R.string.settings_session_cache_retention_hint),
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    color = inkMuted
                )
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_clear_chat_preview_cache),
                value = RichMediaCache.formatBytes(state.richMediaCacheUsedBytes),
                ink = ink,
                inkMuted = if (state.richMediaCacheUsedBytes > 0L) stamp else inkMuted,
                onClick = onClearRichMediaCache
            ) {
                Icon(Icons.Rounded.Delete, null, tint = inkMuted, modifier = Modifier.size(17.dp))
            }
        }

        PaperSettingsSection(label = stringResource(R.string.settings_paper_section_alerts_dev), night = night) {
            val bgLiveSync = LocalBackgroundLiveSyncController.current
            PaperSettingsToggleRow(
                title = stringResource(R.string.settings_completion_alerts),
                subtitle = null,
                checked = taskNotifications,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onCheckedChange = onTaskNotifications
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsToggleRow(
                title = stringResource(R.string.settings_bg_live_sync),
                subtitle = stringResource(R.string.settings_bg_live_sync_sub),
                checked = bgLiveSync.enabled,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onCheckedChange = bgLiveSync.onToggle
            )
            if (bgLiveSync.enabled) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.settings_bg_primary_interval),
                        fontSize = 12.sp,
                        color = inkMuted
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        LiveSyncPolicy.PRIMARY_PRESETS_SEC.forEach { sec ->
                            val selected = bgLiveSync.primaryIntervalSec == sec
                            val label = if (sec >= 60 && sec % 60 == 0) {
                                stringResource(R.string.settings_interval_minutes, sec / 60)
                            } else {
                                stringResource(R.string.settings_interval_seconds, sec)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) stamp else rule.copy(alpha = if (night) 0.25f else 0.35f))
                                    .clickable { bgLiveSync.onSelectPrimaryInterval(sec) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color.White else ink
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.settings_bg_secondary_interval),
                        fontSize = 12.sp,
                        color = inkMuted
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        LiveSyncPolicy.SECONDARY_PRESETS_SEC.forEach { sec ->
                            val selected = bgLiveSync.secondaryIntervalSec == sec
                            val label = if (sec >= 60 && sec % 60 == 0) {
                                stringResource(R.string.settings_interval_minutes, sec / 60)
                            } else {
                                stringResource(R.string.settings_interval_seconds, sec)
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(if (selected) stamp else rule.copy(alpha = if (night) 0.25f else 0.35f))
                                    .clickable { bgLiveSync.onSelectSecondaryInterval(sec) }
                                    .padding(vertical = 6.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) Color.White else ink
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                PaperSettingsActionRow(
                    title = stringResource(R.string.settings_bg_battery_opt),
                    value = stringResource(
                        if (bgLiveSync.batteryUnrestricted) R.string.settings_bg_battery_unrestricted
                        else R.string.settings_bg_battery_recommend
                    ),
                    ink = ink,
                    inkMuted = if (bgLiveSync.batteryUnrestricted) DreamColors.Live else DreamColors.Warn,
                    onClick = bgLiveSync.onRequestBatteryUnrestricted
                ) {
                    Icon(
                        Icons.Rounded.Settings,
                        null,
                        tint = if (bgLiveSync.batteryUnrestricted) DreamColors.Live else DreamColors.Warn,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            if (!systemAllowsNotifications) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                PaperSettingsActionRow(
                    title = stringResource(R.string.settings_system_notif_perm),
                    value = stringResource(R.string.settings_not_enabled),
                    ink = ink,
                    inkMuted = DreamColors.Warn,
                    onClick = onSystemNotifications
                ) {
                    Icon(Icons.Rounded.Notifications, null, tint = DreamColors.Warn, modifier = Modifier.size(18.dp))
                }
            } else if (taskNotifications) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                PaperSettingsActionRow(
                    title = stringResource(R.string.settings_test_completion_alert),
                    value = stringResource(R.string.settings_test_completion_alert_value),
                    ink = ink,
                    inkMuted = stamp,
                    onClick = onTestNotification
                ) {
                    Icon(Icons.Rounded.Notifications, null, tint = stamp, modifier = Modifier.size(18.dp))
                }
            }
            if (state.demoTools) {
                HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
                PaperSettingsActionRow(
                    title = stringResource(R.string.settings_demo_fixtures),
                    value = state.fixtureScenario.label,
                    ink = ink,
                    inkMuted = inkMuted,
                    onClick = onFixtures
                ) {
                    Icon(Icons.Rounded.Build, null, tint = inkMuted, modifier = Modifier.size(17.dp))
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsToggleRow(
                title = stringResource(R.string.settings_paper_dev_arch_toggle),
                subtitle = null,
                checked = state.developerArchitecture,
                ink = ink,
                inkMuted = inkMuted,
                stamp = stamp,
                onCheckedChange = onToggleDeveloperArchitecture
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_paper_view_arch),
                value = stringResource(
                    if (state.developerArchitecture) R.string.settings_paper_arch_toc else R.string.settings_paper_arch_enable_view
                ),
                ink = ink,
                inkMuted = stamp,
                onClick = {
                    if (!state.developerArchitecture) onToggleDeveloperArchitecture(true)
                    onOpenArchitecture()
                }
            ) {
                Icon(Icons.Rounded.Info, null, tint = stamp, modifier = Modifier.size(18.dp))
            }
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.8.dp, color = rule)
            PaperSettingsActionRow(
                title = stringResource(R.string.settings_about_licenses),
                value = state.appUpdate.currentVersionName.takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty(),
                ink = ink,
                inkMuted = inkMuted,
                onClick = onAbout
            ) {
                Icon(Icons.Rounded.Info, null, tint = inkMuted, modifier = Modifier.size(18.dp))
            }
        }
    }
    ScrollStateFastScroller(
        scrollState = scrollState,
        description = stringResource(
            R.string.common_fast_scroll_named,
            stringResource(R.string.settings_journal_title)
        ),
        paper = true,
        night = night,
        secondary = inkMuted,
        accent = stamp,
        modifier = Modifier.fillMaxSize()
    )
    }
}

@Composable
private fun PaperLanguageRow(
    selectedLanguage: AppLanguage,
    night: Boolean,
    ink: Color,
    inkMuted: Color,
    rule: Color,
    stamp: Color,
    onSelectLanguage: (AppLanguage) -> Unit,
) {
    val trackShape = RoundedCornerShape(7.dp)
    val segmentShape = RoundedCornerShape(5.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            text = stringResource(R.string.lang_title),
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            color = ink,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(trackShape)
                .background(JournalPaper.note(night))
                .border(0.8.dp, rule, trackShape)
                .padding(2.5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            AppLanguage.entries.forEach { lang ->
                val selected = selectedLanguage == lang
                val label = localizedAppLanguageLabel(lang)
                val optionDesc = stringResource(R.string.settings_lang_option_desc, label)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .clip(segmentShape)
                        .then(
                            if (selected) {
                                Modifier.journalStamp(
                                    night = night,
                                    tint = stamp,
                                    selected = true,
                                    cornerRadius = 5.dp,
                                )
                            } else {
                                Modifier
                            }
                        )
                        .semantics { contentDescription = optionDesc }
                        .selectable(selected = selected, role = Role.RadioButton) {
                            onSelectLanguage(lang)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.5.dp),
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) stamp else inkMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PaperEdgeHandleSideRow(
    left: Boolean,
    night: Boolean,
    ink: Color,
    inkMuted: Color,
    rule: Color,
    stamp: Color,
    onSelectSide: (Boolean) -> Unit,
) {
    val trackShape = RoundedCornerShape(7.dp)
    val segmentShape = RoundedCornerShape(5.dp)
    val leftLabel = stringResource(R.string.settings_side_left)
    val rightLabel = stringResource(R.string.settings_side_right)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_edge_handle_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = ink,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(trackShape)
                    .background(JournalPaper.note(night))
                    .border(0.8.dp, rule, trackShape)
                    .padding(2.5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((isLeft, label) in listOf(true to leftLabel, false to rightLabel)) {
                    val selected = left == isLeft
                    val sideDesc = stringResource(R.string.settings_edge_handle_side_desc, label)
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .widthIn(min = 52.dp)
                            .clip(segmentShape)
                            .then(
                                if (selected) {
                                    Modifier.journalStamp(
                                        night = night,
                                        tint = stamp,
                                        selected = true,
                                        cornerRadius = 5.dp,
                                    )
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = sideDesc }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                onSelectSide(isLeft)
                            }
                            .padding(horizontal = 12.dp, vertical = 5.5.dp),
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) stamp else inkMuted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_edge_handle_hint),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = inkMuted,
        )
    }
}

@Composable
private fun PaperSettingsSection(
    label: String,
    night: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.5.sp,
            color = JournalPaper.inkMuted(night),
            modifier = Modifier.padding(start = 4.dp)
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .journalCard(night = night, cornerRadius = 8.dp),
            content = content
        )
    }
}

@Composable
private fun PaperSettingsActionRow(
    title: String,
    value: String,
    ink: Color,
    inkMuted: Color,
    onClick: () -> Unit,
    icon: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        icon()
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ink, modifier = Modifier.weight(1f))
        if (value.isNotBlank()) {
            Text(value, fontSize = 12.sp, fontWeight = FontWeight.Medium, color = inkMuted)
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = inkMuted, modifier = Modifier.size(17.dp))
    }
}

@Composable
private fun PaperSettingsToggleRow(
    title: String,
    subtitle: String?,
    checked: Boolean,
    ink: Color,
    inkMuted: Color,
    stamp: Color,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = ink)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 11.sp, color = inkMuted)
            }
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = stamp
            )
        )
    }
}

@Composable
private fun PaperUiVersionSection(
    release: UiReleaseUiState,
    mainlineMode: String,
    mainlineNotice: String,
    night: Boolean,
    ink: Color,
    inkMuted: Color,
    stamp: Color,
    onRestorePrevious: () -> Unit,
    onRestoreBuiltin: () -> Unit,
    onFollowStable: () -> Unit
) {
    val active = release.activeConfig
    val builtinShort = stringResource(R.string.settings_ui_version_builtin_short)
    val shortBadge = buildString {
        append(if (active.isBuiltin) builtinShort else "r${active.revision}")
        if (mainlineMode.isNotBlank()) append(" · $mainlineMode")
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val hasWarning = mainlineNotice.isNotBlank() || release.lastConflictMessage.isNotBlank()
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.settings_ui_version),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = ink,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = shortBadge,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = if (hasWarning || release.selectionMode != UiSelectionMode.FOLLOW_STABLE) JournalPaper.margin(night) else inkMuted
            )
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = inkMuted, modifier = Modifier.size(17.dp))
        }
        if (expanded) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (mainlineNotice.isNotBlank()) {
                    Text(text = mainlineNotice, fontSize = 11.sp, color = JournalPaper.margin(night))
                }
                Text(
                    text = if (active.isBuiltin) release.activeTitle else "${release.activeTitle} · r${active.revision}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkMuted
                )
                if (release.lastConflictMessage.isNotBlank()) {
                    Text(text = release.lastConflictMessage, fontSize = 11.sp, color = JournalPaper.margin(night))
                }
                if (release.canRestorePrevious || release.canRestoreBuiltin || release.canFollowStable) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        if (release.canRestorePrevious) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 6.dp)
                                    .clickable(onClick = onRestorePrevious)
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_previous),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (release.canRestoreBuiltin) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .journalStamp(night = night, tint = stamp, selected = false, cornerRadius = 6.dp)
                                    .clickable(onClick = onRestoreBuiltin)
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_builtin),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = ink,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (release.canFollowStable) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .journalStamp(night = night, tint = stamp, selected = true, cornerRadius = 6.dp)
                                    .clickable(onClick = onFollowStable)
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = stringResource(R.string.settings_ui_follow_mainline),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = stamp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
