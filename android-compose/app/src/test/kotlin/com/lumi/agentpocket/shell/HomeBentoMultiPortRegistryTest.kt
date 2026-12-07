package com.lumi.agentpocket

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behavioral unit tests for the observable multi-port [HomeBentoRegistry],
 * built-in widget registration ([HomeBentoBuiltInWidgets]), 2-column Bento row packing,
 * layout ordering/visibility mutations, and layout persistence round-trips.
 */
class HomeBentoMultiPortRegistryTest {

    @Test
    fun ensureRegisteredPopulatesBuiltInMultiPortWidgetsIdempotently() {
        HomeBentoBuiltInWidgets.ensureRegistered()

        val quota = HomeBentoRegistry.resolve(HomeBentoBuiltInWidgets.ID_PLATFORM_QUOTA)
        val hub = HomeBentoRegistry.resolve(HomeBentoBuiltInWidgets.ID_PROJECT_HUB)
        val quick = HomeBentoRegistry.resolve(HomeBentoBuiltInWidgets.ID_QUICK_TOOLS)

        assertNotNull(quota)
        assertNotNull(hub)
        assertNotNull(quick)
        assertTrue(HomeBentoRegistry.registeredWidgets().size >= 3)

        assertEquals("平台与额度", quota?.title)
        assertEquals(2, quota?.columnSpan)
        assertEquals(10, quota?.order)
        assertTrue(quota?.defaultVisible == true)
        assertTrue(quota?.removable == true)
        assertNotNull(quota?.portContent)

        assertEquals("工程中枢", hub?.title)
        assertEquals(2, hub?.columnSpan)
        assertEquals(20, hub?.order)
        assertTrue(hub?.defaultVisible == true)
        assertTrue(hub?.removable == true)
        assertNotNull(hub?.portContent)

        assertEquals("快捷入口", quick?.title)
        assertEquals(1, quick?.columnSpan)
        assertEquals(30, quick?.order)
        assertFalse(quick?.defaultVisible == true)
        assertTrue(quick?.removable == true)
        assertNotNull(quick?.portContent)

        val revBeforeSecondCall = HomeBentoRegistry.revision.value
        HomeBentoBuiltInWidgets.ensureRegistered()
        assertEquals(revBeforeSecondCall, HomeBentoRegistry.revision.value)
    }

    @Test
    fun registeringCustomFourthMultiPortWidgetUpdatesRevisionAndUnregistersCleanly() {
        HomeBentoBuiltInWidgets.ensureRegistered()
        val customId = "test_multiport_tile_4"
        val revBefore = HomeBentoRegistry.revision.value
        val descriptor = HomeBentoWidgetDescriptor(
            id = customId,
            title = "自定义端口积木",
            columnSpan = 1,
            order = 15,
            defaultVisible = true,
            removable = true,
            portContent = { _ -> },
        )

        try {
            HomeBentoRegistry.register(descriptor)
            val revAfterRegister = HomeBentoRegistry.revision.value
            assertEquals(revBefore + 1L, revAfterRegister)
            assertEquals(descriptor, HomeBentoRegistry.resolve(customId))

            val ids = HomeBentoRegistry.registeredWidgets().map { it.id }
            assertTrue(
                ids.indexOf(HomeBentoBuiltInWidgets.ID_PLATFORM_QUOTA) < ids.indexOf(customId) &&
                    ids.indexOf(customId) < ids.indexOf(HomeBentoBuiltInWidgets.ID_PROJECT_HUB),
            )
        } finally {
            HomeBentoRegistry.unregister(customId)
        }

        assertNull(HomeBentoRegistry.resolve(customId))
        val revAfterUnregister = HomeBentoRegistry.revision.value
        assertEquals(revBefore + 2L, revAfterUnregister)

        // Unregistering a non-existent id must not bump revision
        HomeBentoRegistry.unregister("never_registered_widget_id")
        assertEquals(revAfterUnregister, HomeBentoRegistry.revision.value)
    }

    @Test
    fun packHomeBentoRowsPacksMixedSpanOneAndSpanTwoWidgets() {
        val s1a = HomeBentoWidgetDescriptor(id = "s1a", columnSpan = 1, order = 1)
        val s1b = HomeBentoWidgetDescriptor(id = "s1b", columnSpan = 1, order = 2)
        val s2c = HomeBentoWidgetDescriptor(id = "s2c", columnSpan = 2, order = 3)
        val s1d = HomeBentoWidgetDescriptor(id = "s1d", columnSpan = 1, order = 4)
        val s1e = HomeBentoWidgetDescriptor(id = "s1e", columnSpan = 1, order = 5)

        val mixed = packHomeBentoRows(listOf(s1a, s1b, s2c, s1d), maxColumns = 2)
        assertEquals(
            listOf(listOf("s1a", "s1b"), listOf("s2c"), listOf("s1d")),
            mixed.map { row -> row.map { it.id } },
        )

        val flushedBeforeFullWidth = packHomeBentoRows(listOf(s1a, s2c, s1b, s1d, s1e), maxColumns = 2)
        assertEquals(
            listOf(listOf("s1a"), listOf("s2c"), listOf("s1b", "s1d"), listOf("s1e")),
            flushedBeforeFullWidth.map { row -> row.map { it.id } },
        )

        val singleColumn = packHomeBentoRows(listOf(s1a, s1b, s2c), maxColumns = 1)
        assertEquals(
            listOf(listOf("s1a"), listOf("s1b"), listOf("s2c")),
            singleColumn.map { row -> row.map { it.id } },
        )

        assertTrue(packHomeBentoRows(emptyList(), maxColumns = 2).isEmpty())
    }

