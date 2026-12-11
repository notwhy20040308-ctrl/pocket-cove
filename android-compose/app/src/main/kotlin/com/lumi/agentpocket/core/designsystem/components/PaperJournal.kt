package com.lumi.agentpocket

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Legacy `:app` composition locals & domain helpers retained after Paper Journal's texture
 * engine and stationery modifiers moved cleanly into `:skins:skin-paper`.
 */
internal val LocalPaperJournal = staticCompositionLocalOf { false }
internal val LocalActiveSkinId = staticCompositionLocalOf { "liquid_glass" }

internal fun journalDay(timestampMs: Long): java.time.LocalDate? =
    timestampMs.takeIf { it > 0 }?.let {
        java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    }

internal fun PocketModels.TurnNode.canViewProcess() =
    role == "assistant" && status == "final" && id.isNotBlank() && !id.startsWith("delivery-")
