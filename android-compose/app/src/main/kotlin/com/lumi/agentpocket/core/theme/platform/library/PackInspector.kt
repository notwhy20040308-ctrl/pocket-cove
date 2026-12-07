package com.lumi.agentpocket

import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

internal data class PackImage(val width: Int, val height: Int, val mimeType: String?)

private const val MANIFEST = "manifest.json"
private const val TOKENS = "tokens.json"
private const val LAYOUTS = "layouts.json"
private const val SIGNATURE = "signature.json"

internal class PackInspector(
    private val roots: () -> String,
    private val imageBounds: (ByteArray) -> PackImage,
    private val hostVersion: () -> Long = { Long.MAX_VALUE }
) {
    fun inspect(bytes: ByteArray, isBuiltin: (ByteArray) -> Boolean = { false }): PocketPack {
        requirePack(bytes.size <= MAX_PACK_BYTES, PackProblem.ArchiveSize)
        val archive = bytes.copyOf()
        val builtin = isBuiltin(archive)
        val files = PackArchive(archive).read()
        fun json(path: String) = parsePackJson(
            files[path] ?: failPack(PackProblem.FileMissing, path), path
        )

        val signed = files.containsKey(SIGNATURE)
        if (signed) verifyPackSignature(files, json(SIGNATURE), roots)
        val manifest = json(MANIFEST)
        val claim = if (manifest.has("origin")) manifest.packString("origin", MANIFEST).trim().lowercase() else ""
        requirePack((claim != "signed" && !manifest.has("signature")) || signed, PackProblem.FileMissing, SIGNATURE)
        requirePack(claim != "builtin" || builtin, PackProblem.BuiltinOrigin)

        val identity = identity(manifest, builtin)
        val assets = files.filterKeys(::isPackAssetPath)
        val legacySvg = assets.keys.filter { it.packExtension() == "svg" }
        if (legacySvg.isNotEmpty() && manifest.has("host") && !streamOnlyHost(manifest)) {
            failPack(PackProblem.UnsupportedPath, legacySvg.first())
        }
        val tokens = json(TOKENS)
        val layouts = json(LAYOUTS)
        val module = negotiate(manifest, assets)
        val images = assets.filterKeys { it.packExtension() in packRasterExtensions }
        validateImages(images)
        validateTokens(tokens, images.keys)
        validateLayouts(layouts, images.keys + legacySvg)
        val origin = when {
            builtin -> PackOrigin.Builtin
            signed -> PackOrigin.Signed
            else -> PackOrigin.Personal
        }
        // Only expose raster assets. Legacy SVG and raw Wasm bytes stay in the export archive.
        return PocketPack(identity, archive.packSha256(), origin, manifest, tokens, layouts, images, module, archive)
    }

    private fun identity(manifest: JSONObject, builtin: Boolean): PackIdentity {
        requirePack(manifest.packNumber("schemaVersion", MANIFEST) == 2.0, PackProblem.FieldValue, "$MANIFEST.schemaVersion")
        val id = manifest.packString("id", MANIFEST)
        val name = manifest.packString("name", MANIFEST)
        val version = manifest.packString("version", MANIFEST)
        val base = manifest.packString("baseSkin", MANIFEST)
        requirePack(packId.matches(id), PackProblem.FieldValue, "$MANIFEST.id")
        requirePack(name.isValidPackLabel(), PackProblem.FieldValue, "$MANIFEST.name")
        requirePack(version.length <= 48 && semver.matches(version), PackProblem.FieldValue, "$MANIFEST.version")
        requirePack(PocketSkinRegistry.isRegistered(base), PackProblem.FieldValue, "$MANIFEST.baseSkin")
        if (manifest.has("author")) {
            val author = manifest.packString("author", MANIFEST)
            requirePack(author.isValidPackLabel(), PackProblem.FieldValue, "$MANIFEST.author")
        }
        if (manifest.has("minHostVersionCode")) {
            val minimum = manifest.packNumber("minHostVersionCode", MANIFEST)
            requirePack(minimum in 188.0..Int.MAX_VALUE.toDouble() && minimum == minimum.toInt().toDouble(),
                PackProblem.FieldValue, "$MANIFEST.minHostVersionCode")
            requirePack(builtin || minimum.toLong() <= hostVersion(), PackProblem.AppUpdateNeeded, minimum.toInt().toString())
        }
        return PackIdentity(id, name, version, base)
    }

    // A stream-only edit may retain opaque art from an old pack. It grants no executable or image capability.
    private fun streamOnlyHost(manifest: JSONObject): Boolean {
        val host = manifest.optJSONObject("host") ?: return false
        if (host.keys().asSequence().any { it !in setOf("abi", "required", "optional") }) return false
        val caps = capabilities(host, "required", "manifest.json.host") + capabilities(host, "optional", "manifest.json.host")
        return caps == setOf(StreamPolicy.CAPABILITY)
    }

    private fun negotiate(manifest: JSONObject, assets: Map<String, ByteArray>): ScalarWasm? {
        val host = if (manifest.has("host")) manifest.packObject("host", MANIFEST) else JSONObject()
        val scope = "$MANIFEST.host"
        if (host.has("abi")) {
            requirePack(host.packNumber("abi", scope) == PocketPackCapabilities.HOST_ABI.toDouble(),
                PackProblem.UnsupportedAbi, host.get("abi").toString())
        }
        val required = capabilities(host, "required", scope)
        val optional = capabilities(host, "optional", scope)
        for (cap in required) requirePack(cap in PocketPackCapabilities.offered, PackProblem.UnsupportedCapability, cap)
        val path = if (host.has("module")) host.packString("module", scope) else null
        if (path != null) requirePack(isPackAssetPath(path) && path.endsWith(".wasm"), PackProblem.ModulePath, path)
        assets.keys.firstOrNull { it.packExtension() == "wasm" && it != path }?.let {
            failPack(PackProblem.UnlistedModule, it)
        }

        val requiredExports = required.mapNotNull(moduleExports::get)
        val optionalExports = optional.mapNotNull(moduleExports::get)
        val code = path?.let(assets::get)
        var problem: IllegalArgumentException? = null
        val module = if (code == null) null else try {
            ScalarWasm.load(code)
        } catch (e: IllegalArgumentException) {
            problem = e
            null
        }
        for (export in requiredExports) {
            if (module == null || !hasExport(module, export)) {
                val capability = moduleExports.entries.first { it.value == export }.key
                failPack(PackProblem.ModuleCapability, capability, cause = problem)
            }
        }
        if (module == null) return null
        // A module-only manifest can still offer its documented exports on ABI 1.
        val expected = (requiredExports + optionalExports).ifEmpty { moduleExports.values } + "layout"
        return module.takeIf { expected.any { name -> hasExport(it, name) } }
    }

    private fun capabilities(host: JSONObject, key: String, scope: String): Set<String> {
        if (!host.has(key)) return emptySet()
        val field = "$scope.$key"
        val list = host.optJSONArray(key) ?: failPack(PackProblem.ExpectedArray, field)
        requirePack(list.length() <= 32, PackProblem.FieldLimit, field, "32")
        val result = linkedSetOf<String>()
        for (index in 0 until list.length()) {
            val item = "$field[$index]"
            val cap = list.opt(index) as? String ?: failPack(PackProblem.ExpectedString, item)
            requirePack(cap.length in 1..96 && cap == cap.trim() && cap.none(Char::isISOControl),
                PackProblem.FieldValue, item)
            result += cap
        }
        return result
    }

    private fun hasExport(module: ScalarWasm, name: String): Boolean = try {
        module.function(name)
        true
    } catch (_: IllegalArgumentException) {
        false
    }

    private fun validateImages(assets: Map<String, ByteArray>) {
        var pixels = 0L
        for ((path, bytes) in assets) {
            val image = imageBounds(bytes)
            val mime = when (path.packExtension()) {
                "png" -> "image/png"
                "webp" -> "image/webp"
                else -> "image/jpeg"
            }
            requirePack(image.mimeType == mime && image.width in 1..4096 && image.height in 1..4096,
                PackProblem.ImageInvalid, path)
            pixels += image.width.toLong() * image.height
            requirePack(pixels <= 8_388_608, PackProblem.ImageBudget, path)
        }
    }

    private fun validateTokens(tokens: JSONObject, assets: Set<String>) {
        requirePack(tokens.packString("material", TOKENS) in setOf("glass", "paper", "matte", "ink_card"),
            PackProblem.FieldValue, "$TOKENS.material")
        requirePack(tokens.packString("motion", TOKENS) in setOf("glass_spring", "paper_ink", "crisp_snap"),
            PackProblem.FieldValue, "$TOKENS.motion")
        requirePack(tokens.packNumber("radiusDp", TOKENS) in 0.0..32.0, PackProblem.FieldValue, "$TOKENS.radiusDp")
        requirePack(!tokens.has("nativeDefaults") || tokens.opt("nativeDefaults") is Boolean,
            PackProblem.FieldValue, "$TOKENS.nativeDefaults")
        val palettes = listOf("light", "dark").map { mode ->
            val palette = tokens.packObject(mode, TOKENS)
            val scope = "$TOKENS.$mode"
            for (role in paletteRoles) {
                requirePack(hexColor.matches(palette.packString(role, scope)), PackProblem.FieldValue, "$scope.$role")
            }
            palette
        }
        val roles = palettes.first().keys().asSequence().filter { key ->
            palettes.all { (it.opt(key) as? String)?.let(hexColor::matches) == true }
        }.toSet()

        val materials = "$TOKENS.materials"
        val recipes = if (tokens.has("materials")) tokens.packObject("materials", TOKENS) else JSONObject()
        requirePack(recipes.length() <= 32, PackProblem.FieldLimit, materials, "32")
        for (recipeId in recipes.keys()) {
            val scope = "$materials.$recipeId"
            requirePack(recipeName.matches(recipeId), PackProblem.FieldValue, scope)
            val recipe = recipes.packObject(recipeId, materials)
            requirePack(recipe.packString("base", scope) in setOf("flat", "glass", "paper"),
                PackProblem.FieldValue, "$scope.base")
            val layersPath = "$scope.layers"
            val layers = recipe.optJSONArray("layers") ?: failPack(PackProblem.ExpectedArray, layersPath)
            requirePack(layers.length() <= 12, PackProblem.FieldLimit, layersPath, "12")
            val textures = mutableSetOf<String>()
            for (index in 0 until layers.length()) {
                val layerPath = "$layersPath[$index]"
                val layer = layers.optJSONObject(index) ?: failPack(PackProblem.ExpectedObject, layerPath)
                validateLayer(layer, layerPath, assets, roles)?.let(textures::add)
            }
            requirePack(textures.size <= 4, PackProblem.TextureLimit, layersPath)
        }
        if (tokens.has("surfaces")) {
            val surfaces = tokens.packObject("surfaces", TOKENS)
            val scope = "$TOKENS.surfaces"
            for (slot in surfaces.keys()) {
                val recipeId = surfaces.packString(slot, scope)
                requirePack(recipes.has(recipeId), PackProblem.RecipeMissing, "$scope.$slot", recipeId)
            }
        }
    }

    private fun validateLayer(layer: JSONObject, scope: String, assets: Set<String>, roles: Set<String>): String? {
        val type = layer.packString("type", scope)
        if (layer.has("opacity")) {
            requirePack(layer.packNumber("opacity", scope) in 0.0..1.0, PackProblem.FieldValue, "$scope.opacity")
        }
        fun color(field: String) {
            val value = layer.packString(field, scope)
            requirePack(value in roles || hexColor.matches(value), PackProblem.FieldValue, "$scope.$field")
        }
        when (type) {
            "fill", "rim" -> color("color")
            "gradient" -> {
                color("from")
                color("to")
            }
            "grain" -> if (!layer.isNull("color")) color("color")
            "texture" -> return layer.packString("asset", scope).also { requireAsset(it, assets, "$scope.asset") }
            else -> failPack(PackProblem.FieldValue, "$scope.type")
        }
        return null
    }

    private fun validateLayouts(layouts: JSONObject, assets: Set<String>) {
        for (slot in PocketSlot.entries) if (layouts.has(slot.wire)) layouts.packObject(slot.wire, LAYOUTS)
        val home = layouts.optJSONObject("home")
        if (home != null && !home.isNull("heroAsset")) {
            val scope = "$LAYOUTS.home"
            val hero = home.packString("heroAsset", scope).trim()
            if (hero.isNotEmpty()) requireAsset(hero, assets, "$scope.heroAsset")
        }
        inheritDefault(home, "presentation", "cards", "index")
        inheritDefault(home, "density", "comfortable", "compact")
        inheritDefault(layouts.optJSONObject("chat"), "bubbleStyle", "glass_island", "paper_note", "minimal_flat")
        inheritDefault(layouts.optJSONObject("process"), "presentation", "sheet", "page")
    }

    private fun inheritDefault(layout: JSONObject?, key: String, vararg supported: String) {
        if (layout != null && layout.opt(key) !in supported) layout.remove(key)
    }

    private fun requireAsset(path: String, assets: Set<String>, field: String) {
        requirePack(path in assets, PackProblem.AssetMissing, field, path)
    }

    private companion object {
        val semver = Regex("[0-9]+\\.[0-9]+\\.[0-9]+")
        val recipeName = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,63}")
        val hexColor = Regex("#[0-9A-Fa-f]{6}([0-9A-Fa-f]{2})?")
        val paletteRoles = setOf("surface", "panelSurface", "ink", "muted", "accent", "divider", "scrim")
        val moduleExports = mapOf("surface.wasm.i32.v1" to "surface", "input.drag.v1" to "gesture")
    }
}

