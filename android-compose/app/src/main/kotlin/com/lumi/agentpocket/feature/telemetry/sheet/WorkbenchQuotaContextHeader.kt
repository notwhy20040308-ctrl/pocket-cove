package com.lumi.agentpocket

import com.lumi.agentpocket.ui.contract.tokens.UiVisualPolicy
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private val REROUTE_PAREN_SUFFIX_REGEX = Regex("""\s*\([^)]*\)\s*$""")
private val REROUTE_EFFORT_SUFFIX_REGEX = Regex("""(?i)(?:[\s._-]+(?:thinking|xhigh|high|medium|med|low|minimal|max|fast|default))+$""")
private val REROUTE_NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

internal fun canonicalRerouteModelKey(raw: String?): String {
    val trimmed = raw?.trim().orEmpty()
    if (trimmed.isEmpty()) return ""
    val compact = SessionCapabilities.formatCompactModelBadge(trimmed).ifBlank { trimmed }
    val beforeDot = compact.substringBefore(" · ").trim()
    val noParens = beforeDot.replace(REROUTE_PAREN_SUFFIX_REGEX, "").trim()
    val noEffort = noParens.replace(REROUTE_EFFORT_SUFFIX_REGEX, "").trim()
    val candidate = noEffort.ifBlank { noParens.ifBlank { beforeDot } }
    return candidate.lowercase(java.util.Locale.ROOT).replace(REROUTE_NON_ALNUM_REGEX, "")
}

/**
 * Returns true only when the actual routed model genuinely differs from BOTH the requested model
 * and the model label already displayed in the sheet header (eliminating duplicate route chips like
 * "Actual Route · Gemini 4 Neon" when header already displays "Gemini 4 Neon").
 */
internal fun shouldShowContextRerouteChip(
    displayedModelLabel: String?,
    ctx: WorkbenchModels.SessionContextSnapshot?
): Boolean {
    if (ctx == null || !ctx.isModelRerouted()) return false
    val actualKey = canonicalRerouteModelKey(ctx.actualModelId)
    if (actualKey.isEmpty()) return false
    val requestedKey = canonicalRerouteModelKey(ctx.requestedModelId)
    if (requestedKey.isNotEmpty() && requestedKey == actualKey) return false
    val ctxLabelKey = canonicalRerouteModelKey(ctx.modelLabel)
    if (ctxLabelKey.isNotEmpty() && ctxLabelKey == actualKey) return false
    val displayedKey = canonicalRerouteModelKey(displayedModelLabel)
    if (displayedKey.isNotEmpty() && displayedKey == actualKey) return false
    return true
}

