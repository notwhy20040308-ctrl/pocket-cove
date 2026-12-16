package com.lumi.agentpocket.skin.glass

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.ui.contract.registry.UiPaletteOption
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live hot-updatable particle and atmospheric lighting configuration for Liquid Glass themes,
 * pushed over `/api/app/v3/catalog` & SSE `event: v3Catalog` with zero APK reinstall.
 */
@Immutable
public data class GlassLiveParticleConfig(
    val enabled: Boolean = true,
    val style: String = "snow",
    val dendriteCount: Int? = null,
    val hexPlateCount: Int? = null,
    val flurryCount: Int? = null,
    val diamondDustCount: Int? = null,
    val warmOrbCount: Int? = null,
    val fairyLightCount: Int? = null,
    val baseFallSpeedNorm: Float? = null,
    val baseWindXNorm: Float? = null,
    val swayAmplitudeNorm: Float? = null,
    val swayFreqRad: Float? = null,
    val gustAmplitudeNorm: Float? = null,
    val flakeAlphaScale: Float = 1.0f,
    val lightIntensityScale: Float = 1.0f,
    val bokehAlphaScale: Float = 1.0f,
    val fairyColors: List<Color> = emptyList(),
    val bokehColors: List<Color> = emptyList(),
    val dustColor: Color? = null,
    val crystalTint: Color? = null,
)

/**
 * Hot-updatable motion and resize-stability tokens (`MotionTokensV3`) delivered alongside
 * `glass-live-themes` over `/api/app/v3/catalog` so frost anchor corner, IME/focus frost fade,
 * transition timing, and resize backdrop throttling can be tuned in <1s without APK rebuilds.
 */
@Immutable
public data class GlassLiveMotionConfig(
    val frostAnchor: String = "top-right",
    val imeFrostFade: Float = 0.24f,
    val focusTransitionMs: Int = 260,
    val resizeDampMs: Int = 140,
    val pauseBackdropOnResize: Boolean = true,
) {
    public companion object {
        public val DEFAULT: GlassLiveMotionConfig = GlassLiveMotionConfig()
    }
}

/**
 * Per-mode (Day or Night) hot-updatable visual overrides for a Liquid Glass palette.
 * Every field is optional: `null` cleanly preserves the compiled built-in recipe.
 */
@Immutable
public data class GlassLiveModeOverride(
    val accent: Color? = null,
    val userBubbleAccent: Color? = null,
    val inkPrimary: Color? = null,
    val inkSecondary: Color? = null,
    val bodyTop: Color? = null,
    val bodyMid: Color? = null,
    val bodyBottom: Color? = null,
    val sheetTop: Color? = null,
    val sheetMid: Color? = null,
    val sheetBottom: Color? = null,
    val rimColor: Color? = null,
    val borderColor: Color? = null,
    val backdropBaseTop: Color? = null,
    val backdropBaseMid: Color? = null,
    val backdropBaseBottom: Color? = null,
    val backdropOrbPrimary: Color? = null,
    val backdropOrbSecondary: Color? = null,
    val backdropOrbWarm: Color? = null,
    val backdropOrbDeep: Color? = null,
    val backdropSheen: Color? = null,
    val surfaceAlphaTop: Float? = null,
    val surfaceAlphaMid: Float? = null,
    val surfaceAlphaBot: Float? = null,
    val chromeAlphaTop: Float? = null,
    val chromeAlphaMid: Float? = null,
    val chromeAlphaBot: Float? = null,
    val chromeBlurDp: Float? = null,
    val modalAlphaTop: Float? = null,
    val modalAlphaMid: Float? = null,
    val modalAlphaBot: Float? = null,
    val modalBlurDp: Float? = null,
    val sheetTopSheenAlpha: Float? = null,
    val sheetRimHighlightAlpha: Float? = null,
    val rimPeakAlpha: Float? = null,
    val sheenAlpha: Float? = null,
    val assistantBubbleAlphaTop: Float? = null,
    val assistantBubbleAlphaMid: Float? = null,
    val assistantBubbleAlphaBot: Float? = null,
    val frostIntensitySurface: Float? = null,
    val frostIntensityChrome: Float? = null,
    val frostIntensityModal: Float? = null,
    val frostIntensityUserBubble: Float? = null,
    val frostIntensityAssistantBubble: Float? = null,
    val snowLip: Boolean? = null,
    val backdropAgsl: String? = null,
    val surfaceOverlayAgsl: String? = null,
    val animated: Boolean? = null,
    val fps: Int? = null,
    val shaderParam0: List<Float>? = null,
    val shaderParam1: List<Float>? = null,
    val particles: GlassLiveParticleConfig? = null,
    val motion: GlassLiveMotionConfig? = null,
) {
    public val hasCustomBackdrop: Boolean
        get() = !backdropAgsl.isNullOrBlank() || (particles?.enabled == true)

    public val hasSurfaceOverlay: Boolean
        get() = !surfaceOverlayAgsl.isNullOrBlank() ||
            (frostIntensitySurface ?: 0f) > 0.05f ||
            (frostIntensityChrome ?: 0f) > 0.05f ||
            (frostIntensityModal ?: 0f) > 0.05f ||
            (frostIntensityAssistantBubble ?: 0f) > 0.05f ||
            snowLip == true
}

