package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class StreamPolicyContractTest {
    @get:Rule val temp = TemporaryFolder()

    private val inspector = PackInspector({ error("No signature expected") }, { error("No raster expected") })

    @Test fun legacyBuiltinsAndExamplesKeepAbiOneNativeChat() {
        assertEquals(1, PocketPackCapabilities.HOST_ABI)
        val library = FilePocketPackLibrary(temp.root, { path ->
            repoFile("android-compose/app/src/main/assets/$path").readBytes()
        }, inspector)
        val cases = listOf(
            LegacySkin("liquid_glass", "liquid-glass", "glass", "glass_island", "sheet"),
            LegacySkin("paper_journal", "paper-journal", "paper", "paper_note", "page")
        )
        val builtins = library.builtins().associateBy { it.identity.baseSkin }
        assertEquals(cases.map { it.skin }.toSet(), builtins.keys)
        for (legacy in cases) {
            val builtin = builtins.getValue(legacy.skin)
            val example = inspector.inspect(example(legacy.example))
            assertEquals(PackOrigin.Builtin, builtin.origin)
            assertEquals(PackOrigin.Personal, example.origin)
            assertTrue(example.tokens.getBoolean("nativeDefaults"))
            for (pack in listOf(builtin, example)) {
                assertEquals(legacy.skin, pack.identity.baseSkin)
                assertEquals(StreamPolicy.Native, pack.streamPolicy)
                assertEquals(legacy.token, pack.tokens.getString("material"))
                assertEquals(legacy.bubble, pack.layout(PocketSlot.Chat)?.getString("bubbleStyle"))
                assertEquals(legacy.process, pack.layout(PocketSlot.Process)?.getString("presentation"))
                for (dark in listOf(false, true)) {
                    assertNull(pack.materialRecipe(PocketSlot.Message, dark))
                }
            }
        }
        assertEquals(StreamPolicy.Native, inspector.inspect(example("starter")).streamPolicy)
    }

    @Test fun requiredAndOptionalAreEquivalentAndOmittedKeysInheritNative() {
        val wire = """{"form":"terminal","density":"compact","process":"capsule",
            "grouping":"separate","metadata":"leading","actions":"footer","rhythm":"instant"}"""
        val expected = StreamPolicy(
            StreamPolicy.Form.TERMINAL, StreamPolicy.Density.COMPACT, StreamPolicy.Process.CAPSULE,
            StreamPolicy.Grouping.SEPARATE, StreamPolicy.Metadata.LEADING, StreamPolicy.Actions.FOOTER,
            StreamPolicy.Rhythm.INSTANT
        )
        for (declaration in listOf("required", "optional")) {
            val complete = load(declaration, JSONObject(wire))
            assertEquals(expected, complete.streamPolicy)
            val abi = complete.manifest.getJSONObject("host").get("abi")
            assertTrue(abi is Int || abi is Long)
            assertNull(complete.module)
            assertEquals(StreamPolicy.Native, load(declaration, null).streamPolicy)
            assertEquals(StreamPolicy.Native, load(declaration, JSONObject()).streamPolicy)
            val partial = load(declaration, JSONObject("""{"form":"reader"}"""))
            assertEquals(StreamPolicy(form = StreamPolicy.Form.READER), partial.streamPolicy)
        }
    }

    @Test fun remainingAbiOneWireChoicesLoadThroughTheArchiveInspector() {
        val choices = listOf(
            """{"form":"bubbles","density":"comfortable","process":"inline","grouping":"compact",
                "metadata":"trailing","actions":"header","rhythm":"smooth"}""" to StreamPolicy(
                StreamPolicy.Form.BUBBLES, StreamPolicy.Density.COMFORTABLE, StreamPolicy.Process.INLINE,
                StreamPolicy.Grouping.COMPACT, StreamPolicy.Metadata.TRAILING, StreamPolicy.Actions.HEADER,
                StreamPolicy.Rhythm.SMOOTH
            ),
            """{"form":"journal","process":"detail","rhythm":"fade"}""" to StreamPolicy(
                form = StreamPolicy.Form.JOURNAL, process = StreamPolicy.Process.DETAIL, rhythm = StreamPolicy.Rhythm.FADE
            ),
            """{"form":"native","density":"native","process":"native","grouping":"native",
                "metadata":"native","actions":"native","rhythm":"native"}""" to StreamPolicy.Native
        )
        for ((wire, expected) in choices) {
            assertEquals(expected, load("optional", JSONObject(wire)).streamPolicy)
        }
    }

    @Test fun legacyPrivateStreamPolicyFieldLeavesNativeDefaultsInPlace() {
        val historical = JSONObject("""{"form":"reader","internalLabel":"legacy author notes"}""")
        assertEquals(StreamPolicy.Native, load(null, historical).streamPolicy)
    }

    @Test fun malformedOptInPolicyAndNewAbiFailDuringInspection() {
        rejects(PackProblem.ExpectedObject, "manifest.json.streamPolicy") { load("required", JSONArray()) }
        rejects(PackProblem.ExpectedObject, "manifest.json.streamPolicy") { load("required", JSONObject.NULL) }
        for ((key, value) in listOf("form" to "Reader", "actions" to "approve", "approve" to "native")) {
            rejects(PackProblem.FieldValue, "manifest.json.streamPolicy.$key") {
                load("optional", JSONObject().put(key, value))
            }
        }
        rejects(PackProblem.ExpectedString, "manifest.json.streamPolicy.density") {
            load("optional", JSONObject().put("density", 1))
        }
        rejects(PackProblem.UnsupportedAbi, "2") { load("required", JSONObject(), abi = 2) }
        rejects(PackProblem.ExpectedNumber, "manifest.json.host.abi") { load("required", JSONObject(), abi = "1") }
    }

    private fun load(declaration: String?, policy: Any?, abi: Any = 1): PocketPack = inspector.inspect(example("starter") {
        val host = JSONObject().put("abi", abi)
        if (declaration != null) host.put(declaration, JSONArray(listOf("stream.policy.v1")))
        put("host", host)
        if (policy != null) put("streamPolicy", policy)
    })

    private fun rejects(problem: PackProblem, vararg details: String, attempt: () -> PocketPack) {
        val failure = assertThrows(PackFailure::class.java) { attempt() }
        assertEquals(problem, failure.problem)
        assertEquals(details.toList(), failure.details)
    }

    private fun example(folder: String, editManifest: (JSONObject.() -> Unit)? = null): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            for (entry in listOf("manifest.json", "tokens.json", "layouts.json")) {
                val bytes = repoFile("theme-kit/examples/$folder/$entry").readBytes()
                val contents = if (entry == "manifest.json" && editManifest != null) {
                    JSONObject(bytes.decodeToString()).apply(editManifest).toString().encodeToByteArray()
                } else bytes
                zip.putNextEntry(ZipEntry(entry))
                zip.write(contents)
                zip.closeEntry()
            }
        }
        return output.toByteArray()
    }

    private fun repoFile(path: String): File = generateSequence(File(".").canonicalFile) { it.parentFile }
        .map { File(it, path) }.first(File::isFile)

    private data class LegacySkin(
        val skin: String, val example: String, val token: String, val bubble: String, val process: String
    )
}
