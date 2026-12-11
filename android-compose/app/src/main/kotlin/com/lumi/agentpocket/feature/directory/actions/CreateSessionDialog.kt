@file:JvmName("DialogsKt")
@file:JvmMultifileClass

package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
private fun CodexPolicyChoiceChip(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    tokens: UiSkinTokens,
    onClick: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val chipMod = with(provider) {
        Modifier.chipSurface(
            tokens = tokens,
            tint = tokens.colors.accent,
            selected = selected,
        )
    }
    Box(
        modifier = chipMod
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp)
    ) {
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = when {
                !enabled -> tokens.colors.inkSecondary.copy(alpha = 0.45f)
                selected -> tokens.colors.accent
                else -> tokens.colors.inkPrimary
            },
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun CodexCreateSessionPolicySection(
    approvalPolicy: CodexApprovalPolicyOption,
    sandbox: CodexSandboxOption,
    expanded: Boolean,
    enabled: Boolean,
    skinTokens: UiSkinTokens,
    onToggleExpanded: () -> Unit,
    onSelectApprovalPolicy: (CodexApprovalPolicyOption) -> Unit,
    onSelectSandbox: (CodexSandboxOption) -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val summary = formatCodexPolicySummaryLocalized(approvalPolicy, sandbox)
    val customized = approvalPolicy != CodexApprovalPolicyOption.DEFAULT ||
        sandbox != CodexSandboxOption.DEFAULT
    val highRisk = isHighRiskCodexPolicyCombination(approvalPolicy.wireValue, sandbox.wireValue)
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "codex_policy_chevron"
    )

    val containerModifier = with(provider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                elevated = false,
                accentEdge = null,
            )
    }

    Column(modifier = containerModifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 40.dp)
                .clickable(enabled = enabled, onClick = onToggleExpanded)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = stringResource(R.string.dialog_codex_policy_title),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = skinTokens.colors.inkPrimary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = summary,
                fontSize = 11.5.sp,
                fontWeight = if (customized) FontWeight.Medium else FontWeight.Normal,
                color = if (customized) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = stringResource(
                    if (expanded) R.string.dialog_codex_policy_collapse_desc else R.string.dialog_codex_policy_expand_desc
                ),
                tint = skinTokens.colors.inkSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HorizontalDivider(thickness = 0.5.dp, color = skinTokens.colors.divider)

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_codex_approval_label),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = skinTokens.colors.inkPrimary
                        )
                        Text(
                            text = stringResource(approvalPolicy.descriptionRes),
                            fontSize = 11.sp,
                            color = skinTokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CodexApprovalPolicyOption.entries.forEach { option ->
                            CodexPolicyChoiceChip(
                                label = stringResource(option.labelRes),
                                selected = approvalPolicy == option,
                                enabled = enabled,
                                tokens = skinTokens,
                                onClick = { onSelectApprovalPolicy(option) }
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.dialog_codex_sandbox_label),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = skinTokens.colors.inkPrimary
                        )
                        Text(
                            text = stringResource(sandbox.descriptionRes),
                            fontSize = 11.sp,
                            color = skinTokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CodexSandboxOption.entries.forEach { option ->
                            CodexPolicyChoiceChip(
                                label = stringResource(option.labelRes),
                                selected = sandbox == option,
                                enabled = enabled,
                                tokens = skinTokens,
                                onClick = { onSelectSandbox(option) }
                            )
                        }
                    }
                }
            }
        }

        if (highRisk) {
            Text(
                text = stringResource(codexHighRiskPolicyWarningRes),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = skinTokens.colors.warn,
                modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)
            )
        }
    }
}

