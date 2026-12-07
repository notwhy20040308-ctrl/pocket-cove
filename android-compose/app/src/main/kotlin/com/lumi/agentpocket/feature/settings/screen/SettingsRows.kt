@file:JvmName("PocketSettingsSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppFontFamilyPreference
import com.lumi.agentpocket.core.theme.AppFontScalePreset
import com.lumi.agentpocket.core.theme.AppLanguage

@Composable
internal fun SettingsCardGroup(
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    @Suppress("UNUSED_PARAMETER") glassEdge: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val cardMod = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                note = false,
                accentEdge = null,
                stackedShadow = true
            )
    }
    Column(
        modifier = cardMod,
        content = content
    )
}

@Composable
internal fun GlassLanguageRow(
    selectedLanguage: AppLanguage,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    onSelectLanguage: (AppLanguage) -> Unit,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val trackBg = inkMain.copy(alpha = if (night) 0.08f else 0.05f)
    val trackBorder = inkMain.copy(alpha = if (night) 0.14f else 0.09f)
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
            color = inkMain,
        )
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
            AppLanguage.entries.forEach { lang ->
                val selected = selectedLanguage == lang
                val label = localizedAppLanguageLabel(lang)
                val optionDesc = stringResource(R.string.settings_lang_option_desc, label)
                val itemMod = with(provider) {
                    Modifier
                        .weight(1f)
                        .clip(skinTokens.chipShape)
                        .then(
                            if (selected) {
                                Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                            } else {
                                Modifier
                            }
                        )
                        .semantics { contentDescription = optionDesc }
                        .selectable(selected = selected, role = Role.RadioButton) {
                            onSelectLanguage(lang)
                        }
                        .padding(horizontal = 8.dp, vertical = 5.5.dp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = itemMod,
                ) {
                    Text(
                        text = label,
                        fontSize = 12.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) (if (night && skinTokens.floatingChrome) skinTokens.onAccent else accent) else inkMain.copy(alpha = 0.78f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GlassEdgeHandleSideRow(
    left: Boolean,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onSelectSide: (Boolean) -> Unit,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val trackBg = inkMain.copy(alpha = if (night) 0.08f else 0.05f)
    val trackBorder = inkMain.copy(alpha = if (night) 0.14f else 0.09f)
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
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Row(
                modifier = Modifier
                    .clip(skinTokens.chipShape)
                    .background(trackBg)
                    .border(0.6.dp, trackBorder, skinTokens.chipShape)
                    .padding(2.5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                for ((isLeft, label) in listOf(true to leftLabel, false to rightLabel)) {
                    val selected = left == isLeft
                    val sideDesc = stringResource(R.string.settings_edge_handle_side_desc, label)
                    val sideMod = with(provider) {
                        Modifier
                            .widthIn(min = 52.dp)
                            .clip(skinTokens.chipShape)
                            .then(
                                if (selected) {
                                    Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                                } else {
                                    Modifier
                                }
                            )
                            .semantics { contentDescription = sideDesc }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                onSelectSide(isLeft)
                            }
                            .padding(horizontal = 12.dp, vertical = 5.5.dp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = sideMod,
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) (if (night && skinTokens.floatingChrome) skinTokens.onAccent else accent) else inkMain.copy(alpha = 0.78f),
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
            color = inkSub,
        )
    }
}

@Composable
internal fun SettingsHairline(glassEdge: Color, night: Boolean) {
    val skinTokens = LocalPocketSkinTokens.current
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 14.dp),
        thickness = if (skinTokens.floatingChrome) 0.7.dp else 0.8.dp,
        color = if (skinTokens.floatingChrome) glassEdge.copy(alpha = if (night) 0.16f else 0.72f) else skinTokens.divider
    )
}

@Composable
internal fun SettingsActionRow(
    title: String,
    value: String,
    icon: @Composable () -> Unit,
    inkMain: Color,
    inkSub: Color,
    valueColor: Color = inkSub,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = if (subtitle.isNullOrBlank()) 13.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        icon()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = inkMain)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 12.sp, lineHeight = 16.sp, color = inkSub)
            }
        }
        if (value.isNotBlank()) {
            Text(
                text = value,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 140.dp),
            )
        }
        Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = inkSub, modifier = Modifier.size(18.dp))
    }
}

