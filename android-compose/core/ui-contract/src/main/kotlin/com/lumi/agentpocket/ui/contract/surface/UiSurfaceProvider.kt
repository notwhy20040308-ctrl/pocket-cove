package com.lumi.agentpocket.ui.contract.surface

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Four-tier semantic surface role contract (P-2ON).
 * Business widgets pick ONLY one of these four roles — skins own all glass blur, bevel,
 * paper grain, elevation, and border complexity internally.
 */
public enum class UiSurfaceRole {
    CHROME,
    CARD,
    INSET,
    MODAL,
}

/**
 * Neutral backdrop sampling intent declared by shared components.
 * Concrete optical backdrop capture / Kyant types remain strictly inside optical skin modules.
 */
public enum class UiBackdropRole {
    SOURCE,
    CONSUMER,
    EXCLUDE,
}

@Stable
public interface UiSurfaceProvider {
    public val skinId: String
    public val supportsLiveBackdrop: Boolean

    public fun resolveTokens(night: Boolean, palette: String): UiSkinTokens

    @Composable
    public fun Modifier.floatingBarSurface(
        tokens: UiSkinTokens,
        focused: Boolean = false,
    ): Modifier

    // NOTE (Kotlin 2.x Compose Compiler cross-module contract):
    // Interface `@Composable` methods that carry BOTH a default body AND default parameter values
    // generate split JVM signatures (N-param default body vs (N+1)-param `$default` bridge), causing
    // cross-module `override` implementations to be bypassed and stripped by R8.
    // Therefore, every default-body `@Composable` method on this interface MUST declare explicit
    // parameters without `= defaultValue`.

    @Composable
    public fun Modifier.floatingIslandSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
        backdropRole: UiBackdropRole,
    ): Modifier = floatingBarSurface(tokens = tokens, focused = focused)

    @Composable
    public fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
        tint: Color = tokens.colors.accent,
        shape: Shape = tokens.shapes.chip,
    ): Modifier

    @Composable
    public fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean = false,
        accentEdge: Color? = null,
    ): Modifier

    @Composable
    public fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
    ): Modifier = if (shape == tokens.shapes.card) {
        this.cardSurface(
            tokens = tokens,
            elevated = elevated,
            accentEdge = accentEdge,
        )
    } else {
        this.clip(shape).cardSurface(
            tokens = tokens,
            elevated = elevated,
            accentEdge = accentEdge,
        )
    }

    @Composable
    public fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color = tokens.colors.accent,
        selected: Boolean = false,
    ): Modifier

    @Composable
    public fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean = false,
        danger: Boolean = false,
    ): Modifier

    @Composable
    public fun ChromeDivider(tokens: UiSkinTokens) {
        HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
    }

    @Composable
    public fun ScreenBackdrop(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.colors.canvasBg),
        ) {
            content()
        }
    }

    @Composable
    public fun Modifier.sheetBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this
        .clip(shape)
        .background(tokens.colors.modalBg)
        .border(0.75.dp, tokens.colors.divider, shape)

    @Composable
    public fun Modifier.groupedContainerSurface(
        tokens: UiSkinTokens,
        cornerDp: Dp,
    ): Modifier = this.cardSurface(
        tokens = tokens,
        elevated = false,
        accentEdge = null,
        shape = if (cornerDp != Dp.Unspecified) RoundedCornerShape(cornerDp) else tokens.shapes.card,
    )

    @Composable
    public fun Modifier.menuOverlaySurface(
        tokens: UiSkinTokens,
        shape: Shape,
    ): Modifier = this.floatingOverlaySurface(
        tokens = tokens,
        tint = tokens.colors.accent,
        shape = shape,
    )

    @Composable
    public fun Modifier.inputFieldSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier = this
        .clip(tokens.shapes.input)
        .background(tokens.colors.insetBg)
        .border(
            width = if (focused) 1.25.dp else 0.75.dp,
            color = if (focused) tokens.colors.accent else tokens.colors.divider,
            shape = tokens.shapes.input,
        )

    @Composable
    public fun Modifier.controlPillSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier = this
        .clip(shape)
        .background(if (active && tint != Color.Unspecified) tokens.colors.softTint(tint, strong = true) else tokens.colors.insetBg)
        .border(
            width = if (active) 1.dp else 0.75.dp,
            color = if (active && tint != Color.Unspecified) tint.copy(alpha = 0.45f) else tokens.colors.divider,
            shape = shape,
        )

    @Composable
    public fun Modifier.dialogBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this.sheetBackdropSurface(
        tokens = tokens,
        shape = shape,
        hasWindowBlur = hasWindowBlur,
    )

    @Composable
    public fun Modifier.codeBlockSurface(
        tokens: UiSkinTokens,
        shape: Shape,
    ): Modifier = this
        .clip(shape)
        .background(tokens.colors.insetBg)
        .border(0.75.dp, tokens.colors.divider, shape)

    @Composable
    public fun Modifier.tintedBadgeSurface(
        tokens: UiSkinTokens,
        tone: Color,
        selected: Boolean,
        shape: Shape,
    ): Modifier = this
        .clip(shape)
        .background(tokens.colors.softTint(tone, strong = selected))
        .border(
            width = if (selected) 1.dp else 0.75.dp,
            color = tone.copy(alpha = if (selected) 0.45f else 0.24f),
            shape = shape,
        )

    @Composable
    public fun Modifier.surfaceRole(
        role: UiSurfaceRole,
        tokens: UiSkinTokens,
        shape: Shape?,
        tint: Color,
        active: Boolean,
    ): Modifier = when (role) {
        UiSurfaceRole.CHROME -> this.floatingOverlaySurface(
            tokens = tokens,
            tint = if (tint != Color.Unspecified) tint else tokens.colors.accent,
            shape = shape ?: tokens.shapes.island,
        )
        UiSurfaceRole.CARD -> this.cardSurface(
            tokens = tokens,
            elevated = active,
            accentEdge = if (active && tint != Color.Unspecified) tint else null,
            shape = shape ?: tokens.shapes.card,
        )
        UiSurfaceRole.INSET -> if (tint != Color.Unspecified) {
            this.tintedBadgeSurface(
                tokens = tokens,
                tone = tint,
                selected = active,
                shape = shape ?: tokens.shapes.input,
            )
        } else {
            this.codeBlockSurface(
                tokens = tokens,
                shape = shape ?: tokens.shapes.input,
            )
        }
        UiSurfaceRole.MODAL -> this.sheetBackdropSurface(
            tokens = tokens,
            shape = shape ?: tokens.shapes.dialog,
            hasWindowBlur = false,
        )
    }

    @Composable
    public fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    )
}

