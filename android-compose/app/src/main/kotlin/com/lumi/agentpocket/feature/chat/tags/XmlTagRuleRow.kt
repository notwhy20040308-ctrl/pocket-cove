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
import androidx.compose.material3.Text
import com.lumi.agentpocket.ui.components.controls.PocketSwitch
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
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun XmlTagRuleRow(
    rule: XmlTagRule,
    tokens: UiSkinTokens,
    night: Boolean,
    canDelete: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onCycleMode: () -> Unit,
    onDelete: () -> Unit
) {
    val skinTokens = tokens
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
                    color = tokens.colors.inkPrimary.copy(alpha = contentAlpha),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (rule.isRegex) {
                    Text(
                        text = stringResource(R.string.chat_xml_regex_badge),
                        fontSize = 9.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.accent.copy(alpha = contentAlpha)
                    )
                }
            }
            val displayRuleLabel = RichTagParser.defaultLabelResFor(rule.id)?.let { stringResource(it) } ?: rule.label
            Text(
                text = displayRuleLabel,
                fontSize = 11.5.sp,
                color = tokens.colors.inkSecondary.copy(alpha = contentAlpha),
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
            val deleteTint = skinTokens.colors.danger.copy(alpha = if (skinTokens.capabilities.floatingChrome) 0.85f else 1f)
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(skinTokens.shapes.control)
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

        PocketSwitch(
            checked = rule.enabled,
            onCheckedChange = onToggleEnabled,
            accentColor = tokens.colors.accent,
        )
    }
}

@Composable
internal fun RuleChip(
    text: String,
    selected: Boolean,
    tint: Color,
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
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
            color = if (selected) (if (night) skinTokens.colors.inkPrimary else tint) else skinTokens.colors.inkSecondary,
            maxLines = 1
        )
    }
}

internal fun modeAccentColor(mode: TagDisplayMode, tokens: UiSkinTokens): Color =
    when (mode) {
        TagDisplayMode.COLLAPSE -> tokens.colors.accent
        TagDisplayMode.CALLOUT -> tokens.colors.warn
        TagDisplayMode.HIDE -> tokens.colors.inkSecondary
    }

internal fun modeAccentColor(mode: TagDisplayMode, defaultAccent: Color, night: Boolean, paper: Boolean): Color =
    when (mode) {
        TagDisplayMode.COLLAPSE -> defaultAccent
        TagDisplayMode.CALLOUT -> BuiltInSkinsBootstrap.resolveSkinTokens(
            editorialSurface = paper,
            night = night,
        ).colors.warn
        TagDisplayMode.HIDE -> if (night) Color(0xFF94A3B8) else Color(0xFF64748B)
    }
