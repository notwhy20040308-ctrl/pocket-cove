package com.lumi.agentpocket

import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File
import kotlin.math.pow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CodexCreateSessionPermissionsTest {

    private fun readMainSource(relPath: String): String {
        val file = File("src/main/kotlin/com/lumi/agentpocket/$relPath")
        assertTrue("Expected source file at ${file.absolutePath}", file.isFile)
        return file.readText(Charsets.UTF_8)
    }

    private fun stripComments(src: String): String =
        src.replace(Regex("""/\*[\s\S]*?\*/|//[^\n]*"""), "")

    private fun luminance(c: Color): Double {
        fun linear(v: Float) = if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        return 0.2126 * linear(c.red) + 0.7152 * linear(c.green) + 0.0722 * linear(c.blue)
    }

    private fun contrast(a: Color, b: Color): Double {
        val light = luminance(a)
        val dark = luminance(b)
        return (maxOf(light, dark) + 0.05) / (minOf(light, dark) + 0.05)
    }

    @Test
    fun supportsCreateSessionPermissionPolicyOnlyAllowsCodex() {
        assertTrue(supportsCreateSessionPermissionPolicy("codex"))
        assertTrue(supportsCreateSessionPermissionPolicy("Codex"))
        assertTrue(supportsCreateSessionPermissionPolicy("  CODEX  "))

        assertFalse(supportsCreateSessionPermissionPolicy("antigravity"))
        assertFalse(supportsCreateSessionPermissionPolicy("aistudio"))
        assertFalse(supportsCreateSessionPermissionPolicy(""))
        assertFalse(supportsCreateSessionPermissionPolicy("   "))
    }

    @Test
    fun codexOptionEnumsMatchGatewayWireValuesAndLabels() {
        assertEquals(
            listOf(
                Triple("", "默认", "跟随桌面配置"),
                Triple("untrusted", "每次询问", "执行前均需审批"),
                Triple("on-request", "按需审批", "越界或高危操作时审批"),
                Triple("never", "自动批准", "无需逐次审批")
            ),
            CodexApprovalPolicyOption.entries.map { Triple(it.wireValue, it.label, it.description) }
        )
        assertEquals(
            listOf(
                Triple("", "默认", "跟随桌面配置"),
                Triple("read-only", "只读", "仅查看代码不修改"),
                Triple("workspace-write", "工作区可写", "仅限当前项目目录写入"),
                Triple("danger-full-access", "完全访问", "不受沙盒限制")
            ),
            CodexSandboxOption.entries.map { Triple(it.wireValue, it.label, it.description) }
        )

        assertEquals(CodexApprovalPolicyOption.ON_REQUEST, CodexApprovalPolicyOption.fromWireValue("on-request"))
        assertEquals(CodexApprovalPolicyOption.DEFAULT, CodexApprovalPolicyOption.fromWireValue("unknown"))
        assertEquals(CodexSandboxOption.WORKSPACE_WRITE, CodexSandboxOption.fromWireValue("workspace-write"))
        assertEquals(CodexSandboxOption.DEFAULT, CodexSandboxOption.fromWireValue(null))

        assertEquals("跟随默认", formatCodexPolicySummary(CodexApprovalPolicyOption.DEFAULT, CodexSandboxOption.DEFAULT))
        assertEquals(
            "按需审批 · 工作区可写",
            formatCodexPolicySummary(CodexApprovalPolicyOption.ON_REQUEST, CodexSandboxOption.WORKSPACE_WRITE)
        )
    }

    @Test
    fun buildCreateSessionPayloadHandlesDefaultsExplicitValuesAndNonCodex() {
        // Codex with default ("", "") -> omits both keys
        val codexDefault = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            title = "默认策略会话",
            initialMessage = "",
            approvalPolicy = "",
            sandbox = ""
        )
        assertEquals("codex", codexDefault.getString("agent"))
        assertEquals("/workspace/demo-project", codexDefault.getString("cwd"))
        assertEquals("默认策略会话", codexDefault.getString("title"))
        assertFalse(codexDefault.has("initialMessage"))
        assertFalse(codexDefault.has("approvalPolicy"))
        assertFalse(codexDefault.has("sandbox"))

        // Codex with explicit ("on-request", "workspace-write") -> writes exact wire values
        val codexExplicit = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            title = "显式策略会话",
            initialMessage = "检查日志",
            approvalPolicy = "on-request",
            sandbox = "workspace-write"
        )
        assertEquals("codex", codexExplicit.getString("agent"))
        assertEquals("on-request", codexExplicit.getString("approvalPolicy"))
        assertEquals("workspace-write", codexExplicit.getString("sandbox"))

        // Partial override writes only the non-blank key
        val codexApprovalOnly = buildCreateSessionPayload(
            agent = "codex",
            approvalPolicy = "untrusted",
            sandbox = ""
        )
        assertEquals("untrusted", codexApprovalOnly.getString("approvalPolicy"))
        assertFalse(codexApprovalOnly.has("sandbox"))

        val codexSandboxOnly = buildCreateSessionPayload(
            agent = "codex",
            approvalPolicy = "",
            sandbox = "read-only"
        )
        assertFalse(codexSandboxOnly.has("approvalPolicy"))
        assertEquals("read-only", codexSandboxOnly.getString("sandbox"))

        // Non-Codex (antigravity / aistudio) strictly omits both keys even when non-blank passed
        for (platform in listOf("antigravity", "aistudio")) {
            val nonCodex = buildCreateSessionPayload(
                agent = platform,
                cwd = "/workspace/demo-project",
                title = "其他平台",
                initialMessage = "你好",
                approvalPolicy = "never",
                sandbox = "danger-full-access"
            )
            assertEquals(platform, nonCodex.getString("agent"))
            assertFalse("$platform must omit approvalPolicy", nonCodex.has("approvalPolicy"))
            assertFalse("$platform must omit sandbox", nonCodex.has("sandbox"))
        }

        // Fingerprint changes whenever approvalPolicy or sandbox changes
        val fpA = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            approvalPolicy = "on-request",
            sandbox = "workspace-write"
        ).toString()
        val fpASame = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            approvalPolicy = "on-request",
            sandbox = "workspace-write"
        ).toString()
        val fpB = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            approvalPolicy = "never",
            sandbox = "workspace-write"
        ).toString()
        val fpC = buildCreateSessionPayload(
            agent = "codex",
            cwd = "/workspace/demo-project",
            approvalPolicy = "on-request",
            sandbox = "read-only"
        ).toString()
        assertEquals(fpA, fpASame)
        assertNotEquals(fpA, fpB)
        assertNotEquals(fpA, fpC)
    }

    @Test
    fun isHighRiskCodexPolicyCombinationOnlyFlagsNeverPlusDangerFullAccess() {
        assertTrue(isHighRiskCodexPolicyCombination("never", "danger-full-access"))
        assertTrue(isHighRiskCodexPolicyCombination(" NEVER ", " DANGER-FULL-ACCESS "))

        for (approval in CodexApprovalPolicyOption.entries) {
            for (sandbox in CodexSandboxOption.entries) {
                val expected = approval == CodexApprovalPolicyOption.NEVER &&
                    sandbox == CodexSandboxOption.DANGER_FULL_ACCESS
                assertEquals(
                    "Unexpected high-risk verdict for (${approval.wireValue}, ${sandbox.wireValue})",
                    expected,
                    isHighRiskCodexPolicyCombination(approval.wireValue, sandbox.wireValue)
                )
            }
        }
    }

    @Test
    fun paperPathTriggersZeroGlassProbeHitsAndPassesStaticRedlines() {
        val hits = mutableListOf<String>()
        val previous = GlassProbe.testTrace
        try {
            GlassProbe.testTrace = GlassTrace { hits.add(it) }
            for (night in listOf(false, true)) {
                for (palette in listOf("mint", "sky", "cream")) {
                    val style = resolveCodexPolicySectionStyle(paper = true, night = night, palette = palette)
                    assertTrue(style.paper)
                    Modifier.journalStamp(night = night, tint = style.accentInk, selected = false, cornerRadius = 5.dp)
                    Modifier.journalStamp(night = night, tint = style.accentInk, selected = true, cornerRadius = 5.dp)
                    assertTrue(
                        "Paper warn ink contrast must be >= 4.5 on card (night=$night, palette=$palette)",
                        contrast(style.warnInk, style.containerFill) >= 4.5
                    )
                }
            }
            assertEquals("Paper Journal policy section must trigger 0 GlassProbe hits", emptyList<String>(), hits)
        } finally {
            GlassProbe.testTrace = previous
        }

        val touchedSources = listOf(
            "feature/workbench/CodexCreateSessionPolicyModels.kt",
            "feature/workbench/Dialogs.kt",
            "feature/workbench/WorkbenchDirectoryController.kt",
            "ui/AgentPocketViewModel.kt",
            "MainActivity.kt"
        )
        val emojiPattern = Regex("[\\uD83C-\\uDBFF][\\uDC00-\\uDFFF]")
        val forbiddenImplicitSkinRead = "LocalPaperJournal" + ".current"

        for (rel in touchedSources) {
            val raw = readMainSource(rel)
            val codeOnly = stripComments(raw)
            assertFalse("$rel must never use Material surfaceVariant", codeOnly.contains("surfaceVariant"))
            assertFalse("$rel must never contain emoji characters", emojiPattern.containsMatchIn(raw))
            assertFalse(
                "$rel must contain ZERO implicit skin reads outside core/ (including comments)",
                raw.contains(forbiddenImplicitSkinRead)
            )
        }

        val dialogsCode = stripComments(readMainSource("feature/workbench/Dialogs.kt"))
        val heavyGlassCall = Regex("""\b(liquidGlass\w*|drawBackdrop)\s*\(""")
        assertFalse("Dialogs.kt must not use liquidGlass* or drawBackdrop", heavyGlassCall.containsMatchIn(dialogsCode))
        assertTrue("Dialogs.kt must use journalStamp for Paper Journal chips", dialogsCode.contains("journalStamp("))
        assertTrue("Dialogs.kt must gate Codex policy UI via supportsCreateSessionPermissionPolicy", dialogsCode.contains("supportsCreateSessionPermissionPolicy("))

        val controllerCode = stripComments(readMainSource("feature/workbench/WorkbenchDirectoryController.kt"))
        val buildIdx = controllerCode.indexOf("buildCreateSessionPayload(")
        val fpIdx = controllerCode.indexOf("val fingerprint = payload.toString()")
        assertTrue("WorkbenchDirectoryController must build payload via buildCreateSessionPayload", buildIdx > 0)
        assertTrue("Fingerprint must be computed from buildCreateSessionPayload output", fpIdx > buildIdx)
    }
}
