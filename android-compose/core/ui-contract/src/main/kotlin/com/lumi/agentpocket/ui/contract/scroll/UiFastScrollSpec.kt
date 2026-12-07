package com.lumi.agentpocket.ui.contract.scroll

import androidx.compose.runtime.Immutable

/**
 * Skin-agnostic preview payload shown beside a fast-scroll thumb while scrubbing.
 */
@Immutable
public data class UiFastScrollPreview(
    val position: String,
    val title: String,
    val detail: String = "",
)
