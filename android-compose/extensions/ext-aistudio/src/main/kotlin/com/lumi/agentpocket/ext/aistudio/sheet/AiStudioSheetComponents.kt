package com.lumi.agentpocket.ext.aistudio.sheet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ext.aistudio.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AiStudioSectionTitle(
    title: String,
    subtitle: String,
    inkMain: Color,
    inkSub: Color,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            color = inkMain,
        )
        Text(
            text = subtitle,
            fontSize = 10.5.sp,
            lineHeight = 14.5.sp,
            color = inkSub,
        )
    }
}

@Composable
internal fun AiStudioTagRulesShortcutCard(
    tokens: UiSkinTokens,
    onClick: () -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val openXmlRulesDesc = stringResource(R.string.aistudio_xml_rules_cd)
    val cardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(tokens = tokens)
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = cardMod
            .semantics { contentDescription = openXmlRulesDesc }
            .clickable(onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Settings,
            contentDescription = null,
            tint = tokens.colors.accent,
            modifier = Modifier.size(18.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.aistudio_xml_rules_title),
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkPrimary,
            )
            Text(
                text = stringResource(R.string.aistudio_xml_rules_sub),
                fontSize = 10.5.sp,
                color = tokens.colors.inkSecondary,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = tokens.colors.inkSecondary,
            modifier = Modifier.size(18.dp),
        )
    }
}
