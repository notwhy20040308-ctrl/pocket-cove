package com.lumi.agentpocket

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.staticCompositionLocalOf
import com.kyant.backdrop.backdrops.LayerBackdrop

/** The active home page records into this target before its own floating chrome is drawn. */
internal val LocalHomeBackdropTarget = staticCompositionLocalOf<LayerBackdrop?> { null }

/** A tablet pane reports whether its chrome needs the shell's canvas recording. */
internal val LocalShellChatBackdropDemand = staticCompositionLocalOf<MutableState<Boolean>?> { null }
