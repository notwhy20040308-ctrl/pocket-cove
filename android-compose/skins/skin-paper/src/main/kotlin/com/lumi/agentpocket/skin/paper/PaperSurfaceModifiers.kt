package com.lumi.agentpocket.skin.paper

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

public fun Modifier.journalPaperGrain(night: Boolean, stock: Float = .45f): Modifier = drawWithContent {
    PaperTextureCache.overlayBrush(night)?.let { drawRect(it, alpha = stock) }
    drawContent()
}

public fun Modifier.journalImpression(night: Boolean): Modifier = drawBehind {
    val stock = PaperMaterialSource.resolve(night)
    val edge = Size(size.width, 1f)
    drawRect(stock.shadowInk.copy(alpha = if (night) .45f else .14f), size = edge)
    drawRect(stock.cutLight.copy(alpha = if (night) .08f else .30f), Offset(0f, size.height - 1f), edge)
}

public fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
): Modifier = journalCard(night, cornerRadius, note, accentEdge, stackedShadow, customShape, Color.Unspecified)

public fun Modifier.journalCard(
    night: Boolean,
    cornerRadius: Dp = 6.dp,
    note: Boolean = false,
    accentEdge: Color? = null,
    stackedShadow: Boolean = true,
    customShape: Shape? = null,
    faceColor: Color,
): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    val shape = customShape ?: RoundedCornerShape(cornerRadius)
    val bg = when {
        faceColor != Color.Unspecified -> faceColor
        note -> stock.note
        else -> stock.card
    }
    val face = drawBehind {
        if (stackedShadow) {
            if (customShape != null) {
                translate(top = 1.dp.toPx()) {
                    drawOutline(shape.createOutline(size, layoutDirection, this), stock.shadow)
                }
            } else {
                drawRoundRect(
                    stock.shadow,
                    Offset(0f, 1.dp.toPx()),
                    size,
                    CornerRadius(cornerRadius.toPx()),
                )
            }
        }
    }.clip(shape).background(bg).journalPaperGrain(night, if (note) .55f else .45f)
    val cut = if (note) face.journalImpression(night) else face.drawBehind {
        drawRect(stock.cutLight, size = Size(size.width, .5.dp.toPx().coerceAtLeast(1f)))
    }
    return if (accentEdge != null) cut.border(1.dp, accentEdge, shape) else cut
}

public fun Modifier.journalSheet(night: Boolean, note: Boolean = false) = journalCard(night, note = note)

public fun Modifier.journalStickyNote(night: Boolean, accent: Color, highlighted: Boolean = false): Modifier =
    journalCard(night, cornerRadius = 4.dp, note = true, accentEdge = accent.takeIf { highlighted })

@Composable
public fun JournalEditorialRule(night: Boolean, modifier: Modifier = Modifier) {
    val stock = PaperMaterialSource.resolve(night)
    val pixel = with(LocalDensity.current) { 1.toDp() }
    Column(modifier.fillMaxWidth()) {
        Spacer(Modifier.fillMaxWidth().height(1.dp).background(stock.ruleStrong))
        Spacer(Modifier.height(2.dp))
        Spacer(Modifier.fillMaxWidth().height(pixel).background(stock.rule))
    }
}

public data class JournalEdgeLevels(val top: Int = 0, val bottom: Int = 0)

public fun journalEdgeLevels(
    ready: Boolean, forward: Boolean, backward: Boolean,
    historyDistancePx: Int, latestDistancePx: Int, rampPx: Float
): JournalEdgeLevels {
    if (!ready || rampPx <= 0f) return JournalEdgeLevels()
    fun level(scrollable: Boolean, distance: Int): Int {
        if (!scrollable) return 0
        val p = (distance / rampPx).coerceIn(0f, 1f)
        return (16 * p * p * (3 - 2 * p)).roundToInt()
    }
    return JournalEdgeLevels(level(forward, historyDistancePx), level(backward, latestDistancePx))
}

