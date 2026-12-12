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
import androidx.compose.runtime.remember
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
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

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
    @Suppress("UNUSED_PARAMETER") paperHost: Boolean,
    onSelectSkin: (String) -> Unit
) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val shape = skinTokens.shapes.input
    val previewShape = RoundedCornerShape(if (skinTokens.capabilities.floatingChrome) 8.dp else 4.dp)
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (skin in skins) {
            val selected = skin.id == activeSkinId
            Column(
                modifier = Modifier.weight(1f).clip(shape)
                    .background(tokens.colors.insetBg)
                    .border(if (selected) 1.5.dp else 0.75.dp, if (selected) tokens.colors.accent else tokens.colors.divider, shape)
                    .selectable(selected = selected, role = Role.RadioButton) { onSelectSkin(skin.id) }
                    .padding(5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Box(
                    Modifier.fillMaxWidth().height(50.dp)
                        .clip(previewShape)
                ) {
                    when (skin.id) {
                        "paper_journal" -> PaperJournalMiniPreview(night, palette)
                        "liquid_glass" -> LiquidGlassMiniPreview(night, palette)
                        "brushed_metal" -> BrushedMetalMiniPreview(night, palette)
                        else -> RegistrySkinMiniPreview(skin.id, night, palette)
                    }
                }
                val skinTitle = when (skin.id) {
                    "liquid_glass" -> stringResource(R.string.skin_liquid_glass_title)
                    "paper_journal" -> stringResource(R.string.skin_paper_journal_title)
                    else -> skin.title
                }
                Text(
                    skinTitle, color = tokens.colors.inkPrimary, fontSize = 12.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun LiquidGlassMiniPreview(night: Boolean, palette: String) {
    val previewTokens = remember(night, palette) {
        BuiltInSkinsBootstrap.resolveTokens(skinId = "liquid_glass", night = night, palette = palette)
    }
    val accent = previewTokens.colors.accent
    val bgTop = if (night) {
        if (palette == SNOWGLOBE_PALETTE_ID) Color(0xFF061329) else Color(0xFF0A1020)
    } else when (palette) {
        "sky" -> Color(0xFFE5F2FF)
        "cream" -> Color(0xFFFFF3E4)
        SNOWGLOBE_PALETTE_ID -> Color(0xFF9ACDF2)
        else -> Color(0xFFE2F7F0)
    }
    val bgBottom = if (night) {
        if (palette == SNOWGLOBE_PALETTE_ID) Color(0xFF1D2940) else Color(0xFF070A12)
    } else if (palette == SNOWGLOBE_PALETTE_ID) {
        Color(0xFFF3E4D7)
    } else {
        Color(0xFFF9FBFF)
    }
    val glassSurf = if (night) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.78f)
    val lineCol = previewTokens.colors.inkPrimary.copy(alpha = if (night) 0.42f else 0.35f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(bgTop, bgBottom)))
    ) {
        if (palette == STAR_RIVER_PALETTE_ID) DreamyStaticBackdrop(night, palette)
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
                if (palette == SNOWGLOBE_PALETTE_ID) {
                    val flakeColor = Color.White.copy(alpha = if (night) 0.82f else 0.94f)
                    val warmGlow = Color(0xFFFFD88A).copy(alpha = if (night) 0.55f else 0.35f)
                    drawCircle(warmGlow, radius = 6.dp.toPx(), center = Offset(size.width * 0.72f, 82.dp.toPx()))
                    drawCircle(flakeColor, radius = 1.6.dp.toPx(), center = Offset(size.width * 0.22f, 26.dp.toPx()))
                    drawCircle(flakeColor, radius = 1.3.dp.toPx(), center = Offset(size.width * 0.80f, 38.dp.toPx()))
                    drawCircle(flakeColor, radius = 1.8.dp.toPx(), center = Offset(size.width * 0.16f, 74.dp.toPx()))
                    drawCircle(flakeColor, radius = 1.4.dp.toPx(), center = Offset(size.width * 0.86f, 64.dp.toPx()))
                }
            }
        }
    }
}

