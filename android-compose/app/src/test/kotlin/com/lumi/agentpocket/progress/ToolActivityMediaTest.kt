package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ToolActivityMediaTest {
    private val sid = "codex:fixture"
    private fun slot(id: String) = JSONObject().put("slot", "file").put("role", "input")
        .put("availability", "available").put("label", "预览").put("mediaId", id)
        .put("revision", "r1").put("expiresAt", "2030-11-29T00:00:00Z")

    @Test fun allAvailableImagesBelongToTheRequestedActivity() {
        val activity = JSONObject().put("id", "call-b").put("output", "done")
        val response = JSONObject().put("sessionId", sid).put("activity", activity)
        assertTrue(parseToolActivityDetail(response, sid, "call-b").images.isEmpty())
        val minimal = JSONObject().put("availability", "available").put("label", "返回图")
            .put("mediaId", "other_image_000002").put("revision", "r2")
        activity.put("media", JSONArray().put(slot("invalid"))
            .put(slot("first_image_000001")).put(slot("first_image_000001"))
            .put(slot("unavailable_000001").put("availability", "unavailable")).put(minimal)
            .put(slot("missing_revision_001").put("revision", JSONObject.NULL)))
        val parsed = parseToolActivityDetail(response, sid, "call-b")
        assertEquals("done", parsed.text)
        assertEquals(listOf("first_image_000001", "other_image_000002"), parsed.images.map { it.mediaId })
        assertEquals(listOf("预览", "返回图"), parsed.images.map { it.label })
        assertTrue(parsed.images.all { it.isFetchableImage })
        assertTrue(parsed.images.first().expiresAtMs > 0)
        assertTrue(runCatching { parseToolActivityDetail(response, sid, "call-a") }.isFailure)
        assertTrue(runCatching { parseToolActivityDetail(response, "another", "call-b") }.isFailure)
    }

    @Test fun imageHintsUseBothHistoricalDisplayAndLiveTarget() {
        assertTrue(LiveToolActivity("a", "查看图片", "returned").hasImagePreviewHint())
        assertTrue(LiveToolActivity("b", "读取 capture.PNG", "returned").hasImagePreviewHint())
        assertTrue(LiveToolActivity("c", "读取", "returned", target = "capture.webp").hasImagePreviewHint())
        assertFalse(LiveToolActivity("d", "读取 capture.png.md", "returned").hasImagePreviewHint())
        assertFalse(LiveToolActivity("e", "读取文件", "returned").hasImagePreviewHint())
    }

    @Test fun childrenKeepOrderAndUnknownResultsStayUnknown() {
        val activity = JSONObject("""{"id":"call-b","children":[
            {"id":"command-1","kind":"command","command":"rg","exitCode":1,"state":"failed"},
            {"id":"command-2","kind":"command","command":"type","target":"README.md","state":"returned"},
            {"id":"patch:0","kind":"file","op":"update","target":"README.md","added":1,"removed":2,"state":"returned"},
            {"id":"patch:1","kind":"file","state":"unknown"}
        ]}""")
        val response = JSONObject().put("sessionId", sid).put("activity", activity)
        val rows = parseToolActivityDetail(response, sid, "call-b").children
        assertEquals(listOf("command-1", "command-2", "patch:0", "patch:1"), rows.map { it.id })
        assertEquals(
            listOf(
                ToolActivityChildKind.Command,
                ToolActivityChildKind.Command,
                ToolActivityChildKind.File,
                ToolActivityChildKind.File
            ),
            rows.map { it.kind }
        )
        assertEquals(listOf("rg", "type", null, null), rows.map { it.command })
        assertEquals(listOf(null, "README.md", "README.md", null), rows.map { it.target })
        assertEquals(
            listOf(
                ToolActivityChildFileOp.Unknown,
                ToolActivityChildFileOp.Unknown,
                ToolActivityChildFileOp.Update,
                ToolActivityChildFileOp.Unknown
            ),
            rows.map { it.fileOp }
        )
        assertEquals(listOf(1, null, null, null), rows.map { it.exitCode })
        assertEquals(listOf(null, null, 1, null), rows.map { it.added })
        assertEquals(listOf(null, null, 2, null), rows.map { it.removed })
        assertEquals(
            listOf(
                ToolActivityChildStatusKind.ExitCode,
                ToolActivityChildStatusKind.UnknownExitCode,
                ToolActivityChildStatusKind.FileDiffCounts,
                ToolActivityChildStatusKind.FileResultUnknown
            ),
            rows.map { it.statusKind }
        )
        assertEquals(listOf(true, false, false, false), rows.map { it.failed })
    }

    @Test fun historicalCallsKeepWireIdsAndRowsWithoutIdsStayReadable() {
        val tools = JSONArray()
        for (id in listOf("a", "b", "")) tools.put(JSONObject().put("id", id).put("title", "查看图片"))
        val result = turnProcessDetail(sid, "m", JSONObject().put("sessionId", sid).put("messageId","m")
            .put("availability","partial").put("tools",tools))
        assertEquals(listOf("a","b",""), result.tools.map { it.id })
        assertEquals(listOf(true,true,false), result.tools.map { it.detailAvailable })
        assertEquals("Showing recoverable trace records", result.text)
    }
}
