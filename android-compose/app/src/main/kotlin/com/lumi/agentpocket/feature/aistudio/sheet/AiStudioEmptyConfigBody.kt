package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AiStudioEmptyConfigBody(
    loading: Boolean,
    night: Boolean,
    tokens: UiSkinTokens,
    pillShape: Shape,
    primaryCtaColor: Color,
    onRefresh: () -> Unit,
    onOpenTagRules: () -> Unit,
    onDismiss: () -> Unit
) {
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                if (skinTokens.capabilities.showEditorialDoubleRules) {
                    Text(
                        text = "AI STUDIO · RUN SETTINGS",
                        fontSize = 9.5.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp,
                        color = skinTokens.colors.sealAccent
                    )
                }
                Text(
                    text = stringResource(R.string.aistudio_sheet_title),
                    fontSize = 18.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = skinTokens.colors.inkPrimary
                )
            }
            AdaptiveSheetCloseButton(night = night, inkMain = skinTokens.colors.inkPrimary, onClick = onDismiss)
        }

        if (skinTokens.capabilities.showEditorialDoubleRules) {
            surfaceProvider.ChromeDivider(skinTokens)
        }

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
        Box(
            modifier = cardMod.padding(16.dp)
        ) {
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = tokens.colors.accent
                    )
                    Text(
                        text = stringResource(R.string.aistudio_loading_config),
                        fontSize = 13.sp,
                        color = tokens.colors.inkSecondary
                    )
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = stringResource(R.string.aistudio_empty_title),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.inkPrimary
                    )
                    Text(
                        text = stringResource(R.string.aistudio_empty_desc),
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = tokens.colors.inkSecondary
                    )
                }
            }
        }

        AiStudioTagRulesShortcutCard(
            night = night,
            inkMain = tokens.colors.inkPrimary,
            inkSub = tokens.colors.inkSecondary,
            accent = tokens.colors.accent,
            onClick = onOpenTagRules
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            OutlinedButton(
                onClick = onDismiss,
                shape = pillShape,
                modifier = Modifier.weight(0.4f)
            ) {
                Text(stringResource(R.string.common_close), color = tokens.colors.inkPrimary)
            }
            Button(
                onClick = onRefresh,
                enabled = !loading,
                shape = pillShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = primaryCtaColor,
                    contentColor = skinTokens.colors.onAccent
                ),
                modifier = Modifier.weight(0.6f)
            ) {
                Text(stringResource(if (loading) R.string.aistudio_reloading else R.string.aistudio_reload), fontWeight = FontWeight.Bold)
            }
        }
    }
}
