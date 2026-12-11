package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AiStudioModelSection(
    modelIdState: MutableState<String>,
    thinkingLevelState: MutableState<String>,
    modelChoices: List<String>,
    thinkingChoices: List<String>,
    editable: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    tokens: UiSkinTokens
) {
    var modelId by modelIdState
    var thinkingLevel by thinkingLevelState
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val edge = skinTokens.colors.divider

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        AiStudioSectionTitle(
            title = stringResource(R.string.aistudio_model_title),
            subtitle = stringResource(R.string.aistudio_model_sub),
            inkMain = inkMain,
            inkSub = inkSub
        )

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
        Column(
            modifier = cardMod.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "Model",
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = inkSub
                )
                if (modelChoices.isEmpty()) {
                    Text(
                        text = stringResource(R.string.aistudio_model_empty),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                        items(modelChoices, key = { it }) { item ->
                            val selected = item.equals(modelId, ignoreCase = true)
                            AiStudioChoiceChip(
                                label = item,
                                selected = selected,
                                enabled = editable,
                                skinTokens = skinTokens,
                                onClick = { modelId = item }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = edge)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Thinking Level",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                        modifier = Modifier.weight(1f)
                    )
                    if (thinkingLevel.isNotBlank()) {
                        Text(
                            text = thinkingLevel,
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = accent
                        )
                    }
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(thinkingChoices, key = { it }) { level ->
                        val selected = level.equals(thinkingLevel, ignoreCase = true)
                        AiStudioChoiceChip(
                            label = level,
                            selected = selected,
                            enabled = editable,
                            skinTokens = skinTokens,
                            onClick = { thinkingLevel = level }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun AiStudioChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    skinTokens: UiSkinTokens,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val selectedInk = if (skinTokens.night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else skinTokens.colors.accent
    val chipMod = with(surfaceProvider) {
        Modifier
            .clip(skinTokens.shapes.chip)
            .chipSurface(
                tokens = skinTokens,
                tint = skinTokens.colors.accent,
                selected = selected,
            )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = chipMod
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 6.5.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = when {
                !enabled && !selected -> skinTokens.colors.inkSecondary.copy(alpha = 0.5f)
                selected -> selectedInk
                else -> skinTokens.colors.inkPrimary
            },
            maxLines = 1
        )
    }
}
