package com.lumi.agentpocket.material.engine

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.opengl.EGLImageKHR
import androidx.opengl.EGLExt
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Uniform inputs for rendering a v3 GLES 3.0 `.frag` shader into a GPU [HardwareBuffer].
 */
public data class Gles3ShaderRenderRequest(
    val fragSource: String,
    val widthPx: Int,
    val heightPx: Int,
    val originXPx: Float = 0f,
    val originYPx: Float = 0f,
    val viewportWidthPx: Float = widthPx.toFloat(),
    val viewportHeightPx: Float = heightPx.toFloat(),
    val tiltX: Float = 0f,
    val tiltY: Float = 0f,
    val radiiPx: FloatArray = floatArrayOf(0f, 0f, 0f, 0f),
    val baseColor: Color = Color(0xFF1B2330),
    val accentColor: Color = Color(0xFF6BA6FF),
    val isNight: Boolean = true,
    val isRecessed: Boolean = false,
    val hasAccentEdge: Boolean = false,
    val params: UiMaterialParamsV3 = UiMaterialParamsV3.DEFAULT,
    val density: Float = 2f,
) {
    public fun cacheKey(): String {
        val sha = V3MaterialTheme.sha256Hex(fragSource).take(16)
        val wBucket = ((widthPx + 7) / 8) * 8
        val hBucket = ((heightPx + 7) / 8) * 8
        val r0 = radiiPx.getOrElse(0) { 0f }.toInt()
        val tx = (tiltX * 12f).toInt()
        val ty = (tiltY * 12f).toInt()
        return "$sha:${wBucket}x${hBucket}:r$r0:t${tx}_${ty}:b${baseColor.toArgb()}:a${accentColor.toArgb()}:n$isNight:rec$isRecessed:acc$hasAccentEdge:${params.hashCode()}"
    }
}

/**
 * Cross-version Android 12 (API 31+) & Android 13–16 OpenGL ES 3.0 offscreen material renderer.
 *
 * Uses `androidx.graphics:graphics-core` (`EGLExt.eglCreateImageFromHardwareBuffer`) +
 * `HardwareBuffer` + `Bitmap.wrapHardwareBuffer()` to render arbitrary hot-pushed GLSL ES 3.00
 * `.frag` shaders directly on the GPU with ZERO CPU pixel readback (`glReadPixels`) and ZERO
 * `TextureView` Z-order glitches inside Jetpack Compose.
 */
public object Gles3HardwareBufferRenderer {
    private const val MAX_RENDER_DIM_PX = 1280
    private const val MAX_BITMAP_CACHE = 40
    private const val MAX_PROGRAM_CACHE = 24
    private const val MAX_ERROR_CACHE = 32

    private const val FULLSCREEN_VERTEX_SHADER: String = """#version 300 es
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
"""

    private val quadVertices: FloatBuffer by lazy {
        val data = floatArrayOf(
            -1f, -1f,
            1f, -1f,
            -1f, 1f,
            1f, 1f,
        )
        ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .put(data)
            .apply { position(0) }
    }

    private val lock = Any()
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var glInitialized = false
    private var vertexShaderId = 0

    private val programCache = LinkedHashMap<String, Int>(16, 0.75f, true)
    private val failedShaderErrors = LinkedHashMap<String, String>(16, 0.75f, true)
    private val bitmapCache = LinkedHashMap<String, ImageBitmap>(MAX_BITMAP_CACHE, 0.75f, true)

    @Volatile
    public var lastCompileError: String? = null
        private set

    public fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    public fun cachedCompileError(fragSource: String): String? {
        val sha = V3MaterialTheme.sha256Hex(fragSource)
        synchronized(failedShaderErrors) { return failedShaderErrors[sha] }
    }

    public fun clearCaches() {
        synchronized(bitmapCache) { bitmapCache.clear() }
        synchronized(failedShaderErrors) { failedShaderErrors.clear() }
        lastCompileError = null
    }

