package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetChromeSpec
import com.lumi.agentpocket.ui.contract.surface.UiBackdropRole
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

public object PaperUiSurfaceProvider : UiSurfaceProvider {
    override val skinId: String = PaperSkinManifest.SKIN_ID
    override val supportsLiveBackdrop: Boolean = false

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens =
        resolvePaperUiSkinTokens(night = night, palette = palette)

    @Composable
    override fun ScreenBackdrop(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            JournalBackdrop(night = tokens.night, modifier = Modifier.fillMaxSize())
            content()
        }
    }

    @Composable
    override fun TopScrollEdge(
        tokens: UiSkinTokens,
        statusTopDp: Dp,
        compact: Boolean,
        applyStatusFadeMask: Boolean,
    ) {
        if (!applyStatusFadeMask) return
        val feather = remember(tokens.night) {
            val page = PaperMaterialSource.resolve(tokens.night).page
            Brush.verticalGradient(
                0.00f to page,
                0.65f to page,
                0.85f to page.copy(alpha = 0.45f),
                1.00f to Color.Transparent,
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(statusTopDp + 28.dp)
                .background(feather),
        )
    }

    @Composable
    override fun BottomScrollEdge(
        tokens: UiSkinTokens,
        baseHeightDp: Dp,
        compact: Boolean,
    ) {
    }

    @Composable
    override fun Modifier.chromeBarSurface(
        tokens: UiSkinTokens,
        topBar: Boolean,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier = this.journalFolio(
        night = tokens.night,
        topBar = topBar,
        level = edgeLevel,
    )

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
    override fun Modifier.inputFieldSurface(
        tokens: UiSkinTokens,
        focused: Boolean,
    ): Modifier = this
        .clip(tokens.shapes.input)
        .background(if (tokens.night) Color(0xFF1D222B) else Color(0xFFFFFEFA))
        .border(
            width = if (focused) 1.5.dp else 1.05.dp,
            color = if (focused) {
                tokens.colors.accent
            } else {
                tokens.colors.inkSecondary.copy(alpha = if (tokens.night) 0.38f else 0.30f)
            },
            shape = tokens.shapes.input,
        )

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: UiSkinTokens,
        tint: Color,
        shape: Shape,
    ): Modifier = this.journalCard(
        night = tokens.night,
        cornerRadius = 6.dp,
        note = false,
        accentEdge = tint.takeIf { it != Color.Unspecified },
        stackedShadow = true,
        customShape = shape,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
    ): Modifier = cardSurfaceWithNote(
        tokens = tokens,
        elevated = elevated,
        accentEdge = accentEdge,
        shape = tokens.shapes.card,
        note = false,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
    ): Modifier = cardSurfaceWithNote(
        tokens = tokens,
        elevated = elevated,
        accentEdge = accentEdge,
        shape = shape,
        note = false,
    )

    @Composable
    override fun Modifier.cardSurfaceWithNote(
        tokens: UiSkinTokens,
        elevated: Boolean,
        accentEdge: Color?,
        shape: Shape,
        note: Boolean,
    ): Modifier = if (note && !elevated && shape == tokens.shapes.card) {
        this.journalStickyNote(
            night = tokens.night,
            accent = accentEdge ?: tokens.colors.sealAccent,
            highlighted = accentEdge != null,
        )
    } else {
        this.journalCard(
            night = tokens.night,
            cornerRadius = 6.dp,
            note = note,
            accentEdge = accentEdge,
            stackedShadow = elevated,
            customShape = shape,
        )
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier = this.journalStamp(
        night = tokens.night,
        tint = if (tint != Color.Unspecified) tint else tokens.colors.accent,
        selected = selected,
        cornerRadius = 5.dp,
    )

    @Composable
    override fun Modifier.chipSurfaceWithRadius(
        tokens: UiSkinTokens,
        tint: Color,
        selected: Boolean,
        cornerRadius: Dp,
    ): Modifier = this.journalStamp(
        night = tokens.night,
        tint = if (tint != Color.Unspecified) tint else tokens.colors.accent,
        selected = selected,
        cornerRadius = cornerRadius,
    )

    @Composable
    override fun Modifier.messageSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
    ): Modifier = this.journalEntry(
        night = tokens.night,
        user = isUser,
        highlighted = highlighted,
    )

    @Composable
    override fun Modifier.toolbarButtonSurface(
        tokens: UiSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier = when {
        danger -> this.journalStamp(
            night = tokens.night,
            tint = tokens.colors.danger,
            selected = true,
            cornerRadius = 6.dp,
        )
        active -> this.journalStamp(
            night = tokens.night,
            tint = tokens.colors.accent,
            selected = true,
            cornerRadius = 6.dp,
        )
        else -> this.journalIconButton(night = tokens.night, cornerRadius = 6.dp)
    }

    @Composable
    override fun ChromeDivider(tokens: UiSkinTokens) {
        JournalEditorialRule(night = tokens.night)
    }

    @Composable
    override fun Modifier.sheetBackdropSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this
        .clip(shape)
        .background(tokens.colors.canvasBg)
        .journalPaperGrain(tokens.night)
        .border(1.dp, tokens.colors.divider, shape)

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: UiSkinTokens,
        cornerDp: Dp,
    ): Modifier = this.journalCard(
        night = tokens.night,
        cornerRadius = if (cornerDp != Dp.Unspecified) cornerDp else 8.dp,
        note = false,
        accentEdge = null,
        stackedShadow = true,
        customShape = if (cornerDp != Dp.Unspecified) RoundedCornerShape(cornerDp) else tokens.shapes.card,
    )

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: UiSkinTokens,
        shape: Shape,
    ): Modifier = this.journalCard(
        night = tokens.night,
        cornerRadius = 8.dp,
        note = false,
        accentEdge = null,
        stackedShadow = true,
        customShape = shape,
    )

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier = if (active) {
        this
            .clip(shape)
            .journalStamp(
                night = tokens.night,
                tint = if (tint != Color.Unspecified) tint else tokens.colors.accent,
                selected = true,
                cornerRadius = 6.dp,
            )
    } else {
        this
            .clip(shape)
            .journalIconButton(
                night = tokens.night,
                cornerRadius = 6.dp,
            )
    }

    override fun resolveSheetChromeSpec(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
    ): UiSheetChromeSpec = UiSheetChromeSpec(
        scrimColor = Color(0xFF14110E),
        maxScrimAlpha = if (tokens.night) 0.62f else 0.34f,
        defaultTopCorner = 14.dp,
        supportsPadFloatingCard = false,
        preferOverlayPortal = false,
        topInsetPadding = 14.dp,
    )

    override fun resolveSheetShape(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        cornerRadius: Dp,
        isPadFloatingCard: Boolean,
    ): Shape = RoundedCornerShape(
        topStart = 14.dp,
        topEnd = 14.dp,
    )

    @Composable
    override fun canUseSheetOverlayPortal(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
    ): Boolean = false

    @Composable
    override fun Modifier.sheetSurface(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        shape: Shape,
        restingRootPosition: (() -> Offset?)?,
    ): Modifier {
        val paperStock = PaperMaterialSource.resolve(tokens.night)
        val bg = if (spec.containerColor != Color.Unspecified) spec.containerColor else paperStock.page
        return this
            .clip(shape)
            .background(bg)
            .drawBehind {
                PaperTextureCache.baseBrush(tokens.night)?.let { drawRect(brush = it) }
            }
            .border(1.dp, paperStock.rule, shape)
    }

    @Composable
    override fun SheetHeaderDecoration(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
        isPadFloatingCard: Boolean,
        handleModifier: Modifier,
    ) {
        val paperStock = PaperMaterialSource.resolve(tokens.night)
        val stampAccent = paperStock.stamp(tokens.palette)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .background(stampAccent.copy(alpha = if (tokens.night) 0.72f else 0.85f)),
        )
        Box(
            modifier = handleModifier
                .fillMaxWidth()
                .height(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Box(
                modifier = Modifier
                    .width(40.dp)
                    .height(3.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(paperStock.ruleStrong),
            )
        }
    }

    @Composable
    override fun SheetCloseButton(
        tokens: UiSkinTokens,
        contentDescription: String,
        onClick: () -> Unit,
    ) {
        Box(
            modifier = Modifier
                .size(30.dp)
                .clip(RoundedCornerShape(6.dp))
                .journalIconButton(tokens.night, cornerRadius = 6.dp)
                .semantics { this.contentDescription = contentDescription }
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = PaperMaterialSource.resolve(tokens.night).ink,
                modifier = Modifier.size(15.dp),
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
