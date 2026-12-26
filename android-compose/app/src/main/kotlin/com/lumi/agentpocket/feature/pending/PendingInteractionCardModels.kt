package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure JVM-testable UI models, state projectors, draft-edit helpers, and dual-skin surface
 * specifications for cross-platform pending interactions (ISS-222).
 *
 * Strictly zero Compose runtime, zero skin CompositionLocal reads, zero `GlassProbe` hits.
 */
internal enum class PendingCardPhase {
    LOADING_DETAIL,
    INTERACTIVE,
    SUBMITTING,
    RETRYABLE_FAILURE,
    CONFLICT,
    READ_ONLY
}

internal enum class PendingDecisionTone {
    PRIMARY,
    ACCENT,
    PERSISTENT,
    DANGER
}

internal enum class PendingSurfaceKind {
    PAPER_STATIONERY,
    LIQUID_GLASS
}

internal data class PendingInteractionSurfaceSpec(
    val paper: Boolean,
    val surfaceKind: PendingSurfaceKind,
    val night: Boolean,
    val palette: String,
    val cardCornerDp: Float,
    val optionCornerDp: Float,
    val buttonCornerDp: Float,
    val cardGlassTier: GlassMaterialTier?,
    val homeBannerGlassTier: GlassMaterialTier?,
    val optionGlassTier: GlassMaterialTier?,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val sealAccent: Color,
    val danger: Color,
    val warn: Color,
    val cardFill: Color,
    val cardBorder: Color,
    val optionFill: Color,
    val optionSelectedFill: Color,
    val optionBorder: Color,
    val optionSelectedBorder: Color,
    val inputFill: Color,
    val inputFocusedBorder: Color,
    val primaryButtonFill: Color,
    val primaryButtonContent: Color,
    val disabledButtonFill: Color,
    val disabledButtonContent: Color,
    val usesSerifTitle: Boolean
)

