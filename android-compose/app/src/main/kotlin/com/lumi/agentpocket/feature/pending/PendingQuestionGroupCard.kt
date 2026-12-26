package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun PendingQuestionGroupCardBody(
    state: PendingInteractionsState,
    controller: PendingInteractionsController,
    card: PendingInteraction,
    draft: PendingDraft?,
    status: PendingCardStatusModel,
    spec: PendingInteractionSurfaceSpec
) {
    val questions = card.question?.items.orEmpty()
    if (questions.isEmpty()) return
    val liveColor = LocalUiSkinTokens.current.colors.live
    var activeIdx by remember(card.interactionId) { mutableIntStateOf(0) }
    val safeIdx = activeIdx.coerceIn(0, questions.lastIndex)
    val question = questions[safeIdx]
    val field = draft?.fields?.get(question.id) ?: PendingField()
    val textSpec = remember(question) { resolveQuestionTextInputSpec(question) }
    val groupSummary = remember(questions, draft, safeIdx) {
        buildPendingQuestionGroupSummary(questions, draft, safeIdx)
    }

    // Smooth zero-lag local text buffer synchronized with data-layer draft
    var localText by remember(card.interactionId, question.id) { mutableStateOf(field.customText) }
    var lastDispatchedText by remember(card.interactionId, question.id) { mutableStateOf(field.customText) }
    var inputFocused by remember(card.interactionId, question.id) { mutableStateOf(false) }

    LaunchedEffect(field.customText) {
        if (field.customText != lastDispatchedText) {
            localText = field.customText
            lastDispatchedText = field.customText
        }
    }

    val bodyScroll = rememberScrollState()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 330.dp)
            .verticalScroll(bodyScroll),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        // Multi-question step selector (when > 1 question)
        if (questions.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                questions.forEachIndexed { idx, q ->
                    val qField = draft?.fields?.get(q.id)
                    val answered = qField != null && q.accepts(qField)
                    val isCurrent = idx == safeIdx
                    PendingChip(
                        spec = spec,
                        selected = isCurrent,
                        accentOverride = if (answered && !isCurrent) liveColor else spec.accent,
                        onClick = { activeIdx = idx },
                        horizontalPadding = 8.dp,
                        verticalPadding = 3.dp
                    ) {
                        Text(
                            text = "${idx + 1}/${questions.size}",
                            fontSize = 10.5.sp,
                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                            color = if (isCurrent) spec.accent else spec.inkSecondary
                        )
                        if (answered) {
                            PendingTinyCheckGlyph(
                                tint = liveColor,
                                modifier = Modifier.size(10.dp)
                            )
                        }
                    }
                }
            }
        }

        // Question header + prompt + mode / skip controls
        Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!question.header.isNullOrBlank()) {
                    Text(
                        text = question.header,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = spec.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                val modeBadge = when (question.mode) {
                    "multi" -> if (question.maxSelections != null) {
                        stringResource(R.string.chat_pending_q_mode_multi_max, question.maxSelections)
                    } else {
                        stringResource(R.string.chat_pending_q_mode_multi)
                    }
                    "text" -> stringResource(R.string.chat_pending_q_mode_text)
                    else -> stringResource(R.string.chat_pending_q_mode_single)
                }
                Text(
                    text = modeBadge,
                    fontSize = 10.5.sp,
                    color = spec.inkSecondary,
                    maxLines = 1
                )
                Spacer(Modifier.weight(1f))
                if (question.skippable) {
                    PendingChip(
                        spec = spec,
                        selected = field.skipped,
                        enabled = status.canEdit,
                        onClick = {
                            if (status.canEdit) {
                                val nextSkipped = !field.skipped
                                if (nextSkipped) {
                                    localText = ""
                                    lastDispatchedText = ""
                                }
                                controller.setSkipped(state.ref(card), question.id, nextSkipped)
                            }
                        },
                        horizontalPadding = 7.dp,
                        verticalPadding = 3.dp
                    ) {
                        Text(
                            text = stringResource(if (field.skipped) R.string.chat_qa_skipped_tag else R.string.chat_pending_skip_question),
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (field.skipped) spec.accent else spec.inkSecondary
                        )
                    }
                }
            }
            Text(
                text = question.prompt,
                fontSize = 13.5.sp,
                lineHeight = 18.5.sp,
                fontWeight = FontWeight.SemiBold,
                fontFamily = if (spec.usesSerifTitle) FontFamily.Serif else FontFamily.Default,
                color = spec.inkPrimary
            )
        }

        // Full-width horizontal option cards (Bars 1, 2, ...) + unified free-text opinion bar (Bar 3)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (status.canEdit && !field.skipped) 1f else 0.58f),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            if (question.mode != "text") {
                question.options.forEach { option ->
                    val isSelected = option.id in field.optionIds
                    PendingOptionRowSurface(
                        spec = spec,
                        selected = isSelected,
                        enabled = status.canEdit && !field.skipped,
                        onClick = {
                            if (!status.canEdit || field.skipped) return@PendingOptionRowSurface
                            val plan = computeOptionTogglePlan(question, field, option.id) ?: return@PendingOptionRowSurface
                            if (plan.clearCustomText) {
                                localText = ""
                                lastDispatchedText = ""
                            }
                            controller.selectQuestionOptions(
                                ref = state.ref(card),
                                questionId = question.id,
                                optionIds = plan.nextOptionIds,
                                clearCustomText = plan.clearCustomText
                            )
                        }
                    ) {
                        if (question.mode == "multi") {
                            PendingCheckBoxGlyph(
                                selected = isSelected,
                                tint = spec.accent,
                                mutedTint = spec.inkSecondary.copy(alpha = 0.52f),
                                modifier = Modifier.size(17.dp)
                            )
                        } else {
                            PendingRadioGlyph(
                                selected = isSelected,
                                tint = spec.accent,
                                mutedTint = spec.inkSecondary.copy(alpha = 0.52f),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = option.label,
                                    fontSize = 13.sp,
                                    lineHeight = 17.5.sp,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    color = spec.inkPrimary,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (option.recommended) {
                                    Text(
                                        text = stringResource(R.string.chat_pending_recommended),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = spec.accent
                                    )
                                }
                            }
                            if (!option.description.isNullOrBlank()) {
                                Text(
                                    text = option.description,
                                    fontSize = 11.5.sp,
                                    lineHeight = 15.5.sp,
                                    color = spec.inkSecondary
                                )
                            }
                        }
                    }
                }
            }

            // Independent full-width horizontal free-text opinion bar (visually unified with option bars)
            if (textSpec.visible) {
                PendingInputSurface(
                    spec = spec,
                    focused = inputFocused,
                    hasText = localText.isNotBlank()
                ) {
                    Box(modifier = Modifier.padding(top = 2.dp)) {
                        PendingOpinionQuillGlyph(
                            tint = if (inputFocused || localText.isNotBlank()) spec.accent else spec.inkSecondary.copy(alpha = 0.72f),
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        BasicTextField(
                            value = localText,
                            onValueChange = { next ->
                                if (!status.canEdit || field.skipped) return@BasicTextField
                                val plan = computeCustomTextEditPlan(question, field, next)
                                localText = plan.nextText
                                lastDispatchedText = plan.nextText
                                controller.updateQuestionText(
                                    ref = state.ref(card),
                                    questionId = question.id,
                                    customText = plan.nextText,
                                    clearOptions = plan.clearOptions
                                )
                            },
                            enabled = status.canEdit && !field.skipped,
                            textStyle = TextStyle(
                                color = spec.inkPrimary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                fontWeight = FontWeight.Normal
                            ),
                            cursorBrush = SolidColor(spec.accent),
                            minLines = 1,
                            maxLines = 4,
                            modifier = Modifier
                                .fillMaxWidth()
                                .onFocusChanged { inputFocused = it.isFocused },
                            decorationBox = { innerTextField ->
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    if (localText.isEmpty()) {
                                        val placeholderText = textSpec.placeholderRes?.let { stringResource(it) } ?: textSpec.placeholder
                                        Text(
                                            text = placeholderText,
                                            fontSize = 12.5.sp,
                                            lineHeight = 18.sp,
                                            color = spec.inkSecondary.copy(alpha = 0.75f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        val helperText = textSpec.helperHintRes?.let { stringResource(it) } ?: textSpec.helperHint
                        if (!helperText.isNullOrBlank()) {
                            Text(
                                text = helperText,
                                fontSize = 10.5.sp,
                                color = spec.inkSecondary.copy(alpha = 0.85f)
                            )
                        }
                    }
                }
            }
        }
    }

    Spacer(Modifier.height(9.dp))

    // Bottom confirm bar: left selection summary, right explicit submit button
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        val localizedSummary = when {
            groupSummary.activeQuestionSummaryRes != null -> {
                if (groupSummary.activeQuestionSummaryArgs.isEmpty()) {
                    stringResource(groupSummary.activeQuestionSummaryRes)
                } else {
                    stringResource(groupSummary.activeQuestionSummaryRes, *groupSummary.activeQuestionSummaryArgs.toTypedArray())
                }
            }
            else -> groupSummary.activeQuestionSummary
        }
        Text(
            text = localizedSummary,
            fontSize = 11.5.sp,
            color = spec.inkSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (status.phase == PendingCardPhase.INTERACTIVE && questions.size > 1 && safeIdx < questions.lastIndex && !status.canSubmit) {
            PendingChip(
                spec = spec,
                selected = false,
                onClick = { activeIdx = safeIdx + 1 },
                horizontalPadding = 10.dp,
                verticalPadding = 6.dp
            ) {
                Text(
                    text = stringResource(R.string.chat_pending_next_question),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = spec.accent,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        val submitButtonLabel = when {
            status.isReconciling -> stringResource(R.string.chat_pending_confirming_short)
            status.phase == PendingCardPhase.SUBMITTING -> stringResource(R.string.chat_pending_submitting_short)
            else -> stringResource(R.string.chat_pending_submit_answer)
        }
        PendingPrimaryButton(
            spec = spec,
            label = submitButtonLabel,
            enabled = status.canSubmit,
            danger = false,
            busy = status.phase == PendingCardPhase.SUBMITTING,
            onClick = {
                if (state.canSubmit(card)) {
                    controller.submit(state.ref(card))
                }
            },
            leading = if (status.phase == PendingCardPhase.SUBMITTING) {
                {
                    CircularProgressIndicator(
                        modifier = Modifier.size(13.dp),
                        strokeWidth = 1.8.dp,
                        color = spec.primaryButtonContent
                    )
                }
            } else null
        )
    }
}
