@file:JvmName("AiStudioControlSheetKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Dual-theme dialog for editing a turn's text in-place before invoking [AiStudioTurnAction.EDIT].
 */
@Composable
fun AiStudioEditTurnDialog(
    turnIndex: Int,
    initialText: String,
    role: String = "user",
    submitting: Boolean = false,
    night: Boolean,
    palette: String,
    onConfirm: (editedText: String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = if (paper) JournalPaper.margin(night) else tokens.accent
    val fieldShape: Shape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    val fieldColors = aiStudioFieldColors(paper = paper, night = night, inkMain = inkMain, inkSub = inkSub, accent = accent)

    var editedText by remember(turnIndex, initialText) { mutableStateOf(initialText) }
    val roleLabel = stringResource(if (role.equals("user", ignoreCase = true)) R.string.aistudio_edit_role_user else R.string.aistudio_edit_role_model)
    val canSubmit = !submitting && editedText.isNotBlank() && editedText != initialText

    LocalizedAlertDialog(
        onDismissRequest = { if (!submitting) onDismiss() },
        containerColor = if (paper) JournalPaper.page(night) else DreamColors.glassSheet(night, palette),
        titleContentColor = inkMain,
        textContentColor = inkMain,
        shape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(24.dp),
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(R.string.aistudio_edit_title, turnIndex + 1),
                    fontSize = 16.5.sp,
                    fontFamily = if (paper) FontFamily.Serif else FontFamily.Default,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                Text(
                    text = stringResource(R.string.aistudio_edit_subtitle, roleLabel),
                    fontSize = 11.5.sp,
                    color = inkSub
                )
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    enabled = !submitting,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.aistudio_edit_placeholder),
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.aistudio_char_count, editedText.length),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        color = inkSub,
                        modifier = Modifier.weight(1f)
                    )
                    if (editedText != initialText && !submitting) {
                        Text(
                            text = stringResource(R.string.aistudio_restore_original),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                            modifier = Modifier
                                .clickable { editedText = initialText }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(editedText) },
                enabled = canSubmit,
                shape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule,
                colors = ButtonDefaults.buttonColors(
                    containerColor = accent,
                    contentColor = Color.White
                )
            ) {
                if (submitting) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = Color.White
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.aistudio_saving), fontWeight = FontWeight.Bold)
                } else {
                    Text(stringResource(R.string.aistudio_save_changes), fontWeight = FontWeight.Bold)
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !submitting
            ) {
                Text(stringResource(R.string.common_cancel), color = inkSub)
            }
        }
    )
}
