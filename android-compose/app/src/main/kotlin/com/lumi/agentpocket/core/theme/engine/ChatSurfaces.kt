package com.lumi.agentpocket

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlinx.coroutines.launch

/**
 * Authoritative single-source material spec shared 100% identically by the chat top floating island
 * (`ArchipelagoChatTopBar` via `GlassChatSurfaces.bar`) and bottom wide composer card
 * (`ArchipelagoChatComposer`) across all 4 themes day & night (ISS-164 / P-U7).
 * Kept pure (zero [GlassProbe] hits) for deterministic optical & WCAG verification.
 */
internal data class ChatFloatingIslandMaterialSpec(
    val tier: GlassMaterialTier,
    val shapeCornerDp: Float,
    val blurRadiusDp: Float,
    val refractionHeightDp: Float,
    val refractionAmountDp: Float,
    val chromaticAberration: Boolean,
    val surfaceCore: Color,
    val topSheenAlpha: Float,
    val borderWidthDp: Float,
    val elevationDp: Float,
    val specularRimStrokeDp: Float,
    val accentTint: Color,
)

internal fun resolveChatFloatingIslandCore(
    night: Boolean,
    palette: String,
    tint: Color = Color.Unspecified,
): Color = GlassMaterialSource.resolve(night = night, palette = palette).floatingIslandCore

internal fun resolveChatFloatingIslandSpec(
    night: Boolean,
    palette: String,
    tint: Color = Color.Unspecified,
    uiConfig: UiRemoteConfig = UiRemoteConfig(),
): ChatFloatingIslandMaterialSpec {
    val base = resolveGlassMaterialSpec(
        tier = GlassMaterialTier.FLOATING_ISLAND,
        night = night,
        palette = palette,
        uiConfig = uiConfig,
    )
    val resolvedTint = if (tint != Color.Unspecified && tint.alpha > 0.01f) tint else base.accentTint
    return ChatFloatingIslandMaterialSpec(
        tier = GlassMaterialTier.FLOATING_ISLAND,
        shapeCornerDp = 24f,
        blurRadiusDp = base.blurRadiusDp,
        refractionHeightDp = base.refractionHeightDp,
        refractionAmountDp = base.refractionAmountDp,
        chromaticAberration = base.chromaticAberration,
        surfaceCore = resolveChatFloatingIslandCore(night = night, palette = palette, tint = resolvedTint),
        topSheenAlpha = base.topSheenAlpha,
        borderWidthDp = base.borderWidthDp,
        elevationDp = if (night) 10f else 12f,
        specularRimStrokeDp = 0.85f,
        accentTint = resolvedTint,
    )
}

@Composable
internal fun Modifier.chatFloatingIslandGlass(
    night: Boolean,
    palette: String = LocalThemePalette.current,
    tint: Color = Color.Unspecified,
    shape: Shape = resolveFastGlassShape(ContinuousRoundedRectangle(24.dp), 24.dp),
    focusedRim: Boolean = false,
): Modifier {
    if (!isGlassRenderingEnabled()) return this
    val uiConfig = LocalUiConfig.current
    val spec = remember(night, palette, tint, uiConfig) {
        resolveChatFloatingIslandSpec(night = night, palette = palette, tint = tint, uiConfig = uiConfig)
    }
    val rim = remember(shape, night, spec.accentTint, focusedRim) {
        Modifier.composerTopSpecularRim(
            shape = shape,
            night = night,
            accent = spec.accentTint,
            emphasized = focusedRim,
        )
    }
    return this
        .liquidGlassTier(
            tier = spec.tier,
            shape = shape,
            night = night,
            palette = palette,
            tint = spec.accentTint,
            active = false,
            surfaceCore = spec.surfaceCore,
            elevation = spec.elevationDp.dp,
        )
        .then(rim)
}

internal interface ChatSurfaces {
    val isPaperSurface: Boolean
        get() = false

    @Composable
    fun bar(night: Boolean, tint: Color, composer: Boolean): Modifier
    fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean): Modifier
}

internal object GlassChatSurfaces : ChatSurfaces {
    override val isPaperSurface: Boolean = false

    @Composable
    override fun bar(night: Boolean, tint: Color, composer: Boolean) =
        if (composer) Modifier
        else Modifier.chatFloatingIslandGlass(
            night = night,
            palette = LocalThemePalette.current,
            tint = tint,
            shape = resolveFastGlassShape(ContinuousRoundedRectangle(24.dp), 24.dp),
            focusedRim = false,
        )
    override fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean) =
        Modifier.chatBubbleGlass(shape, night, user, accent, highlighted)
}

internal object JournalChatSurfaces : ChatSurfaces {
    override val isPaperSurface: Boolean = true

    @Composable
    override fun bar(night: Boolean, tint: Color, composer: Boolean) = Modifier.journalSheet(night, note = composer)
    override fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean) =
        Modifier.journalEntry(night, user, highlighted)
}

internal val LocalChatSurfaces = staticCompositionLocalOf<ChatSurfaces> { GlassChatSurfaces }

internal fun Modifier.chatChromeInlay(paper: Boolean, fill: Color): Modifier =
    if (paper) background(fill) else glassInlay(fill, resolveFastGlassShape(ContinuousCapsule, 12.dp))

internal data class GlassChromeIndication(val ink: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): Modifier.Node = object : Modifier.Node(), DrawModifierNode {
        private var active by mutableStateOf(false)
        private val wash = Brush.radialGradient(
            0f to ink.copy(alpha = 0.19f), 0.45f to ink.copy(alpha = 0.15f),
            0.75f to ink.copy(alpha = 0.06f), 1f to ink.copy(alpha = 0f),
            center = Offset.Zero, radius = 1f
        )

        override fun onAttach() {
            val interactions = mutableSetOf<Interaction>()
            coroutineScope.launch {
                interactionSource.interactions.collect {
                    when (it) {
                        is PressInteraction.Press, is FocusInteraction.Focus, is HoverInteraction.Enter -> interactions.add(it)
                        is PressInteraction.Release -> interactions.remove(it.press)
                        is PressInteraction.Cancel -> interactions.remove(it.press)
                        is FocusInteraction.Unfocus -> interactions.remove(it.focus)
                        is HoverInteraction.Exit -> interactions.remove(it.enter)
                    }
                    active = interactions.isNotEmpty()
                }
            }
        }

        override fun onDetach() { active = false }

        override fun ContentDrawScope.draw() {
            if (active) withTransform({
                translate(center.x, center.y)
                scale(size.width / 2f, size.height / 2f, Offset.Zero)
            }) { drawCircle(wash, radius = 1f, center = Offset.Zero) }
            drawContent()
        }
    }
}