public object FallbackUiSurfaceProvider : UiSurfaceProvider {
    override val skinId: String = "default"
    override val supportsLiveBackdrop: Boolean = false

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        com.lumi.agentpocket.ui.contract.tokens.FallbackUiSkinTokens.copy(night = night, palette = palette)

    @Composable
    override fun Modifier.floatingBarSurface(tokens: UiSkinTokens, focused: Boolean): Modifier =
        this.clip(tokens.shapes.island)
            .background(tokens.colors.cardBg)
            .border(1.dp, if (focused) tokens.colors.accent else tokens.colors.divider, tokens.shapes.island)

    @Composable
    override fun Modifier.floatingOverlaySurface(tokens: UiSkinTokens, tint: Color, shape: Shape): Modifier =
        this.clip(shape)
            .background(tokens.colors.cardBg)
            .border(0.75.dp, tint.copy(alpha = 0.32f), shape)

    @Composable
    override fun Modifier.cardSurface(tokens: UiSkinTokens, elevated: Boolean, accentEdge: Color?): Modifier =
        cardSurface(
            tokens = tokens,
            elevated = elevated,
            accentEdge = accentEdge,
            shape = tokens.shapes.card,
        )

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
    ): Modifier = this.clip(shape)
        .background(tokens.colors.cardBg)
        .border(0.75.dp, accentEdge ?: tokens.colors.divider, shape)

    @Composable
    override fun Modifier.chipSurface(tokens: UiSkinTokens, tint: Color, selected: Boolean): Modifier =
        this.clip(tokens.shapes.chip)
            .background(if (selected) tint.copy(alpha = 0.18f) else tokens.colors.pillIdleBg)
            .border(0.75.dp, if (selected) tint else tokens.colors.divider, tokens.shapes.chip)

    @Composable
    override fun Modifier.toolbarButtonSurface(tokens: UiSkinTokens, active: Boolean, danger: Boolean): Modifier {
        val fill = when {
            danger -> tokens.colors.danger.copy(alpha = 0.16f)
            active -> tokens.colors.accent.copy(alpha = 0.16f)
            else -> tokens.colors.pillIdleBg
        }
        return this.clip(tokens.shapes.control).background(fill)
    }

    @Composable
    override fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        androidx.compose.foundation.layout.Column(
            modifier = Modifier.background(tokens.colors.modalBg),
            content = content,
        )
    }
}

public val LocalUiSurfaceProvider = staticCompositionLocalOf<UiSurfaceProvider> { FallbackUiSurfaceProvider }
