package com.lumi.agentpocket

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performTouchInput
import org.junit.Rule
import org.junit.Test

class LongUserBubbleTouchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun glassFooterAcceptsTouchAtTheEndOfAVeryTallMessage() {
        val body = "# Title\n\n```kotlin\nval n = 1\n```\n\n" +
            (1..100).joinToString("\n\n") { "Paragraph $it. " + "Very tall glass bubble. ".repeat(8) }
        val user = PocketModels.TurnNode().apply {
            id = "long-user"
            role = "user"
            fullText = body
            status = "final"
            createdAt = "2026-11-29T06:00:00Z"
        }
        compose.setContent {
            val context = LocalContext.current
            val resources = remember { SessionChatResources(context, PocketStore(context), "fixture", "codex") }
            LazyColumn(reverseLayout = true) {
                item(key = user.id) {
                    ArchipelagoMessageBubble(
                        node = user, older = null, sessionId = "fixture", agent = "codex",
                        platformRenderer = PlatformRendererRegistry.resolve("codex"), resources = resources,
                        markers = remember { ParagraphMarkers() }, isHighlighted = false, canStreamLive = false,
                        freezeDisplay = false, pureReadingMode = true, nightMode = true, palette = "mint",
                        streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED, xmlTagRules = emptyList(),
                        fusedProcessCount = 0, processMainId = user.id, turnProcessUiState = remember { TurnProcessUiState() },
                        onTurnTap = {}, onReEditTurn = {}, onQuoteTurn = {}, onViewProcess = {}, onImageTap = {}
                    )
                }
            }
        }
        // Send pointer events through the outline. A semantics click skips ancestor hit testing.
        val expand = compose.onNodeWithContentDescription("展开全文")
        val collapse = compose.onNodeWithContentDescription("收起")
        expand.performTouchInput { click() }
        collapse.performTouchInput { click() }
        expand.assertExists().performTouchInput { click() }
        collapse.assertExists()
    }
}
