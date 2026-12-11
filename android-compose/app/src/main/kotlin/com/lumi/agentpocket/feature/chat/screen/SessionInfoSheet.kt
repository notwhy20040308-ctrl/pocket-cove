package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Lightweight dual-skin Session Info Card opened when tapping the chat top-bar title (ISS-261).
 * Displays the full untruncated session title, dedicated Rename button, metadata rows
 * (Platform, Status, Workspace, Git Branch/Worktree, copyable Session ID), and quick Permissions link.
 * Styled exclusively via adaptive sheet tokens with pure vector icons.
 */
@Composable
internal fun SessionInfoSheet(
    session: SessionProjection,
    chatStatus: String,
    subagents: SubagentCounts,
    environment: SessionTelemetryModels.TelemetryEnvironment?,
    night: Boolean,
    palette: String,
    onRename: () -> Unit,
    onOpenCodexPermissions: (() -> Unit)? = null,
    onOpenAntigravityPermissions: (() -> Unit)? = null,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val androidCtx = LocalContext.current
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    val pillShape: Shape = skinTokens.shapes.chip
    val dividerColor = hubContainerBorderColor(night, theme)

    val displayStatus = remember(chatStatus, subagents.active, session.activeSubagentCount, session.backgroundActive, session.backgroundTaskCount) {
        SessionDisplayStatusResolver.resolve(
            status = chatStatus,
            activeSubagentCount = maxOf(subagents.active, session.activeSubagentCount),
            backgroundActive = session.backgroundActive,
            backgroundTaskCount = session.backgroundTaskCount
        )
    }
    val statusDotColor = SessionDisplayStatusResolver.accentColor(
        status = displayStatus,
        night = night,
        idleColor = theme.colors.inkSecondary.copy(alpha = 0.55f)
    )
    val fullTitle = localizedChatTopBarTitle(session)
    val permissions = session.permissionEditor

    val codexSnapshots by CodexSessionPermissionsCache.snapshots.collectAsState()
    val agyGlobalSnapshot by AntigravityGlobalPermissionsStore.snapshot.collectAsState()
    val codexCached = codexSnapshots[session.id.trim()]

    val permSpec: ComposerPermissionPillSpec? = when (permissions) {
        ComposerPermissionPlatform.CODEX -> resolveComposerPermissionPillSpec(
            platform = ComposerPermissionPlatform.CODEX,
            permissionMode = codexCached?.permissionMode ?: environment?.permission,
            sandbox = codexCached?.sandbox,
            approvalPolicy = codexCached?.approvalPolicy
        )
        ComposerPermissionPlatform.ANTIGRAVITY -> resolveComposerPermissionPillSpec(
            platform = ComposerPermissionPlatform.ANTIGRAVITY,
            permissionMode = agyGlobalSnapshot?.permissionMode ?: environment?.permission,
            terminalAutoExecution = agyGlobalSnapshot?.terminalAutoExecution ?: environment?.terminalAutoExecution,
            artifactReviewMode = agyGlobalSnapshot?.artifactReviewMode ?: environment?.artifactReviewMode
        )
        null -> null
    }
    val permSummaryLabel: String? = permSpec?.let { stringResource(it.labelRes) }
    val permTint: Color = permSpec?.let {
        resolvePermissionPostureTint(
            posture = it.posture,
            paper = !skinTokens.capabilities.floatingChrome,
            night = night,
            palette = palette
        )
    } ?: theme.colors.accent

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassPreset = GlassSheetPreset.DENSE_READER
    ) {
        val scrollState = rememberScrollState()
        val showRail by remember(scrollState) {
            derivedStateOf { ScrollStateFastScrollMath.shouldShow(scrollState.maxValue) }
        }
        val infoTitle = stringResource(R.string.chat_session_info_title)
        Box(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(start = 18.dp, end = if (showRail) 26.dp else 18.dp)
                .padding(top = 6.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = stringResource(R.string.chat_session_info_title),
                    fontSize = 18.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = theme.colors.inkPrimary,
                    modifier = Modifier.weight(1f)
                )
                AdaptiveSheetCloseButton(
                    night = night,
                    inkMain = theme.colors.inkPrimary,
                    onClick = onDismiss
                )
            }

            // Full untruncated Session Title + Dedicated Rename button
            HubGroupCard(night = night, theme = theme) {
                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = fullTitle,
                            fontSize = 15.5.sp,
                            lineHeight = 22.sp,
                            fontFamily = skinTokens.typography.titleFont,
                            fontWeight = FontWeight.Bold,
                            color = theme.colors.inkPrimary
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        // Status pill
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.colors.insetBg)
                                .border(0.75.dp, dividerColor, pillShape)
                                .padding(horizontal = 9.dp, vertical = 5.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.5.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                            )
                            Text(
                                text = displayStatus.localizedDirectoryLabel(),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (displayStatus.hasActiveIndicator) statusDotColor else theme.colors.inkSecondary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        // Dedicated Rename button
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.colors.accent.copy(alpha = if (night) 0.18f else 0.10f))
                                .border(0.85.dp, theme.colors.accent.copy(alpha = if (night) 0.40f else 0.28f), pillShape)
                                .clickable(role = Role.Button) {
                                    onDismiss()
                                    onRename()
                                }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = theme.colors.accent,
                                modifier = Modifier.size(13.5.dp)
                            )
                            Text(
                                text = stringResource(R.string.chat_session_info_rename),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.colors.accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Metadata card: Platform, Workspace, Git Branch / Worktree, Session ID
            HubGroupCard(night = night, theme = theme) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    SessionInfoRow(
                        label = stringResource(R.string.chat_session_info_platform),
                        theme = theme
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            PocketRoleTile(roleKey = session.agent, size = 18.dp, nightMode = night)
                            Text(
                                text = localizedPlatformName(session.agent),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    val workspace = environment?.workspace?.trim().orEmpty()
                    if (workspace.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = 0.7.dp, color = dividerColor)
                        SessionInfoRow(
                            label = stringResource(R.string.chat_session_info_workspace),
                            theme = theme
                        ) {
                            Text(
                                text = workspace,
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = theme.colors.inkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    val branch = environment?.branch?.trim().orEmpty()
                    val branchDisplay = when {
                        branch.isNotEmpty() && environment?.worktree == true -> "worktree · $branch"
                        branch.isNotEmpty() -> branch
                        environment?.worktree == true -> "worktree"
                        else -> ""
                    }
                    if (branchDisplay.isNotEmpty()) {
                        HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = 0.7.dp, color = dividerColor)
                        SessionInfoRow(
                            label = stringResource(R.string.chat_session_info_branch),
                            theme = theme
                        ) {
                            Text(
                                text = branchDisplay,
                                fontSize = 12.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = theme.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    HorizontalDivider(Modifier.padding(horizontal = 14.dp), thickness = 0.7.dp, color = dividerColor)
                    val copiedToast = stringResource(R.string.chat_session_info_id_copied)
                    val copyLabel = stringResource(R.string.chat_session_info_session_id)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Text(
                                text = copyLabel,
                                fontSize = 11.sp,
                                color = theme.colors.inkSecondary
                            )
                            Text(
                                text = session.id,
                                fontSize = 11.5.sp,
                                fontFamily = FontFamily.Monospace,
                                color = theme.colors.inkPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .clip(pillShape)
                                .background(theme.colors.insetBg)
                                .border(0.75.dp, dividerColor, pillShape)
                                .clickable(role = Role.Button) {
                                    val cm = androidCtx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    cm.setPrimaryClip(ClipData.newPlainText(copyLabel, session.id))
                                    onToast(copiedToast)
                                }
                                .padding(horizontal = 10.dp, vertical = 5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.chat_session_info_copy_id),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = theme.colors.accent,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }

            // Quick link to Permissions (Codex or Antigravity)
            val openPermAction = when (permissions) {
                ComposerPermissionPlatform.CODEX -> onOpenCodexPermissions
                ComposerPermissionPlatform.ANTIGRAVITY -> onOpenAntigravityPermissions
                null -> null
            }
            if (openPermAction != null) {
                val permTitle = stringResource(
                    if (permissions == ComposerPermissionPlatform.ANTIGRAVITY) R.string.chat_session_info_manage_agy_perm
                    else R.string.chat_session_info_manage_codex_perm
                )
                val rowShape: Shape = skinTokens.shapes.card
                HubGroupCard(night = night, theme = theme) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(rowShape)
                            .clickable(role = Role.Button) {
                                onDismiss()
                                openPermAction()
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp)
                    ) {
                        ComposerPermissionShieldIcon(
                            locked = permSpec?.isLocked == true,
                            tint = permTint,
                            size = 16.dp,
                            glyph = permSpec?.glyph ?: PermissionGlyphKind.SHIELD
                        )
                        Text(
                            text = permTitle,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = theme.colors.inkPrimary,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (!permSummaryLabel.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .clip(pillShape)
                                    .background(permTint.copy(alpha = if (night) 0.16f else 0.10f))
                                    .border(0.7.dp, permTint.copy(alpha = 0.30f), pillShape)
                                    .padding(horizontal = 8.dp, vertical = 2.5.dp)
                            ) {
                                Text(
                                    text = permSummaryLabel,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = permTint,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                            contentDescription = null,
                            tint = theme.colors.inkSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
        if (showRail) {
            ScrollStateFastScroller(
                scrollState = scrollState,
                description = stringResource(R.string.common_fast_scroll_named, infoTitle),
                paper = !skinTokens.capabilities.floatingChrome,
                night = night,
                secondary = theme.colors.inkSecondary,
                accent = theme.colors.accent,
                modifier = Modifier.matchParentSize()
            )
        }
        }
    }
}

@Composable
private fun SessionInfoRow(
    label: String,
    theme: UiSkinTokens,
    trailing: @Composable () -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            color = theme.colors.inkSecondary,
            modifier = Modifier.width(76.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterEnd
        ) {
            trailing()
        }
    }
}
