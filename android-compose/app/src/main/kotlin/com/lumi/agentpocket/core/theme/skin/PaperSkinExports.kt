package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.skin.paper.JournalBackdrop as SkinJournalBackdrop
import com.lumi.agentpocket.skin.paper.JournalEdgeLevels as SkinJournalEdgeLevels
import com.lumi.agentpocket.skin.paper.JournalEditorialRule as SkinJournalEditorialRule
import com.lumi.agentpocket.skin.paper.PaperTextureCache as SkinPaperTextureCache
import com.lumi.agentpocket.skin.paper.journalCard as skinJournalCard
import com.lumi.agentpocket.skin.paper.journalEdgeLevels as skinJournalEdgeLevels
import com.lumi.agentpocket.skin.paper.journalEntry as skinJournalEntry
import com.lumi.agentpocket.skin.paper.journalIconButton as skinJournalIconButton
import com.lumi.agentpocket.skin.paper.journalImpression as skinJournalImpression
import com.lumi.agentpocket.skin.paper.journalPaperGrain as skinJournalPaperGrain
import com.lumi.agentpocket.skin.paper.journalStamp as skinJournalStamp
import com.lumi.agentpocket.skin.paper.journalStickyNote as skinJournalStickyNote
import com.lumi.agentpocket.skin.paper.paperFoldShadowLine as skinPaperFoldShadowLine
import com.lumi.agentpocket.skin.paper.paperFolderTabBackground as skinPaperFolderTabBackground
import com.lumi.agentpocket.skin.paper.paperQuoteNoteSurface as skinPaperQuoteNoteSurface

/**
 * Zero-duplication compatibility re-exports for `:app` callers still in `com.lumi.agentpocket`
 * until Slice 3 migrates remaining legacy sites off direct paper helpers.
 * 100% of implementations live exclusively in `:skins:skin-paper`.
 */
internal typealias PaperTextureCache = SkinPaperTextureCache
internal typealias JournalEdgeLevels = SkinJournalEdgeLevels

@Composable
internal fun JournalBackdrop(night: Boolean, modifier: Modifier = Modifier) =
    SkinJournalBackdrop(night = night, modifier = modifier)

internal fun Modifier.journalPaperGrain(night: Boolean, stock: Float = .45f): Modifier =
    skinJournalPaperGrain(night = night, stock = stock)

internal fun Modifier.journalImpression(night: Boolean): Modifier =
    skinJournalImpression(night = night)

internal fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
): Modifier = skinJournalCard(
    night = night,
    cornerRadius = cornerRadius,
    note = note,
    accentEdge = accentEdge,
    stackedShadow = stackedShadow,
    customShape = customShape,
)

internal fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
    faceColor: Color,
): Modifier = skinJournalCard(
    night = night,
    cornerRadius = cornerRadius,
    note = note,
    accentEdge = accentEdge,
    stackedShadow = stackedShadow,
    customShape = customShape,
    faceColor = faceColor,
)

internal fun Modifier.journalStickyNote(night: Boolean, accent: Color, highlighted: Boolean = false): Modifier =
    skinJournalStickyNote(night = night, accent = accent, highlighted = highlighted)

@Composable
internal fun JournalEditorialRule(night: Boolean, modifier: Modifier = Modifier) =
    SkinJournalEditorialRule(night = night, modifier = modifier)

internal fun journalEdgeLevels(
    ready: Boolean,
    forward: Boolean,
    backward: Boolean,
    historyDistancePx: Int,
    latestDistancePx: Int,
    rampPx: Float,
): JournalEdgeLevels = skinJournalEdgeLevels(
    ready = ready,
    forward = forward,
    backward = backward,
    historyDistancePx = historyDistancePx,
    latestDistancePx = latestDistancePx,
    rampPx = rampPx,
)

internal fun Modifier.journalStamp(
    night: Boolean,
    tint: Color,
    selected: Boolean,
    cornerRadius: Dp = 5.dp,
): Modifier = skinJournalStamp(night = night, tint = tint, selected = selected, cornerRadius = cornerRadius)

internal fun Modifier.journalIconButton(night: Boolean, cornerRadius: Dp = 6.dp): Modifier =
    skinJournalIconButton(night = night, cornerRadius = cornerRadius)

internal fun Modifier.journalEntry(night: Boolean, user: Boolean, highlighted: Boolean): Modifier =
    skinJournalEntry(night = night, user = user, highlighted = highlighted)

internal fun Modifier.paperFolderTabBackground(night: Boolean, selected: Boolean): Modifier =
    skinPaperFolderTabBackground(night = night, selected = selected)

internal fun Modifier.paperQuoteNoteSurface(night: Boolean, accentRule: Color): Modifier =
    skinPaperQuoteNoteSurface(night = night, accentRule = accentRule)

internal fun Modifier.paperFoldShadowLine(night: Boolean, intensity: () -> Float): Modifier =
    skinPaperFoldShadowLine(night = night, intensity = intensity)
