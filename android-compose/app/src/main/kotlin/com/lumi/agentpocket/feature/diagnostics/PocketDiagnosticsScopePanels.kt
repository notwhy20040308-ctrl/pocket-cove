package com.lumi.agentpocket

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun localizedExportScopeHint(scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> stringResource(R.string.diag_scope_hint_recent, scope.count)
    DiagnosticExportScope.All -> stringResource(R.string.diag_scope_hint_all)
}

@Composable
internal fun localizedExportPrimaryActionLabel(scope: DiagnosticExportScope, busy: Boolean): String = when {
    busy -> stringResource(R.string.diag_export_btn_busy)
    scope is DiagnosticExportScope.Recent -> stringResource(R.string.diag_export_btn_recent, scope.count)
    else -> stringResource(R.string.diag_export_btn_all)
}

internal fun localizedExportSavedNotice(context: Context, scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> context.getString(R.string.diag_export_saved_recent, scope.count)
    DiagnosticExportScope.All -> context.getString(R.string.diag_export_saved_all)
}

internal fun localizedExportSharedNotice(context: Context, scope: DiagnosticExportScope): String = when (scope) {
    is DiagnosticExportScope.Recent -> context.getString(R.string.diag_export_shared_recent, scope.count)
    DiagnosticExportScope.All -> context.getString(R.string.diag_export_shared_all)
}

internal fun formatLogSizeKb(bytes: Long): String = when {
    bytes <= 0L -> "0 KB"
    bytes < 1024L -> "< 1 KB"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}

@Composable
internal fun DiagnosticsExportActionButtons(
    activeScope: DiagnosticExportScope,
    busy: Boolean,
    accent: Color,
    inkMain: Color,
    primaryButtonShape: Shape,
    secondaryButtonShape: Shape,
    secondaryBorderColor: Color,
    onSaveClick: () -> Unit,
    onShareClick: () -> Unit,
    onCopyClick: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    Button(
        onClick = onSaveClick,
        enabled = !busy,
        modifier = Modifier.fillMaxWidth().height(44.dp),
        shape = primaryButtonShape,
        colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = skinTokens.colors.onAccent),
    ) {
        Text(
            text = localizedExportPrimaryActionLabel(activeScope, busy),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }

    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = onShareClick,
            enabled = !busy,
            modifier = Modifier.weight(1f).height(42.dp),
            shape = secondaryButtonShape,
            border = BorderStroke(1.dp, secondaryBorderColor),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = inkMain),
            contentPadding = PaddingValues(horizontal = 10.dp),
        ) {
            Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(5.dp))
            Text(stringResource(R.string.diag_btn_share), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }

        OutlinedButton(
            onClick = onCopyClick,
            enabled = !busy,
            modifier = Modifier.weight(1f).height(42.dp),
            shape = secondaryButtonShape,
            border = BorderStroke(1.dp, secondaryBorderColor),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = inkMain),
            contentPadding = PaddingValues(horizontal = 10.dp),
        ) {
            Text(stringResource(R.string.diag_btn_copy_summary), fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        }
    }
}

/**
 * Unified skin-agnostic diagnostic export scope selector (ISS-214 / P-2OD).
 * Elevated controls delegate directly to [UiSurfaceProvider.chipSurface]; recessed tracks and
 * numeric stepper wells use [UiSkinTokens.insetBg] + [UiSkinTokens.divider].
 */
@Composable
internal fun DiagnosticExportScopePanel(
    state: DiagnosticExportUiState,
    skinTokens: UiSkinTokens,
    enabled: Boolean,
    onStateChange: (DiagnosticExportUiState) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val trackShape = skinTokens.shapes.chip

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(trackShape)
                .background(skinTokens.colors.insetBg, trackShape)
                .border(0.75.dp, skinTokens.colors.divider, trackShape)
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DiagnosticModeSegments(
                state = state,
                skinTokens = skinTokens,
                enabled = enabled,
                focusManager = focusManager,
                onStateChange = onStateChange,
            )
        }

        if (state.mode == DiagnosticExportMode.RECENT) {
            DiagnosticRecentScopeRow(
                state = state,
                skinTokens = skinTokens,
                enabled = enabled,
                focusManager = focusManager,
                onStateChange = onStateChange,
            )
        }

        Text(
            text = localizedExportScopeHint(state.activeScope),
            color = skinTokens.colors.inkSecondary,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
        )
    }
}

