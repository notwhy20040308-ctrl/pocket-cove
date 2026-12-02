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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import androidx.compose.runtime.MutableState

@Composable
internal fun AiStudioInstructionsSection(
    systemInstructionsState: MutableState<String>,
    editable: Boolean,
    night: Boolean,
    tokens: AdaptiveSheetTokens,
    pillShape: Shape,
    fieldShape: Shape,
    fieldColors: TextFieldColors
) {
    var systemInstructions by systemInstructionsState
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val edge = tokens.edge

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = "System Instructions",
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                color = inkMain,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                    .background(if (paper) JournalPaper.note(night) else tokens.insetBg)
                    .border(0.75.dp, edge, if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = stringResource(R.string.aistudio_char_count, systemInstructions.length),
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkSub
                )
            }
            if (systemInstructions.isNotEmpty() && editable) {
                Spacer(Modifier.width(6.dp))
                Box(
                    modifier = Modifier
                        .clip(pillShape)
                        .background(tokens.pillIdleBg)
                        .border(0.75.dp, edge, pillShape)
                        .clickable { systemInstructions = "" }
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(
                        text = stringResource(R.string.common_clear),
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkSub
                    )
                }
            }
        }

        OutlinedTextField(
            value = systemInstructions,
            onValueChange = { systemInstructions = it },
            enabled = editable,
            placeholder = {
                Text(
                    text = stringResource(R.string.aistudio_sys_placeholder),
                    fontSize = 12.5.sp,
                    color = inkSub.copy(alpha = 0.72f)
                )
            },
            minLines = 4,
            maxLines = 10,
            shape = fieldShape,
            colors = fieldColors,
            modifier = Modifier.fillMaxWidth()
        )

        Text(
            text = stringResource(R.string.aistudio_sys_hint),
            fontSize = 10.5.sp,
            lineHeight = 14.5.sp,
            color = inkSub
        )
    }
}
