package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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

/**
 * Unit & contract tests for ISS-260 (Antigravity Platform-Global Permissions) and
 * ISS-261 (Chat Header & Bottom Composer Spatial Redesign + Session Info Card).
 */
class AntigravityPermissionsTest {

    private fun readMainSource(relPath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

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
                    val greenColor = if (paper) JournalPaper.pine(night) else DreamColors.presenceMint(night)
                    val warnColor = if (paper) JournalPaper.warn(night) else DreamColors.presenceAmber(night)
                    val alertColor = if (paper) JournalPaper.vermilion(night) else DreamColors.Danger
                    val blueColor = if (paper) JournalPaper.blue(night) else DreamColors.presenceSky(night)
                    val mutedColor = if (paper) JournalPaper.inkMuted(night) else DreamColors.chatSecondary(night, palette)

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

        // ISS-270: Authentic native platform naming verified in both EN and ZH string resources
        for (resFile in listOf("src/main/res/values/strings_chat.xml", "src/main/res/values-zh/strings_chat.xml")) {
            val xml = File(resFile).readText(Charsets.UTF_8)
            assertTrue("$resFile must expose native Antigravity Off", xml.contains("<string name=\"chat_agy_perm_seg_terminal_off\">Off</string>"))
            assertTrue("$resFile must expose native Antigravity Auto", xml.contains("<string name=\"chat_agy_perm_seg_terminal_auto\">Auto</string>"))
            assertTrue("$resFile must expose native Antigravity Sandbox", xml.contains("<string name=\"chat_agy_perm_seg_terminal_sandbox\">Sandbox</string>"))
            assertTrue("$resFile must expose native Antigravity Turbo", xml.contains("<string name=\"chat_agy_perm_seg_terminal_eager\">Turbo</string>"))
            assertTrue("$resFile must expose native Antigravity Request Review", xml.contains("<string name=\"chat_agy_perm_seg_artifact_always\">Request Review</string>"))
            assertTrue("$resFile must expose native Antigravity Agent Decides", xml.contains("<string name=\"chat_agy_perm_seg_artifact_auto\">Agent Decides</string>"))
            assertTrue("$resFile must expose native Antigravity Always Proceed", xml.contains("<string name=\"chat_agy_perm_seg_artifact_turbo\">Always Proceed</string>"))
            assertTrue("$resFile must expose native Codex read-only", xml.contains("<string name=\"chat_codex_perm_seg_sandbox_readonly\">read-only</string>"))
            assertTrue("$resFile must expose native Codex workspace-write", xml.contains("<string name=\"chat_codex_perm_seg_sandbox_workspace\">workspace-write</string>"))
            assertTrue("$resFile must expose native Codex full-access", xml.contains("<string name=\"chat_codex_perm_seg_sandbox_full\">full-access</string>"))
            assertTrue("$resFile must expose native Codex on-request", xml.contains("<string name=\"chat_codex_perm_seg_approval_on_request\">on-request</string>"))
            assertTrue("$resFile must expose native Codex untrusted", xml.contains("<string name=\"chat_codex_perm_seg_approval_untrusted\">untrusted</string>"))
            assertTrue("$resFile must expose native Codex never", xml.contains("<string name=\"chat_codex_perm_seg_approval_never\">never</string>"))
        }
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

        // Strict redline checks on all newly created files
        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val constValResRegex = Regex("""\bconst\s+val\b[^\n=]*=\s*R\.""")
        val heavyGlassRegex = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val emojiRegex = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        val cjkStringRegex = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")

        val newFiles = listOf(
            "feature/workbench/AntigravityPermissionsModels.kt",
            "feature/workbench/AntigravityPermissionsSheet.kt",
            "feature/workbench/SessionInfoSheet.kt",
            "feature/workbench/chrome/ComposerPermissionPill.kt"
        )
        for (rel in newFiles) {
            val raw = readMainSource(rel)
            val codeOnly = stripComments(raw)
            assertFalse("$rel must never reference $forbiddenSkinToken", raw.contains(forbiddenSkinToken))
            assertFalse("$rel must never assign R.* to const val", constValResRegex.containsMatchIn(codeOnly))
            assertFalse("$rel must never use Material surfaceVariant", codeOnly.contains("surfaceVariant"))
            assertFalse("$rel must never call liquidGlass/drawBackdrop/GlassProbe", heavyGlassRegex.containsMatchIn(codeOnly))
            assertFalse("$rel must never contain emoji", emojiRegex.containsMatchIn(raw))
            assertFalse("$rel must have zero hardcoded Chinese string literals", cjkStringRegex.containsMatchIn(codeOnly))
        }

        // Verify top bars removed permanent Day/Night icon & dead idle subtitle, and open SessionInfoSheet on title tap
        for (rel in listOf("feature/map/chat/ArchipelagoChatTopBar.kt", "feature/journal/chat/JournalChatTopBar.kt")) {
            val code = stripComments(readMainSource(rel))
            assertFalse("$rel must no longer render DayNightLineIcon directly in Row 1", code.contains("DayNightLineIcon("))
            assertFalse("$rel must no longer render resolveChatTopBarSubtitle dead row", code.contains("resolveChatTopBarSubtitle("))
            assertTrue("$rel must open SessionInfoSheet when tapping title", code.contains("onOpenSessionInfo()"))
            assertTrue("$rel must use 2-line session title", code.contains("ChatTopBarMetrics.TOP_BAR_TITLE_MAX_LINES"))
            assertTrue("$rel must use compact slim back chevron", code.contains("ChatTopBarBackChevronIcon("))
            assertTrue("$rel must apply generous back hit target", code.contains("TOP_BAR_BACK_HIT_TARGET_WIDTH_DP"))
        }

        // Verify overflow menu & all 4 Antigravity permission entry points are wired
        val overflowCode = stripComments(readMainSource("feature/workbench/chrome/ChatOverflowMenu.kt"))
        assertTrue(overflowCode.contains("ChatTopBarMenuAction.TOGGLE_NIGHT"))
        assertTrue(overflowCode.contains("DayNightLineIcon("))
        assertTrue(overflowCode.contains("ChatTopBarMenuAction.ANTIGRAVITY_PERMISSIONS"))

        // P-1MS + ISS-268: Bottom composers stay clean & airy ([+] [/] [⤢], full-width input text); pure-icon shield lives in Header Row 2
        val glassComposer = stripComments(readMainSource("feature/map/chat/ArchipelagoChatComposer.kt"))
        val paperComposer = stripComments(readMainSource("feature/journal/chat/JournalChatComposer.kt"))
        assertFalse("Glass composer must not crowd footer with permission text pill", glassComposer.contains("ComposerPermissionPill("))
        assertFalse("Paper composer must not crowd footer with permission text pill", paperComposer.contains("ComposerPermissionPill("))
        assertFalse("Glass composer must not reserve right-side corner expand column", glassComposer.contains("end = 42.dp"))
        assertFalse("Paper composer must not reserve right-side corner expand column", paperComposer.contains("end = 38.dp"))
        assertTrue("Glass composer must host expand button in bottom toolbar", glassComposer.contains("ComposerExpandIcon("))
        assertTrue("Paper composer must host expand button in bottom toolbar", paperComposer.contains("ComposerExpandIcon("))

        val glassRow2 = stripComments(readMainSource("feature/workbench/WorkbenchChatChrome.kt"))
        val paperRow2 = stripComments(readMainSource("feature/journal/chat/JournalTelemetryRuleBar.kt"))
        assertTrue("Glass Row 2 must host pure-icon permission shield", glassRow2.contains("ChatHeaderPermissionShieldButton("))
        assertTrue("Paper Row 2 must host pure-icon permission shield", paperRow2.contains("ChatHeaderPermissionShieldButton("))

        // P-1MV + ISS-270: Antigravity permissions sheet uses clean native segmented controls without clutter
        val agySheet = stripComments(readMainSource("feature/workbench/AntigravityPermissionsSheet.kt"))
        assertTrue("AntigravityPermissionsSheet must use horizontal PermissionSegmentedControlGroup", agySheet.contains("PermissionSegmentedControlGroup("))
        assertTrue("AntigravityPermissionsSheet must smoothly reveal CTA via AnimatedVisibility", agySheet.contains("AnimatedVisibility("))
        assertTrue("AntigravityPermissionsSheet must set higher-legibility glassContainerColor", agySheet.contains("glassContainerColor ="))
        assertFalse("AntigravityPermissionsSheet must not render disabled up-to-date button", agySheet.contains("chat_perm_cta_up_to_date"))
        assertFalse("AntigravityPermissionsSheet must not clutter header with source/baseline subtitle", agySheet.contains("chat_agy_perm_subtitle_with_baseline"))
        assertFalse("AntigravityPermissionsSheet must not render per-group explanatory paragraphs", agySheet.contains("resolveAntigravityTerminalDescRes("))

        val quotaSheet = stripComments(readMainSource("feature/workbench/WorkbenchQuotaContextSheet.kt"))
        assertTrue(quotaSheet.contains("AntigravityPermissionsSheet("))

        val glassSettings = stripComments(readMainSource("feature/workbench/PocketSettingsSheet.kt"))
        val paperSettings = stripComments(readMainSource("core/theme/sheet/PaperSettingsPage.kt"))
        assertTrue(glassSettings.contains("settings_agy_global_permissions"))
        assertTrue(paperSettings.contains("settings_agy_global_permissions"))

        val mainActivity = stripComments(readMainSource("MainActivity.kt"))
        assertTrue(mainActivity.contains("AntigravityPermissionsSheet("))

        val hubSheet = stripComments(readMainSource("feature/workbench/ProjectHubSheet.kt"))
        assertTrue("The visit's project and its current alias directory must participate in scope filtering", hubSheet.contains("remember(rawState.projectHub, rawState.projects, visitProject)"))
        assertTrue("ISS-267: ProjectHubSheet must defer initial auto-refresh past entrance animation", hubSheet.contains("delay(320L)"))
        assertTrue("ISS-267: ProjectHubSheet must memoize effectiveMissions", hubSheet.contains("remember(hub) { hub.effectiveMissions() }"))
    }
}
