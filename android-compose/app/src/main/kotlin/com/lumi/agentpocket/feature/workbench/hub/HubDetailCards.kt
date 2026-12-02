package com.lumi.agentpocket

import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.R
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class HubIssueFactState(val badgeLabel: String, @StringRes val badgeLabelRes: Int) {
    UNASSIGNED("待安排", R.string.hub_status_unassigned),
    ADVANCING("推进中", R.string.hub_status_advancing),
    PENDING_ACCEPTANCE(BacklogModels.PENDING_ACCEPTANCE_LABEL, R.string.hub_status_pending_acceptance),
    SHELVED("已搁置", R.string.hub_status_shelved),
    COMPLETED("已完成", R.string.hub_status_completed)
}

internal enum class HubCardPrimaryKind {
    JUMP_SESSION,
    HANDOFF_COORDINATOR,
    UPDATE_STATUS
}

internal enum class HubCardMenuKind {
    EDIT,
    HANDOFF_COORDINATOR,
    JUMP_ASSIGNEE_SESSION,
    JUMP_COORDINATOR_SESSION,
    STATUS_SHELVE,
    STATUS_RESOLVE,
    STATUS_REOPEN,
    IDEA_MARK_SHIPPED,
    IDEA_PROMOTE_TO_ISSUE
}

internal data class HubCardPrimarySpec(
    val kind: HubCardPrimaryKind,
    val label: String,
    val sessionId: String? = null,
    val nextStatus: String? = null,
    @StringRes val labelRes: Int = 0
)

internal data class HubCardMenuSpec(
    val kind: HubCardMenuKind,
    val label: String,
    val sessionId: String? = null,
    val nextStatus: String? = null,
    val accented: Boolean = false,
    val muted: Boolean = false,
    val liveTone: Boolean = false,
    @StringRes val labelRes: Int = 0
)

internal data class HubCardBadgeAction(
    val directJumpSessionId: String? = null,
    val directHandoff: Boolean = false,
    val menu: List<HubCardMenuSpec> = emptyList()
)

internal enum class HubAcceptance(val approvedStatus: String, val rejectedStatus: String) {
    Issue("closed", "open"), Idea("shipped", "planned")
}

internal data class HubCardActionPlan(
    val badgeLabel: String,
    val factState: HubIssueFactState? = null,
    val primary: HubCardPrimarySpec,
    val badgeAction: HubCardBadgeAction,
    val overflow: List<HubCardMenuSpec>,
    val acceptance: HubAcceptance? = null,
    @StringRes val badgeLabelRes: Int = 0
)

@Composable
internal fun HubCardActionPlan.localizedBadgeLabel(): String =
    if (badgeLabelRes != 0) stringResource(badgeLabelRes) else badgeLabel

@Composable
internal fun HubCardPrimarySpec.localizedLabel(): String =
    if (labelRes != 0) stringResource(labelRes) else label

@Composable
internal fun HubCardMenuSpec.localizedLabel(): String =
    if (labelRes != 0) stringResource(labelRes) else label

internal object HubCardActionPolicy {
    fun resolveIssueFactState(
        issue: BacklogModels.IssueItem,
        owner: BacklogModels.ResolvedAssignee?
    ): HubIssueFactState {
        val normalizedStatus = issue.status.trim().lowercase(Locale.ROOT)
        return when {
            normalizedStatus == "wontfix" -> HubIssueFactState.SHELVED
            normalizedStatus == "closed" -> HubIssueFactState.COMPLETED
            issue.isPendingAcceptance() -> HubIssueFactState.PENDING_ACCEPTANCE
            owner?.isWorking == true -> HubIssueFactState.ADVANCING
            BacklogModels.issueStageStep(issue).first == 2 -> HubIssueFactState.ADVANCING
            else -> HubIssueFactState.UNASSIGNED
        }
    }

