package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun XmlTagRuleRow(
    rule: XmlTagRule,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    canDelete: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onCycleMode: () -> Unit,
    onDelete: () -> Unit
) {
    val skinTokens = tokens.skinTokens
    val modeTint = modeAccentColor(rule.mode, skinTokens)
    val contentAlpha = if (rule.enabled) 1f else 0.52f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = if (rule.isRegex) "/${rule.pattern}/" else "<${rule.pattern}>",
                    fontSize = 13.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.inkMain.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (rule.isRegex) {
                    Text(
                        text = stringResource(R.string.chat_xml_regex_badge),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.accent.copy(alpha = contentAlpha)
                    )
                }
            }
            val displayRuleLabel = RichTagParser.defaultLabelResFor(rule.id)?.let { stringResource(it) } ?: rule.label
            Text(
                text = displayRuleLabel,
                fontSize = 11.5.sp,
                color = tokens.inkSub.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        RuleChip(
            text = stringResource(rule.mode.displayLabelRes()),
            selected = rule.enabled,
            tint = modeTint,
            tokens = tokens,
            night = night,
            onClick = onCycleMode
        )

        if (canDelete) {
            val deleteRuleDesc = stringResource(R.string.chat_xml_delete_rule_desc, rule.pattern)
            val deleteTint = skinTokens.danger.copy(alpha = if (skinTokens.floatingChrome) 0.85f else 1f)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(skinTokens.controlShape)
                    .clickable(onClick = onDelete)
                    .semantics { contentDescription = deleteRuleDesc },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Delete,
                    contentDescription = null,
                    tint = deleteTint,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Switch(
            checked = rule.enabled,
            onCheckedChange = onToggleEnabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Color.White,
                checkedTrackColor = tokens.accent
            )
        )
    }
}

@Composable
internal fun RuleChip(
    text: String,
    selected: Boolean,
    tint: Color,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val mod = with(surfaceProvider) {
        modifier
            .chipSurface(
                tokens = skinTokens,
                tint = tint,
                selected = selected,
            )
    }
        .clickable(onClick = onClick)
        .padding(horizontal = 9.dp, vertical = 6.dp)

    Box(modifier = mod, contentAlignment = Alignment.Center) {
        Text(
            text = text,
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) (if (night) skinTokens.inkPrimary else tint) else skinTokens.inkSecondary,
            maxLines = 1
        )
    }
}

internal fun modeAccentColor(mode: TagDisplayMode, tokens: PocketSkinTokens): Color =
    when (mode) {
        TagDisplayMode.COLLAPSE -> tokens.accent
        TagDisplayMode.CALLOUT -> tokens.warn
        TagDisplayMode.HIDE -> tokens.inkSecondary
    }

internal fun modeAccentColor(mode: TagDisplayMode, defaultAccent: Color, night: Boolean, paper: Boolean): Color =
    when (mode) {
        TagDisplayMode.COLLAPSE -> defaultAccent
        TagDisplayMode.CALLOUT -> PocketSkinRegistry.resolveLegacySkinTokens(
            editorialSurface = paper,
            night = night,
        ).warn
        TagDisplayMode.HIDE -> if (night) Color(0xFF94A3B8) else Color(0xFF64748B)
    }
