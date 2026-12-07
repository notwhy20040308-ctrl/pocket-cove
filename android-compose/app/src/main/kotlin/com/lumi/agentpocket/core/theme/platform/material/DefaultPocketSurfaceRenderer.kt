package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal object DefaultPocketSurfaceRenderer : PocketSurfaceRenderer {
    @Composable
    override fun Surface(
        pack: PocketPack,
        projection: PackSlotProjection,
        dark: Boolean,
        modifier: Modifier,
        dispatch: (PackIntent) -> Boolean,
        content: @Composable () -> Unit
    ) {
        val target = PocketMaterialTarget(pack, projection, dark, dispatch)
        val recipe = remember(pack, projection.slot, dark) { pack.materialRecipe(projection.slot, dark) }
        if (recipe == null) {
            if (modifier == Modifier) content() else Box(modifier, propagateMinConstraints = true) { content() }
            return
        }
        val canvas = remember(projection.slot) { PocketCanvasMount() }
        val useCanvas = projection.slot.usesNativeCanvas()
        val reduceMotion = LocalReduceMotion.current || recipe?.snapMotion == true
        CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
            val paint = recipe?.let {
                pocketMaterialPaint(target, it, RoundedCornerShape((it.radiusDp ?: 0f).dp), nativeFrost = false)
            }
            val canvasPaint = if (useCanvas && paint != null) PocketCanvasBinding(canvas, paint.modifier) else null
            val body = if (useCanvas && canvas.count > 0) Modifier else paint?.modifier ?: Modifier
            CompositionLocalProvider(
                LocalPocketMaterialTarget provides target,
                LocalPocketCanvasPaint provides (canvasPaint ?: LocalPocketCanvasPaint.current)
            ) {
                Box(modifier.then(body), propagateMinConstraints = true) {
                    ProvidePocketMaterialColors(paint, content)
                }
            }
        }
    }
}

private data class PocketMaterialTarget(
    val pack: PocketPack,
    val projection: PackSlotProjection,
    val dark: Boolean,
    val dispatch: (PackIntent) -> Boolean
)

private val LocalPocketMaterialTarget = staticCompositionLocalOf<PocketMaterialTarget?> { null }

private class PocketCanvasMount {
    var count by mutableIntStateOf(0)
}

private data class PocketCanvasBinding(val mount: PocketCanvasMount, val paint: Modifier)

private val LocalPocketCanvasPaint = staticCompositionLocalOf<PocketCanvasBinding?> { null }

/** Retains the native backdrop's capture modifier and keeps the foreground as its sibling. */
@Composable
internal fun PocketPackNativeCanvas(modifier: Modifier): Boolean {
    val canvas = LocalPocketCanvasPaint.current ?: return false
    DisposableEffect(canvas.mount) {
        canvas.mount.count += 1
        onDispose { canvas.mount.count -= 1 }
    }
    Box(modifier.fillMaxSize().then(canvas.paint))
    return true
}

private fun PocketSlot.usesNativeCanvas() = this == PocketSlot.Home || this == PocketSlot.Chat

internal data class PocketMaterialPaint(
    val recipe: PocketMaterialRecipe,
    val shape: Shape,
    val modifier: Modifier,
    val ink: Color,
    val muted: Color,
    val surface: Color,
    val panel: Color,
    val accent: Color,
    val divider: Color?,
    val scrim: Color?
)

@Composable
internal fun rememberPocketDrawerMaterial(
    dark: Boolean,
    defaultRadius: Dp,
    shape: (Dp) -> Shape,
    nativeGlass: Boolean
): PocketMaterialPaint? {
    val pack = LocalPocketPack.current ?: return null
    val current = LocalPocketMaterialTarget.current
    val surfaceNames = pack.tokens.optJSONObject("surfaces")
    val materialNames = pack.tokens.optJSONObject("materials")
    val boundRecipe = current?.let { surfaceNames?.opt(it.projection.slot.wire) as? String }
        ?.let { materialNames?.optJSONObject(it) }
    val target = if (current?.pack === pack && boundRecipe != null &&
        current.projection.slot in setOf(PocketSlot.Process, PocketSlot.Settings)
    ) current.copy(dark = dark) else PocketMaterialTarget(pack, PackSlotProjection(PocketSlot.Sheet), dark) { false }

    val resolved = remember(pack, target.projection.slot, dark) { pack.materialRecipe(target.projection.slot, dark) }
        ?: return null
    val recipe = if (!nativeGlass && resolved.base == PocketMaterialBase.Glass) {
        resolved.copy(base = PocketMaterialBase.Paper)
    } else resolved
    val shell = shape(recipe.radiusDp?.dp ?: defaultRadius)
    return pocketMaterialPaint(target, recipe, shell, nativeFrost = recipe.base == PocketMaterialBase.Glass)
}

