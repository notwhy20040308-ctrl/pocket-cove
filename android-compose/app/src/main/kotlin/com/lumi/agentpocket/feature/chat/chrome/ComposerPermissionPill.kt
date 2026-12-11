package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal enum class ComposerPermissionPlatform {
    CODEX,
    ANTIGRAVITY
}

/**
 * Unified 3-posture visual icon family across Codex and Antigravity (ISS-268 + ISS-270):
 * - [LOCK]: Strict / Read-only / Always-Ask (`readonly`, `read-only`, `off`, `untrusted` + `read-only`)
 * - [SHIELD]: Guarded / Balanced / Sandboxed (`workspace`, `workspace-write`, `sandbox`, `auto`, `approval`, `on-request`, default)
 * - [SHIELD_ALERT]: High-Privilege / Unrestricted / Auto-Run (`full`, `danger-full-access`, `eager`, `never` approval, `turbo`)
 */
internal enum class PermissionGlyphKind {
    LOCK,
    SHIELD,
    SHIELD_ALERT
}

internal enum class PermissionPostureTone {
    FULL_AUTO,
    FULL_HIGH_RISK,
    BALANCED,
    ASK_OR_APPROVAL,
    READONLY_LOCKED,
    DEFAULT
}

internal data class ComposerPermissionPillSpec(
    @StringRes val labelRes: Int,
    val isLocked: Boolean,
    val platform: ComposerPermissionPlatform,
    val glyph: PermissionGlyphKind = if (isLocked) PermissionGlyphKind.LOCK else PermissionGlyphKind.SHIELD,
    val posture: PermissionPostureTone = PermissionPostureTone.DEFAULT
)

/**
 * Resolves whether Chat Header Row 2 should show the 1-tap pure-icon Permission Shield (P-1MS).
 * Visible ONLY for Codex (per-session) and Antigravity (platform-global); hidden for Lumi, AI Studio, etc.
 */
internal fun resolveComposerPermissionPlatform(
    agent: String?,
    sessionId: String?
): ComposerPermissionPlatform? = ChatPlatformRegistry.Native.permissions(agent, sessionId)

/**
 * Pure label, unified 3-posture glyph, and semantic tone resolver for Codex and Antigravity permissions.
 */
internal fun resolveComposerPermissionPillSpec(
    platform: ComposerPermissionPlatform,
    permissionMode: String?,
    terminalAutoExecution: String? = null,
    artifactReviewMode: String? = null,
    sandbox: String? = null,
    approvalPolicy: String? = null
): ComposerPermissionPillSpec {
    val normMode = permissionMode?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normTerminal = terminalAutoExecution?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normArtifact = artifactReviewMode?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normSandbox = sandbox?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val normApproval = approvalPolicy?.trim()?.lowercase(Locale.ROOT).orEmpty()

    return when (platform) {
        ComposerPermissionPlatform.CODEX -> {
            val highRisk = isHighRiskCodexPolicyCombination(normApproval, normSandbox)
            val isReadOnly = normMode == "readonly" || normSandbox == "read-only"
            when {
                highRisk -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_full,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_HIGH_RISK
                )
                normMode == "full" || normSandbox == "danger-full-access" -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_full,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_AUTO
                )
                isReadOnly -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_readonly,
                    isLocked = true,
                    platform = platform,
                    glyph = PermissionGlyphKind.LOCK,
                    posture = PermissionPostureTone.READONLY_LOCKED
                )
                normApproval == "never" -> ComposerPermissionPillSpec(
                    labelRes = if (normMode == "workspace" || normSandbox == "workspace-write") {
                        R.string.chat_composer_perm_codex_workspace
                    } else {
                        R.string.chat_composer_perm_codex_full
                    },
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_AUTO
                )
                normMode == "workspace" || normSandbox == "workspace-write" -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_workspace,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.BALANCED
                )
                normMode == "approval" || normApproval == "on-request" || normApproval == "untrusted" -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_approval,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.ASK_OR_APPROVAL
                )
                else -> ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_codex_default,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.DEFAULT
                )
            }
        }
        ComposerPermissionPlatform.ANTIGRAVITY -> when {
            isHighRiskAntigravityPolicyCombination(normTerminal, normArtifact) ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_turbo,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_HIGH_RISK
                )
            normTerminal == "eager" || normMode == "full" ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_auto,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_AUTO
                )
            normTerminal == "off" || normMode == "readonly" ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_ask,
                    isLocked = true,
                    platform = platform,
                    glyph = PermissionGlyphKind.LOCK,
                    posture = PermissionPostureTone.READONLY_LOCKED
                )
            normArtifact == "turbo" ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_turbo,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD_ALERT,
                    posture = PermissionPostureTone.FULL_AUTO
                )
            normTerminal == "sandbox" || normMode == "workspace" ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_sandbox,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.BALANCED
                )
            normTerminal == "auto" || normMode == "approval" ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_smart,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.ASK_OR_APPROVAL
                )
            else ->
                ComposerPermissionPillSpec(
                    labelRes = R.string.chat_composer_perm_agy_default,
                    isLocked = false,
                    platform = platform,
                    glyph = PermissionGlyphKind.SHIELD,
                    posture = PermissionPostureTone.DEFAULT
                )
        }
    }
}

