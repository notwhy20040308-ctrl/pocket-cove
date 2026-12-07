package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import org.json.JSONObject

internal enum class PocketMaterialBase { Flat, Glass, Paper }

internal sealed interface PocketMaterialLayer {
    data class Fill(val color: Color) : PocketMaterialLayer
    data class Gradient(val from: Color, val to: Color) : PocketMaterialLayer
    data class Grain(val color: Color?, val opacity: Float) : PocketMaterialLayer
    data class Rim(val color: Color) : PocketMaterialLayer
    data class Texture(val asset: String, val opacity: Float) : PocketMaterialLayer
}

internal data class PocketMaterialRecipe(
    val base: PocketMaterialBase,
    val radiusDp: Float?,
    val snapMotion: Boolean,
    val layers: List<PocketMaterialLayer>,
    val wasm: Boolean
)

private const val MAX_MATERIAL_LAYERS = 12
private const val MAX_MATERIAL_TEXTURES = 4

internal fun PocketPack.materialRecipe(slot: PocketSlot, dark: Boolean): PocketMaterialRecipe? {
    val recipeId = tokens.optJSONObject("surfaces")?.opt(slot.wire) as? String
    val named = recipeId?.let { tokens.optJSONObject("materials")?.optJSONObject(it) }
    if (named == null && (tokens.optBoolean("nativeDefaults") || origin == PackOrigin.Builtin)) return null

    val paper = identity.baseSkin == "paper_journal"
    val base = when (named?.opt("base") ?: tokens.opt("material")) {
        "glass" -> if (paper) PocketMaterialBase.Paper else PocketMaterialBase.Glass
        "paper" -> PocketMaterialBase.Paper
        "flat", "matte", "ink_card" -> PocketMaterialBase.Flat
        else -> if (paper) PocketMaterialBase.Paper else PocketMaterialBase.Glass
    }
    val rawLayers = named?.optJSONArray("layers")
    val palette = palette(dark)
    val textures = mutableSetOf<String>()
    val layers = buildList {
        for (index in 0 until minOf(rawLayers?.length() ?: 0, MAX_MATERIAL_LAYERS)) {
            val layer = rawLayers?.optJSONObject(index)?.materialLayer(palette, assets.keys) ?: continue
            if (layer is PocketMaterialLayer.Texture &&
                layer.asset !in textures && textures.size == MAX_MATERIAL_TEXTURES
            ) continue
            if (layer is PocketMaterialLayer.Texture) textures.add(layer.asset)
            add(layer)
        }
    }
    return PocketMaterialRecipe(
        base = base,
        radiusDp = tokens.finiteNumber("radiusDp")?.coerceIn(0f, 32f),
        snapMotion = tokens.opt("motion") == "crisp_snap",
        layers = layers,
        wasm = module != null && named?.opt("wasm") == true
    )
}

private fun JSONObject.materialLayer(palette: JSONObject?, assets: Set<String>): PocketMaterialLayer? {
    val opacity = finiteNumber("opacity")?.coerceIn(0f, 1f) ?: 1f
    if (opacity == 0f) return null
    fun color(key: String) = resolveMaterialColor(opt(key), palette)?.let { it.copy(alpha = it.alpha * opacity) }
    return when (opt("type")) {
        "fill" -> color("color")?.let { PocketMaterialLayer.Fill(it) }
        "gradient" -> PocketMaterialLayer.Gradient(color("from") ?: return null, color("to") ?: return null)
        "grain" -> {
            val tint = opt("color")?.takeUnless { it == JSONObject.NULL }
            val grainColor = if (tint == null) null else resolveMaterialColor(tint, palette) ?: return null
            PocketMaterialLayer.Grain(grainColor, opacity)
        }
        "rim" -> color("color")?.let { PocketMaterialLayer.Rim(it) }
        "texture" -> (opt("asset") as? String)
            ?.takeIf { it.startsWith("assets/") && it in assets }
            ?.let { PocketMaterialLayer.Texture(it, opacity) }
        else -> null
    }
}

private fun JSONObject.finiteNumber(key: String): Float? =
    (opt(key) as? Number)?.toFloat()?.takeIf(Float::isFinite)

