package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.paper.PaperMaterialSource
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens

/**
 * Unit & contract tests for ISS-260 (Antigravity Platform-Global Permissions) and
 * ISS-261 (Chat Header & Bottom Composer Spatial Redesign + Session Info Card).
 */
class AntigravityPermissionsTest {

    @Test
    fun parsesAntigravityPlatformGlobalSnapshotWithIdeBaselineAndOptions() {
        val json = JSONObject().apply {
            put("scope", "platform")
            put("platform", "antigravity")
            put("terminalAutoExecution", "eager")
            put("artifactReviewMode", "always")
            put("permissionMode", "full")
            put(
                "options",
                JSONObject().apply {
                    put("terminalAutoExecution", JSONArray(listOf("off", "auto", "sandbox", "eager")))
                    put("artifactReviewMode", JSONArray(listOf("always", "auto", "turbo")))
                }
            )
            put("writable", true)
            put("effective", "next_turn")
            put("revision", "0123456789abcdef0123456789abcdef")
            put("source", "gateway_global")
            put(
                "ideBaseline",
                JSONObject().apply {
                    put("terminalAutoExecution", "auto")
                    put("artifactReviewMode", "always")
                    put("secureMode", true)
                    put("allowNonWorkspaceFiles", true)
                    put("allowGitignoreFiles", false)
                }
            )
            put("reason", JSONObject.NULL)
            put("replayed", false)
        }

        val snap = parseAntigravityPlatformPermissions(json)
        assertEquals("platform", snap.scope)
        assertEquals("antigravity", snap.platform)
        assertEquals("eager", snap.terminalAutoExecution)
        assertEquals("always", snap.artifactReviewMode)
        assertEquals("full", snap.permissionMode)
        assertEquals(listOf("off", "auto", "sandbox", "eager"), snap.terminalAutoExecutionOptions)
        assertEquals(listOf("always", "auto", "turbo"), snap.artifactReviewModeOptions)
        assertTrue(snap.writable)
        assertEquals("next_turn", snap.effective)
        assertEquals("0123456789abcdef0123456789abcdef", snap.revision)
        assertEquals("gateway_global", snap.source)
        assertTrue(snap.isGatewayGlobalOverride)
        assertNull(snap.reason)
        assertFalse(snap.replayed)

        val baseline = snap.ideBaseline
        assertNotNull(baseline)
        assertEquals("auto", baseline?.terminalAutoExecution)
        assertEquals("always", baseline?.artifactReviewMode)
        assertTrue(baseline?.secureMode == true)
        assertTrue(baseline?.allowNonWorkspaceFiles == true)
        assertFalse(baseline?.allowGitignoreFiles == true)

        // IDE global source must not flag gateway_global override
        val ideJson = JSONObject(json.toString()).put("source", "ide_global")
        val ideSnap = parseAntigravityPlatformPermissions(ideJson)
        assertEquals("ide_global", ideSnap.source)
        assertFalse(ideSnap.isGatewayGlobalOverride)
    }

