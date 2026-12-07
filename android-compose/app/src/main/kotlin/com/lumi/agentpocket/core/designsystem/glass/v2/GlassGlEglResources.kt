package com.lumi.agentpocket.core.designsystem.glass.v2

import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.HardwareBuffer
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGL15
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.EGLSync
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.Build
import android.view.Surface
import androidx.annotation.RequiresApi
import kotlin.math.max

/**
 * Thread-safe handle wrapping the GPU Surface backed by `SurfaceTexture(GL_TEXTURE_EXTERNAL_OES)`.
 * UI thread acquires [lock] before `lockHardwareCanvas()` so GL teardown never releases mid-draw.
 */
internal class GlassCaptureSurfaceHandle(
    val surface: Surface,
    val width: Int,
    val height: Int,
    val generation: Int,
) {
    val lock = Any()

    @Volatile
    var released: Boolean = false
}

/**
 * Owns EGL14/EGL15 context, ImageReader(HardwareBuffer) surfaces, Dual-Kawase pyramid FBOs, VBOs,
 * and compiled shader programs on the GlassGLThread.
 */
@RequiresApi(Build.VERSION_CODES.Q)
internal class GlassGlEglResources {
    var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private set
    private var eglConfig: EGLConfig? = null
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    var pbufferSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private set
    var atlasReader: ImageReader? = null
        private set
    var atlasEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private set
    var modalReader: ImageReader? = null
        private set
    var modalEglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private set
    private var modalSurfaceW = 0
    private var modalSurfaceH = 0

    val atlasRing = GlassSlotRing<Image>(maxRetained = 2) { image -> runCatching { image.close() } }
    val modalRing = GlassSlotRing<Image>(maxRetained = 2) { image -> runCatching { image.close() } }

    var baseTexId = 0
        private set
    private var uploadedBaseRevision = -1
    private var modalSrcTexId = 0

    var oesTexId = 0
        private set
    private var captureSurfaceTexture: SurfaceTexture? = null
    private var captureSurfaceHandle: GlassCaptureSurfaceHandle? = null
    private var captureGeneration = 0
    private var latchedSurfaceGeneration = 0
    private var hasLatchedLiveFrame = false

    private var proxyW = 0
    private var proxyH = 0
    val fboIds = IntArray(6) // 0=proxy, 1=d1, 2=d2, 3=d3, 4=u1, 5=u2
    val fboTexIds = IntArray(6)
    val fboWidths = IntArray(6)
    val fboHeights = IntArray(6)

    var oesCopyProgram = 0
        private set
    var baseProgram = 0
        private set
    var proxyProgram = 0
        private set
    var kawaseFirstProgram = 0
        private set
    var kawaseDownProgram = 0
        private set
    var kawaseUpProgram = 0
        private set
    var atlasProgram = 0
        private set
    var modalProgram = 0
        private set

    var quadVbo = 0
        private set
    var proxyVbo = 0
        private set
    var atlasVbo = 0
        private set

