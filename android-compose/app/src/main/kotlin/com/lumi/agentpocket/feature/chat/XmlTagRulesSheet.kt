package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import com.lumi.agentpocket.R
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Adaptive bottom sheet for configuring SillyTavern-style XML tag rendering rules.
 * Uses [AdaptiveThemeBottomSheet] + [AdaptiveSheetCloseButton] (ZERO GlassProbe hits in Paper Journal mode)
 * and synchronous local [mutableStateOf] TextFields inside a `.weight(1f, fill = false)` scroll container.
 */
@Composable
internal fun XmlTagRulesSheet(
    rules: List<XmlTagRule>,
    night: Boolean,
    palette: String,
    onSave: (List<XmlTagRule>) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit
) {
    val ctx = LocalContext.current
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    val paper = tokens.paper
    var draftRules by remember(rules) { mutableStateOf(rules) }
    var newPattern by remember { mutableStateOf("") }
    var newLabel by remember { mutableStateOf("") }
    var newMode by remember { mutableStateOf(TagDisplayMode.COLLAPSE) }
    var newIsRegex by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }

    val enabledCount = draftRules.count { it.enabled }

    fun addCustomRule() {
        val cleanPattern = RichTagParser.normalizePatternInput(newPattern, newIsRegex)
        if (cleanPattern.isEmpty()) {
            formError = ctx.getString(R.string.chat_xml_error_empty_pattern)
            return
        }
        if (newIsRegex && !RichTagParser.isValidRegexPattern(cleanPattern)) {
            formError = ctx.getString(R.string.chat_xml_error_invalid_regex)
            return
        }
        val cleanLabel = newLabel.trim().ifBlank { cleanPattern.replace("*", "").ifBlank { cleanPattern } }
        val customRule = XmlTagRule(
            id = "custom_${System.currentTimeMillis()}_${draftRules.size}",
            pattern = cleanPattern,
            label = cleanLabel,
            mode = newMode,
            enabled = true,
            isRegex = newIsRegex
        )
        draftRules = listOf(customRule) + draftRules
        newPattern = ""
        newLabel = ""
        newIsRegex = false
        formError = null
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Sticky Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    if (paper) {
                        Text(
                            text = "XML TAG RENDERING",
                            fontSize = 9.5.sp,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.2.sp,
                            color = tokens.accent
                        )
                    }
                    Text(
                        text = stringResource(R.string.chat_xml_sheet_title),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.inkMain
                    )
                    Text(
                        text = stringResource(R.string.chat_xml_sheet_subtitle, enabledCount, draftRules.size),
                        fontSize = 11.5.sp,
                        color = tokens.inkSub
                    )
                }
                AdaptiveSheetCloseButton(
                    night = night,
                    inkMain = tokens.inkMain,
                    onClick = onDismiss
                )
            }

            HorizontalDivider(thickness = 0.8.dp, color = tokens.edge)

            // Scrollable body with .weight(1f, fill = false)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // Add custom rule card
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .adaptiveThemeCard(
                            night = night,
                            glassShape = ContinuousRoundedRectangle(16.dp),
                            paperCorner = 8.dp,
                            tint = tokens.accent,
                            stackedShadow = false
                        )
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_xml_add_card_title),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.inkMain
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RuleTextFieldBox(
                            value = newPattern,
                            onValueChange = {
                                newPattern = it
                                formError = null
                            },
                            placeholder = stringResource(R.string.chat_xml_pattern_placeholder),
                            tokens = tokens,
                            monospace = true,
                            modifier = Modifier.weight(1f)
                        )
                        RuleTextFieldBox(
                            value = newLabel,
                            onValueChange = { newLabel = it },
                            placeholder = stringResource(R.string.chat_xml_label_placeholder),
                            tokens = tokens,
                            monospace = false,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TagDisplayMode.entries.forEach { modeOption ->
                            val selected = newMode == modeOption
                            val modeTint = modeAccentColor(modeOption, tokens.accent, night, paper)
                            RuleChip(
                                text = stringResource(modeOption.displayLabelRes()),
                                selected = selected,
                                tint = modeTint,
                                tokens = tokens,
                                night = night,
                                modifier = Modifier.weight(1f),
                                onClick = { newMode = modeOption }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RuleChip(
                            text = stringResource(if (newIsRegex) R.string.chat_xml_regex_on else R.string.chat_xml_regex_off),
                            selected = newIsRegex,
                            tint = tokens.accent,
                            tokens = tokens,
                            night = night,
                            onClick = {
                                newIsRegex = !newIsRegex
                                formError = null
                            }
                        )
                        Spacer(Modifier.weight(1f))
                        val addShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                        val addRuleLabel = stringResource(R.string.chat_xml_add_rule)
                        Row(
                            modifier = Modifier
                                .clip(addShape)
                                .background(tokens.accent)
                                .clickable { addCustomRule() }
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Add,
                                contentDescription = addRuleLabel,
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = addRuleLabel,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White
                            )
                        }
                    }

                    if (!formError.isNullOrBlank()) {
                        Text(
                            text = formError!!,
                            fontSize = 11.5.sp,
                            color = DreamColors.Danger
                        )
                    }
                }

                // Rule list
                if (draftRules.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(R.string.chat_xml_empty_rules),
                            fontSize = 12.5.sp,
                            color = tokens.inkSub
                        )
                    }
                } else {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .adaptiveThemeCard(
                                night = night,
                                glassShape = ContinuousRoundedRectangle(16.dp),
                                paperCorner = 8.dp,
                                stackedShadow = false
                            )
                    ) {
                        draftRules.forEachIndexed { idx, rule ->
                            if (idx > 0) {
                                HorizontalDivider(
                                    modifier = Modifier.padding(horizontal = 12.dp),
                                    thickness = 0.7.dp,
                                    color = tokens.edge
                                )
                            }
                            XmlTagRuleRow(
                                rule = rule,
                                tokens = tokens,
                                night = night,
                                canDelete = !RichTagParser.isDefaultRuleId(rule.id),
                                onToggleEnabled = { checked ->
                                    draftRules = draftRules.map {
                                        if (it.id == rule.id) it.copy(enabled = checked) else it
                                    }
                                },
                                onCycleMode = {
                                    draftRules = draftRules.map {
                                        if (it.id == rule.id) it.copy(mode = it.mode.next()) else it
                                    }
                                },
                                onDelete = {
                                    draftRules = draftRules.filterNot { it.id == rule.id }
                                }
                            )
                        }
                    }
                }
            }

            // Sticky Footer Actions
            HorizontalDivider(thickness = 0.8.dp, color = tokens.edge)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val resetShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                Row(
                    modifier = Modifier
                        .clip(resetShape)
                        .then(
                            if (paper) {
                                Modifier.journalIconButton(night, cornerRadius = 6.dp)
                            } else {
                                Modifier
                                    .background(tokens.pillIdleBg, resetShape)
                                    .border(0.9.dp, tokens.edge, resetShape)
                            }
                        )
                        .clickable {
                            draftRules = RichTagParser.DEFAULT_RULES
                            onResetDefaults()
                        }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    val resetDefaultsLabel = stringResource(R.string.chat_xml_reset_defaults)
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = resetDefaultsLabel,
                        tint = tokens.inkSub,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = resetDefaultsLabel,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = tokens.inkMain
                    )
                }

                val saveShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(saveShape)
                        .background(tokens.accent)
                        .clickable {
                            onSave(draftRules)
                            onDismiss()
                        }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = stringResource(R.string.chat_xml_save_and_apply),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
        }
    }
}

@Composable
private fun RuleTextFieldBox(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    tokens: AdaptiveSheetTokens,
    monospace: Boolean,
    modifier: Modifier = Modifier
) {
    val shape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(10.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(tokens.insetBg, shape)
            .border(0.9.dp, tokens.edge, shape)
            .padding(horizontal = 10.dp, vertical = 9.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                fontSize = 12.sp,
                color = tokens.inkSub.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            cursorBrush = SolidColor(tokens.accent),
            textStyle = TextStyle(
                color = tokens.inkMain,
                fontSize = 12.5.sp,
                fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
