package com.lumi.agentpocket.ext.aistudio.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ext.aistudio.R
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AiStudioEmptyConfigBody(
    loading: Boolean,
    tokens: UiSkinTokens,
    pillShape: Shape,
    primaryCtaColor: Color,
    onRefresh: () -> Unit,
    onOpenTagRules: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (tokens.capabilities.showEditorialDoubleRules) {
                    Text(
                        text = "AI STUDIO · RUN SETTINGS",
                        fontSize = 9.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        color = tokens.colors.sealAccent,
                    )
                }
                Text(
                    text = stringResource(R.string.aistudio_sheet_title),
                    fontSize = 18.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = tokens.colors.inkPrimary,
                )
            }
            PocketSheetCloseButton(
                onClick = onDismiss,
                contentDescription = stringResource(R.string.aistudio_common_close),
                tokens = tokens,
                provider = surfaceProvider,
            )
        }

        if (tokens.capabilities.showEditorialDoubleRules) {
            surfaceProvider.ChromeDivider(tokens)
        }

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = tokens)
        }
        Box(modifier = cardMod.padding(16.dp)) {
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = tokens.colors.accent,
                    )
                    Text(
                        text = stringResource(R.string.aistudio_loading_config),
                        fontSize = 13.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.aistudio_empty_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.inkPrimary,
                    )
                    Text(
                        text = stringResource(R.string.aistudio_empty_desc),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = tokens.colors.inkSecondary,
                    )
                }
            }
        }

        if (onOpenTagRules != null) {
            AiStudioTagRulesShortcutCard(
                tokens = tokens,
                onClick = onOpenTagRules,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PocketButton(
                text = stringResource(R.string.aistudio_common_close),
                onClick = onDismiss,
                tone = PocketButtonTone.SECONDARY,
                shape = pillShape,
                modifier = Modifier.weight(0.4f),
            )
            PocketButton(
                text = stringResource(if (loading) R.string.aistudio_reloading else R.string.aistudio_reload),
                onClick = onRefresh,
                tone = PocketButtonTone.PRIMARY,
                enabled = !loading,
                shape = pillShape,
                accentColor = primaryCtaColor,
                modifier = Modifier.weight(0.6f),
            )
        }
    }
}