@Composable
fun CreateSessionDialog(
    initialAgent: String,
    platforms: List<PlatformDescriptor>,
    workspaces: List<String>,
    creating: Boolean,
    onCreate: (
        agent: String,
        cwd: String,
        title: String,
        initialMessage: String,
        approvalPolicy: String,
        sandbox: String,
        onError: (String) -> Unit
    ) -> Unit,
    onDismiss: () -> Unit
) {
    var preferredAgent by remember(initialAgent) { mutableStateOf(initialAgent) }
    val supportedPlatforms = platforms.filter { it.ready && "canCreate" in it.capabilities }
    val selected = supportedPlatforms.firstOrNull { it.id == preferredAgent } ?: supportedPlatforms.firstOrNull()
    val agent = selected?.id.orEmpty()
    var cwd by remember { mutableStateOf(workspaces.firstOrNull().orEmpty()) }
    var title by remember { mutableStateOf("") }
    var initialMessage by remember { mutableStateOf("") }
    var approvalPolicy by remember { mutableStateOf(CodexApprovalPolicyOption.DEFAULT) }
    var sandbox by remember { mutableStateOf(CodexSandboxOption.DEFAULT) }
    var policyExpanded by remember { mutableStateOf(false) }
    var errorMsg by remember { mutableStateOf("") }
    val needMessage = selected?.requiresInitialMessage == true
    val supportsPolicy = selected?.createPolicySupported == true
    val canSubmit = selected != null && !creating && (!needMessage || initialMessage.trim().isNotEmpty())

    val skinTokens = LocalUiSkinTokens.current
    val night = skinTokens.night
    val palette = skinTokens.palette
    val tokens = rememberUiSkinTokens(night, palette)
    val mutedCol = skinTokens.colors.inkSecondary
    val sealCol = skinTokens.colors.accent
    val fieldColors = dialogFieldColors(tokens)
    val fieldShape = skinTokens.shapes.input
    val dialogBg = skinTokens.colors.modalBg.copy(alpha = skinTokens.colors.modalBg.alpha.coerceAtLeast(0.95f))

    LocalizedAlertDialog(
        onDismissRequest = { if (!creating) onDismiss() },
        containerColor = dialogBg,
        titleContentColor = skinTokens.colors.inkPrimary,
        textContentColor = skinTokens.colors.inkPrimary,
        shape = skinTokens.shapes.dialog,
        title = {
            Text(
                text = stringResource(R.string.dialog_create_session_title),
                fontFamily = skinTokens.typography.titleFont,
                fontWeight = FontWeight.Bold,
                color = skinTokens.colors.inkPrimary
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(supportedPlatforms, key = { it.id }) { platform ->
                        DialogChoiceChip(
                            label = platform.label,
                            selected = agent == platform.id,
                            enabled = !creating,
                            tokens = tokens,
                            night = night
                        ) {
                            preferredAgent = platform.id
                            errorMsg = ""
                        }
                    }
                }

                if (workspaces.isNotEmpty()) {
                    Text(stringResource(R.string.dialog_create_recent_workspaces), fontSize = 12.sp, fontWeight = FontWeight.Medium, color = mutedCol)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(workspaces) { dir ->
                            val shortName = dir.trimEnd('/', '\\').substringAfterLast('/').substringAfterLast('\\').ifBlank { dir }
                            DialogChoiceChip(
                                label = shortName,
                                selected = cwd.trim().equals(dir, ignoreCase = true),
                                enabled = !creating,
                                tokens = tokens,
                                night = night
                            ) {
                                cwd = dir
                                errorMsg = ""
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = cwd,
                    onValueChange = { cwd = it; errorMsg = "" },
                    enabled = !creating,
                    label = { Text(stringResource(R.string.dialog_create_cwd_label)) },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it; errorMsg = "" },
                    enabled = !creating,
                    label = { Text(stringResource(R.string.dialog_create_title_label)) },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = initialMessage,
                    onValueChange = { initialMessage = it; errorMsg = "" },
                    enabled = !creating,
                    label = {
                        Text(
                            stringResource(
                                if (needMessage) R.string.dialog_create_first_msg_required
                                else R.string.dialog_create_first_msg_optional
                            )
                        )
                    },
                    minLines = 2,
                    maxLines = 4,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
                )

                if (supportsPolicy) {
                    CodexCreateSessionPolicySection(
                        approvalPolicy = approvalPolicy,
                        sandbox = sandbox,
                        expanded = policyExpanded,
                        enabled = !creating,
                        skinTokens = skinTokens,
                        onToggleExpanded = { policyExpanded = !policyExpanded },
                        onSelectApprovalPolicy = {
                            approvalPolicy = it
                            errorMsg = ""
                        },
                        onSelectSandbox = {
                            sandbox = it
                            errorMsg = ""
                        }
                    )
                }

                if (creating) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = skinTokens.colors.accent)
                        Text(
                            stringResource(R.string.dialog_creating_session, selected?.label.orEmpty()),
                            fontSize = 12.sp,
                            color = mutedCol
                        )
                    }
                }

                if (errorMsg.isNotEmpty()) {
                    Text(errorMsg, fontSize = 12.sp, color = skinTokens.colors.danger)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = canSubmit,
                onClick = {
                    errorMsg = ""
                    onCreate(
                        agent,
                        cwd.trim(),
                        title.trim(),
                        initialMessage.trim(),
                        if (supportsPolicy) approvalPolicy.wireValue else "",
                        if (supportsPolicy) sandbox.wireValue else ""
                    ) { err ->
                        errorMsg = err
                    }
                }
            ) {
                Text(
                    stringResource(if (creating) R.string.dialog_creating else R.string.dialog_create_action),
                    color = if (canSubmit) sealCol else mutedCol,
                    fontWeight = FontWeight.SemiBold
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !creating, onClick = onDismiss) {
                Text(stringResource(R.string.common_cancel), color = mutedCol)
            }
        }
    )
}
