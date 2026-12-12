package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousCapsule
import com.lumi.agentpocket.skin.glass.GlassLiveModeOverride
import com.lumi.agentpocket.skin.glass.backdrop.AgentPocketTheme as SkinAgentPocketTheme
import com.lumi.agentpocket.skin.glass.backdrop.BackdropLightRigSpec as SkinBackdropLightRigSpec
import com.lumi.agentpocket.skin.glass.backdrop.BackdropOrbSpec as SkinBackdropOrbSpec
import com.lumi.agentpocket.skin.glass.backdrop.BackdropPaletteSpec as SkinBackdropPaletteSpec
import com.lumi.agentpocket.skin.glass.backdrop.BackdropSilkRibbonSpec as SkinBackdropSilkRibbonSpec
import com.lumi.agentpocket.skin.glass.backdrop.ChromeEdgeFadeBand as SkinChromeEdgeFadeBand
import com.lumi.agentpocket.skin.glass.backdrop.DreamyStaticBackdrop as SkinDreamyStaticBackdrop
import com.lumi.agentpocket.skin.glass.backdrop.LocalThemePalette as SkinLocalThemePalette
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeMath as SkinProgressiveScrollEdgeMath
import com.lumi.agentpocket.skin.glass.backdrop.ProgressiveScrollEdgeSpec as SkinProgressiveScrollEdgeSpec
import com.lumi.agentpocket.skin.glass.backdrop.SilkBackdropBitmapCache as SkinSilkBackdropBitmapCache
import com.lumi.agentpocket.skin.glass.backdrop.SilkMeshBackdropShader as SkinSilkMeshBackdropShader
import com.lumi.agentpocket.skin.glass.backdrop.SilkMeshPaletteSpec as SkinSilkMeshPaletteSpec
import com.lumi.agentpocket.skin.glass.backdrop.StatusBarContentFade as SkinStatusBarContentFade
import com.lumi.agentpocket.skin.glass.backdrop.buildDreamAgslSpec as skinBuildDreamAgslSpec
import com.lumi.agentpocket.skin.glass.backdrop.buildDreamBackdropSpec as skinBuildDreamBackdropSpec
import com.lumi.agentpocket.skin.glass.backdrop.buildDreamLightRigSpec as skinBuildDreamLightRigSpec
import com.lumi.agentpocket.skin.glass.backdrop.chromeEdgeContentFadeMask as skinChromeEdgeContentFadeMask
import com.lumi.agentpocket.skin.glass.backdrop.statusBarContentFadeMask as skinStatusBarContentFadeMask
import com.lumi.agentpocket.skin.glass.snowglobe.ChristmasFairyLightState as SkinChristmasFairyLightState
import com.lumi.agentpocket.skin.glass.snowglobe.SNOWGLOBE_PALETTE_ID as SKIN_SNOWGLOBE_PALETTE_ID
import com.lumi.agentpocket.skin.glass.snowglobe.SnowFlakeKind as SkinSnowFlakeKind
import com.lumi.agentpocket.skin.glass.snowglobe.SnowParticleState as SkinSnowParticleState
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeBokehOrbState as SkinSnowglobeBokehOrbState
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeSnowProfile as SkinSnowglobeSnowProfile
import com.lumi.agentpocket.skin.glass.snowglobe.evaluateBokehOrb as skinEvaluateBokehOrb
import com.lumi.agentpocket.skin.glass.snowglobe.evaluateFairyLight as skinEvaluateFairyLight
import com.lumi.agentpocket.skin.glass.snowglobe.evaluateSnowParticle as skinEvaluateSnowParticle
import com.lumi.agentpocket.skin.glass.snowglobe.resolveAsymmetricFrostMode as skinResolveAsymmetricFrostMode
import com.lumi.agentpocket.skin.glass.snowglobe.resolveEffectiveSnowProfile as skinResolveEffectiveSnowProfile
import com.lumi.agentpocket.skin.glass.snowglobe.resolveSnowglobeSnowProfile as skinResolveSnowglobeSnowProfile
import com.lumi.agentpocket.skin.glass.surface.AppliedGlassWindowBlur as SkinAppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.AssistantBubbleOpticalTokens as SkinAssistantBubbleOpticalTokens
import com.lumi.agentpocket.skin.glass.surface.GLASS_USER_NIGHT_TOUCH_SCALE as SKIN_GLASS_USER_NIGHT_TOUCH_SCALE
import com.lumi.agentpocket.skin.glass.surface.GlassChromeIndication as SkinGlassChromeIndication
import com.lumi.agentpocket.skin.glass.surface.GlassChromeOpticalPreset as SkinGlassChromeOpticalPreset
import com.lumi.agentpocket.skin.glass.surface.GlassMaterialSpec as SkinGlassMaterialSpec
import com.lumi.agentpocket.skin.glass.surface.GlassMaterialTier as SkinGlassMaterialTier
import com.lumi.agentpocket.skin.glass.surface.GlassSheetOpticalSpec as SkinGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.GlassSheetPreset as SkinGlassSheetPreset
import com.lumi.agentpocket.skin.glass.surface.GlassTouchLumenLayers as SkinGlassTouchLumenLayers
import com.lumi.agentpocket.skin.glass.surface.GlassTouchLumenSpec as SkinGlassTouchLumenSpec
import com.lumi.agentpocket.skin.glass.surface.GlassUserBubbleMaterial as SkinGlassUserBubbleMaterial
import com.lumi.agentpocket.skin.glass.surface.LocalAppliedGlassWindowBlur as SkinLocalAppliedGlassWindowBlur
import com.lumi.agentpocket.skin.glass.surface.LocalPocketHazeState as SkinLocalPocketHazeState
import com.lumi.agentpocket.skin.glass.surface.PocketHazeDefaults as SkinPocketHazeDefaults
import com.lumi.agentpocket.skin.glass.surface.UnifiedGlassLevel as SkinUnifiedGlassLevel
import com.lumi.agentpocket.skin.glass.surface.chatBubbleGlass as skinChatBubbleGlass
import com.lumi.agentpocket.skin.glass.surface.exteriorDropShadow as skinExteriorDropShadow
import com.lumi.agentpocket.skin.glass.surface.glassInlay as skinGlassInlay
import com.lumi.agentpocket.skin.glass.surface.glassTouchLumen as skinGlassTouchLumen
import com.lumi.agentpocket.skin.glass.surface.glassUserMessageInk as skinGlassUserMessageInk
import com.lumi.agentpocket.skin.glass.surface.liquidGlassSheetOverlay as skinLiquidGlassSheetOverlay
import com.lumi.agentpocket.skin.glass.surface.liquidGlassTier as skinLiquidGlassTier
import com.lumi.agentpocket.skin.glass.surface.rememberGlassTouchLumenLayers as skinRememberGlassTouchLumenLayers
import com.lumi.agentpocket.skin.glass.surface.resolveFastGlassShape as skinResolveFastGlassShape
import com.lumi.agentpocket.skin.glass.surface.resolveGlassChromeOpticalPreset as skinResolveGlassChromeOpticalPreset
import com.lumi.agentpocket.skin.glass.surface.resolveGlassMaterialSpec as skinResolveGlassMaterialSpec
import com.lumi.agentpocket.skin.glass.surface.resolveGlassSheetOpticalSpec as skinResolveGlassSheetOpticalSpec
import com.lumi.agentpocket.skin.glass.surface.resolveGlassTouchLumenSpec as skinResolveGlassTouchLumenSpec
import com.lumi.agentpocket.skin.glass.surface.resolveGlassUserBubbleMaterial as skinResolveGlassUserBubbleMaterial
import com.lumi.agentpocket.skin.glass.surface.unblurredModalVeilAlpha as skinUnblurredModalVeilAlpha