/**
 * Resolves universal security icon-only posture tint across all active skins
 * with zero colored background fill and zero GlassProbe hits (ISS-270):
 * - FULL_HIGH_RISK (`danger-full-access + never`, `eager + turbo`): Alert Red-Orange (`tokens.danger`)
 * - FULL_AUTO (`full`, `danger-full-access`, `eager`, `never`, `turbo`): Warning Amber (`tokens.warn`, NEVER green!)
 * - BALANCED (`workspace`, `workspace-write`, `sandbox`): Safe Guarded Teal-Green (`tokens.live`)
 * - ASK_OR_APPROVAL (`approval`, `on-request`, `auto`): Protective Calm Blue
 * - READONLY_LOCKED / DEFAULT (`readonly`, `read-only`, `off`): Calm neutral muted ink
 */
internal fun resolvePermissionPostureTint(
    posture: PermissionPostureTone,
    tokens: UiSkinTokens
): Color = if (tokens.capabilities.floatingChrome) {
    when (posture) {
        PermissionPostureTone.FULL_HIGH_RISK -> tokens.colors.danger
        PermissionPostureTone.FULL_AUTO -> if (tokens.night) Color(0xFFF2A650) else Color(0xFFE58D2E)
        PermissionPostureTone.BALANCED -> if (tokens.night) Color(0xFF4EF6B8) else Color(0xFF14B88A)
        PermissionPostureTone.ASK_OR_APPROVAL -> if (tokens.night) Color(0xFF3294FF) else Color(0xFF2684F0)
        PermissionPostureTone.READONLY_LOCKED,
        PermissionPostureTone.DEFAULT -> tokens.colors.inkPrimary.copy(alpha = 0.84f)
    }
} else {
    when (posture) {
        PermissionPostureTone.FULL_HIGH_RISK -> tokens.colors.danger
        PermissionPostureTone.FULL_AUTO -> tokens.colors.warn
        PermissionPostureTone.BALANCED -> tokens.colors.live
        PermissionPostureTone.ASK_OR_APPROVAL -> BuiltInSkinsBootstrap.resolveTokens(
            skinId = tokens.skinId,
            night = tokens.night,
            palette = "sky"
        ).colors.accent
        PermissionPostureTone.READONLY_LOCKED,
        PermissionPostureTone.DEFAULT -> tokens.colors.inkSecondary
    }
}

internal fun resolvePermissionPostureTint(
    posture: PermissionPostureTone,
    paper: Boolean,
    night: Boolean,
    palette: String
): Color = resolvePermissionPostureTint(
    posture = posture,
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette
    )
)

/**
 * Pure Canvas 3-posture vector icon family (Lock / Shield / Alert-Shield) for permission controls
 * and info cards (0 emoji, 0 GlassProbe).
 */
@Composable
internal fun ComposerPermissionShieldIcon(
    locked: Boolean,
    tint: Color,
    size: Dp = 13.dp,
    glyph: PermissionGlyphKind = if (locked) PermissionGlyphKind.LOCK else PermissionGlyphKind.SHIELD,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sw = 1.45.dp.toPx()
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (glyph) {
            PermissionGlyphKind.LOCK -> {
                val shackle = Path().apply {
                    moveTo(w * 0.30f, h * 0.46f)
                    lineTo(w * 0.30f, h * 0.32f)
                    cubicTo(w * 0.30f, h * 0.14f, w * 0.70f, h * 0.14f, w * 0.70f, h * 0.32f)
                    lineTo(w * 0.70f, h * 0.46f)
                }
                drawPath(shackle, tint, style = stroke)
                drawRoundRect(
                    color = tint,
                    topLeft = Offset(w * 0.20f, h * 0.46f),
                    size = Size(w * 0.60f, h * 0.40f),
                    cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx()),
                    style = stroke
                )
            }
            PermissionGlyphKind.SHIELD -> {
                val shield = Path().apply {
                    moveTo(w * 0.50f, h * 0.12f)
                    lineTo(w * 0.84f, h * 0.25f)
                    lineTo(w * 0.84f, h * 0.51f)
                    quadraticTo(w * 0.84f, h * 0.75f, w * 0.50f, h * 0.88f)
                    quadraticTo(w * 0.16f, h * 0.75f, w * 0.16f, h * 0.51f)
                    lineTo(w * 0.16f, h * 0.25f)
                    close()
                }
                val check = Path().apply {
                    moveTo(w * 0.37f, h * 0.50f)
                    lineTo(w * 0.47f, h * 0.60f)
                    lineTo(w * 0.64f, h * 0.40f)
                }
                drawPath(shield, tint, style = stroke)
                drawPath(check, tint, style = stroke)
            }
            PermissionGlyphKind.SHIELD_ALERT -> {
                val shield = Path().apply {
                    moveTo(w * 0.50f, h * 0.11f)
                    lineTo(w * 0.84f, h * 0.24f)
                    lineTo(w * 0.84f, h * 0.51f)
                    quadraticTo(w * 0.84f, h * 0.75f, w * 0.50f, h * 0.89f)
                    quadraticTo(w * 0.16f, h * 0.75f, w * 0.16f, h * 0.51f)
                    lineTo(w * 0.16f, h * 0.24f)
                    close()
                }
                drawPath(shield, tint, style = stroke)
                drawLine(
                    color = tint,
                    start = Offset(w * 0.50f, h * 0.30f),
                    end = Offset(w * 0.50f, h * 0.51f),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
                drawCircle(
                    color = tint,
                    radius = (sw * 0.58f).coerceAtLeast(1.dp.toPx() * 0.75f),
                    center = Offset(w * 0.50f, h * 0.69f)
                )
            }
        }
    }
}

