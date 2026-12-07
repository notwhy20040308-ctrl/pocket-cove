package com.lumi.agentpocket.core.designsystem.glass.v2

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

internal data class GlassIslandRequest(
    val id: String,
    val rootLeftPx: Float,
    val rootTopPx: Float,
    val rootWidthPx: Float,
    val rootHeightPx: Float,
    val cornerRadiusPx: Float,
    val cornerExponent: Float = 2.0f,
)

internal data class PackedAtlasSlot(
    val id: String,
    val atlasX: Int,
    val atlasY: Int,
    val atlasWidth: Int,
    val atlasHeight: Int,
    val padPx: Int,
    val slotScale: Float,
    val recordedRootLeftPx: Float,
    val recordedRootTopPx: Float,
    val recordedWidthPx: Float,
    val recordedHeightPx: Float,
    val recordedShadowMarginPx: Float,
    val cornerRadiusPx: Float,
    val cornerExponent: Float,
    val capXPx: Int,
    val capYPx: Int,
)

internal data class PackedAtlasLayout(
    val atlasWidth: Int,
    val atlasHeight: Int,
    val scale: Float,
    val slots: List<PackedAtlasSlot>,
    val slotsById: Map<String, PackedAtlasSlot>,
    val overflowedIds: List<String>,
)

internal data class AtlasBlitPatch(
    val srcX: Int,
    val srcY: Int,
    val srcWidth: Int,
    val srcHeight: Int,
    val dstX: Int,
    val dstY: Int,
    val dstWidth: Int,
    val dstHeight: Int,
)

/**
 * Deterministic shelf bin packer and 9-slice UV patch mapper for the 0.67x glass surface Atlas.
 */
internal object GlassAtlasPacker {
    const val DEFAULT_SCALE = 0.67f
    const val DEFAULT_SHADOW_MARGIN_DP = 14f
    const val DEFAULT_ATLAS_WIDTH = 1536
    const val DEFAULT_ATLAS_HEIGHT = 640
    const val SLOT_GAP_PX = 2

