package com.lumi.agentpocket

internal fun AgentPocketUiState.chatProjection() = ChatProjection(
    sendingOperationId = sendingOperations[activeSession?.id],
    activeDraft = activeDraft,
    activeSession = activeSession?.let { item ->
        val row = item.forTheme()
        val pending = pendingPins[item.id]
        val pin = (pending ?: pinRow(item.id) ?: item).forTheme()
        row.copy(pinPending = pending != null, pinned = pin.pinned, pinnedAt = pin.pinnedAt, pinSource = pin.pinSource,
            capabilities = if (pending == null && "pin" in pin.capabilities) row.capabilities + "pin" else row.capabilities - "pin")
    },
    appUpdate = appUpdate,
    chatLoadedNonce = chatLoadedNonce,
    scheduledTasks = scheduledTasks?.takeIf { it.sessionId == activeSession?.id }?.let {
        if (connMeta.online && !connMeta.stale && !streamCursorNotice.requiresAttention) it else it.asStale()
    },
    browserViewport = browserViewport?.takeIf { it.sessionId == activeSession?.id && connMeta.online },
    chatOpenNonce = chatOpenNonce,
    turnWriteRevision = turnWriteRevision,
    nativeTurnWrites = nativeTurnWrites,
    chatStatus = chatStatus,
    chatStatusExtra = chatStatusExtra,
    connMeta = connMeta.forTheme(),
    currentTurnId = currentTurnId,
    demoTools = demoTools,
    fixtureScenario = fixtureScenario,
    hasOlderMessages = hasOlderMessages,
    justSentNonce = justSentNonce,
    landscapeMap = landscapeMap,
    recentCompaction = recentCompaction,
    lastCompletedRunProgress = lastCompletedRunProgress,
    liveTools = liveTools,
    loadingHistory = loadingHistory,
    loadingHistoryHint = loadingHistoryHint,
    mapData = mapData,
    modelSettings = modelSettings,
    modelSettingsConflict = modelSettingsConflict,
    modelSettingsError = modelSettingsError,
    modelSettingsLoading = modelSettingsLoading,
    modelSettingsSaving = modelSettingsSaving,
    nightMode = nightMode,
    outlineLoading = outlineLoading,
    pendingAttachments = pendingAttachments.map { it.toComposerAttachment() },
    planSteps = planSteps,
    remoteOutline = remoteOutline,
    runProgress = runProgress,
    sendControls = currentSendControls(),
    sending = sending,
    sessionContext = sessionContext,
    sessionTelemetry = sessionTelemetry,
    sessionTelemetryAgentScope = sessionTelemetryAgentScope,
    sessionTelemetryError = sessionTelemetryError,
    sessionTelemetryLoading = sessionTelemetryLoading,
    sessionTelemetryLoadingMore = sessionTelemetryLoadingMore,
    steerConflict = steerConflict,
    streamCursorStatus = streamCursorStatus,
    streamCursorNotice = streamCursorNotice,
    streamPacePreset = streamPacePreset,
    themePalette = themePalette,
    useMapMode = useMapMode,
    xmlTagRules = xmlTagRules,
    queuedOperations = queuedOperations,
    busyQueuedOperations = busyQueuedOperations,
    edgeHandleLeft = edgeHandleLeft,
    offlineDemoMode = offlineDemoMode,
    sessionGoal = sessionGoal,
    sessionCanClearGoal = sessionCanClearGoal,
    clearingSessionGoal = clearingSessionGoal,
    sessionPastGoals = sessionPastGoals,
    chatMessageSearch = chatMessageSearch,
)

internal fun PendingAttachmentItem.toComposerAttachment(
    sourceUriOverride: String? = null
): ComposerAttachment = ComposerAttachment(
    localId = localId,
    name = name,
    previewThumb = previewThumb,
    state = state,
    uploadProgress = uploadProgress,
    error = error,
    isImage = isImage,
    mimeType = mimeType,
    sourceUri = sourceUriOverride ?: sourceUri?.toString().orEmpty(),
    serverId = serverId,
)