/**
 * Zero-duplication compatibility re-exports for `:app` callers still in `com.lumi.agentpocket`
 * until Slice 3 migrates remaining legacy sites off direct glass helpers.
 * 100% of implementations live exclusively in `:skins:skin-glass`.
 */
internal typealias AppliedGlassWindowBlur = SkinAppliedGlassWindowBlur
internal typealias PocketHazeDefaults = SkinPocketHazeDefaults
internal typealias GlassSheetPreset = SkinGlassSheetPreset
internal typealias GlassSheetOpticalSpec = SkinGlassSheetOpticalSpec
internal typealias UnifiedGlassLevel = SkinUnifiedGlassLevel
internal typealias GlassChromeOpticalPreset = SkinGlassChromeOpticalPreset
internal typealias GlassMaterialTier = SkinGlassMaterialTier
internal typealias GlassMaterialSpec = SkinGlassMaterialSpec
internal typealias AssistantBubbleOpticalTokens = SkinAssistantBubbleOpticalTokens
internal typealias GlassUserBubbleMaterial = SkinGlassUserBubbleMaterial
internal typealias GlassTouchLumenSpec = SkinGlassTouchLumenSpec
internal typealias GlassTouchLumenLayers = SkinGlassTouchLumenLayers
internal typealias GlassChromeIndication = SkinGlassChromeIndication
internal typealias ProgressiveScrollEdgeMath = SkinProgressiveScrollEdgeMath
internal typealias ProgressiveScrollEdgeSpec = SkinProgressiveScrollEdgeSpec
internal typealias StatusBarContentFade = SkinStatusBarContentFade
internal typealias ChromeEdgeFadeBand = SkinChromeEdgeFadeBand
internal typealias BackdropOrbSpec = SkinBackdropOrbSpec
internal typealias BackdropSilkRibbonSpec = SkinBackdropSilkRibbonSpec
internal typealias BackdropPaletteSpec = SkinBackdropPaletteSpec
internal typealias BackdropLightRigSpec = SkinBackdropLightRigSpec
internal typealias SilkMeshPaletteSpec = SkinSilkMeshPaletteSpec
internal typealias SilkMeshBackdropShader = SkinSilkMeshBackdropShader
internal typealias SilkBackdropBitmapCache = SkinSilkBackdropBitmapCache
internal typealias SnowFlakeKind = SkinSnowFlakeKind
internal typealias SnowglobeSnowProfile = SkinSnowglobeSnowProfile
internal typealias SnowParticleState = SkinSnowParticleState
internal typealias SnowglobeBokehOrbState = SkinSnowglobeBokehOrbState
internal typealias ChristmasFairyLightState = SkinChristmasFairyLightState

