package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal val LocalPlatformDescriptors = compositionLocalOf<Map<String, PlatformDescriptor>> { emptyMap() }

@Composable
internal fun platformDisplayAccent(id: String, tokens: UiSkinTokens): Color {
    val accent = LocalPlatformDescriptors.current[id]?.accentColor?.removePrefix("#")
    return accent?.takeIf { it.length == 6 }?.toIntOrNull(16)
        ?.let { Color(it or 0xFF000000.toInt()) } ?: tokens.colors.platformAccent(id)
}

/**
 * Bespoke crisp vector brand & UI icons for AgentPocket v1.0.0:
 * - Official Antigravity 4-color gradient arch (exact official path)
 * - Official OpenAI / Codex 6-petal blossom (exact official path)
 * - Minimalist full-body monoline sitting cat for Lumi (露米)
 * - Clean unboxed monoline Mini-Fridge, Project, Platform, Sun/Moon, Outline icons
 */
object PocketBrandPaths {
    // Official Antigravity arch path in 96x96 coordinate space
    const val ANTIGRAVITY_96 =
        "M85.973 89.344c5.25 3.937 13.125 1.312 5.907-5.906-21.657-21-17.063-78.75-43.97-78.75-26.905 0-22.312 57.75-43.968 78.75-7.875 7.874.656 9.843 5.906 5.906C30.192 75.563 28.88 51.28 47.911 51.28c19.031 0 17.719 24.282 38.062 38.063Z"

    // Official OpenAI / Codex 6-petal blossom path in 24x24 coordinate space
    const val CODEX_24 =
        "M13.798 23.976a5.7 5.7 0 0 1-2.26-.456 6.1 6.1 0 0 1-1.903-1.27 5.7 5.7 0 0 1-1.88.311 5.75 5.75 0 0 1-2.95-.79 6.2 6.2 0 0 1-2.188-2.159q-.81-1.366-.809-3.045 0-.695.19-1.51a6.4 6.4 0 0 1-1.475-2.038A5.95 5.95 0 0 1 0 10.573Q0 9.278.547 8.08q.547-1.2 1.523-2.062a5.5 5.5 0 0 1 2.307-1.223A5.7 5.7 0 0 1 5.472 2.35 6.1 6.1 0 0 1 7.565.623 5.8 5.8 0 0 1 10.206 0q1.19 0 2.26.456a6.1 6.1 0 0 1 1.903 1.27 5.7 5.7 0 0 1 1.88-.311q1.594 0 2.95.79a6 6 0 0 1 2.165 2.159q.832 1.366.832 3.045 0 .695-.19 1.51a6.3 6.3 0 0 1 1.475 2.062q.523 1.15.523 2.422a5.9 5.9 0 0 1-.547 2.493q-.547 1.2-1.546 2.086a5.4 5.4 0 0 1-2.284 1.199 5.56 5.56 0 0 1-1.118 2.445 5.9 5.9 0 0 1-2.07 1.727 5.8 5.8 0 0 1-2.64.623m-5.876-2.997q1.19 0 2.07-.504l4.472-2.589a.53.53 0 0 0 .238-.455v-2.062L8.945 18.7a.96.96 0 0 1-1.047 0l-4.496-2.613a.7.7 0 0 1-.024.168v.287q0 1.224.571 2.254a4.24 4.24 0 0 0 1.642 1.583q1.047.6 2.331.599m.238-3.908a.6.6 0 0 0 .262.072q.118 0 .238-.072l1.784-1.031-5.734-3.357q-.522-.312-.523-.935V6.545a4.3 4.3 0 0 0-1.903 1.63 4.25 4.25 0 0 0-.714 2.398q0 1.176.595 2.254.594 1.08 1.546 1.63zm5.638 5.323q1.26 0 2.284-.576a4.3 4.3 0 0 0 1.618-1.582q.595-1.008.595-2.254v-5.179a.47.47 0 0 0-.238-.431l-1.808-1.055v6.689q0 .624-.524.935l-4.496 2.613a4.3 4.3 0 0 0 2.57.84m.904-8.776v-3.26l-2.688-1.535-2.712 1.535v3.26l2.712 1.535zM7.756 5.97q0-.623.523-.935l4.496-2.613a4.3 4.3 0 0 0-2.569-.84q-1.26 0-2.284.576A4.3 4.3 0 0 0 6.304 3.74q-.57 1.008-.57 2.254v5.155q0 .287.237.455l1.785 1.055zM19.84 17.43a4.16 4.16 0 0 0 1.88-1.63 4.33 4.33 0 0 0 .713-2.397q0-1.176-.595-2.254-.594-1.08-1.546-1.63l-4.449-2.59q-.143-.096-.261-.072a.46.46 0 0 0-.238.072L13.56 7.936l5.758 3.38a.9.9 0 0 1 .38.384q.143.216.143.528zM15.059 5.25q.524-.335 1.047 0l4.52 2.662V7.48q0-1.15-.57-2.181A4.14 4.14 0 0 0 18.46 3.62q-1.023-.623-2.379-.623-1.19 0-2.07.503L9.54 6.09a.53.53 0 0 0-.238.455v2.062z"