    fun resolveIssueActions(
        issue: BacklogModels.IssueItem,
        owner: BacklogModels.ResolvedAssignee?
    ): HubCardActionPlan {
        val factState = resolveIssueFactState(issue, owner)
        val assigneeSid = issue.assigneeSessionId?.trim()?.takeIf { it.isNotEmpty() }
        val coordinatorSid = issue.coordinatorSessionId?.trim()?.takeIf { it.isNotEmpty() && it != assigneeSid }
        val activeSessionId = owner?.sessionId?.trim()?.takeIf { it.isNotEmpty() && owner.isWorking }
        val advancingSessionId = activeSessionId
            ?: owner?.sessionId?.trim()?.takeIf { it.isNotEmpty() }
            ?: assigneeSid

        return when (factState) {
            HubIssueFactState.UNASSIGNED -> {
                val primary = HubCardPrimarySpec(
                    kind = HubCardPrimaryKind.HANDOFF_COORDINATOR,
                    label = "交给统筹",
                    labelRes = R.string.hub_action_handoff
                )
                val badgeMenu = listOf(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.HANDOFF_COORDINATOR,
                        label = "交给统筹",
                        accented = true,
                        labelRes = R.string.hub_action_handoff
                    ),
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_SHELVE,
                        label = "先搁置",
                        nextStatus = "wontfix",
                        muted = true,
                        labelRes = R.string.hub_action_shelve_later
                    ),
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_RESOLVE,
                        label = "已自行解决",
                        nextStatus = "closed",
                        liveTone = true,
                        labelRes = R.string.hub_action_resolved_self
                    )
                )
                val overflow = buildList {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.EDIT, label = "编辑", labelRes = R.string.common_edit))
                    if (assigneeSid != null) {
                        add(
                            HubCardMenuSpec(
                                kind = HubCardMenuKind.JUMP_ASSIGNEE_SESSION,
                                label = "进入关联会话",
                                sessionId = assigneeSid,
                                accented = true,
                                labelRes = R.string.hub_action_open_linked_session
                            )
                        )
                    }
                    add(
                        HubCardMenuSpec(
                            kind = HubCardMenuKind.STATUS_RESOLVE,
                            label = "已自行解决",
                            nextStatus = "closed",
                            liveTone = true,
                            labelRes = R.string.hub_action_resolved_self
                        )
                    )
                    add(
                        HubCardMenuSpec(
                            kind = HubCardMenuKind.STATUS_SHELVE,
                            label = "先搁置",
                            nextStatus = "wontfix",
                            muted = true,
                            labelRes = R.string.hub_action_shelve_later
                        )
                    )
                }
                HubCardActionPlan(
                    badgeLabel = factState.badgeLabel,
                    factState = factState,
                    primary = primary,
                    badgeAction = HubCardBadgeAction(menu = badgeMenu),
                    overflow = overflow,
                    badgeLabelRes = factState.badgeLabelRes
                )
            }

            HubIssueFactState.ADVANCING -> {
                val primary = if (advancingSessionId != null) {
                    HubCardPrimarySpec(
                        kind = HubCardPrimaryKind.JUMP_SESSION,
                        label = "进入会话",
                        sessionId = advancingSessionId,
                        labelRes = R.string.hub_action_open_session
                    )
                } else {
                    HubCardPrimarySpec(
                        kind = HubCardPrimaryKind.HANDOFF_COORDINATOR,
                        label = "交给统筹",
                        labelRes = R.string.hub_action_handoff
                    )
                }
                val badgeAction = if (advancingSessionId != null) {
                    HubCardBadgeAction(directJumpSessionId = advancingSessionId)
                } else {
                    HubCardBadgeAction(directHandoff = true)
                }
                val overflow = buildList {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.EDIT, label = "编辑", labelRes = R.string.common_edit))
                    if (advancingSessionId != null) {
                        add(HubCardMenuSpec(kind = HubCardMenuKind.HANDOFF_COORDINATOR, label = "交给统筹", labelRes = R.string.hub_action_handoff))
                    }
                    if (coordinatorSid != null && coordinatorSid != advancingSessionId) {
                        add(
                            HubCardMenuSpec(
                                kind = HubCardMenuKind.JUMP_COORDINATOR_SESSION,
                                label = "进入统筹会话",
                                sessionId = coordinatorSid,
                                labelRes = R.string.hub_action_open_coord_session
                            )
                        )
                    }
                    add(
                        HubCardMenuSpec(
                            kind = HubCardMenuKind.STATUS_SHELVE,
                            label = "暂停搁置",
                            nextStatus = "wontfix",
                            muted = true,
                            labelRes = R.string.hub_action_pause_shelve
                        )
                    )
                }
                HubCardActionPlan(
                    badgeLabel = factState.badgeLabel,
                    factState = factState,
                    primary = primary,
                    badgeAction = badgeAction,
                    overflow = overflow,
                    badgeLabelRes = factState.badgeLabelRes
                )
            }

            HubIssueFactState.SHELVED -> {
                val primary = HubCardPrimarySpec(
                    kind = HubCardPrimaryKind.UPDATE_STATUS,
                    label = "恢复待办",
                    nextStatus = "open",
                    labelRes = R.string.hub_action_restore
                )
                val badgeMenu = listOf(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_REOPEN,
                        label = "恢复待办",
                        nextStatus = "open",
                        accented = true,
                        labelRes = R.string.hub_action_restore
                    ),
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.HANDOFF_COORDINATOR,
                        label = "交给统筹",
                        labelRes = R.string.hub_action_handoff
                    )
                )
                val overflow = buildList {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.EDIT, label = "编辑", labelRes = R.string.common_edit))
                    add(HubCardMenuSpec(kind = HubCardMenuKind.HANDOFF_COORDINATOR, label = "交给统筹", labelRes = R.string.hub_action_handoff))
                    if (assigneeSid != null) {
                        add(
                            HubCardMenuSpec(
                                kind = HubCardMenuKind.JUMP_ASSIGNEE_SESSION,
                                label = "进入关联会话",
                                sessionId = assigneeSid,
                                labelRes = R.string.hub_action_open_linked_session
                            )
                        )
                    }
                }
                HubCardActionPlan(
                    badgeLabel = factState.badgeLabel,
                    factState = factState,
                    primary = primary,
                    badgeAction = HubCardBadgeAction(menu = badgeMenu),
                    overflow = overflow,
                    badgeLabelRes = factState.badgeLabelRes
                )
            }

            HubIssueFactState.PENDING_ACCEPTANCE -> acceptancePlan(HubAcceptance.Issue, factState)

            HubIssueFactState.COMPLETED -> {
                val primary = HubCardPrimarySpec(
                    kind = HubCardPrimaryKind.UPDATE_STATUS,
                    label = "重新打开",
                    nextStatus = "open",
                    labelRes = R.string.hub_action_reopen
                )
                val badgeMenu = listOf(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_REOPEN,
                        label = "重新打开",
                        nextStatus = "open",
                        accented = true,
                        labelRes = R.string.hub_action_reopen
                    ),
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.HANDOFF_COORDINATOR,
                        label = "交给统筹",
                        labelRes = R.string.hub_action_handoff
                    )
                )
                val overflow = buildList {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.EDIT, label = "编辑", labelRes = R.string.common_edit))
                    add(HubCardMenuSpec(kind = HubCardMenuKind.HANDOFF_COORDINATOR, label = "交给统筹", labelRes = R.string.hub_action_handoff))
                    if (assigneeSid != null) {
                        add(
                            HubCardMenuSpec(
                                kind = HubCardMenuKind.JUMP_ASSIGNEE_SESSION,
                                label = "进入关联会话",
                                sessionId = assigneeSid,
                                labelRes = R.string.hub_action_open_linked_session
                            )
                        )
                    }
                }
                HubCardActionPlan(
                    badgeLabel = factState.badgeLabel,
                    factState = factState,
                    primary = primary,
                    badgeAction = HubCardBadgeAction(menu = badgeMenu),
                    overflow = overflow,
                    badgeLabelRes = factState.badgeLabelRes
                )
            }
        }
    }

    private fun acceptancePlan(acceptance: HubAcceptance, factState: HubIssueFactState? = null) =
        HubCardActionPlan(
            badgeLabel = BacklogModels.PENDING_ACCEPTANCE_LABEL,
            factState = factState,
            primary = HubCardPrimarySpec(HubCardPrimaryKind.UPDATE_STATUS, "验收通过", nextStatus = acceptance.approvedStatus, labelRes = R.string.hub_action_approve),
            badgeAction = HubCardBadgeAction(),
            overflow = listOf(HubCardMenuSpec(HubCardMenuKind.EDIT, "编辑", labelRes = R.string.common_edit)),
            acceptance = acceptance,
            badgeLabelRes = R.string.hub_status_pending_acceptance
        )

    fun resolveIdeaActions(idea: BacklogModels.IdeaItem): HubCardActionPlan {
        if (idea.isPendingAcceptance()) return acceptancePlan(HubAcceptance.Idea)
        val stage = BacklogModels.ideaSimpleStage(idea)
        val badgeLabel = stage?.label ?: "已搁置"
        val badgeLabelRes = when (stage) {
            BacklogModels.IdeaStage.Pending -> R.string.hub_idea_stage_pending
            BacklogModels.IdeaStage.Advancing -> R.string.hub_idea_stage_advancing
            BacklogModels.IdeaStage.Delivered -> R.string.hub_idea_stage_delivered
            null -> R.string.hub_status_shelved
        }
        val primary = HubCardPrimarySpec(
            kind = HubCardPrimaryKind.HANDOFF_COORDINATOR,
            label = "找统筹聊聊",
            labelRes = R.string.hub_action_discuss_idea
        )
        val isActive = idea.isActiveIdea()
        val badgeMenu = if (isActive) {
            buildList {
                add(HubCardMenuSpec(kind = HubCardMenuKind.HANDOFF_COORDINATOR, label = "找统筹聊聊", accented = true, labelRes = R.string.hub_action_discuss_idea))
                if (idea.promotedTo.isNullOrBlank()) {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.IDEA_PROMOTE_TO_ISSUE, label = "转为问题", labelRes = R.string.hub_action_promote_issue))
                }
                add(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.IDEA_MARK_SHIPPED,
                        label = "标为已落地",
                        nextStatus = "shipped",
                        liveTone = true,
                        labelRes = R.string.hub_action_mark_shipped
                    )
                )
                add(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_SHELVE,
                        label = "搁置",
                        nextStatus = "parked",
                        muted = true,
                        labelRes = R.string.hub_action_shelve
                    )
                )
            }
        } else {
            listOf(
                HubCardMenuSpec(
                    kind = HubCardMenuKind.STATUS_REOPEN,
                    label = "重新打开",
                    nextStatus = "inbox",
                    accented = true,
                    labelRes = R.string.hub_action_reopen
                ),
                HubCardMenuSpec(kind = HubCardMenuKind.HANDOFF_COORDINATOR, label = "找统筹聊聊", labelRes = R.string.hub_action_discuss_idea)
            )
        }
        val overflow = buildList {
            add(HubCardMenuSpec(kind = HubCardMenuKind.EDIT, label = "编辑", labelRes = R.string.common_edit))
            if (isActive) {
                if (idea.promotedTo.isNullOrBlank()) {
                    add(HubCardMenuSpec(kind = HubCardMenuKind.IDEA_PROMOTE_TO_ISSUE, label = "转为问题", labelRes = R.string.hub_action_promote_issue))
                }
                add(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.IDEA_MARK_SHIPPED,
                        label = "标为已落地",
                        nextStatus = "shipped",
                        liveTone = true,
                        labelRes = R.string.hub_action_mark_shipped
                    )
                )
                add(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_SHELVE,
                        label = "搁置",
                        nextStatus = "parked",
                        muted = true,
                        labelRes = R.string.hub_action_shelve
                    )
                )
            } else {
                add(
                    HubCardMenuSpec(
                        kind = HubCardMenuKind.STATUS_REOPEN,
                        label = "重新打开",
                        nextStatus = "inbox",
                        accented = true,
                        labelRes = R.string.hub_action_reopen
                    )
                )
            }
        }
        return HubCardActionPlan(
            badgeLabel = badgeLabel,
            factState = null,
            primary = primary,
            badgeAction = HubCardBadgeAction(menu = badgeMenu),
            overflow = overflow,
            badgeLabelRes = badgeLabelRes
        )
    }
}