/**
 * Compact, zero-truncation PURE-ICON 1-tap Permission Shield button for Chat Header Row 2 (P-1MS + ISS-268).
 * Fixed 28dp (glass) / 26dp (paper) width with zero text labels so it never truncates in ZH or EN
 * and leaves the bottom composer toolbar clean and airy.
 */
@Composable
internal fun ChatHeaderPermissionShieldButton(
    session: SessionProjection,
    environment: SessionTelemetryModels.TelemetryEnvironment?,
    online: Boolean,
    @Suppress("UNUSED_PARAMETER") paper: Boolean,
    night: Boolean,
    palette: String,
    pillHeight: Dp = ChatTopBarMetrics.secondRowPillHeight,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val platform = remember(session.agent, session.id) {
        resolveComposerPermissionPlatform(session.agent, session.id)
    } ?: return

    val androidCtx = LocalContext.current
    val codexSnapshots by CodexSessionPermissionsCache.snapshots.collectAsState()
    val agySnapshot by AntigravityGlobalPermissionsStore.snapshot.collectAsState()

    // Lightweight one-shot warm fetch for Antigravity global permissions so the icon posture tint stays live
    LaunchedEffect(platform, online, agySnapshot == null, environment?.terminalAutoExecution) {
        if (platform == ComposerPermissionPlatform.ANTIGRAVITY &&
            online &&
            agySnapshot == null &&
            environment?.terminalAutoExecution.isNullOrBlank()
        ) {
            fetchAntigravityPermissions(androidCtx)
        }
    }

    val codexCached = codexSnapshots[session.id.trim()]
    val spec = remember(platform, codexCached, agySnapshot, environment) {
        when (platform) {
            ComposerPermissionPlatform.CODEX -> resolveComposerPermissionPillSpec(
                platform = platform,
                permissionMode = codexCached?.permissionMode ?: environment?.permission,
                sandbox = codexCached?.sandbox,
                approvalPolicy = codexCached?.approvalPolicy
            )
            ComposerPermissionPlatform.ANTIGRAVITY -> resolveComposerPermissionPillSpec(
                platform = platform,
                permissionMode = agySnapshot?.permissionMode ?: environment?.permission,
                terminalAutoExecution = agySnapshot?.terminalAutoExecution ?: environment?.terminalAutoExecution,
                artifactReviewMode = agySnapshot?.artifactReviewMode ?: environment?.artifactReviewMode
            )
        }
    }

    val label = stringResource(spec.labelRes)
    val contentDesc = stringResource(
        if (platform == ComposerPermissionPlatform.ANTIGRAVITY) R.string.chat_composer_perm_desc_agy
        else R.string.chat_composer_perm_desc_codex,
        label
    )
    val provider = LocalUiSurfaceProvider.current
    val activeTokens = LocalUiSkinTokens.current
    val skinTokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(provider, night, palette) {
            provider.resolveTokens(night = night, palette = palette)
        }
    }
    val iconTint = resolvePermissionPostureTint(
        posture = spec.posture,
        tokens = skinTokens
    )
    val buttonWidth = ChatTopBarMetrics.SECOND_ROW_PERMISSION_BUTTON_WIDTH_DP.dp
    val clipShape = skinTokens.shapes.badge

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .width(buttonWidth)
            .height(pillHeight)
            .clip(clipShape)
            .semantics { contentDescription = contentDesc }
            .clickable(onClick = onClick)
    ) {
        ComposerPermissionShieldIcon(
            locked = spec.isLocked,
            tint = iconTint,
            size = 13.5.dp,
            glyph = spec.glyph
        )
    }
}
