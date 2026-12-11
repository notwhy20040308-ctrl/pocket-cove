package com.lumi.agentpocket

import android.content.Context
import android.graphics.Canvas
import android.widget.FrameLayout
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import com.lumi.agentpocket.core.theme.LocalAppLanguageContext
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.material.engine.LocalMaterialThemeV3
import com.lumi.agentpocket.ui.contract.host.LocalUiDialogHost
import com.lumi.agentpocket.ui.contract.host.LocalUiSkinDiagnosticHook
import com.lumi.agentpocket.ui.contract.plugin.LocalUiWidgetSlots
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// A composition exception invalidates its Recomposer. Keep the host and controllers on
// the activity composition, so recovery can dispose the failed tree and mount a fresh one.
@Composable
internal fun ThemeMount(
    skin: NativeSkin,
    recoveryGeneration: Int = 0,
    onMounted: () -> Unit,
    onFailure: (Exception) -> Unit,
    content: @Composable () -> Unit
) = key(recoveryGeneration) {
    val latestSkin = rememberUpdatedState(skin)
    val latestContent = rememberUpdatedState(content)
    val latestFailure = rememberUpdatedState(onFailure)
    val latestMounted = rememberUpdatedState(onMounted)
    val latestLocalizedContext = rememberUpdatedState(LocalAppLanguageContext.current)
    val latestDensity = rememberUpdatedState(LocalDensity.current)
    val latestDecorativeClock = rememberUpdatedState(LocalDecorativeClock.current)
    val latestPerfCapture = rememberUpdatedState(LocalPerformanceCaptureEnabled.current)
    val latestFrameMonitor = rememberUpdatedState(LocalPocketFrameMonitor.current)
    val latestPerformanceProfile = rememberUpdatedState(LocalPocketPerformanceProfile.current)
    val latestRenderPolicy = rememberUpdatedState(LocalRenderPolicy.current)
    val latestGlassRenderMode = rememberUpdatedState(LocalGlassRenderMode.current)
    val latestUiRenderPolicy = rememberUpdatedState(LocalUiRenderPolicy.current)
    val latestUiSurfaceProvider = rememberUpdatedState(LocalUiSurfaceProvider.current)
    val latestUiSkinTokens = rememberUpdatedState(LocalUiSkinTokens.current)
    val latestUiDialogHost = rememberUpdatedState(LocalUiDialogHost.current)
    val latestUiSkinDiagnosticHook = rememberUpdatedState(LocalUiSkinDiagnosticHook.current)
    val latestUiWidgetSlots = rememberUpdatedState(LocalUiWidgetSlots.current)
    val latestV3Catalog = rememberUpdatedState(LocalV3DynamicCatalog.current)
    val latestMaterialThemeV3 = rememberUpdatedState(LocalMaterialThemeV3.current)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            SkinFrame(context, { latestFailure.value(it) }).apply {
                mount {
                    val mountedSkin = latestSkin.value
                    if (TRACE_GLASS) GlassProbe.injectMountFailure(mountedSkin.id)
                    ProvideAppLanguageLocals(localizedContext = latestLocalizedContext.value) {
                        CompositionLocalProvider(
                            LocalDensity provides latestDensity.value,
                            LocalDecorativeClock provides latestDecorativeClock.value,
                            LocalPerformanceCaptureEnabled provides latestPerfCapture.value,
                            LocalPocketFrameMonitor provides latestFrameMonitor.value,
                            LocalPocketPerformanceProfile provides latestPerformanceProfile.value,
                            LocalRenderPolicy provides latestRenderPolicy.value,
                            LocalGlassRenderMode provides latestGlassRenderMode.value,
                            LocalUiRenderPolicy provides latestUiRenderPolicy.value,
                            LocalUiSurfaceProvider provides latestUiSurfaceProvider.value,
                            LocalUiSkinTokens provides latestUiSkinTokens.value,
                            LocalUiDialogHost provides latestUiDialogHost.value,
                            LocalUiSkinDiagnosticHook provides latestUiSkinDiagnosticHook.value,
                            LocalUiWidgetSlots provides latestUiWidgetSlots.value,
                            LocalV3DynamicCatalog provides latestV3Catalog.value,
                            LocalMaterialThemeV3 provides latestMaterialThemeV3.value,
                        ) {
                            latestContent.value()
                        }
                    }
                    LaunchedEffect(mountedSkin) { latestMounted.value() }
                }
            }
        },
        onRelease = { it.close() }
    )
}

private class SkinFrame(context: Context, val failure: (Exception) -> Unit) : FrameLayout(context) {
    private var failed = false
    private var closed = false
    private val errors = CoroutineExceptionHandler { _, e ->
        if (e is Exception) recover(e) else throw e
    }
    private val scope = CoroutineScope(AndroidUiDispatcher.CurrentThread + SupervisorJob() + errors)
    private val recomposer = Recomposer(scope.coroutineContext)
    private val view = ComposeView(context)

    private var render: (@Composable () -> Unit)? = null
    private var hostLifecycle: Lifecycle? = null
    private val clockObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = recomposer.resumeCompositionFrameClock()
        override fun onStop(owner: LifecycleOwner) = recomposer.pauseCompositionFrameClock()
    }

    fun mount(content: @Composable () -> Unit) {
        render = content
        view.setParentCompositionContext(recomposer)
        addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        scope.launch {
            try {
                recomposer.runRecomposeAndApplyChanges()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                recover(e)
            }
        }
    }

    private fun recover(error: Exception) {
        if (!failed && !closed) {
            failed = true
            post { if (!closed) failure(error) }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (closed) return
        hostLifecycle = findViewTreeLifecycleOwner()?.lifecycle
        hostLifecycle?.let { lifecycle ->
            if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) recomposer.pauseCompositionFrameClock()
            lifecycle.addObserver(clockObserver)
        }
        post {
            if (!closed && isAttachedToWindow) try {
                render?.let(view::setContent)
            } catch (e: Exception) {
                recover(e)
            }
        }
    }

    override fun onMeasure(width: Int, height: Int) {
        if (!failed) try {
            super.onMeasure(width, height)
            return
        } catch (e: Exception) { recover(e) }
        setMeasuredDimension(MeasureSpec.getSize(width), MeasureSpec.getSize(height))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        if (!failed) try { super.onLayout(changed, l, t, r, b) } catch (e: Exception) { recover(e) }
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!failed) try { super.dispatchDraw(canvas) } catch (e: Exception) { recover(e) }
    }

    override fun onDetachedFromWindow() {
        hostLifecycle?.removeObserver(clockObserver)
        hostLifecycle = null
        recomposer.pauseCompositionFrameClock()
        super.onDetachedFromWindow()
    }

    fun close() {
        closed = true
        hostLifecycle?.removeObserver(clockObserver)
        hostLifecycle = null
        recomposer.cancel()
        scope.cancel()
        view.disposeComposition()
    }
}
