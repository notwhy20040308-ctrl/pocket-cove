package com.lumi.agentpocket

import android.content.Context
import android.graphics.Canvas
import android.widget.FrameLayout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AndroidUiDispatcher
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.viewinterop.AndroidView
import com.lumi.agentpocket.core.theme.LocalAppLanguageContext
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import kotlinx.coroutines.*

// A composition exception invalidates its Recomposer. Keep the host and controllers on
// the activity composition, so recovery can dispose the failed tree and mount a fresh one.
@Composable
internal fun ThemeMount(
    skin: NativeSkin,
    onMounted: () -> Unit,
    onFailure: (Exception) -> Unit,
    content: @Composable () -> Unit
) = key(skin) {
    val latestContent = rememberUpdatedState(content)
    val latestFailure = rememberUpdatedState(onFailure)
    val latestMounted = rememberUpdatedState(onMounted)
    val latestLocalizedContext = rememberUpdatedState(LocalAppLanguageContext.current)
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            SkinFrame(context, { latestFailure.value(it) }).apply {
                mount {
                    if (TRACE_GLASS) GlassProbe.injectMountFailure(skin.id)
                    ProvideAppLanguageLocals(localizedContext = latestLocalizedContext.value) {
                        latestContent.value()
                    }
                    SideEffect { latestMounted.value() }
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

    fun close() {
        closed = true
        recomposer.cancel()
        scope.cancel()
        view.disposeComposition()
    }
}