@Composable
internal fun HubFilterRow(
    filters: List<Pair<String, String>>,
    filter: String,
    onFilterChange: (String) -> Unit,
    night: Boolean,
    inkMain: Color,
    accent: Color,
    glassEdge: Color,
    counts: Map<String, Int> = emptyMap(),
    tokens: AdaptiveSheetTokens = rememberAdaptiveSheetTokens(night, "mint")
) {
    val paper = tokens.paper
    val chipShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val idleBg = if (paper) tokens.cardBg else if (night) Color.White.copy(alpha = 0.045f) else Color.White.copy(alpha = 0.42f)
    val idleBorder = if (paper) tokens.edge else if (night) Color.White.copy(alpha = 0.10f) else inkMain.copy(alpha = 0.08f)
    val inkSub = if (paper) tokens.inkSub else inkMain.copy(alpha = 0.62f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        filters.forEach { (key, label) ->
            val selected = filter == key
            val tint = if (key == BacklogModels.PENDING_ACCEPTANCE) hubAcceptanceInk(night) else accent
            val text = if (key in counts) "$label ${counts[key] ?: 0}" else label
            val bg = if (selected) tint.copy(alpha = if (night) (if (paper) 0.20f else 0.22f) else (if (paper) 0.11f else 0.13f)) else idleBg
            val borderCol = if (selected) tint.copy(alpha = if (paper) 0.72f else if (night) 0.54f else 0.36f) else idleBorder
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(chipShape)
                    .background(bg)
                    .border(if (paper && selected) 1.dp else 0.8.dp, borderCol, chipShape)
                    .clickable { onFilterChange(key) }
                    .padding(horizontal = 11.dp, vertical = 6.dp)
            ) {
                Text(
                    text = text,
                    maxLines = 1,
                    softWrap = false,
                    fontSize = 11.5.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected || key == BacklogModels.PENDING_ACCEPTANCE) tint else inkSub
                )
            }
        }
    }
}

