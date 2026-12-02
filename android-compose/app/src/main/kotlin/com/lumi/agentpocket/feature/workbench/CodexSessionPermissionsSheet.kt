package com.lumi.agentpocket

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.launch

/**
 * Dual-skin Codex live session permissions sheet with native platform terminology,
 * semantic active-pill risk tinting, and zero explanatory clutter (ISS-252 + P-1MV + ISS-270).
 * Supports both Liquid Glass and Paper Journal via [rememberAdaptiveSheetTokens] and
 * [AdaptiveThemeBottomSheet] with strictly zero glass/backdrop calls on Paper Journal.
 */
@Composable
internal fun CodexSessionPermissionsSheet(
    sessionId: String,
    night: Boolean,
    palette: String,
    onPermissionsUpdated: (CodexSessionPermissionsSnapshot) -> Unit,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    val androidCtx = LocalContext.current
    val scope = rememberCoroutineScope()
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val style = remember(theme.paper, night, palette) {
        resolveCodexPolicySectionStyle(paper = theme.paper, night = night, palette = palette)
    }

    var snapshot by remember(sessionId) { mutableStateOf(CodexSessionPermissionsCache.get(sessionId)) }
    var loading by remember(sessionId) { mutableStateOf(true) }
    var saving by remember(sessionId) { mutableStateOf(false) }
    var loadError by remember(sessionId) { mutableStateOf<String?>(null) }
    var noticeText by remember(sessionId) { mutableStateOf<String?>(null) }
    var noticeIsDanger by remember(sessionId) { mutableStateOf(false) }

    var draftSandbox by remember(sessionId) { mutableStateOf(snapshot?.sandbox.orEmpty()) }
    var draftApproval by remember(sessionId) { mutableStateOf(snapshot?.approvalPolicy.orEmpty()) }
    val opIdTracker = remember(sessionId) { CodexPermissionOperationIdTracker() }

    fun applySnapshotToDraft(next: CodexSessionPermissionsSnapshot) {
        snapshot = next
        draftSandbox = next.sandbox.orEmpty()
        draftApproval = next.approvalPolicy.orEmpty()
    }

    fun reload(clearNotice: Boolean) {
        scope.launch {
            loading = true
            loadError = null
            if (clearNotice) {
                noticeText = null
                noticeIsDanger = false
            }
            when (val result = fetchCodexSessionPermissions(androidCtx, sessionId)) {
                is CodexPermissionsFetchResult.Success -> {
                    applySnapshotToDraft(result.snapshot)
                    loading = false
                }
                is CodexPermissionsFetchResult.Failure -> {
                    loading = false
                    val mapped = formatPermissionsError(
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

    LaunchedEffect(sessionId) {
        reload(clearNotice = true)
    }

    val curSnap = snapshot
    val sandboxChanged = curSnap != null &&
        draftSandbox.isNotBlank() &&
        !draftSandbox.equals(curSnap.sandbox.orEmpty(), ignoreCase = true)
    val approvalChanged = curSnap != null &&
        draftApproval.isNotBlank() &&
        !draftApproval.equals(curSnap.approvalPolicy.orEmpty(), ignoreCase = true)
    val hasPendingChanges = sandboxChanged || approvalChanged
    val canApply = curSnap != null &&
        curSnap.writable &&
        !curSnap.revision.isNullOrBlank() &&
        hasPendingChanges &&
        !saving &&
        !loading

    fun submitPatch() {
        val current = snapshot ?: return
        val rev = current.revision?.takeIf { it.isNotBlank() } ?: return
        if (!current.writable || saving || loading || !hasPendingChanges) return
        val sandboxToSend = if (sandboxChanged) draftSandbox else null
        val approvalToSend = if (approvalChanged) draftApproval else null
        val operationId = opIdTracker.operationIdFor(
            sessionId = sessionId,
            expectedRevision = rev,
            sandbox = sandboxToSend,
            approvalPolicy = approvalToSend
        )
        scope.launch {
            saving = true
            noticeText = null
            noticeIsDanger = false
            when (
                val res = patchCodexSessionPermissions(
                    context = androidCtx,
                    sessionId = sessionId,
                    operationId = operationId,
                    expectedRevision = rev,
                    sandbox = sandboxToSend,
                    approvalPolicy = approvalToSend
                )
            ) {
                is CodexPermissionsPatchResult.Success -> {
                    saving = false
                    opIdTracker.reset()
                    applySnapshotToDraft(res.snapshot)
                    onToast(androidCtx.getString(R.string.chat_codex_perm_saved_toast))
                    onPermissionsUpdated(res.snapshot)
                }
                is CodexPermissionsPatchResult.ConflictReloadRequired -> {
                    saving = false
                    noticeText = formatPermissionsError(
                        context = androidCtx,
                        status = res.status,
                        code = res.code,
                        rawMessage = res.message,
                        isSave = true
                    )
                    noticeIsDanger = false
                    reload(clearNotice = false)
                }
                is CodexPermissionsPatchResult.UnconfirmedRefreshRequired -> {
                    saving = false
                    noticeText = formatPermissionsError(
                        context = androidCtx,
                        status = res.status,
                        code = res.code,
                        rawMessage = res.message,
                        isSave = true
                    )
                    noticeIsDanger = false
                    reload(clearNotice = false)
                }
                is CodexPermissionsPatchResult.Failure -> {
                    saving = false
                    noticeText = formatPermissionsError(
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
    val draftPostureSpec = remember(draftSandbox, draftApproval, curSnap) {
        resolveComposerPermissionPillSpec(
            platform = ComposerPermissionPlatform.CODEX,
            permissionMode = if (draftSandbox.isBlank() && draftApproval.isBlank()) curSnap?.permissionMode else null,
            sandbox = draftSandbox.ifBlank { curSnap?.sandbox },
            approvalPolicy = draftApproval.ifBlank { curSnap?.approvalPolicy }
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
                        text = stringResource(R.string.chat_codex_perm_sheet_title),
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
                            else R.string.chat_codex_perm_scope_dot_session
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
                        text = stringResource(R.string.chat_codex_perm_loading),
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
                    // Quiet 1-line note ONLY when last turn differs from next-turn policy
                    if (curSnap.hasLastTurnMismatch()) {
                        val lt = curSnap.lastTurn
                        val lastPair = stringResource(
                            R.string.chat_codex_perm_pair_fmt,
                            formatSandboxSegmentDisplay(lt?.sandbox),
                            formatApprovalSegmentDisplay(lt?.approvalPolicy)
                        )
                        Text(
                            text = stringResource(R.string.chat_codex_perm_subtitle_last_turn, lastPair),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = warnColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    // Quiet read-only reason note ONLY when !writable
                    if (!curSnap.writable) {
                        Text(
                            text = stringResource(resolveCodexPermissionReasonMessageRes(curSnap.reason)),
                            fontSize = 11.5.sp,
                            color = theme.inkSub,
                            lineHeight = 16.sp
                        )
                    }

                    // Inline conflict / error notice ONLY when present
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

                    val highRiskCombo = isHighRiskCodexPolicyCombination(draftApproval, draftSandbox)

                    // Group 1: Sandbox (read-only | workspace-write | full-access)
                    val sandboxOptions = curSnap.sandboxOptions.ifEmpty {
                        listOf("read-only", "workspace-write", "danger-full-access")
                    }
                    val sandboxItems = sandboxOptions.map { wire ->
                        PermissionSegmentItem(
                            wireValue = wire,
                            label = formatSandboxSegmentDisplay(wire),
                            tone = resolveCodexSandboxSegmentTone(wire, highRiskCombo)
                        )
                    }
                    PermissionSegmentedControlGroup(
                        title = stringResource(R.string.chat_codex_perm_group_sandbox),
                        items = sandboxItems,
                        selectedWireValue = draftSandbox,
                        enabled = curSnap.writable && !saving,
                        night = night,
                        theme = theme,
                        style = style,
                        onSelect = { draftSandbox = it }
                    )

                    // Group 2: Approval Policy (on-request | untrusted | never)
                    val approvalOptions = curSnap.approvalPolicyOptions.ifEmpty {
                        listOf("on-request", "untrusted", "never")
                    }
                    val approvalItems = approvalOptions.map { wire ->
                        PermissionSegmentItem(
                            wireValue = wire,
                            label = formatApprovalSegmentDisplay(wire),
                            tone = resolveCodexApprovalSegmentTone(wire, highRiskCombo)
                        )
                    }
                    PermissionSegmentedControlGroup(
                        title = stringResource(R.string.chat_codex_perm_group_approval),
                        items = approvalItems,
                        selectedWireValue = draftApproval,
                        enabled = curSnap.writable && !saving,
                        night = night,
                        theme = theme,
                        style = style,
                        onSelect = { draftApproval = it }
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
                                .clickable(enabled = canApply, role = Role.Button) { submitPatch() }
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
                }
            }
        }
    }
}

internal enum class PermissionSegmentTone {
    NORMAL,
    WARN,
    DANGER
}

internal fun resolveCodexSandboxSegmentTone(
    wireValue: String,
    highRiskCombo: Boolean
): PermissionSegmentTone =
    if (wireValue.trim().equals("danger-full-access", ignoreCase = true)) {
        if (highRiskCombo) PermissionSegmentTone.DANGER else PermissionSegmentTone.WARN
    } else {
        PermissionSegmentTone.NORMAL
    }

internal fun resolveCodexApprovalSegmentTone(
    wireValue: String,
    highRiskCombo: Boolean
): PermissionSegmentTone =
    if (wireValue.trim().equals("never", ignoreCase = true)) {
        if (highRiskCombo) PermissionSegmentTone.DANGER else PermissionSegmentTone.WARN
    } else {
        PermissionSegmentTone.NORMAL
    }

internal fun resolveAntigravityTerminalSegmentTone(
    wireValue: String,
    highRiskCombo: Boolean
): PermissionSegmentTone =
    if (wireValue.trim().equals("eager", ignoreCase = true)) {
        if (highRiskCombo) PermissionSegmentTone.DANGER else PermissionSegmentTone.WARN
    } else {
        PermissionSegmentTone.NORMAL
    }

internal fun resolveAntigravityArtifactSegmentTone(
    wireValue: String,
    highRiskCombo: Boolean
): PermissionSegmentTone =
    if (wireValue.trim().equals("turbo", ignoreCase = true)) {
        if (highRiskCombo) PermissionSegmentTone.DANGER else PermissionSegmentTone.WARN
    } else {
        PermissionSegmentTone.NORMAL
    }

internal data class PermissionSegmentItem(
    val wireValue: String,
    val label: String,
    val tone: PermissionSegmentTone = PermissionSegmentTone.NORMAL
)

/**
 * Shared dual-skin horizontal segmented control group for native-terminology permission sheets (P-1MV + ISS-270):
 * - Liquid Glass: crisp recessed track with luminous active pill (amber/alert tint on high-privilege segments).
 * - Paper Journal: warm cotton hairline-bordered track with `journalStamp` active pill (0 GlassProbe, 0 surfaceVariant).
 * - Zero explanatory caption paragraphs below the bar — native platform terms are self-explanatory.
 */
@Composable
internal fun PermissionSegmentedControlGroup(
    title: String,
    items: List<PermissionSegmentItem>,
    selectedWireValue: String,
    enabled: Boolean,
    night: Boolean,
    theme: AdaptiveSheetTokens,
    style: CodexPolicySectionStyleSpec,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val trackShape: Shape = if (style.paper) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(14.dp)
    val pillShape: Shape = if (style.paper) RoundedCornerShape(5.dp) else ContinuousRoundedRectangle(11.dp)
    val trackBg = if (style.paper) JournalPaper.inset(night) else style.containerFill
    val trackBorder = if (style.paper) JournalPaper.rule(night) else style.containerBorder
    val hasLongLabel = items.any { it.label.length >= 12 }
    val segmentFontSize = when {
        hasLongLabel -> 11.sp
        items.size >= 4 -> 11.5.sp
        else -> 12.sp
    }
    val segmentLetterSpacing = if (hasLongLabel) (-0.2).sp else 0.sp

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            color = theme.inkSub,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(trackShape)
                .background(trackBg)
                .border(0.85.dp, trackBorder, trackShape)
                .padding(3.dp)
                .selectableGroup()
        ) {
            items.forEach { item ->
                val isSelected = selectedWireValue.equals(item.wireValue, ignoreCase = true)
                val activeInk: Color
                val segMod: Modifier
                if (style.paper) {
                    val paperTint = when (item.tone) {
                        PermissionSegmentTone.DANGER -> JournalPaper.vermilion(night)
                        PermissionSegmentTone.WARN -> JournalPaper.warn(night)
                        PermissionSegmentTone.NORMAL -> style.accentInk
                    }
                    activeInk = paperTint
                    segMod = if (isSelected) {
                        Modifier.journalStamp(
                            night = night,
                            tint = paperTint,
                            selected = true,
                            cornerRadius = 5.dp
                        )
                    } else {
                        Modifier.clip(pillShape)
                    }
                } else {
                    val dayBase = Color.White.copy(alpha = 0.88f)
                    val selectedFill: Color
                    val selectedBorder: Color
                    when (item.tone) {
                        PermissionSegmentTone.DANGER -> {
                            selectedFill = if (night) {
                                DreamColors.Danger.copy(alpha = 0.24f)
                            } else {
                                DreamColors.Danger.copy(alpha = 0.13f).compositeOver(dayBase)
                            }
                            selectedBorder = DreamColors.Danger.copy(alpha = if (night) 0.64f else 0.52f)
                            activeInk = if (night) Color(0xFFFF7A82) else Color(0xFFC2303B)
                        }
                        PermissionSegmentTone.WARN -> {
                            val amber = DreamColors.presenceAmber(night)
                            selectedFill = if (night) {
                                amber.copy(alpha = 0.22f)
                            } else {
                                amber.copy(alpha = 0.15f).compositeOver(dayBase)
                            }
                            selectedBorder = amber.copy(alpha = if (night) 0.62f else 0.56f)
                            activeInk = if (night) amber else Color(0xFFB25900)
                        }
                        PermissionSegmentTone.NORMAL -> {
                            selectedFill = if (night) {
                                style.chipSelectedFill
                            } else {
                                style.accentInk.copy(alpha = 0.13f).compositeOver(dayBase)
                            }
                            selectedBorder = style.chipSelectedBorder
                            activeInk = style.chipSelectedInk
                        }
                    }
                    segMod = if (isSelected) {
                        Modifier
                            .clip(pillShape)
                            .background(selectedFill)
                            .border(1.dp, selectedBorder, pillShape)
                    } else {
                        Modifier.clip(pillShape)
                    }
                }

                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp)
                        .then(segMod)
                        .alpha(if (enabled || isSelected) 1f else 0.56f)
                        .semantics { selected = isSelected }
                        .clickable(enabled = enabled, role = Role.RadioButton) { onSelect(item.wireValue) }
                        .padding(horizontal = 4.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = item.label,
                        fontSize = segmentFontSize,
                        letterSpacing = segmentLetterSpacing,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = if (isSelected) activeInk else style.chipIdleInk,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun formatSandboxSegmentDisplay(wireValue: String?): String {
    val clean = wireValue?.trim().orEmpty()
    if (clean.isEmpty()) return stringResource(R.string.chat_codex_perm_value_unknown)
    val res = resolveCodexSandboxSegmentLabelRes(clean)
    return if (res != null) stringResource(res) else clean
}

@Composable
private fun formatApprovalSegmentDisplay(wireValue: String?): String {
    val clean = wireValue?.trim().orEmpty()
    if (clean.isEmpty()) return stringResource(R.string.chat_codex_perm_value_unknown)
    val res = resolveCodexApprovalSegmentLabelRes(clean)
    return if (res != null) stringResource(res) else clean
}

private fun formatPermissionsError(
    context: Context,
    status: Int,
    code: String,
    rawMessage: String,
    isSave: Boolean
): String {
    val mappedRes = resolveCodexPermissionHttpErrorRes(status = status, code = code)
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

@Composable
internal fun PermissionsHeaderRefreshButton(
    refreshing: Boolean,
    theme: AdaptiveSheetTokens,
    onClick: () -> Unit
) {
    val size = if (theme.paper) 30.dp else 32.dp
    val iconSize = if (theme.paper) 15.dp else 16.dp
    val shape = if (theme.paper) RoundedCornerShape(6.dp) else CircleShape
    val borderWidth = if (theme.paper) 0.8.dp else 0.85.dp
    val rotationDeg = if (refreshing) {
        val transition = rememberInfiniteTransition(label = "perm_refresh_spin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "perm_refresh_angle"
        ).value
    } else {
        0f
    }
    val refreshDesc = stringResource(R.string.common_refresh)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(size)
            .clip(shape)
            .background(theme.pillIdleBg)
            .border(borderWidth, theme.edge, shape)
            .semantics { contentDescription = refreshDesc }
            .clickable(enabled = !refreshing, role = Role.Button, onClick = onClick)
    ) {
        Icon(
            imageVector = Icons.Rounded.Refresh,
            contentDescription = null,
            tint = if (refreshing) theme.accent else theme.inkMain,
            modifier = Modifier
                .size(iconSize)
                .graphicsLayer { rotationZ = rotationDeg }
        )
    }
}