internal fun resolvePendingInteractionSurfaceSpec(
    tokens: UiSkinTokens
): PendingInteractionSurfaceSpec {
    val night = tokens.night
    val palette = tokens.palette
    return if (!tokens.capabilities.floatingChrome) {
        val noteFill = lerp(tokens.colors.cardBg, tokens.colors.warn, if (night) 0.10f else 0.08f)
        val noteSelected = lerp(noteFill, tokens.colors.accent, if (night) 0.14f else 0.10f)
        val noteEdge = lerp(tokens.colors.divider, tokens.colors.warn, 0.18f)
        PendingInteractionSurfaceSpec(
            paper = true,
            surfaceKind = PendingSurfaceKind.PAPER_STATIONERY,
            night = night,
            palette = palette,
            cardCornerDp = 8f,
            optionCornerDp = 6f,
            buttonCornerDp = 6f,
            cardGlassTier = null,
            homeBannerGlassTier = null,
            optionGlassTier = null,
            inkPrimary = tokens.colors.inkPrimary,
            inkSecondary = tokens.colors.inkSecondary,
            accent = tokens.colors.accent,
            sealAccent = tokens.colors.sealAccent,
            danger = tokens.colors.danger,
            warn = tokens.colors.warn,
            cardFill = tokens.colors.cardBg,
            cardBorder = tokens.colors.sealAccent.copy(alpha = if (night) 0.56f else 0.48f),
            optionFill = noteFill,
            optionSelectedFill = noteSelected,
            optionBorder = noteEdge.copy(alpha = if (night) 0.72f else 0.80f),
            optionSelectedBorder = tokens.colors.accent,
            inputFill = tokens.colors.insetBg,
            inputFocusedBorder = tokens.colors.accent,
            primaryButtonFill = tokens.colors.sealAccent,
            primaryButtonContent = tokens.colors.onAccent,
            disabledButtonFill = tokens.colors.insetBg,
            disabledButtonContent = tokens.colors.inkSecondary.copy(alpha = 0.65f),
            usesSerifTitle = true
        )
    } else {
        val ink = tokens.colors.inkPrimary
        val sub = tokens.colors.inkSecondary
        val accent = tokens.colors.accent
        val inlaySpec = resolveGlassMaterialSpec(
            tier = GlassMaterialTier.INLAY_CONTROL,
            night = night,
            palette = palette
        )
        val cardCore = if (night) {
            lerp(Color(0xFF0A1222), accent, 0.12f).copy(alpha = 0.82f)
        } else {
            lerp(Color.White, accent, 0.055f).copy(alpha = 0.78f)
        }
        val cardBorder = if (night) Color.White.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.84f)
        val optionBorder = if (night) Color.White.copy(alpha = 0.14f) else ink.copy(alpha = 0.11f)
        val optionSelectedBorder = accent.copy(alpha = if (night) 0.78f else 0.72f)
        val buttonFill = if (night) {
            lerp(accent, Color(0xFF0B1324), 0.18f)
        } else {
            accent
        }
        val buttonContent = if (night) Color(0xFF04101A) else Color.White
        val disabledFill = if (night) Color.White.copy(alpha = 0.07f) else ink.copy(alpha = 0.06f)

        PendingInteractionSurfaceSpec(
            paper = false,
            surfaceKind = PendingSurfaceKind.LIQUID_GLASS,
            night = night,
            palette = palette,
            cardCornerDp = 22f,
            optionCornerDp = 14f,
            buttonCornerDp = 999f,
            cardGlassTier = GlassMaterialTier.FLOATING_GEM,
            homeBannerGlassTier = GlassMaterialTier.CONTENT_CARD,
            optionGlassTier = GlassMaterialTier.INLAY_CONTROL,
            inkPrimary = ink,
            inkSecondary = sub,
            accent = accent,
            sealAccent = accent,
            danger = tokens.colors.danger,
            warn = tokens.colors.warn,
            cardFill = cardCore,
            cardBorder = cardBorder,
            optionFill = inlaySpec.inlayFill,
            optionSelectedFill = inlaySpec.inlayActiveFill,
            optionBorder = optionBorder,
            optionSelectedBorder = optionSelectedBorder,
            inputFill = if (night) Color.White.copy(alpha = 0.065f) else Color.White.copy(alpha = 0.56f),
            inputFocusedBorder = optionSelectedBorder,
            primaryButtonFill = buttonFill,
            primaryButtonContent = buttonContent,
            disabledButtonFill = disabledFill,
            disabledButtonContent = sub.copy(alpha = 0.58f),
            usesSerifTitle = false
        )
    }
}

internal fun resolvePendingInteractionSurfaceSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): PendingInteractionSurfaceSpec = resolvePendingInteractionSurfaceSpec(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    )
)

internal data class FocusedPendingCard(
    val card: PendingInteraction,
    val index: Int,
    val total: Int
)

internal fun resolveFocusedPendingCard(
    items: List<PendingInteraction>,
    preferredInteractionId: String?
): FocusedPendingCard? {
    if (items.isEmpty()) return null
    val idx = preferredInteractionId?.let { id -> items.indexOfFirst { it.interactionId == id } }
        ?.takeIf { it >= 0 } ?: 0
    return FocusedPendingCard(card = items[idx], index = idx, total = items.size)
}

internal data class PendingCardStatusModel(
    val phase: PendingCardPhase,
    val canEdit: Boolean,
    val canSubmit: Boolean,
    val statusLine: String?,
    val isWarning: Boolean = false,
    val isError: Boolean = false,
    val isReconciling: Boolean = false,
    val operationId: String? = null,
    val canCheckReceipt: Boolean = false,
    val canRetry: Boolean = false,
    val canReopenConflict: Boolean = false,
    @StringRes val statusLineRes: Int? = null,
    val statusLineArg: String? = null
)