@Composable
internal fun SettingsToggleRow(
    title: String,
    checked: Boolean,
    icon: @Composable () -> Unit,
    inkMain: Color,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    subtitle: String? = null,
    inkSub: Color = inkMain.copy(alpha = 0.65f)
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp)
    ) {
        icon()
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = inkMain)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = inkSub)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange, enabled = enabled)
    }
}

@Composable
internal fun FullscreenImmersiveIcon(
    tint: Color,
    active: Boolean,
    size: Dp = 18.dp
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.55.dp.toPx()
        val st = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val corners = Path().apply {
            if (!active) {
                moveTo(w * 0.16f, h * 0.36f); lineTo(w * 0.16f, h * 0.16f); lineTo(w * 0.36f, h * 0.16f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.84f, h * 0.16f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.16f, h * 0.84f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.64f, h * 0.84f); lineTo(w * 0.84f, h * 0.84f); lineTo(w * 0.84f, h * 0.64f)
            } else {
                moveTo(w * 0.36f, h * 0.16f); lineTo(w * 0.36f, h * 0.36f); lineTo(w * 0.16f, h * 0.36f)
                moveTo(w * 0.64f, h * 0.16f); lineTo(w * 0.64f, h * 0.36f); lineTo(w * 0.84f, h * 0.36f)
                moveTo(w * 0.16f, h * 0.64f); lineTo(w * 0.36f, h * 0.64f); lineTo(w * 0.36f, h * 0.84f)
                moveTo(w * 0.84f, h * 0.64f); lineTo(w * 0.64f, h * 0.64f); lineTo(w * 0.64f, h * 0.84f)
            }
        }
        drawPath(corners, tint, style = st)
    }
}

@Composable
internal fun localizedFontFamilyLabel(family: AppFontFamilyPreference): String = when (family) {
    AppFontFamilyPreference.SYSTEM -> stringResource(R.string.settings_font_family_system)
}

