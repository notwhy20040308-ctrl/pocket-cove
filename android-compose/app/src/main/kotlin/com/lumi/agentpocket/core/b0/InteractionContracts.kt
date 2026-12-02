package com.lumi.agentpocket

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Pure resolver for Android system "Remove animations / Reduce motion" accessibility setting
 * (`Settings.Global.ANIMATOR_DURATION_SCALE`). Returns `true` whenever `animatorDurationScale <= 0f`.
 */
internal fun isSystemReduceMotionEnabled(animatorDurationScale: Float): Boolean =
    !animatorDurationScale.isNaN() && animatorDurationScale <= 0f

/**
 * Host-provided Reduce Motion preference aligned with [B0Environment.reduceMotion] and Android's
 * system `Settings.Global.ANIMATOR_DURATION_SCALE` accessibility toggle.
 */
internal val LocalReduceMotion = staticCompositionLocalOf { false }

/**
 * Frozen B0 decoupled interaction contracts for AgentPocket Android host.
 *
 * Four orthogonal emergent primitives:
 * 1. AmbientSurfaceField: surface role + environment -> readable surface & material tokens.
 * 2. GestureArena / SpatialAffordance: deterministic pointer arbitration across edge, text, canvas, scroll.
 * 3. UiIntentBus: scoped, revision-checked, idempotent UI intents (insert, quick-capture, inspect).
 * 4. AmbientPulseSignal: read-only real session run-state pulse for reactive themes & decorations.
 */
data class B0Scope(
    val project: String,
    val session: String,
    val mountGeneration: Long
)

@JvmInline
value class B0RequestId(val value: String)

enum class B0PulsePhase {
    IDLE,
    THINKING,
    TOOL_RUNNING,
    STREAMING,
    WAITING_INPUT,
    COMPLETED,
    ERROR
}

data class AmbientPulseSignal(
    val phase: B0PulsePhase,
    val rateBucket: Int = 0,
    val activeTools: Int = 0,
    val queuedCount: Int = 0
)

enum class B0SurfaceRole { PAGE, PANEL, INPUT, TAB, CARD }

enum class B0Quality { FULL, STATIC }

data class B0Environment(
    val dark: Boolean,
    val quality: B0Quality = B0Quality.FULL,
    val reduceMotion: Boolean = false
)

data class B0Surface(
    val backgroundArgb: Int,
    val inkArgb: Int,
    val mutedInkArgb: Int,
    val accentArgb: Int,
    val borderArgb: Int,
    val materialId: String
)

fun interface AmbientSurfaceField {
    fun resolve(role: B0SurfaceRole, parent: B0Surface?, env: B0Environment): B0Surface
}

enum class EdgeDockMode { DORMANT, QUICK_RAIL, EXPANDED_DRAWER }

enum class B0Axis { X, Y, PINCH }

enum class B0Gesture(val priority: Int) {
    SYSTEM_BACK(0),
    TEXT_SELECTION(1),
    CANVAS_ZOOM(2),
    HANDLE(3),
    PANEL_EDGE(4),
    CONTENT_SCROLL(5),
    DROP(6)
}

data class B0SpatialAffordance(
    val id: String,
    val gesture: B0Gesture,
    val axes: Set<B0Axis>,
    val depth: Int
)

data class B0InputSample(
    val pointers: Int,
    val dxDp: Float,
    val dyDp: Float,
    val cancelled: Boolean = false,
    val touchSlopDp: Float = 8f
)

sealed interface B0Ownership {
    data object Pending : B0Ownership
    data object Yield : B0Ownership
    data class Captured(val targetId: String) : B0Ownership
}

interface B0GestureArena {
    fun begin(hits: List<B0SpatialAffordance>)
    fun update(sample: B0InputSample): B0Ownership
    fun end(cancelled: Boolean)
}

class DefaultB0GestureArena : B0GestureArena {
    private var hits: List<B0SpatialAffordance> = emptyList()
    private var capturedId: String? = null

    override fun begin(hits: List<B0SpatialAffordance>) {
        this.hits = hits
        this.capturedId = null
    }

    override fun update(sample: B0InputSample): B0Ownership {
        if (sample.cancelled) {
            end(cancelled = true)
            return B0Ownership.Yield
        }
        capturedId?.let { return B0Ownership.Captured(it) }
        if (hits.isEmpty()) return B0Ownership.Yield

        // Multi-touch pinch prefers inner CANVAS_ZOOM when not yet captured.
        if (sample.pointers >= 2) {
            val zoom = hits
                .filter { it.gesture == B0Gesture.CANVAS_ZOOM && B0Axis.PINCH in it.axes }
                .maxByOrNull { it.depth }
            if (zoom != null) {
                capturedId = zoom.id
                return B0Ownership.Captured(zoom.id)
            }
        }

        val absX = kotlin.math.abs(sample.dxDp)
        val absY = kotlin.math.abs(sample.dyDp)
        if (absX < sample.touchSlopDp && absY < sample.touchSlopDp) {
            return B0Ownership.Pending
        }

        val axis = if (absX >= absY) B0Axis.X else B0Axis.Y
        val winner = hits
            .filter { axis in it.axes }
            .sortedWith(
                compareBy<B0SpatialAffordance> { it.gesture.priority }
                    .thenByDescending { it.depth }
            )
            .firstOrNull()
            ?: return B0Ownership.Yield

        if (winner.gesture == B0Gesture.SYSTEM_BACK) {
            return B0Ownership.Yield
        }
        capturedId = winner.id
        return B0Ownership.Captured(winner.id)
    }

    override fun end(cancelled: Boolean) {
        hits = emptyList()
        capturedId = null
    }
}

sealed interface B0Payload {
    data class Text(val value: String) : B0Payload
    data class Quote(val messageId: String, val preview: String) : B0Payload
    data class Media(val mediaId: String) : B0Payload
}

sealed interface B0Intent {
    data class Insert(val payload: B0Payload, val expectedDraftSnapshot: String) : B0Intent
    data class QuickCaptureIdea(val title: String, val notes: String = "", val tags: String = "") : B0Intent
    data class Inspect(val entityKind: String, val entityId: String) : B0Intent
}

enum class B0Refusal { STALE_SCOPE, STALE_DRAFT, DENIED, NO_TARGET, CONFLICT, INVALID }

sealed interface B0Receipt {
    data class Applied(val requestId: B0RequestId) : B0Receipt
    data class Rejected(val reason: B0Refusal) : B0Receipt
}

fun interface UiIntentBus {
    fun submit(id: B0RequestId, intent: B0Intent): B0Receipt
}
