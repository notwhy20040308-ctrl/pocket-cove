package com.lumi.agentpocket.core.designsystem.glass.v2

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Build
import androidx.annotation.RequiresApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.min

/**
 * Issues zero-allocation GLES 3.0 draw batches (Dual-Kawase pyramid, SDF proxy quads, packed
 * glass Atlas islands, and modal sheet composite) against [GlassGlEglResources].
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class GlassGlDrawHelper(
    private val res: GlassGlEglResources,
) {
    private val quadFloatBuf: FloatBuffer = allocateFloatBuffer(16)
    private val proxyFloatBuf: FloatBuffer = allocateFloatBuffer(GlassSceneProxyMath.MAX_PROXY_RECTS * 6 * 12)
    private val atlasFloatBuf: FloatBuffer = allocateFloatBuffer(MAX_ATLAS_ISLANDS * 6 * 34)

    /**
     * Runs the Dual-Kawase blur pyramid and returns the output FBO index (`4` for crisp 2-down/1-up
     * CHROME frost, `5` for deep 3-down/2-up MODAL frost), or `-1` on EGL/FBO failure.
     */
    fun runDualKawasePyramid(
        srcTexId: Int,
        srcWidth: Int,
        srcHeight: Int,
        spreadMultiplier: Float,
        vibrancy: Float,
        highlightKnee: Float,
        shallowPyramid: Boolean = false,
        onDegraded: () -> Unit,
    ): Int {
        GLES30.glDisable(GLES30.GL_BLEND)
        if (!res.bindFbo(1, onDegraded)) return -1
        drawKawaseFirstDown(
            srcTexId = srcTexId,
            halfPxX = 0.5f / srcWidth.coerceAtLeast(1),
            halfPxY = 0.5f / srcHeight.coerceAtLeast(1),
            spread = (if (shallowPyramid) 0.85f else 1.0f) * spreadMultiplier,
            vibrancy = vibrancy,
            highlightKnee = highlightKnee,
        )
        if (!res.bindFbo(2, onDegraded)) return -1
        drawKawaseStep(
            res.kawaseDownProgram,
            res.fboTexIds[1],
            res.fboWidths[1],
            res.fboHeights[1],
            (if (shallowPyramid) 1.0f else 1.15f) * spreadMultiplier,
        )
        if (shallowPyramid) {
            // Upsample fbo[2] (1/4 res) into fbo[5] (1/2 res, e.g. 320x200 from 640x400) for silky ~10dp
            // Gaussian-equivalent blur with 2x spatial clarity through curved bezel lens refraction.
            if (!res.bindFbo(5, onDegraded)) return -1
            drawKawaseStep(
                res.kawaseUpProgram,
                res.fboTexIds[2],
                res.fboWidths[5],
                res.fboHeights[5],
                1.05f * spreadMultiplier,
            )
            return 5
        }
        if (!res.bindFbo(3, onDegraded)) return -1
        drawKawaseStep(res.kawaseDownProgram, res.fboTexIds[2], res.fboWidths[2], res.fboHeights[2], 1.25f * spreadMultiplier)
        if (!res.bindFbo(4, onDegraded)) return -1
        drawKawaseStep(res.kawaseUpProgram, res.fboTexIds[3], res.fboWidths[4], res.fboHeights[4], 1.15f * spreadMultiplier)
        if (!res.bindFbo(5, onDegraded)) return -1
        drawKawaseStep(res.kawaseUpProgram, res.fboTexIds[4], res.fboWidths[5], res.fboHeights[5], 1.15f * spreadMultiplier)
        return 5
    }

    fun drawOesCopy(oesTexId: Int, stMatrix: FloatArray) {
        val prog = res.oesCopyProgram
        if (prog == 0 || oesTexId == 0) return
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uOesTex"), 0)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(prog, "uStMatrix"), 1, false, stMatrix, 0)
        // flipUvY=true + SurfaceTexture stMatrix places TOP of Canvas at fbo[0] v=0.0,
        // matching drawBaseCopy / ATLAS_ISLAND_FS sampling coordinates identically.
        drawFullscreenQuad(flipUvY = true)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
    }

    fun drawBaseCopy(hasBase: Boolean, fallbackArgb: Int) {
        val prog = res.baseProgram
        GLES30.glUseProgram(prog)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uHasBaseTex"), if (hasBase) 1 else 0)
        setUniformColor(prog, "uFallbackColor", fallbackArgb)
        if (hasBase) {
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, res.baseTexId)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uBaseTex"), 0)
        }
        drawFullscreenQuad(flipUvY = false)
    }

    fun drawModalComposite(blurredTexId: Int, washArgb: Int) {
        val prog = res.modalProgram
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurredTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uBlurredTex"), 0)
        setUniformColor(prog, "uWashColor", washArgb)
        drawFullscreenQuad(flipUvY = true)
    }

    fun drawProxyRects(rects: List<ProxyDrawRect>, vw: Float, vh: Float) {
        val count = min(rects.size, GlassSceneProxyMath.MAX_PROXY_RECTS)
        if (count <= 0) return
        val scaleToProxy = res.fboWidths[0] / vw.coerceAtLeast(1f)
        proxyFloatBuf.clear()
        for (i in 0 until count) {
            val r = rects[i]
            val expand = r.edgeSoftnessPx
            val ndcL = ((r.leftPx - expand) / vw) * 2f - 1f
            val ndcR = ((r.rightPx + expand) / vw) * 2f - 1f
            val ndcT = ((r.topPx - expand) / vh) * 2f - 1f
            val ndcB = ((r.bottomPx + expand) / vh) * 2f - 1f

            val halfW = ((r.rightPx - r.leftPx) * 0.5f * scaleToProxy).coerceAtLeast(1f)
            val halfH = ((r.bottomPx - r.topPx) * 0.5f * scaleToProxy).coerceAtLeast(1f)
            val rad = r.cornerRadiusPx * scaleToProxy
            val soft = r.edgeSoftnessPx * scaleToProxy
            val locH = halfW + soft
            val locV = halfH + soft

            val a = ((r.colorArgb ushr 24) and 0xFF) / 255f
            val red = ((r.colorArgb ushr 16) and 0xFF) / 255f
            val green = ((r.colorArgb ushr 8) and 0xFF) / 255f
            val blue = (r.colorArgb and 0xFF) / 255f

            putProxyVertex(ndcL, ndcT, -locH, -locV, halfW, halfH, rad, soft, red, green, blue, a)
            putProxyVertex(ndcR, ndcT, locH, -locV, halfW, halfH, rad, soft, red, green, blue, a)
            putProxyVertex(ndcR, ndcB, locH, locV, halfW, halfH, rad, soft, red, green, blue, a)
            putProxyVertex(ndcL, ndcT, -locH, -locV, halfW, halfH, rad, soft, red, green, blue, a)
            putProxyVertex(ndcR, ndcB, locH, locV, halfW, halfH, rad, soft, red, green, blue, a)
            putProxyVertex(ndcL, ndcB, -locH, locV, halfW, halfH, rad, soft, red, green, blue, a)
        }
        proxyFloatBuf.flip()

        GLES30.glUseProgram(res.proxyProgram)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, res.proxyVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, count * 6 * 12 * 4, proxyFloatBuf, GLES30.GL_STREAM_DRAW)
        val stride = 12 * 4
        for (idx in 0..3) GLES30.glEnableVertexAttribArray(idx)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 8)
        GLES30.glVertexAttribPointer(2, 4, GLES30.GL_FLOAT, false, stride, 16)
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, stride, 32)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, count * 6)
        for (idx in 0..3) GLES30.glDisableVertexAttribArray(idx)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun drawAtlasIslands(
        cmd: AtlasRenderCommand,
        blurredTexId: Int,
        blurredW: Int,
        blurredH: Int,
        useLiveOesBounds: Boolean = cmd.hasLiveOesFrame,
    ) {
        val layout = cmd.packedLayout
        val byId = HashMap<String, GlassRegisteredIsland>(cmd.islands.size)
        for (isl in cmd.islands) byId[isl.id] = isl

        // Only sample live-capture bounds when OES capture actually latched into FBO 0;
        // fallback base/proxy renders ALWAYS sample proxy viewport coordinates.
        val useCaptureBounds = useLiveOesBounds && cmd.captureWidthPx > 1f && cmd.captureHeightPx > 1f
        val sampleLeft = if (useCaptureBounds) cmd.captureLeftPx else 0f
        val sampleTop = if (useCaptureBounds) cmd.captureTopPx else 0f
        val sampleW = (if (useCaptureBounds) cmd.captureWidthPx else cmd.viewportWidthPx).coerceAtLeast(1f)
        val sampleH = (if (useCaptureBounds) cmd.captureHeightPx else cmd.viewportHeightPx).coerceAtLeast(1f)
        val aw = layout.atlasWidth.toFloat()
        val ah = layout.atlasHeight.toFloat()

        var renderedCount = 0
        atlasFloatBuf.clear()
        for (slot in layout.slots) {
            if (renderedCount >= MAX_ATLAS_ISLANDS) break
            val isl = byId[slot.id] ?: continue
            val halfW = (slot.atlasWidth - slot.padPx * 2) * 0.5f
            val halfH = (slot.atlasHeight - slot.padPx * 2) * 0.5f
            val pad = slot.padPx.toFloat()
            val radAtlas = slot.cornerRadiusPx * slot.slotScale

            val aL = 2f * (slot.atlasX / aw) - 1f
            val aR = 2f * ((slot.atlasX + slot.atlasWidth) / aw) - 1f
            val aT = 1f - 2f * (slot.atlasY / ah)
            val aB = 1f - 2f * ((slot.atlasY + slot.atlasHeight) / ah)

            val mScreen = slot.recordedShadowMarginPx
            val uL = (slot.recordedRootLeftPx - sampleLeft - mScreen) / sampleW
            val uR = (slot.recordedRootLeftPx + slot.recordedWidthPx - sampleLeft + mScreen) / sampleW
            val vT = (slot.recordedRootTopPx - sampleTop - mScreen) / sampleH
            val vB = (slot.recordedRootTopPx + slot.recordedHeightPx - sampleTop + mScreen) / sampleH

            putAtlasQuad(
                aL, aR, aT, aB, halfW + pad, halfH + pad, uL, uR, vT, vB,
                halfW, halfH, radAtlas, slot.cornerExponent, isl.style, pad,
            )
            renderedCount++
        }
        if (renderedCount == 0) return
        atlasFloatBuf.flip()

        val prog = res.atlasProgram
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, blurredTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uBlurredTex"), 0)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(prog, "uBlurTexelSize"),
            1f / blurredW.coerceAtLeast(1),
            1f / blurredH.coerceAtLeast(1),
        )
        // 16dp curved-bezel refraction amplitude in aspect-ratio-corrected UV coordinates (matching Phone Path A)
        val refractPx = 16f * cmd.density.coerceIn(0.75f, 5.0f)
        GLES30.glUniform2f(
            GLES30.glGetUniformLocation(prog, "uRefractScaleUv"),
            (refractPx / sampleW).coerceIn(0.004f, 0.045f),
            (refractPx / sampleH).coerceIn(0.004f, 0.045f),
        )

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, res.atlasVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, renderedCount * 6 * 34 * 4, atlasFloatBuf, GLES30.GL_STREAM_DRAW)
        val stride = 34 * 4
        for (idx in 0..9) GLES30.glEnableVertexAttribArray(idx)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, stride, 8)
        GLES30.glVertexAttribPointer(2, 2, GLES30.GL_FLOAT, false, stride, 16)
        GLES30.glVertexAttribPointer(3, 4, GLES30.GL_FLOAT, false, stride, 24)
        GLES30.glVertexAttribPointer(4, 4, GLES30.GL_FLOAT, false, stride, 40)
        GLES30.glVertexAttribPointer(5, 4, GLES30.GL_FLOAT, false, stride, 56)
        GLES30.glVertexAttribPointer(6, 4, GLES30.GL_FLOAT, false, stride, 72)
        GLES30.glVertexAttribPointer(7, 4, GLES30.GL_FLOAT, false, stride, 88)
        GLES30.glVertexAttribPointer(8, 4, GLES30.GL_FLOAT, false, stride, 104)
        GLES30.glVertexAttribPointer(9, 4, GLES30.GL_FLOAT, false, stride, 120)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, renderedCount * 6)
        for (idx in 0..9) GLES30.glDisableVertexAttribArray(idx)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawKawaseFirstDown(
        srcTexId: Int,
        halfPxX: Float,
        halfPxY: Float,
        spread: Float,
        vibrancy: Float,
        highlightKnee: Float,
    ) {
        val prog = res.kawaseFirstProgram
        GLES30.glUseProgram(prog)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(prog, "uSrcTex"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(prog, "uHalfPixel"), halfPxX, halfPxY)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uSpread"), spread)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uVibrancy"), vibrancy)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(prog, "uHighlightKnee"), highlightKnee)
        drawFullscreenQuad(flipUvY = false)
    }

    private fun drawKawaseStep(program: Int, srcTexId: Int, width: Int, height: Int, spread: Float) {
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, srcTexId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uSrcTex"), 0)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uHalfPixel"), 0.5f / width.coerceAtLeast(1), 0.5f / height.coerceAtLeast(1))
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSpread"), spread)
        drawFullscreenQuad(flipUvY = false)
    }

    private fun drawFullscreenQuad(flipUvY: Boolean) {
        val topV = if (flipUvY) 0f else 1f
        val botV = if (flipUvY) 1f else 0f
        quadFloatBuf.clear()
        quadFloatBuf.put(-1f).put(-1f).put(0f).put(botV)
        quadFloatBuf.put(1f).put(-1f).put(1f).put(botV)
        quadFloatBuf.put(-1f).put(1f).put(0f).put(topV)
        quadFloatBuf.put(1f).put(1f).put(1f).put(topV)
        quadFloatBuf.flip()

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, res.quadVbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, 16 * 4, quadFloatBuf, GLES30.GL_STREAM_DRAW)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, 0)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, 8)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun putProxyVertex(
        ndcX: Float, ndcY: Float, lx: Float, ly: Float,
        hw: Float, hh: Float, rad: Float, soft: Float,
        r: Float, g: Float, b: Float, a: Float,
    ) {
        proxyFloatBuf.put(ndcX).put(ndcY).put(lx).put(ly)
            .put(hw).put(hh).put(rad).put(soft)
            .put(r).put(g).put(b).put(a)
    }

    private fun putAtlasQuad(
        aL: Float, aR: Float, aT: Float, aB: Float,
        lw: Float, lh: Float,
        uL: Float, uR: Float, vT: Float, vB: Float,
        halfW: Float, halfH: Float, rad: Float, exp: Float,
        s: GlassIslandStyleSpec, pad: Float,
    ) {
        putAtlasV(aL, aT, -lw, -lh, uL, vT, halfW, halfH, rad, exp, s, pad)
        putAtlasV(aR, aT, lw, -lh, uR, vT, halfW, halfH, rad, exp, s, pad)
        putAtlasV(aR, aB, lw, lh, uR, vB, halfW, halfH, rad, exp, s, pad)
        putAtlasV(aL, aT, -lw, -lh, uL, vT, halfW, halfH, rad, exp, s, pad)
        putAtlasV(aR, aB, lw, lh, uR, vB, halfW, halfH, rad, exp, s, pad)
        putAtlasV(aL, aB, -lw, lh, uL, vB, halfW, halfH, rad, exp, s, pad)
    }

    private fun putAtlasV(
        nx: Float, ny: Float, lx: Float, ly: Float, u: Float, v: Float,
        hw: Float, hh: Float, rad: Float, exp: Float, s: GlassIslandStyleSpec, pad: Float,
    ) {
        atlasFloatBuf.put(nx).put(ny).put(lx).put(ly).put(u).put(v)
            .put(hw).put(hh).put(rad).put(exp)
        putRgba(atlasFloatBuf, s.bodyTopArgb)
        putRgba(atlasFloatBuf, s.bodyBottomArgb)
        putRgba(atlasFloatBuf, s.rimTopArgb)
        putRgba(atlasFloatBuf, s.rimBottomArgb)
        val sr = ((s.shadowArgb ushr 16) and 0xFF) / 255f
        val sg = ((s.shadowArgb ushr 8) and 0xFF) / 255f
        val sb = (s.shadowArgb and 0xFF) / 255f
        atlasFloatBuf.put(sr).put(sg).put(sb).put(s.shadowAlpha)
        atlasFloatBuf.put(pad).put(s.refractionStrength).put(s.meniscusBoost).put(s.chromaticDispersion)
    }

    private fun setUniformColor(program: Int, name: String, argb: Int) {
        val a = ((argb ushr 24) and 0xFF) / 255f
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        GLES30.glUniform4f(GLES30.glGetUniformLocation(program, name), r, g, b, a)
    }

    private fun putRgba(buf: FloatBuffer, argb: Int) {
        val a = ((argb ushr 24) and 0xFF) / 255f
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f
        buf.put(r).put(g).put(b).put(a)
    }

    companion object {
        private const val MAX_ATLAS_ISLANDS = 24

        private fun allocateFloatBuffer(floats: Int): FloatBuffer =
            ByteBuffer.allocateDirect(floats * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
    }
}
