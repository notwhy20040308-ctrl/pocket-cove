package com.lumi.agentpocket

import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ThemeParagraphPlacementTest {
    @get:Rule val compose = createComposeRule()

    @Test fun laterParagraphWaitsForMeasuredTextEvenWhenTheNodeHasAlreadyBeenPlaced() {
        val text = "Harbour\n\nSounding"
        val keys = paragraphStarts(text)
        val first = keys.keys.first()
        val second = keys.keys.last()
        val markers = ParagraphMarkers()
        var measurement: TextLayoutResult? = null
        var supplied by mutableStateOf<TextLayoutResult?>(null)
        compose.setContent {
            Text(text, modifier = markers.track("message", keys, supplied), onTextLayout = { measurement = it })
        }
        compose.runOnIdle {
            assertNotNull(markers.positions("message")[first])
            assertNull(markers.positions("message")[second])
            supplied = requireNotNull(measurement)
        }
        compose.runOnIdle {
            val positions = markers.positions("message")
            assertTrue(positions.getValue(second) > positions.getValue(first))
        }
    }
}
