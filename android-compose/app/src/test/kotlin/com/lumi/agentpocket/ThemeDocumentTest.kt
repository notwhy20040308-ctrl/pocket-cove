package com.lumi.agentpocket

import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class ThemeDocumentTest {
    private fun input(page: String = "{}", tokens: String = "{}") =
        """{"schemaVersion":1,"id":"an-author-theme","version":"2.10.0","label":"纸页","tokens":$tokens,"pages":{"project.ideas":$page}}"""
    private fun parse(text: String) = ThemeDocument.parse(text.toByteArray())

    @Test fun fileControlsLayoutIndependentOfIdentity() {
        val doc = parse(input(
            """{"entry":"menu","compact":"page","wide":"split","row":["copy","title"],"detail":["actions","body"]}""",
            """{"colors":{"light":{"ink":"#124578"}},"motion":{"transition":"fade","closeMs":0},"space":{"gapDp":24}}"""
        ))
        assertEquals(IdeaEntry.Menu, doc.ideas.entry)
        assertEquals(IdeaContainer.Page, doc.ideas.container(599.dp))
        assertEquals(IdeaContainer.Split, doc.ideas.container(600.dp))
        assertEquals(listOf(IdeaRowPart.Copy, IdeaRowPart.Title), doc.ideas.row)
        assertEquals(listOf(IdeaDetailPart.Actions, IdeaDetailPart.Body), doc.ideas.detail)
        assertEquals(0xff124578.toInt(), doc.tokens.light?.ink)
        assertNull(doc.tokens.dark)
        assertNull(doc.tokens.light?.surface)
        assertEquals(ThemeTransition.Fade, doc.tokens.transition)
        assertEquals(0, doc.tokens.closeMs)
        assertEquals(24, doc.tokens.gapDp)
        assertEquals(IdeaPage(), parse(input()).ideas)
    }

    @Test fun invalidThemesNeverMountPartially() {
        val invalid = listOf(
            input().replace("\"id\":", "\"id\":\"first\",\"id\":"),
            input().replace("\"id\":", "\"Id\":"),
            input().replace("\"label\":\"纸页\"", "\"label\":\"a\nb\""),
            input().replace("an-author-theme","No"),
            input().replace("2.10.0","2.10"),
            input().replace("project.ideas","other"),
            input().replace("schemaVersion\":1","schemaVersion\":\"1\""),
            input("""{"row":["copy"]}"""), input("""{"row":["title","title"]}"""),
            input("""{"detail":["body"]}"""), input("""{"compact":"split"}"""),
            input("""{"entry":"Menu"}"""), input("""{"entry":1}"""),
            input(tokens="""{"colors":{"dark":{"accent":"#ABC"}}}"""),
            input(tokens="""{"type":{"titleSp":"18"}}"""), input(tokens="""{"type":{"bodySp":13}}"""),
            input(tokens="""{"space":{"gapDp":2.5}}"""), input(tokens="""{"colors":null}"""),
            input(tokens="""{"shape":{"radius":6}}"""), input(tokens="""{"motion":{"openMs":501}}"""),
            "\uFEFF" + input(), input() + "{}", input() + " ".repeat(65536)
        )
        invalid.forEach { text ->
            assertThrows(IllegalArgumentException::class.java) { parse(text) }
        }
        assertThrows(IllegalArgumentException::class.java) { ThemeDocument.parse(byteArrayOf(0xff.toByte())) }
    }
}
