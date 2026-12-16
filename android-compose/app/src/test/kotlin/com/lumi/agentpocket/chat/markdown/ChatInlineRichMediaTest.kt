package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatInlineRichMediaTest {

    private fun imageRef(
        text: String,
        label: String,
        mediaId: String,
        revision: String,
        fromIndex: Int = 0,
    ): PocketModels.RichMediaRef {
        val start = text.indexOf(label, startIndex = fromIndex)
        assertTrue("Expected label '$label' in text", start >= 0)
        val arr = JSONArray().put(
            JSONObject().apply {
                put("start", start)
                put("end", start + label.length)
                put("kind", "image")
                put("label", label)
                put("mediaId", mediaId)
                put("revision", revision)
                put("expiresAt", "2099-01-01T00:00:00Z")
                put("aspectRatio", 1.777)
                put("variants", JSONArray(listOf("thumb", "full", "lossless")))
            }
        )
        return PocketModels.parseRichRefs(arr, text).single()
    }

    private fun linkRef(text: String, label: String, href: String, fromIndex: Int = 0): PocketModels.RichMediaRef {
        val start = text.indexOf(label, startIndex = fromIndex)
        assertTrue("Expected link label '$label' in text", start >= 0)
        val arr = JSONArray().put(
            JSONObject().apply {
                put("start", start)
                put("end", start + label.length)
                put("kind", "link")
                put("label", label)
                put("href", href)
            }
        )
        return PocketModels.parseRichRefs(arr, text).single()
    }

    private fun videoRef(text: String, label: String, mediaId: String, revision: String): PocketModels.RichMediaRef {
        val start = text.indexOf(label)
        assertTrue("Expected video label '$label' in text", start >= 0)
        val arr = JSONArray().put(
            JSONObject().apply {
                put("start", start)
                put("end", start + label.length)
                put("kind", "video")
                put("label", label)
                put("mediaId", mediaId)
                put("revision", revision)
                put("expiresAt", "2099-01-01T00:00:00Z")
                put("variants", JSONArray(listOf("poster", "clip")))
                put("durationMs", 5000)
            }
        )
        return PocketModels.parseRichRefs(arr, text).single()
    }

    @Test
    fun codexTwoConsecutiveInlineImagesGroupSideBySideWithoutBareAltLines() {
        val text = "两张来自连续录制的实机帧。第一张是风暴夜的红月，第二张能同时看到缆车机棚、车厢和夕阳里的城区。\n\n红月与破碎星环\n\n山顶缆车与晚霞"
        val ref1 = imageRef(text, "红月与破碎星环", "AbCdEfGhIjKlMnOpQrStUv", "1".repeat(64))
        val ref2 = imageRef(text, "山顶缆车与晚霞", "ZyXwVuTsRqPoNmLkJiHgFe", "2".repeat(64))

        val layout = splitChatMessageRichMediaBlocks(text, listOf(ref1, ref2))
        assertTrue(layout.hasInlineImages)
        assertTrue(layout.remainingMediaRefs.isEmpty())
        assertEquals(listOf(ref1, ref2), layout.allGalleryRefs)
        assertEquals(2, layout.blocks.size)

        val prose = layout.blocks[0] as ChatRichMediaBlock.Text
        assertEquals("两张来自连续录制的实机帧。第一张是风暴夜的红月，第二张能同时看到缆车机棚、车厢和夕阳里的城区。", prose.text)
        assertFalse(prose.text.contains("红月与破碎星环"))
        assertFalse(prose.text.contains("山顶缆车与晚霞"))

        val images = layout.blocks[1] as ChatRichMediaBlock.ImageGroup
        assertEquals(listOf(ref1, ref2), images.refs)
        assertEquals(0, resolveLightboxGalleryIndex(ref1, layout.allGalleryRefs, 0))
        assertEquals(1, resolveLightboxGalleryIndex(ref2, layout.allGalleryRefs, 0))
    }

    @Test
    fun codexInterleavedHeadingsAndImagesPreserveReadingOrderAndSharedLightboxIndexes() {
        val text = buildString {
            appendLine("先看四张 R2 的 1080p 实机原图。")
            appendLine()
            appendLine("**风暴中的红月**")
            appendLine()
            appendLine("风暴中的红月")
            appendLine()
            appendLine("**黄昏的贝克兰德**")
            appendLine()
            appendLine("黄昏城区")
            appendLine()
            append("打开全部 10 张 R2 截图")
        }
        val firstHeadingEnd = text.indexOf("**风暴中的红月**") + "**风暴中的红月**".length
        val ref1 = imageRef(text, "风暴中的红月", "ImgOne1234567890123456", "a".repeat(64), fromIndex = firstHeadingEnd)
        val ref2 = imageRef(text, "黄昏城区", "ImgTwo1234567890123456", "b".repeat(64))

        val layout = splitChatMessageRichMediaBlocks(text, listOf(ref1, ref2))
        assertTrue(layout.hasInlineImages)
        assertTrue(layout.remainingMediaRefs.isEmpty())
        assertEquals(5, layout.blocks.size)
        assertEquals("先看四张 R2 的 1080p 实机原图。\n\n**风暴中的红月**", (layout.blocks[0] as ChatRichMediaBlock.Text).text)
        assertEquals(listOf(ref1), (layout.blocks[1] as ChatRichMediaBlock.ImageGroup).refs)
        assertEquals("**黄昏的贝克兰德**", (layout.blocks[2] as ChatRichMediaBlock.Text).text)
        assertEquals(listOf(ref2), (layout.blocks[3] as ChatRichMediaBlock.ImageGroup).refs)
        assertEquals("打开全部 10 张 R2 截图", (layout.blocks[4] as ChatRichMediaBlock.Text).text)

        assertEquals(0, resolveLightboxGalleryIndex(ref1, layout.allGalleryRefs, 0))
        assertEquals(1, resolveLightboxGalleryIndex(ref2, layout.allGalleryRefs, 0))
    }

    @Test
    fun nonImageRichLinksShiftUtf16OffsetsAcrossSplitTextBlocks() {
        val text = "详见 指南\n\n红月图\n\n后续见 规范 文档"
        val link1 = linkRef(text, "指南", "https://example.org/guide")
        val img = imageRef(text, "红月图", "ImgOne1234567890123456", "c".repeat(64))
        val link2 = linkRef(text, "规范", "https://example.org/spec")

        val layout = splitChatMessageRichMediaBlocks(text, listOf(link1, img, link2))
        assertEquals(3, layout.blocks.size)

        val before = layout.blocks[0] as ChatRichMediaBlock.Text
        assertEquals("详见 指南", before.text)
        assertEquals(1, before.richRefs.size)
        assertEquals("指南", before.text.substring(before.richRefs[0].start, before.richRefs[0].end))

        val after = layout.blocks[2] as ChatRichMediaBlock.Text
        assertEquals("后续见 规范 文档", after.text)
        assertEquals(1, after.richRefs.size)
        assertEquals("规范", after.text.substring(after.richRefs[0].start, after.richRefs[0].end))
        assertEquals("https://example.org/spec", after.richRefs[0].href)
    }

    @Test
    fun inlineInSentenceImageAndVideoClipsRemainInTrailingGalleryWithoutAlteringProse() {
        val sentence = "🖼 结果图 · example.org/guide"
        val inlineImg = imageRef(sentence, "结果图", "ImgInline1234567890123", "d".repeat(64))
        val link = linkRef(sentence, "example.org/guide", "https://example.org/guide")

        val sentenceLayout = splitChatMessageRichMediaBlocks(sentence, listOf(inlineImg, link))
        assertFalse(sentenceLayout.hasInlineImages)
        assertEquals(1, sentenceLayout.blocks.size)
        assertEquals(sentence, (sentenceLayout.blocks[0] as ChatRichMediaBlock.Text).text)
        assertEquals(listOf(inlineImg), sentenceLayout.remainingMediaRefs)

        val mixed = "红月图\n\n录屏片段"
        val standImg = imageRef(mixed, "红月图", "ImgStand12345678901234", "e".repeat(64))
        val clip = videoRef(mixed, "录屏片段", "VidClip123456789012345", "f".repeat(64))
        val mixedLayout = splitChatMessageRichMediaBlocks(mixed, listOf(standImg, clip))
        assertTrue(mixedLayout.hasInlineImages)
        assertEquals(listOf(clip), mixedLayout.remainingMediaRefs)
        assertEquals(listOf(standImg, clip), mixedLayout.allGalleryRefs)
    }

    @Test
    fun sameLineMultipleImagesGroupIntoSingleSideBySideRow() {
        val text = "红月 缆车"
        val ref1 = imageRef(text, "红月", "ImgLeft123456789012345", "3".repeat(64))
        val ref2 = imageRef(text, "缆车", "ImgRight12345678901234", "4".repeat(64))

        val layout = splitChatMessageRichMediaBlocks(text, listOf(ref1, ref2))
        assertTrue(layout.hasInlineImages)
        assertEquals(1, layout.blocks.size)
        assertEquals(listOf(ref1, ref2), (layout.blocks[0] as ChatRichMediaBlock.ImageGroup).refs)
        assertTrue(layout.remainingMediaRefs.isEmpty())
    }
}