internal val LocalPocketHazeState = SkinLocalPocketHazeState
internal val LocalAppliedGlassWindowBlur = SkinLocalAppliedGlassWindowBlur
internal val LocalThemePalette = SkinLocalThemePalette
internal const val SNOWGLOBE_PALETTE_ID: String = SKIN_SNOWGLOBE_PALETTE_ID
internal const val STAR_RIVER_PALETTE_ID: String = com.lumi.agentpocket.skin.glass.GlassSkinManifest.RIVER
internal const val GLASS_USER_NIGHT_TOUCH_SCALE: Float = SKIN_GLASS_USER_NIGHT_TOUCH_SCALE

@Composable
internal fun AgentPocketTheme(
    nightMode: Boolean,
    palette: String = "mint",
    content: @Composable () -> Unit,
) = SkinAgentPocketTheme(nightMode = nightMode, palette = palette, content = content)

@Composable
internal fun DreamyStaticBackdrop(
    nightMode: Boolean,
    palette: String = "mint",
    modifier: Modifier = Modifier,
) = SkinDreamyStaticBackdrop(nightMode = nightMode, palette = palette, modifier = modifier)

internal fun buildDreamAgslSpec(palette: String, nightMode: Boolean, nightGlowScale: Float = 1.0f): SilkMeshPaletteSpec =
    skinBuildDreamAgslSpec(palette = palette, nightMode = nightMode, nightGlowScale = nightGlowScale)

