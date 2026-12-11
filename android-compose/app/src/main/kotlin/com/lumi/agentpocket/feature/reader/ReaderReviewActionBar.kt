package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal fun formatReviewApprovalMessage(fileName: String): String {
    val base = extractFileBasename(fileName).ifBlank { fileName.trim() }
    return "【文档审阅 · 通过】$base：已审阅通过，请按此方案继续推进。"
}

internal fun formatReviewCommentMessage(
    fileName: String,
    sectionTitle: String?,
    comment: String
): String {
    val base = extractFileBasename(fileName).ifBlank { fileName.trim() }
    val cleanComment = comment.trim()
    val cleanSection = sectionTitle?.trim().orEmpty()
    return if (cleanSection.isNotEmpty()) {
        "【文档审阅 · 修改意见】$base（$cleanSection）：$cleanComment"
    } else {
        "【文档审阅 · 修改意见】$base：$cleanComment"
    }
}

/**
 * Lightweight, dual-skin Markdown review action bar embedded at the bottom of [FileAndDiffReaderContent].
 * Supports 1-tap structured approval and an inline comment composer optionally tagged with the active heading.
 */
@Composable
internal fun ReaderReviewActionBar(
    fileName: String,
    activeSectionTitle: String?,
    tokens: ReaderSheetVisualTokens,
    onSubmitFeedback: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    var commentExpanded by remember(fileName) { mutableStateOf(false) }
    var draftComment by remember(fileName) { mutableStateOf("") }
    var useSectionTag by remember(fileName) { mutableStateOf(true) }

    LaunchedEffect(activeSectionTitle) {
        if (!activeSectionTitle.isNullOrBlank()) {
            useSectionTag = true
        }
    }

    val effectiveSection = activeSectionTitle?.takeIf { useSectionTag && it.isNotBlank() }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AnimatedVisibility(visible = commentExpanded) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (effectiveSection != null) {
                    val tagShape = skinTokens.shapes.badge
                    val tagMod = with(surfaceProvider) {
                        Modifier.codeBlockSurface(tokens = skinTokens, shape = tagShape)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = tagMod
                            .clickable(role = Role.Button) { useSectionTag = false }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_reader_review_section_tag, effectiveSection),
                            fontSize = 11.sp,
                            color = tokens.accent,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        Text(
                            text = "×",
                            fontSize = 12.sp,
                            color = tokens.inkSecondary,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                PocketTextField(
                    value = draftComment,
                    onValueChange = { draftComment = it },
                    placeholder = stringResource(R.string.chat_reader_review_comment_placeholder),
                    minLines = 1,
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PocketButton(
                        text = stringResource(R.string.common_cancel),
                        tone = PocketButtonTone.SECONDARY,
                        compact = true,
                        shape = skinTokens.shapes.badge,
                        onClick = { commentExpanded = false },
                    )

                    val canSend = draftComment.trim().isNotEmpty()
                    PocketButton(
                        text = stringResource(R.string.chat_reader_review_send),
                        tone = PocketButtonTone.PRIMARY,
                        enabled = canSend,
                        compact = true,
                        shape = skinTokens.shapes.badge,
                        accentColor = tokens.accent,
                        onClick = {
                            val text = formatReviewCommentMessage(fileName, effectiveSection, draftComment)
                            draftComment = ""
                            commentExpanded = false
                            onSubmitFeedback(text)
                        },
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PocketButton(
                text = stringResource(R.string.chat_reader_review_approve),
                tone = PocketButtonTone.SECONDARY,
                compact = true,
                shape = skinTokens.shapes.badge,
                accentColor = tokens.addedAccent,
                modifier = Modifier.weight(1f),
                onClick = { onSubmitFeedback(formatReviewApprovalMessage(fileName)) },
            )

            PocketButton(
                text = stringResource(R.string.chat_reader_review_comment),
                tone = PocketButtonTone.SECONDARY,
                compact = true,
                shape = skinTokens.shapes.badge,
                accentColor = if (commentExpanded) tokens.accent else null,
                modifier = Modifier.weight(1f),
                onClick = { commentExpanded = !commentExpanded },
            )
        }
    }
}