    // Lumi minimalist full-body side-profile sitting cat with S-curled tail (64x64 space)
    const val LUMI_CAT_BODY_64 =
        "M22.5 49.5H45c1.2 0 1.4-2-.2-2.6-1.4-.6-2-1.8-1.8-4.2.2-3.8 1.2-6.8 2.2-10 .8-2.6.2-5.4-.8-8.2 3.4-.6 5-2.6 4.6-4.4-.4-1.4-1.8-2.2-2.6-3.8-1-1.8-2.8-2.8-5.2-3l-.8-4.3-4.6 4.4c-1.8 2-3.2 4.6-3.8 8-1.4 3.4-5.2 5.4-8.8 7.8-4.2 2.8-6.4 7-6.4 11.4 0 5.4 3.8 8.9 9.2 8.9 5.2 0 9.4-3.6 9.4-8.6 0-4.2-3.2-6.8-7.4-6.4"
    const val LUMI_CAT_TAIL_64 =
        "M22.5 49.5C15.5 49.2 11.5 44 12.2 37.2c.6-5.8 5.2-9.6 5.6-14.6.4-4-2-6.4-5.2-6.2-2.8.2-4.6 2.6-3.6 5.2"
    const val LUMI_CAT_PAW_64 =
        "M35.5 46.8c2.2-.2 3.8.6 4.5 2.7"

    val agyPath: Path by lazy { PathParser().parsePathString(ANTIGRAVITY_96).toPath() }
    val codexPath: Path by lazy { PathParser().parsePathString(CODEX_24).toPath() }
    val lumiBodyPath: Path by lazy { PathParser().parsePathString(LUMI_CAT_BODY_64).toPath() }
    val lumiTailPath: Path by lazy { PathParser().parsePathString(LUMI_CAT_TAIL_64).toPath() }
    val lumiPawPath: Path by lazy { PathParser().parsePathString(LUMI_CAT_PAW_64).toPath() }
}

/**
 * Resolves a role key ("antigravity" | "codex" | "lumi" | "fridge" | "apm") into its crisp vector tile.
 */
@Composable
fun PocketRoleTile(
    roleKey: String,
    size: Dp = 28.dp,
    nightMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val key = (LocalPlatformDescriptors.current[roleKey]?.iconKey ?: roleKey).lowercase()
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val cr = CornerRadius(w * 0.29f, h * 0.29f)

        when {
            "antigravity" in key || "agy" in key -> drawAntigravityTile(w, h, cr, nightMode)
            "aistudio" in key || "gemini" in key -> drawAiStudioTile(w, h, cr, nightMode)
            "codex" in key -> drawCodexTile(w, h, cr, nightMode)
            "lumi" in key || "cyber" in key -> drawLumiCatTile(w, h, cr, nightMode)
            "fridge" in key -> drawFridgeTile(w, h, cr, nightMode)
            else -> drawProjectFolderTile(w, h, cr, nightMode)
        }
    }
}

/**
 * Shared iOS 26 / macOS Tahoe Liquid Glass squircle icon housing:
 * - Translucent tinted obsidian crystal (night) or frosted pearl crystal (day)
 * - Soft radial internal core luminescence so the brand glyph floats inside glass
 * - Convex top-half specular dome reflection + directional 45-degree Fresnel rim
 */