internal fun resolveMaterialColor(value: Any?, palette: JSONObject?): Color? {
    val name = value as? String ?: return null
    val hex = if (name.startsWith('#')) name else palette?.opt(name) as? String ?: return null
    if (!hex.startsWith('#') || (hex.length != 7 && hex.length != 9)) return null
    val digits = hex.substring(1)
    if (digits.any { it !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' }) return null
    val rgb = digits.substring(0, 6).toInt(16)
    val alpha = if (digits.length == 8) digits.substring(6).toInt(16) else 255
    return Color((alpha shl 24) or rgb)
}

internal data class PocketMaterialReading(val ink: Color, val muted: Color, val veil: Color)

/** The foreground is shared by the package plane and the native components above it. */
internal fun resolveMaterialReading(
    recipe: PocketMaterialRecipe,
    background: Color,
    nativeInk: Color,
    preferredInk: Color,
    preferredMuted: Color,
    dark: Boolean,
    visibleLayers: List<PocketMaterialLayer> = recipe.layers,
    nativeFrost: Boolean = false
): PocketMaterialReading {
    val opaque = background.copy(alpha = 1f)
    val black = Color.Black
    val white = Color.White
    val target = if (dark) black else white
    var bounds = when {
        nativeFrost -> ColorBounds(background.compositeOver(black), background.compositeOver(white))
        recipe.base == PocketMaterialBase.Glass -> ColorBounds(
            background.compositeOver(black), background.compositeOver(white)
        )
        else -> ColorBounds(opaque, opaque)
    }
    // Leave room for the original glaze and the subtle, static fiber/highlight in the native face.
    bounds = bounds.withOpticalVariation(if (recipe.base == PocketMaterialBase.Glass) 0.12f else 0.025f)
    for (layer in visibleLayers) {
        bounds = when (layer) {
            is PocketMaterialLayer.Fill -> bounds.over(layer.color)
            is PocketMaterialLayer.Gradient -> {
                val from = bounds.over(layer.from)
                val to = bounds.over(layer.to)
                ColorBounds(componentMin(from.low, to.low), componentMax(from.high, to.high))
            }
            is PocketMaterialLayer.Texture -> bounds.withOpticalVariation(layer.opacity)
            is PocketMaterialLayer.Grain -> bounds.withOpticalVariation(0.02f * layer.opacity)
            is PocketMaterialLayer.Rim -> bounds
        }
    }
    // The runtime caps every module cell at 22/255 alpha or lower.
    if (recipe.wasm) bounds = bounds.withOpticalVariation(22f / 255f)

    val ink = preferredInk.copy(alpha = 1f).takeIf { contrast(it, target) >= 7.0 }
        ?: ContrastGuard.ensureReadableInk(
            nativeInk.toArgb(), target.toArgb(), 7.0, white.toArgb(), black.toArgb()
        ).let { Color(it) }
    val muted = preferredMuted.copy(alpha = 1f).takeIf { contrast(it, target) >= 4.5 } ?: ink
    val veil = if (contrast(ink, opaque) >= 7.0 && contrast(nativeInk, opaque) >= 4.5 &&
        contrast(muted, opaque) >= 4.5
    ) opaque else target

    fun readable(alpha: Float): Boolean {
        val backdrop = if (dark) bounds.high else bounds.low
        val underInk = veil.copy(alpha = alpha).compositeOver(backdrop)
        return contrast(ink, underInk) >= 7.0 &&
            contrast(nativeInk, underInk) >= 4.5 &&
            contrast(muted, underInk) >= 4.5
    }

    var low = 0f
    var high = 1f
    if (readable(0f)) high = 0f else repeat(10) {
        val middle = (low + high) / 2f
        if (readable(middle)) high = middle else low = middle
    }
    return PocketMaterialReading(ink, muted, veil.copy(alpha = high))
}

private data class ColorBounds(val low: Color, val high: Color) {
    fun over(color: Color) = ColorBounds(color.compositeOver(low), color.compositeOver(high))

    fun withOpticalVariation(alpha: Float) = ColorBounds(
        Color.Black.copy(alpha = alpha).compositeOver(low),
        Color.White.copy(alpha = alpha).compositeOver(high)
    )
}

private fun componentMin(a: Color, b: Color) =
    Color(minOf(a.red, b.red), minOf(a.green, b.green), minOf(a.blue, b.blue))

private fun componentMax(a: Color, b: Color) =
    Color(maxOf(a.red, b.red), maxOf(a.green, b.green), maxOf(a.blue, b.blue))

private fun contrast(ink: Color, base: Color) =
    ContrastGuard.contrastRatio(ink.toArgb(), base.toArgb())
