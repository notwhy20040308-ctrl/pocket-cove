package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalAndDirectoryBrowserTest {

    @Test
    fun t07DualTabAndDualPaneParallelInputStayStrictlyIsolated() {
        val initial = TerminalWorkspaceState(dualPaneEnabled = true)
        val (s1, tabA) = TerminalTabSessionManager.openTab(
            state = initial,
            gatewayId = "gw-home",
            hostLabel = "Home",
            paneId = TerminalWorkspaceState.DEFAULT_PANE_ID,
            workingDir = "/home/dev/repo-a",
            transportCapability = TerminalTransportCapability.ReadyDirectSsh,
            connectionState = TerminalConnectionState.Connected,
            tabId = "tab-a",
            nowMs = 1_000L,
        )
        val (s2, tabB) = TerminalTabSessionManager.openTab(
            state = s1,
            gatewayId = "gw-work",
            hostLabel = "Work",
            paneId = TerminalWorkspaceState.SECONDARY_PANE_ID,
            workingDir = "/srv/work/repo-b",
            transportCapability = TerminalTransportCapability.ReadyDirectSsh,
            connectionState = TerminalConnectionState.Connected,
            tabId = "tab-b",
            nowMs = 1_001L,
        )

        // Focus is on secondary pane (tabB). Typing via focused pane goes ONLY to tabB.
        assertEquals(TerminalWorkspaceState.SECONDARY_PANE_ID, s2.focusedPaneId)
        val s3 = TerminalTabSessionManager.typeIntoFocusedPane(s2, "git status")
        assertEquals("", s3.tabById(tabA.tabId)!!.draftInput)
        assertEquals("git status", s3.tabById(tabB.tabId)!!.draftInput)

        // Switch focus to primary pane (tabA) and type a different command.
        val s4 = TerminalTabSessionManager.focusPane(s3, TerminalWorkspaceState.DEFAULT_PANE_ID)
        val s5 = TerminalTabSessionManager.typeIntoFocusedPane(s4, "ls -la")
        assertEquals("ls -la", s5.tabById(tabA.tabId)!!.draftInput)
        assertEquals("git status", s5.tabById(tabB.tabId)!!.draftInput)

        // Change workingDir and append output on tabA; tabB remains completely untouched.
        val s6 = TerminalTabSessionManager.updateWorkingDir(s5, tabA.tabId, "/home/dev/repo-a/docs")
        val s7 = TerminalTabSessionManager.appendOutput(s6, tabA.tabId, listOf("README.md", "spec.md"))
        val submitA = TerminalTabSessionManager.submitInteractiveCommand(s7, tabA.tabId, nowMs = 2_000L, commandId = "cmd-a1")
        assertTrue(submitA.dispatched)

        val finalA = submitA.state.tabById(tabA.tabId)!!
        val finalB = submitA.state.tabById(tabB.tabId)!!
        assertEquals("", finalA.draftInput)
        assertEquals("/home/dev/repo-a/docs", finalA.workingDir)
        assertEquals(listOf("README.md", "spec.md", "$ ls -la"), finalA.bufferLines)
        assertEquals("cmd-a1", finalA.pendingCommand?.commandId)

        assertEquals("git status", finalB.draftInput)
        assertEquals("/srv/work/repo-b", finalB.workingDir)
        assertTrue(finalB.bufferLines.isEmpty())
        assertNull(finalB.pendingCommand)

        // Closing tabA leaves tabB intact and moves focus cleanly to secondary pane.
        val afterClose = TerminalTabSessionManager.closeTab(submitA.state, tabA.tabId)
        assertNull(afterClose.tabById(tabA.tabId))
        assertEquals(tabB.tabId, afterClose.focusedTab()?.tabId)
        assertEquals("git status", afterClose.focusedTab()?.draftInput)
    }

    @Test
    fun t07DisconnectMarksInteractiveCommandAwaitingVerificationAndNeverAutoReplays() {
        val (s1, tab1) = TerminalTabSessionManager.openTab(
            state = TerminalWorkspaceState(),
            gatewayId = "gw-work",
            hostLabel = "Work",
            paneId = TerminalWorkspaceState.DEFAULT_PANE_ID,
            transportCapability = TerminalTransportCapability.ReadyDirectSsh,
            connectionState = TerminalConnectionState.Connected,
            tabId = "tab-1",
            nowMs = 10_000L,
        )
        val (s2, tab2) = TerminalTabSessionManager.openTab(
            state = s1,
            gatewayId = "gw-home",
            hostLabel = "Home",
            paneId = TerminalWorkspaceState.SECONDARY_PANE_ID,
            transportCapability = TerminalTransportCapability.ReadyDirectSsh,
            connectionState = TerminalConnectionState.Connected,
            tabId = "tab-2",
            nowMs = 10_001L,
        )

        val submitted = TerminalTabSessionManager.submitInteractiveCommand(
            state = s2,
            tabId = tab1.tabId,
            command = "systemctl restart gateway",
            nowMs = 10_100L,
            commandId = "cmd-restart",
        )
        assertTrue(submitted.dispatched)
        assertEquals(PendingCommandState.InFlight, submitted.state.tabById(tab1.tabId)!!.pendingCommand?.state)
        assertEquals(false, submitted.state.tabById(tab1.tabId)!!.pendingCommand?.replayAllowed)

        // Disconnect tab1 while interactive command is in-flight.
        val disconnected = TerminalTabSessionManager.onDisconnect(submitted.state, tab1.tabId, "ssh pipe dropped")
        val afterDrop1 = disconnected.tabById(tab1.tabId)!!
        val afterDrop2 = disconnected.tabById(tab2.tabId)!!
        assertEquals(TerminalConnectionState.Disconnected, afterDrop1.connectionState)
        assertEquals(PendingCommandState.AwaitingVerification, afterDrop1.pendingCommand?.state)
        assertEquals(false, afterDrop1.pendingCommand?.replayAllowed)
        // Other tab stays connected and unaffected.
        assertEquals(TerminalConnectionState.Connected, afterDrop2.connectionState)

        // Stale completion callback while awaiting verification must NEVER mark it confirmed.
        val staleComplete = TerminalTabSessionManager.markInteractiveCommandCompleted(
            disconnected,
            tab1.tabId,
            "cmd-restart",
            listOf("done"),
        )
        assertEquals(PendingCommandState.AwaitingVerification, staleComplete.tabById(tab1.tabId)!!.pendingCommand?.state)

        // Submitting while disconnected must NOT queue or dispatch offline.
        val offlineAttempt = TerminalTabSessionManager.submitInteractiveCommand(
            disconnected,
            tab1.tabId,
            command = "whoami",
        )
        assertFalse(offlineAttempt.dispatched)
        assertEquals("Disconnected", offlineAttempt.blockedReason)
        assertEquals(PendingCommandState.AwaitingVerification, offlineAttempt.state.tabById(tab1.tabId)!!.pendingCommand?.state)

        // Reconnect must NEVER auto-replay the pending interactive command and NEVER falsely mark it Completed.
        val replayedCommands = mutableListOf<String>()
        val reconnected = TerminalTabSessionManager.onReconnect(
            state = disconnected,
            tabId = tab1.tabId,
            managedSnapshots = emptyList(),
            dispatchInteractive = { replayedCommands += it },
        )
        val afterReconnect = reconnected.tabById(tab1.tabId)!!
        assertEquals(TerminalConnectionState.Connected, afterReconnect.connectionState)
        assertTrue("Interactive command must never auto-replay on reconnect", replayedCommands.isEmpty())
        assertEquals(0, afterReconnect.autoReplayedCount)
        assertEquals(PendingCommandState.AwaitingVerification, afterReconnect.pendingCommand?.state)

        // Explicit operator acknowledgement transitions out of AwaitingVerification.
        val resolved = TerminalTabSessionManager.acknowledgePendingVerification(
            reconnected,
            tab1.tabId,
            confirmedExecuted = true,
        )
        assertEquals(PendingCommandState.Confirmed, resolved.tabById(tab1.tabId)!!.pendingCommand?.state)
    }

    @Test
    fun t07ManagedTasksSurviveDisconnectAndReconcileOutputAndExitCodeByTaskId() {
        val (s1, tab) = TerminalTabSessionManager.openTab(
            state = TerminalWorkspaceState(),
            gatewayId = "gw-work",
            hostLabel = "Work",
            transportCapability = TerminalTransportCapability.ReadyDirectSsh,
            connectionState = TerminalConnectionState.Connected,
            tabId = "tab-maint",
            nowMs = 20_000L,
        )
        val s2 = TerminalTabSessionManager.startManagedTask(
            state = s1,
            tabId = tab.tabId,
            taskId = "task-update-01",
            command = "pocket-cove upgrade --verify",
            nowMs = 20_100L,
        )
        val s3 = TerminalTabSessionManager.startManagedTask(
            state = s2,
            tabId = tab.tabId,
            taskId = "task-probe-02",
            command = "pocket-cove probe --strict",
            nowMs = 20_200L,
        )

        // Disconnect does NOT claim managed tasks were cancelled or completed.
        val dropped = TerminalTabSessionManager.onDisconnect(s3, tab.tabId, "network roam")
        val tasksWhileDropped = dropped.tabById(tab.tabId)!!.managedTasks
        assertEquals(2, tasksWhileDropped.size)
        assertTrue(tasksWhileDropped.all { it.state == ManagedTaskState.Running && it.exitCode == null && it.disconnectedWhileRunning })

        // Reconnect reconciles both managed tasks by taskId with verifiable outputTail and exitCode.
        val reconnected = TerminalTabSessionManager.onReconnect(
            state = dropped,
            tabId = tab.tabId,
            managedSnapshots = listOf(
                ManagedTaskSnapshot(
                    taskId = "task-update-01",
                    state = ManagedTaskState.Succeeded,
                    outputTail = "health ok; gatewayId=gw-work; version=0.2.5",
                    exitCode = 0,
                    updatedAtMs = 25_000L,
                ),
                ManagedTaskSnapshot(
                    taskId = "task-probe-02",
                    state = ManagedTaskState.Failed,
                    outputTail = "port 8899 check failed; rollback complete",
                    exitCode = 1,
                    updatedAtMs = 25_100L,
                ),
            ),
        )
        val reconciled = reconnected.tabById(tab.tabId)!!.managedTasks.associateBy { it.taskId }
        val t1 = reconciled["task-update-01"]!!
        assertEquals("pocket-cove upgrade --verify", t1.command)
        assertEquals(ManagedTaskState.Succeeded, t1.state)
        assertEquals(0, t1.exitCode)
        assertEquals("health ok; gatewayId=gw-work; version=0.2.5", t1.outputTail)
        assertFalse(t1.disconnectedWhileRunning)
        assertTrue(t1.state.isTerminal)

        val t2 = reconciled["task-probe-02"]!!
        assertEquals("pocket-cove probe --strict", t2.command)
        assertEquals(ManagedTaskState.Failed, t2.state)
        assertEquals(1, t2.exitCode)
        assertEquals("port 8899 check failed; rollback complete", t2.outputTail)
        assertFalse(t2.disconnectedWhileRunning)
    }

    @Test
    fun honestSshTransportCapabilityNeverFabricatesMobileReadinessOrMasksGatewayOffline() {
        val sshReadyGwOffline = DeviceMaintenanceStatus(
            network = NetworkObservation(state = NetworkLinkState.REACHABLE, route = NetworkRouteKind.DIRECT),
            gateway = GatewayObservation(state = GatewayServiceState.OFFLINE),
            ssh = SshObservation(state = SshMaintenanceState.GRANTED, authorized = true),
        )
        assertEquals(
            TerminalTransportCapability.AwaitingMobileSshBinding,
            TerminalTabSessionManager.resolveTransportCapability(sshReadyGwOffline, nativeSshBound = false),
        )
        assertEquals(
            TerminalConnectionState.AwaitingTransportBinding,
            TerminalTabSessionManager.initialConnectionState(TerminalTransportCapability.AwaitingMobileSshBinding),
        )
        assertEquals(
            TerminalTransportCapability.ReadyDirectSsh,
            TerminalTabSessionManager.resolveTransportCapability(sshReadyGwOffline, nativeSshBound = true),
        )

        val netOffline = sshReadyGwOffline.copy(network = NetworkObservation(state = NetworkLinkState.OFFLINE))
        assertEquals(
            TerminalTransportCapability.NetworkOffline,
            TerminalTabSessionManager.resolveTransportCapability(netOffline, nativeSshBound = true),
        )

        val sshStopped = sshReadyGwOffline.copy(ssh = SshObservation(state = SshMaintenanceState.STOPPED))
        assertEquals(
            TerminalTransportCapability.SshUnavailable,
            TerminalTabSessionManager.resolveTransportCapability(sshStopped, nativeSshBound = true),
        )

        assertEquals(
            TerminalTransportCapability.Unknown,
            TerminalTabSessionManager.resolveTransportCapability(null, nativeSshBound = false),
        )
    }

    @Test
    fun t05DirectoryBrowserEnforcesReadOnlyPermissionPathContainmentAndGatewayIdentity() {
        // 1. Path containment rejects traversal, absolute paths, backslashes, and protected segments.
        val unsafePaths = listOf(
            "..",
            "../outside",
            "docs/../../etc/passwd",
            "/etc/passwd",
            "\\Windows\\System32",
            "C:/Users/secret",
            "docs\\plan.md",
            "~/.ssh/id_rsa",
            ".git/config",
            "docs/.env",
            "docs/.env.local",
            "secrets/token.txt",
            "node_modules/pkg/index.js",
            "trailing.",
            "trailing ",
            "bad\u0000name",
        )
        for (unsafe in unsafePaths) {
            assertNull("Expected unsafe path rejected: $unsafe", RemoteDirectoryPath.normalizeRelativePath(unsafe))
            assertTrue(
                "Expected buildPreviewPath to reject $unsafe",
                runCatching { RemoteDirectoryPath.buildPreviewPath("r_0123456789ab", unsafe) }.isFailure,
            )
        }

        // Valid relative paths and breadcrumbs.
        assertEquals("", RemoteDirectoryPath.normalizeRelativePath(""))
        assertEquals("docs/specs/plan.md", RemoteDirectoryPath.normalizeRelativePath("docs/specs/plan.md"))
        assertEquals("docs", RemoteDirectoryPath.parentRelativePath("docs/specs"))
        assertEquals("", RemoteDirectoryPath.parentRelativePath("docs"))
        assertEquals(
            listOf(
                DirectoryBreadcrumb("alpha", ""),
                DirectoryBreadcrumb("docs", "docs"),
                DirectoryBreadcrumb("specs", "docs/specs"),
            ),
            RemoteDirectoryPath.breadcrumbs("alpha", "docs/specs"),
        )
        assertEquals(
            "/api/device/files/list?root=r_0123456789ab&path=docs%2Fspecs",
            RemoteDirectoryPath.buildListPath("r_0123456789ab", "docs/specs"),
        )
        assertEquals(
            "/api/device/files/preview?root=r_0123456789ab&path=README.md",
            RemoteDirectoryPath.buildPreviewPath("r_0123456789ab", "README.md"),
        )

        // 2. Roots parsing keeps read-only honest (never upgrades read_only to writable) and rejects bad IDs.
        val rootsJson = JSONObject()
            .put("ok", true)
            .put("gatewayId", "gw-work")
            .put("permission", "read_only")
            .put("writable", true) // Malformed claim must not override read_only!
            .put("independentOfDelegation", true)
            .put("maxPreviewBytes", 65536)
            .put(
                "roots",
                JSONArray()
                    .put(
                        JSONObject()
                            .put("id", "r_aabbccddeeff")
                            .put("label", "project-alpha")
                            .put("path", "/srv/project-alpha")
                            .put("permission", "read_only")
                            .put("writable", true)
                            .put("independentOfDelegation", true),
                    )
                    .put(
                        JSONObject()
                            .put("id", "../bad-id")
                            .put("label", "evil"),
                    ),
            )
        val parsedRoots = RemoteDirectoryBrowserParser.parseRoots(rootsJson)
        assertTrue(parsedRoots.isReadOnly)
        assertFalse(parsedRoots.writable)
        assertTrue(parsedRoots.independentOfDelegation)
        assertEquals(1, parsedRoots.roots.size)
        assertEquals("r_aabbccddeeff", parsedRoots.roots.single().id)
        assertTrue(parsedRoots.roots.single().isReadOnly)

        // 3. Listing parser drops escaped or forbidden entries from untrusted responses.
        val listingJson = JSONObject()
            .put("ok", true)
            .put("gatewayId", "gw-work")
            .put("root", JSONObject().put("id", "r_aabbccddeeff").put("label", "project-alpha"))
            .put("path", "docs")
            .put("permission", "read_only")
            .put("independentOfDelegation", true)
            .put(
                "entries",
                JSONArray()
                    .put(JSONObject().put("name", "plan.md").put("relativePath", "docs/plan.md").put("isDir", false).put("size", 256))
                    .put(JSONObject().put("name", "escape").put("relativePath", "../secret.txt").put("isDir", false).put("size", 99))
                    .put(JSONObject().put("name", ".env").put("relativePath", "docs/.env").put("isDir", false).put("size", 12)),
            )
        val listing = RemoteDirectoryBrowserParser.parseListing(listingJson)
        assertEquals(1, listing.entries.size)
        assertEquals("docs/plan.md", listing.entries.single().relativePath)

        // 4. Preview parser preserves SHA-256, byteLength, and truncated status.
        val previewJson = JSONObject()
            .put("ok", true)
            .put("gatewayId", "gw-work")
            .put("root", JSONObject().put("id", "r_aabbccddeeff").put("label", "project-alpha"))
            .put("path", "docs/plan.md")
            .put("name", "plan.md")
            .put("permission", "read_only")
            .put("independentOfDelegation", true)
            .put("content", "# Plan\nOK")
            .put("truncated", true)
            .put("byteLength", 131072)
            .put("previewByteLength", 65536)
            .put("sha256", "ABCDEF0123456789")
            .put("sha256Scope", "preview")
        val preview = RemoteDirectoryBrowserParser.parsePreview(previewJson)
        assertEquals("plan.md", preview.name)
        assertTrue(preview.truncated)
        assertEquals(131072L, preview.byteLength)
        assertEquals("abcdef0123456789", preview.sha256)
        assertEquals("preview", preview.sha256Scope)

        // 5. Client rejects cross-gateway identity mismatch cleanly.
        val mismatchClient = RemoteDirectoryBrowserClient(expectedGatewayId = "gw-work") {
            JSONObject().put("ok", true).put("gatewayId", "gw-other").put("roots", JSONArray())
        }
        val err = runCatching { mismatchClient.fetchRoots() }.exceptionOrNull()
        assertNotNull(err)
        assertTrue(err is DestinationRefused)
    }
}