    @Test
    fun buildsPatchPayloadsForNormalUpdateAndFollowIdeResetWithRetrySafeOperationIds() {
        val normalBody = buildAntigravityPermissionsPatchBody(
            operationId = "op-agy-1",
            expectedRevision = "rev-1",
            terminalAutoExecution = "auto",
            artifactReviewMode = "always",
            followIde = false
        )
        assertEquals("op-agy-1", normalBody.getString("operationId"))
        assertEquals("rev-1", normalBody.getString("expectedRevision"))
        assertEquals("auto", normalBody.getString("terminalAutoExecution"))
        assertEquals("always", normalBody.getString("artifactReviewMode"))
        assertFalse(normalBody.has("followIde"))

        val singleFieldBody = buildAntigravityPermissionsPatchBody(
            operationId = "op-agy-2",
            expectedRevision = "rev-1",
            terminalAutoExecution = "sandbox",
            artifactReviewMode = null
        )
        assertEquals("sandbox", singleFieldBody.getString("terminalAutoExecution"))
        assertFalse(singleFieldBody.has("artifactReviewMode"))

        val followIdeBody = buildAntigravityPermissionsPatchBody(
            operationId = "op-agy-3",
            expectedRevision = "rev-2",
            terminalAutoExecution = "eager",
            artifactReviewMode = "turbo",
            followIde = true
        )
        assertEquals("op-agy-3", followIdeBody.getString("operationId"))
        assertEquals("rev-2", followIdeBody.getString("expectedRevision"))
        assertTrue(followIdeBody.getBoolean("followIde"))
        assertFalse("followIde reset must omit terminalAutoExecution", followIdeBody.has("terminalAutoExecution"))
        assertFalse("followIde reset must omit artifactReviewMode", followIdeBody.has("artifactReviewMode"))

        assertEquals("/api/agents/antigravity/permissions", ANTIGRAVITY_PERMISSIONS_PATH)

        var seq = 0
        val tracker = AntigravityPermissionOperationIdTracker { "agy-op-${++seq}" }
        val first = tracker.operationIdFor("rev-1", "auto", "always", followIde = false)
        val retrySame = tracker.operationIdFor("rev-1", "auto", "always", followIde = false)
        assertEquals(first, retrySame)

        val switchedToFollowIde = tracker.operationIdFor("rev-1", "auto", "always", followIde = true)
        assertNotEquals(first, switchedToFollowIde)

        val changedRev = tracker.operationIdFor("rev-2", "auto", "always", followIde = true)
        assertNotEquals(switchedToFollowIde, changedRev)

        tracker.reset()
        val afterReset = tracker.operationIdFor("rev-2", "auto", "always", followIde = true)
        assertNotEquals(changedRev, afterReset)

        // High-risk detection & error classification
        assertTrue(isHighRiskAntigravityPolicyCombination("eager", "turbo"))
        assertFalse(isHighRiskAntigravityPolicyCombination("eager", "always"))
        assertFalse(isHighRiskAntigravityPolicyCombination("auto", "turbo"))
        assertTrue(classifyAntigravityPermissionsPatchError(409, "PERMISSIONS_CHANGED", "") is AntigravityPermissionsPatchResult.ConflictReloadRequired)
        assertTrue(classifyAntigravityPermissionsPatchError(502, "PERMISSIONS_UNCONFIRMED", "") is AntigravityPermissionsPatchResult.UnconfirmedRefreshRequired)
        assertTrue(classifyAntigravityPermissionsPatchError(422, "PERMISSIONS_REJECTED", "") is AntigravityPermissionsPatchResult.Failure)
        assertEquals(R.string.chat_agy_perm_source_ide_global, resolveAntigravitySourceLabelRes("ide_global"))
        assertEquals(R.string.chat_agy_perm_source_gateway_global, resolveAntigravitySourceLabelRes("gateway_global"))
    }

    @Test
    fun parsesTelemetryEnvironmentAntigravityGlobalPermissionFields() {
        val env = SessionTelemetryModels.parseEnvironmentMap(
            mapOf(
                "workspace" to "agent-pocket",
                "branch" to "feat/p1me-iss261-chat-chrome",
                "worktree" to true,
                "permission" to "full",
                "permissionSource" to "gateway_global",
                "permissionEffective" to "next_turn",
                "permissionScope" to "platform",
                "terminalAutoExecution" to "eager",
                "artifactReviewMode" to "always"
            )
        )
        assertNotNull(env)
        assertEquals("platform", env?.permissionScope)
        assertEquals("gateway_global", env?.permissionSource)
        assertEquals("next_turn", env?.permissionEffective)
        assertEquals("eager", env?.terminalAutoExecution)
        assertEquals("always", env?.artifactReviewMode)
        assertEquals("full", env?.permission)
    }

