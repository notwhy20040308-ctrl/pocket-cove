package com.lumi.agentpocket.ui.contract.render

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/**
 * Semantic surface role passed into GPU material shaders (`uSurfaceRole`) so hot-reloaded
 * AGSL / GLES shaders can adapt per-surface physics (e.g., chrome snow lip vs. input frost calm)
 * without hardcoding per-widget branches in Kotlin.
 */
public enum class UiSurfaceRoleId(public val shaderValue: Float) {
    CARD(0f),
    BUBBLE(1f),
    CHROME(2f),
    MODAL(3f),
    INPUT(4f),
}

/**
 * Continuous, skin-agnostic interaction and resize telemetry shared between native Compose hosts
 * and dynamic GPU surface shaders (`uInteraction = float4(focused, pressed, scrolling, imeOpen)`,
 * `uResizeVel = resizeActivity`).
 *
 * Every visual transition weight stays in `0f..1f` so shaders interpolate smoothly without discrete snaps.
 */
@Immutable
public data class UiSurfaceRenderState(
    val focused: Float = 0f,
    val pressed: Float = 0f,
    val scrolling: Float = 0f,
    val imeOpen: Float = 0f,
    val resizeActivity: Float = 0f,
    val isResizing: Boolean = false,
) {
    public val calmWeight: Float
        get() = maxOf(imeOpen.coerceIn(0f, 1f), focused.coerceIn(0f, 1f) * 0.65f)
}

/**
 * Smoothly modulates surface frost intensity when the keyboard opens or an input gains focus,
 * keeping transitions monotonic and bounded inside `0.05f..1.25f`.
 */
public fun resolveResponsiveFrostIntensity(
    baseIntensity: Float,
    renderState: UiSurfaceRenderState,
    imeFrostFade: Float,
): Float {
    val clampedBase = baseIntensity.coerceIn(0.05f, 1.25f)
    val clampedFade = imeFrostFade.coerceIn(0f, 0.85f)
    val scale = (1f - renderState.calmWeight * clampedFade).coerceIn(0.15f, 1f)
    return (clampedBase * scale).coerceIn(0.05f, 1.25f)
}

public val LocalUiSurfaceRenderState = compositionLocalOf { UiSurfaceRenderState() }

/**
 * Lightweight token-and-ref-counted motion governor allowing active IME or sheet resize animations
 * to pause decorative backdrop particle ticks cleanly without global recomposition or counter leaks.
 */
public object UiSurfaceMotionGovernor {
    private val lock = Any()
    private val activeTokens = LinkedHashSet<Any>()
    private var legacyResizeCount by mutableIntStateOf(0)
    private var activeTokenCount by mutableIntStateOf(0)

    public val isAnySurfaceResizing: Boolean
        get() = activeTokenCount > 0 || legacyResizeCount > 0

    public val activeResizeCount: Int
        get() = activeTokenCount + legacyResizeCount

    public fun acquireResize(token: Any) {
        synchronized(lock) {
            if (activeTokens.add(token)) {
                activeTokenCount = activeTokens.size
            }
        }
    }

    public fun releaseResize(token: Any) {
        synchronized(lock) {
            if (activeTokens.remove(token)) {
                activeTokenCount = activeTokens.size
            }
        }
    }

    public fun beginResize() {
        synchronized(lock) {
            legacyResizeCount += 1
        }
    }

    public fun endResize() {
        synchronized(lock) {
            legacyResizeCount = (legacyResizeCount - 1).coerceAtLeast(0)
        }
    }

    public fun resetForTest() {
        synchronized(lock) {
            activeTokens.clear()
            activeTokenCount = 0
            legacyResizeCount = 0
        }
    }
}

/**
 * Structurally leak-proof Compose hook that registers a unique resize token ONLY while [active]
 * is true and unconditionally releases that exact token when [active] flips back to false or the
 * host leaves composition (eliminating stale/mutated state reads inside `DisposableEffect.onDispose`).
 */
@Composable
public fun ObserveSurfaceResizeMotion(active: Boolean) {
    if (!active) return
    DisposableEffect(Unit) {
        val token = Any()
        UiSurfaceMotionGovernor.acquireResize(token)
        onDispose {
            UiSurfaceMotionGovernor.releaseResize(token)
        }
    }
}