@Composable
internal fun WorkbenchQuotaContextHeader(
    platformLabel: String,
    cleanModelLabel: String?,
    activeCtx: WorkbenchModels.SessionContextSnapshot?,
    showMetaInfo: Boolean,
    refreshing: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onToggleMetaInfo: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val inkMain = theme.colors.inkPrimary
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val metaInfoDesc = stringResource(R.string.chat_telemetry_meta_info_desc)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Text(
                    stringResource(R.string.chat_topbar_session_status),
                    fontSize = 18.sp,
                    lineHeight = 25.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                if (activeCtx != null) {
                    TelemetryObservationBadge(activeCtx.status, activeCtx.observedAt, night)
                }
            }
            val subTitle = if (!cleanModelLabel.isNullOrBlank()) "$platformLabel · $cleanModelLabel" else platformLabel
            Text(subTitle, fontSize = 11.5.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        // Subtle Metadata Toggle (exact same size & shape as Refresh and Close buttons)
        val headerBtnSize = if (skinTokens.capabilities.floatingChrome) 32.dp else 30.dp
        val headerBtnShape = skinTokens.shapes.control
        if (activeCtx != null) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = with(provider) {
                    Modifier
                        .size(headerBtnSize)
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = headerBtnShape,
                            active = showMetaInfo,
                            tint = accent
                        )
                }
                    .semantics { contentDescription = metaInfoDesc }
                    .clickable(role = Role.Button, onClick = onToggleMetaInfo)
            ) {
                Text(
                    text = "i",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (showMetaInfo) accent else inkSub
                )
            }
            Spacer(Modifier.width(6.dp))
        }

        AdaptiveSheetRefreshButton(
            refreshing = refreshing,
            theme = theme,
            onClick = onRefresh
        )
        Spacer(Modifier.width(6.dp))
        AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkbenchQuotaEnvironmentStrip(
    environment: SessionTelemetryModels.TelemetryEnvironment?,
    alerts: List<SessionTelemetryModels.TelemetryAlert>,
    reroutedBadgeText: String,
    isCodex: Boolean,
    isAntigravity: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    warnInk: Color,
    dangerInk: Color,
    onOpenCodexPermissions: () -> Unit,
    onOpenAntigravityPermissions: () -> Unit
) {
    val inkSub = theme.colors.inkSecondary
    val accent = theme.colors.accent
    val pillShape = theme.shapes.chip

    val modeLabel = when (environment?.mode?.lowercase(java.util.Locale.ROOT)) {
        "plan" -> stringResource(R.string.chat_telemetry_mode_plan)
        "default" -> stringResource(R.string.chat_telemetry_mode_default)
        else -> environment?.mode?.takeIf { it.isNotBlank() }
    }
    val personaLabel = environment?.personaRevision?.let {
        stringResource(R.string.chat_telemetry_persona_rev, it)
    }
    val nonPermEnvChips = remember(environment, modeLabel, personaLabel) {
        buildList {
            environment?.workspace?.takeIf { it.isNotBlank() }?.let { add(it) }
            val branch = environment?.branch
            if (!branch.isNullOrBlank()) {
                add(if (environment.worktree) "worktree · $branch" else branch)
            } else if (environment?.worktree == true) {
                add("worktree")
            }
            modeLabel?.let { add(it) }
            personaLabel?.let { add(it) }
        }
    }
    val agyGlobalSnap by AntigravityGlobalPermissionsStore.snapshot.collectAsState()
    val rawPermission = (if (isAntigravity) agyGlobalSnap?.permissionMode else null)
        ?: environment?.permission?.trim().orEmpty()
    val permModeRes = resolveCodexPermissionModeLabelRes(rawPermission)
    val permissionChipLabel = when {
        permModeRes != null -> stringResource(permModeRes)
        rawPermission.isNotEmpty() -> rawPermission
        isCodex -> stringResource(R.string.chat_codex_perm_pill_manage)
        isAntigravity -> stringResource(R.string.chat_composer_perm_agy_default)
        else -> null
    }

    val visualPolicy = UiVisualPolicy.DEFAULT
    val visibleAlerts = remember(alerts, visualPolicy) { filterHeaderBannerAlerts(alerts, visualPolicy) }

    if (nonPermEnvChips.isEmpty() && permissionChipLabel == null && visibleAlerts.isEmpty() && reroutedBadgeText.isEmpty()) {
        return
    }

    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
    ) {
        if (reroutedBadgeText.isNotEmpty()) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(pillShape)
                    .background(warnInk.copy(alpha = if (night) 0.18f else 0.11f))
                    .border(0.75.dp, warnInk.copy(alpha = if (night) 0.42f else 0.34f), pillShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = reroutedBadgeText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = warnInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        visibleAlerts.forEach { alert ->
            val col = if (alert.severity == "danger") dangerInk else warnInk
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(pillShape)
                    .background(col.copy(alpha = if (night) 0.20f else 0.12f))
                    .border(0.75.dp, col.copy(alpha = 0.36f), pillShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = localizedTelemetryAlertLabel(alert),
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = col,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        nonPermEnvChips.forEach { chip ->
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .clip(pillShape)
                    .background(theme.colors.insetBg)
                    .border(0.75.dp, hubContainerBorderColor(night, theme), pillShape)
                    .padding(horizontal = 9.dp, vertical = 4.dp)
            ) {
                Text(
                    text = chip,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (permissionChipLabel != null) {
            if (isCodex || isAntigravity) {
                val permDesc = stringResource(
                    if (isAntigravity) R.string.chat_agy_perm_pill_desc else R.string.chat_codex_perm_pill_desc,
                    permissionChipLabel
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .clip(pillShape)
                        .background(theme.colors.insetBg)
                        .border(0.75.dp, hubContainerBorderColor(night, theme), pillShape)
                        .semantics { contentDescription = permDesc }
                        .clickable(role = Role.Button) {
                            if (isAntigravity) onOpenAntigravityPermissions()
                            else onOpenCodexPermissions()
                        }
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = permissionChipLabel,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = theme.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "›",
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            } else {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .clip(pillShape)
                        .background(theme.colors.insetBg)
                        .border(0.75.dp, hubContainerBorderColor(night, theme), pillShape)
                        .padding(horizontal = 9.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = permissionChipLabel,
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
internal fun WorkbenchQuotaMetaStrip(
    visible: Boolean,
    activeCtx: WorkbenchModels.SessionContextSnapshot?,
    telemetryIndexing: Boolean,
    night: Boolean,
    theme: UiSkinTokens
) {
    AnimatedVisibility(
        visible = visible && activeCtx != null,
        modifier = Modifier.padding(horizontal = 18.dp)
    ) {
        activeCtx?.let { info ->
            val obs = PocketModels.shortTime(info.observedAt)
            val basisText = when (info.inputBasis) {
                "excludes_cache_read" -> stringResource(R.string.chat_telemetry_basis_excludes_cache)
                "includes_cache_read" -> stringResource(R.string.chat_telemetry_basis_includes_cache)
                else -> ""
            }
            val sourcePart = stringResource(R.string.chat_telemetry_source, info.source)
            val updatedPart = if (obs.isNotEmpty()) stringResource(R.string.chat_telemetry_updated_at, obs) else ""
            val indexingPart = if (info.indexing || telemetryIndexing) stringResource(R.string.chat_telemetry_indexing) else ""
            val parts = buildList {
                add(sourcePart)
                if (basisText.isNotEmpty()) add(basisText)
                if (updatedPart.isNotEmpty()) add(updatedPart)
                if (indexingPart.isNotEmpty()) add(indexingPart)
            }
            val metaShape = theme.shapes.input
            Surface(
                shape = metaShape,
                color = theme.colors.insetBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, hubContainerBorderColor(night, theme), metaShape)
            ) {
                Text(
                    text = parts.joinToString(" · "),
                    fontSize = 11.sp,
                    color = theme.colors.inkSecondary,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp)
                )
            }
        }
    }
}