@Composable
internal fun HubStatusBadge(
    label: String,
    color: Color,
    accented: Boolean,
    theme: AdaptiveSheetTokens,
    night: Boolean,
    indicator: String? = null,
    onClick: (() -> Unit)? = null,
    menuItems: List<HubOverflowMenuItem> = emptyList()
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val hasMenu = menuItems.isNotEmpty()
    val interactive = hasMenu || onClick != null
    val resolvedIndicator = indicator ?: when {
        hasMenu -> "▾"
        onClick != null -> "↗"
        else -> null
    }
    val shape = if (theme.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    val bg = when {
        accented -> color.copy(alpha = if (night) 0.20f else 0.12f)
        theme.paper -> theme.insetBg
        else -> color.copy(alpha = if (night) 0.16f else 0.09f)
    }
    val borderMod = when {
        theme.paper && accented -> Modifier.border(0.65.dp, color.copy(alpha = if (night) 0.48f else 0.36f), shape)
        theme.paper -> Modifier.border(0.6.dp, theme.edge, shape)
        interactive -> Modifier.border(0.65.dp, color.copy(alpha = if (night) 0.36f else 0.24f), shape)
        else -> Modifier
    }
    val badgeDesc = if (hasMenu) {
        stringResource(R.string.hub_cd_badge_menu, label)
    } else {
        stringResource(R.string.hub_cd_badge_jump, label)
    }
    Box {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.5.dp),
            modifier = Modifier
                .clip(shape)
                .background(bg)
                .then(borderMod)
                .then(
                    if (interactive) {
                        Modifier
                            .semantics {
                                contentDescription = badgeDesc
                            }
                            .clickable {
                                if (hasMenu) menuExpanded = true else onClick?.invoke()
                            }
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = if (interactive) 7.dp else 6.dp, vertical = if (interactive) 2.dp else 1.5.dp)
        ) {
            Text(
                text = label,
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
                softWrap = false
            )
            if (!resolvedIndicator.isNullOrBlank()) {
                Text(
                    text = resolvedIndicator,
                    fontSize = 9.sp,
                    lineHeight = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = color.copy(alpha = 0.85f),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        if (hasMenu) {
            AdaptiveDropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                night = night,
                paper = theme.paper,
                accentOverride = theme.accent,
                minWidth = 148.dp,
                maxWidth = 208.dp
            ) {
                menuItems.forEach { item ->
                    AdaptiveDropdownMenuItem(
                        label = item.label,
                        tint = item.tint,
                        emphasized = item.bold,
                        onClick = {
                            menuExpanded = false
                            item.onClick()
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HubDetailCard(
    id: String,
    title: String,
    status: String,
    dot: Color,
    theme: AdaptiveSheetTokens,
    night: Boolean = false,
    statusColor: Color = theme.inkSub,
    statusAccented: Boolean = false,
    statusOnClick: (() -> Unit)? = null,
    statusMenuItems: List<HubOverflowMenuItem> = emptyList(),
    position: HubGroupPosition = HubGroupPosition.IN_CONTAINER,
    hideSubtitleWhenExpanded: Boolean = false,
    hasDetails: Boolean = true,
    onQuickEdit: (() -> Unit)? = null,
    controlledExpanded: Boolean? = null,
    onExpandedChange: (Boolean) -> Unit = {},
    subtitle: @Composable () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null,
    acceptanceActions: (@Composable () -> Unit)? = null,
    details: @Composable ColumnScope.() -> Unit
) {
    var localExpanded by rememberSaveable(id) { mutableStateOf(false) }
    val expanded = controlledExpanded ?: localExpanded
    val toggle = {
        if (controlledExpanded == null) localExpanded = !expanded
        onExpandedChange(!expanded)
    }
    val haptic = LocalHapticFeedback.current
    val expandedWash = when {
        theme.paper -> JournalPaper.noteHighlight(night).copy(alpha = if (night) 0.56f else 0.72f)
        night -> theme.accent.copy(alpha = 0.095f)
        else -> theme.accent.copy(alpha = 0.055f)
    }
    val rowBg by animateColorAsState(if (expanded) expandedWash else Color.Transparent, tween(200), label = "hub_row_expand_bg")
    val accentRailAlpha by animateFloatAsState(if (expanded) 0.85f else 0f, tween(200), label = "hub_row_expand_rail")
    val railColor = if (theme.paper) JournalPaper.margin(night) else theme.accent
    val clickToggleLabel = stringResource(if (expanded) R.string.hub_cd_collapse_details else R.string.hub_cd_expand_details)
    val longClickEditLabel = stringResource(R.string.common_edit)
    val stateDesc = stringResource(if (expanded) R.string.hub_state_expanded else R.string.hub_state_collapsed)
    val rowTapModifier = if (onQuickEdit != null) {
        // Omit onDoubleClick so single tap fires immediately at 0ms without Android's ~300ms double-tap wait.
        Modifier.combinedClickable(
            onClickLabel = clickToggleLabel,
            onLongClickLabel = longClickEditLabel,
            onClick = toggle,
            onLongClick = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onQuickEdit()
            }
        )
    } else {
        Modifier.clickable(
            onClickLabel = clickToggleLabel,
            onClick = toggle
        )
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .hubGroupedRowSurface(position = position, night = night, theme = theme)
            .background(rowBg)
            .drawBehind {
                if (accentRailAlpha > 0.01f) {
                    val railW = 2.5.dp.toPx()
                    val vPad = (if (theme.paper) 10.dp else 16.dp).toPx().coerceAtMost(size.height * 0.28f)
                    drawRoundRect(railColor.copy(alpha = accentRailAlpha), Offset(1.dp.toPx(), vPad), Size(railW, (size.height - vPad * 2f).coerceAtLeast(0f)), CornerRadius(railW, railW))
                }
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(rowTapModifier)
                .semantics { stateDescription = stateDesc }
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Box(Modifier.width(16.dp).padding(top = 6.dp), contentAlignment = Alignment.TopStart) {
                Box(Modifier.size(6.5.dp).clip(CircleShape).background(dot))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f).animateContentSize(tween(200)),
                        maxLines = if (expanded) Int.MAX_VALUE else 2,
                        overflow = TextOverflow.Ellipsis,
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.Medium,
                        color = theme.inkMain
                    )
                    Box(modifier = Modifier.padding(top = 1.dp)) {
                        HubStatusBadge(
                            label = status,
                            color = statusColor,
                            accented = statusAccented,
                            theme = theme,
                            night = night,
                            onClick = statusOnClick,
                            menuItems = statusMenuItems
                        )
                    }
                }
                AnimatedVisibility(
                    visible = !expanded || !hideSubtitleWhenExpanded,
                    enter = fadeIn(tween(140)) + expandVertically(tween(170)),
                    exit = fadeOut(tween(100)) + shrinkVertically(tween(150))
                ) { subtitle() }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier.padding(top = 3.dp),
                contentAlignment = Alignment.TopCenter
            ) {
                HubDisclosureArrow(expanded, theme.inkSub.copy(alpha = if (expanded) 0.68f else 0.42f), size = 13.dp)
            }
        }
        if (acceptanceActions != null) {
            Box(Modifier.fillMaxWidth().padding(start = 30.dp, end = 14.dp, bottom = 6.dp)) {
                acceptanceActions()
            }
        }
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(170)) + expandVertically(tween(220), expandFrom = Alignment.Top),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(190), shrinkTowards = Alignment.Top)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(start = 30.dp, end = 14.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasDetails) {
                    HorizontalDivider(thickness = 0.5.dp, color = hubDividerColor(night, theme))
                    details()
                }
                if (actions != null) {
                    HorizontalDivider(
                        modifier = Modifier.padding(top = if (hasDetails) 2.dp else 0.dp),
                        thickness = 0.5.dp,
                        color = hubDividerColor(night, theme)
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        content = actions
                    )
                }
            }
        }
    }
}

@Composable
internal fun HubBody(text: String, theme: AdaptiveSheetTokens) {
    if (text.isNotBlank()) SelectionContainer {
        Text(text, fontSize = 12.5.sp, lineHeight = 19.5.sp, color = theme.inkMain.copy(alpha = 0.88f))
    }
}

@Composable
internal fun HubMetadata(labels: List<String>, theme: AdaptiveSheetTokens, night: Boolean) {
    val visible = labels.map { it.trim() }.filter { it.isNotEmpty() }
    if (visible.isEmpty()) return
    val mutedColor = theme.inkSub.copy(alpha = if (night) 0.76f else 0.80f)
    val sepColor = theme.inkSub.copy(alpha = 0.44f)
    val metaText = buildAnnotatedString {
        visible.forEachIndexed { idx, item ->
            if (idx > 0) {
                withStyle(SpanStyle(color = sepColor)) { append(" · ") }
            }
            val itemColor = if (item.equals("P0", ignoreCase = true)) DreamColors.Danger else mutedColor
            val itemWeight = if (item.equals("P0", ignoreCase = true)) FontWeight.SemiBold else FontWeight.Normal
            withStyle(SpanStyle(color = itemColor, fontWeight = itemWeight)) {
                append(item)
            }
        }
    }
    Text(
        text = metaText,
        fontSize = 11.sp,
        lineHeight = 15.5.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis
    )
}

@Composable
internal fun HubAttachmentStrip(
    attRefs: List<BacklogModels.ParsedAttachmentRef>,
    store: PocketStore,
    night: Boolean,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onPreviewAttachment: (SharedAttachment) -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, "mint")
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        attRefs.forEach { ref ->
            key(ref.serverId) {
                BacklogAttachmentThumbTile(ref, store, night, tokens, inkSub, accent, glassEdge) {
                    onPreviewAttachment(SharedAttachment(ref.name, "/api/attachments/${ref.serverId}", BacklogModels.guessMimeTypeFromName(ref.name, ref.isImage)))
                }
            }
        }
    }
}

