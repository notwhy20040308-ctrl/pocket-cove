package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownBlockSplitTest {
    @Test
    fun prewarmParsesOnlyTheUnitsUsedByTheCompletedMessageRenderer() {
        val document = (1..18).joinToString("\n\n") { "## Heading $it\n\n- Item $it with **styled** text." }
        val blocks = splitMarkdownIntoRenderBlocks(document)
        assertTrue(blocks.size > 1)
        val requested = mutableListOf<String>()
        prewarmCompletedMarkdown(document) { requested.add(it) }
        assertEquals(blocks.filter(::blockNeedsMarkdownAst).map { it.markdown }, requested)
        requested.clear()
        prewarmCompletedMarkdown("## A short heading") { requested.add(it) }
        assertEquals(listOf("## A short heading"), requested)
    }

    @Test
    fun splitsLongCompletedMarkdownIntoOrderedBlocksPreservingSourceOffsets() {
        val intro = "First paragraph explaining the architecture refactor with enough text to cross the split threshold cleanly. ".repeat(4).trim()
        val code = """
            ```kotlin
            fun renderGlass(scale: Float): Float = scale * 0.62f
            ```
        """.trimIndent()
        val heading = "## Performance Budget"
        val outro = "Second paragraph detailing the measured layout cost drop and recycled block rendering path across tablets. ".repeat(4).trim()
        val markdown = listOf(intro, heading, code, "---", outro).joinToString("\n\n")

        assertTrue("Test fixture must exceed block split threshold", markdown.length > MARKDOWN_BLOCK_SPLIT_THRESHOLD)
        val blocks = splitMarkdownIntoRenderBlocks(markdown)
        assertTrue("Expected >= 4 blocks, got ${blocks.size}", blocks.size >= 4)
        assertTrue(blocks.any { it.kind == MarkdownBlockKind.HEADING && it.markdown.contains("Performance Budget") })
        assertTrue(blocks.any { it.kind == MarkdownBlockKind.CODE_FENCE && it.markdown.contains("renderGlass") })
        assertTrue(blocks.any { it.kind == MarkdownBlockKind.THEMATIC_BREAK })

        // Verify strictly increasing, valid source offsets pointing into the exact original string.
        var lastEnd = 0
        for (block in blocks) {
            assertTrue("Offset must advance monotonically", block.sourceStartOffset >= lastEnd)
            assertTrue("End must follow start", block.sourceEndOffset > block.sourceStartOffset)
            assertEquals(
                block.markdown,
                markdown.substring(block.sourceStartOffset, block.sourceEndOffset),
            )
            lastEnd = block.sourceEndOffset
        }
    }

    @Test
    fun keepsShortMarkdownOrReferenceLinkDocumentsAsSingleBlock() {
        val shortText = "Short reply with `code`."
        assertEquals(1, splitMarkdownIntoRenderBlocks(shortText).size)

        val refDoc = ("Reference link paragraph [guide][ref] with long body text. ".repeat(14)) + "\n\n[ref]: https://example.com"
        val blocks = splitMarkdownIntoRenderBlocks(refDoc)
        assertEquals("Reference link definitions must stay unsplit so link targets resolve", 1, blocks.size)
    }
}
