package com.lumi.agentpocket.skin.glass.surface
import android.os.Build
import android.view.View
import android.view.Window
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalView
import java.util.function.Consumer

public val LocalAppliedGlassWindowBlur = staticCompositionLocalOf<AppliedGlassWindowBlur?> { null }

public class AppliedGlassWindowBlur private constructor(private val root: View) {
    fun appliesTo(view: View): Boolean = root === view.rootView

    companion object {
        @Composable
        fun rememberApplied(
            enabled: Boolean,
            radiusPx: Int,
            dialog: Window? = null,
            popup: Boolean = false,
        ): AppliedGlassWindowBlur? {
            if (!enabled || radiusPx <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
            if (dialog == null && !popup) return null
            val view = LocalView.current
            val manager = view.context.getSystemService(WindowManager::class.java) ?: return null
            val applied = remember(view, dialog, radiusPx) { mutableStateOf<AppliedGlassWindowBlur?>(null) }
            DisposableEffect(view, dialog, radiusPx, manager) {
                var active = true
                var installedRoot: View? = null
                fun update(root: View, radius: Int): Boolean {
                    val attrs = dialog?.attributes
                        ?: (root.layoutParams as? WindowManager.LayoutParams)?.takeIf {
                            popup && it.type == WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
                        }
                        ?: return false
                    val flag = WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                    val flags = if (radius > 0) attrs.flags or flag else attrs.flags and flag.inv()
                    if (attrs.flags != flags || attrs.blurBehindRadius != radius) {
                        // Publish the attributes only after Android accepts a copy.
                        val updated = WindowManager.LayoutParams().apply {
                            copyFrom(attrs)
                            this.flags = flags
                            blurBehindRadius = radius
                        }
                        if (dialog != null) {
                            dialog.attributes = updated
                        } else {
                            manager.updateViewLayout(root, updated)
                            attrs.copyFrom(updated)
                        }
                    }
                    return true
                }
                fun sync(systemEnabled: Boolean) {
                    if (!active || !view.isAttachedToWindow) return
                    val root = view.rootView
                    val radius = if (systemEnabled) radiusPx else 0
                    val updated = runCatching { update(root, radius) }.getOrDefault(false)
                    if (updated) installedRoot = root.takeIf { radius > 0 }
                    applied.value = if (updated && radius > 0) AppliedGlassWindowBlur(root) else null
                }
                val attachListener = object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(view: View) = sync(manager.isCrossWindowBlurEnabled)

                    override fun onViewDetachedFromWindow(view: View) {
                        applied.value = null
                    }
                }
                val blurListener = Consumer<Boolean> { sync(it) }
                view.addOnAttachStateChangeListener(attachListener)
                manager.addCrossWindowBlurEnabledListener(view.context.mainExecutor, blurListener)
                sync(manager.isCrossWindowBlurEnabled)
                onDispose {
                    active = false
                    manager.removeCrossWindowBlurEnabledListener(blurListener)
                    view.removeOnAttachStateChangeListener(attachListener)
                    installedRoot?.let { runCatching { update(it, 0) } }
                }
            }
            return applied.value
        }
    }
}
