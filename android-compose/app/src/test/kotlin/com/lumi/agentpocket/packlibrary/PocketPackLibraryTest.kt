package com.lumi.agentpocket

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

class PocketPackLibraryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun apkArchivesAreFullPackagesAndRoundTripExactly() {
        val library = library(temp.root)
        val builtin = library.builtins()
        assertEquals(listOf("liquid-glass", "paper-journal"), builtin.map { it.identity.id })
        assertEquals(listOf("liquid_glass", "paper_journal"), builtin.map { it.identity.baseSkin })
        assertEquals(listOf("cards", "index"), builtin.map { it.layout(PocketSlot.Home)?.getString("presentation") })
        assertEquals(listOf("sheet", "page"), builtin.map { it.layout(PocketSlot.Process)?.getString("presentation") })
        for (pack in builtin) {
            val skin = pack.identity.baseSkin
            val bytes = asset("pocket-themes/$skin.aptheme")
            assertEquals(PackOrigin.Builtin, pack.origin)
            assertTrue(pack.tokens.getBoolean("nativeDefaults"))
            assertTrue(PocketSlot.entries.all { pack.materialRecipe(it, false) == null && pack.materialRecipe(it, true) == null })
            assertTrue(PocketSlot.entries.all { pack.layout(it) != null })
            assertArrayEquals(bytes, pack.archive)
            val inspected = library.inspect(bytes)
            assertEquals(pack.digest, inspected.digest)
            assertEquals(PackOrigin.Builtin, inspected.origin)
            bytes[0] = 0
            assertArrayEquals(pack.archive, inspected.archive)
        }
    }

    @Test fun interoperabilityVectorsUseThePackReader() {
        val scenarios = JSONObject(repoFile("theme-kit/vectors/host-abi-1.json").readText()).getJSONArray("scenarios")
        for (index in 0 until scenarios.length()) {
            val scenario = scenarios.getJSONObject(index)
            val entries = starter()
            val host = scenario.getJSONObject("host")
            edit(entries, "manifest.json") { put("host", host) }
            if (scenario.has("moduleBase64")) {
                entries[host.getString("module")] = Base64.getDecoder().decode(scenario.getString("moduleBase64"))
            }
            val raw = zip(entries)
            if (scenario.getString("expect") == "reject") {
                val error = assertThrows(PackFailure::class.java) { inspector().inspect(raw) }
                if (scenario.has("missing")) {
                    assertEquals(PackProblem.UnsupportedCapability, error.problem)
                    assertEquals(listOf(scenario.getString("missing")), error.details)
                }
            } else {
                val pack = inspector().inspect(raw)
                assertEquals(PackOrigin.Personal, pack.origin)
                assertArrayEquals(raw, pack.archive)
                assertNull(pack.module)
                assertEquals("glass", pack.tokens.getString("material"))
            }
        }
    }

    @Test fun realScalarProbeExportsAndOptionalBadEffectUsesStaticRecipe() {
        val fixture = Base64.getMimeDecoder().decode(repoFile("theme-kit/vectors/scalar-probe.base64").readText())
        val entries = starter()
        edit(entries, "manifest.json") {
            put("host", JSONObject(
                """{"abi":1,"required":["surface.wasm.i32.v1","input.drag.v1"],"module":"assets/effect.wasm"}"""
            ))
        }
        entries["assets/effect.wasm"] = fixture
        val pack = inspector().inspect(zip(entries))
        val module = requireNotNull(pack.module)
        assertEquals(90, module.function("gesture").call(165, 0, 1, 0))
        assertEquals(0xff547080.toInt(), module.function("surface").call(0, 0, 0, 0))

        val gestureName = fixture.toString(Charsets.ISO_8859_1).indexOf("gesture")
        val surfaceOnly = fixture.copyOf().also { "another".toByteArray().copyInto(it, gestureName) }
        entries["assets/effect.wasm"] = surfaceOnly
        assertProblem(PackProblem.ModuleCapability, "input.drag.v1") { inspector().inspect(zip(entries)) }

        entries["assets/effect.wasm"] = fixture.copyOf(fixture.size - 1)
        assertThrows(IllegalArgumentException::class.java) { inspector().inspect(zip(entries)) }
        edit(entries, "manifest.json") {
            getJSONObject("host").put("optional", getJSONObject("host").remove("required"))
        }
        assertNull(inspector().inspect(zip(entries)).module)
        entries["assets/effect.wasm"] = ByteArray(0)
        assertNull(inspector().inspect(zip(entries)).module)
    }

    @Test fun packLabelsCountUnicodeCodePointsDuringReadingAndEditing() {
        val name = "Tide Atlas — Harbour Charts and Sounding Notes 🌊"
        assertEquals(48, name.codePointCount(0, name.length))
        val copyPrefix = "a".repeat(35) + "🌊"
        assertEquals(copyPrefix, (copyPrefix + "abc").limitPackLabel(36))
        val entries = starter()
        edit(entries, "manifest.json") {
            put("name", name)
            put("author", name)
        }
        val original = inspector().inspect(zip(entries))
        assertEquals(name, original.identity.name)
        val copy = PocketStudioDraft.copyOf(original, name + "!")
        val derived = inspector().inspect(copy.archive())
        assertEquals(name, derived.identity.name)
        assertEquals(name, derived.manifest.getString("author"))
        for (field in listOf("name", "author")) {
            edit(entries, "manifest.json") {
                put("name", name)
                put("author", name)
                put(field, name + "!")
            }
            assertProblem(PackProblem.FieldValue, "manifest.json.$field") { inspector().inspect(zip(entries)) }
        }
    }

    @Test fun manifestVersionAndUnknownOptionalPresetsUseHostRules() {
        val entries = starter()
        edit(entries, "layouts.json") {
            getJSONObject("chat").put("bubbleStyle", "future-bubble")
            getJSONObject("home").put("presentation", "future-home")
            put("process", JSONObject().put("presentation", "future-process"))
        }
        val raw = zip(entries)
        val pack = inspector().inspect(raw)
        assertTrue(listOf(PocketSlot.Home, PocketSlot.Chat, PocketSlot.Process).all {
            val layout = requireNotNull(pack.layout(it))
            !layout.has("presentation") && !layout.has("bubbleStyle")
        })
        assertArrayEquals(raw, pack.archive)
        assertProblem(PackProblem.AppUpdateNeeded, "188") { inspector(hostVersion = 187).inspect(raw) }
    }

    @Test fun archiveRejectsTruncationDuplicateNamesAliasesAndCorruption() {
        val entries = starter()
        val raw = zip(entries, stored = true)
        val extraLength = (raw[28].toInt() and 255) + ((raw[29].toInt() and 255) shl 8)
        val badCrc = raw.copyOf().apply { this[30 + "manifest.json".length + extraLength] = 'X'.code.toByte() }
        val missingCentral = raw.copyOf(raw.size - 22)
        val invalidPaths = listOf("assets/../mark.png", "/assets/mark.png", "assets\\mark.png",
            "assets//mark.png", "assets/./mark.png", "assets/ mark.png", "assets/mark.html")
        for (path in invalidPaths) {
            assertProblem(PackProblem.UnsupportedPath, path) {
                inspector().inspect(zip(entries + (path to byteArrayOf(1))))
            }
        }
        val pathA = "assets/one.png"
        val pathB = "assets/two.png"
        val withAssets = zip(entries + mapOf(pathA to byteArrayOf(1), pathB to byteArrayOf(2)))
        val duplicate = replacePath(withAssets, pathB, pathA)
        val splitDirectory = replacePath(withAssets, pathA, "assets/bad.png", centralOnly = true)
        val fileAsDirectory = zip(entries + mapOf(pathA to byteArrayOf(1), "$pathA/two.png" to byteArrayOf(2)))
        assertProblem(PackProblem.EntryIntegrity, "manifest.json") { inspector().inspect(badCrc) }
        assertProblem(PackProblem.ArchiveDirectory) { inspector().inspect(missingCentral) }
        assertProblem(PackProblem.DuplicatePath, pathA) { inspector().inspect(duplicate) }
        assertProblem(PackProblem.EntryIntegrity, "assets/bad.png") { inspector().inspect(splitDirectory) }
        assertProblem(PackProblem.FilePathConflict, "$pathA/two.png") { inspector().inspect(fileAsDirectory) }
    }

    @Test fun boundsAndReferencesAreCheckedBeforeAssetsReachRenderers() {
        val entries = starter()
        val tooMany = entries + (0..63).associate { "assets/$it.png" to byteArrayOf(1) }
        val inflated = entries + ("assets/big.png" to ByteArray(1_572_865))
        for (invalid in listOf(tooMany, inflated)) {
            assertThrows(IllegalArgumentException::class.java) { inspector().inspect(zip(invalid)) }
        }
        val image = mapOf("assets/hero.png" to byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) {
            inspector(bounds = PackImage(4097, 1, "image/png")).inspect(zip(entries + image))
        }
        assertThrows(IllegalArgumentException::class.java) {
            inspector(bounds = PackImage(4096, 4096, "image/png")).inspect(zip(entries + image))
        }
        edit(entries, "layouts.json") { getJSONObject("home").put("heroAsset", "assets/hero.png") }
        assertProblem(PackProblem.AssetMissing, "layouts.json.home.heroAsset", "assets/hero.png") {
            inspector().inspect(zip(entries))
        }
        assertEquals(setOf("assets/hero.png"), inspector().inspect(zip(entries + image)).assets.keys)
        edit(entries, "tokens.json") {
            put("materials", JSONObject("""{"panel":{"base":"glass","layers":[{"type":"texture","asset":"assets/missing.webp"}]}}"""))
        }
        assertProblem(PackProblem.AssetMissing, "tokens.json.materials.panel.layers[0].asset", "assets/missing.webp") {
            inspector().inspect(zip(entries + image))
        }
    }

    @Test fun strictJsonRejectsAmbiguousAndDeepDocuments() {
        val entries = starter()
        val invalid = listOf(
            """{"id":"a","id":"b"}""",
            """{"extra":[[[[[[[[[[[[[[[[[[0]]]]]]]]]]]]]]]]]]}""",
            """{'id':'single-quote'}""",
            """{"value":NaN}""",
            """{"value":false}{}""",
            """{"value":"\u00ZZ"}"""
        )
        for (raw in invalid.map(String::toByteArray) + listOf(byteArrayOf(34, 0xc3.toByte(), 34))) {
            entries["manifest.json"] = raw
            assertProblem(PackProblem.JsonInvalid, "manifest.json") { inspector().inspect(zip(entries)) }
        }
    }

    @Test fun legacySvgHeroSurvivesAdoptionAndExportAsOpaqueArchiveBytes() {
        val entries = starter()
        val path = "assets/covers/legacy.SVG"
        val opaque = byteArrayOf(0xff.toByte(), 0, 60, 62)
        edit(entries, "layouts.json") { getJSONObject("home").put("heroAsset", path) }
        entries[path] = opaque
        val raw = zip(entries)
        val neverDecodeSvg = PackInspector({ "" }, { error("SVG reached the image decoder") })
        val library = FilePocketPackLibrary(temp.root, ::asset, neverDecodeSvg)
        val preview = library.inspect(raw)
        assertEquals(path, preview.layout(PocketSlot.Home)?.getString("heroAsset"))
        assertTrue(preview.assets.isEmpty())
        library.adopt(preview)
        library.confirmDisplayed(preview.digest)
        val reopened = FilePocketPackLibrary(temp.root, ::asset, neverDecodeSvg)
        val exported = requireNotNull(reopened.current()).archive
        assertArrayEquals(raw, exported)
        assertArrayEquals(opaque, PackArchive(exported).read().getValue(path))
    }

    @Test fun legacySvgCannotBecomeAHostOrRuntimeAssetAndRemainsBounded() {
        val entries = starter()
        val path = "assets/legacy.svg"
        val svg = path to byteArrayOf(1)
        val field = "tokens.json.materials.panel.layers[0].asset"
        val withTexture = entries.toMutableMap()
        edit(withTexture, "tokens.json") {
            put("materials", JSONObject("""{"panel":{"base":"glass","layers":[{"type":"texture","asset":"$path"}]}}"""))
        }
        assertProblem(PackProblem.AssetMissing, field, path) { inspector().inspect(zip(withTexture + svg)) }
        val hostPack = entries.toMutableMap()
        edit(hostPack, "manifest.json") { put("host", JSONObject().put("abi", 1)) }
        assertProblem(PackProblem.UnsupportedPath, path) { inspector().inspect(zip(hostPack + svg)) }
        val traversal = "assets/../legacy.svg"
        assertProblem(PackProblem.UnsupportedPath, traversal) {
            inspector().inspect(zip(entries + (traversal to byteArrayOf(1))))
        }
        assertProblem(PackProblem.EntrySize, path) {
            inspector().inspect(zip(entries + (path to ByteArray(1_572_865))))
        }
        val nominal = ByteArray(1_572_864)
        val tooManyBytes = (1..6).associate { "assets/$it.svg" to nominal }
        assertProblem(PackProblem.ArchiveBudget) { inspector().inspect(zip(entries + tooManyBytes)) }
    }

    @Test fun signedLegacySvgMustMatchItsOriginalArchiveDigest() {
        val entries = starter()
        val path = "assets/signed.svg"
        entries[path] = byteArrayOf(1)
        val key = key("secp256r1")
        val parser = PackInspector({ root(key) }, { error("Signed SVG reached the image decoder") })
        val members = signed(entries, key)
        assertEquals(PackOrigin.Signed, parser.inspect(zip(members)).origin)
        assertProblem(PackProblem.SignatureDigest, path) {
            parser.inspect(zip(members + (path to byteArrayOf(2))))
        }
        assertProblem(PackProblem.SignatureCoverage) { parser.inspect(zip(members - path)) }
    }

    @Test fun signaturesBindEveryOriginalMemberToTheApkP256Root() {
        val p256 = key("secp256r1")
        val p384 = key("secp384r1")
        val entries = starter()
        // The supplementary and BMP path order differs from UTF-16 String ordering.
        val first = "assets/\uE000.png"
        val second = "assets/\uD800\uDC00.png"
        entries[second] = byteArrayOf(2)
        entries[first] = byteArrayOf(1)
        val order = listOf(first, second, "layouts.json", "manifest.json", "tokens.json")
        val signed = signed(entries, p256, order)
        val trusted = inspector(root(p384) + "\n" + root(p256))
        assertEquals(PackOrigin.Signed, trusted.inspect(zip(signed)).origin)
        assertThrows(IllegalArgumentException::class.java) { inspector(root(key("secp256r1"))).inspect(zip(signed)) }
        assertThrows(IllegalArgumentException::class.java) { inspector(root(p384)).inspect(zip(signed(entries, p384))) }
        assertProblem(PackProblem.SignatureDigest, first) { trusted.inspect(zip(signed + (first to byteArrayOf(7)))) }
        assertProblem(PackProblem.SignatureCoverage) { trusted.inspect(zip(signed(entries, p256, order.drop(1)))) }
        val malformed = signed + ("signature.json" to """{"files":{},"signature":"hello"}""".toByteArray())
        assertThrows(IllegalArgumentException::class.java) { trusted.inspect(zip(malformed)) }
    }

    @Test fun manifestClaimsCannotCreateTrustedOrDowngradedPackages() {
        val entries = starter()
        assertEquals(PackOrigin.Personal, inspector().inspect(zip(entries)).origin)
        edit(entries, "manifest.json") { put("origin", "signed") }
        assertProblem(PackProblem.FileMissing, "signature.json") { inspector().inspect(zip(entries)) }
        edit(entries, "manifest.json") { put("origin", "builtin") }
        assertProblem(PackProblem.BuiltinOrigin) { inspector().inspect(zip(entries)) }
    }

    @Test fun errorResourcesResolveAtReadTimeAndKeepBothLocators() {
        val entries = starter()
        edit(entries, "layouts.json") { getJSONObject("home").put("heroAsset", "assets/cover.png") }
        val failure = assertProblem(PackProblem.AssetMissing, "layouts.json.home.heroAsset", "assets/cover.png") {
            inspector().inspect(zip(entries))
        }
        var language = "values"
        val localized = failure.localizedBy { problem, details ->
            assertEquals(R.string.pocket_pack_error_asset_missing, problem.resourceId)
            val template = errorResource(language, "pocket_pack_error_asset_missing")
            String.format(Locale.ROOT, template, *details.toTypedArray())
        }
        assertEquals("layouts.json.home.heroAsset refers to a missing asset: assets/cover.png.",
            localized.localizedMessage)
        language = "values-zh"
        assertEquals("layouts.json.home.heroAsset 引用了缺失的资源：assets/cover.png。", localized.localizedMessage)
        assertSame(failure, localized.cause)
    }

    @Test fun invalidNestedTypesAndStorageFailuresKeepTheirLocation() {
        val entries = starter()
        edit(entries, "manifest.json") { put("host", JSONObject("""{"required":[1]}""")) }
        assertProblem(PackProblem.ExpectedString, "manifest.json.host.required[0]") { inspector().inspect(zip(entries)) }
        val library = library(temp.newFile())
        val pack = packageVersion(library, "1.0.0")
        assertProblem(PackProblem.StorageFailed, "${pack.digest}.aptheme") { library.adopt(pack) }
    }

    @Test fun neverConfirmedAdoptionRollsBackOnStartupAndLateConfirmationIsIgnored() {
        val dir = temp.root
        val library = library(dir)
        val first = packageVersion(library, "1.0.0")
        val second = packageVersion(library, "2.0.0")
        assertNull(library.current())
        library.adopt(first)
        library.confirmDisplayed(first.digest)
        library.adopt(second)
        library.adopt(second)
        assertEquals(second.digest, library.current()?.digest)
        library.confirmDisplayed(first.digest)
        assertEquals(second.digest, library.current()?.digest)

        val reopened = library(dir)
        assertEquals(first.digest, reopened.current()?.digest)
        reopened.confirmDisplayed(second.digest)
        assertEquals(listOf(first.digest), reopened.installed().map { it.digest })
        assertFalse(File(dir, "${second.digest}.aptheme").exists())
    }

    @Test fun startupUsesPreviousConfirmedIfCurrentIsDamagedAndThenUsesApkDefault() {
        val dir = temp.root
        val library = library(dir)
        val first = packageVersion(library, "1.0.0")
        val second = packageVersion(library, "2.0.0")
        library.adopt(first)
        library.confirmDisplayed(first.digest)
        library.adopt(second)
        library.confirmDisplayed(second.digest)
        File(dir, "${second.digest}.aptheme").writeText("broken")
        val recovered = library(dir)
        assertEquals(first.digest, recovered.current()?.digest)
        assertFalse(recovered.canUndo())
        assertEquals(first.digest, recovered.restorePrevious()?.digest)
        assertEquals(first.digest, library(dir).restorePrevious()?.digest)
        File(dir, "${first.digest}.aptheme").writeText("broken")
        assertNull(library(dir).current())
        assertEquals(2, library(dir).builtins().size)
    }

    @Test fun explicitBuiltinClearsOverlayAndKeepsSelectionAcrossApkUpdates() {
        val dir = temp.root
        val library = library(dir)
        val personal = packageVersion(library, "1.0.0")
        library.adopt(personal)
        library.confirmDisplayed(personal.digest)
        val paper = library.builtins().last()
        library.adopt(paper)
        library.confirmDisplayed(paper.digest)

        val updated = PackArchive(paper.archive).read().toMutableMap()
        edit(updated, "manifest.json") { put("version", "1.0.1") }
        val reopened = library(dir) { path ->
            if (path.endsWith("paper_journal.aptheme")) zip(updated) else asset(path)
        }
        assertEquals("1.0.1", reopened.current()?.identity?.version)
        assertEquals(PackOrigin.Builtin, reopened.current()?.origin)
        assertEquals(listOf(personal.digest), reopened.installed().map { it.digest })
        assertEquals(personal.digest, reopened.restorePrevious()?.digest)
        reopened.restoreBuiltin()
        assertNull(library(dir).current())
    }

    @Test fun adoptionRejectsChangedBytesAndUndoRestoresTheLastDisplayedVersion() {
        val library = library(temp.root)
        val first = packageVersion(library, "1.0.0")
        val second = packageVersion(library, "2.0.0")
        library.adopt(first)
        library.confirmDisplayed(first.digest)
        library.adopt(second)
        assertTrue(library.canUndo())
        assertEquals(first.digest, library.restorePrevious()?.digest)
        library.adopt(second)
        library.confirmDisplayed(second.digest)
        assertTrue(library.canUndo())
        assertEquals(first.digest, library.restorePrevious()?.digest)
        assertFalse(library.canUndo())
        assertEquals(first.digest, library.restorePrevious()?.digest)
        val reopened = library(temp.root)
        assertFalse(reopened.canUndo())
        assertEquals(first.digest, reopened.restorePrevious()?.digest)
        second.archive[0] = 0
        assertThrows(IllegalArgumentException::class.java) { library.adopt(second) }
        assertEquals(first.digest, library.current()?.digest)
    }

    @Test fun firstAdoptionRemembersNativeSelectionForPendingAndConfirmedUndo() {
        val dir = temp.root
        var skin = "paper_journal"
        val library = library(dir, nativeSkin = { skin })
        assertFalse(library.canUndo())
        assertNull(library.restorePrevious())
        val overlay = packageVersion(library, "1.0.0")
        library.adopt(overlay)
        skin = "liquid_glass"
        assertTrue(library.canUndo())
        assertEquals("paper_journal", library.restorePrevious()?.identity?.baseSkin)
        assertFalse(library.canUndo())

        library.adopt(overlay)
        library.confirmDisplayed(overlay.digest)
        val reopened = library(dir)
        assertTrue(reopened.canUndo())
        assertEquals("paper_journal", reopened.restorePrevious()?.identity?.baseSkin)
        assertFalse(reopened.canUndo())
        assertEquals("paper_journal", library(dir).restorePrevious()?.identity?.baseSkin)
    }

    @Test fun interruptedFirstAdoptionRestoresThePersistedNativeSelection() {
        val dir = temp.root
        val library = library(dir, nativeSkin = { "paper_journal" })
        val overlay = packageVersion(library, "1.0.0")
        library.adopt(overlay)
        assertTrue(library.canUndo())

        val reopened = library(dir, nativeSkin = { "liquid_glass" })
        assertFalse(reopened.canUndo())
        assertEquals("paper_journal", reopened.current()?.identity?.baseSkin)
        reopened.confirmDisplayed(overlay.digest)
        assertEquals("paper_journal", reopened.restorePrevious()?.identity?.baseSkin)
    }

    private fun library(
        dir: File, nativeSkin: () -> String = { "liquid_glass" }, readAsset: (String) -> ByteArray = ::asset
    ) = FilePocketPackLibrary(dir, readAsset, inspector(), nativeSkin)

    private fun assertProblem(problem: PackProblem, vararg details: String, operation: () -> Unit): PackFailure {
        val failure = assertThrows(PackFailure::class.java) { operation() }
        assertEquals(problem, failure.problem)
        assertEquals(details.toList(), failure.details)
        return failure
    }

    private fun errorResource(values: String, key: String): String {
        val file = repoFile("android-compose/app/src/main/res/$values/strings_pocket_pack_library.xml")
        val strings = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("string")
        return (0 until strings.length).map { strings.item(it) as Element }
            .single { it.getAttribute("name") == key }.textContent
    }

    private fun inspector(roots: String = "", bounds: PackImage = PackImage(32, 32, "image/png"),
                          hostVersion: Long = 188) = PackInspector({ roots }, { bounds }, { hostVersion })

    private fun asset(path: String) = repoFile("android-compose/app/src/main/assets/$path").readBytes()

    private fun repoFile(path: String): File = generateSequence(File(".").canonicalFile) { it.parentFile }
        .map { File(it, path) }.first(File::isFile)

    private fun starter(): MutableMap<String, ByteArray> =
        listOf("manifest.json", "tokens.json", "layouts.json").associateWithTo(linkedMapOf()) {
            repoFile("theme-kit/examples/starter/$it").readBytes()
        }

    private fun edit(entries: MutableMap<String, ByteArray>, path: String, edit: JSONObject.() -> Unit) {
        entries[path] = JSONObject(entries.getValue(path).toString(Charsets.UTF_8)).apply(edit)
            .toString().toByteArray(Charsets.UTF_8)
    }

    private fun packageVersion(library: PocketPackLibrary, version: String): PocketPack {
        val entries = starter()
        edit(entries, "manifest.json") { put("version", version) }
        return library.inspect(zip(entries))
    }

    private fun zip(files: Map<String, ByteArray>, stored: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes, Charsets.UTF_8).use { writer ->
            for ((path, contents) in files) {
                val entry = ZipEntry(path).apply {
                    // Stable ZIP bytes for the APK version simulation.
                    time = 0
                    if (stored) {
                        method = ZipEntry.STORED
                        size = contents.size.toLong()
                        crc = CRC32().apply { update(contents) }.value
                    }
                }
                writer.putNextEntry(entry)
                writer.write(contents)
                writer.closeEntry()
            }
        }
        return bytes.toByteArray()
    }

    private fun replacePath(bytes: ByteArray, old: String, new: String, centralOnly: Boolean = false): ByteArray {
        val text = bytes.toString(Charsets.ISO_8859_1)
        val result = bytes.copyOf()
        val replacement = new.toByteArray(Charsets.US_ASCII)
        assertEquals(old.length, replacement.size)
        if (!centralOnly) replacement.copyInto(result, text.indexOf(old))
        replacement.copyInto(result, text.lastIndexOf(old))
        return result
    }

    private fun key(curve: String): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec(curve))
        generateKeyPair()
    }

    private fun root(pair: KeyPair) = Base64.getUrlEncoder().withoutPadding().encodeToString(pair.public.encoded)

    private fun signed(entries: Map<String, ByteArray>, pair: KeyPair,
                       paths: List<String> = entries.keys.sorted()): Map<String, ByteArray> {
        val hashes = JSONObject()
        val payload = paths.joinToString("") { path ->
            val hash = entries.getValue(path).packSha256()
            hashes.put(path, hash)
            "$path\t$hash\n"
        }
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(pair.private)
            update(payload.toByteArray(Charsets.UTF_8))
            sign()
        }
        val envelope = JSONObject().put("files", hashes).put("signature", Base64.getEncoder().encodeToString(der))
        return entries + ("signature.json" to envelope.toString().toByteArray(Charsets.UTF_8))
    }
}
