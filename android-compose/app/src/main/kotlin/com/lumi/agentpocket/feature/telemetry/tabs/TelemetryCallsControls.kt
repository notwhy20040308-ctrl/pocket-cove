package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun List<CallDay>.filterTelemetryCalls(query: String): List<CallDay> {
    val text = query.trim()
    if (text.isEmpty()) return this
    val number = text.removePrefix("#").toIntOrNull()
    return mapNotNull { day ->
        val matches = day.steps.filter { step ->
            if (number != null) {
                step.stepIndex == number
            } else {
                sequenceOf(
                    step.modelId, step.modelLabel, step.responseModel, step.status,
                    SessionTelemetryModels.stepStatusBadgeLabel(step.status),
                    if (step.status.equals("done", ignoreCase = true)) "完成 成功" else null
                ).any { it?.contains(text, ignoreCase = true) == true }
            }
        }
        day.copy(steps = matches).takeIf { matches.isNotEmpty() }
    }
}

internal fun shouldShowCallStatisticsJump(firstVisibleItemIndex: Int): Boolean = firstVisibleItemIndex > 0

@Composable
internal fun TelemetryCallsSearch(
    query: String,
    onQueryChange: (String) -> Unit,
    night: Boolean,
    theme: UiSkinTokens
) {
    val shape = theme.shapes.input
    BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        textStyle = TextStyle(color = theme.colors.inkPrimary, fontSize = 12.sp),
        cursorBrush = SolidColor(theme.colors.inkPrimary),
        modifier = Modifier.fillMaxWidth(),
        decorationBox = { field ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 38.dp)
                    .clip(shape).background(theme.colors.insetBg)
                    .border(0.75.dp, hubContainerBorderColor(night, theme), shape)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(15.dp), tint = theme.colors.inkSecondary)
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) Text(stringResource(R.string.telemetry_calls_search_hint), color = theme.colors.inkSecondary, fontSize = 12.sp)
                    field()
                }
                if (query.isNotEmpty()) {
                    Box(Modifier.size(30.dp).clickable(role = Role.Button) { onQueryChange("") },
                        contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Close, stringResource(R.string.telemetry_calls_clear_search_cd), Modifier.size(15.dp), tint = theme.colors.inkPrimary)
                    }
                }
            }
        }
    )
}

@Composable
internal fun ScrollJumpToTopCapsule(
    visible: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn() + slideInVertically { it / 2 },
        exit = fadeOut() + slideOutVertically { it / 2 }
    ) {
        val skinTokens = LocalUiSkinTokens.current
        val surfaceProvider = LocalUiSurfaceProvider.current
        val shape = skinTokens.shapes.chip
        val material = with(surfaceProvider) {
            Modifier.floatingOverlaySurface(
                tokens = skinTokens,
                tint = theme.colors.accent,
                shape = shape,
            )
        }
        Row(
            modifier = material.clip(shape).clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 11.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.size(17.dp), tint = theme.colors.inkPrimary)
            Text(stringResource(R.string.telemetry_calls_jump_top), color = theme.colors.inkPrimary, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