internal fun resolvePendingCardStatus(
    state: PendingInteractionsState,
    card: PendingInteraction
): PendingCardStatusModel {
    val id = card.interactionId
    val op = state.data.operations[id]
    val outcome = state.outcomes[id]
    val hasDetail = card.approval != null || card.question != null
    val writable = state.writable(card)
    val canSubmit = state.canSubmit(card)

    if (op != null) {
        if (op.conflict || outcome?.code == "OPERATION_CONFLICT") {
            return PendingCardStatusModel(
                phase = PendingCardPhase.CONFLICT,
                canEdit = false,
                canSubmit = false,
                statusLine = "Prompt changed or operation conflicted. Refresh and confirm again.",
                isError = true,
                operationId = op.operationId,
                canReopenConflict = true,
                statusLineRes = R.string.chat_pending_status_conflict
            )
        }
        if (outcome?.code == "OPERATION_NOT_FOUND") {
            return PendingCardStatusModel(
                phase = PendingCardPhase.RETRYABLE_FAILURE,
                canEdit = false,
                canSubmit = false,
                statusLine = "Previous submission did not reach gateway. Check and retry.",
                isWarning = true,
                operationId = op.operationId,
                canRetry = true,
                statusLineRes = R.string.chat_pending_status_not_found
            )
        }
        val (submittingCopy, submittingRes) = when (outcome?.code) {
            "RECONCILING" -> "Delivered, waiting for desktop confirmation…" to R.string.chat_pending_status_reconciling
            "RECEIPT_UNKNOWN" -> "Network hiccup, checking submission receipt…" to R.string.chat_pending_status_receipt_unknown
            else -> "Submitting confirmation…" to R.string.chat_pending_status_submitting
        }
        return PendingCardStatusModel(
            phase = PendingCardPhase.SUBMITTING,
            canEdit = false,
            canSubmit = false,
            statusLine = submittingCopy,
            isWarning = outcome?.code == "RECEIPT_UNKNOWN",
            isReconciling = outcome?.code == "RECONCILING",
            operationId = op.operationId,
            canCheckReceipt = outcome?.code in setOf("RECONCILING", "RECEIPT_UNKNOWN"),
            statusLineRes = submittingRes
        )
    }

    if (!hasDetail) {
        return if (state.ready) {
            PendingCardStatusModel(
                phase = PendingCardPhase.LOADING_DETAIL,
                canEdit = false,
                canSubmit = false,
                statusLine = "Loading details…",
                statusLineRes = R.string.chat_pending_status_loading_detail
            )
        } else {
            PendingCardStatusModel(
                phase = PendingCardPhase.READ_ONLY,
                canEdit = false,
                canSubmit = false,
                statusLine = resolvePendingOfflineCopy(state.issue),
                isWarning = true,
                statusLineRes = resolvePendingOfflineCopyRes(state.issue)
            )
        }
    }

    if (!writable) {
        val access = state.access[card.platform to card.kind]
        val availExtra = card.availability.takeIf { it.isNotBlank() && it != "available" }
        val reason = when {
            !state.ready -> resolvePendingOfflineCopy(state.issue)
            card.state != "pending" -> "This request has ended"
            access == null || !access.answer -> "只读 (Read-only: desktop bridge has not enabled mobile reply)"
            !card.canAnswer || card.availability != "available" ->
                "Cannot answer right now${availExtra?.let { " ($it)" }.orEmpty()}"
            !card.detailSupported -> "Contains sensitive or unsupported fields; please handle on desktop"
            else -> "Cannot submit right now"
        }
        val (reasonRes, reasonArg) = when {
            !state.ready -> resolvePendingOfflineCopyRes(state.issue) to null
            card.state != "pending" -> R.string.chat_pending_readonly_ended to null
            access == null || !access.answer -> R.string.chat_pending_readonly_no_answer to null
            !card.canAnswer || card.availability != "available" ->
                if (availExtra != null) R.string.chat_pending_readonly_unavailable_with_reason to availExtra
                else R.string.chat_pending_readonly_unavailable to null
            !card.detailSupported -> R.string.chat_pending_readonly_unsupported_detail to null
            else -> R.string.chat_pending_readonly_generic to null
        }
        return PendingCardStatusModel(
            phase = PendingCardPhase.READ_ONLY,
            canEdit = false,
            canSubmit = false,
            statusLine = reason,
            isWarning = true,
            statusLineRes = reasonRes,
            statusLineArg = reasonArg
        )
    }

    val outcomeCopy = when (outcome?.code) {
        "INVALID_ANSWER" -> Triple("Selection does not match validation rules; adjust and submit again", true, R.string.chat_pending_err_invalid_answer)
        "NATIVE_REJECTED" -> Triple("Desktop rejected this answer; review and choose again", true, R.string.chat_pending_err_native_rejected)
        "BODY_TOO_LARGE" -> Triple("Input exceeds 16KB limit; shorten before submitting", true, R.string.chat_pending_err_body_too_large)
        "INTERACTION_CHANGED" -> Triple("Desktop prompt updated; review latest options", false, R.string.chat_pending_warn_changed)
        "INTERACTION_UNAVAILABLE", "INTERACTION_IN_FLIGHT" -> Triple("Desktop is busy or unavailable; retry shortly", false, R.string.chat_pending_warn_unavailable)
        else -> null
    }
    return PendingCardStatusModel(
        phase = PendingCardPhase.INTERACTIVE,
        canEdit = true,
        canSubmit = canSubmit,
        statusLine = outcomeCopy?.first,
        isWarning = outcomeCopy != null && !outcomeCopy.second,
        isError = outcomeCopy?.second == true,
        statusLineRes = outcomeCopy?.third
    )
}

