package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class PocketStudioArchiveTest {
    @Test
    fun signedCopyKeepsHostAndAssetsAndDropsSignature() {
        val manifest = JSONObject(
            """{"id":"signed-original","name":"Original","host":{"abi":1,"module":"assets/surface.wasm"},"origin":"signed","signature":"old","signatureAlgorithm":"P-256/SHA256withECDSA"}"""
        )
        val module = byteArrayOf(0, 97, 115, 109)
        val image = byteArrayOf(1, 3, 5, 7)
        val source = PocketPack(
            PackIdentity("signed-original", "Original", "1.0.0", "liquid_glass"),
            "signed-digest", PackOrigin.Signed, manifest, JSONObject("""{"radiusDp":12}"""),
            JSONObject("""{"home":{"presentation":"cards"}}"""),
            mapOf("assets/hero.webp" to image), null,
            archive("assets/surface.wasm" to module, "assets/hero.webp" to image, "signature.json" to byteArrayOf(9))
        )
        val draft = PocketStudioDraft.copyOf(source, "My copy").copy(
            tokens = """{"radiusDp":20}""", layouts = """{"home":{"presentation":"index"}}"""
        )
        val entries = unpack(draft.archive())
        val derivedManifest = json(entries, "manifest.json")
        assertNotEquals(source.identity.id, derivedManifest.getString("id"))
        assertEquals("My copy", derivedManifest.getString("name"))
        assertEquals("assets/surface.wasm", derivedManifest.getJSONObject("host").getString("module"))
        assertFalse(derivedManifest.has("signatureAlgorithm"))
        assertFalse(derivedManifest.has("signature"))
        assertFalse(derivedManifest.has("origin"))
        assertFalse(entries.containsKey("signature.json"))
        assertArrayEquals(module, entries.getValue("assets/surface.wasm"))
        assertArrayEquals(image, entries.getValue("assets/hero.webp"))
        assertEquals(20, json(entries, "tokens.json").getInt("radiusDp"))
        assertEquals("index", json(entries, "layouts.json").getJSONObject("home").getString("presentation"))
        assertEquals("signed-original", manifest.getString("id"))
    }

    @Test
    fun authorRequestProjectsPublicFieldsAndRoundTripsExistingAssets() {
        val source = PocketPack(
            PackIdentity("public-original", "Original", "1.0.0", "liquid_glass"),
            "1".repeat(64), PackOrigin.Signed,
            JSONObject("""{"schemaVersion":2,"id":"public-original","name":"Original","version":"1.0.0","baseSkin":"liquid_glass","host":{"abi":1,"module":"assets/surface.wasm","private":"host-only"},"signature":"trust-data","devicePath":"device-only"}"""),
            JSONObject("""{"radiusDp":12,"nativeDefaults":true,"private":"token-only"}"""),
            JSONObject("""{"home":{"heroAsset":"assets/photo.webp"},"private":"layout-only"}"""),
            emptyMap(), null,
            archive(
                "assets/surface.wasm" to byteArrayOf(0, 97, 115, 109),
                "assets/photo.webp" to byteArrayOf(1, 2, 3),
                "signature.json" to byteArrayOf(42)
            )
        )
        val draft = PocketStudioAuthorDraft(source, style = "Make the cards rounder")
        val request = draft.request("Return one JSON object.")
        assertEquals(request, draft.request("Return one JSON object."))
        assertTrue(request.contains("Make the cards rounder"))
        for (privateValue in listOf("trust-data", "device-only", "host-only", "token-only", "layout-only")) {
            assertFalse(request.contains(privateValue))
        }
        val reply = request.substringAfter("```json\n").substringBefore("\n```")
            .replace(""""radiusDp":12""", """"radiusDp":20""")
        assertTrue(JSONObject(reply).getJSONObject("tokens").getBoolean("nativeDefaults"))
        assertThrows(PocketStudioSourceMissingException::class.java) { pocketStudioAiCandidate(reply, sources = emptyList()) }
        val bytes = pocketStudioAiCandidate(reply, listOf(source))
        assertArrayEquals(bytes, pocketStudioDocumentCandidate(reply.encodeToByteArray(), listOf(source)))
        val entries = unpack(bytes)
        assertEquals(draft.personalId, json(entries, "manifest.json").getString("id"))
        val revisedTokens = json(entries, "tokens.json")
        assertEquals(20, revisedTokens.getInt("radiusDp"))
        assertTrue(revisedTokens.getBoolean("nativeDefaults"))
        assertArrayEquals(byteArrayOf(1, 2, 3), entries.getValue("assets/photo.webp"))
        assertArrayEquals(byteArrayOf(0, 97, 115, 109), entries.getValue("assets/surface.wasm"))
        assertFalse(entries.containsKey("signature.json"))
    }

    @Test
    fun aiEnvelopeAndFencedAnswerProduceTheSameCompleteArchive() {
        val json = """{"manifest":{"id":"ai-example"},"tokens":{},"layouts":{},"assets":{"assets/hero.webp":"AQID"}}"""
        val plain = pocketStudioAiCandidate(json, sources = emptyList())
        val answer = pocketStudioAiCandidate("Theme follows.\n\n```json\n$json\n```\n", sources = emptyList())
        assertArrayEquals(plain, answer)
        val entries = unpack(answer)
        assertEquals(setOf("manifest.json", "tokens.json", "layouts.json", "assets/hero.webp"), entries.keys)
        assertArrayEquals(byteArrayOf(1, 2, 3), entries.getValue("assets/hero.webp"))
        assertSame(plain, pocketStudioDocumentCandidate(plain, sources = emptyList()))
        assertArrayEquals(plain, pocketStudioDocumentCandidate(json.encodeToByteArray(), sources = emptyList()))
    }

    @Test
    fun invalidAiCandidateFailsBeforeItCanReplaceAPreview() {
        val valid = """{"manifest":{},"tokens":{},"layouts":{}}"""
        val bad = listOf(
            """{"manifest":{},"tokens":[],"layouts":{}}""",
            """{"manifest":{},"tokens":{},"layouts":{},"signature":{}}""",
            """{"manifest":{},"tokens":{},"layouts":{}} trailing data""",
            """{"manifest":{"bad":${"[".repeat(65)}0${"]".repeat(65)}},"tokens":{},"layouts":{}}""",
            "```json\n$valid\n```\n\n```json\n$valid\n```"
        )
        for (text in bad) {
            assertThrows(IllegalArgumentException::class.java) { pocketStudioAiCandidate(text, sources = emptyList()) }
        }
    }

    @Test
    fun realContentDetectsSameSizeReplacementAndReaderEnforcesBothLengthLimits() {
        val first = byteArrayOf(1, 2, 3)
        val next = byteArrayOf(1, 2, 4)
        assertArrayEquals(first, pocketStudioReadBounded(first.inputStream(), declaredLength = -1))
        assertNotEquals(pocketStudioFingerprint(first), pocketStudioFingerprint(next))
        val limit = POCKET_STUDIO_DOCUMENT_LIMIT
        assertThrows(PocketStudioSizeException::class.java) {
            pocketStudioReadBounded(first.inputStream(), declaredLength = limit.toLong() + 1)
        }
        assertThrows(PocketStudioSizeException::class.java) {
            pocketStudioReadBounded(ByteArray(limit + 1).inputStream(), declaredLength = 1)
        }
        assertEquals(limit, pocketStudioReadBounded(ByteArray(limit).inputStream(), declaredLength = -1).size)
    }

    private fun unpack(bytes: ByteArray): Map<String, ByteArray> =
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            }
        }

    private fun archive(vararg entries: Pair<String, ByteArray>): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for ((path, bytes) in entries) {
                zip.putNextEntry(ZipEntry(path))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun json(entries: Map<String, ByteArray>, name: String) = JSONObject(entries.getValue(name).decodeToString())
}
