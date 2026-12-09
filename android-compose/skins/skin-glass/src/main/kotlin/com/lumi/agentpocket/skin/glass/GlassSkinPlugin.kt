package com.lumi.agentpocket.skin.glass

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

public object GlassUiSurfaceProvider : UiSurfaceProvider {
    override val skinId: String = GlassSkinManifest.SKIN_ID
    override val supportsLiveBackdrop: Boolean = true

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        resolveGlassUiSkinTokens(night = night, palette = palette)

    @Composable
    override fun Modifier.floatingBarSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier {
        val core = glassPanelCore(night = tokens.night, tint = tokens.colors.accent)
        val rimBrush = if (focused) {
            Brush.verticalGradient(
                listOf(
                    tokens.colors.accent.copy(alpha = if (tokens.night) 0.85f else 0.78f),
                    tokens.colors.accent.copy(alpha = if (tokens.night) 0.42f else 0.36f),
                ),
            )
        } else {
            glassSpecularBorder(night = tokens.night)
        }
        return this
            .clip(tokens.shapes.island)
            .background(core)
            .border(
                width = if (focused) 1.25.dp else 0.75.dp,
                brush = rimBrush,
                shape = tokens.shapes.island,
            )
    }

    @Composable
    override fun Modifier.floatingIslandSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
        backdropRole: UiBackdropRole,
    ): Modifier {
        if (backdropRole == UiBackdropRole.EXCLUDE) {
            val recipe = GlassMaterialSource.resolve(night = tokens.night, palette = tokens.palette)
            val denseBase = if (tokens.night) {
                recipe.bodyMid.copy(alpha = 0.98f)
            } else {
                recipe.bodyTop.copy(alpha = 0.98f)
            }
            val core = if (tokens.night) {
                denseBase
            } else {
                tokens.colors.accent.copy(alpha = 0.05f).compositeOver(denseBase)
            }
            return this
                .clip(tokens.shapes.island)
                .background(core)
                .border(
                    width = if (focused) 1.25.dp else 0.75.dp,
                    brush = if (focused) {
                        Brush.verticalGradient(
                            listOf(
                                tokens.colors.accent.copy(alpha = 0.80f),
                                tokens.colors.accent.copy(alpha = 0.36f),
                            ),
                        )
                    } else {
                        glassSpecularBorder(night = tokens.night)
                    },
                    shape = tokens.shapes.island,
                )
        }
        return floatingBarSurface(tokens = tokens, focused = focused)
    }

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier {
        val resolvedTint = if (tint == Color.Unspecified) tokens.colors.accent else tint
        val core = glassPanelCore(night = tokens.night, tint = resolvedTint)
        val borderBrush = Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = if (tokens.night) 0.34f else 0.94f),
                resolvedTint.copy(alpha = if (tokens.night) 0.30f else 0.28f),
            ),
        )
        return this
            .skinExteriorDropShadow(
                shape = shape,
                blurDp = if (tokens.night) 10.dp else 10.dp,
                offsetYDp = 3.dp,
                color = if (tokens.night) Color.Black.copy(alpha = 0.36f) else Color(0xFF0A244D).copy(alpha = 0.12f),
            )
            .clip(shape)
            .background(core)
            .border(width = 0.85.dp, brush = borderBrush, shape = shape)
    }

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
    ): Modifier {
        val fill = if (accentEdge != null && accentEdge != Color.Unspecified) {
            accentEdge.copy(alpha = if (tokens.night) 0.08f else 0.06f).compositeOver(tokens.colors.cardBg)
        } else {
            tokens.colors.cardBg
        }
        val shadowed = if (elevated) {
            this.skinExteriorDropShadow(
                shape = tokens.shapes.card,
                blurDp = if (tokens.night) 10.dp else 10.dp,
                offsetYDp = 3.dp,
                color = if (tokens.night) Color.Black.copy(alpha = 0.34f) else Color(0xFF0A244D).copy(alpha = 0.10f),
            )
        } else {
            this
        }
        val clipped = shadowed
            .clip(tokens.shapes.card)
            .background(fill)
        return if (accentEdge != null && accentEdge != Color.Unspecified) {
            clipped.border(
                width = 0.9.dp,
                color = accentEdge.copy(alpha = if (tokens.night) 0.48f else 0.56f),
                shape = tokens.shapes.card,
            )
        } else {
            clipped.border(
                width = 0.75.dp,
                brush = glassSpecularBorder(night = tokens.night),
                shape = tokens.shapes.card,
            )
        }
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier {
        val resolvedTint = if (tint == Color.Unspecified) tokens.colors.accent else tint
        return if (selected) {
            this
                .clip(tokens.shapes.chip)
                .background(resolvedTint.copy(alpha = if (tokens.night) 0.24f else 0.16f))
                .border(
                    width = 1.dp,
                    color = resolvedTint.copy(alpha = if (tokens.night) 0.62f else 0.56f),
                    shape = tokens.shapes.chip,
                )
        } else {
            this
                .clip(tokens.shapes.chip)
                .background(tokens.colors.pillIdleBg)
                .border(
                    width = 0.75.dp,
                    brush = glassSpecularBorder(night = tokens.night),
                    shape = tokens.shapes.chip,
                )
        }
    }

    @Composable
    override fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier {
        val emphasized = active || danger
        val accent = if (danger) tokens.colors.danger else tokens.colors.accent
        val fill = when {
            danger -> tokens.colors.danger.copy(alpha = if (tokens.night) 0.30f else 0.20f)
            active -> tokens.colors.accent.copy(alpha = if (tokens.night) 0.30f else 0.20f)
            else -> tokens.colors.pillIdleBg
        }
        val rim = if (emphasized) {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (tokens.night) 0.40f else 0.85f),
                    accent.copy(alpha = if (tokens.night) 0.55f else 0.45f),
                ),
            )
        } else {
            glassSpecularBorder(night = tokens.night)
        }
        return this
            .clip(tokens.shapes.control)
            .background(fill)
            .border(width = if (emphasized) 1.dp else 0.75.dp, brush = rim, shape = tokens.shapes.control)
    }

    @Composable
    override fun ChromeDivider(tokens: UiSkinTokens) {
        HorizontalDivider(
            thickness = 0.5.dp,
            color = tokens.colors.divider.copy(alpha = if (tokens.night) 0.24f else 0.45f),
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        val sheetShape = RoundedCornerShape(
            topStart = tokens.shapes.sheetTopCorner,
            topEnd = tokens.shapes.sheetTopCorner,
        )
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            shape = sheetShape,
            containerColor = glassSheetColor(night = tokens.night, palette = tokens.palette),
            contentColor = tokens.colors.inkPrimary,
            content = content,
        )
    }

    private fun glassPanelCore(night: Boolean, tint: Color): Color {
        val recipe = GlassMaterialSource.resolve(night = night)
        return if (night) {
            recipe.floatingIslandCore
        } else {
            tint.copy(alpha = 0.05f).compositeOver(recipe.floatingIslandCore)
        }
    }

    private fun glassSpecularBorder(night: Boolean): Brush {
        val rim = GlassMaterialSource.resolve(night = night).rimColor
        return Brush.verticalGradient(
            listOf(
                rim.copy(alpha = if (night) 0.28f else 0.92f),
                rim.copy(alpha = if (night) 0.10f else 0.42f),
            ),
        )
    }

    private fun Modifier.skinExteriorDropShadow(
        shape: Shape,
        blurDp: Dp,
        offsetYDp: Dp,
        color: Color,
    ): Modifier {
        if (blurDp <= 0.dp || color.alpha <= 0.005f) return this
        return this.drawWithCache {
            val shadowOutline = shape.createOutline(size, layoutDirection, this)
            val clipOutPath = Path().apply { addOutline(shadowOutline) }
            val blurPx = blurDp.toPx().coerceAtLeast(1f)
            val offsetYPx = offsetYDp.toPx()
            val shadowArgb = color.toArgb()
            val shadowPaint = Paint().apply {
                asFrameworkPaint().apply {
                    isAntiAlias = true
                    this.color = android.graphics.Color.TRANSPARENT
                    setShadowLayer(blurPx, 0f, offsetYPx, shadowArgb)
                }
            }
            onDrawBehind {
                clipPath(clipOutPath, clipOp = ClipOp.Difference) {
                    drawIntoCanvas { canvas ->
                        canvas.drawPath(clipOutPath, shadowPaint)
                    }
                }
            }
        }
    }
}

public object GlassSkinPlugin : UiSkinPlugin {
    override val meta: UiSkinMeta
        get() = GlassSkinManifest.resolvedMeta()
    override val surfaceProvider: UiSurfaceProvider = GlassUiSurfaceProvider
}
