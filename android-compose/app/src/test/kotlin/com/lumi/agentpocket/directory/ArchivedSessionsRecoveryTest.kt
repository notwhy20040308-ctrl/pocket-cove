package com.lumi.agentpocket

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class ArchivedSessionsRecoveryTest {

    private fun buildSessionJson(
        id: String,
        agent: String,
        title: String,
        archived: Boolean = true,
        archivedAt: String = "2026-12-15T10:00:00.000Z",
        updatedAt: String = "2026-12-14T08:00:00.000Z",
        timestampMs: Long = 1_797_235_200_000L,
    ): JSONObject = JSONObject()
        .put("id", id)
        .put("agent", agent)
        .put("title", title)
        .put("displayTitle", title)
        .put("status", "idle")
        .put("writable", !archived)
        .put("archived", archived)
        .put("archivedAt", if (archived) archivedAt else JSONObject.NULL)
        .put("updatedAt", updatedAt)
        .put("timestampMs", timestampMs)
        .put(
            "capabilities",
            JSONArray(if (archived) listOf("read", "unarchive") else listOf("read", "send", "archive")),
        )

    private fun entryFor(
        host: ArchivedHostDescriptor,
        sessionId: String,
        agent: String = "codex",
        title: String = "Release Checklist",
        archivedAt: String = "2026-12-15T10:00:00.000Z",
        timestampMs: Long = 1_797_235_200_000L,
    ): ArchivedSessionEntry {
        val raw = buildSessionJson(
            id = sessionId,
            agent = agent,
            title = title,
            archived = true,
            archivedAt = archivedAt,
            timestampMs = timestampMs,
        )
        val item = PocketModels.parseSession(raw, null)
        return ArchivedSessionEntry(
            target = DeviceSessionTarget(host.gatewayId, sessionId),
            hostId = host.hostId,
            deviceBadge = host.deviceBadge,
            deviceName = host.deviceName,
            isActiveHost = host.isActiveHost,
            item = item,
        )
    }

    private fun hostPair(): Pair<HostIndex, Pair<ArchivedHostDescriptor, ArchivedHostDescriptor>> {
        val secondHostId = UUID.randomUUID().toString()
        val hostA = HostEntry(
            hostId = HostIndex.DEFAULT,
            alias = "家里主力机",
            slotNumber = 1,
            shortLabel = "家",
            shortCode = "家",
            gatewayId = "gw-alpha-1111",
            online = true,
        )
        val hostB = HostEntry(
            hostId = secondHostId,
            alias = "公司开发机",
            slotNumber = 2,
            shortLabel = "司",
            shortCode = "司",
            gatewayId = "gw-beta-2222",
            online = true,
        )
        val index = HostIndex(active = HostIndex.DEFAULT, hosts = listOf(hostA, hostB))
        val descriptors = index.toArchivedHostDescriptors()
        return index to (descriptors[0] to descriptors[1])
    }

    @Test
    fun archiveReenterSearchRestoreAndRefreshNormalDirectoryEndToEnd() = runBlocking {
        val hostA = HostEntry(
            hostId = HostIndex.DEFAULT,
            alias = "家里主力机",
            slotNumber = 1,
            shortCode = "家",
            gatewayId = "gw-home-0001",
            warmWindowDays = 21,
            online = true,
        )
        val index = HostIndex(active = hostA.hostId, hosts = listOf(hostA))
        val hostDesc = index.toArchivedHostDescriptors().single()

        val activeByHost = linkedMapOf(
            hostDesc.hostId to mutableListOf(
                PocketModels.parseSession(
                    buildSessionJson(
                        id = "codex:release-1",
                        agent = "codex",
                        title = "Release v2.4 Cut",
                        archived = false,
                        timestampMs = 1_797_000_000_000L,
                    ),
                    null,
                ),
                PocketModels.parseSession(
                    buildSessionJson(
                        id = "antigravity:design-2",
                        agent = "antigravity",
                        title = "Liquid Glass Polish",
                        archived = false,
                        timestampMs = 1_797_100_000_000L,
                    ),
                    null,
                ),
            ),
        )
        val archivedByHost = linkedMapOf(hostDesc.hostId to mutableListOf<ArchivedSessionEntry>())
        val historyByTarget = mapOf(
            DeviceSessionTarget("gw-home-0001", "codex:release-1") to listOf("Cut checklist", "All tests green"),
            DeviceSessionTarget("gw-home-0001", "antigravity:design-2") to listOf("Optical tokens"),
        )
        val refreshedHosts = mutableListOf<Pair<String, Long>>()

        fun archiveOnDevice(sessionId: String, archivedAt: String) {
            val activeList = activeByHost.getValue(hostDesc.hostId)
            val removed = activeList.first { it.id == sessionId }
            activeList.removeAll { it.id == sessionId }
            archivedByHost.getValue(hostDesc.hostId).add(
                entryFor(
                    host = hostDesc,
                    sessionId = removed.id,
                    agent = removed.agent,
                    title = removed.displayTitle,
                    archivedAt = archivedAt,
                    timestampMs = removed.timestampMs,
                ),
            )
        }

        // Step 1: Archive both Codex and Antigravity sessions
        archiveOnDevice("codex:release-1", "2026-12-15T10:00:00.000Z")
        archiveOnDevice("antigravity:design-2", "2026-12-15T11:00:00.000Z")
        assertTrue(activeByHost.getValue(hostDesc.hostId).isEmpty())

        // Step 2: Re-enter Archived view and load
        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostDesc)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult {
                val all = archivedByHost[host.hostId].orEmpty()
                val filtered = if (query.isBlank()) all else all.filter {
                    it.projection.displayTitle.contains(query, ignoreCase = true)
                }
                return ArchivedHostFetchResult(host = host, entries = filtered, hasMore = false)
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) {
                archivedByHost.getValue(entry.hostId).removeAll { it.target == entry.target }
                val restoredJson = buildSessionJson(
                    id = entry.target.sessionId,
                    agent = entry.projection.agent,
                    title = entry.projection.displayTitle,
                    archived = false,
                    timestampMs = entry.projection.timestampMs,
                )
                activeByHost.getValue(entry.hostId).add(PocketModels.parseSession(restoredJson, null))
            }
        }

        val controller = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            onRestored = { restored ->
                val owner = resolveArchivedSessionOwner(index, restored)!!
                refreshedHosts.add(owner.hostId to restored.projection.timestampMs)
            },
        )

        controller.refresh()
        val loaded = withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertEquals(ArchivedListPhase.CONTENT, loaded.phase)
        assertEquals(listOf("antigravity:design-2", "codex:release-1"), loaded.visibleItems.map { it.target.sessionId })
        assertTrue(loaded.visibleItems.all { it.projection.archived && !it.projection.writable })
        assertTrue(loaded.visibleItems.all { "unarchive" in it.projection.capabilities })

        // Step 3: Search by title (covers both Phone inline search and Tablet synced command bar query)
        controller.updateQuery("Release")
        val searched = controller.state.value
        assertEquals(listOf("codex:release-1"), searched.visibleItems.map { it.target.sessionId })

        // Step 4: Inspect history on owning device before restore
        val targetEntry = searched.visibleItems.single()
        val inspectOwner = resolveArchivedSessionOwner(index, targetEntry)
        assertEquals(hostA.hostId, inspectOwner?.hostId)
        assertEquals(listOf("Cut checklist", "All tests green"), historyByTarget[targetEntry.target])

        // Step 5: Restore to owning device -> removed from archived, owning directory refreshed, history readable
        controller.restore(targetEntry)
        val afterRestore = withTimeout(3_000L) {
            controller.state.first { it.lastRestoredTarget == targetEntry.target }
        }
        assertEquals(listOf("antigravity:design-2"), afterRestore.entries.map { it.target.sessionId })
        assertTrue(afterRestore.visibleItems.isEmpty()) // still filtering by "Release"
        assertEquals(listOf(hostA.hostId to targetEntry.projection.timestampMs), refreshedHosts)

        val restoredActive = activeByHost.getValue(hostA.hostId).single()
        assertEquals("codex:release-1", restoredActive.id)
        assertFalse(restoredActive.archived)
        assertTrue(restoredActive.writable)
        assertEquals(listOf("Cut checklist", "All tests green"), historyByTarget[targetEntry.target])

        // Step 6: Cold history expansion check for restored sessions older than warmWindowDays
        val nowMs = 1_797_300_000_000L
        assertTrue(shouldExpandColdHistoryAfterRestore(restoredTimestampMs = 0L, warmWindowDays = 21, nowMs = nowMs))
        assertTrue(
            shouldExpandColdHistoryAfterRestore(
                restoredTimestampMs = nowMs - 30L * 86_400_000L,
                warmWindowDays = 21,
                nowMs = nowMs,
            ),
        )
        assertFalse(
            shouldExpandColdHistoryAfterRestore(
                restoredTimestampMs = nowMs - 2L * 86_400_000L,
                warmWindowDays = 21,
                nowMs = nowMs,
            ),
        )
    }

    @Test
    fun sameTitledAndSameIdSessionsAcrossTwoDevicesNeverCrossRouteOnInspectOrUnarchive() = runBlocking {
        val (index, pair) = hostPair()
        val (hostA, hostB) = pair

        val sharedSid = "codex:shared-thread-01"
        val sharedTitle = "Sprint Planning"
        val entryA = entryFor(hostA, sharedSid, title = sharedTitle, archivedAt = "2026-12-15T09:00:00.000Z")
        val entryB = entryFor(hostB, sharedSid, title = sharedTitle, archivedAt = "2026-12-15T10:00:00.000Z")

        val unarchiveCalls = mutableListOf<DeviceSessionTarget>()
        val refreshedHostIds = mutableListOf<String>()

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA, hostB)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult = when (host.hostId) {
                hostA.hostId -> ArchivedHostFetchResult(host = host, entries = listOf(entryA))
                hostB.hostId -> ArchivedHostFetchResult(host = host, entries = listOf(entryB))
                else -> ArchivedHostFetchResult(host = host)
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) {
                unarchiveCalls.add(entry.target)
            }
        }

        val controller = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            onRestored = { restored ->
                val owner = resolveArchivedSessionOwner(index, restored)!!
                refreshedHostIds.add(owner.hostId)
            },
        )

        controller.refresh()
        val state = withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertTrue(state.hasDeviceFilter)
        assertEquals(2, state.visibleItems.size)
        assertNotEquals(entryA.compositeKey, entryB.compositeKey)
        assertNotEquals(entryA.displayDeviceIdentity, entryB.displayDeviceIdentity)
        assertTrue(entryA.displayDeviceIdentity.contains("家里主力机"))
        assertTrue(entryA.displayDeviceIdentity.contains("gw-alpha-111"))
        assertTrue(entryB.displayDeviceIdentity.contains("公司开发机"))
        assertTrue(entryB.displayDeviceIdentity.contains("gw-beta-2222"))

        // Inspect routing strictly resolves each row to its owning computer
        assertEquals(hostA.hostId, resolveArchivedSessionOwner(index, entryA)?.hostId)
        assertEquals(hostB.hostId, resolveArchivedSessionOwner(index, entryB)?.hostId)

        // Device filter isolates host B cleanly
        controller.selectHost(hostB.hostId)
        assertEquals(listOf(entryB.target), controller.state.value.visibleItems.map { it.target })

        // Unarchive host B's session -> posts ONLY to gw-beta-2222, keeps gw-alpha-1111 untouched
        controller.restore(entryB)
        val afterRestore = withTimeout(3_000L) {
            controller.state.first { it.lastRestoredTarget == entryB.target }
        }
        assertEquals(listOf(DeviceSessionTarget("gw-beta-2222", sharedSid)), unarchiveCalls)
        assertEquals(listOf(hostB.hostId), refreshedHostIds)
        assertEquals(listOf(entryA.target), afterRestore.entries.map { it.target })

        // Duplicate gatewayId across two paired hosts refuses cross-routing completely
        val duplicateIndex = HostIndex(
            active = hostA.hostId,
            hosts = listOf(
                index.hosts[0].copy(gatewayId = "gw-dup-9999"),
                index.hosts[1].copy(gatewayId = "gw-dup-9999"),
            ),
        )
        val dupEntry = entryFor(hostA.copy(gatewayId = "gw-dup-9999"), sharedSid)
        assertNull(resolveArchivedSessionOwner(duplicateIndex, dupEntry))
    }

    @Test
    fun restoreFailureRetainsItemSurfacesReasonAndSucceedsOnRetryWithFreshOperationId() = runBlocking {
        val (_, pair) = hostPair()
        val (hostA, _) = pair
        val targetEntry = entryFor(hostA, "antigravity:conv-retry-1", agent = "antigravity", title = "Retry Me")

        val opSeq = AtomicInteger(0)
        val seenOpIds = mutableListOf<String>()
        var failNext = true
        var restoredCount = 0

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult = ArchivedHostFetchResult(host = host, entries = listOf(targetEntry))

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) {
                seenOpIds.add(operationId)
                if (failNext) {
                    failNext = false
                    throw IOException("网关连接超时")
                }
            }
        }

        val controller = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            operationIdFactory = { "op-${opSeq.incrementAndGet()}" },
            onRestored = { restoredCount++ },
        )

        controller.refresh()
        withTimeout(3_000L) { controller.state.first { !it.loading } }

        // First attempt fails -> item MUST stay in list with inline error reason
        controller.restore(targetEntry)
        val failedState = withTimeout(3_000L) {
            controller.state.first { targetEntry.target in it.restoreErrors }
        }
        assertEquals(listOf(targetEntry.target), failedState.entries.map { it.target })
        assertEquals(listOf(targetEntry.target), failedState.visibleItems.map { it.target })
        assertFalse(targetEntry.target in failedState.restoringTargets)
        assertEquals("网关连接超时", failedState.restoreErrors[targetEntry.target])
        assertEquals(0, restoredCount)

        // Immediate retry -> fresh operationId, succeeds and removes item
        controller.restore(targetEntry)
        val recoveredState = withTimeout(3_000L) {
            controller.state.first { it.lastRestoredTarget == targetEntry.target }
        }
        assertEquals(listOf("op-1", "op-2"), seenOpIds)
        assertTrue(recoveredState.entries.isEmpty())
        assertTrue(recoveredState.restoreErrors.isEmpty())
        assertEquals(1, restoredCount)
    }

    @Test
    fun loadingEmptyErrorPartialErrorAndSearchEmptyStatesAreCleanlyDistinguished() = runBlocking {
        val (_, pair) = hostPair()
        val (hostA, hostB) = pair
        val entryA = entryFor(hostA, "codex:only-a", title = "Alpha Task")

        var gate = CompletableDeferred<Unit>()
        var mode = "empty"

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA, hostB)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult {
                gate.await()
                return when (mode) {
                    "empty" -> ArchivedHostFetchResult(host = host, entries = emptyList())
                    "all_error" -> ArchivedHostFetchResult(host = host, errorMessage = "无法连接到该电脑网关")
                    "partial" -> if (host.hostId == hostA.hostId) {
                        ArchivedHostFetchResult(host = host, entries = listOf(entryA))
                    } else {
                        ArchivedHostFetchResult(host = host, errorMessage = "公司电脑离线")
                    }
                    else -> ArchivedHostFetchResult(host = host)
                }
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) = Unit
        }

        val controller = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Default,
            remoteSearchDebounceMs = 0L,
        )

        // 1. LOADING while requests are in-flight
        controller.refresh()
        assertEquals(ArchivedListPhase.LOADING, controller.state.value.phase)

        // 2. EMPTY when all hosts succeed with 0 archived items
        gate.complete(Unit)
        val emptyState = withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertEquals(ArchivedListPhase.EMPTY, emptyState.phase)
        assertTrue(emptyState.scopedHostErrors.isEmpty())

        // 3. ERROR when all hosts fail (must NEVER render as EMPTY)
        gate = CompletableDeferred()
        mode = "all_error"
        controller.refresh()
        gate.complete(Unit)
        val errorState = withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertEquals(ArchivedListPhase.ERROR, errorState.phase)
        assertEquals(2, errorState.scopedHostErrors.size)

        // 4. PARTIAL ERROR: healthy host items visible + failed host warning; selecting failed host shows ERROR
        gate = CompletableDeferred()
        mode = "partial"
        controller.refresh()
        gate.complete(Unit)
        val partialState = withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertEquals(ArchivedListPhase.CONTENT, partialState.phase)
        assertEquals(listOf(entryA.target), partialState.visibleItems.map { it.target })
        assertEquals(1, partialState.scopedHostErrors.size)
        assertEquals(hostB.hostId, partialState.scopedHostErrors.single().hostId)

        controller.selectHost(hostB.hostId)
        assertEquals(ArchivedListPhase.ERROR, controller.state.value.phase)

        controller.selectHost(hostA.hostId)
        assertEquals(ArchivedListPhase.CONTENT, controller.state.value.phase)
        assertTrue(controller.state.value.scopedHostErrors.isEmpty())

        // 5. Search-empty stays CONTENT (distinct from empty archive)
        controller.updateQuery("nonexistent-title")
        assertEquals(ArchivedListPhase.CONTENT, controller.state.value.phase)
        assertTrue(controller.state.value.visibleItems.isEmpty())
    }

    @Test
    fun parseArchivedSessionsResponseAndVerifyUnarchiveReceiptEnforceGatewayIdentityAndPartialPlatformHonesty() {
        val (_, pair) = hostPair()
        val (hostA, _) = pair

        // Mismatched gatewayId in multi-host mode is rejected
        val mismatchedBody = JSONObject()
            .put("gatewayId", "gw-other-9999")
            .put("sessions", JSONArray().put(buildSessionJson("codex:leak-1", "codex", "Wrong PC")))
        val mismatched = parseArchivedSessionsResponse(
            body = mismatchedBody,
            host = hostA,
            store = null,
            multiHostMode = true,
        )
        assertTrue(mismatched.entries.isEmpty())
        assertNotNull(mismatched.errorMessage)

        // Missing platforms with 0 sessions surfaces error instead of silent empty state
        val partialBody = JSONObject()
            .put("gatewayId", hostA.gatewayId)
            .put("sessions", JSONArray())
            .put("missingPlatforms", JSONArray(listOf("antigravity")))
        val partial = parseArchivedSessionsResponse(
            body = partialBody,
            host = hostA,
            store = null,
            multiHostMode = true,
        )
        assertTrue(partial.entries.isEmpty())
        assertEquals(listOf("antigravity"), partial.missingPlatforms)
        assertTrue(partial.errorMessage?.contains("antigravity") == true)

        // Valid archived response preserves archived/archivedAt/unarchive fields through PocketModels + forTheme
        val okBody = JSONObject()
            .put("gatewayId", hostA.gatewayId)
            .put(
                "sessions",
                JSONArray().put(
                    buildSessionJson(
                        id = "antigravity:conv-1",
                        agent = "antigravity",
                        title = "Archived AG",
                        archived = true,
                        archivedAt = "2026-12-15T12:34:56.000Z",
                    ),
                ),
            )
            .put("hasMore", true)
        val parsed = parseArchivedSessionsResponse(
            body = okBody,
            host = hostA,
            store = null,
            multiHostMode = true,
        )
        assertNull(parsed.errorMessage)
        assertTrue(parsed.hasMore)
        val row = parsed.entries.single()
        assertEquals(DeviceSessionTarget("gw-alpha-1111", "antigravity:conv-1"), row.target)
        assertTrue(row.projection.archived)
        assertEquals("2026-12-15T12:34:56.000Z", row.projection.archivedAt)
        assertFalse(row.projection.writable)
        assertTrue("unarchive" in row.projection.capabilities)

        // verifyUnarchiveReceipt checks ok, archived=false, gatewayId, and sessionId
        verifyUnarchiveReceipt(
            receipt = JSONObject()
                .put("ok", true)
                .put("archived", false)
                .put("gatewayId", "gw-alpha-1111")
                .put("sessionId", "antigravity:conv-1"),
            expectedGatewayId = "gw-alpha-1111",
            expectedSessionId = "antigravity:conv-1",
        )

        val badReceipts = listOf(
            JSONObject().put("ok", true).put("archived", true),
            JSONObject().put("ok", false).put("archived", false),
            JSONObject().put("ok", true).put("archived", false).put("gatewayId", "gw-wrong"),
            JSONObject().put("ok", true).put("archived", false).put("sessionId", "codex:other"),
        )
        for (bad in badReceipts) {
            val failed = runCatching {
                verifyUnarchiveReceipt(
                    receipt = bad,
                    expectedGatewayId = "gw-alpha-1111",
                    expectedSessionId = "antigravity:conv-1",
                )
            }.isFailure
            assertTrue("Expected receipt $bad to fail verification", failed)
        }
    }

    @Test
    fun remoteSearchFindsArchivedSessionsBeyondFirstPageAndRemovesRestoredTargetFromBothCaches() = runBlocking {
        val (_, pair) = hostPair()
        val (hostA, _) = pair
        val pageOneEntry = entryFor(hostA, "codex:recent-archived", title = "Recent Task")
        val deepEntry = entryFor(hostA, "codex:deep-archive-42", title = "Deep Legacy Migration")
        val remoteQueries = mutableListOf<String>()

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult {
                if (query.isBlank()) {
                    return ArchivedHostFetchResult(
                        host = host,
                        entries = listOf(pageOneEntry),
                        hasMore = true,
                    )
                }
                remoteQueries.add(query)
                val matches = listOf(pageOneEntry, deepEntry).filter {
                    it.projection.displayTitle.contains(query, ignoreCase = true)
                }
                return ArchivedHostFetchResult(host = host, entries = matches, hasMore = false)
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) = Unit
        }

        val controller = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
        )

        controller.refresh()
        withTimeout(3_000L) { controller.state.first { !it.loading } }
        assertEquals(listOf(pageOneEntry.target), controller.state.value.visibleItems.map { it.target })

        controller.updateQuery("Migration")
        val searched = withTimeout(3_000L) {
            controller.state.first { !it.searchingRemote && it.remoteSearchEntries.isNotEmpty() }
        }
        assertEquals(listOf("Migration"), remoteQueries)
        assertEquals(listOf(deepEntry.target), searched.visibleItems.map { it.target })

        controller.restore(deepEntry)
        val afterRestore = withTimeout(3_000L) {
            controller.state.first { it.lastRestoredTarget == deepEntry.target }
        }
        assertTrue(afterRestore.visibleItems.isEmpty())
        assertTrue(afterRestore.remoteSearchEntries.isEmpty())
    }

    @Test
    fun offlineDemoArchivedGatewayListsFiltersRestoresAndResetsCleanly() = runBlocking {
        for (isZh in listOf(false, true)) {
            val store = OfflineDemoArchivedSessionStore()
            val gateway = OfflineDemoArchivedGateway(
                context = null,
                isZhOverride = isZh,
                store = store,
            )
            val controller = ArchivedSessionsController(
                scope = this,
                gateway = gateway,
                ioDispatcher = Dispatchers.Unconfined,
                remoteSearchDebounceMs = 0L,
            )

            controller.refresh()
            val initial = withTimeout(3_000L) { controller.state.first { !it.loading } }
            assertEquals(ArchivedListPhase.CONTENT, initial.phase)
            assertTrue(initial.hasDeviceFilter)
            assertEquals(2, initial.hosts.size)
            assertTrue(initial.entries.size >= 4)

            // Search query filters cleanly through gateway & controller
            val sqlHost = initial.hosts.first()
            val directQueryHit = gateway.fetchArchived(sqlHost, "SQLite", 20)
            assertEquals(1, directQueryHit.entries.size)
            assertEquals("fixture:demo:archived-codex-sqlite", directQueryHit.entries.single().item.id)

            controller.updateQuery("SQLite")
            assertEquals(listOf("fixture:demo:archived-codex-sqlite"), controller.state.value.visibleItems.map { it.item.id })

            // Restore removes entry from archived list and emits a writable active session
            val targetEntry = controller.state.value.visibleItems.single()
            controller.restore(targetEntry)
            val afterRestore = withTimeout(3_000L) {
                controller.state.first { it.lastRestoredTarget == targetEntry.target }
            }
            assertEquals(initial.entries.size - 1, afterRestore.entries.size)
            assertFalse(afterRestore.entries.any { it.item.id == targetEntry.item.id })
            assertTrue(store.isRestored(targetEntry.item.id))

            val promoted = store.restoredSessions.value.single()
            assertEquals(targetEntry.item.id, promoted.id)
            assertFalse(promoted.archived)
            assertTrue(promoted.writable)
            assertTrue("send" in promoted.capabilities)

            // Subsequent refresh keeps restored session out until store.reset()
            controller.updateQuery("")
            controller.refresh()
            val afterReopen = withTimeout(3_000L) { controller.state.first { !it.loading } }
            assertEquals(initial.entries.size - 1, afterReopen.entries.size)

            // Reset brings all archived sessions back
            store.reset()
            controller.refresh()
            val afterReset = withTimeout(3_000L) { controller.state.first { !it.loading } }
            assertEquals(initial.entries.size, afterReset.entries.size)
            assertTrue(store.restoredSessions.value.isEmpty())
        }
    }

    @Test
    fun cacheHitOnRevisitAvoidsLoadingFlashAndSkipsNetworkWhileFreshThenSilentlyRefreshesWhenStale() = runBlocking {
        val (_, pair) = hostPair()
        val (hostA, _) = pair
        val hostSignature = "${hostA.hostId}:${hostA.gatewayId}#${hostA.hostId}"
        val initialEntry = entryFor(hostA, "codex:archived-1", title = "Initial Archived", archivedAt = "2026-12-15T09:00:00.000Z")
        val newerEntry = entryFor(hostA, "codex:archived-2", title = "Newly Archived", archivedAt = "2026-12-15T10:30:00.000Z")

        var clockMs = 1_000_000L
        val cache = ArchivedSessionsCache(staleAfterMs = 60_000L, nowMs = { clockMs })
        val fetchCount = AtomicInteger(0)
        val serverItems = mutableListOf(initialEntry)
        var staleGate: CompletableDeferred<Unit>? = null

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult {
                fetchCount.incrementAndGet()
                staleGate?.await()
                return ArchivedHostFetchResult(host = host, entries = serverItems.toList())
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) = Unit
        }

        // First entry: cache miss -> fetches from gateway and populates cache
        val firstVisit = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        firstVisit.loadForHost(hostSignature, forceRefresh = false)
        val firstLoaded = withTimeout(3_000L) { firstVisit.state.first { !it.loading } }
        assertEquals(1, fetchCount.get())
        assertEquals(listOf(initialEntry.target), firstLoaded.entries.map { it.target })

        // Revisit while fresh (< 60s): Frame 0 immediately shows cached items, zero loading flash, zero network call
        clockMs += 15_000L
        val secondVisit = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        assertFalse(secondVisit.state.value.loading)
        assertEquals(ArchivedListPhase.CONTENT, secondVisit.state.value.phase)
        assertEquals(listOf(initialEntry.target), secondVisit.state.value.entries.map { it.target })

        secondVisit.loadForHost(hostSignature, forceRefresh = false)
        assertEquals(1, fetchCount.get())
        assertFalse(secondVisit.state.value.loading)
        assertEquals(listOf(initialEntry.target), secondVisit.state.value.entries.map { it.target })

        // Revisit after stale threshold (>= 60s): cached items visible immediately, background refresh picks up new item
        clockMs += 60_000L
        serverItems.add(newerEntry)
        staleGate = CompletableDeferred()
        val staleVisit = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Default,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        staleVisit.loadForHost(hostSignature, forceRefresh = false)
        assertFalse("Silent stale refresh must not flash loading spinner", staleVisit.state.value.loading)
        assertEquals(ArchivedListPhase.CONTENT, staleVisit.state.value.phase)
        assertEquals(listOf(initialEntry.target), staleVisit.state.value.entries.map { it.target })

        staleGate.complete(Unit)
        val updated = withTimeout(3_000L) {
            staleVisit.state.first { it.entries.size == 2 }
        }
        assertEquals(2, fetchCount.get())
        assertEquals(listOf(newerEntry.target, initialEntry.target), updated.entries.map { it.target })
    }

    @Test
    fun cacheOptimisticallyRemovesRestoredItemInvalidatesOnExternalArchiveAndSupportsForcedRefresh() = runBlocking {
        val (_, pair) = hostPair()
        val (hostA, _) = pair
        val hostSignature = "${hostA.hostId}:${hostA.gatewayId}#${hostA.hostId}"
        val entry1 = entryFor(hostA, "codex:arch-1", title = "Keep Me", archivedAt = "2026-12-15T09:00:00.000Z")
        val entry2 = entryFor(hostA, "codex:arch-2", title = "Restore Me", archivedAt = "2026-12-15T10:00:00.000Z")
        val entry3 = entryFor(hostA, "codex:arch-3", title = "Archived Later", archivedAt = "2026-12-15T11:00:00.000Z")

        val serverItems = mutableListOf(entry1, entry2)
        val fetchCount = AtomicInteger(0)
        val cache = ArchivedSessionsCache(staleAfterMs = 60_000L, nowMs = { 5_000L })

        val gateway = object : ArchivedSessionsGateway {
            override fun listHosts(): List<ArchivedHostDescriptor> = listOf(hostA)

            override suspend fun fetchArchived(
                host: ArchivedHostDescriptor,
                query: String,
                limit: Int,
            ): ArchivedHostFetchResult {
                fetchCount.incrementAndGet()
                return ArchivedHostFetchResult(host = host, entries = serverItems.toList())
            }

            override suspend fun unarchive(entry: ArchivedSessionEntry, operationId: String) {
                serverItems.removeAll { it.target == entry.target }
            }
        }

        // Initial load populates cache
        val visit1 = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        visit1.loadForHost(hostSignature, forceRefresh = false)
        withTimeout(3_000L) { visit1.state.first { !it.loading } }
        assertEquals(1, fetchCount.get())

        // Restore entry2 -> optimistically removed from cache; revisit stays instant with only entry1
        visit1.restore(entry2)
        withTimeout(3_000L) { visit1.state.first { it.lastRestoredTarget == entry2.target } }

        val visitAfterRestore = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        visitAfterRestore.loadForHost(hostSignature, forceRefresh = false)
        assertEquals(1, fetchCount.get())
        assertEquals(listOf(entry1.target), visitAfterRestore.state.value.entries.map { it.target })

        // Explicit forced refresh (e.g. user taps Refresh / pull-to-refresh) refetches even while cache is fresh
        visitAfterRestore.loadForHost(hostSignature, forceRefresh = true)
        withTimeout(3_000L) { visitAfterRestore.state.first { !it.loading } }
        assertEquals(2, fetchCount.get())

        // Archiving a session elsewhere in the app invalidates host cache -> next visit fetches entry3
        serverItems.add(entry3)
        cache.invalidate(hostA.hostId)
        assertNull(cache.get(hostSignature))

        val visitAfterExternalArchive = ArchivedSessionsController(
            scope = this,
            gateway = gateway,
            ioDispatcher = Dispatchers.Unconfined,
            remoteSearchDebounceMs = 0L,
            cache = cache,
            initialHostSignature = hostSignature,
        )
        visitAfterExternalArchive.loadForHost(hostSignature, forceRefresh = false)
        val reloaded = withTimeout(3_000L) { visitAfterExternalArchive.state.first { !it.loading } }
        assertEquals(3, fetchCount.get())
        assertEquals(listOf(entry3.target, entry1.target), reloaded.entries.map { it.target })
    }
}
