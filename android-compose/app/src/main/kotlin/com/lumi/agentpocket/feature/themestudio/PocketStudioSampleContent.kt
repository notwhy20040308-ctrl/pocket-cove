package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

internal data class StudioSampleColors(
    val ink: Color,
    val muted: Color,
    val accent: Color,
    val onAccent: Color,
    val edge: Color,
    val inset: Color
)

@Composable
internal fun studioSampleColors(skin: AdaptiveSheetTokens, painted: Boolean): StudioSampleColors {
    val scheme = MaterialTheme.colorScheme
    return if (painted) {
        StudioSampleColors(
            LocalContentColor.current, scheme.onSurfaceVariant, scheme.primary, scheme.onPrimary,
            scheme.outline, Color.Transparent
        )
    } else {
        StudioSampleColors(
            skin.inkMain, skin.inkSub, skin.accent, studioReadable(skin.inkMain, skin.accent, 4.5),
            skin.edge, skin.insetBg
        )
    }
}

@Composable
internal fun StudioSampleInput(
    value: String,
    onChange: (String) -> Unit,
    placeholder: String,
    shape: RoundedCornerShape,
    colors: StudioSampleColors,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Default,
    onSubmit: () -> Unit = {}
) {
    OutlinedTextField(
        value = value,
        onValueChange = { onChange(it.take(512)) },
        modifier = modifier,
        placeholder = { Text(placeholder) },
        singleLine = true,
        shape = shape,
        keyboardOptions = KeyboardOptions(imeAction = imeAction),
        keyboardActions = KeyboardActions(onSearch = { onSubmit() }),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = colors.ink,
            unfocusedTextColor = colors.ink,
            focusedContainerColor = colors.inset,
            unfocusedContainerColor = colors.inset,
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.edge,
            focusedPlaceholderColor = colors.muted,
            unfocusedPlaceholderColor = colors.muted,
            cursorColor = colors.accent
        )
    )
}

@Composable
internal fun StudioSampleSearch(
    query: String,
    onQuery: (String) -> Unit,
    shape: RoundedCornerShape,
    colors: StudioSampleColors,
    onSearch: () -> Unit
) {
    StudioSampleInput(
        query, onQuery, stringResource(R.string.home_search_sessions_placeholder), shape, colors,
        modifier = Modifier.fillMaxWidth().testTag("studio-search-field"),
        imeAction = ImeAction.Search,
        onSubmit = { if (query.isNotBlank()) onSearch() }
    )
    TextButton(onClick = onSearch, enabled = query.isNotBlank(), modifier = Modifier.testTag("studio-search-submit")) {
        Text(stringResource(R.string.common_search), color = colors.ink)
    }
}

@Composable
internal fun StudioSessionSummary(
    title: String,
    colors: StudioSampleColors,
    modifier: Modifier = Modifier
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(title, color = colors.ink, fontWeight = FontWeight.SemiBold)
        Text(
            stringResource(R.string.pocket_studio_sample_excerpt),
            color = colors.muted,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
internal fun StudioSampleResults(title: String, colors: StudioSampleColors, onOpen: () -> Unit) {
    Text(stringResource(R.string.home_search_results_count, 1), color = colors.muted)
    HorizontalDivider(color = colors.edge)
    StudioSessionSummary(
        title, colors,
        Modifier.fillMaxWidth().testTag("studio-result-session").clickable(onClick = onOpen).padding(vertical = 8.dp)
    )
}

@Composable
internal fun StudioSampleSettings(dark: Boolean, colors: StudioSampleColors, onNight: (Boolean) -> Unit, onSheet: () -> Unit) {
    SettingsToggleRow(
        title = stringResource(R.string.settings_dark_mode),
        checked = dark,
        icon = { Icon(Icons.Filled.Settings, null, tint = colors.ink) },
        inkMain = colors.ink,
        onCheckedChange = onNight
    )
    HorizontalDivider(color = colors.edge)
    SettingsActionRow(
        title = stringResource(R.string.pocket_studio_sample_sheet),
        value = "",
        icon = { Icon(Icons.Filled.MoreVert, null, tint = colors.ink) },
        inkMain = colors.ink,
        inkSub = colors.muted,
        onClick = onSheet
    )
}

@Composable
internal fun StudioSampleSheet(title: String, colors: StudioSampleColors, onClose: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.pocket_studio_sample_recent),
            color = colors.ink,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleSmall
        )
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, stringResource(R.string.common_close), tint = colors.ink)
        }
    }
    HorizontalDivider(color = colors.edge)
    StudioSessionSummary(title, colors)
}

@Composable
internal fun StudioSampleStatus(slot: PocketSlot, colors: StudioSampleColors, onSelect: (PocketSlot) -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val title = when (slot) {
            PocketSlot.Empty -> R.string.home_search_empty_title
            PocketSlot.Loading -> R.string.home_loading_sessions
            else -> R.string.home_empty_offline_title
        }
        if (slot == PocketSlot.Loading) {
            CircularProgressIndicator(progress = { 0.5f }, color = colors.accent, trackColor = colors.edge)
        }
        Text(stringResource(title), color = colors.ink, style = MaterialTheme.typography.titleSmall)
        when (slot) {
            PocketSlot.Empty -> TextButton(onClick = { onSelect(PocketSlot.Search) }) {
                Text(stringResource(R.string.common_search), color = colors.ink)
            }
            PocketSlot.Error -> TextButton(onClick = { onSelect(PocketSlot.Loading) }) {
                Text(stringResource(R.string.common_retry), color = colors.ink)
            }
            else -> Unit
        }
    }
}

private fun studioReadable(ink: Color, surface: Color, ratio: Double): Color = Color(
    ContrastGuard.ensureReadableInk(
        ink.toArgb(),
        surface.toArgb(),
        ratio,
        fallbackLightArgb = Color.White.toArgb(),
        fallbackDarkArgb = Color.Black.toArgb()
    )
)