@Composable
internal fun GlassFontScaleRow(
    selectedPreset: AppFontScalePreset,
    fontFamily: AppFontFamilyPreference,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onSelectPreset: (AppFontScalePreset) -> Unit,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val activeLabel = if (selectedPreset == AppFontScalePreset.DEFAULT) {
        stringResource(R.string.settings_font_scale_default_badge, selectedPreset.label)
    } else {
        selectedPreset.label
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
                text = stringResource(R.string.settings_font_scale_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = activeLabel,
                fontSize = 11.5.sp,
                fontFamily = skinTokens.metaFont,
                color = inkSub,
                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
            )
        }
        AppFontScalePreset.entries.chunked(3).forEach { rowPresets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                rowPresets.forEach { preset ->
                    val selected = selectedPreset == preset
                    val optionDesc = stringResource(R.string.settings_font_scale_option_desc, preset.label)
                    val inlayBg = inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                    val inlayEdge = inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                    val optionMod = with(provider) {
                        Modifier
                            .weight(1f)
                            .clip(skinTokens.chipShape)
                            .then(
                                if (selected) {
                                    Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                                } else {
                                    Modifier
                                        .background(inlayBg)
                                        .border(0.5.dp, inlayEdge, skinTokens.chipShape)
                                }
                            )
                            .semantics { contentDescription = optionDesc }
                            .selectable(selected = selected, role = Role.RadioButton) {
                                onSelectPreset(preset)
                            }
                            .padding(vertical = 6.5.dp, horizontal = 4.dp)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = optionMod,
                    ) {
                        Text(
                            text = preset.label,
                            fontSize = 11.5.sp,
                            fontFamily = skinTokens.metaFont,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) (if (night && skinTokens.floatingChrome) skinTokens.onAccent else accent) else inkMain,
                            style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Text(
            text = stringResource(R.string.settings_font_family_readonly_fmt, localizedFontFamilyLabel(fontFamily)),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = inkSub,
        )
    }
}

@Composable
internal fun localizedGlassQualityLabel(pref: GlassQualityPreference): String = when (pref) {
    GlassQualityPreference.AUTO -> stringResource(R.string.settings_glass_quality_auto)
    GlassQualityPreference.SMOOTH -> stringResource(R.string.settings_glass_quality_smooth)
    GlassQualityPreference.FULL -> stringResource(R.string.settings_glass_quality_full)
}

@Composable
internal fun localizedGlassRenderModeLabel(mode: PocketGlassRenderMode): String = when (mode) {
    PocketGlassRenderMode.FULL_OPTICAL -> stringResource(R.string.settings_glass_quality_mode_optical)
    PocketGlassRenderMode.LIGHTWEIGHT_FROST -> stringResource(R.string.settings_glass_quality_mode_frost)
    PocketGlassRenderMode.ZERO_GLASS -> stringResource(R.string.settings_glass_quality_mode_zero)
}

@Composable
internal fun GlassRenderQualityRow(
    selectedQuality: GlassQualityPreference,
    activeRenderMode: PocketGlassRenderMode,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onSelectQuality: (GlassQualityPreference) -> Unit,
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
    val options = listOf(
        GlassQualityPreference.AUTO,
        GlassQualityPreference.SMOOTH,
        GlassQualityPreference.FULL,
    )
    val activeBadge = when {
        !skinTokens.supportsLiveBackdrop || activeRenderMode == PocketGlassRenderMode.ZERO_GLASS ->
            stringResource(R.string.settings_glass_quality_mode_zero)
        selectedQuality == GlassQualityPreference.AUTO ->
            stringResource(R.string.settings_glass_quality_auto_badge, localizedGlassRenderModeLabel(activeRenderMode))
        else -> localizedGlassRenderModeLabel(activeRenderMode)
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
                text = stringResource(R.string.settings_glass_quality_title),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = activeBadge,
                fontSize = 11.5.sp,
                fontFamily = skinTokens.metaFont,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            options.forEach { pref ->
                val selected = selectedQuality == pref
                val label = localizedGlassQualityLabel(pref)
                val optionDesc = stringResource(R.string.settings_glass_quality_option_desc, label)
                val inlayBg = inkMain.copy(alpha = if (night) 0.06f else 0.05f)
                val inlayEdge = inkMain.copy(alpha = if (night) 0.12f else 0.08f)
                val optionMod = with(provider) {
                    Modifier
                        .weight(1f)
                        .clip(skinTokens.chipShape)
                        .then(
                            if (selected) {
                                Modifier.chipSurface(tokens = skinTokens, tint = accent, selected = true)
                            } else {
                                Modifier
                                    .background(inlayBg)
                                    .border(0.5.dp, inlayEdge, skinTokens.chipShape)
                            }
                        )
                        .semantics { contentDescription = optionDesc }
                        .selectable(selected = selected, role = Role.RadioButton) {
                            onSelectQuality(pref)
                        }
                        .padding(vertical = 6.5.dp, horizontal = 4.dp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = optionMod,
                ) {
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) (if (night && skinTokens.floatingChrome) skinTokens.onAccent else accent) else inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        Text(
            text = stringResource(
                if (!skinTokens.supportsLiveBackdrop) R.string.settings_glass_quality_paper_note
                else R.string.settings_glass_quality_subtitle
            ),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            color = inkSub,
        )
    }
}

@Composable
internal fun FpsMonitorIcon(
    tint: Color,
    active: Boolean,
    size: Dp = 18.dp
) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.55.dp.toPx()
        val stroke = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val inset = sw * 1.1f
        drawArc(
            color = tint,
            startAngle = 150f,
            sweepAngle = 240f,
            useCenter = false,
            topLeft = Offset(inset, inset),
            size = Size(w - inset * 2f, h - inset * 2f),
            style = stroke
        )
        val center = Offset(w * 0.5f, h * 0.56f)
        val needleTip = if (active) {
            Offset(w * 0.74f, h * 0.34f)
        } else {
            Offset(w * 0.32f, h * 0.38f)
        }
        drawLine(color = tint, start = center, end = needleTip, strokeWidth = sw, cap = StrokeCap.Round)
        drawCircle(color = tint, radius = sw * 0.85f, center = center)
    }
}

@Composable
internal fun GlassUiVersionSection(
    release: UiReleaseUiState,
    mainlineMode: String,
    mainlineNotice: String,
    night: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onRestorePrevious: (() -> Unit)?,
    onRestoreBuiltin: (() -> Unit)?,
    onFollowStable: (() -> Unit)?
) {
    val skinTokens = LocalPocketSkinTokens.current
    val provider = LocalPocketSurfaceProvider.current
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
                color = inkMain,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = shortBadge,
                fontSize = 12.sp,
                fontFamily = skinTokens.metaFont,
                fontWeight = FontWeight.Medium,
                color = if (hasWarning || release.selectionMode != UiSelectionMode.FOLLOW_STABLE) skinTokens.warn else inkSub
            )
            Icon(
                Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = inkSub,
                modifier = Modifier.size(17.dp)
            )
        }
        if (expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (mainlineNotice.isNotBlank()) {
                    Text(text = mainlineNotice, fontSize = 11.sp, color = skinTokens.warn)
                }
                Text(
                    text = if (active.isBuiltin) release.activeTitle else "${release.activeTitle} · r${active.revision}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub
                )
                if (release.lastConflictMessage.isNotBlank()) {
                    Text(text = release.lastConflictMessage, fontSize = 11.sp, color = skinTokens.warn)
                }
                val showRestorePrev = release.canRestorePrevious && onRestorePrevious != null
                val showRestoreBuiltin = release.canRestoreBuiltin && onRestoreBuiltin != null
                val showFollow = release.canFollowStable && onFollowStable != null
                if (showRestorePrev || showRestoreBuiltin || showFollow) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        if (showRestorePrev) {
                            val btnMod = with(provider) {
                                Modifier
                                    .weight(1f)
                                    .clip(skinTokens.chipShape)
                                    .chipSurface(tokens = skinTokens, tint = Color.Unspecified, selected = false)
                                    .clickable { onRestorePrevious() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            }
                            Box(contentAlignment = Alignment.Center, modifier = btnMod) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_previous),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (showRestoreBuiltin) {
                            val btnMod = with(provider) {
                                Modifier
                                    .weight(1f)
                                    .clip(skinTokens.chipShape)
                                    .chipSurface(tokens = skinTokens, tint = Color.Unspecified, selected = false)
                                    .clickable { onRestoreBuiltin() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            }
                            Box(contentAlignment = Alignment.Center, modifier = btnMod) {
                                Text(
                                    text = stringResource(R.string.settings_ui_restore_builtin),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (showFollow) {
                            val btnMod = with(provider) {
                                Modifier
                                    .weight(1f)
                                    .clip(skinTokens.chipShape)
                                    .chipSurface(tokens = skinTokens, tint = accent, selected = true)
                                    .clickable { onFollowStable() }
                                    .padding(vertical = 7.dp, horizontal = 6.dp)
                            }
                            Box(contentAlignment = Alignment.Center, modifier = btnMod) {
                                Text(
                                    text = stringResource(R.string.settings_ui_follow_mainline),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (night && skinTokens.floatingChrome) skinTokens.onAccent else accent,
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