internal val packId = Regex("[a-z0-9][a-z0-9-]{2,47}")
internal val packDigest = Regex("[a-f0-9]{64}")
internal fun ByteArray.packSha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

private val p256Order = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)

private fun verifyPackSignature(files: Map<String, ByteArray>, envelope: JSONObject, roots: () -> String) {
    val hashes = envelope.packObject("files", SIGNATURE)
    val paths = files.keys.filter { it != SIGNATURE }.sortedWith(::compareCodePoints)
    requirePack(hashes.length() == paths.size, PackProblem.SignatureCoverage)
    val message = buildString {
        for (path in paths) {
            val actual = files.getValue(path).packSha256()
            requirePack(hashes.opt(path) == actual, PackProblem.SignatureDigest, path)
            append(path).append('\t').append(actual).append('\n')
        }
    }.toByteArray(Charsets.UTF_8)
    val encoded = envelope.packString("signature", SIGNATURE)
    requirePack(encoded.length in 12..100, PackProblem.SignatureEncoding)
    val signature = try {
        Base64.getDecoder().decode(encoded)
    } catch (e: IllegalArgumentException) {
        failPack(PackProblem.SignatureEncoding, cause = e)
    }
    requirePack(Base64.getEncoder().encodeToString(signature) == encoded, PackProblem.SignatureEncoding)
    requirePack(isP256Der(signature), PackProblem.SignatureDer)
    val trustedRoots = try {
        roots()
    } catch (e: IOException) {
        failPack(PackProblem.SignatureTrust, cause = e)
    }
    val valid = trustedRoots.lineSequence().map(String::trim).filter(String::isNotEmpty).any { root ->
        try {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getUrlDecoder().decode(root)))
            key is ECPublicKey && key.params.order == p256Order &&
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(key)
                    update(message)
                    verify(signature)
                }
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }
    }
    requirePack(valid, PackProblem.SignatureTrust)
}

private fun isP256Der(signature: ByteArray): Boolean {
    if (signature.size !in 8..72 || signature[0].toInt() != 0x30 ||
        signature[1].toInt() != signature.size - 2) return false
    var cursor = 2
    repeat(2) {
        if (cursor > signature.size - 3 || signature[cursor].toInt() != 2) return false
        val length = signature[cursor + 1].toInt()
        cursor += 2
        if (length !in 1..33 || length > signature.size - cursor || signature[cursor] < 0) return false
        if (length > 1 && signature[cursor].toInt() == 0 && signature[cursor + 1] >= 0) return false
        cursor += length
    }
    return cursor == signature.size
}

// Unicode scalar ordering agrees with lexicographic UTF-8 bytes and the portable packer.
private fun compareCodePoints(first: String, second: String): Int {
    var index = 0
    while (index < first.length && index < second.length) {
        val left = first.codePointAt(index)
        val right = second.codePointAt(index)
        if (left != right) return left.compareTo(right)
        index += Character.charCount(left)
    }
    return first.length.compareTo(second.length)
}
