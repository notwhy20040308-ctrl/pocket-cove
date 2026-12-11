package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import com.lumi.agentpocket.R
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Pure JVM-testable domain models, JSON parser, copy formatter, and dual-skin surface tokens
 * for answered `ask_question` / `request_user_input` history cards in the chat stream (ISS-236).
 *
 * Strictly zero Compose runtime dependencies, zero skin CompositionLocal lookups, and zero GlassProbe hits.
 */
internal enum class QuestionAnswerMode {
    SINGLE,
    MULTI,
    TEXT;

    companion object {
        fun fromRaw(raw: String?): QuestionAnswerMode = when (raw?.trim()?.lowercase()) {
            "multi", "multiple", "checkbox" -> MULTI
            "text", "free_text", "write_in" -> TEXT
            else -> SINGLE
        }
    }
}

internal data class QuestionAnswerItem(
    val prompt: String,
    val mode: QuestionAnswerMode,
    val selectedLabels: List<String>,
    val writeInText: String,
    val skipped: Boolean
) {
    val hasSelections: Boolean get() = selectedLabels.isNotEmpty()
    val hasWriteIn: Boolean get() = writeInText.isNotBlank()
    val isEffectivelySkipped: Boolean get() = skipped && !hasSelections && !hasWriteIn
}

internal data class QuestionAnswerRecord(
    val version: Int = 1,
    val cancelled: Boolean = false,
    val items: List<QuestionAnswerItem> = emptyList()
) {
    val title: String get() = if (cancelled) "已取消选择题" else "已回复选择题"
    val countLabel: String get() = "${items.size} 题"
    @get:StringRes
    val titleRes: Int get() = if (cancelled) R.string.chat_qa_cancelled_title else R.string.chat_qa_answered_title
    @get:StringRes
    val countLabelRes: Int get() = R.string.chat_qa_count_fmt
}

internal fun parseQuestionAnswerRecord(turn: PocketModels.TurnNode?): QuestionAnswerRecord? {
    if (turn == null) return null
    val effectiveMeta = turn.meta ?: turn.raw?.optJSONObject("meta")
    val effectiveKind = turn.kind?.takeIf { it.isNotBlank() } ?: turn.raw?.optString("kind", "")
    return parseQuestionAnswerRecord(effectiveMeta, effectiveKind)
}

internal fun parseQuestionAnswerRecord(
    meta: JSONObject?,
    kind: String? = null
): QuestionAnswerRecord? {
    val qaObj = meta?.optJSONObject("questionAnswer") ?: return null
    val version = qaObj.optInt("version", 1).coerceAtLeast(1)
    val cancelled = qaObj.optBoolean("cancelled", false)
    val rawItems = qaObj.optJSONArray("items")
    val parsedItems = ArrayList<QuestionAnswerItem>()
    if (rawItems != null) {
        for (i in 0 until rawItems.length()) {
            val itemObj = rawItems.optJSONObject(i) ?: continue
            val prompt = itemObj.optString("prompt", "").trim()
            val mode = QuestionAnswerMode.fromRaw(itemObj.optString("mode", "single"))
            val selectedLabels = ArrayList<String>()
            val rawLabels = itemObj.optJSONArray("selectedLabels")
            if (rawLabels != null) {
                for (j in 0 until rawLabels.length()) {
                    val label = rawLabels.optString(j, "").trim()
                    if (label.isNotEmpty()) selectedLabels.add(label)
                }
            }
            val writeInText = itemObj.optString("writeInText", "").trim()
            val skipped = itemObj.optBoolean("skipped", false)
            if (prompt.isNotEmpty() || selectedLabels.isNotEmpty() || writeInText.isNotEmpty() || skipped) {
                parsedItems.add(
                    QuestionAnswerItem(
                        prompt = prompt,
                        mode = mode,
                        selectedLabels = selectedLabels,
                        writeInText = writeInText,
                        skipped = skipped
                    )
                )
            }
        }
    }
    if (parsedItems.isEmpty() && !cancelled) {
        return null
    }
    return QuestionAnswerRecord(
        version = version,
        cancelled = cancelled,
        items = parsedItems
    )
}

