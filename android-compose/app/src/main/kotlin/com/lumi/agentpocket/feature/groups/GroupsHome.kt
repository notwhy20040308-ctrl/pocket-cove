package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal val LocalGroupMove = compositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun GroupsHome(
    vm: AgentPocketViewModel, state: AgentPocketUiState,
    onHostChange: () -> Unit, onScan: () -> Unit, onConnection: () -> Unit,
    content: @Composable () -> Unit,
) {
    val strings = LocalContext.current
    val context = strings.applicationContext
    val scope = rememberCoroutineScope()
    val api = remember(vm.store) { SessionGroups(context, vm.store) }
    var index by remember { mutableStateOf(vm.hosts.index()) }
    var directory by remember { mutableStateOf(GroupDirectory()) }
    var panel by remember { mutableStateOf("") }
    var moveId by remember { mutableStateOf("") }
    var alias by remember { mutableStateOf("") }
    var tail by remember { mutableStateOf("") }
    var editingGroup by remember { mutableStateOf<SessionGroup?>(null) }
    var archiveGroup by remember { mutableStateOf<SessionGroup?>(null) }
    var archivePreview by remember { mutableStateOf<JSONObject?>(null) }
    var plan by remember { mutableStateOf<JSONObject?>(null) }
    var aiPlanningTarget by remember { mutableStateOf("") }
    var aiDispatchedPlanId by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val owner = LocalLifecycleOwner.current
    val refreshLock = remember(api) { Mutex() }

    suspend fun refresh() = refreshLock.withLock {
        val next = api.directory()
        if (next != directory) directory = next
    }

    LaunchedEffect(api, owner, state.offlineDemoMode) {
        if (state.offlineDemoMode) return@LaunchedEffect
        api.cached()?.let { if (directory.revision < 0) directory = it }
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                snapshotFlow { directory.partial }.collectLatest { partial ->
                    var interval = if (partial) 5_000L else 60_000L
                    while (true) {
                        delay(interval)
                        if (partial || directory.groups.isNotEmpty()) {
                            try { refresh() } catch (e: CancellationException) { throw e } catch (_: Exception) { }
                        }
                        interval = (interval * 2).coerceAtMost(60_000L)
                    }
                }
            }
            api.revisions().collect { rev ->
                // Skip redundant initial full fetch if cached snapshot already matches revision 0 with no groups.
                if (rev == 0L && directory.revision == 0L && directory.groups.isEmpty() && !directory.partial) return@collect
                var backoffMs = 15_000L
                for (attempt in 0 until 3) {
                    try {
                        refresh()
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        if (attempt < 2) {
                            delay(backoffMs)
                            backoffMs = (backoffMs * 2).coerceAtMost(60_000L)
                        }
                    }
                }
            }
        }
    }

    val online = state.connMeta.observedAt.isNotEmpty() && state.connMeta.online && !state.connMeta.stale
    LaunchedEffect(online, state.offlineDemoMode) {
        if (!state.offlineDemoMode) index = withContext(Dispatchers.IO) {
            vm.hosts.observe(vm.store.hostId, online)
        }
    }

    LaunchedEffect(panel, aiPlanningTarget, aiDispatchedPlanId) {
        if (panel != "plan" || aiPlanningTarget.isBlank() || state.offlineDemoMode) return@LaunchedEffect
        repeat(45) {
            delay(3_500L)
            val resp = runCatching { api.request("GET", "/ai-plan") }.getOrNull() ?: return@repeat
            val job = resp.optJSONObject("job")
            val latest = resp.optJSONObject("plan")
            val latestId = latest?.optString("planId").orEmpty()
            if (latest != null && latestId.isNotBlank() && latestId != aiDispatchedPlanId) {
                plan = latest
                aiPlanningTarget = ""
                aiDispatchedPlanId = ""
                vm.showToast(strings.getString(R.string.groups_ai_plan_ready))
                runCatching { refresh() }
                return@LaunchedEffect
            }
            if (aiPlanningTarget == EPHEMERAL_AI_PLANNER_ID && job?.optString("state") == "failed") {
                aiPlanningTarget = ""
                aiDispatchedPlanId = ""
                error = job.optString("error").ifBlank { strings.getString(R.string.groups_error) }
                return@LaunchedEffect
            }
        }
    }

    fun perform(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                error = e.localizedMessage ?: strings.getString(R.string.groups_error)
                runCatching { refresh() }
            } finally { busy = false }
        }
    }

    fun changeHost(id: String) {
        if (id == vm.store.hostId) { panel = ""; return }
        vm.leaveHost()
        vm.hosts.select(id)
        onHostChange()
    }

    val host = index.hosts.firstOrNull { it.hostId == vm.store.hostId } ?: return
    val hostName = host.alias.ifBlank { stringResource(R.string.groups_host_default) }

    // Stable state holder & callback prevent CompositionLocalProvider from invalidating the entire app tree on every state tick.
    val latestHostName by rememberUpdatedState(hostName)
    val deck = remember(api, vm.store) {
        val storedGroupsMode = parseStoredGroupsMode(vm.store.get(HOME_DECK_GROUPS_MODE_KEY, "1"))
        val storedTabIndex = parseStoredSessionsTabIndex(vm.store.get(HOME_DECK_TAB_INDEX_KEY, ""))
        DeckActions(
            initialDirectory = directory,
            initialHost = hostName,
            initialHostCount = index.hosts.size,
            initialOnline = online,
            initialShowGroupsMode = storedGroupsMode,
            onShowGroupsModeChange = { groups ->
                vm.store.put(HOME_DECK_GROUPS_MODE_KEY, if (groups) "1" else "0")
            },
            initialSessionsTabIndex = storedTabIndex,
            onSessionsTabIndexChange = { idx ->
                vm.store.put(HOME_DECK_TAB_INDEX_KEY, idx.toString())
            },
            hosts = {
                alias = latestHostName
                tail = vm.store.get("tailscale_base", "")
                panel = "hosts"
                error = ""
            },
            organize = {
                panel = "plan"
                error = ""
                plan = null
                perform {
                    plan = api.request("GET", "/ai-plan").optJSONObject("plan")
                        ?: api.request("POST", "/ai-plan", operation())
                    refresh()
                }
            },
            archive = { group ->
                archiveGroup = group
                archivePreview = null
                panel = "archive"
                error = ""
                perform { archivePreview = api.request("POST", "/${group.id}/archive-completed", operation()) }
            },
            openMember = { member -> vm.openChat(PocketModels.parseSession(member.raw, vm.store)) },
            createGroup = {
                editingGroup = null
                panel = "edit"
                error = ""
            },
            editGroup = { group ->
                editingGroup = group
                panel = "edit"
                error = ""
            }
        )
    }
    if (deck.directory != directory) deck.directory = directory
    if (deck.host != hostName) deck.host = hostName
    if (deck.hostCount != index.hosts.size) deck.hostCount = index.hosts.size
    if (deck.online != online) deck.online = online

    val moveHandler = remember(api, vm.store) {
        { id: String ->
            moveId = id
            panel = "move"
            error = ""
        }
    }

    CompositionLocalProvider(
        LocalSessionDeck provides if (state.offlineDemoMode && state.perspective == "platform") null else deck,
        LocalGroupMove provides if (state.offlineDemoMode) null else moveHandler
    ) {
        content()
    }

    if (panel == "") return
    val tokens = rememberUiSkinTokens(state.nightMode, state.themePalette)
    val fastScrollDesc = stringResource(R.string.groups_fast_scroll)
    val ephemeralLabel = stringResource(R.string.groups_ai_ephemeral_label)
    val descriptors = LocalPlatformDescriptors.current
    val plannerCandidates = remember(state.sessions, directory.members, ephemeralLabel, descriptors) {
        val existing = state.sessions
            .filter { it.writable && descriptors[it.agent]?.attachmentMode == "local_path" }
            .sortedWith(
                compareByDescending<PocketModels.SessionItem> { directory.members[it.id]?.pinned == true }
                    .thenBy { it.status == "running" }
                    .thenByDescending { it.timestampMs }
            )
            .take(6)
            .map { PlannerCandidate(id = it.id, agent = it.agent, title = it.displayTitle.ifBlank { it.id }) }
        listOf(PlannerCandidate(id = EPHEMERAL_AI_PLANNER_ID, agent = "codex", title = ephemeralLabel)) + existing
    }
    AdaptiveThemeBottomSheet(onDismissRequest = { panel = "" }, night = state.nightMode, palette = state.themePalette) {
        if (panel == "plan") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                GroupSmartPlanSheet(
                    plan = plan,
                    directory = directory,
                    busy = busy,
                    tokens = tokens,
                    night = state.nightMode,
                    palette = state.themePalette,
                    errorMessage = error,
                    plannerCandidates = plannerCandidates,
                    aiPlanningTarget = aiPlanningTarget,
                    onAskAiPlan = { candidate ->
                        perform {
                            val currentPlanId = plan?.optString("planId").orEmpty()
                            if (candidate.id == EPHEMERAL_AI_PLANNER_ID) {
                                api.request("POST", "/ai-plan", operation().put("mode", "ephemeral"))
                                aiDispatchedPlanId = currentPlanId
                                aiPlanningTarget = EPHEMERAL_AI_PLANNER_ID
                                vm.showToast(strings.getString(R.string.groups_ai_ephemeral_running))
                            } else {
                                api.request("POST", "/ai-plan", operation().put("agentSessionId", candidate.id))
                                aiDispatchedPlanId = currentPlanId
                                aiPlanningTarget = candidate.title.ifBlank { candidate.id }
                                vm.showToast(strings.getString(R.string.groups_ai_plan_pending, aiPlanningTarget))
                            }
                        }
                    },
                    onApply = { planId ->
                        perform {
                            api.request("POST", "/ai-apply", JSONObject()
                                .put("planId", planId)
                                .put("operationId", "apply-$planId"))
                            refresh()
                            plan = null
                            aiPlanningTarget = ""
                            panel = ""
                        }
                    },
                    onRegenerate = {
                        perform {
                            aiPlanningTarget = ""
                            plan = api.request("POST", "/ai-plan", operation())
                            refresh()
                        }
                    },
                    onUndo = {
                        perform {
                            api.request("POST", "/undo", operation(directory.revision)
                                .put("operationId", "undo-group-${directory.revision}"))
                            refresh()
                            plan = null
                            aiPlanningTarget = ""
                        }
                    }
                )
                Spacer(Modifier.height(4.dp))
            }
        } else {
            val sheetScrollState = rememberScrollState()
            Box(Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(sheetScrollState)
                        .padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    when (panel) {
                        "hosts" -> GroupHostsSheet(
                            index = index,
                            activeHost = host,
                            initialAlias = alias,
                            initialTailscale = tail,
                            tokens = tokens,
                            night = state.nightMode,
                            onSelectHost = ::changeHost,
                            onRemoveHost = { id ->
                                index = vm.hosts.remove(id)
                                if (index.active != vm.store.hostId) { vm.leaveHost(); onHostChange() }
                            },
                            onSaveHostMeta = { newAlias, normalizedTail ->
                                index = vm.hosts.rename(host.hostId, newAlias)
                                if (vm.store.get("tailscale_base", "") != normalizedTail) {
                                    vm.leaveHost()
                                    vm.store.putAll(mapOf("tailscale_base" to normalizedTail, "last_good_base" to "", "last_good_channel" to ""))
                                    PocketHttp.bumpPairingVersion(vm.store)
                                    PocketHttp.invalidateLanAdmissionForManualRetry(vm.store)
                                    onHostChange()
                                } else {
                                    panel = ""
                                }
                            },
                            onOpenConnection = { panel = ""; onConnection() },
                            onOpenScan = { panel = ""; onScan() },
                        )
                        "move" -> {
                            val targetSession = state.sessions.firstOrNull { it.id == moveId }
                            val targetTitle = targetSession?.displayTitle
                                ?: directory.members[moveId]?.title
                                ?: moveId
                            val targetAgent = targetSession?.agent ?: moveId.substringBefore(':', "codex")
                            GroupMoveSheet(
                                moveSessionId = moveId,
                                sessionTitle = targetTitle,
                                sessionAgent = targetAgent,
                                directory = directory,
                                busy = busy,
                                tokens = tokens,
                                night = state.nightMode,
                                onAssign = { groupId ->
                                    perform {
                                        api.request("POST", "/batch-assign", operation(directory.revision)
                                            .put("sessionIds", JSONArray().put(moveId))
                                            .put("groupId", groupId ?: JSONObject.NULL))
                                        refresh()
                                        panel = ""
                                    }
                                },
                                onCreateAndAssign = { newGroupName ->
                                    perform {
                                        val created = api.request("POST", input = operation(directory.revision).put("name", newGroupName))
                                        val newId = created.optJSONObject("group")?.optString("groupId").orEmpty()
                                        val nextRev = created.optLong("revision", directory.revision + 1)
                                        if (newId.isNotBlank()) {
                                            api.request("POST", "/batch-assign", operation(nextRev)
                                                .put("sessionIds", JSONArray().put(moveId))
                                                .put("groupId", newId))
                                        }
                                        refresh()
                                        panel = ""
                                    }
                                }
                            )
                        }
                        "edit" -> {
                            val target = editingGroup
                            GroupEditorSheet(
                                editingGroup = target,
                                busy = busy,
                                tokens = tokens,
                                night = state.nightMode,
                                onSave = { newName, colorToken, pinned ->
                                    perform {
                                        if (target == null) {
                                            api.request("POST", input = operation(directory.revision)
                                                .put("name", newName)
                                                .put("colorToken", colorToken)
                                                .put("pinned", pinned))
                                        } else {
                                            api.request("PATCH", input = operation(directory.revision)
                                                .put("groupId", target.id)
                                                .put("name", newName)
                                                .put("colorToken", colorToken)
                                                .put("pinned", pinned))
                                        }
                                        refresh()
                                        panel = ""
                                    }
                                },
                                onDelete = target?.let { g ->
                                    {
                                        perform {
                                            api.request("DELETE", input = operation(directory.revision).put("groupId", g.id))
                                            refresh()
                                            panel = ""
                                        }
                                    }
                                },
                                onArchive = target?.let { g ->
                                    {
                                        archiveGroup = g
                                        archivePreview = null
                                        panel = "archive"
                                        error = ""
                                        perform { archivePreview = api.request("POST", "/${g.id}/archive-completed", operation()) }
                                    }
                                }
                            )
                        }
                        "archive" -> GroupArchiveSheet(
                            group = archiveGroup,
                            preview = archivePreview,
                            busy = busy,
                            tokens = tokens,
                            night = state.nightMode,
                            onConfirm = { token ->
                                perform {
                                    val result = api.request("POST", "/${archiveGroup!!.id}/archive-completed", JSONObject()
                                        .put("confirm", true).put("confirmationId", token).put("operationId", "archive-$token"))
                                    vm.showToast(strings.getString(R.string.deck_archived,
                                        result.getJSONArray("archived").length(), result.getJSONArray("skipped").length()))
                                    archivePreview = null
                                    panel = ""
                                    vm.refreshSessionsAndTimeline()
                                    refresh()
                                }
                            },
                            onDismiss = { panel = "" }
                        )
                    }
                    if (error.isNotBlank()) {
                        Text(
                            text = error,
                            fontSize = 12.sp,
                            color = tokens.colors.danger
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                ScrollStateFastScroller(
                    scrollState = sheetScrollState,
                    description = fastScrollDesc,
                    paper = !tokens.capabilities.floatingChrome,
                    night = state.nightMode,
                    secondary = tokens.colors.inkSecondary,
                    accent = tokens.colors.accent,
                    modifier = Modifier.matchParentSize()
                )
            }
        }
    }
}

private fun operation(revision: Long? = null) = JSONObject().put("operationId", UUID.randomUUID().toString()).apply {
    if (revision != null) put("expectedRevision", revision)
}
