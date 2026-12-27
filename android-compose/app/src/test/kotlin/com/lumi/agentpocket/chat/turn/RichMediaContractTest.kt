package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class RichMediaContractTest {

    private val frozenFixtureJson = """
        {
          "version": 1,
          "sessionId": "codex:fixture",
          "message": {
            "id": "fixture-final",
            "role": "assistant",
            "status": "final",
            "text": "🖼 结果图 · example.org/guide",
            "richRefs": [
              {
                "start": 3,
                "end": 6,
                "kind": "image",
                "label": "结果图",
                "mediaId": "H2IspQqOmaAR7hnwOHH1WQ",
                "revision": "a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1",
                "expiresAt": "2026-11-29T12:15:00.000Z"
              },
              {
                "start": 9,
                "end": 26,
                "kind": "link",
                "label": "example.org/guide",
                "href": "https://example.org/guide?q=1#s"
              }
            ]
          },
          "variants": {
            "thumb": {
              "method": "GET",
              "target": "/api/agents/sessions/codex%3Afixture/media/H2IspQqOmaAR7hnwOHH1WQ/thumb",
              "mime": "image/webp",
              "maxLongEdge": 640,
              "maxBytes": 65536
            },
            "full": {
              "method": "GET",
              "target": "/api/agents/sessions/codex%3Afixture/media/H2IspQqOmaAR7hnwOHH1WQ/full",
              "mime": "image/webp",
              "representation": "reencoded-first-frame",
              "maxLongEdge": 2560,
              "maxBytes": 4194304
            }
          }
        }
    """.trimIndent()

    @Test
    fun parsesFrozenP0FixtureUtf16OffsetsAndVariantPaths() {
        val root = JSONObject(frozenFixtureJson)
        val sid = root.getString("sessionId")
        val msg = root.getJSONObject("message")
        val map = PocketModels.buildMapFromMessages(sid, listOf(msg))

        assertEquals(1, map.turns.size)
        val turn = map.turns[0]
        assertEquals("fixture-final", turn.id)
        assertEquals("🖼 结果图 · example.org/guide", turn.fullText)
        assertEquals(2, turn.richRefs.size)
        assertTrue(turn.hasRichImages())

        val imgRef = turn.richRefs[0]
        assertTrue(imgRef.isImage())
        assertTrue(imgRef.isFetchableImage())
        assertTrue(imgRef.validRange)
        assertEquals(3, imgRef.start)
        assertEquals(6, imgRef.end)
        assertEquals("结果图", turn.fullText.substring(imgRef.start, imgRef.end))
        assertEquals("结果图", imgRef.label)
        assertEquals("H2IspQqOmaAR7hnwOHH1WQ", imgRef.mediaId)
        assertEquals("a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1a1", imgRef.revision)
        assertTrue(imgRef.expiresAtMs > 0L)

        val linkRef = turn.richRefs[1]
        assertTrue(linkRef.isLink())
        assertTrue(linkRef.validRange)
        assertEquals(9, linkRef.start)
        assertEquals(26, linkRef.end)
        assertEquals("example.org/guide", turn.fullText.substring(linkRef.start, linkRef.end))
        assertEquals("https://example.org/guide?q=1#s", linkRef.href)

        val expectedThumb = root.getJSONObject("variants").getJSONObject("thumb").getString("target")
        val expectedFull = root.getJSONObject("variants").getJSONObject("full").getString("target")
        assertEquals(expectedThumb, RichMediaClient.buildMediaPath(sid, imgRef.mediaId, RichMediaVariant.THUMB))
        assertEquals(expectedFull, RichMediaClient.buildMediaPath(sid, imgRef.mediaId, RichMediaVariant.FULL))
    }

    @Test
    fun missingOrMalformedRichRefsDegradeGracefullyPreservingTextLabel() {
        // Missing richRefs -> empty list
        val plainMsg = JSONObject()
            .put("id", "m-plain")
            .put("role", "assistant")
            .put("status", "final")
            .put("text", "普通正文")
        val plainMap = PocketModels.buildMapFromMessages("codex:s1", listOf(plainMsg))
        assertTrue(plainMap.turns[0].richRefs.isEmpty())
        assertFalse(plainMap.turns[0].hasRichImages())

        // Out-of-bounds, surrogate-pair split (offset 1 inside 🖼), missing mediaId/revision
        val text = "🖼 图表说明"
        val badRefs = JSONArray()
            .put(JSONObject().put("start", 1).put("end", 4).put("kind", "image").put("label", "分裂代理对")
                .put("mediaId", "H2IspQqOmaAR7hnwOHH1WQ").put("revision", "rev1"))
            .put(JSONObject().put("start", 3).put("end", 99).put("kind", "image").put("label", "越界图")
                .put("mediaId", "H2IspQqOmaAR7hnwOHH1WQ").put("revision", "rev2"))
            .put(JSONObject().put("start", 3).put("end", 7).put("kind", "image").put("label", "缺字段图")
                .put("mediaId", "../etc/passwd").put("revision", ""))
            .put(JSONObject().put("start", 3).put("end", 7).put("kind", "link").put("label", "危险链接")
                .put("href", "javascript:alert(1)"))

        val degradedMsg = JSONObject()
            .put("id", "m-bad")
            .put("role", "assistant")
            .put("status", "final")
            .put("text", text)
            .put("richRefs", badRefs)
        val degradedTurn = PocketModels.buildMapFromMessages("codex:s1", listOf(degradedMsg)).turns[0]
        assertEquals(text, degradedTurn.fullText)
        assertFalse(degradedTurn.hasRichImages())
        assertTrue(resolveRichImageRefs(degradedTurn).isEmpty())
        assertTrue(resolveSafeRichLinkRefs(degradedTurn.richRefs).isEmpty())
    }

    @Test
    fun messageCorrectionReplacesTextAndRichRefsAtomically() {
        val root = JSONObject(frozenFixtureJson)
        val initial = root.getJSONObject("message")
        val messages = mutableListOf(initial)

        val beforeTurn = PocketModels.buildMapFromMessages("codex:fixture", messages).turns[0]
        assertEquals(2, beforeTurn.richRefs.size)
        assertTrue(beforeTurn.hasRichImages())

        // Correction removes the image ref and updates text
        val corrected = JSONObject()
            .put("id", "fixture-final")
            .put("role", "assistant")
            .put("status", "final")
            .put("text", "结果已撤回，请看 example.org/guide")
            .put("richRefs", JSONArray().put(
                JSONObject()
                    .put("start", 9)
                    .put("end", 26)
                    .put("kind", "link")
                    .put("label", "example.org/guide")
                    .put("href", "https://example.org/guide?v=2")
            ))

        assertTrue(HistoryWalk.applyMessageCorrectionInPlace(messages, corrected) { it.optString("id", "") })
        val afterTurn = PocketModels.buildMapFromMessages("codex:fixture", messages).turns[0]
        assertEquals("结果已撤回，请看 example.org/guide", afterTurn.fullText)
        assertFalse("Removed image ref must disappear immediately", afterTurn.hasRichImages())
        assertEquals(1, afterTurn.richRefs.size)
        assertEquals("https://example.org/guide?v=2", afterTurn.richRefs[0].href)

        // Correction omitting richRefs completely clears all refs
        val cleared = JSONObject()
            .put("id", "fixture-final")
            .put("role", "assistant")
            .put("status", "final")
            .put("text", "纯文本修订版")
        assertTrue(HistoryWalk.applyMessageCorrectionInPlace(messages, cleared) { it.optString("id", "") })
        val clearedTurn = PocketModels.buildMapFromMessages("codex:fixture", messages).turns[0]
        assertTrue(clearedTurn.richRefs.isEmpty())
    }

    @Test
    fun lightboxGesturePreservesScaleAndOffsetAcrossBitmapSwapForSameMediaIdentity() {
        val keyA = "codex:fixture|H2IspQqOmaAR7hnwOHH1WQ|rev-a"
        val zoomed = LightboxGestureSnapshot(keyA)
            .applyTransform(zoomChange = 2.4f, panX = 120f, panY = -85f, viewportW = 1080, viewportH = 2400)

        assertEquals(2.4f, zoomed.scale, 0.001f)
        assertEquals(120f, zoomed.offsetX, 0.001f)
        assertEquals(-85f, zoomed.offsetY, 0.001f)

        // Full-res bitmap arrives for the SAME media identity -> scale & offset stay intact
        val afterFullArrived = zoomed.reconcileIdentity(keyA)
        assertEquals(zoomed.scale, afterFullArrived.scale, 0.001f)
        assertEquals(zoomed.offsetX, afterFullArrived.offsetX, 0.001f)
        assertEquals(zoomed.offsetY, afterFullArrived.offsetY, 0.001f)

        // Opening a different image identity resets zoom & offset
        val differentImage = zoomed.reconcileIdentity("codex:fixture|otherMediaId0000000000|rev-b")
        assertEquals(1f, differentImage.scale, 0.001f)
        assertEquals(0f, differentImage.offsetX, 0.001f)
        assertEquals(0f, differentImage.offsetY, 0.001f)
    }

    @Test
    fun safeExternalLinkAllowsOnlyCleanHttpsAndFormatsReadableHostPath() {
        val valid = SafeExternalLink.validateHttpsUrl("https://example.org/guide/intro?token=abc#sec1")
        assertNotNull(valid)
        assertEquals("https://example.org/guide/intro?token=abc#sec1", valid!!.originalHref)
        assertEquals("example.org/guide/intro", valid.displayText)
        assertEquals("example.org", valid.asciiHost)

        // Dangerous schemes, userinfo, control chars, malformed hosts MUST be rejected
        val rejected = listOf(
            "http://example.org/insecure",
            "javascript:alert(1)",
            "file:///D:/workspace/secret.json",
            "content://com.lumi.agentpocket.attachments/a.bin",
            "data:text/html,<script>alert(1)</script>",
            "intent://scan/#Intent;scheme=zxing;end",
            "https://user:pass@example.org/path",
            "https://@example.org/path",
            "https://example.org/a\nb",
            "https://example.org/a\u0000b",
            "https://example.org/with space",
            "https://",
            ""
        )
        for (bad in rejected) {
            assertNull("Expected rejection for: $bad", SafeExternalLink.validateHttpsUrl(bad))
            assertFalse(SafeExternalLink.isAllowedHttpsUrl(bad))
        }

        // Internationalized domain converts to unambiguous ASCII punycode host
        val idn = SafeExternalLink.validateHttpsUrl("https://例え.jp/docs?a=1")
        assertNotNull(idn)
        assertTrue(idn!!.asciiHost.startsWith("xn--"))
        assertTrue(idn.displayText.startsWith("xn--"))
        assertFalse(idn.displayText.contains("?"))

        // Bare HTTPS extraction strips trailing punctuation while preserving balanced parens
        val extracted = SafeExternalLink.extractBareHttpsLinks("参考 https://en.wikipedia.org/wiki/Kotlin_(language)，还有 https://example.org/a?k=1。")
        assertEquals(2, extracted.size)
        assertEquals("https://en.wikipedia.org/wiki/Kotlin_(language)", extracted[0].second.originalHref)
        assertEquals("https://example.org/a?k=1", extracted[1].second.originalHref)
        assertEquals("example.org/a", extracted[1].second.displayText)

        // Plain-text & Markdown link annotation/rewriting preserve code blocks and attach safe targets
        val ref = PocketModels.RichMediaRef(
            9, 26, "link", "example.org/guide",
            "", "", "", 0L,
            null, "https://example.org/guide?q=1#s", true
        )
        val plainAnnotated = buildPlainTextWithHttpsLinks(
            text = "🖼 结果图 · example.org/guide",
            richRefs = listOf(ref),
            linkColor = Color.Blue,
            onOpenHref = {}
        )
        assertEquals("🖼 结果图 · example.org/guide", plainAnnotated.text)
        assertEquals(1, plainAnnotated.getLinkAnnotations(0, plainAnnotated.length).size)

        val mdRewritten = rewriteMarkdownWithRichLinks("**详情** · example.org/guide", listOf(
            PocketModels.RichMediaRef(
                9, 26, "link", "example.org/guide",
                "", "", "", 0L,
                null, "https://example.org/guide?q=1#s", true
            )
        ))
        assertEquals("**详情** · [example.org/guide](https://example.org/guide?q=1#s)", mdRewritten)
    }

    @Test
    fun parsesPlayableMp3AudioRefsSandboxHeadersAndAttachmentMimeNormalization() {
        val text = "试听 火苗音效.mp3"
        val audioObj = JSONObject()
            .put("start", text.indexOf("火苗音效.mp3"))
            .put("end", text.length)
            .put("kind", "audio")
            .put("label", "火苗音效.mp3")
            .put("mediaId", "AbCdEfGhIjKlMnOpQrStUv")
            .put("revision", "b".repeat(64))
            .put("expiresAt", "2099-01-01T00:00:00.000Z")
            .put("variants", JSONArray(listOf("audio")))
            .put("sizeBytes", 844)
            .put("durationMs", 2400)
        val msg = JSONObject()
            .put("id", "msg-audio")
            .put("role", "assistant")
            .put("status", "final")
            .put("text", text)
            .put("richRefs", JSONArray().put(audioObj))
        val turn = PocketModels.buildMapFromMessages("codex:s1", listOf(msg)).turns.single()
        val audios = resolveRichAudioRefs(turn)
        assertEquals(1, audios.size)
        assertTrue(resolveRichImageRefs(turn).isEmpty())
        val ref = audios.single()
        assertTrue(ref.isPlayableAudio)
        assertTrue(ref.supportsVariant(RichMediaVariant.AUDIO))
        assertFalse(ref.supportsVariant(RichMediaVariant.CLIP))
        assertEquals(
            "/api/agents/sessions/codex%3As1/media/AbCdEfGhIjKlMnOpQrStUv/audio",
            RichMediaClient.buildMediaPath("codex:s1", ref.mediaId, RichMediaVariant.AUDIO),
        )

        // HTML document embedded media accepts audio refs + .mp3 sandbox detection
        val embedded = parseSingleEmbeddedMediaRef(audioObj)
        assertNotNull(embedded)
        assertTrue(embedded!!.isPlayableAudio)
        assertTrue(isSupportedDynamicHtmlMediaKey("sfx/fire.mp3"))
        assertEquals("audio/mpeg", detectCachedMediaMimeType(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0), "sfx/fire.mp3"))
        assertEquals("audio/mpeg", detectCachedMediaMimeType(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00), "sfx/raw.mp3"))

        // Attachment audio detection and MIME normalization
        assertTrue(isAudioAttachment("audio/mpeg", "clip.bin"))
        assertTrue(isAudioAttachment("application/octet-stream", "fire.mp3"))
        assertEquals("audio/mpeg", normalizeUploadedAttachmentMime("audio/mp3", "fire.bin"))
        assertEquals("audio/mpeg", normalizeUploadedAttachmentMime("application/octet-stream", "fire.mp3"))
        assertEquals("audio/wav", normalizeUploadedAttachmentMime("audio/x-wav", "hit.wav"))
    }
}