    @Test
    fun resolveOrderedHomeWidgetsRespectsUserOrderDefaultVisibilityHiddenAndRemovable() {
        val quota = HomeBentoWidgetDescriptor(
            id = "platform_quota",
            columnSpan = 2,
            order = 10,
            defaultVisible = true,
            removable = true,
        )
        val hub = HomeBentoWidgetDescriptor(
            id = "project_hub",
            columnSpan = 2,
            order = 20,
            defaultVisible = true,
            removable = true,
        )
        val quick = HomeBentoWidgetDescriptor(
            id = "quick_tools",
            columnSpan = 1,
            order = 30,
            defaultVisible = false,
            removable = true,
        )
        val locked = HomeBentoWidgetDescriptor(
            id = "core_locked",
            columnSpan = 1,
            order = 5,
            defaultVisible = true,
            removable = false,
        )
        val widgets = listOf(hub, quick, quota, locked)

        // Fresh default layout: respects order, hides defaultVisible=false
        val defaultVisible = resolveOrderedHomeWidgets(widgets, HomeBentoLayoutState(), includeHidden = false)
        assertEquals(listOf("core_locked", "platform_quota", "project_hub"), defaultVisible.map { it.id })

        // Edit mode includes hidden widgets
        val allInEditMode = resolveOrderedHomeWidgets(widgets, HomeBentoLayoutState(), includeHidden = true)
        assertEquals(listOf("core_locked", "platform_quota", "project_hub", "quick_tools"), allInEditMode.map { it.id })

        // Custom layout un-hides optional widget, reorders, and hides a removable widget,
        // while non-removable widget stays visible even if present in hiddenIds.
        val customLayout = HomeBentoLayoutState(
            orderedIds = listOf("quick_tools", "project_hub", "platform_quota", "core_locked"),
            hiddenIds = setOf("project_hub", "core_locked"),
        )
        val resolvedVisible = resolveOrderedHomeWidgets(widgets, customLayout, includeHidden = false)
        assertEquals(listOf("quick_tools", "platform_quota", "core_locked"), resolvedVisible.map { it.id })
    }

    @Test
    fun moveHomeWidgetReordersAndClampsOutOfBoundsDeltas() {
        val all = listOf("platform_quota", "project_hub", "quick_tools")

        // Move middle up
        assertEquals(
            listOf("project_hub", "platform_quota", "quick_tools"),
            moveHomeWidget(orderedIds = emptyList(), allIds = all, widgetId = "project_hub", delta = -1),
        )

        // Move first up -> clamps to index 0
        assertEquals(
            all,
            moveHomeWidget(orderedIds = all, allIds = all, widgetId = "platform_quota", delta = -3),
        )

        // Move last down -> clamps to lastIndex
        assertEquals(
            all,
            moveHomeWidget(orderedIds = all, allIds = all, widgetId = "quick_tools", delta = 5),
        )

        // Move first to end and prune stale ids
        assertEquals(
            listOf("project_hub", "quick_tools", "platform_quota"),
            moveHomeWidget(
                orderedIds = listOf("stale_id", "platform_quota", "project_hub"),
                allIds = all,
                widgetId = "platform_quota",
                delta = 2,
            ),
        )

        // Unknown widget id leaves order intact
        assertEquals(
            all,
            moveHomeWidget(orderedIds = all, allIds = all, widgetId = "missing_widget", delta = -1),
        )
    }

    @Test
    fun toggleHomeWidgetVisibilityRespectsRemovableContract() {
        val initial = setOf("quick_tools")

        // Removable widget toggles off -> on -> off
        val shown = toggleHomeWidgetVisibility(initial, widgetId = "quick_tools", removable = true)
        assertTrue(shown.isEmpty())

        val hiddenAgain = toggleHomeWidgetVisibility(shown, widgetId = "platform_quota", removable = true)
        assertEquals(setOf("platform_quota"), hiddenAgain)

        // Non-removable widget cannot be hidden and is evicted if present
        val cannotHide = toggleHomeWidgetVisibility(hiddenAgain, widgetId = "core_locked", removable = false)
        assertEquals(setOf("platform_quota"), cannotHide)

        val cleanedLocked = toggleHomeWidgetVisibility(
            setOf("platform_quota", "core_locked"),
            widgetId = "core_locked",
            removable = false,
        )
        assertEquals(setOf("platform_quota"), cleanedLocked)
    }

    @Test
    fun homeBentoLayoutStateSerializationRoundTripsCleanly() {
        val original = HomeBentoLayoutState(
            orderedIds = listOf("project_hub", "quick_tools", "platform_quota"),
            hiddenIds = setOf("platform_quota"),
        )
        val (orderedRaw, hiddenRaw) = serializeHomeBentoLayout(original)
        assertEquals("project_hub,quick_tools,platform_quota", orderedRaw)
        assertEquals("platform_quota", hiddenRaw)

        val restored = deserializeHomeBentoLayout(orderedRaw, hiddenRaw)
        assertEquals(original, restored)

        // Blank, whitespace, and duplicate resilience
        val messy = deserializeHomeBentoLayout(" , quick_tools , platform_quota , quick_tools , ", "  ")
        assertEquals(listOf("quick_tools", "platform_quota"), messy.orderedIds)
        assertTrue(messy.hiddenIds.isEmpty())
    }
}
