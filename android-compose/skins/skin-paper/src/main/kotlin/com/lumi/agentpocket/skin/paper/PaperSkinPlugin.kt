package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

public object PaperUiSurfaceProvider : UiSurfaceProvider {
    override val skinId: String = PaperSkinManifest.SKIN_ID
    override val supportsLiveBackdrop: Boolean = false

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        resolvePaperUiSkinTokens(night = night, palette = palette)

    @Composable
    override fun Modifier.floatingBarSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier {
        val ruleColor = if (focused) tokens.colors.accent else tokens.colors.divider
        return this
            .background(tokens.colors.badgeBacking)
            .drawBehind {
                val stroke = (if (focused) 1.5.dp else 1.dp).toPx()
                drawRect(
                    color = ruleColor,
                    topLeft = Offset(0f, size.height - stroke),
                    size = Size(size.width, stroke),
                )
            }
    }

    @Composable
    override fun Modifier.floatingIslandSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
        backdropRole: UiBackdropRole,
    ): Modifier = floatingBarSurface(tokens = tokens, focused = focused)

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier {
        val edgeColor = if (tint != Color.Unspecified) tint else tokens.colors.divider
        return this
            .drawBehind {
                translate(top = 1.dp.toPx()) {
                    drawOutline(
                        outline = shape.createOutline(size, layoutDirection, this),
                        color = PaperPalette.shadow(tokens.night),
                    )
                }
            }
            .clip(shape)
            .background(tokens.colors.cardBg)
            .drawBehind {
                drawRect(
                    color = PaperPalette.cutLight(tokens.night),
                    size = Size(size.width, 0.5.dp.toPx().coerceAtLeast(1f)),
                )
            }
            .border(width = 1.dp, color = edgeColor, shape = shape)
    }

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
    ): Modifier {
        val shape = tokens.shapes.card
        val withShadow = if (elevated) {
            this.drawBehind {
                translate(top = 1.dp.toPx()) {
                    drawOutline(
                        outline = shape.createOutline(size, layoutDirection, this),
                        color = PaperPalette.shadow(tokens.night),
                    )
                }
            }
        } else {
            this
        }
        val base = withShadow
            .clip(shape)
            .background(tokens.colors.cardBg)
            .drawBehind {
                drawRect(
                    color = PaperPalette.cutLight(tokens.night),
                    size = Size(size.width, 0.5.dp.toPx().coerceAtLeast(1f)),
                )
            }
        return if (accentEdge != null && accentEdge != Color.Unspecified) {
            base.border(width = 1.dp, color = accentEdge, shape = shape)
        } else {
            base.border(width = 0.75.dp, color = tokens.colors.divider, shape = shape)
        }
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier {
        val resolvedTint = if (tint == Color.Unspecified) tokens.colors.accent else tint
        val bg = if (selected) {
            resolvedTint.copy(alpha = if (tokens.night) 0.09f else 0.055f)
        } else {
            tokens.colors.cardBg
        }
        val edge = if (selected) resolvedTint else tokens.colors.divider
        return this
            .background(bg, tokens.shapes.chip)
            .border(
                width = if (selected) 1.3.dp else 0.9.dp,
                color = edge,
                shape = tokens.shapes.chip,
            )
    }

    @Composable
    override fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier = when {
        danger -> this
            .background(
                tokens.colors.danger.copy(alpha = if (tokens.night) 0.09f else 0.055f),
                tokens.shapes.control,
            )
            .border(1.3.dp, tokens.colors.danger, tokens.shapes.control)
        active -> this
            .background(
                tokens.colors.accent.copy(alpha = if (tokens.night) 0.09f else 0.055f),
                tokens.shapes.control,
            )
            .border(1.3.dp, tokens.colors.accent, tokens.shapes.control)
        else -> this
            .background(tokens.colors.cardBg, tokens.shapes.control)
            .border(1.dp, tokens.colors.divider, tokens.shapes.control)
    }

    @Composable
    override fun ChromeDivider(tokens: UiSkinTokens) {
        val pixel = with(LocalDensity.current) { 1.toDp() }
        Column(modifier = Modifier.fillMaxWidth()) {
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(PaperPalette.ruleStrong(tokens.night)),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Spacer(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(pixel)
                    .background(tokens.colors.divider),
            )
        }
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
            containerColor = tokens.colors.modalBg,
            contentColor = tokens.colors.inkPrimary,
            content = content,
        )
    }
}

public object PaperSkinPlugin : UiSkinPlugin {
    override val meta: UiSkinMeta = PaperSkinManifest.meta
    override val surfaceProvider: UiSurfaceProvider = PaperUiSurfaceProvider
}
