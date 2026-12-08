@file:JvmName("PocketSettingsSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Create
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.lumi.agentpocket.material.engine.V3MaterialTheme
import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry

@Composable
internal fun SettingsAppearanceQuickSwitch(
    state: SettingsProjection,
    onSelectSkin: (String) -> Unit,
    onNight: () -> Unit,
    onSelectPalette: (String) -> Unit
) {
    val night = state.nightMode
    val provider = LocalPocketSurfaceProvider.current
    val tokens = rememberAdaptiveSheetTokens(night, state.themePalette)
    val skinTokens = tokens.skinTokens

    val skinMeta = remember(state.activeSkinId) {
        UiSkinRegistry.resolve(state.activeSkinId)?.meta
    }
    val supportsDay = skinMeta?.supportsDayMode ?: true
    val supportsNight = skinMeta?.supportsNightMode ?: true
    val supportsBothModes = supportsDay && supportsNight
    val effectiveNight = when {
        supportsBothModes -> night
        supportsNight -> true
        else -> false
    }

    val mintFallbackLabel = stringResource(R.string.settings_palette_mint)
    val skyFallbackLabel = stringResource(R.string.settings_palette_sky)
    val creamFallbackLabel = stringResource(R.string.settings_palette_cream)
    val modePalettes = remember(skinMeta, effectiveNight, provider, mintFallbackLabel, skyFallbackLabel, creamFallbackLabel) {
        if (skinMeta != null) {
            skinMeta.palettesFor(effectiveNight)
        } else {
            listOf(
                UiPaletteOption("mint", mintFallbackLabel, provider.resolveTokens(night = effectiveNight, palette = "mint").accent),
                UiPaletteOption("sky", skyFallbackLabel, provider.resolveTokens(night = effectiveNight, palette = "sky").accent),
                UiPaletteOption("cream", creamFallbackLabel, provider.resolveTokens(night = effectiveNight, palette = "cream").accent),
            )
        }
    }
    val showPalettes = skinMeta?.supportsPaletteSwitching(effectiveNight) ?: (modePalettes.size > 1)

    val trackBg = tokens.inkMain.copy(alpha = if (night) 0.08f else 0.05f)
    val trackBorder = tokens.inkMain.copy(alpha = if (night) 0.14f else 0.09f)

    Column(
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ThemeSkinGallery(state.availableSkins, state.activeSkinId, night, state.themePalette, !skinTokens.floatingChrome, onSelectSkin)

        val v3Catalog = LocalV3DynamicCatalog.current
        val dynamicV3Themes = remember(v3Catalog) {
            v3Catalog.themeCatalog.themes.filterNot {
                it.id == V3MaterialTheme.BUILTIN_DEFAULT.id && v3Catalog.revision == "builtin"
            }
        }
        if (dynamicV3Themes.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (v3Theme in dynamicV3Themes) {
                    val v3SkinId = V3CatalogRuntime.skinIdFor(v3Theme.id)
                    val selected = state.activeSkinId == v3SkinId
                    val preview = v3Theme.tokensFor(effectiveNight)
                    Column(
                        modifier = Modifier
                            .widthIn(min = 104.dp)
                            .clip(skinTokens.inputShape)
                            .background(preview.surfaceBg)
                            .border(
                                width = if (selected) 1.5.dp else 0.75.dp,
                                color = if (selected) preview.accent else preview.divider,
                                shape = skinTokens.inputShape,
                            )
                            .selectable(selected = selected, role = Role.RadioButton) { onSelectSkin(v3SkinId) }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Box(
                                Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(preview.accent)
                            )
                            Text(
                                text = v3Theme.displayName,
                                color = preview.inkPrimary,
                                fontSize = 12.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = if (v3Theme.hasCustomShaders) "GLES 3.0 · 热更" else "v3 · 热更",
                            color = preview.inkSecondary,
                            fontSize = 10.sp,
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        if (supportsBothModes) {
            val lightLabel = stringResource(R.string.chat_menu_quick_light)
            val darkLabel = stringResource(R.string.chat_menu_quick_dark)
            val switchLightDesc = stringResource(R.string.chat_topbar_switch_light)
            val switchDarkDesc = stringResource(R.string.chat_topbar_switch_dark)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(skinTokens.chipShape)
                    .background(trackBg)
                    .border(0.6.dp, trackBorder, skinTokens.chipShape)
                    .padding(2.5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val modes = listOf(
                    Triple(false, lightLabel, switchLightDesc),
                    Triple(true, darkLabel, switchDarkDesc),
                )
                for ((isNightOption, label, desc) in modes) {
                    val selected = night == isNightOption
                    val itemMod = with(provider) {
                        Modifier
                            .weight(1f)
                            .clip(skinTokens.chipShape)
                            .then(
                                if (selected) {
                                    Modifier.chipSurface(tokens = skinTokens, tint = tokens.accent, selected = true)
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = desc }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                if (!selected) onNight()
                            }
                            .padding(horizontal = 10.dp, vertical = 6.dp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = itemMod,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) {
                                if (night && skinTokens.floatingChrome) skinTokens.onAccent else tokens.accent
                            } else {
                                tokens.inkMain.copy(alpha = 0.78f)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        if (showPalettes) {
            val scrollable = modePalettes.size > 4
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for (option in modePalettes) {
                    val selected = state.themePalette == option.id
                    val chipMod = with(provider) {
                        Modifier
                            .then(if (scrollable) Modifier else Modifier.weight(1f))
                            .clip(skinTokens.chipShape)
                            .chipSurface(tokens = skinTokens, tint = option.swatchColor, selected = selected)
                            .semantics { contentDescription = option.label }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                onSelectPalette(option.id)
                            }
                            .padding(horizontal = 8.dp, vertical = 7.dp)
                    }
                    Row(
                        modifier = chipMod,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .background(option.swatchColor, CircleShape)
                                .border(
                                    width = if (selected) 1.dp else 0.6.dp,
                                    color = tokens.inkMain.copy(alpha = if (selected) 0.45f else 0.18f),
                                    shape = CircleShape,
                                )
                        )
                        Text(
                            text = option.label,
                            fontSize = 11.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) {
                                if (night && skinTokens.floatingChrome) skinTokens.onAccent else tokens.inkMain
                            } else {
                                tokens.inkMain.copy(alpha = 0.80f)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun localizedDiagnosticsBadge(logSummary: AppLogManager.LogSummary?): String = when {
    logSummary == null -> stringResource(R.string.settings_diagnostics_default)
    logSummary.anrCount > 0 && logSummary.crashCount > 0 ->
        stringResource(R.string.settings_diagnostics_anr_and_crash, logSummary.anrCount, logSummary.crashCount)
    logSummary.anrCount > 0 -> stringResource(R.string.settings_diagnostics_anr, logSummary.anrCount)
    logSummary.crashCount > 0 -> stringResource(R.string.settings_diagnostics_crash, logSummary.crashCount)
    else -> stringResource(R.string.settings_diagnostics_default)
}

@Composable
internal fun localizedConnectionStatus(
    state: SettingsProjection,
    @Suppress("UNUSED_PARAMETER") fallback: String
): String {
    val online = state.connMeta.online && !state.connMeta.stale
    val transport = when (state.connMeta.via) {
        "relay" -> stringResource(R.string.settings_conn_transport_relay)
        "direct_mtls" -> stringResource(R.string.settings_conn_transport_direct)
        "lan" -> stringResource(R.string.settings_conn_transport_lan)
        else -> stringResource(R.string.settings_conn_transport_gateway)
    }
    val status = when {
        online -> stringResource(R.string.status_online)
        state.connMeta.stale -> stringResource(R.string.settings_conn_status_offline_cache)
        else -> stringResource(R.string.settings_conn_status_disconnected)
    }
    return stringResource(R.string.settings_conn_status_pair, transport, status)
}

@Composable
internal fun localizedVersionStatus(
    state: SettingsProjection,
    @Suppress("UNUSED_PARAMETER") fallback: String
): String {
    val online = state.connMeta.online && !state.connMeta.stale
    val available = state.appUpdate.availableRelease
    return when {
        state.appUpdate.checking -> stringResource(R.string.settings_ver_checking)
        available != null && !online -> stringResource(R.string.settings_ver_cached_new, available.versionName)
        available != null -> stringResource(R.string.settings_ver_available, available.versionName)
        state.appUpdate.errorMessage.isNotBlank() -> stringResource(R.string.settings_ver_check_failed)
        state.appUpdate.currentVersionName.isBlank() -> stringResource(R.string.settings_ver_reading)
        state.uiConfig.revision > 0L ->
            stringResource(R.string.settings_ver_hot_config, state.appUpdate.currentVersionName, state.uiConfig.revision)
        else -> "v${state.appUpdate.currentVersionName}"
    }
}

@Composable
internal fun localizedStreamPaceLabel(preset: StreamingRenderPacer.PacePreset): String = when (preset) {
    StreamingRenderPacer.PacePreset.GENTLE -> stringResource(R.string.settings_pace_gentle_label)
    StreamingRenderPacer.PacePreset.BALANCED -> stringResource(R.string.settings_pace_balanced_label)
    StreamingRenderPacer.PacePreset.FAST -> stringResource(R.string.settings_pace_fast_label)
    StreamingRenderPacer.PacePreset.RAW -> stringResource(R.string.settings_pace_raw_label)
}

@Composable
internal fun localizedStreamPaceSummary(preset: StreamingRenderPacer.PacePreset): String = when (preset) {
    StreamingRenderPacer.PacePreset.GENTLE -> stringResource(R.string.settings_pace_gentle_summary)
    StreamingRenderPacer.PacePreset.BALANCED -> stringResource(R.string.settings_pace_balanced_summary)
    StreamingRenderPacer.PacePreset.FAST -> stringResource(R.string.settings_pace_fast_summary)
    StreamingRenderPacer.PacePreset.RAW -> stringResource(R.string.settings_pace_raw_summary)
}

@Composable
internal fun localizedMainlineMode(release: UiReleaseUiState): String = when (release.selectionMode) {
    UiSelectionMode.FOLLOW_STABLE -> stringResource(R.string.settings_ui_follow_mainline)
    UiSelectionMode.PINNED_SNAPSHOT -> stringResource(R.string.settings_ui_mode_pinned)
    UiSelectionMode.BUILTIN_DEFAULT -> stringResource(R.string.settings_ui_mode_builtin)
}

@Composable
internal fun localizedMainlineNotice(state: SettingsProjection): String {
    if (state.devChannelNotice.isBlank()) return ""
    val online = state.connMeta.online && !state.connMeta.stale
    return when {
        online -> stringResource(R.string.settings_ui_notice_waiting_sync)
        state.uiConfig.isBuiltin -> stringResource(R.string.settings_ui_notice_sync_online)
        else -> stringResource(R.string.settings_ui_notice_using_cached)
    }
}

@Composable
internal fun localizedAppLanguageLabel(language: AppLanguage): String = when (language) {
    AppLanguage.SYSTEM -> stringResource(R.string.lang_system)
    AppLanguage.ZH -> stringResource(R.string.lang_zh)
    AppLanguage.EN -> stringResource(R.string.lang_en)
}

@Composable
internal fun localizedSessionCacheRetentionLabel(retention: SessionCacheRetention): String = when (retention) {
    SessionCacheRetention.DAYS_7 -> stringResource(R.string.settings_session_cache_retention_7d)
    SessionCacheRetention.DAYS_14 -> stringResource(R.string.settings_session_cache_retention_14d)
    SessionCacheRetention.DAYS_30 -> stringResource(R.string.settings_session_cache_retention_30d)
    SessionCacheRetention.UNLIMITED -> stringResource(R.string.settings_session_cache_retention_unlimited)
}