@Composable
internal fun RowScope.DiagnosticModeSegments(
    state: DiagnosticExportUiState,
    skinTokens: UiSkinTokens,
    enabled: Boolean,
    focusManager: FocusManager,
    onStateChange: (DiagnosticExportUiState) -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val selectedInk = if (skinTokens.night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent

    listOf(
        DiagnosticExportMode.RECENT to stringResource(R.string.diag_scope_recent),
        DiagnosticExportMode.ALL to stringResource(R.string.diag_scope_all),
    ).forEach { (mode, label) ->
        val selected = state.mode == mode
        val segMod = with(surfaceProvider) {
            Modifier
                .weight(1f)
                .height(32.dp)
                .clip(skinTokens.shapes.chip)
                .then(
                    if (selected) {
                        Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                    } else {
                        Modifier
                    }
                )
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = segMod
                .selectable(
                    selected = selected,
                    enabled = enabled,
                    role = Role.Tab,
                    onClick = { focusManager.clearFocus(); onStateChange(state.selectMode(mode)) },
                )
                .padding(horizontal = 8.dp),
        ) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                color = if (selected) selectedInk else skinTokens.colors.inkSecondary,
                maxLines = 1,
            )
        }
    }
}

/**
 * Shared `- / numeric input / +` stepper interior used by both Liquid Glass and Paper Journal
 * recent-incident export scope panels. Pure layout/text/semantics with zero glass calls.
 */
@Composable
internal fun DiagnosticRecentCountStepperControls(
    state: DiagnosticExportUiState,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    enabled: Boolean,
    focusManager: FocusManager,
    onStateChange: (DiagnosticExportUiState) -> Unit,
) {
    val decCd = stringResource(R.string.diag_scope_dec_cd)
    val inputCd = stringResource(R.string.diag_scope_input_cd)
    val incCd = stringResource(R.string.diag_scope_inc_cd)

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 32.dp, height = 32.dp)
            .semantics { contentDescription = decCd }
            .clickable(enabled = enabled && state.canDecrementRecent) {
                focusManager.clearFocus()
                onStateChange(state.stepRecentCount(-1))
            },
    ) {
        Text(
            text = "−",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled && state.canDecrementRecent) inkMain else inkSub.copy(alpha = 0.4f),
        )
    }

    Box(contentAlignment = Alignment.Center, modifier = Modifier.width(38.dp).fillMaxHeight()) {
        BasicTextField(
            value = state.recentCountInput,
            onValueChange = { onStateChange(state.updateRecentCountInput(it)) },
            enabled = enabled,
            singleLine = true,
            textStyle = TextStyle(
                color = inkMain,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                fontFeatureSettings = "tnum",
            ),
            cursorBrush = SolidColor(accent),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(
                onDone = {
                    onStateChange(state.commitRecentCountInput())
                    focusManager.clearFocus()
                }
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = inputCd }
                .onFocusChanged { focusState ->
                    if (!focusState.isFocused && state.recentCountInput != state.effectiveRecentCount.toString()) {
                        onStateChange(state.commitRecentCountInput())
                    }
                },
        )
    }

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = 32.dp, height = 32.dp)
            .semantics { contentDescription = incCd }
            .clickable(enabled = enabled && state.canIncrementRecent) {
                focusManager.clearFocus()
                onStateChange(state.stepRecentCount(1))
            },
    ) {
        Text(
            text = "+",
            fontSize = 15.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled && state.canIncrementRecent) inkMain else inkSub.copy(alpha = 0.4f),
        )
    }
}

@Composable
internal fun DiagnosticRecentScopeRow(
    state: DiagnosticExportUiState,
    skinTokens: UiSkinTokens,
    enabled: Boolean,
    focusManager: FocusManager,
    onStateChange: (DiagnosticExportUiState) -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = skinTokens.colors.accent
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val selectedInk = if (skinTokens.night && skinTokens.capabilities.floatingChrome) skinTokens.colors.onAccent else accent

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DiagnosticExportDefaults.QUICK_PRESETS.forEach { preset ->
            val selected = state.effectiveRecentCount == preset
            val chipMod = with(surfaceProvider) {
                Modifier
                    .defaultMinSize(minWidth = 36.dp, minHeight = 32.dp)
                    .clip(skinTokens.shapes.chip)
                    .chipSurface(tokens = skinTokens, tint = accent, selected = selected)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = chipMod
                    .selectable(
                        selected = selected,
                        enabled = enabled,
                        role = Role.RadioButton,
                        onClick = { focusManager.clearFocus(); onStateChange(state.selectRecentPreset(preset)) },
                    )
                    .padding(horizontal = 10.dp),
            ) {
                Text(
                    text = stringResource(R.string.diag_scope_preset_fmt, preset),
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = if (selected) selectedInk else inkMain,
                    style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                )
            }
        }

        Spacer(Modifier.weight(1f))

        val stepperShape = skinTokens.shapes.input
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .height(32.dp)
                .clip(stepperShape)
                .background(skinTokens.colors.insetBg, stepperShape)
                .border(0.75.dp, skinTokens.colors.divider, stepperShape),
        ) {
            DiagnosticRecentCountStepperControls(state, inkMain, inkSub, accent, enabled, focusManager, onStateChange)
        }
    }
}