@Composable
private fun pocketMaterialPaint(
    target: PocketMaterialTarget,
    recipe: PocketMaterialRecipe,
    shape: Shape,
    nativeFrost: Boolean
): PocketMaterialPaint {
    val (pack, projection, dark, dispatch) = target
    val paletteName = LocalThemePalette.current
    val colors = pack.palette(dark)
    val paperSkin = pack.identity.baseSkin == "paper_journal"
    val page = projection.slot.usesNativeCanvas()
    fun role(name: String) = resolveMaterialColor(name, colors)
    val nativeInk = if (paperSkin) JournalPaper.ink(dark) else DreamColors.inkPrimary(dark, paletteName)
    val nativeMuted = if (paperSkin) JournalPaper.inkMuted(dark) else DreamColors.inkSecondary(dark, paletteName)
    val accent = role("accent") ?: if (paperSkin) JournalPaper.stamp(paletteName, dark)
        else DreamColors.themeAccent(paletteName, dark)
    val pageColor = role("surface") ?: if (recipe.base == PocketMaterialBase.Paper) JournalPaper.page(dark)
        else MaterialTheme.colorScheme.background
    val panelColor = role("panelSurface") ?: if (recipe.base == PocketMaterialBase.Paper) JournalPaper.card(dark)
        else MaterialTheme.colorScheme.surface
    val surface = if (page) pageColor else panelColor
    val tintedBase = when {
        nativeFrost -> surface.copy(alpha = surface.alpha * 0.32f)
        page && recipe.base == PocketMaterialBase.Glass -> surface.copy(alpha = surface.alpha * 0.75f)
        recipe.base == PocketMaterialBase.Glass -> surface.copy(alpha = surface.alpha * 0.82f)
        else -> surface.copy(alpha = 1f)
    }
    val textures = rememberPocketTextures(pack, recipe.layers)
    val visible = remember(recipe.layers, textures) {
        recipe.layers.filter { it !is PocketMaterialLayer.Texture || it.asset in textures }
    }
    val preferredInk = role("ink") ?: nativeInk
    val preferredMuted = role("muted") ?: nativeMuted
    val reading = remember(recipe, tintedBase, nativeInk, preferredInk, preferredMuted, dark, visible, nativeFrost) {
        resolveMaterialReading(recipe, tintedBase, nativeInk, preferredInk, preferredMuted, dark, visible, nativeFrost)
    }

    if (recipe.base == PocketMaterialBase.Paper || visible.any { it is PocketMaterialLayer.Grain }) {
        LaunchedEffect(dark) { PaperTextureCache.prepare(dark) }
    }
    val clipped = Modifier.clip(shape)
    val base = when {
        nativeFrost -> clipped.background(tintedBase)
        recipe.base == PocketMaterialBase.Paper && page ->
            clipped.background(tintedBase).journalPaperGrain(dark)
        recipe.base == PocketMaterialBase.Paper ->
            clipped.journalCard(dark, stackedShadow = false, customShape = shape, faceColor = tintedBase)
        recipe.base == PocketMaterialBase.Glass && page ->
            clipped.dreamyStaticBackdropMaterial(dark, paletteName).background(tintedBase)
        recipe.base == PocketMaterialBase.Glass ->
            clipped.liquidGlassTier(GlassMaterialTier.CONTENT_CARD, shape, dark, tint = accent, surfaceCore = tintedBase)
        else -> clipped.background(tintedBase)
    }
    val layers = base.pocketMaterialLayers(visible, shape, dark, textures)
    val effect = if (recipe.wasm) layers.pocketModuleEffect(pack, projection, dark, dispatch) else layers
    val decoration = if (reading.veil.alpha > 0f) effect.background(reading.veil) else effect
    return PocketMaterialPaint(
        recipe, shape, decoration, reading.ink, reading.muted, pageColor, panelColor, accent, role("divider"), role("scrim")
    )
}

@Composable
internal fun ProvidePocketMaterialColors(paint: PocketMaterialPaint?, content: @Composable () -> Unit) {
    val inherited = MaterialTheme.colorScheme
    val ink = paint?.ink ?: LocalContentColor.current
    val textStyle = LocalTextStyle.current
    val scheme = if (paint == null) inherited else remember(inherited, paint.ink, paint.muted, paint.surface, paint.panel, paint.accent, paint.divider) {
        val panel = paint.panel.copy(alpha = 1f)
        val page = paint.surface.copy(alpha = 1f)
        val accent = paint.accent.copy(alpha = 1f)
        fun readable(foreground: Color, fill: Color) = Color(ContrastGuard.ensureReadableInk(
            foreground.toArgb(), fill.toArgb(),
            fallbackLightArgb = Color.White.toArgb(), fallbackDarkArgb = Color.Black.toArgb()
        ))
        inherited.copy(
            primary = accent,
            onPrimary = readable(ink, accent),
            background = page,
            onBackground = readable(ink, page),
            surface = panel,
            onSurface = readable(ink, panel),
            surfaceVariant = panel,
            onSurfaceVariant = readable(paint.muted, panel),
            outline = paint.divider ?: inherited.outline
        )
    }
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides ink,
            LocalTextStyle provides textStyle,
            LocalReduceMotion provides (LocalReduceMotion.current || paint?.recipe?.snapMotion == true),
            content = content
        )
    }
}