@Composable
private fun PaperJournalMiniPreview(night: Boolean, palette: String) {
    val previewTokens = remember(night, palette) {
        BuiltInSkinsBootstrap.resolveTokens(skinId = "paper_journal", night = night, palette = palette)
    }
    val page = previewTokens.colors.canvasBg
    val note = lerp(previewTokens.colors.cardBg, previewTokens.colors.warn, if (night) 0.10f else 0.08f)
    val noteEdge = previewTokens.colors.divider
    val tape = lerp(previewTokens.colors.badgeBacking, previewTokens.colors.warn, 0.24f).copy(alpha = 0.68f)
    val seal = previewTokens.colors.sealAccent
    val stamp = previewTokens.colors.accent
    val inkLine = previewTokens.colors.inkPrimary.copy(alpha = 0.68f)
    val rule = previewTokens.colors.divider
    val ruleStrong = lerp(previewTokens.colors.divider, previewTokens.colors.inkPrimary, 0.22f)
    val noteShadow = previewTokens.colors.inkPrimary.copy(alpha = if (night) 0.34f else 0.12f)
    val cardFill = previewTokens.colors.cardBg
    val folderTabIdle = previewTokens.colors.badgeBacking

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
                drawLine(ruleStrong.copy(alpha = 0.65f), Offset(pad, 17.dp.toPx()), Offset(size.width - pad, 17.dp.toPx()), 1.2.dp.toPx())
                drawLine(rule, Offset(pad, 19.5.dp.toPx()), Offset(size.width - pad, 19.5.dp.toPx()), 0.6.dp.toPx())

                // Right-aligned warm sticky note with washi tape + stacked shadow
                val noteLeft = size.width * 0.36f
                val noteTop = 27.dp.toPx()
                val noteW = size.width - noteLeft - pad
                val noteH = 20.dp.toPx()
                drawRoundRect(
                    color = noteShadow,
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
                        color = if (active) cardFill else folderTabIdle,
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

@Composable
private fun BrushedMetalMiniPreview(night: Boolean, palette: String) {
    val metalTokens = remember(night, palette) {
        if (UiSkinRegistry.isRegistered("brushed_metal")) {
            UiSkinRegistry.resolveProvider("brushed_metal").resolveTokens(night = night, palette = palette)
        } else {
            null
        }
    }
    val baseBg = metalTokens?.colors?.canvasBg ?: if (night) Color(0xFF12110F) else Color(0xFFDDD7CE)
    val cardBg = metalTokens?.colors?.cardBg ?: if (night) Color(0xFF231F1A) else Color(0xFFF1ECE4)
    val accent = metalTokens?.colors?.accent ?: if (night) Color(0xFFE3BD7D) else Color(0xFF99601E)
    val ink = metalTokens?.colors?.inkPrimary ?: if (night) Color(0xFFF7F1E8) else Color(0xFF120E0A)
    val warmLight = if (night) Color(0xFFFFF1E2).copy(alpha = 0.24f) else Color(0xFFFFF9F0).copy(alpha = 0.30f)
    val rimLight = if (night) Color(0xFFFFF2E4).copy(alpha = 0.88f) else Color(0xFFFFFCF7).copy(alpha = 0.96f)
    val rimDark = if (night) Color(0xFF030406).copy(alpha = 0.90f) else Color(0xFF473D32).copy(alpha = 0.44f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    0.00f to baseBg,
                    1.00f to lerp(baseBg, Color.Black, if (night) 0.48f else 0.16f),
                    start = Offset(Float.POSITIVE_INFINITY, 0f),
                    end = Offset(0f, Float.POSITIVE_INFINITY),
                )
            )
    ) {
        Canvas(Modifier.fillMaxSize()) {
            // Single wide off-screen upper-right softbox (consistent with sculpted v15 backdrop)
            drawRect(
                brush = Brush.linearGradient(
                    0.00f to warmLight,
                    0.50f to warmLight.copy(alpha = warmLight.alpha * 0.25f),
                    1.00f to Color.Transparent,
                    start = Offset(size.width * 1.05f, -size.height * 0.05f),
                    end = Offset(size.width * 0.12f, size.height * 0.72f),
                )
            )
            val scaleY = size.height / 106.dp.toPx()
            withTransform({ scale(1f, scaleY, pivot = Offset.Zero) }) {
                val pad = 7.dp.toPx()
                val metalFill = Brush.linearGradient(
                    0.00f to lerp(cardBg, Color.White, if (night) 0.14f else 0.26f),
                    0.48f to cardBg,
                    1.00f to lerp(cardBg, Color.Black, if (night) 0.26f else 0.08f),
                    start = Offset(size.width, 0f),
                    end = Offset(0f, size.height * 0.82f),
                )
                val cncRim = Brush.linearGradient(
                    0.00f to rimLight,
                    0.52f to ink.copy(alpha = 0.18f),
                    1.00f to rimDark,
                    start = Offset(size.width, 0f),
                    end = Offset(0f, size.height),
                )

                // Top machined CNC bar
                drawRoundRect(
                    brush = metalFill,
                    topLeft = Offset(pad, 6.dp.toPx()),
                    size = Size(size.width - pad * 2, 16.dp.toPx()),
                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                )
                drawRoundRect(
                    brush = cncRim,
                    topLeft = Offset(pad, 6.dp.toPx()),
                    size = Size(size.width - pad * 2, 16.dp.toPx()),
                    cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                    style = Stroke(1.2.dp.toPx()),
                )

                // Right accent anodized pill
                drawRoundRect(
                    brush = Brush.linearGradient(
                        0.00f to lerp(accent, Color.White, 0.30f),
                        0.45f to accent,
                        1.00f to lerp(accent, Color.Black, 0.28f),
                    ),
                    topLeft = Offset(size.width * 0.40f, 29.dp.toPx()),
                    size = Size(size.width * 0.60f - pad, 17.dp.toPx()),
                    cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
                )

                // Left machined metallic plate card
                drawRoundRect(
                    brush = metalFill,
                    topLeft = Offset(pad, 52.dp.toPx()),
                    size = Size(size.width * 0.74f, 28.dp.toPx()),
                    cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
                )
                drawRoundRect(
                    brush = cncRim,
                    topLeft = Offset(pad, 52.dp.toPx()),
                    size = Size(size.width * 0.74f, 28.dp.toPx()),
                    cornerRadius = CornerRadius(7.dp.toPx(), 7.dp.toPx()),
                    style = Stroke(1.1.dp.toPx()),
                )
                // Subtle studio sheen across the titanium frame
                drawRect(
                    brush = Brush.linearGradient(
                        0.00f to Color.Transparent,
                        0.42f to rimLight.copy(alpha = if (night) 0.14f else 0.22f),
                        0.60f to rimDark.copy(alpha = if (night) 0.20f else 0.10f),
                        1.00f to Color.Transparent,
                        start = Offset.Zero,
                        end = Offset(size.width, 106.dp.toPx()),
                    )
                )
            }
        }
    }
}