internal fun buildDreamBackdropSpec(palette: String, nightMode: Boolean, nightGlowScale: Float = 1.0f): BackdropPaletteSpec =
    skinBuildDreamBackdropSpec(palette = palette, nightMode = nightMode, nightGlowScale = nightGlowScale)

internal fun buildDreamLightRigSpec(palette: String, nightMode: Boolean, nightGlowScale: Float = 1.0f): BackdropLightRigSpec =
    skinBuildDreamLightRigSpec(palette = palette, nightMode = nightMode, nightGlowScale = nightGlowScale)

internal fun resolveFastGlassShape(
    shape: Shape,
    fallbackCornerDp: Dp = 24.dp,
    sdkInt: Int = android.os.Build.VERSION.SDK_INT,
): Shape = skinResolveFastGlassShape(shape = shape, fallbackCornerDp = fallbackCornerDp, sdkInt = sdkInt)

internal fun resolveGlassSheetOpticalSpec(
    preset: GlassSheetPreset,
    night: Boolean,
    palette: String = "mint",
): GlassSheetOpticalSpec = skinResolveGlassSheetOpticalSpec(preset = preset, night = night, palette = palette)

internal fun unblurredModalVeilAlpha(night: Boolean): Triple<Float, Float, Float> =
    skinUnblurredModalVeilAlpha(night = night)

internal fun resolveGlassChromeOpticalPreset(
    level: UnifiedGlassLevel,
    night: Boolean,
    overTextOverlay: Boolean,
): GlassChromeOpticalPreset = skinResolveGlassChromeOpticalPreset(
    level = level,
    night = night,
    overTextOverlay = overTextOverlay,
)

internal fun Modifier.exteriorDropShadow(
    shape: Shape,
    blurDp: Dp,
    offsetYDp: Dp,
    color: Color,
): Modifier = skinExteriorDropShadow(shape = shape, blurDp = blurDp, offsetYDp = offsetYDp, color = color)

internal fun resolveGlassMaterialSpec(
    tier: GlassMaterialTier,
    night: Boolean,
    palette: String = "mint",
    chromaticAberrationOverride: Boolean? = null,
): GlassMaterialSpec = skinResolveGlassMaterialSpec(
    tier = tier,
    night = night,
    palette = palette,
    chromaticAberrationOverride = chromaticAberrationOverride,
)

@Composable
internal fun Modifier.liquidGlassTier(
    tier: GlassMaterialTier,
    shape: Shape,
    night: Boolean,
    palette: String = LocalThemePalette.current,
    tint: Color = Color.Unspecified,
    active: Boolean = false,
    chromaticAberration: Boolean? = null,
    elevation: Dp = Dp.Unspecified,
    surfaceCore: Color = Color.Unspecified,
): Modifier = skinLiquidGlassTier(
    tier = tier,
    shape = shape,
    night = night,
    palette = palette,
    tint = tint,
    active = active,
    chromaticAberration = chromaticAberration,
    elevation = elevation,
    surfaceCore = surfaceCore,
)

internal fun Modifier.glassInlay(fill: Color, shape: Shape = ContinuousCapsule): Modifier =
    skinGlassInlay(fill = fill, shape = shape)

internal fun glassUserMessageInk(night: Boolean): Color = skinGlassUserMessageInk(night = night)

internal fun resolveGlassUserBubbleMaterial(night: Boolean, accent: Color): GlassUserBubbleMaterial =
    skinResolveGlassUserBubbleMaterial(night = night, accent = accent)