internal fun AgentPocketUiState.directoryProjection() = DirectoryProjection(
    appUpdate = appUpdate,
    archivingSessionIds = archivingSessionIds,
    connMeta = connMeta.forTheme(),
    developerArchitecture = architecture.developerEnabled,
    directoryAccounts = directoryAccounts,
    platformDescriptors = platformDescriptors,
    platformCounts = platformCounts,
    platformSessionsByAgent = platformSessionsByAgent.mapValues { (_, items) ->
        items.map { item ->
            val row = item.forTheme()
            if (item.id in pendingPins) row.copy(pinPending = true, capabilities = row.capabilities - "pin") else row
        }
    },
    loadingPlatformAgents = loadingPlatformAgents,
    launchingBridgePlatforms = launchingBridgePlatforms,
    fixtureScenario = fixtureScenario,
    nightMode = nightMode,
    projectHub = projectHub.summary(),
    globalChanges = sharedChanges.filter { it.projectId.isBlank() },
    projectNames = projects.associate { it.id to it.name },
    rttMs = rttMs,
    sessions = (pendingPins.values + sessions).distinctBy { it.id }.map { item ->
        val row = item.forTheme()
        if (item.id in pendingPins) row.copy(pinPending = true, capabilities = row.capabilities - "pin") else row
    },
    statusLine = statusLine,
    themePalette = themePalette,
    offlineDemoMode = offlineDemoMode,
    hasMoreSessions = hasMoreSessions,
    loadingMoreSessions = loadingMoreSessions,
    totalSessionCount = maxOf(totalSessionCount, sessions.size),
    sessionSearchQuery = sessionSearchQuery,
    sessionSearchRemoteResults = sessionSearchRemoteResults.map { it.forTheme() },
    sessionSearchLoading = sessionSearchLoading,
    hasPairedHost = hasPairedHost,
)

internal fun AgentPocketUiState.settingsProjection(
    availableSkins: List<NativeSkinMeta> = builtInSkinMetas,
    displayedSkin: NativeSkin? = null
) = SettingsProjection(
    appUpdate = appUpdate,
    connMeta = connMeta.forTheme(),
    demoTools = demoTools,
    developerArchitecture = architecture.developerEnabled,
    fixtureScenario = fixtureScenario,
    nightMode = nightMode,
    paperJournal = displayedSkin?.paper ?: paperJournal,
    activeSkinId = displayedSkin?.id ?: activeSkinId,
    availableSkins = availableSkins,
    rttMs = rttMs,
    streamPacePreset = streamPacePreset,
    themePalette = themePalette,
    richMediaCacheQuotaMb = richMediaCacheQuotaMb,
    richMediaCacheUsedBytes = richMediaCacheUsedBytes,
    richMediaVideoCacheQuotaMb = richMediaVideoCacheQuotaMb,
    richMediaImageCacheUsedBytes = richMediaImageCacheUsedBytes,
    richMediaVideoCacheUsedBytes = richMediaVideoCacheUsedBytes,
    sessionCacheRetentionDays = sessionCacheRetentionDays,
    edgeHandleLeft = edgeHandleLeft,
    offlineDemoMode = offlineDemoMode,
)

internal fun AgentPocketUiState.currentSendControls(): WorkbenchModels.SendControlMatrix {
    val session = activeSession
    val isSecondary = session?.isSecondarySession() == true
    val lastTurn = mapData.turns.lastOrNull()
    val lastIsSilentControl = lastTurn?.role == "user" && WorkbenchModels.isSilentControlSlashCommand(lastTurn.fullText)
    return WorkbenchModels.resolveSendControls(
        capabilities = session?.capabilities,
        writable = session?.writable == true,
        online = connMeta.online,
        chatStatus = chatStatus,
        currentTurnId = currentTurnId,
        liveSteerAvailable = liveSteerAvailable,
        sendModes = liveSendModes ?: WorkbenchModels.parseSendModes(session?.raw?.optJSONObject("sendModes")),
        isSecondarySession = isSecondary,
        hasLiveRunProgress = hasActiveLiveRunProgress(runProgress, liveTools, planSteps) ||
            (isSecondary && isChatSessionRunning(chatStatus, session?.status, runProgress)),
        lastMessageIsSilentControl = lastIsSilentControl,
    )
}

internal fun ChatContinuity.handoff(state: AgentPocketUiState, settingsOpen: Boolean): ThemeHandoff {
    capture()
    val draft = state.activeDraft
    val operations = buildMap {
        state.sendingOperations[state.activeSession?.id]?.let { put(it, "sending") }
        state.mapData.turns.forEach { turn ->
            if (!turn.operationId.isNullOrBlank() && WorkbenchModels.isPendingSend(turn.status)) {
                put(turn.operationId, turn.status)
            }
        }
        draft.pendingOperationId?.let { if (!containsKey(it)) put(it, "pending") }
    }
    return ThemeHandoff(ThemeRoute(state.activeSession?.id, processTurn.value, settingsOpen),
        reading, draft, editorValue(draft).selection, operations)
}