private fun DrawScope.drawLiquidGlassTileShell(
    w: Float,
    h: Float,
    cr: CornerRadius,
    tint: Color,
    nightMode: Boolean,
    drawGlyph: DrawScope.() -> Unit
) {
    // 1. Translucent smoked/frosted crystal body
    val bodyBrush = if (nightMode) {
        Brush.linearGradient(
            colors = listOf(
                Color(0xFF161B26).copy(alpha = 0.78f),
                Color(0xFF0A0D14).copy(alpha = 0.84f),
                Color(0xFF06080D).copy(alpha = 0.88f)
            ),
            start = Offset.Zero,
            end = Offset(w, h)
        )
    } else {
        Brush.linearGradient(
            colors = listOf(
                Color.White.copy(alpha = 0.86f),
                Color.White.copy(alpha = 0.64f),
                tint.copy(alpha = 0.14f)
            ),
            start = Offset.Zero,
            end = Offset(w, h)
        )
    }
    drawRoundRect(brush = bodyBrush, cornerRadius = cr)

    // 2. Internal radial brand glow suspended inside the glass
    drawRoundRect(
        brush = Brush.radialGradient(
            colors = listOf(
                tint.copy(alpha = if (nightMode) 0.28f else 0.18f),
                tint.copy(alpha = if (nightMode) 0.08f else 0.04f),
                Color.Transparent
            ),
            center = Offset(w * 0.50f, h * 0.56f),
            radius = w * 0.76f
        ),
        cornerRadius = cr
    )

    // 3. Brand glyph suspended in mid-layer
    drawGlyph()

    // 4. Convex top glass dome gloss + bottom caustic bounce
    drawRoundRect(
        brush = Brush.verticalGradient(
            0.00f to Color.White.copy(alpha = if (nightMode) 0.24f else 0.62f),
            0.34f to Color.White.copy(alpha = if (nightMode) 0.04f else 0.14f),
            0.76f to Color.Transparent,
            1.00f to tint.copy(alpha = if (nightMode) 0.22f else 0.16f)
        ),
        cornerRadius = cr
    )

    // 5. Directional Fresnel prismatic specular rim
    drawRoundRect(
        brush = Brush.linearGradient(
            0.00f to Color.White.copy(alpha = if (nightMode) 0.58f else 0.98f),
            0.46f to tint.copy(alpha = if (nightMode) 0.36f else 0.34f),
            1.00f to Color.White.copy(alpha = if (nightMode) 0.16f else 0.55f),
            start = Offset.Zero,
            end = Offset(w, h)
        ),
        cornerRadius = cr,
        style = Stroke(width = maxOf(w * 0.038f, 1.dp.toPx()))
    )
}

private fun DrawScope.drawAntigravityTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, Color(0xFF3B82F6), nightMode) {
        val pad = w * 0.20f
        val inner = w - pad * 2f
        val sc = inner / 96f
        translate(left = pad, top = pad) {
            scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
                clipPath(PocketBrandPaths.agyPath) {
                    drawRect(color = Color(0xFF3186FF), size = Size(96f, 96f))
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xFF00C968), Color(0xCC00B95C), Color.Transparent),
                            center = Offset(12f, 44f),
                            radius = 52f
                        ),
                        center = Offset(12f, 44f),
                        radius = 52f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xFFFFE645), Color(0xD8FBBC04), Color.Transparent),
                            center = Offset(36f, 18f),
                            radius = 46f
                        ),
                        center = Offset(36f, 18f),
                        radius = 46f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xFFFC4B47), Color(0xCCFC413D), Color.Transparent),
                            center = Offset(80f, 22f),
                            radius = 50f
                        ),
                        center = Offset(80f, 22f),
                        radius = 50f
                    )
                    drawCircle(
                        brush = Brush.radialGradient(
                            listOf(Color(0xFF3B8CFF), Color(0xDD4A95FF), Color.Transparent),
                            center = Offset(54f, 76f),
                            radius = 58f
                        ),
                        center = Offset(54f, 76f),
                        radius = 58f
                    )
                }
            }
        }
    }
}

private fun DrawScope.drawAiStudioTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, Color(0xFF6366F1), nightMode) {
        val cx = w * 0.5f; val cy = h * 0.5f; val r = w * 0.30f
        val star = Path().apply {
            addSculptedStarburst(cx = cx, cy = cy, rx = r, ry = r)
        }
        drawPath(
            path = star,
            brush = Brush.linearGradient(
                listOf(Color(0xFF38BDF8), Color(0xFF818CF8), Color(0xFF2DD4BF)),
                start = Offset(cx - r, cy - r),
                end = Offset(cx + r, cy + r)
            )
        )
    }
}

private fun DrawScope.drawCodexTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, if (nightMode) Color(0xFF93C5FD) else Color(0xFF334155), nightMode) {
        val pad = w * 0.21f
        val inner = w - pad * 2f
        val sc = inner / 24f
        translate(left = pad, top = pad) {
            scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
                drawPath(
                    path = PocketBrandPaths.codexPath,
                    color = if (nightMode) Color(0xFFF8FAFC) else Color(0xFF18202F)
                )
            }
        }
    }
}

