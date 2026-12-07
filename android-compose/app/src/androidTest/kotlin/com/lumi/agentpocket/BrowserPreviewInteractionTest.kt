package com.lumi.agentpocket

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertTrue
import java.util.concurrent.atomic.AtomicInteger

class BrowserPreviewInteractionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glass() = preview(false)
    @Test fun paper() = preview(true)

    private fun capture(name: String) {
        if (InstrumentationRegistry.getArguments().getString("captureViewport") != "true") return
        val device = InstrumentationRegistry.getInstrumentation()
        val surface = if (name.endsWith("-full")) compose.onNode(isDialog()) else compose.onRoot()
        val image = surface.captureToImage().asAndroidBitmap()
        java.io.File(device.targetContext.cacheDir, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        image.recycle()
    }

    private fun preview(paper: Boolean) {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val refresh = ctx.getString(R.string.common_refresh)
        val close = ctx.getString(R.string.common_close)
        val title = "Public preview"
        val calls = AtomicInteger()
        val bitmap = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply {
            drawColor(0xffe6f3eb.toInt())
            drawText("Public browser page", 32f, 90f, Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 42f })
        }
        compose.setContent {
            CompositionLocalProvider(LocalPaperJournal provides paper) {
                BrowserPreviewCard(BrowserViewport("codex:demo", 1, title, "example.org", "open", false, "now"),
                    { _, tag -> calls.incrementAndGet(); BrowserFrame("one", if (tag == null) bitmap else null) }, false, "mint")
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
        capture(if (paper) "paper-card" else "glass-card")
        compose.onNodeWithText(title).performClick()
        compose.onNodeWithContentDescription(close).assertIsDisplayed()
        capture(if (paper) "paper-full" else "glass-full")
        compose.onAllNodesWithContentDescription(refresh).onLast().performClick()
        compose.waitUntil(5000) { calls.get() >= 2 }
        compose.onNodeWithContentDescription(close).performClick()
        compose.onNodeWithText(title).assertIsDisplayed()
        assertTrue(calls.get() >= 2)
    }
}
