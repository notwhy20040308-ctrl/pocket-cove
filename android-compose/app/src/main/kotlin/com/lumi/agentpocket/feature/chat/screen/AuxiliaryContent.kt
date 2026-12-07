package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState

/** Move the feature's composition between presentations while retaining its scoped host services. */
@Composable
internal fun rememberAuxiliaryContent(
    docked: Boolean,
    content: @Composable () -> Unit,
): @Composable () -> Unit {
    val latestContent = rememberUpdatedState(content)
    val callerLocals = rememberUpdatedState(if (docked) currentCompositionLocalContext else null)
    return remember {
        val body = movableContentOf { latestContent.value() }
        val presented: @Composable () -> Unit = {
            val locals = callerLocals.value
            if (locals == null) body()
            else CompositionLocalProvider(locals, content = body)
        }
        presented
    }
}
