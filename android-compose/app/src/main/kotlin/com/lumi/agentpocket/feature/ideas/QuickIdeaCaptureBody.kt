package com.lumi.agentpocket

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun QuickIdeaCaptureCardBody(
    leftSide: Boolean,
    project: String,
    projects: Map<String, String>,
    draft: String,
    choosingProject: Boolean,
    savedConfirmLabel: String?,
    failed: Boolean,
    autoFocusOnOpen: Boolean,
    reduceMotion: Boolean,
    material: SidebarMaterial,
    canCapture: Boolean,
    onDraftChange: (String) -> Unit,
    onChoosingProjectChange: (Boolean) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSelectProject: (String) -> Unit,
    onSubmit: () -> Boolean,
    onDismiss: () -> Unit,
) {
    val style = material.style
    val haptics = LocalHapticFeedback.current
    val keyboard = LocalSoftwareKeyboardController.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(autoFocusOnOpen) {
        if (autoFocusOnOpen) {
            delay(50)
            runCatching { focusRequester.requestFocus() }
            keyboard?.show()
        }
    }

    fun submitWithHaptics() {
        if (onSubmit()) {
            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
    }

    val skinTokens = LocalUiSkinTokens.current
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val projectLabel = projects[project] ?: drawerProjectDisplayName(project, project)
    val pillShape = skinTokens.shapes.control
    val inlayFill = style.ink.copy(alpha = if (floatingChrome) 0.07f else 0.055f)
    val inlayInk = sidebarReadableColor(style.ink, inlayFill.compositeOver(material.readableSurface))
    val fieldShape = RoundedCornerShape(if (floatingChrome) 15.dp else 8.dp)
    val fieldStyle = material.body.copy(color = style.ink, fontSize = 14.5.sp, lineHeight = 20.sp)
    val submitEnabled = canCapture && draft.isNotBlank()
    val startPad = if (!floatingChrome && leftSide) 16.dp else 13.dp
    val endPad = if (!floatingChrome && !leftSide) 16.dp else 13.dp

    AnimatedContent(
        targetState = savedConfirmLabel,
        transitionSpec = {
            val dur = if (reduceMotion) 60 else 120
            fadeIn(tween(dur)) togetherWith fadeOut(tween(dur))
        },
        label = "quickNoteSaveConfirm",
    ) { confirmedText ->
        if (confirmedText != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startPad, end = endPad, top = 16.dp, bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(26.dp)
                        .clip(CircleShape)
                        .background(style.accent.copy(alpha = if (floatingChrome) 0.18f else 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = style.accent,
                    )
                }
                Text(
                    text = confirmedText,
                    color = style.ink,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = startPad, end = endPad, top = 11.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val switchProjectLabel = stringResource(R.string.hub_drawer_cd_switch_project)
                val closeQuickNoteDesc = stringResource(R.string.hub_quick_note_cd_close)
                val quickDraftDesc = stringResource(R.string.hub_quick_note_cd_draft)
                val quickPlaceholder = stringResource(R.string.hub_quick_note_placeholder)
                val quickSaveDesc = stringResource(R.string.hub_quick_note_cd_save)
                // Header bar: project selector capsule + close button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Box(Modifier.weight(1f, fill = false)) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(pillShape)
                                .background(inlayFill)
                                .clickable(
                                    enabled = projects.size > 1,
                                    role = Role.Button,
                                    onClickLabel = switchProjectLabel,
                                ) { onChoosingProjectChange(true) }
                                .padding(start = 10.dp, end = if (projects.size > 1) 6.dp else 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Text(
                                text = projectLabel,
                                color = inlayInk,
                                fontSize = 13.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (projects.size > 1) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = inlayInk.copy(alpha = 0.85f),
                                )
                            }
                        }
                        AdaptiveDropdownMenu(
                            expanded = choosingProject,
                            onDismissRequest = { onChoosingProjectChange(false) },
                            night = material.night,
                            palette = material.palette,
                        ) {
                            projects.forEach { (key, label) ->
                                AdaptiveDropdownMenuItem(
                                    if (key == project) "✓ $label" else label,
                                    { onSelectProject(key) },
                                )
                            }
                        }
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .semantics { contentDescription = closeQuickNoteDesc }
                            .clickable(role = Role.Button, onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = style.ink.copy(alpha = 0.78f),
                        )
                    }
                }

                // Body: 2-4 line adaptive note input + circular confirm button
                val fieldTapInteraction = remember { MutableInteractionSource() }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(fieldShape)
                        .background(style.ink.copy(alpha = 0.055f), fieldShape)
                        .border(0.5.dp, style.divider, fieldShape)
                        .clickable(
                            interactionSource = fieldTapInteraction,
                            indication = null,
                        ) {
                            runCatching { focusRequester.requestFocus() }
                            keyboard?.show()
                        }
                        .padding(start = 12.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    BasicTextField(
                        value = draft,
                        onValueChange = onDraftChange,
                        minLines = 2,
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .focusRequester(focusRequester)
                            .onFocusChanged { onFocusChange(it.isFocused) }
                            .semantics { contentDescription = quickDraftDesc },
                        textStyle = fieldStyle,
                        cursorBrush = SolidColor(style.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitWithHaptics() }),
                        decorationBox = { innerField ->
                            Box(Modifier.fillMaxWidth()) {
                                if (draft.isEmpty()) {
                                    Text(
                                        text = quickPlaceholder,
                                        color = style.muted,
                                        style = fieldStyle,
                                    )
                                }
                                innerField()
                            }
                        },
                    )

                    Box(
                        modifier = Modifier
                            .size(QuickCaptureConfirmButtonSize)
                            .clip(CircleShape)
                            .background(if (submitEnabled) style.accent else style.ink.copy(alpha = 0.07f))
                            .semantics { contentDescription = quickSaveDesc }
                            .clickable(enabled = submitEnabled, role = Role.Button, onClick = ::submitWithHaptics),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = if (submitEnabled) material.onAccent else style.muted.copy(alpha = 0.45f),
                        )
                    }
                }

                if (failed) {
                    Text(
                        text = stringResource(R.string.hub_quick_note_save_failed),
                        color = style.accent,
                        style = material.caption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