    fun pack(
        islands: List<GlassIslandRequest>,
        density: Float,
        scale: Float = DEFAULT_SCALE,
        shadowMarginDp: Float = DEFAULT_SHADOW_MARGIN_DP,
        atlasWidth: Int = DEFAULT_ATLAS_WIDTH,
        atlasHeight: Int = DEFAULT_ATLAS_HEIGHT,
    ): PackedAtlasLayout {
        if (islands.isEmpty()) {
            return PackedAtlasLayout(
                atlasWidth = atlasWidth,
                atlasHeight = atlasHeight,
                scale = scale,
                slots = emptyList(),
                slotsById = emptyMap(),
                overflowedIds = emptyList(),
            )
        }
        val clampedDensity = density.coerceIn(0.75f, 5.0f)
        val clampedScale = scale.coerceIn(0.25f, 1.0f)
        val baseShadowScreenPx = shadowMarginDp.coerceAtLeast(2f) * clampedDensity
        val maxInnerWidth = (atlasWidth - 8).coerceAtLeast(4)
        val maxInnerHeight = (atlasHeight - 8).coerceAtLeast(4)

        val candidates = islands
            .asSequence()
            .filter { it.rootWidthPx >= 2f && it.rootHeightPx >= 2f }
            .map { req ->
                val basePadPx = max(2, (baseShadowScreenPx * clampedScale).roundToInt())
                val availW = (maxInnerWidth - basePadPx * 2).toFloat().coerceAtLeast(4f)
                val availH = (maxInnerHeight - basePadPx * 2).toFloat().coerceAtLeast(4f)
                val slotScale = min(
                    clampedScale,
                    min(availW / req.rootWidthPx, availH / req.rootHeightPx),
                ).coerceIn(0.20f, 1.0f)
                val padPx = max(2, (baseShadowScreenPx * slotScale).roundToInt())
                val innerW = max(2, (req.rootWidthPx * slotScale).roundToInt())
                val innerH = max(2, (req.rootHeightPx * slotScale).roundToInt())
                val slotW = innerW + padPx * 2
                val slotH = innerH + padPx * 2
                SlotCandidate(req, slotScale, padPx, slotW, slotH)
            }
            .sortedByDescending { it.slotH }
            .toList()

        val packed = ArrayList<PackedAtlasSlot>(candidates.size)
        val overflowed = ArrayList<String>()

        var cursorX = 0
        var cursorY = 0
        var rowHeight = 0

        for (cand in candidates) {
            val req = cand.req
            val slotW = cand.slotW
            val slotH = cand.slotH
            val padPx = cand.padPx
            val slotScale = cand.slotScale
            if (slotW > atlasWidth || slotH > atlasHeight) {
                overflowed.add(req.id)
                continue
            }
            if (cursorX > 0 && cursorX + slotW > atlasWidth) {
                cursorY += rowHeight + SLOT_GAP_PX
                cursorX = 0
                rowHeight = 0
            }
            if (cursorY + slotH > atlasHeight) {
                overflowed.add(req.id)
                continue
            }

            val clampedCornerScreen = req.cornerRadiusPx.coerceIn(
                0f,
                min(req.rootWidthPx, req.rootHeightPx) * 0.5f,
            )
            val scaledCorner = (clampedCornerScreen * slotScale).roundToInt()
            val capX = (padPx + scaledCorner + 2).coerceIn(padPx + 1, max(padPx + 1, (slotW - 2) / 2))
            val capY = (padPx + scaledCorner + 2).coerceIn(padPx + 1, max(padPx + 1, (slotH - 2) / 2))

            packed.add(
                PackedAtlasSlot(
                    id = req.id,
                    atlasX = cursorX,
                    atlasY = cursorY,
                    atlasWidth = slotW,
                    atlasHeight = slotH,
                    padPx = padPx,
                    slotScale = slotScale,
                    recordedRootLeftPx = req.rootLeftPx,
                    recordedRootTopPx = req.rootTopPx,
                    recordedWidthPx = req.rootWidthPx,
                    recordedHeightPx = req.rootHeightPx,
                    recordedShadowMarginPx = padPx / slotScale,
                    cornerRadiusPx = clampedCornerScreen,
                    cornerExponent = req.cornerExponent.coerceIn(2.0f, 4.0f),
                    capXPx = capX,
                    capYPx = capY,
                ),
            )
            cursorX += slotW + SLOT_GAP_PX
            rowHeight = max(rowHeight, slotH)
        }

        val byId = LinkedHashMap<String, PackedAtlasSlot>(packed.size)
        for (slot in packed) {
            byId[slot.id] = slot
        }
        return PackedAtlasLayout(
            atlasWidth = atlasWidth,
            atlasHeight = atlasHeight,
            scale = clampedScale,
            slots = packed,
            slotsById = byId,
            overflowedIds = overflowed,
        )
    }

    /**
     * Returns true when current island dimensions match the packed slot closely enough to blit
     * with a single direct `drawImageRect` call (zero patch-list allocation on the hot draw path).
     */
    fun isEqualSizeFastPath(
        slot: PackedAtlasSlot,
        currentWidthPx: Float,
        currentHeightPx: Float,
    ): Boolean =
        kotlin.math.abs(currentWidthPx - slot.recordedWidthPx) <= 2f &&
            kotlin.math.abs(currentHeightPx - slot.recordedHeightPx) <= 2f

