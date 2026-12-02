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

class CodexSessionPermissionsTest {

    private fun readMainSource(relPath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    @Test
    fun parsesOwnerWritableSnapshotWithLastTurnMismatchAndNamedProfile() {
        val json = JSONObject().apply {
            put("scope", "session")
            put("sandbox", "workspace-write")
            put("approvalPolicy", "on-request")
            put("permissionMode", "approval")
            put(
                "options",
                JSONObject().apply {
                    put("sandbox", JSONArray(listOf("read-only", "workspace-write", "danger-full-access")))
                    put("approvalPolicy", JSONArray(listOf("on-request", "untrusted", "never")))
                }
            )
            put("writable", true)
            put("effective", "next_turn")
            put("revision", "0123456789abcdef0123456789abcdef")
            put("source", "owner")
            put("namedProfile", "workspace-default")
            put("reason", JSONObject.NULL)
            put("replayed", true)
            put(
                "lastTurn",
                JSONObject().apply {
                    put("turnId", "01a22100-0000-7000-8000-000000000001")
                    put("observedAt", "2026-12-01T11:23:59.146Z")
                    put("sandbox", "read-only")
                    put("approvalPolicy", "never")
                    put("permissionMode", "readonly")
                }
            )
        }

        val snap = parseCodexSessionPermissions(json)
        assertEquals("session", snap.scope)
        assertEquals("workspace-write", snap.sandbox)
        assertEquals("on-request", snap.approvalPolicy)
        assertEquals("approval", snap.permissionMode)
        assertEquals(listOf("read-only", "workspace-write", "danger-full-access"), snap.sandboxOptions)
        assertEquals(listOf("on-request", "untrusted", "never"), snap.approvalPolicyOptions)
        assertTrue(snap.writable)
        assertEquals("next_turn", snap.effective)
        assertEquals("0123456789abcdef0123456789abcdef", snap.revision)
        assertEquals("owner", snap.source)
        assertEquals("workspace-default", snap.namedProfile)
        assertNull(snap.reason)
        assertTrue(snap.replayed)
        assertNotNull(snap.lastTurn)
        assertEquals("01a22100-0000-7000-8000-000000000001", snap.lastTurn?.turnId)
        assertEquals("read-only", snap.lastTurn?.sandbox)
        assertEquals("never", snap.lastTurn?.approvalPolicy)
        assertEquals("readonly", snap.lastTurn?.permissionMode)
        assertTrue("Mismatch between lastTurn and next_turn policy must be detected", snap.hasLastTurnMismatch())
    }

    @Test
    fun parsesRolloutCreationAndUnknownReadOnlySnapshotsCleanly() {
        // 1. rollout (read-only, upgrade required, matching lastTurn, external/historical values)
        val rolloutJson = JSONObject().apply {
            put("scope", "session")
            put("sandbox", "external-sandbox")
            put("approvalPolicy", "unless-trusted")
            put("permissionMode", "approval")
            put(
                "options",
                JSONObject().apply {
                    put("sandbox", JSONArray(listOf("read-only", "workspace-write", "danger-full-access")))
                    put("approvalPolicy", JSONArray(listOf("on-request", "untrusted", "never")))
                }
            )
            put("writable", false)
            put("effective", "last_turn")
            put("revision", JSONObject.NULL)
            put("source", "rollout")
            put("namedProfile", JSONObject.NULL)
            put("reason", "PERMISSIONS_OWNER_UPGRADE_REQUIRED")
            put(
                "lastTurn",
                JSONObject().apply {
                    put("turnId", "turn-rollout-1")
                    put("observedAt", "2026-12-01T11:20:00Z")
                    put("sandbox", "external-sandbox")
                    put("approvalPolicy", "unless-trusted")
                    put("permissionMode", "approval")
                }
            )
        }
        val rollout = parseCodexSessionPermissions(rolloutJson)
        assertFalse(rollout.writable)
        assertEquals("rollout", rollout.source)
        assertEquals("last_turn", rollout.effective)
        assertNull(rollout.revision)
        assertNull(rollout.namedProfile)
        assertEquals("PERMISSIONS_OWNER_UPGRADE_REQUIRED", rollout.reason)
        assertFalse("Matching rollout lastTurn must not flag mismatch", rollout.hasLastTurnMismatch())
        assertEquals(R.string.chat_codex_perm_sandbox_external, resolveCodexSandboxLabelRes("external-sandbox"))
        assertEquals(R.string.chat_codex_perm_approval_unless_trusted, resolveCodexApprovalLabelRes("unless-trusted"))
        assertEquals(R.string.chat_codex_perm_approval_granular, resolveCodexApprovalLabelRes("granular"))
        assertEquals(R.string.chat_codex_perm_approval_on_failure, resolveCodexApprovalLabelRes("on-failure"))

        // 2. creation (no lastTurn yet, snapshot missing)
        val creationJson = JSONObject().apply {
            put("scope", "session")
            put("sandbox", "workspace-write")
            put("approvalPolicy", "never")
            put("permissionMode", "workspace")
            put("writable", false)
            put("effective", "at_creation")
            put("revision", JSONObject.NULL)
            put("source", "creation")
            put("namedProfile", JSONObject.NULL)
            put("reason", "PERMISSIONS_OWNER_SNAPSHOT_MISSING")
            put("lastTurn", JSONObject.NULL)
        }
        val creation = parseCodexSessionPermissions(creationJson)
        assertEquals("creation", creation.source)
        assertEquals("at_creation", creation.effective)
        assertEquals("workspace", creation.permissionMode)
        assertNull(creation.lastTurn)
        assertFalse(creation.hasLastTurnMismatch())

        // 3. unknown (all nullable fields JSONObject.NULL -> Kotlin null, never "null")
        val unknownJson = JSONObject().apply {
            put("scope", "session")
            put("sandbox", JSONObject.NULL)
            put("approvalPolicy", JSONObject.NULL)
            put("permissionMode", JSONObject.NULL)
            put("writable", false)
            put("effective", "unknown")
            put("revision", JSONObject.NULL)
            put("source", "unknown")
            put("namedProfile", JSONObject.NULL)
            put("reason", "PERMISSIONS_OWNER_UNAVAILABLE")
            put("lastTurn", JSONObject.NULL)
        }
        val unknown = parseCodexSessionPermissions(unknownJson)
        assertNull(unknown.sandbox)
        assertNull(unknown.approvalPolicy)
        assertNull(unknown.permissionMode)
        assertNull(unknown.revision)
        assertNull(unknown.lastTurn)
        assertEquals("unknown", unknown.source)
        assertEquals("unknown", unknown.effective)
        assertEquals(emptyList<String>(), unknown.sandboxOptions)
        assertEquals(emptyList<String>(), unknown.approvalPolicyOptions)
    }

    @Test
    fun mapsAllGatewayReasonAndErrorCodesAndClassifiesPatchErrors() {
        assertEquals(R.string.chat_codex_perm_reason_upgrade_required, resolveCodexPermissionReasonMessageRes("PERMISSIONS_OWNER_UPGRADE_REQUIRED"))
        assertEquals(R.string.chat_codex_perm_reason_owner_unavailable, resolveCodexPermissionReasonMessageRes("PERMISSIONS_OWNER_UNAVAILABLE"))
        assertEquals(R.string.chat_codex_perm_reason_snapshot_missing, resolveCodexPermissionReasonMessageRes("PERMISSIONS_OWNER_SNAPSHOT_MISSING"))
        assertEquals(R.string.chat_codex_perm_reason_session_archived, resolveCodexPermissionReasonMessageRes("SESSION_ARCHIVED"))
        assertEquals(R.string.chat_codex_perm_reason_writes_held, resolveCodexPermissionReasonMessageRes("SESSION_WRITES_HELD"))
        assertEquals(R.string.chat_codex_perm_err_changed, resolveCodexPermissionReasonMessageRes("PERMISSIONS_CHANGED"))
        assertEquals(R.string.chat_codex_perm_err_op_conflict, resolveCodexPermissionReasonMessageRes("OP_CONFLICT"))
        assertEquals(R.string.chat_codex_perm_err_change_uncertain, resolveCodexPermissionReasonMessageRes("SESSION_CHANGE_UNCERTAIN"))
        assertEquals(R.string.chat_codex_perm_err_invalid, resolveCodexPermissionReasonMessageRes("INVALID_PERMISSIONS"))
        assertEquals(R.string.chat_codex_perm_err_rejected, resolveCodexPermissionReasonMessageRes("PERMISSIONS_REJECTED"))
        assertEquals(R.string.chat_codex_perm_err_unconfirmed, resolveCodexPermissionReasonMessageRes("PERMISSIONS_UNCONFIRMED"))

        assertEquals(R.string.chat_codex_perm_effective_next_turn, resolveCodexEffectiveLabelRes("next_turn"))
        assertEquals(R.string.chat_codex_perm_effective_last_turn, resolveCodexEffectiveLabelRes("last_turn"))
        assertEquals(R.string.chat_codex_perm_effective_active_turn, resolveCodexEffectiveLabelRes("active_turn"))
        assertEquals(R.string.chat_codex_perm_effective_at_creation, resolveCodexEffectiveLabelRes("at_creation"))
        assertEquals(R.string.chat_codex_perm_effective_unknown, resolveCodexEffectiveLabelRes("unknown"))

        assertEquals(R.string.chat_codex_perm_source_owner, resolveCodexSourceLabelRes("owner"))
        assertEquals(R.string.chat_codex_perm_source_rollout, resolveCodexSourceLabelRes("rollout"))
        assertEquals(R.string.chat_codex_perm_source_creation, resolveCodexSourceLabelRes("creation"))
        assertEquals(R.string.chat_codex_perm_source_unknown, resolveCodexSourceLabelRes("unknown"))

        val conflict = classifyCodexPermissionsPatchError(409, "PERMISSIONS_CHANGED", "changed")
        assertTrue(conflict is CodexPermissionsPatchResult.ConflictReloadRequired)
        val uncertain = classifyCodexPermissionsPatchError(409, "SESSION_CHANGE_UNCERTAIN", "uncertain")
        assertTrue(uncertain is CodexPermissionsPatchResult.ConflictReloadRequired)
        val unconfirmed = classifyCodexPermissionsPatchError(502, "PERMISSIONS_UNCONFIRMED", "timeout")
        assertTrue(unconfirmed is CodexPermissionsPatchResult.UnconfirmedRefreshRequired)
        val rejected = classifyCodexPermissionsPatchError(422, "PERMISSIONS_REJECTED", "rejected")
        assertTrue(rejected is CodexPermissionsPatchResult.Failure)
    }

    @Test
    fun buildsPatchPayloadsForSingleAndCombinedFieldsAndTracksRetrySafeOperationIds() {
        val sandboxOnly = buildCodexSessionPermissionsPatchBody(
            operationId = "op-1",
            expectedRevision = "rev-abc",
            sandbox = "read-only",
            approvalPolicy = null
        )
        assertEquals("op-1", sandboxOnly.getString("operationId"))
        assertEquals("rev-abc", sandboxOnly.getString("expectedRevision"))
        assertEquals("read-only", sandboxOnly.getString("sandbox"))
        assertFalse(sandboxOnly.has("approvalPolicy"))

        val approvalOnly = buildCodexSessionPermissionsPatchBody(
            operationId = "op-2",
            expectedRevision = "rev-abc",
            sandbox = null,
            approvalPolicy = "untrusted"
        )
        assertEquals("op-2", approvalOnly.getString("operationId"))
        assertEquals("rev-abc", approvalOnly.getString("expectedRevision"))
        assertFalse(approvalOnly.has("sandbox"))
        assertEquals("untrusted", approvalOnly.getString("approvalPolicy"))

        val both = buildCodexSessionPermissionsPatchBody(
            operationId = "op-3",
            expectedRevision = "rev-def",
            sandbox = "workspace-write",
            approvalPolicy = "on-request"
        )
        assertEquals("op-3", both.getString("operationId"))
        assertEquals("rev-def", both.getString("expectedRevision"))
        assertEquals("workspace-write", both.getString("sandbox"))
        assertEquals("on-request", both.getString("approvalPolicy"))

        // Endpoint path preserves codex: prefix (encoded) with strictly zero query parameters
        val path = codexSessionPermissionsPath("codex:01a22100-0000-7000-8000-000000000001")
        assertEquals("/api/agents/sessions/codex%3A01a22100-0000-7000-8000-000000000001/permissions", path)
        assertFalse("Permissions path must never append query params", path.contains("?"))

        // Retry-safe operationId tracker
        var seq = 0
        val tracker = CodexPermissionOperationIdTracker { "perm-op-${++seq}" }
        val first = tracker.operationIdFor("codex:1", "rev-1", "workspace-write", "on-request")
        val retrySame = tracker.operationIdFor("codex:1", "rev-1", "workspace-write", "on-request")
        assertEquals("Retrying same selection must reuse operationId", first, retrySame)

        val changedSelection = tracker.operationIdFor("codex:1", "rev-1", "read-only", "on-request")
        assertNotEquals("Changing selection must mint fresh operationId", first, changedSelection)

        val changedRevision = tracker.operationIdFor("codex:1", "rev-2", "read-only", "on-request")
        assertNotEquals("New server revision must mint fresh operationId", changedSelection, changedRevision)

        tracker.reset()
        val afterReset = tracker.operationIdFor("codex:1", "rev-2", "read-only", "on-request")
        assertNotEquals("Reset must mint fresh operationId", changedRevision, afterReset)
    }

    @Test
    fun parsesTelemetryEnvironmentWorkspacePermissionSourceAndEffective() {
        val raw = mapOf<String, Any?>(
            "workspace" to "agent-pocket",
            "branch" to "main",
            "mode" to "default",
            "permission" to "workspace",
            "permissionSource" to "owner",
            "permissionEffective" to "next_turn"
        )
        val env = SessionTelemetryModels.parseEnvironmentMap(raw)
        assertNotNull(env)
        assertEquals("workspace", env?.permission)
        assertEquals("owner", env?.permissionSource)
        assertEquals("next_turn", env?.permissionEffective)
        assertEquals(listOf("agent-pocket", "main", "默认模式", "工作区写入"), env?.toCompactChips())

        val activeTurnEnv = SessionTelemetryModels.parseEnvironmentMap(
            mapOf(
                "permission" to "readonly",
                "permissionSource" to "rollout",
                "permissionEffective" to "active_turn"
            )
        )
        assertNotNull(activeTurnEnv)
        assertEquals("readonly", activeTurnEnv?.permission)
        assertEquals("rollout", activeTurnEnv?.permissionSource)
        assertEquals("active_turn", activeTurnEnv?.permissionEffective)
        assertEquals(listOf("只读"), activeTurnEnv?.toCompactChips())

        assertTrue(isCodexSession("codex", "any-id"))
        assertTrue(isCodexSession("unknown", "codex:abc"))
        assertFalse(isCodexSession("antigravity", "antigravity:abc"))
    }

    @Test
    fun codexPermissionsSheetAndModelsPassPaperZeroGlassAndAllQualityRedlines() {
        val hits = mutableListOf<String>()
        val prev = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val style = resolveCodexPolicySectionStyle(paper = true, night = night, palette = palette)
                    Modifier.journalStamp(night = night, tint = style.accentInk, selected = true, cornerRadius = 6.dp)
                    Modifier.journalStamp(night = night, tint = style.accentInk, selected = false, cornerRadius = 6.dp)
                }
            }
            assertEquals("Paper Journal permission selectors must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = prev
        }

