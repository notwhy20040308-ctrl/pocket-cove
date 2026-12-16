package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownRichMediaTest {
    @Test
    fun splitMarkdownParagraphImagesHandlesStandaloneMixedParensAndInlineCode() {
        val standalone = "![锚图 1 · 工业密实 (Gustave Doré 1872)](C:/Users/Admin/.gemini/antigravity/brain/b1/Anchor_(1).jpg)"
        val single = splitMarkdownParagraphImages(standalone)
        assertEquals(1, single.size)
        val img = single.single() as MarkdownParagraphSegment.Image
        assertEquals("锚图 1 · 工业密实 (Gustave Doré 1872)", img.alt)
        assertEquals("C:/Users/Admin/.gemini/antigravity/brain/b1/Anchor_(1).jpg", img.target)

        val mixed = "前导说明 ![图A](./a.png \"title\") 以及 `![代码内不解析](ignored.png)` 后置说明"
        val segs = splitMarkdownParagraphImages(mixed)
        assertEquals(3, segs.size)
        assertEquals(MarkdownParagraphSegment.Text("前导说明"), segs[0])
        assertEquals(MarkdownParagraphSegment.Image("图A", "./a.png"), segs[1])
        assertEquals(MarkdownParagraphSegment.Text("以及 `![代码内不解析](ignored.png)` 后置说明"), segs[2])

        assertTrue(splitMarkdownParagraphImages("普通段落无图片").isEmpty())
    }

    @Test
    fun splitMarkdownCarouselSlidesSplitsOnSlideMarkersWhilePreservingNestedCodeFences() {
        val body = """
            ![锚图 1 · 东区](C:/brain/s1/a1.jpg)
            <!-- slide -->
            ![锚图 2 · 皇后区](C:/brain/s1/a2.jpg)
            <!-- slide -->
            ```markdown
            <!-- slide -->
            literal inside code block
            ```
            说明文字
        """.trimIndent()

        val slides = splitMarkdownCarouselSlides(body)
        assertEquals(3, slides.size)
        assertTrue(slides[0].contains("a1.jpg"))
        assertTrue(slides[1].contains("a2.jpg"))
        assertTrue(slides[2].contains("literal inside code block"))
        assertTrue(slides[2].contains("说明文字"))
    }

    @Test
    fun parseMarkdownAlertQuoteSupportsAllFiveGithubAlertKinds() {
        val warning = parseMarkdownAlertQuote("> [!WARNING]\n> 请勿直接推送内部仓库。\n> 先跑完门禁。")
        assertNotNull(warning)
        assertEquals(MarkdownAlertKind.WARNING, warning!!.kind)
        assertEquals("请勿直接推送内部仓库。\n先跑完门禁。", warning.bodyMarkdown)

        val note = parseMarkdownAlertQuote("> [!note] 背景说明\n> 第二行")
        assertNotNull(note)
        assertEquals(MarkdownAlertKind.NOTE, note!!.kind)
        assertEquals("背景说明\n第二行", note.bodyMarkdown)

        assertNull(parseMarkdownAlertQuote("> 普通引用文本"))
    }

    @Test
    fun parseEmbeddedDocumentMediaAndResponseResolveExactNormalizedAndFileUriTargets() {
        val mediaId1 = "AbCdEfGhIjKlMnOpQrStUv"
        val mediaId2 = "ZyXwVuTsRqPoNmLkJiHgFe"
        val rev1 = "1".repeat(64)
        val rev2 = "2".repeat(64)
        val response = JSONObject().apply {
            put("title", "arch_rfi_comparison.md")
            put("content", "# 对比\n\n![锚图 1](C:/brain/s1/Anchor_01.jpg)\n")
            put("docKind", "markdown")
            put(
                "embeddedMedia",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("target", "C:/brain/s1/Anchor_01.jpg")
                            put("kind", "image")
                            put("label", "锚图 1")
                            put("mediaId", mediaId1)
                            put("revision", rev1)
                            put("expiresAt", "2099-01-01T00:00:00Z")
                            put("aspectRatio", 1.777)
                            put("variants", JSONArray(listOf("thumb", "full", "lossless")))
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("target", "./sub/Anchor_02.png")
                            put("kind", "image")
                            put("label", "锚图 2")
                            put("mediaId", mediaId2)
                            put("revision", rev2)
                            put("expiresAt", "2099-01-01T00:00:00Z")
                            put("variants", JSONArray(listOf("thumb", "full")))
                        }
                    )
                }
            )
        }

        val payload = parseMarkdownDocResponse(response, "fallback.md")
        assertNotNull(payload)
        assertEquals(2, payload!!.embeddedMediaGallery.size)
        assertTrue(payload.embeddedMediaGallery[0].isFetchableImage())
        assertTrue(payload.embeddedMediaGallery[0].supportsLossless())

        val fakeResources = object : ChatResources {
            override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
            override fun camera() = ""
            override fun saveCamera(value: String) = Unit
            override fun thumbnail(url: String) = null
            override fun attachment(url: String) = throw UnsupportedOperationException()
            override fun children() = emptyList<PocketModels.SessionItem>()
            override fun childDetail(id: String) = throw UnsupportedOperationException()
        }
        val host = MarkdownRichMediaHost(
            sessionId = "antigravity:s1",
            documentKey = "doc:test",
            mediaByTarget = payload.embeddedMedia,
            gallery = payload.embeddedMediaGallery,
            resources = fakeResources,
            onOpenLightbox = {},
        )

        assertEquals(mediaId1, host.resolve("C:/brain/s1/Anchor_01.jpg")?.mediaId)
        assertEquals(mediaId1, host.resolve("file:///C:/brain/s1/Anchor_01.jpg")?.mediaId)
        assertEquals(mediaId1, host.resolve("C:\\brain\\s1\\Anchor_01.jpg")?.mediaId)
        assertEquals(mediaId2, host.resolve("./sub/Anchor_02.png")?.mediaId)
        assertEquals(mediaId2, host.resolve("sub/Anchor_02.png")?.mediaId)
        assertEquals(1, host.galleryIndexFor(payload.embeddedMediaGallery[1]))
    }

    @Test
    fun chunkSplitterKeepsFourBacktickCarouselWithNestedThreeBacktickCodeIntact() {
        val carousel = buildString {
            appendLine("# 标题")
            appendLine()
            appendLine("````carousel")
            appendLine("![图1](C:/a.jpg)")
            appendLine("<!-- slide -->")
            appendLine("```python")
            appendLine("print('hello')")
            appendLine("```")
            appendLine("<!-- slide -->")
            appendLine("![图2](C:/b.jpg)")
            appendLine("````")
            appendLine()
            append("正文".repeat(1200))
        }
        val chunks = splitMarkdownIntoRenderChunks(carousel, chunkThresholdChars = 200, targetChunkChars = 150)
        val carouselChunk = chunks.firstOrNull { it.contains("````carousel") }
        assertNotNull(carouselChunk)
        assertTrue(carouselChunk!!.contains("![图1](C:/a.jpg)"))
        assertTrue(carouselChunk.contains("![图2](C:/b.jpg)"))
    }
}
