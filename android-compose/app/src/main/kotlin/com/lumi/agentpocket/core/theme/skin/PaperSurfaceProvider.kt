package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal object PaperSurfaceProvider : PocketSurfaceProvider {
    override val skinId: String = "paper_journal"
    override val isPaper: Boolean = true
    override val supportsLiveBackdrop: Boolean = false

    override fun resolveTokens(night: Boolean, palette: String): PocketSkinTokens =
        resolvePaperSkinTokens(night = night, palette = palette)

    @Composable
    override fun ScreenBackdrop(
        night: Boolean,
        palette: String,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            JournalBackdrop(night = night, modifier = Modifier.fillMaxSize())
            content()
        }
    }

    @Composable
    override fun TopScrollEdge(
        statusTopDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
        applyStatusFadeMask: Boolean,
    ) {
        if (!applyStatusFadeMask) return
        val feather = remember(night) {
            val page = JournalPaper.page(night)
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
        baseHeightDp: Dp,
        compact: Boolean,
        night: Boolean,
        palette: String,
    ) = Unit

    override fun Modifier.statusFadeMask(statusTopDp: Dp, enabled: Boolean): Modifier = this

    @Composable
    override fun Modifier.topChromeSurface(
        tokens: PocketSkinTokens,
        edgeLevel: () -> Int,
    ): Modifier = this.journalFolio(
        night = tokens.night,
        topBar = true,
        level = edgeLevel,
    )

    @Composable
    override fun Modifier.composerChromeSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
        edgeLevel: () -> Int,
    ): Modifier = this.journalFolio(
        night = tokens.night,
        topBar = false,
        level = edgeLevel,
    )

    @Composable
    override fun Modifier.composerInputSurface(
        tokens: PocketSkinTokens,
        focused: Boolean,
    ): Modifier = this
        .clip(tokens.inputShape)
        .background(if (tokens.night) Color(0xFF1D222B) else Color(0xFFFFFEFA))
        .border(
            width = if (focused) 1.5.dp else 1.05.dp,
            color = if (focused) tokens.accent else tokens.inkSecondary.copy(alpha = if (tokens.night) 0.38f else 0.30f),
            shape = tokens.inputShape,
        )

    @Composable
    override fun ChromeDivider(tokens: PocketSkinTokens) {
        JournalEditorialRule(night = tokens.night)
    }

    @Composable
    override fun Modifier.toolbarIconSurface(
        tokens: PocketSkinTokens,
        active: Boolean,
        danger: Boolean,
    ): Modifier = when {
        danger -> this.journalStamp(
            night = tokens.night,
            tint = JournalPaper.vermilion(tokens.night),
            selected = true,
            cornerRadius = 6.dp,
        )
        active -> this.journalStamp(
            night = tokens.night,
            tint = tokens.accent,
            selected = true,
            cornerRadius = 6.dp,
        )
        else -> this.journalIconButton(night = tokens.night, cornerRadius = 6.dp)
    }

    @Composable
    override fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean,
        accentEdge: Color?,
        stackedShadow: Boolean,
    ): Modifier = cardSurface(
        tokens = tokens,
        note = note,
        accentEdge = accentEdge,
        stackedShadow = stackedShadow,
        shape = tokens.cardShape,
    )

    @Composable
    override fun Modifier.cardSurface(
        tokens: PocketSkinTokens,
        note: Boolean,
        accentEdge: Color?,
        stackedShadow: Boolean,
        shape: Shape,
    ): Modifier = if (note && !stackedShadow && shape == tokens.cardShape) {
        this.journalStickyNote(
            night = tokens.night,
            accent = accentEdge ?: JournalPaper.margin(tokens.night),
            highlighted = accentEdge != null,
        )
    } else {
        this.journalCard(
            night = tokens.night,
            cornerRadius = 6.dp,
            note = note,
            accentEdge = accentEdge,
            stackedShadow = stackedShadow,
            customShape = shape,
        )
    }

    @Composable
    override fun Modifier.chipSurface(
        tokens: PocketSkinTokens,
        tint: Color,
        selected: Boolean,
    ): Modifier = this.journalStamp(
        night = tokens.night,
        tint = tint,
        selected = selected,
        cornerRadius = 5.dp,
    )

    @Composable
    override fun Modifier.messageSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        isUser: Boolean,
        highlighted: Boolean,
        bubbleStyle: ChatPackBubbleStyle?,
        packInk: Color?,
    ): Modifier {
        if (packInk != null) {
            return if (highlighted) this.border(0.75.dp, packInk.copy(alpha = 0.7f), shape) else this
        }
        return when (bubbleStyle) {
            ChatPackBubbleStyle.MinimalFlat -> if (isUser || highlighted) {
                this.background(
                    tokens.accent.copy(alpha = if (highlighted) 0.19f else 0.10f),
                    RoundedCornerShape(6.dp),
                )
            } else {
                this
            }
            ChatPackBubbleStyle.PaperNote, null -> this.journalEntry(
                night = tokens.night,
                user = isUser,
                highlighted = highlighted,
            )
            ChatPackBubbleStyle.GlassIsland -> {
                val stock = if (isUser || highlighted) {
                    JournalPaper.note(tokens.night)
                } else {
                    JournalPaper.page(tokens.night)
                }
                this.background(stock, shape)
                    .border(0.5.dp, JournalPaper.rule(tokens.night), shape)
            }
        }
    }

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
        tint: Color,
    ): Modifier = floatingOverlaySurface(tokens = tokens, tint = tint, shape = tokens.chipShape)

    @Composable
    override fun Modifier.floatingOverlaySurface(
        tokens: PocketSkinTokens,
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
    override fun Modifier.sheetBackdropSurface(
        tokens: PocketSkinTokens,
        shape: Shape,
        hasWindowBlur: Boolean,
    ): Modifier = this
        .clip(shape)
        .background(JournalPaper.page(tokens.night))
        .journalPaperGrain(tokens.night)
        .border(1.dp, tokens.divider, shape)

    @Composable
    override fun Modifier.groupedContainerSurface(
        tokens: PocketSkinTokens,
        cornerDp: Dp,
    ): Modifier = this.journalCard(
        night = tokens.night,
        cornerRadius = if (cornerDp != Dp.Unspecified) cornerDp else 8.dp,
        note = false,
        accentEdge = null,
        stackedShadow = true,
        customShape = if (cornerDp != Dp.Unspecified) RoundedCornerShape(cornerDp) else tokens.cardShape,
    )

    @Composable
    override fun Modifier.menuOverlaySurface(
        tokens: PocketSkinTokens,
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
        tokens: PocketSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier = if (active) {
        this
            .clip(shape)
            .journalStamp(
                night = tokens.night,
                tint = tint,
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

    @Composable
    override fun BottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        preset: GlassSheetPreset,
        fullBleedTop: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        JournalBottomSheet(
            onDismissRequest = onDismiss,
            night = tokens.night,
            palette = tokens.palette,
            fullBleedTop = fullBleedTop,
            content = content,
        )
    }

    @Composable
    override fun AdaptiveBottomSheet(
        onDismiss: () -> Unit,
        tokens: PocketSkinTokens,
        cornerRadius: Dp,
        contentColor: Color,
        peekFraction: Float?,
        fullBleedTop: Boolean,
        interceptBackPress: Boolean,
        onBackPress: (() -> Unit)?,
        animateEntrance: Boolean,
        preset: GlassSheetPreset,
        containerColor: Color,
        entranceTravel: Dp?,
        windowBlur: Boolean,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        JournalBottomSheet(
            onDismissRequest = onDismiss,
            night = tokens.night,
            palette = tokens.palette,
            fullBleedTop = fullBleedTop,
            interceptBackPress = interceptBackPress,
            onBackPress = onBackPress,
            animateEntrance = animateEntrance,
            entranceTravel = entranceTravel,
            content = content,
        )
    }

    @Composable
    override fun SheetCloseButton(
        tokens: PocketSkinTokens,
        onClick: () -> Unit,
    ) {
        JournalCloseButton(night = tokens.night, onClick = onClick)
    }
}
