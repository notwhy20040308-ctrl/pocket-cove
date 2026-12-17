package com.lumi.agentpocket.ext.aistudio.sheet

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ext.aistudio.R
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun AiStudioInstructionsSection(
    systemInstructionsState: MutableState<String>,
    editable: Boolean,
    tokens: UiSkinTokens,
    pillShape: Shape,
) {
    var systemInstructions by systemInstructionsState
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "System Instructions",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            val charBadgeMod = with(surfaceProvider) {
                Modifier.tintedBadgeSurface(
                    tokens = tokens,
                    tone = inkSub,
                    selected = false,
                    shape = tokens.shapes.badge,
                )
            }
            Box(modifier = charBadgeMod.padding(horizontal = 7.dp, vertical = 2.dp)) {
                Text(
                    text = stringResource(R.string.aistudio_char_count, systemInstructions.length),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkSub,
                )
            }
            if (systemInstructions.isNotEmpty() && editable) {
                Spacer(Modifier.width(6.dp))
                val clearMod = with(surfaceProvider) {
                    Modifier.controlPillSurface(
                        tokens = tokens,
                        shape = pillShape,
                        active = false,
                        tint = tokens.colors.accent,
                    )
                }
                Box(
                    modifier = clearMod
                        .clickable { systemInstructions = "" }
                        .padding(horizontal = 8.dp, vertical = 3.dp),
                ) {
                    Text(
                        text = stringResource(R.string.aistudio_common_clear),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkSub,
                    )
                }
            }
        }

        PocketTextField(
            value = systemInstructions,
            onValueChange = { systemInstructions = it },
            enabled = editable,
            placeholder = stringResource(R.string.aistudio_sys_placeholder),
            supportingText = stringResource(R.string.aistudio_sys_hint),
            minLines = 4,
            maxLines = 10,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
