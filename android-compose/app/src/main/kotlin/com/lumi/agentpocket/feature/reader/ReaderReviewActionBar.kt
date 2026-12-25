package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal fun formatReviewApprovalMessage(fileName: String): String {
    val base = extractFileBasename(fileName).ifBlank { fileName.trim() }
    return "【文档审阅 · 通过】$base：已审阅通过，请按此方案继续推进。"
}

internal fun formatReviewCommentMessage(
    fileName: String,
    sectionTitle: String?,
    comment: String,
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
 * Auto-tucking floating glass/paper bottom dock for the immersive document reader.
 * Contains ONLY:
 * - `★ N` quick-switch bookmarks pill
 * - `Planner ↗` cross-session jump pill (when reading a starred doc outside its Planner session)
 * - `✎` inline review note button (expands the sleek composer with active section tag)
 *
 * Plan approval (`通过此方案`) intentionally lives in the top-right `···` menu (P-67G).
 */
@Composable
internal fun ReaderFloatingBottomDock(
    visible: Boolean,
    fileName: String,
    activeSectionTitle: String?,
    tokens: ReaderSheetVisualTokens,
    starredCount: Int,
    onOpenBookmarks: (() -> Unit)?,
    plannerSessionTitle: String?,
    onJumpToPlanner: (() -> Unit)?,
    onSubmitFeedback: ((String) -> Unit)?,
    onComposerExpandedChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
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
    LaunchedEffect(commentExpanded) {
        onComposerExpandedChanged?.invoke(commentExpanded)
    }
    LaunchedEffect(onSubmitFeedback == null) {
        if (onSubmitFeedback == null) commentExpanded = false
    }

    val hasAnyAction = onOpenBookmarks != null || onJumpToPlanner != null || onSubmitFeedback != null
    if (!hasAnyAction) return

    val effectiveSection = activeSectionTitle?.takeIf { useSectionTag && it.isNotBlank() }
    val effectiveVisible = visible || commentExpanded

    AnimatedVisibility(
        visible = effectiveVisible,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier.fillMaxWidth(),
    ) {
        if (commentExpanded && onSubmitFeedback != null) {
            PocketSurface(
                role = UiSurfaceRole.CHROME,
                shape = skinTokens.shapes.card,
                tint = skinTokens.colors.accent,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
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
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.chat_reader_review_section_tag, effectiveSection),
                                fontSize = 11.sp,
                                color = tokens.accent,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false),
                            )
                            Text(
                                text = "×",
                                fontSize = 12.sp,
                                color = tokens.inkSecondary,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }

                    PocketTextField(
                        value = draftComment,
                        onValueChange = { draftComment = it },
                        placeholder = stringResource(R.string.chat_reader_review_comment_placeholder),
                        minLines = 1,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalAlignment = Alignment.CenterVertically,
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
        } else {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxWidth(),
            ) {
                PocketSurface(
                    role = UiSurfaceRole.CHROME,
                    shape = skinTokens.shapes.chip,
                    tint = skinTokens.colors.accent,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    ) {
                        if (onOpenBookmarks != null) {
                            val quickSwitchDesc = stringResource(R.string.chat_reader_quick_switch_desc)
                            val starPillShape = skinTokens.shapes.chip
                            val starPillMod = with(surfaceProvider) {
                                Modifier.controlPillSurface(
                                    tokens = skinTokens,
                                    shape = starPillShape,
                                    active = starredCount > 0,
                                    tint = skinTokens.colors.warn,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .then(starPillMod)
                                    .semantics { contentDescription = quickSwitchDesc }
                                    .clickable(role = Role.Button, onClick = onOpenBookmarks)
                                    .padding(horizontal = 11.dp, vertical = 6.dp),
                            ) {
                                StarBookmarkVectorIcon(
                                    filled = starredCount > 0,
                                    tint = if (starredCount > 0) skinTokens.colors.warn else tokens.inkSecondary,
                                    modifier = Modifier.size(14.5.dp),
                                )
                                if (starredCount > 0) {
                                    Text(
                                        text = starredCount.toString(),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.inkPrimary,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }

                        if (onJumpToPlanner != null) {
                            val jumpDesc = stringResource(R.string.chat_reader_jump_planner_desc)
                            val plannerLabel = plannerSessionTitle?.trim()?.takeIf { it.isNotEmpty() }
                                ?: stringResource(R.string.chat_bookmarks_role_planner)
                            val plannerShape = skinTokens.shapes.chip
                            val plannerMod = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = skinTokens.colors.accent,
                                    selected = false,
                                    shape = plannerShape,
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .heightIn(min = 34.dp)
                                    .widthIn(max = 140.dp)
                                    .then(plannerMod)
                                    .semantics { contentDescription = jumpDesc }
                                    .clickable(role = Role.Button, onClick = onJumpToPlanner)
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Text(
                                    text = plannerLabel,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skinTokens.colors.accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                JumpNorthEastVectorIcon(
                                    tint = skinTokens.colors.accent,
                                    modifier = Modifier.size(13.dp),
                                )
                            }
                        }

                        if (onSubmitFeedback != null) {
                            val noteDesc = stringResource(R.string.chat_reader_write_note_desc)
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(skinTokens.shapes.control)
                                    .semantics { contentDescription = noteDesc }
                                    .clickable(role = Role.Button) { commentExpanded = true },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    tint = tokens.inkPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReaderReviewActionBar(
    fileName: String,
    activeSectionTitle: String?,
    tokens: ReaderSheetVisualTokens,
    onSubmitFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    ReaderFloatingBottomDock(
        visible = true,
        fileName = fileName,
        activeSectionTitle = activeSectionTitle,
        tokens = tokens,
        starredCount = 0,
        onOpenBookmarks = null,
        plannerSessionTitle = null,
        onJumpToPlanner = null,
        onSubmitFeedback = onSubmitFeedback,
        modifier = modifier,
    )
}