@Composable
private fun RegistrySkinMiniPreview(skinId: String, night: Boolean, palette: String) {
    val resolved: UiSkinTokens? = remember(skinId, night, palette) {
        if (UiSkinRegistry.isRegistered(skinId)) {
            UiSkinRegistry.resolveProvider(skinId).resolveTokens(night = night, palette = palette)
        } else {
            null
        }
    }
    if (resolved == null) {
        LiquidGlassMiniPreview(night, palette)
        return
    }
    val bg = resolved.colors.canvasBg
    val card = resolved.colors.cardBg
    val accent = resolved.colors.accent
    val divider = resolved.colors.divider
    val ink = resolved.colors.inkPrimary.copy(alpha = 0.45f)

    Box(modifier = Modifier.fillMaxSize().background(bg)) {
        Canvas(Modifier.fillMaxSize()) {
            val scaleY = size.height / 106.dp.toPx()
            withTransform({ scale(1f, scaleY, pivot = Offset.Zero) }) {
                val pad = 7.dp.toPx()
                val cr = if (resolved.capabilities.floatingChrome) 8.dp.toPx() else 3.dp.toPx()
                drawRoundRect(card, Offset(pad, 6.dp.toPx()), Size(size.width - pad * 2, 16.dp.toPx()), CornerRadius(cr, cr))
                drawRoundRect(divider, Offset(pad, 6.dp.toPx()), Size(size.width - pad * 2, 16.dp.toPx()), CornerRadius(cr, cr), style = Stroke(0.8.dp.toPx()))
                drawRoundRect(accent, Offset(size.width * 0.40f, 29.dp.toPx()), Size(size.width * 0.60f - pad, 17.dp.toPx()), CornerRadius(cr, cr))
                drawRoundRect(card, Offset(pad, 52.dp.toPx()), Size(size.width * 0.74f, 28.dp.toPx()), CornerRadius(cr, cr))
                drawLine(ink, Offset(pad + 5.dp.toPx(), 64.dp.toPx()), Offset(size.width * 0.60f, 64.dp.toPx()), 1.8.dp.toPx())
            }
        }
    }
}