    /**
     * Renders [request] asynchronously on the dedicated GLES 3.0 worker thread and returns
     * a zero-copy GPU-backed [ImageBitmap] (or `null` if API < 31 or shader compilation fails).
     */
    public fun renderAsync(
        request: Gles3ShaderRenderRequest,
        onResult: (ImageBitmap?) -> Unit,
    ) {
        if (!isSupported()) {
            onResult(null)
            return
        }
        val cleanFrag = V3MaterialTheme.sanitizeGlsl300Es(request.fragSource)
        if (cleanFrag == null) {
            onResult(null)
            return
        }
        val key = request.cacheKey()
        synchronized(bitmapCache) {
            bitmapCache[key]?.let { cached ->
                onResult(cached)
                return
            }
        }
        val handler = ensureWorker()
        handler.post {
            val rendered = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                renderOnGlThreadApi31(request.copy(fragSource = cleanFrag), key)
            } else {
                null
            }
            onResult(rendered)
        }
    }

    /**
     * Synchronous helper for tests / off-main-thread callers.
     */
    public fun renderBlocking(request: Gles3ShaderRenderRequest, timeoutMs: Long = 2_000L): ImageBitmap? {
        if (!isSupported()) return null
        val latch = CountDownLatch(1)
        var out: ImageBitmap? = null
        renderAsync(request) {
            out = it
            latch.countDown()
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return out
    }

    private fun ensureWorker(): Handler {
        synchronized(lock) {
            workerHandler?.let { return it }
            val thread = HandlerThread("PocketGles3Material").apply { start() }
            val handler = Handler(thread.looper)
            workerThread = thread
            workerHandler = handler
            return handler
        }
    }

    private fun ensureGlContext(): Boolean {
        if (glInitialized) return true
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return false
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return false

        val configAttrs = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, 0x00000040, // EGL_OPENGL_ES3_BIT_KHR
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        if (!EGL14.eglChooseConfig(display, configAttrs, 0, configs, 0, 1, numConfigs, 0) || numConfigs[0] <= 0) {
            return false
        }
        val config = configs[0] ?: return false
        val contextAttrs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        val context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttrs, 0)
        if (context == EGL14.EGL_NO_CONTEXT) return false

        val pbufferAttrs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        val surface = EGL14.eglCreatePbufferSurface(display, config, pbufferAttrs, 0)
        if (surface == EGL14.EGL_NO_SURFACE) return false
        if (!EGL14.eglMakeCurrent(display, surface, surface, context)) return false

        val vs = compileShader(GLES30.GL_VERTEX_SHADER, FULLSCREEN_VERTEX_SHADER)
        if (vs == 0) return false

        eglDisplay = display
        eglContext = context
        eglSurface = surface
        vertexShaderId = vs
        glInitialized = true
        return true
    }

    private fun compileShader(type: Int, source: String): Int {
        val id = GLES30.glCreateShader(type)
        if (id == 0) return 0
        GLES30.glShaderSource(id, source)
        GLES30.glCompileShader(id)
        val status = IntArray(1)
        GLES30.glGetShaderiv(id, GLES30.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            lastCompileError = GLES30.glGetShaderInfoLog(id).orEmpty().ifBlank { "GLSL compile failed" }
            GLES30.glDeleteShader(id)
            return 0
        }
        return id
    }

    private fun resolveProgram(fragSource: String): Int {
        val sha = V3MaterialTheme.sha256Hex(fragSource)
        synchronized(failedShaderErrors) {
            if (failedShaderErrors.containsKey(sha)) return 0
        }
        programCache[sha]?.let { return it }

        val fs = compileShader(GLES30.GL_FRAGMENT_SHADER, fragSource)
        if (fs == 0) {
            recordCompileFailure(sha, lastCompileError ?: "Fragment shader compile failed")
            return 0
        }
        val program = GLES30.glCreateProgram()
        if (program == 0) {
            GLES30.glDeleteShader(fs)
            return 0
        }
        GLES30.glAttachShader(program, vertexShaderId)
        GLES30.glAttachShader(program, fs)
        GLES30.glLinkProgram(program)
        GLES30.glDeleteShader(fs)

        val linkStatus = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            val err = GLES30.glGetProgramInfoLog(program).orEmpty().ifBlank { "GLSL link failed" }
            GLES30.glDeleteProgram(program)
            recordCompileFailure(sha, err)
            return 0
        }

        programCache[sha] = program
        while (programCache.size > MAX_PROGRAM_CACHE) {
            val eldestKey = programCache.keys.iterator().next()
            val eldestProg = programCache.remove(eldestKey)
            if (eldestProg != null && eldestProg != 0) GLES30.glDeleteProgram(eldestProg)
        }
        return program
    }

    private fun recordCompileFailure(sha: String, message: String) {
        lastCompileError = message
        synchronized(failedShaderErrors) {
            failedShaderErrors[sha] = message
            while (failedShaderErrors.size > MAX_ERROR_CACHE) {
                failedShaderErrors.remove(failedShaderErrors.keys.iterator().next())
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun renderOnGlThreadApi31(request: Gles3ShaderRenderRequest, cacheKey: String): ImageBitmap? {
        if (!ensureGlContext()) return null
        val program = resolveProgram(request.fragSource)
        if (program == 0) return null

        val safeW = request.widthPx.coerceIn(16, MAX_RENDER_DIM_PX)
        val safeH = request.heightPx.coerceIn(16, MAX_RENDER_DIM_PX)
        val buffer = HardwareBuffer.create(
            safeW,
            safeH,
            HardwareBuffer.RGBA_8888,
            1,
            HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE,
        )

        var eglImage: EGLImageKHR? = null
        val texIds = IntArray(1)
        val fboIds = IntArray(1)
        try {
            eglImage = EGLExt.eglCreateImageFromHardwareBuffer(eglDisplay, buffer) ?: return null
            GLES30.glGenTextures(1, texIds, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texIds[0])
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            EGLExt.glEGLImageTargetTexture2DOES(GLES30.GL_TEXTURE_2D, eglImage)

            GLES30.glGenFramebuffers(1, fboIds, 0)
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fboIds[0])
            GLES30.glFramebufferTexture2D(
                GLES30.GL_FRAMEBUFFER,
                GLES30.GL_COLOR_ATTACHMENT0,
                GLES30.GL_TEXTURE_2D,
                texIds[0],
                0,
            )
            if (GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) != GLES30.GL_FRAMEBUFFER_COMPLETE) {
                return null
            }

            GLES30.glViewport(0, 0, safeW, safeH)
            GLES30.glUseProgram(program)
            bindUniforms(program, request, safeW.toFloat(), safeH.toFloat())

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 0, quadVertices)
            GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
            GLES30.glDisableVertexAttribArray(0)
            GLES30.glFinish()

            val hwBitmap = Bitmap.wrapHardwareBuffer(buffer, ColorSpace.get(ColorSpace.Named.SRGB)) ?: return null
            val imageBitmap = hwBitmap.asImageBitmap()
            synchronized(bitmapCache) {
                bitmapCache[cacheKey] = imageBitmap
                while (bitmapCache.size > MAX_BITMAP_CACHE) {
                    bitmapCache.remove(bitmapCache.keys.iterator().next())
                }
            }
            return imageBitmap
        } catch (_: Throwable) {
            return null
        } finally {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, 0)
            if (fboIds[0] != 0) GLES30.glDeleteFramebuffers(1, fboIds, 0)
            if (texIds[0] != 0) GLES30.glDeleteTextures(1, texIds, 0)
            if (eglImage != null) EGLExt.eglDestroyImageKHR(eglDisplay, eglImage)
            buffer.close()
        }
    }

    private fun bindUniforms(program: Int, req: Gles3ShaderRenderRequest, w: Float, h: Float) {
        fun loc(name: String): Int = GLES30.glGetUniformLocation(program, name)
        loc("uSize").takeIf { it >= 0 }?.let { GLES30.glUniform2f(it, w, h) }
        loc("uOrigin").takeIf { it >= 0 }?.let { GLES30.glUniform2f(it, req.originXPx, req.originYPx) }
        loc("uViewport").takeIf { it >= 0 }?.let {
            GLES30.glUniform2f(it, req.viewportWidthPx.coerceAtLeast(1f), req.viewportHeightPx.coerceAtLeast(1f))
        }
        loc("uTilt").takeIf { it >= 0 }?.let { GLES30.glUniform2f(it, req.tiltX, req.tiltY) }
        loc("uRadii").takeIf { it >= 0 }?.let {
            GLES30.glUniform4f(
                it,
                req.radiiPx.getOrElse(0) { 0f },
                req.radiiPx.getOrElse(1) { 0f },
                req.radiiPx.getOrElse(2) { 0f },
                req.radiiPx.getOrElse(3) { 0f },
            )
        }
        loc("uBaseColor").takeIf { it >= 0 }?.let {
            GLES30.glUniform3f(it, req.baseColor.red, req.baseColor.green, req.baseColor.blue)
        }
        loc("uAccentColor").takeIf { it >= 0 }?.let {
            GLES30.glUniform3f(it, req.accentColor.red, req.accentColor.green, req.accentColor.blue)
        }
        val p = req.params.clamped()
        loc("uParams").takeIf { it >= 0 }?.let {
            GLES30.glUniform4f(
                it,
                if (req.isNight) 1f else 0f,
                p.sheenGain,
                p.grainStrength,
                p.rimIntensity,
            )
        }
        loc("uMode").takeIf { it >= 0 }?.let {
            GLES30.glUniform4f(
                it,
                if (req.isRecessed) 1f else 0f,
                if (req.hasAccentEdge) 1f else 0f,
                p.roughness,
                (p.rimWidthDp * req.density).coerceAtLeast(1.5f),
            )
        }
    }
}
