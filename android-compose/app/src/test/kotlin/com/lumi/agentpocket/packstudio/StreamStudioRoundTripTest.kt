package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class StreamStudioRoundTripTest {
    @get:Rule val temporary = TemporaryFolder()

    private val inspector = PackInspector(roots = { "" }, imageBounds = { PackImage(1, 1, "image/png") })
    private val choices = StreamPolicy(
        StreamPolicy.Form.TERMINAL, StreamPolicy.Density.COMPACT,
        StreamPolicy.Process.INLINE, StreamPolicy.Grouping.SEPARATE,
        StreamPolicy.Metadata.LEADING, StreamPolicy.Actions.FOOTER, StreamPolicy.Rhythm.FADE
    )

    @Test
    fun editedArchiveOpensThroughHostAndPreservesTheOriginalMembers() {
        val original = fixture(
            host = """{"abi":1,"required":["layout.presets.v1"],"optional":["material.recipe.v1"],"extension":"keep"}"""
        )
        val draft = PocketStudioDraft.copyOf(original, "Terminal notes").copy(streamPolicy = choices)
        val preview = inspector.inspect(draft.archive())
        val host = preview.manifest.getJSONObject("host")

        assertEquals(choices, preview.streamPolicy)
        assertEquals(7, preview.manifest.getJSONObject("streamPolicy").length())
        assertEquals(1L, host.get("abi"))
        assertEquals("""["layout.presets.v1"]""", host.getJSONArray("required").toString())
        assertEquals("""["material.recipe.v1","stream.policy.v1"]""", host.getJSONArray("optional").toString())
        assertEquals("keep", host.getString("extension"))
        assertEquals("Theme description", preview.manifest.getString("description"))
        assertSameJson(original.tokens, preview.tokens)
        assertSameJson(original.layouts, preview.layouts)
        assertArrayEquals(original.assets.getValue("assets/sample.png"), preview.assets.getValue("assets/sample.png"))
        assertFalse(original.manifest.has("streamPolicy"))
        assertEquals(draft.id, preview.identity.id)
    }

    @Test
    fun requiredDeclarationAndUntouchedFieldsSurviveResetAndReopen() {
        val original = fixture(
            host = """{"abi":1,"required":["stream.policy.v1"],"optional":["layout.presets.v1"]}""",
            policy = """{"form":"reader","density":"native","rhythm":"smooth"}"""
        )
        val draft = PocketStudioDraft.copyOf(original, "My reader").copy(
            streamPolicy = original.streamPolicy.copy(form = StreamPolicy.Form.NATIVE)
        )
        val preview = inspector.inspect(draft.archive())
        val policy = preview.manifest.getJSONObject("streamPolicy")
        assertFalse(policy.has("form"))
        assertEquals("native", policy.getString("density"))
        assertEquals("smooth", policy.getString("rhythm"))
        assertSameJson(original.manifest.getJSONObject("host"), preview.manifest.getJSONObject("host"))
        val reset = inspector.inspect(draft.copy(streamPolicy = StreamPolicy.Native).archive())
        assertEquals(StreamPolicy.Native, reset.streamPolicy)
        assertSameJson(original.manifest.getJSONObject("host"), reset.manifest.getJSONObject("host"))
    }

    @Test
    fun declaredDefaultsUseTheSameHostPreviewWhileOldPrivateFieldsStayOpaque() {
        val undeclared = fixture(host = """{"abi":1}""", policy = """{"form":"terminal"}""")
        val required = fixture(host = """{"abi":1,"required":["stream.policy.v1"]}""")
        val optional = fixture(host = """{"abi":1,"optional":["stream.policy.v1"]}""", policy = """{"form":"native"}""")

        assertTrue(listOf(undeclared, required, optional).all { it.streamPolicy == StreamPolicy.Native })
        assertFalse(undeclared.manifest.declaresStudioStreamPolicy())
        assertTrue(required.manifest.declaresStudioStreamPolicy())
        assertTrue(optional.manifest.declaresStudioStreamPolicy())
    }

    @Test
    fun aCopyKeepsTheNativeAbiUntilOneOptionIsPicked() {
        val original = fixture()
        val draft = PocketStudioDraft.copyOf(original, "My theme")
        val native = inspector.inspect(draft.archive())
        assertEquals(StreamPolicy.Native, native.streamPolicy)
        assertFalse(native.manifest.has("streamPolicy"))
        assertFalse(native.manifest.has("host"))

        val scoped = inspector.inspect(draft.copy(streamPolicy = StreamPolicy(process = StreamPolicy.Process.DETAIL)).archive())
        assertEquals(1L, scoped.manifest.getJSONObject("host").get("abi"))
        assertEquals("stream.policy.v1", scoped.manifest.getJSONObject("host").getJSONArray("optional").getString(0))
        assertEquals("""{"process":"detail"}""", scoped.manifest.getJSONObject("streamPolicy").toString())
    }

    @Test
    fun nativeCopyKeepsLegacySvgForExistingThemes() {
        val original = fixture(legacySvg = true)
        val copy = inspector.inspect(PocketStudioDraft.copyOf(original, "Legacy copy").archive())

        assertFalse(copy.manifest.has("host"))
        assertEquals(StreamPolicy.Native, copy.streamPolicy)
        val copiedMembers = ZipInputStream(copy.archive.inputStream()).use { zip ->
            buildMap {
                while (true) {
                    val entry = zip.nextEntry ?: break
                    put(entry.name, zip.readBytes())
                }
            }
        }
        assertEquals("<svg/>", copiedMembers.getValue("assets/legacy.svg").decodeToString())
    }

    @Test
    fun aiRequestCarriesTheCurrentPolicyAndUsesTheSameHostValidator() {
        val original = fixture(
            host = """{"abi":1,"optional":["stream.policy.v1","material.recipe.v1"],"extension":"local"}""",
            policy = """{"form":"reader","rhythm":"smooth"}"""
        )
        val request = PocketStudioAuthorDraft(original, style = "Use an instant reveal").request(studioStreamPolicyChoices)
        val body = request.substringAfter("```json\n").substringBefore("\n```")
        assertTrue(request.contains("form = native | bubbles | terminal | journal | reader"))
        assertTrue(request.contains("rhythm = native | instant | smooth | fade"))
        assertFalse(request.contains("local-only"))

        val envelope = JSONObject(body)
        val manifest = envelope.getJSONObject("manifest")
        val streamPolicy = manifest.getJSONObject("streamPolicy")
        assertEquals("reader", streamPolicy.getString("form"))
        streamPolicy.put("rhythm", "instant")
        val revised = inspector.inspect(pocketStudioAiCandidate(envelope.toString(), listOf(original)))
        assertEquals(original.streamPolicy.copy(rhythm = StreamPolicy.Rhythm.INSTANT), revised.streamPolicy)
        assertArrayEquals(original.assets.getValue("assets/sample.png"), revised.assets.getValue("assets/sample.png"))
        assertSameJson(original.manifest.getJSONObject("host"), revised.manifest.getJSONObject("host"))
        assertEquals("local-only", revised.manifest.getString("extension"))
        assertSameJson(original.tokens, revised.tokens)
        assertSameJson(original.layouts, revised.layouts)

        streamPolicy.put("rhythm", "unknown")
        assertThrows(PackFailure::class.java) {
            inspector.inspect(pocketStudioAiCandidate(envelope.toString(), listOf(original)))
        }
        streamPolicy.put("rhythm", "instant")
        manifest.remove("host")
        val opaque = inspector.inspect(pocketStudioAiCandidate(envelope.toString(), listOf(original)))
        assertEquals(StreamPolicy.Native, opaque.streamPolicy)
        assertEquals("instant", opaque.manifest.getJSONObject("streamPolicy").getString("rhythm"))
    }

    @Test
    fun librarySavesAndReopensTheSameArchiveAndUndoRestoresNativePolicy() {
        val glass = fixture().archive
        val paper = fixture(baseSkin = "paper_journal").archive
        val library = FilePocketPackLibrary(
            directory = temporary.root,
            readAsset = { if (it.endsWith("paper_journal.aptheme")) paper else glass },
            inspector = inspector
        )
        val original = library.builtins().single { it.identity.baseSkin == "liquid_glass" }
        val preview = library.inspect(PocketStudioDraft.copyOf(original, "Flow copy").copy(streamPolicy = choices).archive())
        library.adopt(preview)
        library.confirmDisplayed(preview.digest)

        val reopened = requireNotNull(library.current())
        assertEquals(choices, reopened.streamPolicy)
        assertArrayEquals(preview.archive, pocketStudioDocumentCandidate(reopened.archive))
        assertEquals(preview.digest, inspector.inspect(reopened.archive).digest)
        assertTrue(library.canUndo())
        assertEquals(original.digest, library.restorePrevious()?.digest)
        assertEquals(StreamPolicy.Native, library.current()?.streamPolicy)
    }

    private fun assertSameJson(expected: JSONObject, actual: JSONObject) {
        val parser = kotlinx.serialization.json.Json
        assertEquals(parser.parseToJsonElement(expected.toString()), parser.parseToJsonElement(actual.toString()))
    }

    @Test fun optingIntoStreamLayoutOnLegacyArtKeepsAssetOpaque() {
        val original = fixture(legacySvg = true, policy = """{"privateV1Key":17}""")
        val draft = PocketStudioDraft.copyOf(original, "Field notes")
        val plain = inspector.inspect(draft.archive())
        assertEquals(17, plain.manifest.getJSONObject("streamPolicy").getInt("privateV1Key"))

        val edited = inspector.inspect(draft.copy(streamPolicy = StreamPolicy(form = StreamPolicy.Form.READER)).archive())
        assertEquals(StreamPolicy.Form.READER, edited.streamPolicy.form)
        assertFalse(edited.assets.containsKey("assets/legacy.svg"))
        assertArrayEquals("<svg/>".encodeToByteArray(), PackArchive(edited.archive).read()["assets/legacy.svg"])
    }

    private fun fixture(
        host: String? = null,
        policy: String? = null,
        baseSkin: String = "liquid_glass",
        legacySvg: Boolean = false
    ): PocketPack {
        val manifest = JSONObject(
            """{"schemaVersion":2,"name":"Studio fixture","version":"1.0.0","description":"Theme description","extension":"local-only"}"""
        ).put("baseSkin", baseSkin).put("id", baseSkin.replace('_', '-'))
        host?.let { manifest.put("host", JSONObject(it)) }
        policy?.let { manifest.put("streamPolicy", JSONObject(it)) }
        val palette = JSONObject(
            """{"surface":"#FFFFFF","panelSurface":"#EEEEEE","ink":"#222222","muted":"#444444","accent":"#194952","divider":"#AAAAAA","scrim":"#000000"}"""
        )
        val tokens = JSONObject("""{"material":"paper","motion":"paper_ink","radiusDp":8,"nativeDefaults":true,"extension":"local-only"}""")
            .put("light", palette).put("dark", palette)
        val entries = mutableMapOf(
            "manifest.json" to manifest.toString().encodeToByteArray(),
            "tokens.json" to tokens.toString().encodeToByteArray(),
            "layouts.json" to """{"home":{"presentation":"index"},"process":{"presentation":"page"},"extension":"local-only"}""".encodeToByteArray(),
            "assets/sample.png" to byteArrayOf(1, 3, 5, 7)
        )
        if (legacySvg) entries["assets/legacy.svg"] = "<svg/>".encodeToByteArray()
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            for ((name, data) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data)
                zip.closeEntry()
            }
        }
        return inspector.inspect(bytes.toByteArray())
    }
}