/** Both bands extend into the list, with the contact line nearest the stock. */
public fun Modifier.journalFolio(night: Boolean, topBar: Boolean, level: () -> Int): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    return background(stock.folio).drawBehind {
        val weight = level().coerceIn(0, 16) / 16f
        if (weight > 0f) {
            val width = 2.5.dp.toPx() * weight
            val contact = width.coerceAtMost(1f)
            fun band(start: Float, end: Float, alpha: Float) {
                if (end <= start) return
                val y = if (topBar) size.height + start else -end
                drawRect(stock.shadowInk.copy(alpha = alpha * weight),
                    Offset(0f, y), Size(size.width, end - start))
            }
            band(0f, contact, if (night) .52f else .12f)
            band(contact, width, if (night) .24f else .06f)
        }
    }
}

public fun Modifier.journalInset(night: Boolean, quote: Boolean = false): Modifier {
    val paper = PaperMaterialSource.resolve(night)
    val stock = background(paper.inset).journalImpression(night)
    return if (quote) stock.drawBehind {
        drawRect(paper.vermilion, size = Size(2.dp.toPx(), size.height))
    } else stock
}

/**
 * Tactile rectangular stationery stamp chip (filters, toggles, tabs).
 */
public fun Modifier.journalStamp(
    night: Boolean,
    tint: Color,
    selected: Boolean,
    cornerRadius: Dp = 5.dp
): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    val shape = RoundedCornerShape(cornerRadius)
    val bg = if (selected) tint.copy(alpha = if (night) 0.09f else 0.055f) else stock.card
    val edge = if (selected) tint else stock.rule
    return background(bg, shape).border(if (selected) 1.3.dp else 0.9.dp, edge, shape)
}

/**
 * Crisp ink-framed square tool button for Paper Journal headers.
 */
public fun Modifier.journalIconButton(night: Boolean, cornerRadius: Dp = 6.dp): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    val shape = RoundedCornerShape(cornerRadius)
    return background(stock.card, shape)
        .border(1.dp, stock.rule, shape)
}

public fun Modifier.journalEntry(night: Boolean, user: Boolean, highlighted: Boolean): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    return if (user) {
        journalStickyNote(night = night, accent = stock.vermilion, highlighted = highlighted)
    } else if (highlighted) {
        drawBehind {
            drawRect(stock.note.copy(alpha = 0.45f))
            val stroke = 3.dp.toPx()
            drawLine(stock.vermilion, Offset(stroke / 2, 0f), Offset(stroke / 2, size.height), stroke)
        }
    } else {
        this
    }
}

public fun Modifier.paperFolderTabBackground(night: Boolean, selected: Boolean): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    return background(if (selected) stock.card else stock.folderTabIdle)
}

public fun Modifier.paperQuoteNoteSurface(night: Boolean, accentRule: Color): Modifier {
    val stock = PaperMaterialSource.resolve(night)
    val shape = RoundedCornerShape(4.dp)
    return clip(shape)
        .background(stock.note.copy(alpha = if (night) 0.72f else 0.65f))
        .drawBehind {
            drawRect(color = accentRule, size = Size(3.dp.toPx(), size.height))
        }
        .border(0.75.dp, stock.noteEdge.copy(alpha = 0.65f), shape)
}

public fun Modifier.paperFoldShadowLine(night: Boolean, intensity: () -> Float): Modifier {
    val shadowInk = PaperMaterialSource.resolve(night).shadowInk
    return drawBehind {
        val amount = intensity()
        if (amount > 0f) {
            val line = Size(size.width, 1f)
            drawRect(
                shadowInk.copy(alpha = amount * if (night) .32f else .12f),
                Offset(0f, size.height - 2f),
                line,
            )
            drawRect(
                Color(0xFFFFFCF3).copy(alpha = amount * if (night) .09f else .26f),
                Offset(0f, size.height - 1f),
                line,
            )
        }
    }
}
