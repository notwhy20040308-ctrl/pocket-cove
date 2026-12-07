package com.lumi.agentpocket

internal class ThemeControllerDispatch(private val vm: AgentPocketViewModel) {
    fun dispatch(intent: ControllerIntent): Boolean {
        when (intent) {
            PocketIntent.Back -> vm.closeChat()
            PocketIntent.ToggleNight -> vm.toggleNightMode()
            PocketIntent.CyclePalette -> vm.cycleDayPalette()
            PocketIntent.CycleStreamPace -> vm.cycleStreamPacePreset()
            PocketIntent.ToggleMapMode -> vm.toggleMapMode()
            PocketIntent.ToggleLandscape -> vm.setLandscapeMap(!vm.state.value.landscapeMap)
            PocketIntent.Stop -> {
                val state = vm.state.value
                val session = state.activeSession ?: return false
                if (!session.writable || SessionCapabilities.resolveStopAction(session.capabilities, state.chatStatus) ==
                    SessionCapabilities.StopAction.NONE) return false
                vm.stopActiveSession()
            }
            PocketIntent.ClearGoal -> {
                val state = vm.state.value
                val session = state.activeSession ?: return false
                val hasActiveGoal = state.sessionGoal != null || state.runProgress?.goal != null
                if (!hasActiveGoal && (!session.writable || !state.sessionCanClearGoal)) return false
                vm.clearActiveSessionGoal()
            }
            is PocketIntent.Rename -> vm.renameActiveSession(intent.title)
            is PocketIntent.RetryAttachment -> vm.retryAttachment(intent.id)
            is PocketIntent.RemoveAttachment -> vm.removeAttachment(intent.id)
            is PocketIntent.Send -> return vm.submitThemeMessage(intent.text, intent.mode, intent.operationId)
            is PocketIntent.UpdateDraft -> vm.updateActiveDraft(intent.text)
            PocketIntent.ClearSteerConflict -> vm.clearSteerConflict()
            PocketIntent.RefreshSession -> vm.state.value.activeSession?.id?.let { vm.refreshSessionSendState(it) }
            is PocketIntent.CancelQueuedOp -> vm.cancelQueuedOperation(intent.id)
            is PocketIntent.PromoteQueuedOp -> vm.promoteQueuedOperation(intent.item)
            is PocketIntent.CancelQueuedOnly -> vm.cancelQueuedOnly(intent.item)
            is PocketIntent.PauseAndEditLastInput -> vm.pauseAndEditLastInput(
                intent.queuedOperationId,
                intent.fallbackText,
                intent.onRestored
            )
            is PocketIntent.SkipPendingOp -> vm.skipPendingOperation(intent.id)
            is PocketIntent.EditTurnAndResend -> {
                val state = vm.state.value
                if (state.activeSession?.writable != true || !state.connMeta.online) return false
                return vm.editTurnAndResend(intent.messageId, intent.text)
            }
            PocketIntent.FetchOutline -> vm.fetchSessionOutline()
            is PocketIntent.JumpToUnloadedAnchor -> vm.loadMessagesAround(intent.id, intent.complete)
            PocketIntent.FetchModelSettings -> vm.fetchModelSettings()
            is PocketIntent.SaveModelSettings -> vm.saveModelSettings(intent.model, intent.effort, intent.complete)
            PocketIntent.FetchAiStudioConfig -> vm.fetchAiStudioConfig()
            is PocketIntent.PatchAiStudioConfig -> vm.patchAiStudioConfig(intent.before, intent.after, intent.onDone)
            is PocketIntent.PerformAiStudioTurnAction -> vm.performAiStudioTurnAction(intent.command, intent.onDone)
            is PocketIntent.ReadAiStudioTurnReceipt -> vm.readAiStudioTurnReceipt(intent.command, intent.onDone)
            is PocketIntent.SaveXmlTagRules -> vm.saveXmlTagRules(intent.rules)
            PocketIntent.ResetXmlTagRules -> vm.resetXmlTagRules()
            PocketIntent.RefreshStatus -> vm.fetchCandidateStatusIfCapable()
            is PocketIntent.FetchSessionTelemetry -> vm.fetchSessionTelemetry(intent.scope, intent.force)
            PocketIntent.LoadMoreTelemetrySteps -> vm.loadMoreTelemetrySteps()
            is PocketIntent.SelectFixtureScenario -> vm.setFixtureScenario(intent.scenario)
            PocketIntent.EnterOfflineDemo -> vm.enterOfflineDemo()
            PocketIntent.ExitOfflineDemo -> vm.exitOfflineDemo()
            PocketIntent.ResetOfflineDemo -> vm.resetOfflineDemo()
            PocketIntent.LoadOlder -> vm.loadOlderMessages()
            PocketIntent.LoadMoreSessions -> vm.loadMoreSessions()
            is PocketIntent.SearchSessions -> vm.searchSessions(intent.query)
            is PocketIntent.SearchSessionMessages -> vm.searchSessionMessages(intent.query, intent.forceImmediate)
            is PocketIntent.PollReceipt -> vm.pollOperationReceipt(intent.id)
            is PocketIntent.Toast -> vm.showToast(intent.message)
            is PocketIntent.OpenSession -> vm.findSessionItem(intent.id)?.let(vm::openChat)
            PocketIntent.Refresh -> vm.refreshSessionsAndTimeline()
            is PocketIntent.DismissUpdate -> vm.dismissUpdateBanner(intent.version)
            PocketIntent.Night -> vm.toggleNightMode()
            PocketIntent.Palette -> vm.cycleDayPalette()
            is PocketIntent.SelectTheme -> vm.setTheme(intent.night, intent.palette)
            is PocketIntent.SelectStreamPace -> vm.setStreamPacePreset(intent.pace)
            is PocketIntent.SelectEdgeHandleSide -> vm.setEdgeHandleLeft(intent.left)
            is PocketIntent.SelectRichMediaCacheQuota -> vm.setRichMediaCacheQuota(intent.quotaMb)
            is PocketIntent.SelectSessionCacheRetention -> vm.setSessionCacheRetention(intent.days)
            PocketIntent.ClearRichMediaCache -> vm.clearRichMediaCache()
            PocketIntent.RefreshRichMediaCacheUsage -> vm.refreshRichMediaCacheUsage()
            PocketIntent.RestorePreviousUiVersion -> vm.restorePreviousUiVersion()
            PocketIntent.RestoreBuiltinUiVersion -> vm.restoreBuiltinUiVersion()
            PocketIntent.FollowStableUiVersion -> vm.followStableUiVersion()
            is PocketIntent.SelectReleaseChannel -> vm.selectReleaseChannel(intent.channel)
        }
        return true
    }
}