/**
 * Live hot-updatable definition for either overriding an existing Liquid Glass palette
 * (`mint` / `sky` / `cream` / `snowglobe`) or registering a brand-new dynamic palette
 * (e.g. `starlight`, `sakura`) into the Liquid Glass palette switcher with zero APK rebuild.
 */
@Immutable
public data class GlassLivePaletteOverride(
    val id: String,
    val addToPaletteBar: Boolean = false,
    val dayLabel: String? = null,
    val nightLabel: String? = null,
    val daySwatch: Color? = null,
    val nightSwatch: Color? = null,
    val day: GlassLiveModeOverride? = null,
    val night: GlassLiveModeOverride? = null,
) {
    public fun modeFor(nightMode: Boolean): GlassLiveModeOverride? = if (nightMode) night else day
    public fun labelFor(nightMode: Boolean): String? = if (nightMode) nightLabel else dayLabel
    public fun swatchFor(nightMode: Boolean): Color? =
        if (nightMode) nightSwatch ?: night?.accent else daySwatch ?: day?.accent
}

@Immutable
public data class GlassLiveThemeBundle(
    val revision: String = "builtin",
    val palettes: Map<String, GlassLivePaletteOverride> = emptyMap(),
)

/**
 * Thread-safe, Compose-observable runtime registry of live Liquid Glass overrides pushed
 * from gateway `/api/app/v3/catalog` (`slot = "glass-live-themes"`).
 */
public object GlassLiveOverrides {
    private val _bundleFlow = MutableStateFlow(GlassLiveThemeBundle())
    public val bundleFlow: StateFlow<GlassLiveThemeBundle> = _bundleFlow.asStateFlow()

    public var composeRevision: String by mutableStateOf("builtin")
        private set

    public val currentBundle: GlassLiveThemeBundle
        get() = _bundleFlow.value

    public fun update(bundle: GlassLiveThemeBundle): Boolean {
        val prev = _bundleFlow.value
        if (prev == bundle) return false
        _bundleFlow.value = bundle
        composeRevision = bundle.revision
        return true
    }

    public fun reset() {
        update(GlassLiveThemeBundle())
    }

    public fun paletteFor(palette: String): GlassLivePaletteOverride? {
        if (palette.isBlank()) return null
        return _bundleFlow.value.palettes[palette.trim().lowercase()]
    }

    public fun modeFor(palette: String, night: Boolean): GlassLiveModeOverride? =
        paletteFor(palette)?.modeFor(night)

    public fun labelFor(palette: String, night: Boolean): String? =
        paletteFor(palette)?.labelFor(night)?.takeIf { it.isNotBlank() }

    public fun extraPalettesFor(night: Boolean, builtInIds: Set<String>): List<UiPaletteOption> {
        val bundle = _bundleFlow.value
        if (bundle.palettes.isEmpty()) return emptyList()
        val out = ArrayList<UiPaletteOption>()
        for ((id, entry) in bundle.palettes) {
            if (!entry.addToPaletteBar || id in builtInIds) continue
            val label = entry.labelFor(night)?.takeIf { it.isNotBlank() } ?: id
            val swatch = entry.swatchFor(night) ?: if (night) Color(0xFF56B4FF) else Color(0xFF2B88D8)
            out.add(UiPaletteOption(id = id, label = label, swatchColor = swatch))
        }
        return out
    }

