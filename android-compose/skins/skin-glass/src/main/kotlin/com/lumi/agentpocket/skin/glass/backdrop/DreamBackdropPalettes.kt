package com.lumi.agentpocket.skin.glass.backdrop
import androidx.compose.ui.graphics.Color
import com.lumi.agentpocket.skin.glass.GlassMaterialSource

/**
 * Sculpted light-lobe descriptor rendered onto the static zero-idle-GPU [DreamyStaticBackdrop]
 * Canvas fallback path (API < 33 / JVM tests / GPU shader fallback).
 */
public data class BackdropOrbSpec(
    val color: Color,
    val xFraction: Float,
    val yFraction: Float,
    val radiusFraction: Float
)

/**
 * Curved silk light-ribbon descriptor rendered on the Canvas fallback path so Liquid Glass
 * lenses visibly bend, split, and refract real light filaments even below Android 13.
 */
public data class BackdropSilkRibbonSpec(
    val haloColors: List<Color>,
    val coreColors: List<Color>,
    val haloWidthDp: Float,
    val innerGlowWidthDp: Float,
    val coreWidthDp: Float,
    val startX: Float,
    val startY: Float,
    val c1X: Float,
    val c1Y: Float,
    val c2X: Float,
    val c2Y: Float,
    val endX: Float,
    val endY: Float
)

/**
 * Full optical palette specification for [DreamyStaticBackdrop] and edge atmosphere feathering.
 */
public data class BackdropPaletteSpec(
    val key: String,
    val nightMode: Boolean,
    val baseGradient: List<Color>,
    val orbs: List<BackdropOrbSpec>,
    val ribbons: List<BackdropSilkRibbonSpec>,
    val edgeAtmosphereTop: Color,
    val edgeAtmosphereBottom: Color
)

/**
 * Authoritative static Backdrop Light Rig descriptor (P-RV / ISS-155):
 * Models an oblique top-left key skylight, a diagonal lower-right depth/theme glow,
 * and a restrained cool/warm accent fill so foreground Liquid Glass islands and gems
 * refract nuanced optical luminance depth with zero idle frame loop (0% standby GPU).
 */
public data class BackdropLightRigSpec(
    val key: String,
    val nightMode: Boolean,
    val keyLightColor: Color,
    val keyLightCenterX: Float,
    val keyLightCenterY: Float,
    val keyLightRadiusFraction: Float,
    val keyLightIntensity: Float,
    val fillLightColor: Color,
    val fillLightCenterX: Float,
    val fillLightCenterY: Float,
    val fillLightRadiusFraction: Float,
    val fillLightIntensity: Float,
    val diagonalAccentColor: Color,
    val diagonalAccentCenterX: Float,
    val diagonalAccentCenterY: Float,
    val diagonalAccentRadiusFraction: Float,
    val diagonalAccentIntensity: Float
)

/**
 * Authoritative 4-anchor silk light-field specification for the static Android 13+ AGSL
 * domain-warped organic silk-fold mesh shader ([SilkMeshBackdropShader]).
 */
public data class SilkMeshPaletteSpec(
    val key: String,
    val nightMode: Boolean,
    val baseColor: Color,
    val anchorPrimary: Color,
    val anchorSecondary: Color,
    val anchorWarmAccent: Color,
    val anchorDeepAccent: Color,
    val silkSheenColor: Color,
    val glowScale: Float = 1.0f
) {
    /** Representative blended gamut extremes for worst-case WCAG contrast verification. */
    fun worstCaseBackdropSamples(): List<Color> {
        val anchors = listOf(baseColor, anchorPrimary, anchorSecondary, anchorWarmAccent, anchorDeepAccent, silkSheenColor)
        if (nightMode) {
            val scale = (0.34f * glowScale).coerceIn(0.08f, 0.44f)
            return buildList {
                add(baseColor)
                for (a in anchors) {
                    add(blendRgb(a, baseColor, scale))
                }
            }
        }
        return buildList {
            add(baseColor)
            for (a in anchors) {
                add(blendRgb(a, baseColor, 0.72f))
                add(blendRgb(a, silkSheenColor, 0.35f))
            }
        }
    }

    private fun blendRgb(fg: Color, bg: Color, t: Float): Color {
        val k = t.coerceIn(0f, 1f)
        val inv = 1f - k
        return Color(
            red = (fg.red * k + bg.red * inv).coerceIn(0f, 1f),
            green = (fg.green * k + bg.green * inv).coerceIn(0f, 1f),
            blue = (fg.blue * k + bg.blue * inv).coerceIn(0f, 1f),
            alpha = 1f
        )
    }
}