    fun ensureInitialized(onDegraded: () -> Unit): Boolean {
        if (eglContext != EGL14.EGL_NO_CONTEXT && atlasEglSurface != EGL14.EGL_NO_SURFACE) {
            return makeCurrent(pbufferSurface, onDegraded)
        }
        val dpy = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (dpy == EGL14.EGL_NO_DISPLAY) {
            onDegraded()
            return false
        }
        val ver = IntArray(2)
        if (!EGL14.eglInitialize(dpy, ver, 0, ver, 1)) {
            onDegraded()
            return false
        }
        eglDisplay = dpy

        val cfg = chooseConfig(dpy, EGL15.EGL_OPENGL_ES3_BIT)
            ?: chooseConfig(dpy, EGL14.EGL_OPENGL_ES2_BIT)
            ?: run {
                onDegraded()
                return false
            }
        eglConfig = cfg

        val ctx = EGL14.eglCreateContext(
            dpy, cfg, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0,
        )
        if (ctx == null || ctx == EGL14.EGL_NO_CONTEXT) {
            onDegraded()
            return false
        }
        eglContext = ctx

        val pb = EGL14.eglCreatePbufferSurface(
            dpy, cfg, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        if (pb == null || pb == EGL14.EGL_NO_SURFACE) {
            onDegraded()
            return false
        }
        pbufferSurface = pb
        if (!makeCurrent(pb, onDegraded)) return false

        val reader = ImageReader.newInstance(
            GlassAtlasPacker.DEFAULT_ATLAS_WIDTH,
            GlassAtlasPacker.DEFAULT_ATLAS_HEIGHT,
            PixelFormat.RGBA_8888,
            MAX_ATLAS_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val surf = EGL14.eglCreateWindowSurface(dpy, cfg, reader.surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (surf == null || surf == EGL14.EGL_NO_SURFACE) {
            reader.close()
            onDegraded()
            return false
        }
        atlasReader = reader
        atlasEglSurface = surf

        oesCopyProgram = linkProgram(GlassKawaseShaders.FULLSCREEN_QUAD_VS, GlassKawaseShaders.OES_COPY_FS)
        if (oesCopyProgram == 0) {
            oesCopyProgram = linkProgram(GlassKawaseShaders.OES_COPY_VS_LEGACY, GlassKawaseShaders.OES_COPY_FS_LEGACY)
        }
        baseProgram = linkProgram(GlassKawaseShaders.FULLSCREEN_QUAD_VS, GlassKawaseShaders.BASE_COPY_FS)
        proxyProgram = linkProgram(GlassKawaseShaders.PROXY_RECT_VS, GlassKawaseShaders.PROXY_RECT_FS)
        kawaseFirstProgram = linkProgram(GlassKawaseShaders.FULLSCREEN_QUAD_VS, GlassKawaseShaders.KAWASE_FIRST_DOWN_FS)
        kawaseDownProgram = linkProgram(GlassKawaseShaders.FULLSCREEN_QUAD_VS, GlassKawaseShaders.KAWASE_DOWN_FS)
        kawaseUpProgram = linkProgram(GlassKawaseShaders.FULLSCREEN_QUAD_VS, GlassKawaseShaders.KAWASE_UP_FS)
        atlasProgram = linkProgram(GlassKawaseShaders.ATLAS_ISLAND_VS, GlassKawaseShaders.ATLAS_ISLAND_FS)
        modalProgram = linkProgram(GlassKawaseShaders.MODAL_QUAD_VS, GlassKawaseShaders.MODAL_FINISH_FS)
        if (
            baseProgram == 0 || proxyProgram == 0 || kawaseFirstProgram == 0 ||
            kawaseDownProgram == 0 || kawaseUpProgram == 0 || atlasProgram == 0 || modalProgram == 0
        ) {
            onDegraded()
            return false
        }

        val bufs = IntArray(3)
        GLES30.glGenBuffers(3, bufs, 0)
        quadVbo = bufs[0]
        proxyVbo = bufs[1]
        atlasVbo = bufs[2]
        return true
    }

    fun ensureModalSurface(width: Int, height: Int): Boolean {
        if (modalReader != null && modalEglSurface != EGL14.EGL_NO_SURFACE &&
            modalSurfaceW == width && modalSurfaceH == height
        ) {
            return true
        }
        modalRing.clearAll()
        if (modalEglSurface != EGL14.EGL_NO_SURFACE) {
            EGL14.eglDestroySurface(eglDisplay, modalEglSurface)
            modalEglSurface = EGL14.EGL_NO_SURFACE
        }
        modalReader?.close()
        modalReader = null

        val cfg = eglConfig ?: return false
        val reader = ImageReader.newInstance(
            width, height, PixelFormat.RGBA_8888, MAX_MODAL_IMAGES,
            HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE or HardwareBuffer.USAGE_GPU_COLOR_OUTPUT,
        )
        val surf = EGL14.eglCreateWindowSurface(eglDisplay, cfg, reader.surface, intArrayOf(EGL14.EGL_NONE), 0)
        if (surf == null || surf == EGL14.EGL_NO_SURFACE) {
            reader.close()
            return false
        }
        modalReader = reader
        modalEglSurface = surf
        modalSurfaceW = width
        modalSurfaceH = height
        return true
    }

    fun ensurePyramidFbos(baseW: Int, baseH: Int, onDegraded: () -> Unit): Boolean {
        if (proxyW == baseW && proxyH == baseH && fboIds[0] != 0) return true
        destroyPyramidFbos()

        val ws = intArrayOf(baseW, max(8, baseW / 2), max(8, baseW / 4), max(8, baseW / 8), max(8, baseW / 4), max(8, baseW / 2))
        val hs = intArrayOf(baseH, max(8, baseH / 2), max(8, baseH / 4), max(8, baseH / 8), max(8, baseH / 4), max(8, baseH / 2))
        GLES30.glGenFramebuffers(6, fboIds, 0)
        GLES30.glGenTextures(6, fboTexIds, 0)
        for (i in 0 until 6) {
            fboWidths[i] = ws[i]
            fboHeights[i] = hs[i]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, fboTexIds[i])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexImage2D(
                GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA8, ws[i], hs[i], 0,
                GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null,
            )
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[i])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D, fboTexIds[i], 0,
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                destroyPyramidFbos()
                onDegraded()
                return false
            }
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        proxyW = baseW
        proxyH = baseH
        return true
    }

    fun uploadBaseTextureIfNeeded(bitmap: Bitmap?, baseRevision: Int) {
        if (bitmap == null || (baseRevision == uploadedBaseRevision && baseTexId != 0)) return
        if (baseTexId == 0) baseTexId = createLinearTexture()
        val uploadBmp = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
        } else bitmap
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, baseTexId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBmp, 0)
        if (uploadBmp !== bitmap) uploadBmp.recycle()
        uploadedBaseRevision = baseRevision
    }

    fun uploadModalSourceTexture(bitmap: Bitmap): Boolean {
        if (modalSrcTexId == 0) modalSrcTexId = createLinearTexture()
        val uploadBmp = if (bitmap.config == Bitmap.Config.HARDWARE) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else bitmap
        if (uploadBmp == null) return false
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, modalSrcTexId)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, uploadBmp, 0)
        if (uploadBmp !== bitmap) uploadBmp.recycle()
        return true
    }

    fun modalSourceTextureId(): Int = modalSrcTexId

    fun ensureCaptureSurface(width: Int, height: Int, onDegraded: () -> Unit): GlassCaptureSurfaceHandle? {
        if (width < 4 || height < 4) return null
        if (!makeCurrent(pbufferSurface, onDegraded)) return null
        val existing = captureSurfaceHandle
        if (existing != null && !existing.released && existing.surface.isValid &&
            existing.width == width && existing.height == height
        ) {
            return existing
        }
        destroyCaptureSurface()
        if (oesTexId == 0) {
            val tex = IntArray(1)
            GLES30.glGenTextures(1, tex, 0)
            oesTexId = tex[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oesTexId)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, 0)
        }
        return try {
            val st = SurfaceTexture(oesTexId).apply {
                setDefaultBufferSize(width, height)
            }
            val surf = Surface(st)
            val handle = GlassCaptureSurfaceHandle(
                surface = surf,
                width = width,
                height = height,
                generation = ++captureGeneration,
            )
            captureSurfaceTexture = st
            captureSurfaceHandle = handle
            handle
        } catch (_: Throwable) {
            destroyCaptureSurface()
            null
        }
    }

    fun updateCaptureTexture(
        stMatrixOut: FloatArray,
        expectedSurfaceGeneration: Int,
        expectedBufWidth: Int,
        expectedBufHeight: Int,
    ): Boolean {
        val st = captureSurfaceTexture ?: return false
        val handle = captureSurfaceHandle ?: return false
        if (oesTexId == 0 || handle.released) return false
        if (expectedSurfaceGeneration > 0 && handle.generation != expectedSurfaceGeneration) return false
        if (handle.width != expectedBufWidth || handle.height != expectedBufHeight) return false
        return try {
            st.updateTexImage()
            st.getTransformMatrix(stMatrixOut)
            latchedSurfaceGeneration = handle.generation
            hasLatchedLiveFrame = true
            true
        } catch (_: Throwable) {
            false
        }
    }

    fun hasLatchedCaptureFor(
        surfaceGeneration: Int,
        bufWidth: Int,
        bufHeight: Int,
    ): Boolean {
        val handle = captureSurfaceHandle ?: return false
        return hasLatchedLiveFrame &&
            !handle.released &&
            handle.generation == surfaceGeneration &&
            latchedSurfaceGeneration == surfaceGeneration &&
            handle.width == bufWidth &&
            handle.height == bufHeight
    }

    private fun destroyCaptureSurface() {
        val old = captureSurfaceHandle
        captureSurfaceHandle = null
        latchedSurfaceGeneration = 0
        hasLatchedLiveFrame = false
        if (old != null) {
            synchronized(old.lock) {
                old.released = true
                runCatching { old.surface.release() }
            }
        }
        runCatching { captureSurfaceTexture?.release() }
        captureSurfaceTexture = null
    }

    fun bindFbo(index: Int, onDegraded: () -> Unit): Boolean {
        if (index == 0 && !makeCurrent(pbufferSurface, onDegraded)) return false
        val fbo = fboIds.getOrNull(index) ?: 0
        if (fbo == 0 || fboWidths[index] <= 0 || fboHeights[index] <= 0) return false
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo)
        GLES30.glViewport(0, 0, fboWidths[index], fboHeights[index])
        return true
    }

    fun makeCurrent(surface: EGLSurface, onDegraded: () -> Unit): Boolean {
        if (eglDisplay == EGL14.EGL_NO_DISPLAY || eglContext == EGL14.EGL_NO_CONTEXT || surface == EGL14.EGL_NO_SURFACE) {
            return false
        }
        if (!EGL14.eglMakeCurrent(eglDisplay, surface, surface, eglContext)) {
            if (EGL14.eglGetError() == EGL14.EGL_CONTEXT_LOST) onDegraded()
            return false
        }
        return true
    }

    fun waitSyncSafely(sync: EGLSync?) {
        if (sync == null || sync == EGL15.EGL_NO_SYNC) {
            GLES30.glFinish()
            return
        }
        EGL15.eglClientWaitSync(eglDisplay, sync, EGL15.EGL_SYNC_FLUSH_COMMANDS_BIT, SYNC_TIMEOUT_NS)
        EGL15.eglDestroySync(eglDisplay, sync)
    }

    fun destroySyncSafely(sync: EGLSync?) {
        if (sync != null && sync != EGL15.EGL_NO_SYNC && eglDisplay != EGL14.EGL_NO_DISPLAY) {
            EGL15.eglDestroySync(eglDisplay, sync)
        }
    }

    fun tearDown() {
        destroyCaptureSurface()
        atlasRing.clearAll()
        modalRing.clearAll()
        if (eglDisplay != EGL14.EGL_NO_DISPLAY) {
            if (pbufferSurface != EGL14.EGL_NO_SURFACE && eglContext != EGL14.EGL_NO_CONTEXT) {
                EGL14.eglMakeCurrent(eglDisplay, pbufferSurface, pbufferSurface, eglContext)
                destroyPyramidFbos()
                val texs = intArrayOf(baseTexId, modalSrcTexId, oesTexId).filter { it != 0 }.toIntArray()
                if (texs.isNotEmpty()) GLES30.glDeleteTextures(texs.size, texs, 0)
                baseTexId = 0
                modalSrcTexId = 0
                oesTexId = 0
                uploadedBaseRevision = -1

                val bufs = intArrayOf(quadVbo, proxyVbo, atlasVbo).filter { it != 0 }.toIntArray()
                if (bufs.isNotEmpty()) GLES30.glDeleteBuffers(bufs.size, bufs, 0)
                quadVbo = 0
                proxyVbo = 0
                atlasVbo = 0

                listOf(
                    oesCopyProgram, baseProgram, proxyProgram, kawaseFirstProgram,
                    kawaseDownProgram, kawaseUpProgram, atlasProgram, modalProgram,
                ).forEach { if (it != 0) GLES30.glDeleteProgram(it) }
                oesCopyProgram = 0
                baseProgram = 0
                proxyProgram = 0
                kawaseFirstProgram = 0
                kawaseDownProgram = 0
                kawaseUpProgram = 0
                atlasProgram = 0
                modalProgram = 0
            }
            EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (atlasEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, atlasEglSurface)
            if (modalEglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, modalEglSurface)
            if (pbufferSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay, pbufferSurface)
            if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay, eglContext)
            EGL14.eglTerminate(eglDisplay)
        }
        atlasEglSurface = EGL14.EGL_NO_SURFACE
        modalEglSurface = EGL14.EGL_NO_SURFACE
        pbufferSurface = EGL14.EGL_NO_SURFACE
        eglContext = EGL14.EGL_NO_CONTEXT
        eglDisplay = EGL14.EGL_NO_DISPLAY
        eglConfig = null
        atlasReader?.close()
        atlasReader = null
        modalReader?.close()
        modalReader = null
        modalSurfaceW = 0
        modalSurfaceH = 0
    }

    private fun destroyPyramidFbos() {
        if (fboIds[0] != 0) GLES30.glDeleteFramebuffers(6, fboIds, 0)
        if (fboTexIds[0] != 0) GLES30.glDeleteTextures(6, fboTexIds, 0)
        fboIds.fill(0)
        fboTexIds.fill(0)
        proxyW = 0
        proxyH = 0
    }

    private fun chooseConfig(display: EGLDisplay, renderableType: Int): EGLConfig? {
        val attribs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, renderableType,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val ok = EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, numConfigs, 0)
        return if (ok && numConfigs[0] > 0) configs[0] else null
    }

    private fun createLinearTexture(): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        return tex[0]
    }

    private fun linkProgram(vsSource: String, fsSource: String): Int {
        val vs = compileShader(GLES30.GL_VERTEX_SHADER, vsSource)
        if (vs == 0) return 0
        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fsSource)
        if (fs == 0) {
            GLES30.glDeleteShader(vs)
            return 0
        }
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vs)
        GLES30.glAttachShader(prog, fs)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vs)
        GLES30.glDeleteShader(fs)
        val linked = IntArray(1)
        GLES30.glGetProgramiv(prog, GLES30.GL_LINK_STATUS, linked, 0)
        if (linked[0] == 0) {
            GLES30.glDeleteProgram(prog)
            return 0
        }
        return prog
    }

    private fun compileShader(type: Int, source: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, source)
        GLES30.glCompileShader(shader)
        val compiled = IntArray(1)
        GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, compiled, 0)
        if (compiled[0] == 0) {
            GLES30.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    companion object {
        const val MAX_ATLAS_IMAGES = 4
        const val MAX_MODAL_IMAGES = 3
        private const val SYNC_TIMEOUT_NS = 25_000_000L
    }
}