internal fun formatQuestionAnswerCopyText(
    record: QuestionAnswerRecord,
    fallbackText: String = ""
): String {
    if (record.items.isEmpty()) {
        val fallback = fallbackText.trim()
        return if (fallback.isNotEmpty()) fallback else record.title
    }
    return buildString {
        append(record.title)
        append("（")
        append(record.countLabel)
        append("）")
        record.items.forEachIndexed { index, item ->
            append("\n\nQ")
            append(index + 1)
            if (item.prompt.isNotBlank()) {
                append(". ")
                append(item.prompt)
            }
            item.selectedLabels.forEach { label ->
                append("\n已选：")
                append(label)
            }
            if (item.hasWriteIn) {
                append("\n补充：")
                append(item.writeInText)
            }
            if (item.isEffectivelySkipped) {
                append("\n已跳过")
            }
        }
    }
}

internal enum class QuestionAnswerSurfaceKind {
    PAPER_STATIONERY,
    LIQUID_GLASS
}

internal data class QuestionAnswerSurfaceSpec(
    val paper: Boolean,
    val surfaceKind: QuestionAnswerSurfaceKind,
    val night: Boolean,
    val palette: String,
    val cardCornerDp: Float,
    val chipCornerDp: Float,
    val cardGlassTier: GlassMaterialTier?,
    val usesSerifTitle: Boolean,
    val cardFill: Color,
    val cardEffectiveBackground: Color,
    val cardBorder: Color,
    val highlightedBorder: Color,
    val dividerColor: Color,
    val inkPrimary: Color,
    val inkSecondary: Color,
    val accent: Color,
    val accentInk: Color,
    val headerIconTint: Color,
    val cancelledTint: Color,
    val countPillBg: Color,
    val countPillBorder: Color,
    val countPillInk: Color,
    val indexTagBg: Color,
    val indexTagBorder: Color,
    val indexTagInk: Color,
    val selectedChipFill: Color,
    val selectedChipEffectiveBg: Color,
    val selectedChipBorder: Color,
    val selectedChipIconTint: Color,
    val selectedChipInk: Color,
    val supplementFill: Color,
    val supplementEffectiveBg: Color,
    val supplementBarColor: Color,
    val supplementBorder: Color,
    val supplementTagInk: Color,
    val supplementTextInk: Color,
    val skippedPillBg: Color,
    val skippedPillBorder: Color,
    val skippedPillInk: Color
)

