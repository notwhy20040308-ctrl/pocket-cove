package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TurnProcessChildReaderTest {
    @Test
    fun workspaceLinkUsesTheChildSessionAndAuthoritativeDocumentReference() {
        val child = childMessage()
        val request = resolveTurnProcessDocument("survey:field", child, "docs/DESIGN_NOTES.md")
        assertEquals(
            ReaderSheetRequest.MessageMarkdownDoc(
                sessionId = "survey:field",
                messageId = "child-observation",
                refIndex = 17,
                fileName = "DESIGN_NOTES.md",
                fallbackPath = "docs/DESIGN_NOTES.md",
                rev = "child-revision"
            ),
            request
        )
    }

    @Test
    fun declaredRefsDoNotFallbackForAnUnboundWorkspaceLinkOrCaptureAnExternalLink() {
        val child = childMessage()
        assertNull(resolveTurnProcessDocument("survey:field", child, "docs/other.md"))
        assertNull(resolveTurnProcessDocument("survey:field", child, "https://example.com/DESIGN_NOTES.md"))
        child.documentRefs.clear()
        assertNull(resolveTurnProcessDocument("survey:field", child, "docs/DESIGN_NOTES.md"))
    }

    private fun childMessage() = PocketModels.TurnNode().apply {
        id = "child-observation"
        fullText = "[Design](docs/DESIGN_NOTES.md) and [Other](docs/other.md)"
        hasServerDocumentRefs = true
        documentRefs.addAll(PocketModels.parseDocumentRefs(JSONArray().put(
            JSONObject().put("refIndex", 17).put("label", "docs/DESIGN_NOTES.md")
                .put("ext", "md").put("rev", "child-revision")
        )))
    }
}
