package com.lumi.agentpocket.core.designsystem.glass.v2

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.view.PixelCopy
import android.view.View
import android.view.Window

/**
 * One-shot PixelCopy snapshot helper invoked immediately before a modal sheet renders its first
 * opaque frame, giving GLES 3.0 Dual-Kawase a genuine static blurred backdrop at 0ms scroll cost.
 */
internal object GlassModalSnapshotter {
    fun captureWindowSnapshot(
        hostView: View,
        viewportWidthPx: Int,
        viewportHeightPx: Int,
        handler: Handler,
        onCaptured: (Bitmap?) -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            onCaptured(null)
            return
        }
        val window = findWindow(hostView.context)
        if (window == null || !hostView.isAttachedToWindow) {
            onCaptured(null)
            return
        }
        val landscape = viewportWidthPx >= viewportHeightPx
        val dstW = if (landscape) 320 else 200
        val dstH = if (landscape) 200 else 320
        val bitmap = try {
            Bitmap.createBitmap(dstW, dstH, Bitmap.Config.ARGB_8888)
        } catch (_: Throwable) {
            onCaptured(null)
            return
        }
        try {
            PixelCopy.request(
                window,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        onCaptured(bitmap)
                    } else {
                        bitmap.recycle()
                        onCaptured(null)
                    }
                },
                handler,
            )
        } catch (_: Throwable) {
            bitmap.recycle()
            onCaptured(null)
        }
    }

    private fun findWindow(context: Context): Window? {
        var current: Context? = context
        var steps = 0
        while (current is ContextWrapper && steps < 12) {
            if (current is Activity) {
                return current.window
            }
            current = current.baseContext
            steps++
        }
        return null
    }
}