    public fun applyRecipe(base: GlassMaterialRecipe): GlassMaterialRecipe {
        val ov = modeFor(base.palette, base.night) ?: return base
        val bodyTop = ov.bodyTop ?: base.bodyTop
        val bodyMid = ov.bodyMid ?: base.bodyMid
        val bodyBottom = ov.bodyBottom ?: base.bodyBottom
        val rim = ov.rimColor ?: base.rimColor
        val bgTop = ov.backdropBaseTop ?: base.backdropBaseTop
        val bgMid = ov.backdropBaseMid ?: base.backdropBaseMid
        val bgBot = ov.backdropBaseBottom ?: base.backdropBaseBottom
        val accent = ov.accent ?: base.accent
        val userAccent = ov.userBubbleAccent ?: ov.accent ?: base.userBubbleAccent
        val borderColor = ov.borderColor ?: if (ov.rimColor != null) {
            rim.copy(alpha = if (base.night) 0.24f else 0.90f)
        } else {
            base.borderColor
        }
        val bodyChanged = ov.bodyTop != null || ov.bodyMid != null || ov.bodyBottom != null
        val sheetTop = ov.sheetTop ?: if (bodyChanged) bodyTop.copy(alpha = base.sheetTop.alpha) else base.sheetTop
        val sheetMid = ov.sheetMid ?: if (bodyChanged) bodyMid.copy(alpha = base.sheetMid.alpha) else base.sheetMid
        val sheetBottom = ov.sheetBottom ?: if (bodyChanged) bodyBottom.copy(alpha = base.sheetBottom.alpha) else base.sheetBottom
        val sheetSolid = ov.sheetMid?.copy(alpha = base.sheetSolid.alpha)
            ?: if (bodyChanged) bodyMid.copy(alpha = base.sheetSolid.alpha) else base.sheetSolid
        val nextPhysics = if (ov.sheetTopSheenAlpha != null || ov.sheetRimHighlightAlpha != null) {
            base.physics.copy(
                sheetTopSheenAlpha = ov.sheetTopSheenAlpha ?: base.physics.sheetTopSheenAlpha,
                sheetRimHighlightAlpha = ov.sheetRimHighlightAlpha ?: base.physics.sheetRimHighlightAlpha,
            )
        } else {
            base.physics
        }
        return base.copy(
            physics = nextPhysics,
            accent = accent,
            userBubbleAccent = userAccent,
            bodyTop = bodyTop,
            bodyMid = bodyMid,
            bodyBottom = bodyBottom,
            cardBg = if (bodyChanged) bodyMid.copy(alpha = base.cardBg.alpha) else base.cardBg,
            insetBg = if (ov.backdropBaseTop != null) bgTop.copy(alpha = base.insetBg.alpha) else base.insetBg,
            pillIdleBg = if (bodyChanged) bodyTop.copy(alpha = base.pillIdleBg.alpha) else base.pillIdleBg,
            pillActiveBg = if (bodyChanged) bodyTop.copy(alpha = base.pillActiveBg.alpha) else base.pillActiveBg,
            floatingIslandCore = if (bodyChanged) bodyMid.copy(alpha = base.floatingIslandCore.alpha) else base.floatingIslandCore,
            sheetTop = sheetTop,
            sheetMid = sheetMid,
            sheetBottom = sheetBottom,
            sheetSolid = sheetSolid,
            assistantBubbleTop = if (bodyChanged) bodyTop else base.assistantBubbleTop,
            assistantBubbleMid = if (bodyChanged) bodyMid else base.assistantBubbleMid,
            assistantBubbleBottom = if (bodyChanged) bodyBottom else base.assistantBubbleBottom,
            shellPaneBg = if (ov.backdropBaseMid != null) bgMid.copy(alpha = base.shellPaneBg.alpha) else base.shellPaneBg,
            shellPaneElevatedBg = if (bodyChanged) bodyMid.copy(alpha = base.shellPaneElevatedBg.alpha) else base.shellPaneElevatedBg,
            rimColor = rim,
            borderColor = borderColor,
            backdropBaseTop = bgTop,
            backdropBaseMid = bgMid,
            backdropBaseBottom = bgBot,
            backdropOrbPrimary = ov.backdropOrbPrimary ?: base.backdropOrbPrimary,
            backdropOrbSecondary = ov.backdropOrbSecondary ?: base.backdropOrbSecondary,
            backdropOrbWarm = ov.backdropOrbWarm ?: base.backdropOrbWarm,
            backdropOrbDeep = ov.backdropOrbDeep ?: base.backdropOrbDeep,
            backdropSheen = ov.backdropSheen ?: base.backdropSheen,
        )
    }

    public fun applyInkPrimary(base: Color, night: Boolean, palette: String): Color =
        modeFor(palette, night)?.inkPrimary ?: base

    public fun applyInkSecondary(base: Color, night: Boolean, palette: String): Color =
        modeFor(palette, night)?.inkSecondary ?: base
}