    @Test
    fun composerPermissionPillVisibilityAndLabelMappingAcrossAllPlatforms() {
        assertEquals(ComposerPermissionPlatform.CODEX, resolveComposerPermissionPlatform("codex", "any"))
        assertEquals(ComposerPermissionPlatform.CODEX, resolveComposerPermissionPlatform("unknown", "codex:123"))
        assertEquals(ComposerPermissionPlatform.ANTIGRAVITY, resolveComposerPermissionPlatform("antigravity", "any"))
        assertEquals(ComposerPermissionPlatform.ANTIGRAVITY, resolveComposerPermissionPlatform("unknown", "antigravity:abc"))
        assertNull(resolveComposerPermissionPlatform("lumi", "lumi:1"))
        assertNull(resolveComposerPermissionPlatform("aistudio", "aistudio:1"))
        assertNull(resolveComposerPermissionPlatform("apm", "apm:1"))

        // Codex unified 3-posture glyph & security tone mapping (ISS-268 + ISS-270)
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_full, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_AUTO),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "full")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_full, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_AUTO),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, null, sandbox = "danger-full-access", approvalPolicy = "on-request")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_full, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_HIGH_RISK),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "full", sandbox = "danger-full-access", approvalPolicy = "never")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_workspace, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_AUTO),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "workspace", sandbox = "workspace-write", approvalPolicy = "never")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_workspace, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.BALANCED),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "workspace")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_approval, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.ASK_OR_APPROVAL),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "approval")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_readonly, isLocked = true, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.LOCK, posture = PermissionPostureTone.READONLY_LOCKED),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, "readonly")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_readonly, isLocked = true, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.LOCK, posture = PermissionPostureTone.READONLY_LOCKED),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, null, sandbox = "read-only", approvalPolicy = "untrusted")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_codex_default, isLocked = false, platform = ComposerPermissionPlatform.CODEX, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.DEFAULT),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.CODEX, null)
        )

        // Antigravity unified 3-posture glyph & security tone mapping (ISS-268 + ISS-270)
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_turbo, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_HIGH_RISK),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "full", "eager", "turbo")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_auto, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_AUTO),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "full", "eager", "always")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_turbo, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD_ALERT, posture = PermissionPostureTone.FULL_AUTO),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "approval", "auto", "turbo")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_sandbox, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.BALANCED),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "workspace", "sandbox", "always")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_smart, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.ASK_OR_APPROVAL),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "approval", "auto", "always")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_ask, isLocked = true, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.LOCK, posture = PermissionPostureTone.READONLY_LOCKED),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, "readonly", "off", "always")
        )
        assertEquals(
            ComposerPermissionPillSpec(R.string.chat_composer_perm_agy_default, isLocked = false, platform = ComposerPermissionPlatform.ANTIGRAVITY, glyph = PermissionGlyphKind.SHIELD, posture = PermissionPostureTone.DEFAULT),
            resolveComposerPermissionPillSpec(ComposerPermissionPlatform.ANTIGRAVITY, null, null, null)
        )

        // ISS-270: High-privilege modes NEVER map to green/mint across BOTH skins, ALL palettes, day & night
        for (paper in listOf(false, true)) {
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val glassTokens = resolveGlassUiSkinTokens(night = night, palette = palette)
                    val paperStock = PaperMaterialSource.resolve(night)
                    val greenColor = if (paper) paperStock.pine else if (night) SessionDisplayStatusResolver.RunningDark else SessionDisplayStatusResolver.RunningLight
                    val warnColor = if (paper) paperStock.warn else if (night) SessionDisplayStatusResolver.WaitingDark else SessionDisplayStatusResolver.WaitingLight
                    val alertColor = if (paper) paperStock.vermilion else glassTokens.colors.danger
                    val blueColor = if (paper) paperStock.blue else if (night) SessionDisplayStatusResolver.BackgroundActiveDark else SessionDisplayStatusResolver.BackgroundActiveLight
                    val mutedColor = if (paper) paperStock.inkMuted else glassTokens.colors.inkPrimary.copy(alpha = 0.84f)

                    val fullAutoTint = resolvePermissionPostureTint(PermissionPostureTone.FULL_AUTO, paper, night, palette)
                    val highRiskTint = resolvePermissionPostureTint(PermissionPostureTone.FULL_HIGH_RISK, paper, night, palette)
                    assertNotEquals("FULL_AUTO must NEVER render green (paper=$paper, night=$night, $palette)", greenColor, fullAutoTint)
                    assertNotEquals("FULL_HIGH_RISK must NEVER render green (paper=$paper, night=$night, $palette)", greenColor, highRiskTint)
                    assertEquals(warnColor, fullAutoTint)
                    assertEquals(alertColor, highRiskTint)
                    assertEquals(greenColor, resolvePermissionPostureTint(PermissionPostureTone.BALANCED, paper, night, palette))
                    assertEquals(blueColor, resolvePermissionPostureTint(PermissionPostureTone.ASK_OR_APPROVAL, paper, night, palette))
                    assertEquals(mutedColor, resolvePermissionPostureTint(PermissionPostureTone.READONLY_LOCKED, paper, night, palette))
                    assertEquals(mutedColor, resolvePermissionPostureTint(PermissionPostureTone.DEFAULT, paper, night, palette))
                }
            }
        }

        // ISS-270: Native platform segment tones & labels
        assertEquals(PermissionSegmentTone.WARN, resolveAntigravityTerminalSegmentTone("eager", highRiskCombo = false))
        assertEquals(PermissionSegmentTone.DANGER, resolveAntigravityTerminalSegmentTone("eager", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.NORMAL, resolveAntigravityTerminalSegmentTone("sandbox", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.WARN, resolveAntigravityArtifactSegmentTone("turbo", highRiskCombo = false))
        assertEquals(PermissionSegmentTone.DANGER, resolveAntigravityArtifactSegmentTone("turbo", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.NORMAL, resolveAntigravityArtifactSegmentTone("always", highRiskCombo = true))

        assertEquals(R.string.chat_agy_perm_seg_terminal_off, resolveAntigravityTerminalSegmentLabelRes("off"))
        assertEquals(R.string.chat_agy_perm_seg_terminal_auto, resolveAntigravityTerminalSegmentLabelRes("auto"))
        assertEquals(R.string.chat_agy_perm_seg_terminal_sandbox, resolveAntigravityTerminalSegmentLabelRes("sandbox"))
        assertEquals(R.string.chat_agy_perm_seg_terminal_eager, resolveAntigravityTerminalSegmentLabelRes("eager"))
        assertEquals(R.string.chat_agy_perm_seg_artifact_always, resolveAntigravityArtifactSegmentLabelRes("always"))
        assertEquals(R.string.chat_agy_perm_seg_artifact_auto, resolveAntigravityArtifactSegmentLabelRes("auto"))
        assertEquals(R.string.chat_agy_perm_seg_artifact_turbo, resolveAntigravityArtifactSegmentLabelRes("turbo"))
        assertEquals(R.string.chat_agy_perm_source_override_short, resolveAntigravitySourceShortLabelRes("gateway_global"))
        assertEquals(R.string.chat_agy_perm_source_ide_short, resolveAntigravitySourceShortLabelRes("ide_global"))

    }

    @Test
    fun topBarSpatialRedesignBackHitTargetOverflowNightAndComposerWiringPassAllRedlines() {
        // Back button compact visual width + generous hit target
        assertEquals(24, ChatTopBarMetrics.TOP_BAR_BACK_VISUAL_WIDTH_DP)
        assertTrue(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_WIDTH_DP >= 42)
        assertTrue(ChatTopBarMetrics.TOP_BAR_BACK_HIT_TARGET_HEIGHT_DP >= 42)
        assertEquals(2, ChatTopBarMetrics.TOP_BAR_AUX_BUTTON_COUNT)
        assertEquals(2, ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES)

        // Day/Night in overflow menu stays open (live preview), Antigravity permissions dismisses menu
        assertFalse(ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.TOGGLE_NIGHT))
        assertTrue(ChatTopBarMenuPolicy.shouldDismissOnSelect(ChatTopBarMenuAction.ANTIGRAVITY_PERMISSIONS))

        // Paper 0-GlassProbe runtime verification
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val style = resolveCodexPolicySectionStyle(paper = true, night = night, palette = palette)
                    Modifier.journalStamp(night = night, tint = style.accentInk, selected = true, cornerRadius = 6.dp)
                    Modifier.journalIconButton(night = night, cornerRadius = 7.dp)
                }
            }
            assertEquals("Paper Journal permission controls must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

    }
}
