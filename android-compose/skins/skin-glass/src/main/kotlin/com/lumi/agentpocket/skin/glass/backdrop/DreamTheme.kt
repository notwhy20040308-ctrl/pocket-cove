package com.lumi.agentpocket.skin.glass.backdrop
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import com.lumi.agentpocket.skin.glass.resolveGlassUiSkinTokens
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeAtmosphereSky
import com.lumi.agentpocket.skin.glass.snowglobe.SnowglobeSeasonalBackdrop
import com.lumi.agentpocket.skin.glass.snowglobe.isSnowglobeSeasonalBackdrop
import com.lumi.agentpocket.skin.glass.river.RiverBackdrop
import com.lumi.agentpocket.skin.glass.river.rememberRiverScene

private fun buildLightScheme(palette: String) = resolveGlassUiSkinTokens(
    night = false,
    palette = palette,
).let { tokens ->
    val builtIn = GlassSkinManifest.meta.dayPalettes.first()
    val option = GlassSkinManifest.resolvedMeta().palette(palette, night = false) ?: builtIn
    lightColorScheme(
        primary = tokens.colors.accent,
        onPrimary = Color.White,
        primaryContainer = option.primaryContainer.takeUnless { it == Color.Unspecified } ?: builtIn.primaryContainer,
        onPrimaryContainer = tokens.colors.inkPrimary,
        secondary = Color(0xFF475569),
        secondaryContainer = Color(0xFFEDF2F7),
        onSecondaryContainer = tokens.colors.inkPrimary,
        background = option.background.takeUnless { it == Color.Unspecified } ?: builtIn.background,
        surface = Color(0xFFFFFFFF),
        surfaceVariant = Color(0xFFF1F5F9),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF8FAFC),
        surfaceContainer = Color(0xFFF1F5F9),
        surfaceContainerHigh = Color(0xFFE9EFF5),
        surfaceContainerHighest = Color(0xFFE2E8F0),
        outline = Color(0xFF94A3B8),
        outlineVariant = Color(0xFFCBD5E1),
        onBackground = tokens.colors.inkPrimary,
        onSurface = tokens.colors.inkPrimary,
        onSurfaceVariant = tokens.colors.inkSecondary,
    )
}

private val DarkCarbonScheme = darkColorScheme(
    primary = Color(0xFF60A5FA),
    onPrimary = Color(0xFF040D1A),
    primaryContainer = Color(0xFF132238),
    onPrimaryContainer = Color(0xFFEFF6FF),
    secondary = Color(0xFF8A96AA),
    onSecondary = Color(0xFF080C12),
    secondaryContainer = Color(0xFF141822),
    onSecondaryContainer = Color(0xFFF1F5F9),
    background = Color(0xFF020305),
    surface = Color(0xFF090B10),
    surfaceVariant = Color(0xFF121620),
    surfaceContainerLowest = Color(0xFF030407),
    surfaceContainerLow = Color(0xFF080A0F),
    surfaceContainer = Color(0xFF0D1017),
    surfaceContainerHigh = Color(0xFF141822),
    surfaceContainerHighest = Color(0xFF1C212E),
    outline = Color(0xFF475063),
    outlineVariant = Color(0xFF1F2533),
    onBackground = Color(0xFFF3F6FA),
    onSurface = Color(0xFFF3F6FA),
    onSurfaceVariant = Color(0xFFA6B1C4),
)

val LocalThemePalette = androidx.compose.runtime.staticCompositionLocalOf { "mint" }

@Composable
fun AgentPocketTheme(
    nightMode: Boolean,
    palette: String = "mint",
    content: @Composable () -> Unit
) {
    val liveRev = GlassLiveOverrides.composeRevision
    val target = if (nightMode) {
        val accent = GlassMaterialSource.resolve(night = true, palette = palette).accent
        DarkCarbonScheme.copy(primary = accent)
    } else {
        buildLightScheme(palette)
    }
    @Suppress("UNUSED_VARIABLE")
    val liveRevisionSync = liveRev
    val spec = tween<Color>(durationMillis = 220, easing = FastOutSlowInEasing)
    val scheme = target.copy(
        primary = animateColorAsState(target.primary, spec, label = "scheme_primary").value,
        background = animateColorAsState(target.background, spec, label = "scheme_bg").value,
        surface = animateColorAsState(target.surface, spec, label = "scheme_surface").value,
        surfaceVariant = animateColorAsState(target.surfaceVariant, spec, label = "scheme_surface_var").value,
        onBackground = animateColorAsState(target.onBackground, spec, label = "scheme_on_bg").value,
        onSurface = animateColorAsState(target.onSurface, spec, label = "scheme_on_surface").value,
        onSurfaceVariant = animateColorAsState(target.onSurfaceVariant, spec, label = "scheme_on_surface_var").value
    )
    MaterialTheme(colorScheme = scheme) {
        CompositionLocalProvider(
            LocalContentColor provides scheme.onBackground,
            LocalThemePalette provides palette
        ) {
            content()
        }
    }
}

/**
 * Zero-Idle-GPU Static Organic Silk-Fold Backdrop (ISS-112):
 * - Android 13+ (API >= 33): single-frame cached AGSL [RuntimeShader] domain-warped organic silk-fold
 *   mesh with 4 luminous anchors, dual satin caustic folds, and TPDF IGN micro-dithering (`±1.5 / 255.0`).
 * - Pre-Android 13 / JVM tests / shader fallback: seamless high-precision Canvas fluid + silk ribbon renderer.
 */
@Composable
fun DreamyStaticBackdrop(
    nightMode: Boolean,
    palette: String = "mint",
    modifier: Modifier = Modifier
) {
    val liveRev = GlassLiveOverrides.composeRevision
    val liveMode = GlassLiveOverrides.modeFor(palette = palette, night = nightMode)
    if (palette == GlassSkinManifest.RIVER) {
        Box(modifier.fillMaxSize()) { RiverBackdrop(rememberRiverScene(nightMode, preview = true)) }
    } else if (isSnowglobeSeasonalBackdrop(nightMode = nightMode, palette = palette, liveMode = liveMode)) {
        SnowglobeSeasonalBackdrop(
            nightMode = nightMode,
            palette = palette,
            liveMode = liveMode,
            liveRevision = liveRev,
            modifier = modifier.fillMaxSize(),
        )
    } else {
        Box(modifier.fillMaxSize().dreamyStaticBackdropMaterial(nightMode, palette))
    }
}

/**
 * Static Layer-A sky backdrop (zero per-frame invalidation) rendered inside `bgKyantBackdrop` and
 * shared shell `GraphicsLayer` captures so seasonal particles (`SnowglobeParticleOverlay`) can draw
 * above the cached sky without invalidating `LayerBackdrop` lenses 30 times/sec (P-40E).
 */
@Composable
internal fun DreamyStaticSkyBackdrop(
    nightMode: Boolean,
    palette: String = "mint",
    modifier: Modifier = Modifier,
) {
    val liveRev = GlassLiveOverrides.composeRevision
    val liveMode = GlassLiveOverrides.modeFor(palette = palette, night = nightMode)
    if (isSnowglobeSeasonalBackdrop(nightMode = nightMode, palette = palette, liveMode = liveMode)) {
        SnowglobeAtmosphereSky(
            nightMode = nightMode,
            palette = palette,
            liveMode = liveMode,
            liveRevision = liveRev,
            modifier = modifier.fillMaxSize(),
        )
    } else {
        Box(modifier.fillMaxSize().dreamyStaticBackdropMaterial(nightMode, palette))
    }
}