internal fun resolvePendingOfflineCopy(issue: String?): String = when (issue) {
    "SYNCING" -> "Syncing pending status…"
    "RECONNECTING" -> "Reconnecting; cannot submit yet"
    else -> "Offline or pending channel unavailable (view only)"
}

@StringRes
internal fun resolvePendingOfflineCopyRes(issue: String?): Int = when (issue) {
    "SYNCING" -> R.string.chat_pending_offline_syncing
    "RECONNECTING" -> R.string.chat_pending_offline_reconnecting
    else -> R.string.chat_pending_offline_view_only
}

internal data class PendingDecisionDisplayItem(
    val id: String,
    val label: String,
    val scopeLabel: String?,
    val tone: PendingDecisionTone,
    val selected: Boolean
)

internal data class PendingApprovalPresentation(
    val subject: String,
    val reason: String,
    val command: String?,
    val cwd: String?,
    val changes: List<PendingFileChange>,
    val hasExpandableDetail: Boolean,
    val hasUnreviewableChanges: Boolean,
    val decisions: List<PendingDecisionDisplayItem>,
    val selectedDecisionId: String?,
    val confirmButtonLabel: String,
    val confirmIsDanger: Boolean,
    @StringRes val confirmButtonLabelRes: Int = R.string.chat_pending_confirm_submit
)

