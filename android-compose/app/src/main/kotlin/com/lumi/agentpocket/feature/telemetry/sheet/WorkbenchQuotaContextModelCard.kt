package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun QuickModelThinkingSheetHeader(
    agent: String,
    ms: SessionCapabilities.ModelSettingsState?,
    loading: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(R.string.chat_model_sheet_title),
                fontSize = 18.sp,
                fontFamily = theme.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = theme.colors.inkPrimary,
                maxLines = 1
            )
            val subtitle = remember(agent, ms?.writable) {
                SessionCapabilities.formatModelSheetSubtitle(agent, ms)
            }
            Text(
                text = subtitle,
                fontSize = 11.5.sp,
                color = theme.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        AdaptiveSheetRefreshButton(
            refreshing = loading,
            theme = theme,
            onClick = onRefresh
        )
        Spacer(Modifier.width(6.dp))
        AdaptiveSheetCloseButton(night = night, inkMain = theme.colors.inkPrimary, onClick = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ModelThinkingSelectorCardContent(
    state: ChatProjection,
    ms: SessionCapabilities.ModelSettingsState?,
    draftModelId: String,
    draftThinking: String,
    night: Boolean,
    palette: String,
    onSelectModel: (String, String) -> Unit,
    onSelectThinking: (String) -> Unit,
    onApply: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val glassEdge = hubContainerBorderColor(night, theme)
    val chipShape = theme.shapes.chip
    val warnInk = theme.colors.warn
    val dangerInk = theme.colors.danger
    val liveInk = theme.colors.live
    val onAccentInk = theme.colors.onAccent
    val agent = state.activeSession?.agent.orEmpty()

    HubGroupCard(night = night, theme = theme) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    stringResource(R.string.chat_model_switch_title),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    modifier = Modifier.weight(1f)
                )
                if (ms != null) {
                    val statusTag = stringResource(
                        when {
                            ms.writable -> R.string.chat_model_status_writable
                            ms.availability == "read_only" -> R.string.chat_model_status_readonly
                            ms.availability == "unavailable" -> R.string.chat_model_status_unavailable
                            else -> R.string.chat_model_status_unsupported
                        }
                    )
                    val statusCol = if (ms.writable) liveInk else inkSub
                    val statusBadgeShape = theme.shapes.badge
                    Surface(
                        shape = statusBadgeShape,
                        color = statusCol.copy(alpha = if (night) 0.18f else 0.11f)
                    ) {
                        Text(
                            text = statusTag,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusCol,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            if (state.modelSettingsConflict != null) {
                Box(
                    modifier = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .cardSurfaceWithNote(
                                tokens = skinTokens,
                                elevated = false,
                                accentEdge = warnInk,
                                shape = skinTokens.shapes.card,
                                note = true,
                            )
                    }
                ) {
                    Text(
                        text = state.modelSettingsConflict,
                        fontSize = 11.sp,
                        color = warnInk,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                    )
                }
            }

            if (ms == null) {
                if (SessionCapabilities.isRelayRouteBlocked(state.modelSettingsError)) {
                    Box(
                        modifier = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .cardSurfaceWithNote(
                                    tokens = skinTokens,
                                    elevated = false,
                                    accentEdge = warnInk,
                                    shape = skinTokens.shapes.card,
                                    note = true,
                                )
                        }
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.chat_model_relay_blocked_title),
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = warnInk
                            )
                            Text(
                                text = stringResource(R.string.chat_model_relay_blocked_body),
                                fontSize = 11.5.sp,
                                color = inkSub,
                                lineHeight = 17.sp
                            )
                        }
                    }
                } else {
                    Text(
                        text = state.modelSettingsError ?: stringResource(R.string.common_loading),
                        fontSize = 12.sp,
                        color = if (state.modelSettingsError != null) dangerInk else inkSub
                    )
                }
            } else if (ms.options.isEmpty()) {
                val extUnavailableHintRes = PocketExtensionRegistry
                    .resolveChatPlatform(agent = agent, sessionId = state.activeSession?.id)
                    ?.unavailableModelHintRes
                    ?.takeIf { it != 0 }
                val hint = stringResource(
                    when {
                        ms.availability == "unavailable" && extUnavailableHintRes != null -> extUnavailableHintRes
                        ms.availability == "unsupported" && agent == "codex" -> R.string.chat_model_empty_codex_unsupported
                        ms.availability == "read_only" -> R.string.chat_model_empty_readonly
                        else -> R.string.chat_model_empty_default
                    }
                )
                Text(text = hint, fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
            } else if (ms.controls.thinking == "profile" && ms.options.all { it.thinking.isEmpty() }) {
                // Grouped Profile Selector (e.g. Antigravity: Gemini 4 Neon + High/XHigh/Medium/Low)
                val families = remember(ms.options) { SessionCapabilities.groupProfileOptions(ms.options) }
                val activeFamily = families.firstOrNull { g -> g.variants.any { it.optionId == draftModelId } }
                    ?: families.firstOrNull()

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    families.forEach { family ->
                        val selected = family.familyLabel == activeFamily?.familyLabel
                        val pickVariant = family.variants.firstOrNull { it.effortKey == "high" }
                            ?: family.variants.firstOrNull()
                        Box(
                            modifier = Modifier
                                .clip(chipShape)
                                .background(if (selected) accent else theme.colors.insetBg)
                                .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                .clickable(enabled = ms.writable && pickVariant != null) {
                                    pickVariant?.let { onSelectModel(it.optionId, "") }
                                }
                                .padding(horizontal = 11.dp, vertical = 5.5.dp)
                        ) {
                            Text(
                                text = family.familyLabel,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) onAccentInk else inkMain
                            )
                        }
                    }
                }

                val variants = activeFamily?.variants?.filter { it.effortLabel.isNotBlank() }.orEmpty()
                if (variants.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.chat_model_thinking_tier), fontSize = 11.sp, color = inkSub)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(variants, key = { it.optionId }) { v ->
                                val selected = v.optionId == draftModelId
                                Box(
                                    modifier = Modifier
                                        .clip(chipShape)
                                        .background(if (selected) accent else theme.colors.insetBg)
                                        .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                        .clickable(enabled = ms.writable) { onSelectModel(v.optionId, "") }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = v.effortLabel,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) onAccentInk else inkMain
                                    )
                                }
                            }
                        }
                    }
                }

                if (!ms.writable) {
                    Text(
                        text = stringResource(R.string.chat_model_readonly_hint),
                        fontSize = 11.sp,
                        color = inkSub,
                        lineHeight = 16.sp
                    )
                }
            } else {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    ms.options.forEach { opt ->
                        val selected = opt.id == draftModelId
                        Box(
                            modifier = Modifier
                                .semantics { contentDescription = "model_opt:${opt.id}" }
                                .clip(chipShape)
                                .background(if (selected) accent else theme.colors.insetBg)
                                .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                .clickable(enabled = ms.writable) {
                                    onSelectModel(opt.id, SessionCapabilities.resolveThinkingForModel(opt, draftThinking))
                                }
                                .padding(horizontal = 11.dp, vertical = 5.5.dp)
                        ) {
                            Text(
                                text = opt.label,
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) onAccentInk else inkMain
                            )
                        }
                    }
                }

                val activeOpt = ms.options.firstOrNull { it.id == draftModelId } ?: ms.options.firstOrNull()
                val thinkOptions = activeOpt?.thinking.orEmpty()
                if (thinkOptions.isNotEmpty()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(stringResource(R.string.chat_model_thinking_label), fontSize = 11.sp, color = inkSub)
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(thinkOptions, key = { it.value }) { tOpt ->
                                val selected = tOpt.value == draftThinking
                                Box(
                                    modifier = Modifier
                                        .semantics { contentDescription = "thinking_opt:${tOpt.value}" }
                                        .clip(chipShape)
                                        .background(if (selected) accent else theme.colors.insetBg)
                                        .border(0.85.dp, if (selected) Color.Transparent else glassEdge, chipShape)
                                        .clickable(enabled = ms.writable) { onSelectThinking(tOpt.value) }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = tOpt.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) onAccentInk else inkMain
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (ms != null && ms.writable && ms.options.isNotEmpty()) {
                val changed = draftModelId != ms.currentModelId || draftThinking != ms.currentThinking
                val scopeHint = stringResource(
                    remember(agent, ms.scope) {
                        PlatformRendererRegistry.resolve(agent).modelScopeHintRes(ms.scope)
                    }
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 2.dp)
                ) {
                    Text(
                        text = scopeHint,
                        fontSize = 11.5.sp,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    val saveModelDesc = stringResource(R.string.chat_model_save_desc)
                    Surface(
                        shape = chipShape,
                        color = if (changed || state.modelSettingsConflict != null) accent else accent.copy(alpha = 0.55f),
                        modifier = Modifier
                            .semantics { contentDescription = saveModelDesc }
                            .clip(chipShape)
                            .clickable(enabled = !state.modelSettingsSaving, onClick = onApply)
                    ) {
                        Text(
                            text = stringResource(if (state.modelSettingsSaving) R.string.chat_model_saving else R.string.chat_model_apply),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = onAccentInk,
                            modifier = Modifier.padding(horizontal = 18.dp, vertical = 7.5.dp)
                        )
                    }
                }
            }
        }
    }
}
