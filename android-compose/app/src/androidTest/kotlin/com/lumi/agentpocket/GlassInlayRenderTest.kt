package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class GlassInlayRenderTest {
    @get:Rule val compose = createComposeRule()

    @Test fun straightEdgesCarryTheSameTintAsTheInterior() {
        val fill = Color(0x402C645E)
        compose.setContent {
            Box(Modifier.testTag("field").size(120.dp, 48.dp).background(Color.White)
                .glassInlay(fill, RoundedCornerShape(12.dp)))
        }
        val pixels = compose.onNodeWithTag("field").captureToImage().toPixelMap()
        val x = pixels.width / 2
        val y = pixels.height / 2
        val interior = pixels[x, y].toArgb()
        val expected = fill.compositeOver(Color.White)
        val sampled = pixels[x, y]
        assertEquals(expected.red, sampled.red, 1f / 255)
        assertEquals(expected.green, sampled.green, 1f / 255)
        assertEquals(expected.blue, sampled.blue, 1f / 255)
        assertEquals(Color.White.toArgb(), pixels[0, 0].toArgb())
        for (row in 1 until pixels.height - 1) assertEquals(interior, pixels[x, row].toArgb())
        for (col in 1 until pixels.width - 1) assertEquals(interior, pixels[col, y].toArgb())
    }
}