internal fun buildPendingApprovalPresentation(
    card: PendingInteraction,
    draft: PendingDraft?,
    activeOperationRevision: Long? = null
): PendingApprovalPresentation? {
    val approval = card.approval ?: return null
    val selectedId = draft?.takeIf {
        it.revision == card.revision || (activeOperationRevision != null && it.revision == activeOperationRevision)
    }?.decision
    val offered = card.decisions
    val items = offered.map { decision ->
        PendingDecisionDisplayItem(
            id = decision.id,
            label = decision.label,
            scopeLabel = decision.scopeLabel?.trim()?.takeIf { it.isNotEmpty() },
            tone = when (decision.id) {
                "allow_once" -> PendingDecisionTone.PRIMARY
                "allow_session" -> PendingDecisionTone.ACCENT
                "allow_always" -> PendingDecisionTone.PERSISTENT
                "deny" -> PendingDecisionTone.DANGER
                else -> PendingDecisionTone.ACCENT
            },
            selected = decision.id == selectedId
        )
    }
    val command = approval.command?.trim()?.takeIf { it.isNotEmpty() }
    val cwd = approval.cwd?.trim()?.takeIf { it.isNotEmpty() }
    val changes = approval.changes.orEmpty()
    val hasUnreviewable = (approval.preview != null && approval.preview != "complete") ||
        changes.any { !it.reviewable }
    val (confirmLabel, confirmRes) = when (selectedId) {
        "deny" -> "Confirm deny" to R.string.chat_pending_confirm_deny
        "allow_once" -> "Confirm allow once" to R.string.chat_pending_confirm_allow_once
        "allow_session" -> "Confirm allow for session" to R.string.chat_pending_confirm_allow_session
        "allow_always" -> "确认始终允许" to R.string.chat_pending_confirm_allow_always
        else -> "Confirm submit" to R.string.chat_pending_confirm_submit
    }
    return PendingApprovalPresentation(
        subject = approval.subject,
        reason = approval.reason,
        command = command,
        cwd = cwd,
        changes = changes,
        hasExpandableDetail = command != null || cwd != null || changes.isNotEmpty(),
        hasUnreviewableChanges = hasUnreviewable,
        decisions = items,
        selectedDecisionId = selectedId,
        confirmButtonLabel = confirmLabel,
        confirmIsDanger = selectedId == "deny",
        confirmButtonLabelRes = confirmRes
    )
}

internal fun pendingChangeKindLabel(kind: PendingChangeKind?): String = when (kind?.type) {
    "add" -> "Add"
    "update" -> if (!kind.movePath.isNullOrBlank()) "移动/修改" else "Update"
    "delete" -> "Delete"
    null, "" -> "Change"
    else -> "Unknown(${kind.type})"
}

internal fun pendingChangeKindLabelRes(kind: PendingChangeKind?): Pair<Int, String?> = when (kind?.type) {
    "add" -> R.string.chat_pending_change_add to null
    "update" -> (if (!kind.movePath.isNullOrBlank()) R.string.chat_pending_change_move_update else R.string.chat_pending_change_update) to null
    "delete" -> R.string.common_delete to null
    null, "" -> R.string.chat_pending_change_generic to null
    else -> R.string.chat_pending_change_unknown to kind.type
}

internal data class PendingQuestionTextInputSpec(
    val visible: Boolean,
    val required: Boolean,
    val mutuallyExclusiveWithOptions: Boolean,
    val placeholder: String,
    val helperHint: String?,
    @StringRes val placeholderRes: Int? = null,
    @StringRes val helperHintRes: Int? = null
)

internal fun resolveQuestionTextInputSpec(question: PendingQuestion): PendingQuestionTextInputSpec {
    if (question.textPolicy == "none" && question.mode != "text") {
        return PendingQuestionTextInputSpec(
            visible = false,
            required = false,
            mutuallyExclusiveWithOptions = false,
            placeholder = "",
            helperHint = null
        )
    }
    return when {
        question.mode == "text" || question.textPolicy == "required" -> PendingQuestionTextInputSpec(
            visible = true,
            required = true,
            mutuallyExclusiveWithOptions = false,
            placeholder = "Enter your thoughts or answer…",
            helperHint = "Text explanation required",
            placeholderRes = R.string.chat_pending_input_placeholder_required,
            helperHintRes = R.string.chat_pending_input_hint_required
        )
        question.textPolicy == "alternative" -> PendingQuestionTextInputSpec(
            visible = true,
            required = false,
            mutuallyExclusiveWithOptions = true,
            placeholder = "Or enter your own answer…",
            helperHint = "Typing here replaces the option above",
            placeholderRes = R.string.chat_pending_input_placeholder_alt,
            helperHintRes = R.string.chat_pending_input_hint_alt
        )
        else -> PendingQuestionTextInputSpec(
            visible = true,
            required = false,
            mutuallyExclusiveWithOptions = false,
            placeholder = "Add notes or comments…",
            helperHint = null,
            placeholderRes = R.string.chat_pending_input_placeholder_supplement,
            helperHintRes = null
        )
    }
}