        val forbiddenSkinToken = "LocalPaperJournal" + ".current"
        val constValResRegex = Regex("""\bconst\s+val\b[^\n=]*=\s*R\.""")
        val heavyGlassRegex = Regex("""\b(liquidGlass\w*|drawBackdrop|GlassProbe\.hit)\s*\(""")
        val emojiRegex = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        val cjkStringRegex = Regex("\"[^\"\\n]*[\\u4e00-\\u9fff][^\"\\n]*\"")

        val newFiles = listOf(
            "feature/workbench/CodexSessionPermissionsModels.kt",
            "feature/workbench/CodexSessionPermissionsSheet.kt"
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

        val sheetCode = stripComments(readMainSource("feature/workbench/CodexSessionPermissionsSheet.kt"))
        assertTrue("Sheet must use rememberAdaptiveSheetTokens", sheetCode.contains("rememberAdaptiveSheetTokens(night, palette)"))
        assertTrue("Sheet must use AdaptiveThemeBottomSheet", sheetCode.contains("AdaptiveThemeBottomSheet("))
        assertTrue("Sheet must pass frosted glassContainerColor for legibility", sheetCode.contains("glassContainerColor ="))
        assertTrue("Sheet must use journalStamp for Paper Journal options", sheetCode.contains("journalStamp("))
        assertTrue("Sheet must use compact horizontal PermissionSegmentedControlGroup", sheetCode.contains("PermissionSegmentedControlGroup("))
        assertTrue("Sheet must smoothly reveal Apply CTA via AnimatedVisibility", sheetCode.contains("AnimatedVisibility("))
        assertTrue("Sheet must check high-risk combination", sheetCode.contains("isHighRiskCodexPolicyCombination("))
        assertTrue("Sheet must check lastTurn mismatch", sheetCode.contains("hasLastTurnMismatch()"))
        assertFalse("Sheet must not render giant disabled up-to-date button", sheetCode.contains("chat_perm_cta_up_to_date"))
        assertFalse("Sheet must not clutter header with backend source jargon", sheetCode.contains("chat_codex_perm_subtitle_source"))
        assertFalse("Sheet must not render per-group explanatory paragraphs", sheetCode.contains("resolveCodexSandboxDescRes("))
        assertEquals(PermissionSegmentTone.WARN, resolveCodexSandboxSegmentTone("danger-full-access", highRiskCombo = false))
        assertEquals(PermissionSegmentTone.DANGER, resolveCodexSandboxSegmentTone("danger-full-access", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.NORMAL, resolveCodexSandboxSegmentTone("workspace-write", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.WARN, resolveCodexApprovalSegmentTone("never", highRiskCombo = false))
        assertEquals(PermissionSegmentTone.DANGER, resolveCodexApprovalSegmentTone("never", highRiskCombo = true))
        assertEquals(PermissionSegmentTone.NORMAL, resolveCodexApprovalSegmentTone("on-request", highRiskCombo = true))
        assertEquals(R.string.chat_codex_perm_seg_sandbox_readonly, resolveCodexSandboxSegmentLabelRes("read-only"))
        assertEquals(R.string.chat_codex_perm_seg_sandbox_workspace, resolveCodexSandboxSegmentLabelRes("workspace-write"))
        assertEquals(R.string.chat_codex_perm_seg_sandbox_full, resolveCodexSandboxSegmentLabelRes("danger-full-access"))
        assertEquals(R.string.chat_codex_perm_seg_approval_on_request, resolveCodexApprovalSegmentLabelRes("on-request"))
        assertEquals(R.string.chat_codex_perm_seg_approval_untrusted, resolveCodexApprovalSegmentLabelRes("untrusted"))
        assertEquals(R.string.chat_codex_perm_seg_approval_never, resolveCodexApprovalSegmentLabelRes("never"))

        // Verify both entry points are wired across both skins
        val quotaSheetCode = stripComments(readMainSource("feature/workbench/WorkbenchQuotaContextSheet.kt"))
        assertTrue("WorkbenchQuotaContextSheet must launch CodexSessionPermissionsSheet", quotaSheetCode.contains("CodexSessionPermissionsSheet("))

        val overflowCode = stripComments(readMainSource("feature/workbench/chrome/ChatOverflowMenu.kt"))
        assertTrue("ChatOverflowMenu must wire CODEX_PERMISSIONS", overflowCode.contains("ChatTopBarMenuAction.CODEX_PERMISSIONS"))

        val journalChatCode = stripComments(readMainSource("feature/journal/JournalChatScreen.kt"))
        assertTrue("JournalChatScreen must mount CodexSessionPermissionsSheet", journalChatCode.contains("CodexSessionPermissionsSheet("))

        val glassChatCode = stripComments(readMainSource("feature/map/ArchipelagoChatScreen.kt"))
        assertTrue("ArchipelagoChatScreen must mount CodexSessionPermissionsSheet", glassChatCode.contains("CodexSessionPermissionsSheet("))
    }
}
