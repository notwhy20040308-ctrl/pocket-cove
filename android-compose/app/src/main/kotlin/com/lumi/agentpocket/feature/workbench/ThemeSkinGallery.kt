package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle

/**
 * Registry-driven multi-theme visual preview gallery for Settings (supports N skins + future theme store).
 * Renders live miniature phone screen thumbnails reflecting each theme's real structural grammar.
 */
@Composable
internal fun ThemeSkinGallery(
    skins: List<NativeSkinMeta>,
    activeSkinId: String,
    night: Boolean,
    palette: String,
    paperHost: Boolean,
    onSelectSkin: (String) -> Unit
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val shape = if (paperHost) RoundedCornerShape(7.dp) else ContinuousRoundedRectangle(13.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (skin in skins) {
            val selected = skin.id == activeSkinId
            Column(
                modifier = Modifier.weight(1f).clip(shape)
                    .background(tokens.insetBg)
                    .border(if (selected) 1.5.dp else 0.75.dp, if (selected) tokens.accent else tokens.edge, shape)
                    .selectable(selected = selected, role = Role.RadioButton) { onSelectSkin(skin.id) }
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth().height(50.dp)
                        .clip(RoundedCornerShape(if (paperHost) 4.dp else 8.dp))
                ) {
                    if (skin.id == "paper_journal") PaperJournalMiniPreview(night, palette)
                    else LiquidGlassMiniPreview(night, palette)
                }
                val skinTitle = when (skin.id) {
                    "liquid_glass" -> stringResource(R.string.skin_liquid_glass_title)
                    "paper_journal" -> stringResource(R.string.skin_paper_journal_title)
                    else -> skin.title
                }
                Text(
                    skinTitle, color = tokens.inkMain, fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiquidGlassMiniPreview(night: Boolean, palette: String) {
    val accent = DreamColors.themeAccent(palette, night)
    val bgTop = if (night) Color(0xFF0A1020) else when (palette) {
        "sky" -> Color(0xFFE5F2FF)
        "cream" -> Color(0xFFFFF3E4)
        else -> Color(0xFFE2F7F0)
    }
    val bgBottom = if (night) Color(0xFF070A12) else Color(0xFFF9FBFF)
    val glassSurf = if (night) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.78f)
    val lineCol = if (night) Color.White.copy(alpha = 0.42f) else Color(0xFF1F2937).copy(alpha = 0.35f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val scaleY = size.height / 106.dp.toPx()
            withTransform({ scale(1f, scaleY, pivot = Offset.Zero) }) {
                val pad = 7.dp.toPx()
                // Top floating glass header island
                drawRoundRect(
                    color = glassSurf,
                    topLeft = Offset(pad, 6.dp.toPx()),
                    size = Size(size.width - pad * 2, 16.dp.toPx()),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                )
                // Right-aligned luminous user bubble
                drawRoundRect(
                    color = accent,
                    topLeft = Offset(size.width * 0.40f, 29.dp.toPx()),
                    size = Size(size.width * 0.60f - pad, 17.dp.toPx()),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                )
                // Left frosted AI glass card
                drawRoundRect(
                    color = glassSurf,
                    topLeft = Offset(pad, 52.dp.toPx()),
                    size = Size(size.width * 0.74f, 28.dp.toPx()),
                    cornerRadius = CornerRadius(9.dp.toPx(), 9.dp.toPx())
                )
                // Prose lines inside AI card
                drawLine(lineCol, Offset(pad + 6.dp.toPx(), 61.dp.toPx()), Offset(size.width * 0.68f, 61.dp.toPx()), 2.dp.toPx())
                drawLine(lineCol.copy(alpha = 0.28f), Offset(pad + 6.dp.toPx(), 69.dp.toPx()), Offset(size.width * 0.54f, 69.dp.toPx()), 2.dp.toPx())
                // Floating capsule bottom dock
                drawRoundRect(
                    color = glassSurf,
                    topLeft = Offset(size.width * 0.16f, 106.dp.toPx() - 17.dp.toPx()),
                    size = Size(size.width * 0.68f, 11.dp.toPx()),
                    cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                )
            }
        }
    }
}

@Composable
private fun PaperJournalMiniPreview(night: Boolean, palette: String) {
    val page = JournalPaper.page(night)
    val note = JournalPaper.note(night)
    val noteEdge = JournalPaper.noteEdge(night)
    val tape = JournalPaper.tape(night).copy(alpha = 0.68f)
    val seal = JournalPaper.margin(night)
    val stamp = JournalPaper.stamp(palette, night)
    val inkLine = JournalPaper.ink(night).copy(alpha = 0.68f)
    val rule = JournalPaper.rule(night)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(page)
            .drawBehind {
                PaperTextureCache.baseBrush(night)?.let { drawRect(brush = it) }
            }
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val scaleY = size.height / 106.dp.toPx()
            withTransform({ scale(1f, scaleY, pivot = Offset.Zero) }) {
                val pad = 7.dp.toPx()
                // Editorial masthead text line + double rule
                drawLine(inkLine, Offset(pad, 10.dp.toPx()), Offset(size.width * 0.54f, 10.dp.toPx()), 2.5.dp.toPx())
                drawLine(JournalPaper.ruleStrong(night).copy(alpha = 0.65f), Offset(pad, 17.dp.toPx()), Offset(size.width - pad, 17.dp.toPx()), 1.2.dp.toPx())
                drawLine(rule, Offset(pad, 19.5.dp.toPx()), Offset(size.width - pad, 19.5.dp.toPx()), 0.6.dp.toPx())

                // Right-aligned warm sticky note with washi tape + stacked shadow
                val noteLeft = size.width * 0.36f
                val noteTop = 27.dp.toPx()
                val noteW = size.width - noteLeft - pad
                val noteH = 20.dp.toPx()
                drawRoundRect(
                    color = JournalPaper.shadow(night),
                    topLeft = Offset(noteLeft + 2.dp.toPx(), noteTop + 2.dp.toPx()),
                    size = Size(noteW, noteH),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                )
                drawRoundRect(
                    color = note,
                    topLeft = Offset(noteLeft, noteTop),
                    size = Size(noteW, noteH),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx())
                )
                drawRoundRect(
                    color = noteEdge,
                    topLeft = Offset(noteLeft, noteTop),
                    size = Size(noteW, noteH),
                    cornerRadius = CornerRadius(2.5.dp.toPx(), 2.5.dp.toPx()),
                    style = Stroke(0.8.dp.toPx())
                )
                // Tiny washi tape strip
                drawRect(
                    color = tape,
                    topLeft = Offset(noteLeft + noteW * 0.34f, noteTop - 2.5.dp.toPx()),
                    size = Size(noteW * 0.32f, 4.5.dp.toPx())
                )
                drawLine(inkLine, Offset(noteLeft + 5.dp.toPx(), noteTop + 10.dp.toPx()), Offset(noteLeft + noteW - 8.dp.toPx(), noteTop + 10.dp.toPx()), 1.8.dp.toPx())

                // AI prose directly on cotton paper
                drawCircle(stamp, radius = 2.5.dp.toPx(), center = Offset(pad + 3.dp.toPx(), 57.dp.toPx()))
                drawLine(inkLine, Offset(pad + 9.dp.toPx(), 57.dp.toPx()), Offset(size.width * 0.45f, 57.dp.toPx()), 1.6.dp.toPx())
                drawLine(inkLine.copy(alpha = 0.55f), Offset(pad, 65.dp.toPx()), Offset(size.width - pad - 6.dp.toPx(), 65.dp.toPx()), 1.6.dp.toPx())
                drawLine(inkLine.copy(alpha = 0.42f), Offset(pad, 72.dp.toPx()), Offset(size.width * 0.72f, 72.dp.toPx()), 1.6.dp.toPx())

                // Docked bottom folder index tabs
                val tabY = 106.dp.toPx() - 14.dp.toPx()
                val tabW = (size.width - pad * 2 - 6.dp.toPx()) / 3f
                for (i in 0..2) {
                    val tx = pad + i * (tabW + 3.dp.toPx())
                    val active = i == 0
                    drawRoundRect(
                        color = if (active) JournalPaper.card(night) else JournalPaper.folderTabIdle(night),
                        topLeft = Offset(tx, if (active) tabY else tabY + 2.dp.toPx()),
                        size = Size(tabW, if (active) 12.dp.toPx() else 10.dp.toPx()),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                    if (active) {
                        drawRect(color = seal, topLeft = Offset(tx, tabY), size = Size(tabW, 2.dp.toPx()))
                    }
                }
            }
        }
    }
}
