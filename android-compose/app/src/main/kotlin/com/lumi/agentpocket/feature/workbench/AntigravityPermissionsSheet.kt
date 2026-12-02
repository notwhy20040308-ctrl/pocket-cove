package com.lumi.agentpocket

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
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
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.launch

/**
 * Dual-skin Antigravity platform-global permissions sheet with native IDE terminology,
 * semantic active-pill risk tinting, and zero explanatory clutter (ISS-260 + P-1MV + ISS-270).
 * Supports both Liquid Glass and Paper Journal via [rememberAdaptiveSheetTokens] and
 * [AdaptiveThemeBottomSheet] with strictly zero glass/backdrop calls on Paper Journal.
 */
@Composable
internal fun AntigravityPermissionsSheet(
    night: Boolean,
    palette: String,
    onPermissionsUpdated: (AntigravityPlatformPermissionsSnapshot) -> Unit = {},
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val androidCtx = LocalContext.current
    val scope = rememberCoroutineScope()
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val style = remember(theme.paper, night, palette) {
        resolveCodexPolicySectionStyle(paper = theme.paper, night = night, palette = palette)
    }

    var snapshot by remember { mutableStateOf(AntigravityGlobalPermissionsStore.current()) }
    var loading by remember { mutableStateOf(true) }
    var saving by remember { mutableStateOf(false) }
    var resettingToIde by remember { mutableStateOf(false) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var noticeText by remember { mutableStateOf<String?>(null) }
    var noticeIsDanger by remember { mutableStateOf(false) }

    var draftTerminal by remember { mutableStateOf(snapshot?.terminalAutoExecution.orEmpty()) }
    var draftArtifact by remember { mutableStateOf(snapshot?.artifactReviewMode.orEmpty()) }
    val opIdTracker = remember { AntigravityPermissionOperationIdTracker() }

    fun applySnapshotToDraft(next: AntigravityPlatformPermissionsSnapshot) {
        snapshot = next
        draftTerminal = next.terminalAutoExecution.orEmpty()
        draftArtifact = next.artifactReviewMode.orEmpty()
    }

    fun reload(clearNotice: Boolean) {
        scope.launch {
            loading = true
            loadError = null
            if (clearNotice) {
                noticeText = null
                noticeIsDanger = false
            }
            when (val result = fetchAntigravityPermissions(androidCtx)) {
                is AntigravityPermissionsFetchResult.Success -> {
                    applySnapshotToDraft(result.snapshot)
                    loading = false
                }
                is AntigravityPermissionsFetchResult.Failure -> {
                    loading = false
                    val mapped = formatAntigravityPermissionsError(
                        context = androidCtx,
                        status = result.status,
                        code = result.code,
                        rawMessage = result.message,
                        isSave = false
                    )
                    if (snapshot == null) {
                        loadError = mapped
                    } else {
                        noticeText = mapped
                        noticeIsDanger = true
                    }
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        reload(clearNotice = true)
    }

    val curSnap = snapshot
    val terminalChanged = curSnap != null &&
        draftTerminal.isNotBlank() &&
        !draftTerminal.equals(curSnap.terminalAutoExecution.orEmpty(), ignoreCase = true)
    val artifactChanged = curSnap != null &&
        draftArtifact.isNotBlank() &&
        !draftArtifact.equals(curSnap.artifactReviewMode.orEmpty(), ignoreCase = true)
    val hasPendingChanges = terminalChanged || artifactChanged
    val busy = saving || resettingToIde
    val canApply = curSnap != null &&
        curSnap.writable &&
        !curSnap.revision.isNullOrBlank() &&
        hasPendingChanges &&
        !busy &&
        !loading
    val canFollowIde = curSnap != null &&
        curSnap.writable &&
        curSnap.isGatewayGlobalOverride &&
        !curSnap.revision.isNullOrBlank() &&
        !busy &&
        !loading

    fun submitPatch(followIde: Boolean) {
        val current = snapshot ?: return
        val rev = current.revision?.takeIf { it.isNotBlank() } ?: return
        if (!current.writable || busy || loading) return
        if (!followIde && !hasPendingChanges) return
        val terminalToSend = if (!followIde && terminalChanged) draftTerminal else null
        val artifactToSend = if (!followIde && artifactChanged) draftArtifact else null
        val operationId = opIdTracker.operationIdFor(
            expectedRevision = rev,
            terminalAutoExecution = terminalToSend,
            artifactReviewMode = artifactToSend,
            followIde = followIde
        )
        scope.launch {
            if (followIde) resettingToIde = true else saving = true
            noticeText = null
            noticeIsDanger = false
            when (
                val res = patchAntigravityPermissions(
                    context = androidCtx,
                    operationId = operationId,
                    expectedRevision = rev,
                    terminalAutoExecution = terminalToSend,
                    artifactReviewMode = artifactToSend,
                    followIde = followIde
                )
            ) {
                is AntigravityPermissionsPatchResult.Success -> {
                    saving = false
                    resettingToIde = false
                    opIdTracker.reset()
                    applySnapshotToDraft(res.snapshot)
                    onToast(
                        androidCtx.getString(
                            if (followIde) R.string.chat_agy_perm_followed_ide_toast
                            else R.string.chat_agy_perm_saved_toast
                        )
                    )
                    onPermissionsUpdated(res.snapshot)
                }
                is AntigravityPermissionsPatchResult.ConflictReloadRequired -> {
                    saving = false
                    resettingToIde = false
                    noticeText = formatAntigravityPermissionsError(
                        context = androidCtx,
                        status = res.status,
                        code = res.code,
                        rawMessage = res.message,
                        isSave = true
                    )
                    noticeIsDanger = false
                    reload(clearNotice = false)
                }
                is AntigravityPermissionsPatchResult.UnconfirmedRefreshRequired -> {
                    saving = false
                    resettingToIde = false
                    noticeText = formatAntigravityPermissionsError(
                        context = androidCtx,
                        status = res.status,
                        code = res.code,
                        rawMessage = res.message,
                        isSave = true
                    )
                    noticeIsDanger = false
                    reload(clearNotice = false)
                }
                is AntigravityPermissionsPatchResult.Failure -> {
                    saving = false
                    resettingToIde = false
                    noticeText = formatAntigravityPermissionsError(
                        context = androidCtx,
                        status = res.status,
                        code = res.code,
                        rawMessage = res.message,
                        isSave = true
                    )
                    noticeIsDanger = true
                }
            }
        }
    }

    val badgeShape: Shape = if (theme.paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val calloutShape: Shape = if (theme.paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(12.dp)
    val actionShape: Shape = if (theme.paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(14.dp)
    val warnColor = if (theme.paper) JournalPaper.warn(night) else DreamColors.Warn
    val dangerColor = if (theme.paper) JournalPaper.vermilion(night) else DreamColors.Danger
    val glassSheetBg = remember(theme.paper, night, palette) {
        if (theme.paper) Color.Unspecified
        else DreamColors.frostedSheetTop(night, palette).copy(alpha = if (night) 0.95f else 0.96f)
    }
    val draftPostureSpec = remember(draftTerminal, draftArtifact, curSnap) {
        resolveComposerPermissionPillSpec(
            platform = ComposerPermissionPlatform.ANTIGRAVITY,
            permissionMode = if (draftTerminal.isBlank() && draftArtifact.isBlank()) curSnap?.permissionMode else null,
            terminalAutoExecution = draftTerminal.ifBlank { curSnap?.terminalAutoExecution },
            artifactReviewMode = draftArtifact.ifBlank { curSnap?.artifactReviewMode }
        )
    }
    val headerIconTint = resolvePermissionPostureTint(
        posture = draftPostureSpec.posture,
        paper = theme.paper,
        night = night,
        palette = palette
    )

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        glassContainerColor = glassSheetBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(top = 4.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // Sleek 1-line Header: Live Posture Shield + Title + Quiet Scope Dot-Suffix + [↻] [✕]
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    ComposerPermissionShieldIcon(
                        locked = draftPostureSpec.isLocked,
                        tint = headerIconTint,
                        size = 15.dp,
                        glyph = draftPostureSpec.glyph
                    )
                    Text(
                        text = stringResource(R.string.chat_agy_perm_sheet_title),
                        fontSize = 17.sp,
                        fontFamily = if (theme.paper) FontFamily.Serif else FontFamily.Default,
                        fontWeight = FontWeight.Bold,
                        color = theme.inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Text(
                        text = stringResource(
                            if (curSnap != null && !curSnap.writable) R.string.chat_perm_scope_dot_readonly
                            else R.string.chat_agy_perm_scope_dot_global
                        ),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = theme.inkSub,
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Spacer(Modifier.width(8.dp))
                PermissionsHeaderRefreshButton(
                    refreshing = loading,
                    theme = theme,
                    onClick = { reload(clearNotice = true) }
                )
                Spacer(Modifier.width(6.dp))
                AdaptiveSheetCloseButton(
                    night = night,
                    inkMain = theme.inkMain,
                    onClick = onDismiss
                )
            }

            when {
                curSnap == null && loading -> {
                    Text(
                        text = stringResource(R.string.chat_agy_perm_loading),
                        fontSize = 12.5.sp,
                        color = theme.inkSub,
                        modifier = Modifier.padding(vertical = 10.dp)
                    )
                }
                curSnap == null -> {
                    Surface(
                        shape = calloutShape,
                        color = dangerColor.copy(alpha = if (night) 0.14f else 0.08f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.8.dp, dangerColor.copy(alpha = 0.34f), calloutShape)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = loadError ?: stringResource(R.string.chat_codex_perm_reason_readonly_generic),
                                fontSize = 12.sp,
                                color = dangerColor,
                                lineHeight = 16.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = stringResource(R.string.chat_codex_perm_retry),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = theme.accent,
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .clickable(role = Role.Button) { reload(clearNotice = true) }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
                else -> {
                    // Quiet read-only reason note ONLY when !writable
                    if (!curSnap.writable) {
                        Text(
                            text = stringResource(resolveCodexPermissionReasonMessageRes(curSnap.reason)),
                            fontSize = 11.5.sp,
                            color = theme.inkSub,
                            lineHeight = 16.sp
                        )
                    }

                    // Inline conflict / error feedback ONLY when present
                    if (!noticeText.isNullOrBlank()) {
                        val noticeCol = if (noticeIsDanger) dangerColor else warnColor
                        Surface(
                            shape = calloutShape,
                            color = noticeCol.copy(alpha = if (night) 0.16f else 0.10f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(0.8.dp, noticeCol.copy(alpha = 0.36f), calloutShape)
                        ) {
                            Text(
                                text = noticeText.orEmpty(),
                                fontSize = 11.5.sp,
                                color = noticeCol,
                                fontWeight = FontWeight.Medium,
                                lineHeight = 16.sp,
                                modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.5.dp)
                            )
                        }
                    }

                    val highRiskCombo = isHighRiskAntigravityPolicyCombination(draftTerminal, draftArtifact)

                    // Group 1: Terminal Auto Execution (Off | Auto | Sandbox | Turbo)
                    val terminalOptions = curSnap.terminalAutoExecutionOptions.ifEmpty {
                        listOf("off", "auto", "sandbox", "eager")
                    }
                    val terminalItems = terminalOptions.map { wire ->
                        PermissionSegmentItem(
                            wireValue = wire,
                            label = formatAntigravityTerminalSegmentDisplay(wire),
                            tone = resolveAntigravityTerminalSegmentTone(wire, highRiskCombo)
                        )
                    }
                    PermissionSegmentedControlGroup(
                        title = stringResource(R.string.chat_agy_perm_group_terminal),
                        items = terminalItems,
                        selectedWireValue = draftTerminal,
                        enabled = curSnap.writable && !busy,
                        night = night,
                        theme = theme,
                        style = style,
                        onSelect = { draftTerminal = it }
                    )

                    // Group 2: Review Policy (Request Review | Agent Decides | Always Proceed)
                    val artifactOptions = curSnap.artifactReviewModeOptions.ifEmpty {
                        listOf("always", "auto", "turbo")
                    }
                    val artifactItems = artifactOptions.map { wire ->
                        PermissionSegmentItem(
                            wireValue = wire,
                            label = formatAntigravityArtifactSegmentDisplay(wire),
                            tone = resolveAntigravityArtifactSegmentTone(wire, highRiskCombo)
                        )
                    }
                    PermissionSegmentedControlGroup(
                        title = stringResource(R.string.chat_agy_perm_group_artifact),
                        items = artifactItems,
                        selectedWireValue = draftArtifact,
                        enabled = curSnap.writable && !busy,
                        night = night,
                        theme = theme,
                        style = style,
                        onSelect = { draftArtifact = it }
                    )

                    // Smoothly reveal Primary CTA ONLY when changes are pending (zero giant disabled box!)
                    AnimatedVisibility(
                        visible = curSnap.writable && (hasPendingChanges || saving),
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 42.dp)
                                .clip(actionShape)
                                .background(theme.accent)
                                .alpha(if (canApply || saving) 1f else 0.72f)
                                .clickable(enabled = canApply, role = Role.Button) {
                                    submitPatch(followIde = false)
                                }
                                .padding(horizontal = 16.dp, vertical = 10.dp)
                        ) {
                            Text(
                                text = stringResource(
                                    if (saving) R.string.chat_codex_perm_applying
                                    else R.string.chat_perm_cta_save
                                ),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    // Quiet compact Follow-IDE footer text link ONLY when gateway_global override is active & idle
                    if (!hasPendingChanges && !saving && curSnap.isGatewayGlobalOverride && curSnap.writable) {
                        Row(
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(
                                    if (resettingToIde) R.string.chat_agy_perm_following_ide
                                    else R.string.chat_agy_perm_follow_ide_short
                                ),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = theme.inkSub,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(badgeShape)
                                    .alpha(if (canFollowIde || resettingToIde) 1f else 0.56f)
                                    .clickable(enabled = canFollowIde, role = Role.Button) {
                                        submitPatch(followIde = true)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun formatAntigravityTerminalSegmentDisplay(wireValue: String?): String {
    val clean = wireValue?.trim().orEmpty()
    if (clean.isEmpty()) return stringResource(R.string.chat_codex_perm_value_unknown)
    val res = resolveAntigravityTerminalSegmentLabelRes(clean)
    return if (res != null) stringResource(res) else clean
}

@Composable
private fun formatAntigravityArtifactSegmentDisplay(wireValue: String?): String {
    val clean = wireValue?.trim().orEmpty()
    if (clean.isEmpty()) return stringResource(R.string.chat_codex_perm_value_unknown)
    val res = resolveAntigravityArtifactSegmentLabelRes(clean)
    return if (res != null) stringResource(res) else clean
}

private fun formatAntigravityPermissionsError(
    context: Context,
    status: Int,
    code: String,
    rawMessage: String,
    isSave: Boolean
): String {
    val mappedRes = resolveAntigravityPermissionHttpErrorRes(status = status, code = code)
    if (mappedRes != null) {
        return context.getString(mappedRes)
    }
    val detail = rawMessage.ifBlank {
        if (status > 0) "HTTP $status" else context.getString(R.string.chat_codex_perm_value_unknown)
    }
    return context.getString(
        if (isSave) R.string.chat_codex_perm_err_save_failed else R.string.chat_codex_perm_err_load_failed,
        detail
    )
}