internal data class PendingOptionTogglePlan(
    val nextOptionIds: List<String>,
    val clearCustomText: Boolean
)

internal fun computeOptionTogglePlan(
    question: PendingQuestion,
    currentField: PendingField,
    optionId: String
): PendingOptionTogglePlan? {
    if (question.mode == "text") return null
    if (question.options.none { it.id == optionId }) return null
    val currentIds = currentField.optionIds
    val nextIds = when (question.mode) {
        "single" -> {
            if (optionId in currentIds) {
                if (question.minSelections == 0) emptyList() else currentIds
            } else {
                listOf(optionId)
            }
        }
        "multi" -> {
            if (optionId in currentIds) {
                currentIds - optionId
            } else {
                val max = question.maxSelections
                if (max != null && currentIds.size >= max) currentIds else currentIds + optionId
            }
        }
        else -> return null
    }
    val clearText = question.textPolicy == "alternative" && nextIds.isNotEmpty() && currentField.customText.isNotEmpty()
    return PendingOptionTogglePlan(nextOptionIds = nextIds, clearCustomText = clearText)
}

internal data class PendingTextEditPlan(
    val nextText: String,
    val clearOptions: Boolean
)

internal fun computeCustomTextEditPlan(
    question: PendingQuestion,
    currentField: PendingField,
    newText: String
): PendingTextEditPlan {
    val clearOpts = question.textPolicy == "alternative" && newText.isNotEmpty() && currentField.optionIds.isNotEmpty()
    return PendingTextEditPlan(nextText = newText, clearOptions = clearOpts)
}

internal data class PendingQuestionGroupSummary(
    val totalQuestions: Int,
    val answeredQuestions: Int,
    val activeQuestionSummary: String,
    @StringRes val activeQuestionSummaryRes: Int? = null,
    val activeQuestionSummaryArgs: List<Any> = emptyList()
)

internal fun buildPendingQuestionGroupSummary(
    questions: List<PendingQuestion>,
    draft: PendingDraft?,
    activeIndex: Int
): PendingQuestionGroupSummary {
    val safeIndex = activeIndex.coerceIn(0, (questions.size - 1).coerceAtLeast(0))
    val answered = questions.count { q ->
        val field = draft?.fields?.get(q.id) ?: return@count false
        q.accepts(field)
    }
    val activeQ = questions.getOrNull(safeIndex)
    val activeField = activeQ?.let { draft?.fields?.get(it.id) } ?: PendingField()
    val (activeSummary, summaryRes, summaryArgs) = when {
        activeQ == null -> Triple("", null, emptyList<Any>())
        activeField.skipped -> Triple("Skipped", R.string.chat_pending_q_skipped, emptyList())
        activeField.optionIds.isNotEmpty() && activeField.customText.isNotBlank() ->
            Triple("已选 ${activeField.optionIds.size} 项 · 已填看法", R.string.chat_pending_q_selected_with_text, listOf(activeField.optionIds.size))
        activeField.optionIds.isNotEmpty() ->
            Triple("已选 ${activeField.optionIds.size} 项", R.string.chat_pending_q_selected_count, listOf(activeField.optionIds.size))
        activeField.customText.isNotBlank() ->
            Triple("已填自定义看法", R.string.chat_pending_q_custom_text_filled, emptyList())
        questions.size > 1 ->
            Triple("已完成 $answered/${questions.size} 题", R.string.chat_pending_q_progress, listOf(answered, questions.size))
        activeQ.mode == "text" ->
            Triple("Enter your answer", R.string.chat_pending_q_enter_answer, emptyList())
        activeQ.textPolicy == "none" ->
            if (activeQ.mode == "multi") Triple("Select one or more options", R.string.chat_pending_q_pick_multi, emptyList())
            else Triple("Select one option", R.string.chat_pending_q_pick_one, emptyList())
        else ->
            Triple("Select an option or enter your answer", R.string.chat_pending_q_pick_or_type, emptyList())
    }
    return PendingQuestionGroupSummary(
        totalQuestions = questions.size,
        answeredQuestions = answered,
        activeQuestionSummary = activeSummary,
        activeQuestionSummaryRes = summaryRes,
        activeQuestionSummaryArgs = summaryArgs
    )
}

