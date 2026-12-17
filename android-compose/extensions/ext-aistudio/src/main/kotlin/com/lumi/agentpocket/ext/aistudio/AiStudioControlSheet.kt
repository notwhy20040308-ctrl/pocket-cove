package com.lumi.agentpocket.ext.aistudio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioEmptyConfigBody
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioInstructionsSection
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioModelSection
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioSamplingSection
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioTagRulesShortcutCard
import com.lumi.agentpocket.ext.aistudio.sheet.AiStudioToolsSection
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * AI Studio System Instructions & Run Settings bottom sheet built purely on `:core:ui-contract`
 * and `:core:ui-components` so it adapts cleanly across all registered skins.
 */
@Composable
internal fun AiStudioControlSheet(
    config: AiStudioConfigState?,
    loading: Boolean,
    saving: Boolean,
    onRefresh: () -> Unit,
    onSave: (before: AiStudioConfigState, after: AiStudioConfigState) -> Unit,
    onOpenTagRules: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val reduceMotion = LocalUiRenderPolicy.current.reduceMotion
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val primaryCtaColor = if (skinTokens.capabilities.showEditorialDoubleRules) {
        skinTokens.colors.sealAccent
    } else {
        accent
    }
    val pillShape = skinTokens.shapes.chip

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = skinTokens.shapes.sheetTopCorner,
            contentColor = inkMain,
            animateEntrance = !reduceMotion,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = skinTokens,
        provider = provider,
    ) {
        if (config == null) {
            AiStudioEmptyConfigBody(
                loading = loading,
                tokens = skinTokens,
                pillShape = pillShape,
                primaryCtaColor = primaryCtaColor,
                onRefresh = onRefresh,
                onOpenTagRules = onOpenTagRules,
                onDismiss = onDismiss,
            )
            return@PocketBottomSheetHost
        }

        val systemInstructionsState = remember(config.sessionId) { mutableStateOf(config.systemInstructions) }
        var systemInstructions by systemInstructionsState
        val modelIdState = remember(config.sessionId) { mutableStateOf(config.modelId) }
        var modelId by modelIdState
        val thinkingLevelState = remember(config.sessionId) { mutableStateOf(config.thinkingLevel) }
        var thinkingLevel by thinkingLevelState
        val temperatureState = remember(config.sessionId) { mutableStateOf(config.temperature) }
        var temperature by temperatureState
        val topPState = remember(config.sessionId) { mutableStateOf(config.topP) }
        var topP by topPState
        val maxOutputTextState = remember(config.sessionId) { mutableStateOf(config.maxOutputLength?.toString().orEmpty()) }
        var maxOutputText by maxOutputTextState
        val toolsState = remember(config.sessionId) { mutableStateOf(config.tools) }
        var tools by toolsState
        var lastSyncedSnapshot by remember(config.sessionId) { mutableStateOf(config) }

        LaunchedEffect(config) {
            if (config != lastSyncedSnapshot) {
                systemInstructions = config.systemInstructions
                modelId = config.modelId
                thinkingLevel = config.thinkingLevel
                temperature = config.temperature
                topP = config.topP
                maxOutputText = config.maxOutputLength?.toString().orEmpty()
                tools = config.tools
                lastSyncedSnapshot = config
            }
        }

        val editable = config.writable && !saving
        val parsedMaxOutput = maxOutputText.trim().takeIf { it.isNotEmpty() }?.toIntOrNull()?.takeIf { it > 0 }
        val draftConfig = config.copy(
            systemInstructions = systemInstructions,
            modelId = modelId,
            thinkingLevel = thinkingLevel,
            temperature = temperature,
            topP = topP,
            maxOutputLength = parsedMaxOutput ?: config.maxOutputLength,
            tools = tools,
        )
        val hasChanges = hasStudioConfigChanges(config, draftConfig)

        val modelChoices = remember(config.availableModels, config.modelId, modelId) {
            val merged = LinkedHashSet<String>()
            if (config.modelId.isNotBlank()) merged.add(config.modelId)
            if (modelId.isNotBlank()) merged.add(modelId)
            config.availableModels.forEach { if (it.isNotBlank()) merged.add(it) }
            merged.toList()
        }
        val thinkingChoices = remember(config.thinkingLevels) {
            config.thinkingLevels.ifEmpty { AI_STUDIO_DEFAULT_THINKING_LEVELS }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (skinTokens.capabilities.showEditorialDoubleRules) {
                        Text(
                            text = "AI STUDIO · RUN SETTINGS",
                            fontSize = 9.5.sp,
                            fontFamily = skinTokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp,
                            color = skinTokens.colors.sealAccent,
                        )
                    }
                    Text(
                        text = stringResource(R.string.aistudio_sheet_title),
                        fontSize = 18.sp,
                        fontFamily = skinTokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.5.dp)
                                .clip(CircleShape)
                                .background(if (config.writable) skinTokens.colors.live else skinTokens.colors.warn),
                        )
                        val statusPrefix = stringResource(
                            if (config.writable) R.string.aistudio_online_writable else R.string.aistudio_offline_readonly,
                        )
                        Text(
                            text = buildString {
                                append(statusPrefix)
                                if (modelId.isNotBlank()) {
                                    append(" · ")
                                    append(modelId)
                                }
                            },
                            fontSize = 11.sp,
                            color = if (config.writable) inkSub else skinTokens.colors.warn,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                val refreshShape = skinTokens.shapes.control
                val refreshCd = stringResource(R.string.aistudio_refresh_cd)
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = with(provider) {
                        Modifier
                            .size(30.dp)
                            .controlPillSurface(
                                tokens = skinTokens,
                                shape = refreshShape,
                                active = loading,
                                tint = skinTokens.colors.accent,
                            )
                            .semantics { contentDescription = refreshCd }
                            .clickable(enabled = !loading && !saving, onClick = onRefresh)
                    },
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.8.dp,
                            color = accent,
                        )
                    } else {
                        Icon(
                            Icons.Rounded.Refresh,
                            contentDescription = stringResource(R.string.aistudio_common_refresh),
                            tint = inkMain,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.aistudio_common_close),
                    tokens = skinTokens,
                    provider = provider,
                )
            }

            if (skinTokens.capabilities.showEditorialDoubleRules) {
                provider.ChromeDivider(skinTokens)
            }

            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (!config.writable) {
                    Box(
                        modifier = with(provider) {
                            Modifier
                                .fillMaxWidth()
                                .tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = skinTokens.colors.warn,
                                    selected = false,
                                    shape = skinTokens.shapes.card,
                                )
                                .padding(horizontal = 12.dp, vertical = 9.dp)
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.aistudio_offline_banner),
                            fontSize = 11.5.sp,
                            lineHeight = 16.5.sp,
                            color = skinTokens.colors.warn,
                        )
                    }
                }

                AiStudioInstructionsSection(
                    systemInstructionsState = systemInstructionsState,
                    editable = editable,
                    tokens = skinTokens,
                    pillShape = pillShape,
                )

                AiStudioModelSection(
                    modelIdState = modelIdState,
                    thinkingLevelState = thinkingLevelState,
                    modelChoices = modelChoices,
                    thinkingChoices = thinkingChoices,
                    editable = editable,
                    tokens = skinTokens,
                )

                AiStudioSamplingSection(
                    temperatureState = temperatureState,
                    topPState = topPState,
                    maxOutputTextState = maxOutputTextState,
                    parsedMaxOutput = parsedMaxOutput,
                    editable = editable,
                    tokens = skinTokens,
                )

                AiStudioToolsSection(
                    toolsState = toolsState,
                    editable = editable,
                    tokens = skinTokens,
                )

                if (onOpenTagRules != null) {
                    AiStudioTagRulesShortcutCard(
                        tokens = skinTokens,
                        onClick = onOpenTagRules,
                    )
                }

                Spacer(Modifier.height(2.dp))
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PocketButton(
                    text = stringResource(if (loading) R.string.aistudio_refreshing else R.string.aistudio_common_refresh),
                    onClick = onRefresh,
                    tone = PocketButtonTone.SECONDARY,
                    enabled = !loading && !saving,
                    compact = true,
                    shape = pillShape,
                    modifier = Modifier.weight(0.24f),
                )
                PocketButton(
                    text = stringResource(R.string.aistudio_common_cancel),
                    onClick = onDismiss,
                    tone = PocketButtonTone.SECONDARY,
                    enabled = !saving,
                    compact = true,
                    shape = pillShape,
                    modifier = Modifier.weight(0.24f),
                )
                PocketButton(
                    text = stringResource(
                        when {
                            saving -> R.string.aistudio_saving
                            hasChanges -> R.string.aistudio_save_settings
                            else -> R.string.aistudio_up_to_date
                        },
                    ),
                    onClick = { onSave(config, draftConfig) },
                    tone = PocketButtonTone.PRIMARY,
                    enabled = config.writable && !saving && !loading && hasChanges,
                    shape = pillShape,
                    accentColor = primaryCtaColor,
                    leadingIcon = if (saving) {
                        { tint ->
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                                color = tint,
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier.weight(0.52f),
                )
            }
        }
    }
}