/**
 * Authoritative sculpted fluid light-field specification for Canvas fallback & edge atmosphere feathering.
 */
public fun buildDreamBackdropSpec(
    palette: String,
    nightMode: Boolean,
    nightGlowScale: Float = 1.0f
): BackdropPaletteSpec {
    if (nightMode) {
        val recipe = GlassMaterialSource.resolve(night = true, palette = palette)
        fun g(alpha: Float) = (alpha * nightGlowScale).coerceIn(0f, 0.28f)
        return BackdropPaletteSpec(
            key = "night",
            nightMode = true,
            baseGradient = listOf(
                recipe.backdropBaseTop,
                recipe.backdropBaseMid,
                recipe.backdropBaseBottom,
            ),
            orbs = listOf(
                BackdropOrbSpec(recipe.backdropOrbPrimary.copy(alpha = g(0.28f)), 0.14f, 0.14f, 0.56f),
                BackdropOrbSpec(recipe.backdropOrbSecondary.copy(alpha = g(0.22f)), 0.88f, 0.24f, 0.52f),
                BackdropOrbSpec(recipe.backdropOrbWarm.copy(alpha = g(0.20f)), 0.80f, 0.82f, 0.50f),
                BackdropOrbSpec(recipe.backdropOrbDeep.copy(alpha = g(0.22f)), 0.18f, 0.84f, 0.52f)
            ),
            ribbons = listOf(
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        recipe.backdropOrbPrimary.copy(alpha = g(0.12f)),
                        recipe.backdropOrbSecondary.copy(alpha = g(0.14f)),
                        recipe.backdropOrbWarm.copy(alpha = g(0.10f)),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        recipe.backdropSheen.copy(alpha = g(0.12f)),
                        recipe.backdropSheen.copy(alpha = g(0.16f)),
                        recipe.backdropSheen.copy(alpha = g(0.10f)),
                        Color.Transparent
                    ),
                    haloWidthDp = 52f,
                    innerGlowWidthDp = 18f,
                    coreWidthDp = 3.0f,
                    startX = -0.14f, startY = 0.24f,
                    c1X = 0.26f, c1Y = 0.08f,
                    c2X = 0.70f, c2Y = 0.40f,
                    endX = 1.14f, endY = 0.18f
                ),
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        recipe.backdropOrbDeep.copy(alpha = g(0.11f)),
                        recipe.backdropOrbWarm.copy(alpha = g(0.12f)),
                        recipe.backdropOrbSecondary.copy(alpha = g(0.14f)),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        recipe.backdropSheen.copy(alpha = g(0.11f)),
                        recipe.backdropSheen.copy(alpha = g(0.14f)),
                        recipe.backdropSheen.copy(alpha = g(0.12f)),
                        Color.Transparent
                    ),
                    haloWidthDp = 44f,
                    innerGlowWidthDp = 16f,
                    coreWidthDp = 2.6f,
                    startX = -0.10f, startY = 0.76f,
                    c1X = 0.34f, c1Y = 0.56f,
                    c2X = 0.72f, c2Y = 0.88f,
                    endX = 1.12f, endY = 0.62f
                )
            ),
            edgeAtmosphereTop = recipe.backdropBaseTop,
            edgeAtmosphereBottom = recipe.backdropBaseBottom
        )
    }

    return when (palette) {
        "sky" -> BackdropPaletteSpec(
            key = "sky",
            nightMode = false,
            baseGradient = listOf(
                Color(0xFFABD0FA),
                Color(0xFFEAF2FF),
                Color(0xFFCFD6FA)
            ),
            orbs = listOf(
                BackdropOrbSpec(Color(0xFF428BFF).copy(alpha = 0.40f), 0.12f, 0.12f, 0.56f),
                BackdropOrbSpec(Color(0xFF38D4F0).copy(alpha = 0.36f), 0.90f, 0.24f, 0.50f),
                BackdropOrbSpec(Color(0xFFFFB28A).copy(alpha = 0.44f), 0.84f, 0.58f, 0.48f),
                BackdropOrbSpec(Color(0xFF8B7CF6).copy(alpha = 0.30f), 0.16f, 0.80f, 0.54f),
                BackdropOrbSpec(Color(0xFFFFFFFF).copy(alpha = 0.56f), 0.46f, 0.34f, 0.38f)
            ),
            ribbons = listOf(
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFF2563EB).copy(alpha = 0.34f),
                        Color(0xFF22D3EE).copy(alpha = 0.42f),
                        Color(0xFFFF9E6D).copy(alpha = 0.32f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color(0xFFE0F2FE).copy(alpha = 0.68f),
                        Color.White.copy(alpha = 0.86f),
                        Color(0xFFFFEDD5).copy(alpha = 0.64f),
                        Color.Transparent
                    ),
                    haloWidthDp = 62f,
                    innerGlowWidthDp = 24f,
                    coreWidthDp = 4.2f,
                    startX = -0.12f, startY = 0.28f,
                    c1X = 0.28f, c1Y = 0.08f,
                    c2X = 0.68f, c2Y = 0.46f,
                    endX = 1.14f, endY = 0.20f
                ),
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFF3B82F6).copy(alpha = 0.30f),
                        Color(0xFF38BDF8).copy(alpha = 0.38f),
                        Color(0xFF67E8F9).copy(alpha = 0.32f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color.White.copy(alpha = 0.56f),
                        Color.White.copy(alpha = 0.78f),
                        Color(0xFFE0F2FE).copy(alpha = 0.54f),
                        Color.Transparent
                    ),
                    haloWidthDp = 50f,
                    innerGlowWidthDp = 18f,
                    coreWidthDp = 3.2f,
                    startX = -0.10f, startY = 0.78f,
                    c1X = 0.34f, c1Y = 0.58f,
                    c2X = 0.72f, c2Y = 0.90f,
                    endX = 1.12f, endY = 0.64f
                )
            ),
            edgeAtmosphereTop = Color(0xFFB1D6FA),
            edgeAtmosphereBottom = Color(0xFFA4CCF5)
        )
        "cream" -> BackdropPaletteSpec(
            key = "cream",
            nightMode = false,
            baseGradient = listOf(
                Color(0xFFF3CA9F),
                Color(0xFFFDECD6),
                Color(0xFFE7B28A)
            ),
            orbs = listOf(
                BackdropOrbSpec(Color(0xFFFB923C).copy(alpha = 0.46f), 0.84f, 0.16f, 0.54f),
                BackdropOrbSpec(Color(0xFFFB7185).copy(alpha = 0.38f), 0.12f, 0.44f, 0.50f),
                BackdropOrbSpec(Color(0xFFFBBF24).copy(alpha = 0.48f), 0.78f, 0.80f, 0.52f),
                BackdropOrbSpec(Color(0xFFEA7A47).copy(alpha = 0.36f), 0.18f, 0.84f, 0.48f),
                BackdropOrbSpec(Color(0xFFFFFCF5).copy(alpha = 0.54f), 0.46f, 0.34f, 0.38f)
            ),
            ribbons = listOf(
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFFF97316).copy(alpha = 0.30f),
                        Color(0xFFFBBF24).copy(alpha = 0.40f),
                        Color(0xFFF472B6).copy(alpha = 0.28f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color(0xFFFFF7ED).copy(alpha = 0.68f),
                        Color.White.copy(alpha = 0.86f),
                        Color(0xFFFFE4E6).copy(alpha = 0.62f),
                        Color.Transparent
                    ),
                    haloWidthDp = 60f,
                    innerGlowWidthDp = 22f,
                    coreWidthDp = 4.0f,
                    startX = -0.12f, startY = 0.26f,
                    c1X = 0.30f, c1Y = 0.10f,
                    c2X = 0.68f, c2Y = 0.46f,
                    endX = 1.14f, endY = 0.22f
                ),
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFFFB7185).copy(alpha = 0.26f),
                        Color(0xFFF59E0B).copy(alpha = 0.34f),
                        Color(0xFFFDBA74).copy(alpha = 0.34f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color(0xFFFFFBEB).copy(alpha = 0.56f),
                        Color.White.copy(alpha = 0.76f),
                        Color(0xFFFFEDD5).copy(alpha = 0.52f),
                        Color.Transparent
                    ),
                    haloWidthDp = 48f,
                    innerGlowWidthDp = 18f,
                    coreWidthDp = 3.0f,
                    startX = -0.10f, startY = 0.76f,
                    c1X = 0.32f, c1Y = 0.56f,
                    c2X = 0.72f, c2Y = 0.88f,
                    endX = 1.12f, endY = 0.64f
                )
            ),
            edgeAtmosphereTop = Color(0xFFF6D7B5),
            edgeAtmosphereBottom = Color(0xFFEDC19B)
        )
        "snowglobe" -> BackdropPaletteSpec(
            key = "snowglobe",
            nightMode = false,
            baseGradient = listOf(
                Color(0xFF8EC6F0),
                Color(0xFFD6EBFA),
                Color(0xFFF2DEC9)
            ),
            orbs = listOf(
                BackdropOrbSpec(Color(0xFF5FAEF0).copy(alpha = 0.36f), 0.14f, 0.14f, 0.54f),
                BackdropOrbSpec(Color(0xFF7FD2D2).copy(alpha = 0.30f), 0.88f, 0.24f, 0.48f),
                BackdropOrbSpec(Color(0xFFFAC6A6).copy(alpha = 0.40f), 0.82f, 0.66f, 0.48f),
                BackdropOrbSpec(Color(0xFFE89CA8).copy(alpha = 0.24f), 0.18f, 0.78f, 0.48f),
                BackdropOrbSpec(Color(0xFFFFFFFF).copy(alpha = 0.56f), 0.48f, 0.40f, 0.38f)
            ),
            ribbons = emptyList(),
            edgeAtmosphereTop = Color(0xFF9ACCF2),
            edgeAtmosphereBottom = Color(0xFFC8E0F0)
        )
        else -> BackdropPaletteSpec(
            key = "mint",
            nightMode = false,
            baseGradient = listOf(
                Color(0xFF95DFC8),
                Color(0xFFD6F6EB),
                Color(0xFF83C8DC)
            ),
            orbs = listOf(
                BackdropOrbSpec(Color(0xFF10B981).copy(alpha = 0.44f), 0.14f, 0.14f, 0.54f),
                BackdropOrbSpec(Color(0xFF06B6D4).copy(alpha = 0.44f), 0.90f, 0.32f, 0.50f),
                BackdropOrbSpec(Color(0xFF86EFAC).copy(alpha = 0.50f), 0.78f, 0.62f, 0.44f),
                BackdropOrbSpec(Color(0xFF259CEB).copy(alpha = 0.38f), 0.16f, 0.80f, 0.52f),
                BackdropOrbSpec(Color(0xFFFFFFFF).copy(alpha = 0.48f), 0.44f, 0.36f, 0.36f)
            ),
            ribbons = listOf(
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFF0D9488).copy(alpha = 0.32f),
                        Color(0xFF22D3EE).copy(alpha = 0.40f),
                        Color(0xFF34D399).copy(alpha = 0.34f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color(0xFFD1FAE5).copy(alpha = 0.66f),
                        Color.White.copy(alpha = 0.84f),
                        Color(0xFFCFFAFE).copy(alpha = 0.64f),
                        Color.Transparent
                    ),
                    haloWidthDp = 60f,
                    innerGlowWidthDp = 22f,
                    coreWidthDp = 4.0f,
                    startX = -0.12f, startY = 0.28f,
                    c1X = 0.28f, c1Y = 0.10f,
                    c2X = 0.68f, c2Y = 0.46f,
                    endX = 1.14f, endY = 0.22f
                ),
                BackdropSilkRibbonSpec(
                    haloColors = listOf(
                        Color.Transparent,
                        Color(0xFF0284C7).copy(alpha = 0.28f),
                        Color(0xFF14B8A6).copy(alpha = 0.36f),
                        Color(0xFF38BDF8).copy(alpha = 0.32f),
                        Color.Transparent
                    ),
                    coreColors = listOf(
                        Color.Transparent,
                        Color(0xFFE0F2FE).copy(alpha = 0.56f),
                        Color.White.copy(alpha = 0.76f),
                        Color(0xFFD1FAE5).copy(alpha = 0.54f),
                        Color.Transparent
                    ),
                    haloWidthDp = 48f,
                    innerGlowWidthDp = 18f,
                    coreWidthDp = 3.0f,
                    startX = -0.10f, startY = 0.78f,
                    c1X = 0.34f, c1Y = 0.58f,
                    c2X = 0.72f, c2Y = 0.90f,
                    endX = 1.12f, endY = 0.64f
                )
            ),
            edgeAtmosphereTop = Color(0xFFA4E5D0),
            edgeAtmosphereBottom = Color(0xFF93D4E4)
        )
    }
}
