@file:JvmName("PocketSettingsSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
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
import com.lumi.agentpocket.core.theme.AppDisplayPrefsStore
import com.lumi.agentpocket.core.theme.AppLanguage
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.LocalFullscreenModeController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PocketSettingsSheet(
    state: SettingsProjection,
    taskNotifications: Boolean,
    systemAllowsNotifications: Boolean,
    onTaskNotifications: (Boolean) -> Unit,
    onSystemNotifications: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onTestNotification: () -> Unit = {},
    onConnection: () -> Unit,
    onScanPairingQr: () -> Unit = {},
    onUpdates: () -> Unit,
    onNight: () -> Unit,
    onPalette: () -> Unit,
    onSelectSkin: ((String) -> Unit)? = null,
    onPaperJournal: (Boolean) -> Unit,
    onSelectTheme: ((Boolean, String) -> Unit)? = null,
    onSelectStreamPace: ((StreamingRenderPacer.PacePreset) -> Unit)? = null,
    onSelectEdgeHandleSide: ((Boolean) -> Unit)? = null,
    onSelectRichMediaCacheQuota: ((Int) -> Unit)? = null,
    onSelectRichMediaVideoCacheQuota: ((Int) -> Unit)? = null,
    onSelectSessionCacheRetention: ((Int) -> Unit)? = null,
    onClearRichMediaCache: (() -> Unit)? = null,
    onClearRichMediaImageCache: (() -> Unit)? = null,
    onClearRichMediaVideoCache: (() -> Unit)? = null,
    onTelemetry: () -> Unit,
    onFixtures: () -> Unit,
    onToggleDeveloperArchitecture: (Boolean) -> Unit = {},
    onOpenArchitecture: () -> Unit = {},
    onAntigravityPermissions: () -> Unit = {},
    onToggleOfflineDemo: () -> Unit = {},
    onResetOfflineDemo: () -> Unit = {},
    scrollState: ScrollState,
    onDiagnostics: () -> Unit,
    @Suppress("UNUSED_PARAMETER") onDismiss: () -> Unit,
    appLanguage: AppLanguage = LocalAppLanguageController.current.current,
    onSelectAppLanguage: (AppLanguage) -> Unit = LocalAppLanguageController.current.onSelect,
    engineeringHubEnabled: Boolean = LocalEngineeringHubController.current.enabled,
    onToggleEngineeringHub: (Boolean) -> Unit = LocalEngineeringHubController.current.onToggle,
    fullscreenModeEnabled: Boolean = LocalFullscreenModeController.current.enabled,
    onToggleFullscreenMode: (Boolean) -> Unit = LocalFullscreenModeController.current.onToggle,
    onAbout: () -> Unit = LocalOpenAboutLicenses.current
) {
    val night = state.nightMode
    val palette = state.themePalette
    val currentSkinTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (currentSkinTokens.night == night && currentSkinTokens.palette == palette) {
        currentSkinTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val glassEdge = skinTokens.colors.divider
    val liveColor = skinTokens.colors.live
    val warnColor = skinTokens.colors.warn
    val chipShape = skinTokens.shapes.chip
    val renderPolicy = LocalRenderPolicy.current
    val context = LocalContext.current
    val displayPrefs by AppDisplayPrefsStore.stateFlow.collectAsState()
    val perfCaptureEnabled by PerformanceDiagnosticsRecorder.captureEnabledFlow.collectAsState()
    val perfQueueStats by PerformanceReportQueue.statsFlow.collectAsState()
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
                .padding(top = skinTokens.metrics.sheetTopPadding, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsCardGroup(night = night, glassEdge = glassEdge) {
                if (skinTokens.capabilities.showEditorialDoubleRules) {
                    SettingsSectionEyebrow(
                        text = stringResource(R.string.settings_paper_section_hub_version),
                        inkSub = inkSub,
                        skinTokens = skinTokens,
                    )
                }
                val forceReconnect = LocalForceReconnect.current
                val reconnecting = LocalReconnectInProgress.current
                SettingsConnectionQuickRow(
                    title = stringResource(R.string.settings_connection),
                    statusValue = localizedConnectionStatus(state, state.connectionStatus),
                    online = state.connMeta.online && !state.connMeta.stale,
                    reconnecting = reconnecting,
                    night = night,
                    skinTokens = skinTokens,
                    onOpenConnection = onConnection,
                    onForceReconnect = forceReconnect,
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_scan_qr_pair),
                    value = stringResource(R.string.settings_scan_qr_pair_value),
                    valueColor = accent,
                    icon = { QrScanIcon(tint = accent, size = 18.dp) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onScanPairingQr
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_updates),
                    value = localizedVersionStatus(state, state.versionStatus),
                    valueColor = if (state.appUpdate.availableRelease != null) liveColor else inkSub,
                    icon = { Icon(Icons.Rounded.Refresh, null, tint = if (state.appUpdate.availableRelease != null) liveColor else accent, modifier = Modifier.size(19.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onUpdates
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_dest_telemetry),
                    value = state.linkStatus,
                    icon = { Icon(Icons.Rounded.Info, null, tint = inkSub, modifier = Modifier.size(19.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onTelemetry
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_dest_diagnostics),
                    value = diagnosticsBadge,
                    valueColor = if (hasLogAlerts) warnColor else inkSub,
                    icon = {
                        Icon(
                            Icons.Rounded.Build,
                            null,
                            tint = if (hasLogAlerts) warnColor else inkSub,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onDiagnostics
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_agy_global_permissions),
                    value = stringResource(R.string.settings_agy_global_permissions_value),
                    icon = { ComposerPermissionShieldIcon(locked = false, tint = accent, size = 18.dp) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onAntigravityPermissions
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_offline_demo_title),
                    value = stringResource(
                        if (state.offlineDemoMode) R.string.settings_offline_demo_value_active
                        else R.string.settings_offline_demo_value_idle
                    ),
                    valueColor = if (state.offlineDemoMode) accent else inkSub,
                    icon = {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            null,
                            tint = if (state.offlineDemoMode) accent else inkSub,
                            modifier = Modifier.size(19.dp)
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onToggleOfflineDemo
                )
                if (state.offlineDemoMode) {
                    SettingsHairline(glassEdge, night)
                    SettingsActionRow(
                        title = stringResource(R.string.settings_offline_demo_reset_title),
                        value = stringResource(R.string.settings_offline_demo_reset_value),
                        valueColor = accent,
                        icon = {
                            Icon(
                                Icons.Rounded.Refresh,
                                null,
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onClick = onResetOfflineDemo
                    )
                }
            }

            SettingsCardGroup(night = night, glassEdge = glassEdge) {
                SettingsSectionEyebrow(
                    text = stringResource(R.string.settings_section_appearance),
                    inkSub = inkSub,
                    skinTokens = skinTokens,
                )
                SettingsAppearanceQuickSwitch(
                    state = state,
                    onSelectSkin = onSelectSkin ?: { onPaperJournal(it == "paper_journal") },
                    onNight = onNight,
                    onSelectPalette = { selectedPalette ->
                        if (onSelectTheme != null) onSelectTheme(night, selectedPalette) else onPalette()
                    }
                )
                SettingsHairline(glassEdge, night)
                GlassLanguageRow(
                    selectedLanguage = appLanguage,
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    onSelectLanguage = onSelectAppLanguage,
                )
                SettingsHairline(glassEdge, night)
                GlassFontScaleRow(
                    selectedPreset = displayPrefs.fontScalePreset,
                    fontFamily = displayPrefs.fontFamily,
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onSelectPreset = { preset -> AppDisplayPrefsStore.setFontScale(context, preset) },
                )
                SettingsHairline(glassEdge, night)
                val perfProfile = LocalPocketPerformanceProfile.current
                RenderPerformanceTierRow(
                    selectedTier = displayPrefs.renderTier,
                    renderPolicy = renderPolicy,
                    skinTokens = skinTokens,
                    night = night,
                    accent = accent,
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onSelectTier = { tier -> AppDisplayPrefsStore.setRenderTier(context, tier) },
                )
                SettingsHairline(glassEdge, night)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_perf_host_prewarm_title),
                    subtitle = if (perfProfile.streamPrewarm.enabled) {
                        stringResource(
                            R.string.settings_perf_host_prewarm_subtitle_on,
                            perfProfile.streamPrewarm.interactiveAheadRows,
                            perfProfile.sessionPrewarm.maxCandidates,
                        )
                    } else {
                        stringResource(R.string.settings_perf_host_prewarm_subtitle_off)
                    },
                    checked = displayPrefs.prewarmEnabled,
                    icon = {
                        Icon(
                            Icons.Rounded.PlayArrow,
                            null,
                            tint = if (displayPrefs.prewarmEnabled) accent else inkSub,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = { enabled -> AppDisplayPrefsStore.setPrewarmEnabled(context, enabled) },
                )
                if (perfProfile.supportsDownsampledBackdropToggle) {
                    SettingsHairline(glassEdge, night)
                    SettingsToggleRow(
                        title = stringResource(R.string.settings_perf_host_backdrop_title),
                        subtitle = if (perfProfile.backdropCapture.enabled) {
                            stringResource(R.string.settings_perf_host_backdrop_subtitle_on)
                        } else {
                            stringResource(R.string.settings_perf_host_backdrop_subtitle_off)
                        },
                        checked = displayPrefs.downsampledBackdropEnabled,
                        icon = {
                            Icon(
                                Icons.Rounded.Build,
                                null,
                                tint = if (displayPrefs.downsampledBackdropEnabled) accent else inkSub,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onCheckedChange = { enabled -> AppDisplayPrefsStore.setDownsampledBackdropEnabled(context, enabled) },
                    )
                }
                SettingsHairline(glassEdge, night)
                var cacheStats by remember { mutableStateOf(PocketPerformanceHost.markdownCacheStats()) }
                SettingsActionRow(
                    title = stringResource(R.string.settings_perf_host_clear_cache_title),
                    subtitle = stringResource(
                        R.string.settings_perf_host_clear_cache_subtitle,
                        cacheStats.astEntries,
                        cacheStats.annotatedEntries,
                    ),
                    value = stringResource(R.string.settings_perf_host_clear_cache_action),
                    icon = {
                        Icon(
                            Icons.Rounded.Delete,
                            null,
                            tint = inkSub,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    valueColor = accent,
                    onClick = {
                        val cleared = PocketPerformanceHost.clearMarkdownCaches()
                        cacheStats = PocketPerformanceHost.markdownCacheStats()
                        Toast.makeText(
                            context,
                            context.getString(
                                R.string.settings_perf_host_cache_cleared_toast,
                                cleared.astEntries,
                                cleared.annotatedEntries,
                            ),
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                )
                SettingsHairline(glassEdge, night)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_fps_overlay_title),
                    subtitle = stringResource(R.string.settings_fps_overlay_subtitle),
                    checked = displayPrefs.showFpsOverlay,
                    icon = { FpsMonitorIcon(tint = if (displayPrefs.showFpsOverlay) accent else inkSub, active = displayPrefs.showFpsOverlay, size = 18.dp) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = { enabled -> AppDisplayPrefsStore.setShowFpsOverlay(context, enabled) }
                )
                SettingsHairline(glassEdge, night)
                val perfSubtitle = if (perfCaptureEnabled) {
                    stringResource(
                        R.string.diag_perf_queue_stats_fmt,
                        perfQueueStats.pendingCount,
                        perfQueueStats.sentCount,
                        perfQueueStats.attentionCount,
                    )
                } else {
                    stringResource(R.string.diag_perf_capture_sub)
                }
                SettingsToggleRow(
                    title = stringResource(R.string.diag_perf_capture_title),
                    subtitle = perfSubtitle,
                    checked = perfCaptureEnabled,
                    icon = {
                        Icon(
                            Icons.Rounded.Info,
                            null,
                            tint = if (perfCaptureEnabled) accent else inkSub,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = { enabled ->
                        PerformanceDiagnosticsRecorder.setCaptureEnabled(context, enabled)
                    },
                )
                SettingsHairline(glassEdge, night)
                SettingsToggleRow(
                    title = stringResource(R.string.fullscreen_settings_toggle_title),
                    subtitle = stringResource(R.string.fullscreen_settings_toggle_subtitle),
                    checked = fullscreenModeEnabled,
                    icon = { FullscreenImmersiveIcon(tint = accent, active = fullscreenModeEnabled, size = 18.dp) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = onToggleFullscreenMode
                )
                SettingsHairline(glassEdge, night)
                SettingsToggleRow(
                    title = stringResource(R.string.hub_settings_toggle_title),
                    subtitle = stringResource(R.string.hub_settings_toggle_subtitle),
                    checked = engineeringHubEnabled,
                    icon = { Icon(Icons.Rounded.Build, null, tint = accent, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = onToggleEngineeringHub
                )
                if (onSelectEdgeHandleSide != null) {
                    SettingsHairline(glassEdge, night)
                    GlassEdgeHandleSideRow(
                        left = state.edgeHandleLeft,
                        night = night,
                        accent = accent,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onSelectSide = onSelectEdgeHandleSide,
                    )
                }
            }

            SettingsCardGroup(night = night, glassEdge = glassEdge) {
                if (skinTokens.capabilities.showEditorialDoubleRules) {
                    SettingsSectionEyebrow(
                        text = stringResource(R.string.settings_paper_section_reading_ui),
                        inkSub = inkSub,
                        skinTokens = skinTokens,
                    )
                }
                if (onSelectStreamPace != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (skinTokens.capabilities.showEditorialDoubleRules) R.string.settings_stream_pace_paper
                                    else R.string.settings_stream_pace_glass
                                ),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = inkMain,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = localizedStreamPaceSummary(state.streamPacePreset),
                                fontSize = 11.5.sp,
                                color = inkSub,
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
                                val paceMod = with(provider) {
                                    Modifier
                                        .weight(1f)
                                        .clip(chipShape)
                                        .chipSurface(
                                            tokens = skinTokens,
                                            tint = if (selected) accent else Color.Unspecified,
                                            selected = selected,
                                        )
                                        .clickable { onSelectStreamPace(preset) }
                                        .padding(vertical = 7.dp, horizontal = 4.dp)
                                }
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = paceMod,
                                ) {
                                    Text(
                                        text = localizedStreamPaceLabel(preset),
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) (if (night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent) else inkMain,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SettingsCardGroup(night = night, glassEdge = glassEdge) {
                if (skinTokens.capabilities.showEditorialDoubleRules) {
                    SettingsSectionEyebrow(
                        text = stringResource(R.string.settings_paper_section_alerts_dev),
                        inkSub = inkSub,
                        skinTokens = skinTokens,
                    )
                }
                val bgLiveSync = LocalBackgroundLiveSyncController.current
                SettingsToggleRow(
                    title = stringResource(R.string.settings_completion_alerts),
                    checked = taskNotifications,
                    icon = { Icon(Icons.Rounded.Notifications, null, tint = accent, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    onCheckedChange = onTaskNotifications
                )
                SettingsHairline(glassEdge, night)
                SettingsToggleRow(
                    title = stringResource(R.string.settings_bg_live_sync),
                    subtitle = stringResource(R.string.settings_bg_live_sync_sub),
                    checked = bgLiveSync.enabled,
                    icon = { Icon(Icons.Rounded.Refresh, null, tint = accent, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onCheckedChange = bgLiveSync.onToggle
                )
                if (bgLiveSync.enabled) {
                    SettingsHairline(glassEdge, night)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.settings_bg_primary_interval),
                            fontSize = 12.sp,
                            color = inkSub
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
                                        .clip(chipShape)
                                        .background(if (selected) accent else inkSub.copy(alpha = if (night) 0.16f else 0.08f))
                                        .clickable { bgLiveSync.onSelectPrimaryInterval(sec) }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) skinTokens.colors.onAccent else inkMain
                                    )
                                }
                            }
                        }
                        Text(
                            text = stringResource(R.string.settings_bg_secondary_interval),
                            fontSize = 12.sp,
                            color = inkSub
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
                                        .clip(chipShape)
                                        .background(if (selected) accent else inkSub.copy(alpha = if (night) 0.16f else 0.08f))
                                        .clickable { bgLiveSync.onSelectSecondaryInterval(sec) }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) skinTokens.colors.onAccent else inkMain
                                    )
                                }
                            }
                        }
                    }
                    SettingsHairline(glassEdge, night)
                    SettingsActionRow(
                        title = stringResource(R.string.settings_bg_battery_opt),
                        value = stringResource(
                            if (bgLiveSync.batteryUnrestricted) R.string.settings_bg_battery_unrestricted
                            else R.string.settings_bg_battery_recommend
                        ),
                        valueColor = if (bgLiveSync.batteryUnrestricted) liveColor else warnColor,
                        icon = {
                            Icon(
                                Icons.Rounded.Settings,
                                null,
                                tint = if (bgLiveSync.batteryUnrestricted) liveColor else warnColor,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onClick = bgLiveSync.onRequestBatteryUnrestricted
                    )
                }
                if (!systemAllowsNotifications) {
                    SettingsHairline(glassEdge, night)
                    SettingsActionRow(
                        title = stringResource(R.string.settings_system_notif_perm),
                        value = stringResource(R.string.settings_not_enabled),
                        valueColor = warnColor,
                        icon = { Icon(Icons.Rounded.Notifications, null, tint = warnColor, modifier = Modifier.size(18.dp)) },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onClick = onSystemNotifications
                    )
                }
                if (onSelectRichMediaCacheQuota != null || onSelectRichMediaVideoCacheQuota != null || onClearRichMediaCache != null) {
                    SettingsHairline(glassEdge, night)
                    var cacheExpanded by rememberSaveable { mutableStateOf(false) }
                    SettingsActionRow(
                        title = stringResource(R.string.settings_preview_cache),
                        value = stringResource(
                            R.string.settings_preview_cache_summary_fmt,
                            RichMediaCache.formatBytes(state.richMediaImageCacheUsedBytes),
                            RichMediaCache.formatBytes(state.richMediaVideoCacheUsedBytes)
                        ),
                        icon = { Icon(Icons.Rounded.Delete, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onClick = { cacheExpanded = !cacheExpanded }
                    )
                    if (cacheExpanded) {
                        val selectedChipTextColor = if (night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            if (onSelectRichMediaCacheQuota != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_image_cache_pool),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = inkSub
                                    )
                                    Text(
                                        text = "${RichMediaCache.formatBytes(state.richMediaImageCacheUsedBytes)} / ${state.richMediaCacheQuotaMb} MB",
                                        fontSize = 11.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        color = inkSub,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    RichMediaCacheQuota.entries.forEach { tier ->
                                        val selected = state.richMediaCacheQuotaMb == tier.mb
                                        val inlayBg = if (selected) accent.copy(alpha = if (night) 0.22f else 0.14f) else inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                                        val inlayEdge = if (selected) accent.copy(alpha = if (night) 0.50f else 0.40f) else inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(chipShape)
                                                .background(inlayBg)
                                                .border(0.5.dp, inlayEdge, chipShape)
                                                .clickable { onSelectRichMediaCacheQuota(tier.mb) }
                                                .padding(vertical = 7.dp, horizontal = 4.dp)
                                        ) {
                                            Text(
                                                text = "${tier.mb} MB",
                                                fontSize = 11.5.sp,
                                                fontFamily = skinTokens.typography.metaFont,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) selectedChipTextColor else inkMain,
                                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            if (onSelectRichMediaVideoCacheQuota != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(R.string.settings_video_cache_pool),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = inkSub
                                    )
                                    Text(
                                        text = "${RichMediaCache.formatBytes(state.richMediaVideoCacheUsedBytes)} / ${state.richMediaVideoCacheQuotaMb} MB",
                                        fontSize = 11.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        color = inkSub,
                                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                                    )
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    RichMediaVideoCacheQuota.entries.forEach { tier ->
                                        val selected = state.richMediaVideoCacheQuotaMb == tier.mb
                                        val inlayBg = if (selected) accent.copy(alpha = if (night) 0.22f else 0.14f) else inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                                        val inlayEdge = if (selected) accent.copy(alpha = if (night) 0.50f else 0.40f) else inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(chipShape)
                                                .background(inlayBg)
                                                .border(0.5.dp, inlayEdge, chipShape)
                                                .clickable { onSelectRichMediaVideoCacheQuota(tier.mb) }
                                                .padding(vertical = 7.dp, horizontal = 4.dp)
                                        ) {
                                            Text(
                                                text = "${tier.mb} MB",
                                                fontSize = 11.5.sp,
                                                fontFamily = skinTokens.typography.metaFont,
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (selected) selectedChipTextColor else inkMain,
                                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            }
                            if (onClearRichMediaImageCache != null || onClearRichMediaVideoCache != null) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    if (onClearRichMediaImageCache != null) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(chipShape)
                                                .background(inkMain.copy(alpha = if (night) 0.07f else 0.05f))
                                                .clickable(onClick = onClearRichMediaImageCache)
                                                .padding(vertical = 8.dp, horizontal = 4.dp)
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    R.string.settings_clear_image_cache_fmt,
                                                    RichMediaCache.formatBytes(state.richMediaImageCacheUsedBytes)
                                                ),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (state.richMediaImageCacheUsedBytes > 0L) accent else inkSub,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                    if (onClearRichMediaVideoCache != null) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(chipShape)
                                                .background(inkMain.copy(alpha = if (night) 0.07f else 0.05f))
                                                .clickable(onClick = onClearRichMediaVideoCache)
                                                .padding(vertical = 8.dp, horizontal = 4.dp)
                                        ) {
                                            Text(
                                                text = stringResource(
                                                    R.string.settings_clear_video_cache_fmt,
                                                    RichMediaCache.formatBytes(state.richMediaVideoCacheUsedBytes)
                                                ),
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                color = if (state.richMediaVideoCacheUsedBytes > 0L) accent else inkSub,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                }
                            } else if (onClearRichMediaCache != null) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(chipShape)
                                        .background(inkMain.copy(alpha = if (night) 0.07f else 0.05f))
                                        .clickable(onClick = onClearRichMediaCache)
                                        .padding(vertical = 8.dp)
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.settings_clear_cache_fmt,
                                            RichMediaCache.formatBytes(state.richMediaCacheUsedBytes)
                                        ),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = if (state.richMediaCacheUsedBytes > 0L) accent else inkSub
                                    )
                                }
                            }
                        }
                    }
                }
                if (onSelectSessionCacheRetention != null) {
                    val activeRetention = SessionCacheRetention.fromDays(state.sessionCacheRetentionDays)
                    SettingsHairline(glassEdge, night)
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.settings_session_cache_retention),
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Medium,
                                color = inkMain,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = localizedSessionCacheRetentionLabel(activeRetention),
                                fontSize = 11.5.sp,
                                fontFamily = skinTokens.typography.metaFont,
                                color = inkSub,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            SessionCacheRetention.entries.forEach { tier ->
                                val selected = activeRetention == tier
                                val inlayBg = if (selected) accent.copy(alpha = if (night) 0.22f else 0.14f) else inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                                val inlayEdge = if (selected) accent.copy(alpha = if (night) 0.50f else 0.40f) else inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(chipShape)
                                        .background(inlayBg)
                                        .border(0.5.dp, inlayEdge, chipShape)
                                        .clickable { onSelectSessionCacheRetention(tier.days) }
                                        .padding(vertical = 7.dp, horizontal = 4.dp)
                                ) {
                                    Text(
                                        text = localizedSessionCacheRetentionLabel(tier),
                                        fontSize = 11.5.sp,
                                        fontFamily = skinTokens.typography.metaFont,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) (if (night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent) else inkMain,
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
                            color = inkSub
                        )
                    }
                }
                if (state.demoTools) {
                    SettingsHairline(glassEdge, night)
                    SettingsActionRow(
                        title = stringResource(R.string.settings_demo_fixtures),
                        value = state.fixtureScenario.label,
                        icon = { Icon(Icons.Rounded.Build, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                        inkMain = inkMain,
                        inkSub = inkSub,
                        onClick = onFixtures
                    )
                }
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_arch_view),
                    value = stringResource(
                        if (state.developerArchitecture) R.string.settings_arch_view_sections else R.string.settings_developer
                    ),
                    valueColor = if (state.developerArchitecture) accent else inkSub,
                    icon = { Icon(Icons.Rounded.Info, null, tint = if (state.developerArchitecture) accent else inkSub, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = {
                        if (!state.developerArchitecture) onToggleDeveloperArchitecture(true)
                        onOpenArchitecture()
                    }
                )
                SettingsHairline(glassEdge, night)
                SettingsActionRow(
                    title = stringResource(R.string.settings_about_licenses),
                    value = state.appUpdate.currentVersionName.takeIf { it.isNotBlank() }?.let { "v$it" }.orEmpty(),
                    icon = { Icon(Icons.Rounded.Info, null, tint = inkSub, modifier = Modifier.size(18.dp)) },
                    inkMain = inkMain,
                    inkSub = inkSub,
                    onClick = onAbout
                )
            }
        }
        ScrollStateFastScroller(
            scrollState = scrollState,
            description = stringResource(
                R.string.common_fast_scroll_named,
                stringResource(R.string.common_settings)
            ),
            paper = !skinTokens.capabilities.floatingChrome,
            night = night,
            secondary = inkSub,
            accent = accent,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun localizedRenderTierLabel(tier: RenderPerformanceTier): String = when (tier) {
    RenderPerformanceTier.SMOOTH_FIRST -> stringResource(R.string.settings_render_tier_smooth)
    RenderPerformanceTier.BALANCED -> stringResource(R.string.settings_render_tier_balanced)
    RenderPerformanceTier.QUALITY_FIRST -> stringResource(R.string.settings_render_tier_quality)
    RenderPerformanceTier.BATTERY_SAVER -> stringResource(R.string.settings_render_tier_battery)
}

@Composable
private fun RenderPerformanceTierRow(
    selectedTier: RenderPerformanceTier,
    renderPolicy: PocketRenderPolicy,
    skinTokens: UiSkinTokens,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onSelectTier: (RenderPerformanceTier) -> Unit,
) {
    val provider = LocalUiSurfaceProvider.current
    val options = listOf(
        RenderPerformanceTier.SMOOTH_FIRST,
        RenderPerformanceTier.BALANCED,
        RenderPerformanceTier.QUALITY_FIRST,
        RenderPerformanceTier.BATTERY_SAVER,
    )
    val activeStatusText = when {
        !skinTokens.capabilities.supportsLiveBackdrop || renderPolicy.glassRenderMode == PocketGlassRenderMode.ZERO_GLASS -> stringResource(
            if (renderPolicy.prefer60Hz) R.string.settings_render_tier_active_paper_60hz
            else R.string.settings_render_tier_active_paper,
            renderPolicy.markdownMaxUpdatesPerSec,
        )
        renderPolicy.glassRenderMode == PocketGlassRenderMode.FULL_OPTICAL -> stringResource(
            R.string.settings_render_tier_active_optical,
            renderPolicy.markdownMaxUpdatesPerSec,
        )
        renderPolicy.prefer60Hz -> stringResource(
            R.string.settings_render_tier_active_frost_60hz,
            renderPolicy.markdownMaxUpdatesPerSec,
        )
        renderPolicy.highDetailStaticTexture -> stringResource(
            R.string.settings_render_tier_active_frost_detail,
            renderPolicy.markdownMaxUpdatesPerSec,
        )
        else -> stringResource(
            R.string.settings_render_tier_active_frost,
            renderPolicy.markdownMaxUpdatesPerSec,
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_render_tier_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = if (selectedTier == RenderPerformanceTier.BALANCED) {
                    stringResource(R.string.settings_render_tier_recommended)
                } else {
                    localizedRenderTierLabel(selectedTier)
                },
                fontSize = 11.5.sp,
                fontFamily = skinTokens.typography.metaFont,
                fontWeight = if (selectedTier == RenderPerformanceTier.BALANCED) FontWeight.SemiBold else FontWeight.Normal,
                color = if (selectedTier == RenderPerformanceTier.BALANCED) accent else inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            options.forEach { tier ->
                val selected = selectedTier == tier
                val label = localizedRenderTierLabel(tier)
                val isRecommended = tier == RenderPerformanceTier.BALANCED
                val optionDesc = stringResource(R.string.settings_render_tier_option_desc, label)
                val inlayBg = inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                val inlayEdge = inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                val optionMod = with(provider) {
                    Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(skinTokens.shapes.chip)
                        .then(
                            if (selected) {
                                Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                            } else {
                                Modifier
                                    .background(inlayBg)
                                    .border(0.5.dp, inlayEdge, skinTokens.shapes.chip)
                            }
                        )
                        .semantics { contentDescription = optionDesc }
                        .selectable(selected = selected, role = Role.RadioButton) {
                            onSelectTier(tier)
                        }
                        .padding(vertical = 5.5.dp, horizontal = 3.dp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = optionMod,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = label,
                            fontSize = 11.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) (if (night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent) else inkMain,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (isRecommended) {
                            Text(
                                text = stringResource(R.string.settings_render_tier_recommended),
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                fontFamily = skinTokens.typography.metaFont,
                                fontWeight = FontWeight.Medium,
                                color = if (selected) {
                                    (if (night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent).copy(alpha = 0.85f)
                                } else {
                                    accent.copy(alpha = 0.82f)
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
        Text(
            text = activeStatusText,
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontFamily = skinTokens.typography.metaFont,
            color = inkSub,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Suppress("unused")
internal fun syncLegacyGlassQualityFromSettings(context: Context, pref: GlassQualityPreference) {
    AppDisplayPrefsStore.setGlassQuality(context, pref)
}

@Composable
private fun SettingsConnectionQuickRow(
    title: String,
    statusValue: String,
    online: Boolean,
    reconnecting: Boolean,
    night: Boolean,
    skinTokens: UiSkinTokens,
    onOpenConnection: () -> Unit,
    onForceReconnect: (() -> Unit)?,
) {
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val statusColor = if (online) skinTokens.colors.live else skinTokens.colors.warn
    val chipShape = skinTokens.shapes.chip
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenConnection)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        Icon(Icons.Rounded.Settings, null, tint = accent, modifier = Modifier.size(19.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (statusValue.isNotBlank()) {
                Text(
                    text = statusValue,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (onForceReconnect != null) {
            val chipBg = accent.copy(alpha = if (reconnecting) 0.22f else if (night) 0.16f else 0.11f)
            val chipEdge = accent.copy(alpha = if (night) 0.44f else 0.32f)
            val chipLabel = stringResource(
                if (reconnecting) R.string.conn_reconnect_in_progress
                else R.string.conn_reconnect_short
            )
            Row(
                modifier = Modifier
                    .clip(chipShape)
                    .background(chipBg)
                    .border(0.7.dp, chipEdge, chipShape)
                    .clickable(enabled = !reconnecting, onClick = onForceReconnect)
                    .padding(horizontal = 9.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Icon(
                    Icons.Rounded.Refresh,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = chipLabel,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1,
                )
            }
        }
        Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = inkSub,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun SettingsSectionEyebrow(
    text: String,
    inkSub: Color,
    skinTokens: UiSkinTokens,
) {
    Text(
        text = text,
        fontSize = 11.5.sp,
        fontFamily = skinTokens.typography.metaFont,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = if (skinTokens.capabilities.showEditorialDoubleRules) 0.8.sp else 0.4.sp,
        color = inkSub,
        modifier = Modifier.padding(start = 14.dp, top = 11.dp, bottom = 2.dp),
    )
}
