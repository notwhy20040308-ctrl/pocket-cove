package com.lumi.agentpocket

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ProjectIdeasEdgeTest {
    private val descriptor = """{"extensions":{"projectIdeas":{"component":"edgePanel.v1","enabled":true,"source":"project.ideas","actions":["copy","insertDraft"],"defaultSide":"right","groupOrder":["advancing","pending","delivered"]}}}"""

    @Test fun builtInSidebarEnabledAcrossAllValidHostVersionsAndChannels() {
        for (channel in ReleaseChannel.entries) {
            for (versionCode in listOf(0L, 1L, 2L, 5L, 6L, 186L, 187L, 188L, 249L)) {
                assertTrue("Expected built-in ideas enabled for $channel vc=$versionCode", supportsBuiltInProjectIdeas(channel, versionCode))
            }
            assertFalse(supportsBuiltInProjectIdeas(channel, -1L))
        }
    }
    @Test fun emptyLayoutsAndUnknownBindingsCannotMountAnIdeaPanel() {
        val registry=UiConfigStore.REGISTERED_HOME_COMPONENTS
        val layout=JSONObject(descriptor)
        assertTrue(ChatEdgeSlots.decode(JSONObject(),registry).isEmpty())
        assertTrue(ChatEdgeSlots.decode(layout,emptySet()).isEmpty())
        val panel=ChatEdgeSlots.decode(layout,registry).single() as ProjectIdeasExtension
        assertEquals(setOf("copy","insertDraft"),panel.actions)
        val slot=layout.getJSONObject("extensions").getJSONObject("projectIdeas")
        slot.put("actions",org.json.JSONArray().put("send"))
        assertTrue(ChatEdgeSlots.decode(layout,registry).isEmpty())
        slot.put("actions",org.json.JSONArray().put("copy")).put("source","another.project")
        assertTrue(ChatEdgeSlots.decode(layout,registry).isEmpty())
    }
    @Test fun insertReplacesOnlyTheOriginalRangeAndCollapsesTheCursor() {
        val original=TextFieldValue("开始旧词结束",TextRange(4,2))
        val changed=insertIdea(original,"新词条")
        assertEquals("开始新词条结束",changed.text)
        assertEquals(TextRange(5),changed.selection)
        assertEquals("开始旧词结束",original.text)
    }
    @Test fun legacyNotesAreOnlyTakenWhenTheUserSelectsThem() {
        val idea=BacklogModels.IdeaItem(id="IDEA-2",project="project",title="夜间看海",notes="开发记录")
        assertEquals("夜间看海",ideaTakeText(idea))
        assertEquals("夜间看海",ideaTakeText(idea.copy(originalText=idea.title)))
        assertEquals("夜间看海\n留出一行\n记潮位",ideaTakeText(idea.copy(originalText="留出一行\n记潮位")))
    }

}