internal fun resolveQuestionAnswerSurfaceSpec(
    tokens: UiSkinTokens
): QuestionAnswerSurfaceSpec {
    val night = tokens.night
    val palette = tokens.palette
    return if (!tokens.capabilities.floatingChrome) {
        val cardFill = tokens.colors.cardBg
        val cardBase = tokens.colors.cardBg
        val insetFill = tokens.colors.insetBg
        val ink = tokens.colors.inkPrimary
        val inkMuted = tokens.colors.inkSecondary
        val rule = tokens.colors.divider
        val stamp = tokens.colors.accent
        val seal = tokens.colors.sealAccent
        val selectedFill = stamp.copy(alpha = if (night) 0.14f else 0.08f).compositeOver(cardBase)
        val countBg = stamp.copy(alpha = if (night) 0.14f else 0.08f).compositeOver(cardFill)
        val indexBg = stamp.copy(alpha = if (night) 0.15f else 0.09f).compositeOver(cardFill)
        val skippedBg = insetFill

        val safeInkPrimary = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), cardFill.toArgb()))
        val safeInkSecondary = Color(ContrastGuard.ensureReadableInk(inkMuted.toArgb(), cardFill.toArgb()))
        val safeAccentInk = Color(ContrastGuard.ensureReadableInk(stamp.toArgb(), cardFill.toArgb()))
        val safeSelectedInk = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), selectedFill.toArgb()))
        val safeSelectedIcon = Color(ContrastGuard.ensureReadableInk(stamp.toArgb(), selectedFill.toArgb()))
        val safeSupplementTag = Color(ContrastGuard.ensureReadableInk(seal.toArgb(), insetFill.toArgb()))
        val safeSupplementText = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), insetFill.toArgb()))
        val safeSkippedInk = Color(ContrastGuard.ensureReadableInk(inkMuted.toArgb(), skippedBg.toArgb()))

        QuestionAnswerSurfaceSpec(
            paper = true,
            surfaceKind = QuestionAnswerSurfaceKind.PAPER_STATIONERY,
            night = night,
            palette = palette,
            cardCornerDp = 5f,
            chipCornerDp = 4f,
            cardGlassTier = null,
            usesSerifTitle = true,
            cardFill = cardFill,
            cardEffectiveBackground = cardFill,
            cardBorder = stamp.copy(alpha = if (night) 0.56f else 0.44f),
            highlightedBorder = seal,
            dividerColor = rule.copy(alpha = if (night) 0.84f else 0.78f),
            inkPrimary = safeInkPrimary,
            inkSecondary = safeInkSecondary,
            accent = stamp,
            accentInk = safeAccentInk,
            headerIconTint = safeAccentInk,
            cancelledTint = Color(ContrastGuard.ensureReadableInk(seal.toArgb(), cardFill.toArgb())),
            countPillBg = countBg,
            countPillBorder = stamp.copy(alpha = if (night) 0.55f else 0.48f),
            countPillInk = safeAccentInk,
            indexTagBg = indexBg,
            indexTagBorder = stamp.copy(alpha = if (night) 0.50f else 0.42f),
            indexTagInk = safeAccentInk,
            selectedChipFill = selectedFill,
            selectedChipEffectiveBg = selectedFill,
            selectedChipBorder = stamp.copy(alpha = if (night) 0.62f else 0.52f),
            selectedChipIconTint = safeSelectedIcon,
            selectedChipInk = safeSelectedInk,
            supplementFill = insetFill,
            supplementEffectiveBg = insetFill,
            supplementBarColor = seal,
            supplementBorder = rule.copy(alpha = if (night) 0.90f else 0.85f),
            supplementTagInk = safeSupplementTag,
            supplementTextInk = safeSupplementText,
            skippedPillBg = skippedBg,
            skippedPillBorder = rule,
            skippedPillInk = safeSkippedInk
        )
    } else {
        val ink = tokens.colors.inkPrimary
        val accent = tokens.colors.accent
        val danger = tokens.colors.danger
        val backdropAnchor = if (night) {
            Color(0xFF0A1222)
        } else {
            when (palette) {
                "sky" -> Color(0xFFDCEBFF)
                "cream" -> Color(0xFFF6EFE4)
                else -> Color(0xFFDDF3EC)
            }
        }
        val cardCore = if (night) {
            lerp(Color(0xFF0A1222), accent, 0.11f).copy(alpha = 0.84f)
        } else {
            lerp(Color.White, accent, 0.055f).copy(alpha = 0.82f)
        }
        val effectiveCardBg = cardCore.compositeOver(backdropAnchor)

        val rawSecondaryInk = if (night) {
            Color(0xFFB9C6DC)
        } else {
            lerp(ink, effectiveCardBg, 0.28f).copy(alpha = 1f)
        }
        val rawAccentInk = if (night) {
            lerp(accent, Color.White, 0.36f)
        } else {
            lerp(accent, ink, 0.34f)
        }
        val rawCancelled = if (night) {
            lerp(danger, Color.White, 0.34f)
        } else {
            lerp(danger, ink, 0.30f)
        }

        val selectedChipFill = if (night) {
            accent.copy(alpha = 0.20f)
        } else {
            accent.copy(alpha = 0.12f)
        }
        val effectiveSelectedBg = selectedChipFill.compositeOver(effectiveCardBg)

        val supplementFill = if (night) {
            Color.White.copy(alpha = 0.075f)
        } else {
            lerp(Color.White, accent, 0.07f).copy(alpha = 0.68f)
        }
        val effectiveSupplementBg = supplementFill.compositeOver(effectiveCardBg)

        val countBg = accent.copy(alpha = if (night) 0.20f else 0.12f)
        val effectiveCountBg = countBg.compositeOver(effectiveCardBg)

        val indexBg = accent.copy(alpha = if (night) 0.22f else 0.13f)
        val effectiveIndexBg = indexBg.compositeOver(effectiveCardBg)

        val skippedBg = if (night) Color.White.copy(alpha = 0.08f) else ink.copy(alpha = 0.065f)
        val effectiveSkippedBg = skippedBg.compositeOver(effectiveCardBg)

        val safeInkPrimary = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), effectiveCardBg.toArgb()))
        val safeInkSecondary = Color(ContrastGuard.ensureReadableInk(rawSecondaryInk.toArgb(), effectiveCardBg.toArgb()))
        val safeAccentInk = Color(ContrastGuard.ensureReadableInk(rawAccentInk.toArgb(), effectiveCardBg.toArgb()))
        val safeCancelledInk = Color(ContrastGuard.ensureReadableInk(rawCancelled.toArgb(), effectiveCardBg.toArgb()))
        val safeCountInk = Color(ContrastGuard.ensureReadableInk(rawAccentInk.toArgb(), effectiveCountBg.toArgb()))
        val safeIndexInk = Color(ContrastGuard.ensureReadableInk(rawAccentInk.toArgb(), effectiveIndexBg.toArgb()))
        val safeSelectedInk = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), effectiveSelectedBg.toArgb()))
        val safeSelectedIcon = Color(ContrastGuard.ensureReadableInk(rawAccentInk.toArgb(), effectiveSelectedBg.toArgb()))
        val safeSupplementTag = Color(ContrastGuard.ensureReadableInk(rawAccentInk.toArgb(), effectiveSupplementBg.toArgb()))
        val safeSupplementText = Color(ContrastGuard.ensureReadableInk(ink.toArgb(), effectiveSupplementBg.toArgb()))
        val safeSkippedInk = Color(ContrastGuard.ensureReadableInk(rawSecondaryInk.toArgb(), effectiveSkippedBg.toArgb()))

        QuestionAnswerSurfaceSpec(
            paper = false,
            surfaceKind = QuestionAnswerSurfaceKind.LIQUID_GLASS,
            night = night,
            palette = palette,
            cardCornerDp = 18f,
            chipCornerDp = 11f,
            cardGlassTier = GlassMaterialTier.CONTENT_CARD,
            usesSerifTitle = false,
            cardFill = cardCore,
            cardEffectiveBackground = effectiveCardBg,
            cardBorder = if (night) Color.White.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.88f),
            highlightedBorder = accent.copy(alpha = if (night) 0.90f else 0.82f),
            dividerColor = if (night) Color.White.copy(alpha = 0.10f) else ink.copy(alpha = 0.10f),
            inkPrimary = safeInkPrimary,
            inkSecondary = safeInkSecondary,
            accent = accent,
            accentInk = safeAccentInk,
            headerIconTint = safeAccentInk,
            cancelledTint = safeCancelledInk,
            countPillBg = countBg,
            countPillBorder = accent.copy(alpha = if (night) 0.44f else 0.34f),
            countPillInk = safeCountInk,
            indexTagBg = indexBg,
            indexTagBorder = accent.copy(alpha = if (night) 0.40f else 0.30f),
            indexTagInk = safeIndexInk,
            selectedChipFill = selectedChipFill,
            selectedChipEffectiveBg = effectiveSelectedBg,
            selectedChipBorder = accent.copy(alpha = if (night) 0.50f else 0.38f),
            selectedChipIconTint = safeSelectedIcon,
            selectedChipInk = safeSelectedInk,
            supplementFill = supplementFill,
            supplementEffectiveBg = effectiveSupplementBg,
            supplementBarColor = accent,
            supplementBorder = if (night) Color.White.copy(alpha = 0.12f) else accent.copy(alpha = 0.22f),
            supplementTagInk = safeSupplementTag,
            supplementTextInk = safeSupplementText,
            skippedPillBg = skippedBg,
            skippedPillBorder = if (night) Color.White.copy(alpha = 0.14f) else ink.copy(alpha = 0.12f),
            skippedPillInk = safeSkippedInk
        )
    }
}

internal fun resolveQuestionAnswerSurfaceSpec(
    paper: Boolean,
    night: Boolean,
    palette: String
): QuestionAnswerSurfaceSpec = resolveQuestionAnswerSurfaceSpec(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    )
)