@Composable
private fun BacklogAttachmentThumbTile(
    ref: BacklogModels.ParsedAttachmentRef,
    store: PocketStore,
    night: Boolean,
    tokens: AdaptiveSheetTokens,
    inkSub: Color,
    accent: Color,
    glassEdge: Color,
    onClick: () -> Unit
) {
    val ctx = LocalContext.current
    val tileShape = if (tokens.paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(12.dp)
    val thumbUrl = "/api/attachments/${ref.serverId}?thumb=1"
    var bmp by remember(ref.serverId, ref.isImage) {
        mutableStateOf<Bitmap?>(if (ref.isImage) PocketAttachmentClient.getCachedBitmap(thumbUrl, 220) else null)
    }
    LaunchedEffect(ref.serverId, ref.isImage) {
        if (ref.isImage && bmp == null) {
            bmp = withContext(Dispatchers.IO) { runCatching { PocketAttachmentClient.fetchBitmap(ctx, store, thumbUrl, 220) }.getOrNull() }
        }
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(width = if (ref.isImage) 64.dp else 92.dp, height = 64.dp)
            .clip(tileShape)
            .background(if (tokens.paper) JournalPaper.note(night) else tokens.insetBg)
            .border(0.8.dp, glassEdge, tileShape)
            .clickable(onClick = onClick)
    ) {
        val loaded = bmp
        if (loaded != null) {
            Image(loaded.asImageBitmap(), stringResource(R.string.hub_cd_attachment_image, ref.name), contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp)) {
                Text(stringResource(if (ref.isImage) R.string.hub_attachment_kind_image else R.string.hub_attachment_kind_file), fontSize = 10.sp, fontWeight = FontWeight.Bold, color = accent)
                Text(ref.name.ifBlank { ref.serverId.takeLast(6) }, fontSize = 8.5.sp, color = inkSub, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun HubTagPill(
    label: String,
    color: Color,
    night: Boolean,
    monospace: Boolean = false,
    tokens: AdaptiveSheetTokens = rememberAdaptiveSheetTokens(night, "mint")
) {
    val shape = if (tokens.paper) RoundedCornerShape(4.dp) else ContinuousCapsule
    Box(
        modifier = Modifier
            .clip(shape)
            .background(color.copy(alpha = if (night) 0.18f else 0.11f))
            .border(0.65.dp, color.copy(alpha = if (night) 0.38f else 0.28f), shape)
            .padding(horizontal = 6.5.dp, vertical = 2.dp)
    ) {
        Text(
            text = label,
            fontSize = 9.5.sp,
            fontFamily = if (monospace) FontFamily.Monospace else FontFamily.Default,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            softWrap = false
        )
    }
}

internal fun hubAcceptanceInk(night: Boolean): Color =
    if (night) Color(0xFFFFCD83) else Color(0xFF75420E)

@Composable
internal fun HubAcceptanceActions(acceptance: HubAcceptance, theme: AdaptiveSheetTokens, night: Boolean, onUpdate: (String) -> Unit) {
    val amber = hubAcceptanceInk(night)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        HubActionChip(stringResource(R.string.hub_action_approve), amber, night, primary = true, minHeight = 40.dp,
            onColor = if (night) Color(0xFF301B07) else Color.White, tokens = theme) { onUpdate(acceptance.approvedStatus) }
        HubActionChip(stringResource(R.string.hub_action_reject), theme.inkMain, night, minHeight = 40.dp, tokens = theme) { onUpdate(acceptance.rejectedStatus) }
    }
}

@Composable
internal fun HubActionChip(
    label: String,
    color: Color,
    night: Boolean,
    primary: Boolean = false,
    minHeight: androidx.compose.ui.unit.Dp = 27.dp,
    onColor: Color = Color.White,
    tokens: AdaptiveSheetTokens = rememberAdaptiveSheetTokens(night, "mint"),
    onClick: () -> Unit
) {
    val paper = tokens.paper
    val shape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val bg = when {
        primary -> color
        paper -> tokens.cardBg
        night -> Color.White.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.66f)
    }
    val border = when {
        primary -> color
        paper -> tokens.edge
        night -> Color.White.copy(alpha = 0.14f)
        else -> color.copy(alpha = 0.18f)
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .heightIn(min = minHeight)
            .clip(shape)
            .background(bg)
            .border(if (paper) 0.9.dp else 0.75.dp, border, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 11.dp, vertical = 5.5.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            lineHeight = 14.sp,
            fontWeight = if (primary) FontWeight.SemiBold else FontWeight.Medium,
            color = if (primary) onColor else color,
            maxLines = 1,
            softWrap = false
        )
    }
}

internal data class HubOverflowMenuItem(
    val label: String,
    val tint: Color? = null,
    val bold: Boolean = false,
    val onClick: () -> Unit
)

@Composable
internal fun HubCardOverflowMenuButton(
    items: List<HubOverflowMenuItem>,
    night: Boolean,
    theme: AdaptiveSheetTokens
) {
    if (items.isEmpty()) return
    var expanded by remember { mutableStateOf(false) }
    val shape = if (theme.paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val bg = when {
        theme.paper -> theme.cardBg
        night -> Color.White.copy(alpha = 0.06f)
        else -> Color.White.copy(alpha = 0.66f)
    }
    val border = when {
        theme.paper -> theme.edge
        night -> Color.White.copy(alpha = 0.14f)
        else -> theme.inkMain.copy(alpha = 0.14f)
    }
    val moreActionsDesc = stringResource(R.string.hub_cd_more_actions)
    Box {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .heightIn(min = 27.dp)
                .widthIn(min = 34.dp)
                .clip(shape)
                .background(bg)
                .border(if (theme.paper) 0.9.dp else 0.75.dp, border, shape)
                .semantics { contentDescription = moreActionsDesc }
                .clickable { expanded = true }
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.MoreVert,
                contentDescription = null,
                tint = theme.inkMain.copy(alpha = 0.78f),
                modifier = Modifier.size(16.dp).rotate(90f)
            )
        }
        AdaptiveDropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            night = night,
            paper = theme.paper,
            accentOverride = theme.accent,
            minWidth = 156.dp,
            maxWidth = 216.dp
        ) {
            items.forEach { item ->
                AdaptiveDropdownMenuItem(
                    label = item.label,
                    tint = item.tint,
                    emphasized = item.bold,
                    onClick = {
                        expanded = false
                        item.onClick()
                    }
                )
            }
        }
    }
}

@Composable
internal fun HubEmptyCard(title: String, subtitle: String, actionLabel: String?, night: Boolean, inkMain: Color, inkSub: Color, accent: Color, onAction: () -> Unit) {
    val tokens = rememberAdaptiveSheetTokens(night, "mint")
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .adaptiveThemeCard(night = night, glassShape = ContinuousRoundedRectangle(18.dp), paperCorner = 6.dp, stackedShadow = true)
            .padding(18.dp)
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, fontSize = 14.sp, fontFamily = if (tokens.paper) FontFamily.Serif else FontFamily.Default, fontWeight = FontWeight.Bold, color = inkMain)
            Text(subtitle, fontSize = 12.sp, color = inkSub, lineHeight = 18.sp)
            if (actionLabel != null) HubActionChip(actionLabel, accent, night, tokens = tokens, onClick = onAction)
        }
    }
}
