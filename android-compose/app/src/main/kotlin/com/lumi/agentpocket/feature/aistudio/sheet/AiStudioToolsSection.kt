package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.MutableState

@Composable
internal fun AiStudioToolsSection(
    toolsState: MutableState<AiStudioToolsConfig>,
    editable: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    tokens: AdaptiveSheetTokens
) {
    var tools by toolsState
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val accent = skinTokens.accent
    val onAccent = skinTokens.onAccent
    val inkMain = skinTokens.inkPrimary
    val inkSub = skinTokens.inkSecondary
    val edge = skinTokens.divider

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AiStudioSectionTitle(
            title = stringResource(R.string.aistudio_tools_title),
            subtitle = stringResource(R.string.aistudio_tools_sub),
            inkMain = inkMain,
            inkSub = inkSub
        )

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
        Column(modifier = cardMod) {
            AiStudioToolSwitchRow(
                title = "Google Search Grounding",
                subtitle = stringResource(R.string.aistudio_tool_search_sub),
                checked = tools.googleSearch,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(googleSearch = it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.75.dp, color = edge)
            AiStudioToolSwitchRow(
                title = "Code Execution",
                subtitle = stringResource(R.string.aistudio_tool_code_sub),
                checked = tools.codeExecution,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(codeExecution = it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.75.dp, color = edge)
            AiStudioToolSwitchRow(
                title = "URL Context",
                subtitle = stringResource(R.string.aistudio_tool_url_sub),
                checked = tools.urlContext,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(urlContext = it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.75.dp, color = edge)
            AiStudioToolSwitchRow(
                title = "Structured Outputs",
                subtitle = stringResource(R.string.aistudio_tool_json_sub),
                checked = tools.structuredOutputs,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(structuredOutputs = it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.75.dp, color = edge)
            AiStudioToolSwitchRow(
                title = "Function Calling",
                subtitle = stringResource(R.string.aistudio_tool_fn_sub),
                checked = tools.functionCalling,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(functionCalling = it) }
            )
            HorizontalDivider(Modifier.padding(horizontal = 12.dp), thickness = 0.75.dp, color = edge)
            AiStudioToolSwitchRow(
                title = "Google Maps",
                subtitle = stringResource(R.string.aistudio_tool_maps_sub),
                checked = tools.googleMaps,
                enabled = editable,
                inkMain = inkMain,
                inkSub = inkSub,
                accent = accent,
                onAccent = onAccent,
                onCheckedChange = { tools = tools.copy(googleMaps = it) }
            )
        }
    }
}

@Composable
private fun AiStudioToolSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    onAccent: Color,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 12.dp, vertical = 8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) inkMain else inkSub
            )
            Text(
                text = subtitle,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                color = inkSub
            )
        }
        Switch(
            checked = checked,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = onAccent,
                checkedTrackColor = accent
            )
        )
    }
}