private fun DrawScope.drawLumiCatTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, Color(0xFFE86A92), nightMode) {
        val strokeCol = if (nightMode) Color(0xFFFFF1F5) else Color(0xFF2B2228)
        val sc = w / 64f
        scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
            val st = Stroke(width = 3.2f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(PocketBrandPaths.lumiBodyPath, color = strokeCol, style = st)
            drawPath(PocketBrandPaths.lumiTailPath, color = strokeCol, style = st)
            drawPath(PocketBrandPaths.lumiPawPath, color = strokeCol, style = Stroke(width = 2.9f, cap = StrokeCap.Round))
        }
    }
}

private fun DrawScope.drawFridgeTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, Color(0xFF22C58B), nightMode) {
        drawMonolineFridgeGlyph(w, h, if (nightMode) Color(0xFF6EE7B7) else Color(0xFF147A5B))
    }
}

private fun DrawScope.drawProjectFolderTile(w: Float, h: Float, cr: CornerRadius, nightMode: Boolean) {
    drawLiquidGlassTileShell(w, h, cr, Color(0xFF3B82F6), nightMode) {
        val stroke = Stroke(width = w * 0.068f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val ink = if (nightMode) Color(0xFFDBEAFE) else Color(0xFF225294)
        drawRoundRect(
            color = ink,
            topLeft = Offset(w * 0.24f, h * 0.25f),
            size = Size(w * 0.52f, h * 0.50f),
            cornerRadius = CornerRadius(w * 0.12f, h * 0.12f),
            style = stroke
        )
        drawLine(ink, Offset(w * 0.36f, h * 0.43f), Offset(w * 0.64f, h * 0.43f), strokeWidth = w * 0.065f, cap = StrokeCap.Round)
        drawLine(ink, Offset(w * 0.36f, h * 0.58f), Offset(w * 0.54f, h * 0.58f), strokeWidth = w * 0.065f, cap = StrokeCap.Round)
    }
}

private fun DrawScope.drawMonolineFridgeGlyph(w: Float, h: Float, tint: Color) {
    val sw = w * 0.078f
    val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawRoundRect(
        color = tint.copy(alpha = 0.12f),
        topLeft = Offset(w * 0.26f, h * 0.15f),
        size = Size(w * 0.48f, h * 0.70f),
        cornerRadius = CornerRadius(w * 0.14f, h * 0.14f)
    )
    drawRoundRect(
        color = tint,
        topLeft = Offset(w * 0.26f, h * 0.15f),
        size = Size(w * 0.48f, h * 0.70f),
        cornerRadius = CornerRadius(w * 0.14f, h * 0.14f),
        style = stroke
    )
    drawLine(tint, Offset(w * 0.26f, h * 0.44f), Offset(w * 0.74f, h * 0.44f), strokeWidth = sw * 0.85f)
    drawLine(tint, Offset(w * 0.38f, h * 0.28f), Offset(w * 0.38f, h * 0.35f), strokeWidth = sw * 0.9f, cap = StrokeCap.Round)
    drawLine(tint, Offset(w * 0.38f, h * 0.54f), Offset(w * 0.38f, h * 0.68f), strokeWidth = sw * 0.9f, cap = StrokeCap.Round)
}

/**
 * Unboxed clean monoline mini-fridge glyph for the detached bottom-right glass orb.
 */
@Composable
fun MiniFridgeLineIcon(tint: Color, size: Dp = 22.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        drawMonolineFridgeGlyph(this.size.width, this.size.height, tint)
    }
}

/**
 * Unboxed minimalist full-body Lumi cat glyph for the top-right quick-jump glass orb.
 */
@Composable
fun LumiCatLineIcon(tint: Color, size: Dp = 21.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val sc = this.size.width / 64f
        scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
            val st = Stroke(width = 3.5f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(PocketBrandPaths.lumiBodyPath, color = tint, style = st)
            drawPath(PocketBrandPaths.lumiTailPath, color = tint, style = st)
            drawPath(PocketBrandPaths.lumiPawPath, color = tint, style = Stroke(width = 3.0f, cap = StrokeCap.Round))
        }
    }
}