internal fun Modifier.chatBubbleGlass(
    shape: Shape,
    night: Boolean,
    isUser: Boolean,
    accent: Color,
    highlighted: Boolean = false,
    palette: String = "mint",
): Modifier = skinChatBubbleGlass(
    shape = shape,
    night = night,
    isUser = isUser,
    accent = accent,
    highlighted = highlighted,
    palette = palette,
)

internal fun Modifier.liquidGlassSheetOverlay(
    cornerRadius: Dp,
    night: Boolean,
    accent: Color,
): Modifier = skinLiquidGlassSheetOverlay(cornerRadius = cornerRadius, night = night, accent = accent)

internal fun resolveGlassTouchLumenSpec(
    night: Boolean,
    enabled: Boolean = true,
    paper: Boolean = false,
): GlassTouchLumenSpec = skinResolveGlassTouchLumenSpec(night = night, enabled = enabled, paper = paper)

@Composable
internal fun Modifier.glassTouchLumen(
    shape: Shape,
    night: Boolean,
    accent: Color,
    enabled: Boolean = true,
    paper: Boolean = false,
): Modifier = skinGlassTouchLumen(shape = shape, night = night, accent = accent, enabled = enabled, paper = paper)

@Composable
internal fun rememberGlassTouchLumenLayers(
    shape: Shape,
    night: Boolean,
    accent: Color,
    enabled: Boolean,
    paper: Boolean,
    bodyGlowScale: Float = 1f,
): GlassTouchLumenLayers = skinRememberGlassTouchLumenLayers(
    shape = shape,
    night = night,
    accent = accent,
    enabled = enabled,
    paper = paper,
    bodyGlowScale = bodyGlowScale,
)

internal fun Modifier.statusBarContentFadeMask(
    statusTopDp: Dp,
    fadeBandDp: Dp = ProgressiveScrollEdgeMath.CONTENT_TOP_FADE_DP.dp,
): Modifier = skinStatusBarContentFadeMask(statusTopDp = statusTopDp, fadeBandDp = fadeBandDp)

internal fun Modifier.chromeEdgeContentFadeMask(
    statusTopDp: Dp,
    topEnabled: Boolean,
    navBottomDp: Dp = 0.dp,
    bottomEnabled: Boolean = false,
    topChromeHeightPx: () -> Int = { 0 },
    bottomChromeHeightPx: () -> Int = { 0 },
): Modifier = skinChromeEdgeContentFadeMask(
    statusTopDp = statusTopDp,
    topEnabled = topEnabled,
    navBottomDp = navBottomDp,
    bottomEnabled = bottomEnabled,
    topChromeHeightPx = topChromeHeightPx,
    bottomChromeHeightPx = bottomChromeHeightPx,
)

internal fun resolveSnowglobeSnowProfile(nightMode: Boolean): SnowglobeSnowProfile =
    skinResolveSnowglobeSnowProfile(nightMode = nightMode)

internal fun resolveAsymmetricFrostMode(widthPx: Float, heightPx: Float): Int =
    skinResolveAsymmetricFrostMode(widthPx = widthPx, heightPx = heightPx)

internal fun evaluateSnowParticle(
    index: Int,
    timeSec: Float,
    profile: SnowglobeSnowProfile,
): SnowParticleState = skinEvaluateSnowParticle(index = index, timeSec = timeSec, profile = profile)

internal fun evaluateBokehOrb(index: Int, timeSec: Float, nightMode: Boolean): SnowglobeBokehOrbState =
    skinEvaluateBokehOrb(index = index, timeSec = timeSec, nightMode = nightMode)

internal fun evaluateFairyLight(index: Int, timeSec: Float, nightMode: Boolean): ChristmasFairyLightState =
    skinEvaluateFairyLight(index = index, timeSec = timeSec, nightMode = nightMode)

internal fun resolveEffectiveSnowProfile(
    nightMode: Boolean,
    liveMode: GlassLiveModeOverride?,
): SnowglobeSnowProfile = skinResolveEffectiveSnowProfile(nightMode = nightMode, liveMode = liveMode)
