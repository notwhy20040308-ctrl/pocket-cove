package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HubIdeaThemeProjectionTest {
    private val idea = BacklogModels.IdeaItem(
        id = "IDEA-7", project = "mobile", title = "保留读位", notes = "展开后回到原来的条目"
    )

    @Test fun selectionFollowsTheProjectAndIdAcrossUpdates() {
        assertEquals(idea.hubKey, idea.copy(title = "新标题", status = "shipped").hubKey)
        assertNotEquals(idea.hubKey, idea.copy(project = "gateway").hubKey)
    }

    @Test fun fallbackPreviewDoesNotChangeTheTextCopiedByTheHost() {
        val row = idea.hubRowProjection()
        assertEquals(idea.notes, row.originalText)
        assertEquals(idea.title, ideaTakeText(idea))
        assertEquals(idea.hubKey, row.hubKey)
    }

    @Test fun hubUsesItsSheetInkAndSizesListTitlesBelowDetailTitles() {
        val fileStyle = IdeaThemeStyle(
            Color.Yellow, Color.Black, Color.DarkGray, Color.Red, Color.Gray,
            26.sp, 17.sp, 20.dp, 12.dp, 4.dp, false
        )
        val host = AdaptiveSheetTokens(false, Color.Black, Color.Gray, Color.Blue, Color.LightGray,
            Color.White, Color.White, Color.White)
        val detail = fileStyle.inHub(host)
        val row = detail.forHubRow()
        assertEquals(host.accent, row.accent)
        assertEquals(19.sp, detail.titleSize)
        assertEquals(16.sp, row.titleSize)
        assertEquals(14.sp, row.bodySize)
        assertEquals(26.sp, fileStyle.titleSize)
    }

    @Test fun distinctOriginalTextIsUsedDirectly() {
        val withOriginal = idea.copy(originalText = "从刚才那一条接着读")
        assertSame(withOriginal, withOriginal.hubRowProjection())
        assertEquals("保留读位\n从刚才那一条接着读", ideaTakeText(withOriginal))
    }
}
