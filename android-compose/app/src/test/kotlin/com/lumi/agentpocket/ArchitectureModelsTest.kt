package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchitectureModelsTest {

    @Test
    fun parsesManifestSortedByOrderAndFiltersByAudience() {
        val payload = JSONObject().put(
            "manifest",
            JSONObject()
                .put("schemaVersion", 1)
                .put("project", "agent-pocket")
                .put("title", "AgentPocket 系统架构唯一真相源")
                .put(
                    "stage",
                    JSONObject()
                        .put("mode", "personal_single_user_evolution")
                        .put("label", "个人单用户高频演进期")
                        .put("allowsControlledBreakingChanges", true)
                        .put("principles", JSONArray().put("真机可用优先"))
                )
                .put(
                    "baseline",
                    JSONObject()
                        .put("repoCommit", "9e4293d")
                        .put("gatewayVersion", "0.1.0-coordination.78")
                        .put("androidVersion", "1.0.100")
                        .put("androidVersionCode", 119)
                )
                .put(
                    "sections",
                    JSONArray()
                        .put(
                            JSONObject()
                                .put("id", "07-agent-brief")
                                .put("order", 7)
                                .put("title", "Agent 执行卡")
                                .put("shortTitle", "执行速查")
                                .put("audience", "agent")
                                .put("renderKind", "quick_card")
                                .put("sha256", "aaa")
                                .put("bytes", 2013)
                        )
                        .put(
                            JSONObject()
                                .put("id", "01-layers-and-topology")
                                .put("order", 1)
                                .put("title", "系统分层与网络拓扑")
                                .put("shortTitle", "网络拓扑")
                                .put("audience", "both")
                                .put("renderKind", "diagram")
                                .put("sha256", "bbb")
                                .put("bytes", 2006)
                        )
                        .put(
                            JSONObject()
                                .put("id", "06-human-guide")
                                .put("order", 6)
                                .put("title", "手机使用与故障导览")
                                .put("shortTitle", "使用导览")
                                .put("audience", "human")
                                .put("renderKind", "narrative")
                                .put("sha256", "ccc")
                                .put("bytes", 2485)
                        )
                )
        )

        val manifest = ArchitectureModels.parseManifest(payload)
        assertNotNull(manifest)
        manifest!!
        assertEquals(listOf("01-layers-and-topology", "06-human-guide", "07-agent-brief"), manifest.sections.map { it.id })
        assertEquals(ArchitectureModels.RenderKind.DIAGRAM, manifest.sections[0].renderKind)
        assertEquals("0.1.0-coordination.78", manifest.baseline.gatewayVersion)
        assertEquals("个人单用户高频演进期", manifest.stage.label)

        val humanState = ArchitectureModels.UiState(manifest = manifest, audience = ArchitectureModels.Audience.HUMAN)
        assertEquals(listOf("01-layers-and-topology", "06-human-guide"), humanState.visibleSections.map { it.id })

        val agentState = ArchitectureModels.UiState(manifest = manifest, audience = ArchitectureModels.Audience.AGENT)
        assertEquals(listOf("01-layers-and-topology", "07-agent-brief"), agentState.visibleSections.map { it.id })

        val allState = ArchitectureModels.UiState(manifest = manifest, audience = ArchitectureModels.Audience.ALL)
        assertEquals(3, allState.visibleSections.size)
    }

    @Test
    fun verifiesSectionMarkdownSha256AndDetectsTampering() {
        val md = "## 系统分层\n\n客户端 -> 网关 -> 平台适配\n"
        val expectedHash = ArchitectureModels.sha256Hex(md)

        val validRes = JSONObject()
            .put("ok", true)
            .put(
                "section",
                JSONObject()
                    .put("id", "01-layers-and-topology")
                    .put("order", 1)
                    .put("title", "系统分层")
                    .put("renderKind", "diagram")
                    .put("sha256", expectedHash)
            )
            .put("markdown", md)

        val parsedValid = ArchitectureModels.parseSectionResponse(validRes)
        assertNotNull(parsedValid)
        assertTrue(parsedValid!!.integrityVerified)
        assertEquals(expectedHash, parsedValid.computedSha256)

        val tamperedRes = JSONObject(validRes.toString()).put("markdown", "$md\nTAMPERED")
        val parsedTampered = ArchitectureModels.parseSectionResponse(tamperedRes)
        assertNotNull(parsedTampered)
        assertFalse(parsedTampered!!.integrityVerified)
    }
}