    /**
     * Emits 1 direct quad when dimensions match closely, or up to 9 non-distorted patches when the
     * host surface grows/shrinks (e.g., Composer line wrap during typing) before the next GL swap.
     */
    fun computeBlitPatches(
        slot: PackedAtlasSlot,
        currentWidthPx: Float,
        currentHeightPx: Float,
    ): List<AtlasBlitPatch> {
        val margin = slot.recordedShadowMarginPx
        val totalDstW = (currentWidthPx + margin * 2f).roundToInt().coerceAtLeast(2)
        val totalDstH = (currentHeightPx + margin * 2f).roundToInt().coerceAtLeast(2)
        val marginInt = margin.roundToInt()

        if (isEqualSizeFastPath(slot, currentWidthPx, currentHeightPx)) {
            return listOf(
                AtlasBlitPatch(
                    srcX = slot.atlasX,
                    srcY = slot.atlasY,
                    srcWidth = slot.atlasWidth,
                    srcHeight = slot.atlasHeight,
                    dstX = -marginInt,
                    dstY = -marginInt,
                    dstWidth = totalDstW,
                    dstHeight = totalDstH,
                ),
            )
        }

        val srcCapX = slot.capXPx.coerceIn(1, (slot.atlasWidth - 2) / 2)
        val srcCapY = slot.capYPx.coerceIn(1, (slot.atlasHeight - 2) / 2)
        val dstCapX = ((slot.recordedWidthPx.coerceAtLeast(1f) * (srcCapX.toFloat() / slot.atlasWidth)).roundToInt() +
            marginInt / 3).coerceIn(1, (totalDstW - 2) / 2)
        val dstCapY = ((slot.recordedHeightPx.coerceAtLeast(1f) * (srcCapY.toFloat() / slot.atlasHeight)).roundToInt() +
            marginInt / 3).coerceIn(1, (totalDstH - 2) / 2)

        val sx = intArrayOf(
            slot.atlasX,
            slot.atlasX + srcCapX,
            slot.atlasX + slot.atlasWidth - srcCapX,
            slot.atlasX + slot.atlasWidth,
        )
        val sy = intArrayOf(
            slot.atlasY,
            slot.atlasY + srcCapY,
            slot.atlasY + slot.atlasHeight - srcCapY,
            slot.atlasY + slot.atlasHeight,
        )
        val dx = intArrayOf(
            -marginInt,
            -marginInt + dstCapX,
            -marginInt + totalDstW - dstCapX,
            -marginInt + totalDstW,
        )
        val dy = intArrayOf(
            -marginInt,
            -marginInt + dstCapY,
            -marginInt + totalDstH - dstCapY,
            -marginInt + totalDstH,
        )

        val patches = ArrayList<AtlasBlitPatch>(9)
        for (row in 0 until 3) {
            val sh = sy[row + 1] - sy[row]
            val dh = dy[row + 1] - dy[row]
            if (sh <= 0 || dh <= 0) continue
            for (col in 0 until 3) {
                val sw = sx[col + 1] - sx[col]
                val dw = dx[col + 1] - dx[col]
                if (sw <= 0 || dw <= 0) continue
                patches.add(
                    AtlasBlitPatch(
                        srcX = sx[col],
                        srcY = sy[row],
                        srcWidth = sw,
                        srcHeight = sh,
                        dstX = dx[col],
                        dstY = dy[row],
                        dstWidth = dw,
                        dstHeight = dh,
                    ),
                )
            }
        }
        return patches
    }

    private data class SlotCandidate(
        val req: GlassIslandRequest,
        val slotScale: Float,
        val padPx: Int,
        val slotW: Int,
        val slotH: Int,
    )
}

/**
 * Fixed-capacity FIFO buffer implementing k - N deferred handle release so HardwareBuffer images
 * stay valid while HWUI RenderThread finishes reading previously swapped frames.
 */
internal class GlassSlotRing<T>(
    private val maxRetained: Int,
    private val onEvict: (T) -> Unit,
) {
    private val ring = ArrayDeque<T>(maxRetained.coerceAtLeast(1) + 1)

    val size: Int
        get() = ring.size

    fun push(item: T) {
        ring.addLast(item)
        while (ring.size > maxRetained) {
            onEvict(ring.removeFirst())
        }
    }

    fun clearAll() {
        while (ring.isNotEmpty()) {
            onEvict(ring.removeFirst())
        }
    }
}