internal data class PendingHomeBannerModel(
    val totalCount: Int,
    val badgeTitle: String,
    val primaryCard: PendingInteraction,
    val sessionTitle: String,
    val summaryText: String,
    val matchedSession: SessionProjection?,
    @StringRes val badgeTitleRes: Int = R.string.chat_pending_home_badge,
    @StringRes val fallbackSummaryRes: Int? = null
)

internal fun buildPendingHomeBannerModel(
    items: List<PendingInteraction>,
    sessions: List<SessionProjection>
): PendingHomeBannerModel? {
    val first = items.firstOrNull() ?: return null
    val matched = sessions.firstOrNull { it.id == first.sessionId }
    val sessionTitle = matched?.displayTitle?.takeIf { it.isNotBlank() }
        ?: platformName(first.platform)
    val explicitSummary = first.summary.trim().ifEmpty {
        when (first.kind) {
            "approval" -> first.approval?.subject?.trim().orEmpty()
            "question" -> first.question?.items?.firstOrNull()?.prompt?.trim().orEmpty()
            else -> ""
        }
    }
    val (fallbackSummary, fallbackRes) = when (first.kind) {
        "approval" -> "Waiting for approval" to R.string.chat_pending_fallback_approval
        "question" -> "Waiting for your answer" to R.string.chat_pending_fallback_question
        else -> "Waiting for confirmation" to R.string.chat_pending_fallback_generic
    }
    val summary = explicitSummary.ifEmpty { fallbackSummary }
    return PendingHomeBannerModel(
        totalCount = items.size,
        badgeTitle = "待你确认 · ${items.size} 项",
        primaryCard = first,
        sessionTitle = sessionTitle,
        summaryText = summary,
        matchedSession = matched,
        badgeTitleRes = R.string.chat_pending_home_badge,
        fallbackSummaryRes = if (explicitSummary.isEmpty()) fallbackRes else null
    )
}

internal fun detectSettledPendingInteractionNotice(
    previousCard: PendingInteraction?,
    currentItems: List<PendingInteraction>,
    outcomes: Map<String, PendingOutcome>,
    operations: Map<String, PendingOperation> = emptyMap()
): String? {
    val prev = previousCard ?: return null
    val match = currentItems.firstOrNull { it.interactionId == prev.interactionId }
    if (match == null) {
        val outcome = outcomes[prev.interactionId]
        return if (outcome?.code == "ANSWERED") {
            "已提交确认"
        } else {
            "待办卡片已收起"
        }
    }
    if (match.revision != prev.revision && prev.interactionId !in operations &&
        !(match.availability == "stale" && match.question == prev.question && match.approval == prev.approval)
    ) {
        return "待办内容已更新，请核对最新选项"
    }
    return null
}

@StringRes
internal fun detectSettledPendingInteractionNoticeRes(
    previousCard: PendingInteraction?,
    currentItems: List<PendingInteraction>,
    outcomes: Map<String, PendingOutcome>,
    operations: Map<String, PendingOperation> = emptyMap()
): Int? {
    val prev = previousCard ?: return null
    val match = currentItems.firstOrNull { it.interactionId == prev.interactionId }
    if (match == null) {
        val outcome = outcomes[prev.interactionId]
        return if (outcome?.code == "ANSWERED") {
            R.string.chat_pending_notice_submitted
        } else {
            R.string.chat_pending_notice_desktop_settled
        }
    }
    if (match.revision != prev.revision && prev.interactionId !in operations &&
        !(match.availability == "stale" && match.question == prev.question && match.approval == prev.approval)
    ) {
        return R.string.chat_pending_notice_updated
    }
    return null
}