@Composable
fun ProjectPerspectiveIcon(tint: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.11f
        drawRoundRect(
            color = tint,
            topLeft = Offset(w * 0.14f, h * 0.16f),
            size = Size(w * 0.72f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.18f, h * 0.18f),
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
        drawLine(tint, Offset(w * 0.33f, h * 0.40f), Offset(w * 0.67f, h * 0.40f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w * 0.33f, h * 0.60f), Offset(w * 0.54f, h * 0.60f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

@Composable
fun PlatformPerspectiveIcon(tint: Color, size: Dp = 16.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.105f
        val r = w * 0.34f
        drawCircle(color = tint, radius = r, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = sw))
        drawOval(
            color = tint,
            topLeft = Offset(w * 0.34f, h * 0.16f),
            size = Size(w * 0.32f, h * 0.68f),
            style = Stroke(width = sw * 0.88f)
        )
        drawLine(tint, Offset(w * 0.17f, h * 0.5f), Offset(w * 0.83f, h * 0.5f), strokeWidth = sw * 0.88f)
    }
}

@Composable
fun DayNightLineIcon(nightMode: Boolean, tint: Color, size: Dp = 18.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.105f
        if (nightMode) {
            val cx = w * 0.5f; val cy = h * 0.5f
            drawCircle(color = tint.copy(alpha = 0.22f), radius = w * 0.20f, center = Offset(cx, cy))
            drawCircle(color = tint, radius = w * 0.18f, center = Offset(cx, cy), style = Stroke(width = sw))
            for (i in 0 until 8) {
                val a = (i * Math.PI / 4.0)
                val r1 = w * 0.29f; val r2 = w * 0.41f
                drawLine(
                    color = tint,
                    start = Offset(cx + (cos(a) * r1).toFloat(), cy + (sin(a) * r1).toFloat()),
                    end = Offset(cx + (cos(a) * r2).toFloat(), cy + (sin(a) * r2).toFloat()),
                    strokeWidth = sw,
                    cap = StrokeCap.Round
                )
            }
        } else {
            val moon = PathParser().parsePathString("M18.2 14.5A6.8 6.8 0 0 1 9.5 5.8a6.8 6.8 0 1 0 8.7 8.7z").toPath()
            val sc = w / 24f
            scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
                drawPath(moon, color = tint.copy(alpha = 0.18f))
                drawPath(moon, color = tint, style = Stroke(width = 2.0f, cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

@Composable
fun PaletteDropIcon(tint: Color, size: Dp = 17.dp, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width; val h = this.size.height
        val sw = w * 0.10f
        drawCircle(color = tint.copy(alpha = 0.18f), radius = w * 0.34f, center = Offset(w * 0.5f, h * 0.5f))
        drawCircle(color = tint, radius = w * 0.34f, center = Offset(w * 0.5f, h * 0.5f), style = Stroke(width = sw))
        drawCircle(color = tint, radius = w * 0.13f, center = Offset(w * 0.5f, h * 0.5f))
    }
}

/**
 * Minimalist monoline notification bell icon matching DayNightLineIcon weight.
 * Renders a soft-filled active bell when enabled, or a muted bell with a clean diagonal slash when off.
 */
@Composable
fun NotificationBellLineIcon(
    enabled: Boolean,
    tint: Color,
    size: Dp = 17.dp,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val sc = w / 24f
        scale(scaleX = sc, scaleY = sc, pivot = Offset.Zero) {
            val bell = Path().apply {
                moveTo(18f, 15.6f)
                lineTo(18f, 10.2f)
                cubicTo(18f, 6.7f, 15.4f, 4.2f, 12f, 4.2f)
                cubicTo(8.6f, 4.2f, 6f, 6.7f, 6f, 10.2f)
                lineTo(6f, 15.6f)
                lineTo(4.2f, 17.6f)
                lineTo(19.8f, 17.6f)
                close()
            }
            if (enabled) {
                drawPath(bell, color = tint.copy(alpha = 0.16f))
            }
            val st = Stroke(width = 1.95f, cap = StrokeCap.Round, join = StrokeJoin.Round)
            drawPath(bell, color = tint, style = st)
            // Top crown
            drawLine(tint, Offset(12f, 2.5f), Offset(12f, 4.2f), strokeWidth = 1.95f, cap = StrokeCap.Round)
            // Bottom clapper
            drawArc(
                color = tint,
                startAngle = 15f,
                sweepAngle = 150f,
                useCenter = false,
                topLeft = Offset(9.6f, 18.2f),
                size = Size(4.8f, 3.2f),
                style = st
            )
            if (!enabled) {
                drawLine(
                    color = tint,
                    start = Offset(4.4f, 4.4f),
                    end = Offset(19.6f, 19.6f),
                    strokeWidth = 2.0f,
                    cap = StrokeCap.Round
                )
            }
        }
    }
}
