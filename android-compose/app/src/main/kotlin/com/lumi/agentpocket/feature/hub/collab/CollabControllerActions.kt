package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

internal class CollabControllerActions(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val cache: BacklogCacheStore,
    private val remote: CollabRemoteClient,
    private val showToast: (String) -> Unit,
    private val refresh: () -> Unit,
) {
    private val inFlightOps = ConcurrentHashMap.newKeySet<String>()

    fun loadTopicDetail(
        topicId: String,
        onResult: (CollabTopicDetail?, String?) -> Unit,
    ) {
        val cleanId = topicId.trim()
        if (cleanId.isEmpty()) {
            onResult(null, appContext.localizedString(R.string.hub_collab_err_invalid_topic))
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                val detail = remote.fetchTopicDetail(cleanId)
                cache.updateHub(persist = true) { prev ->
                    val replaced = if (prev.collabTopics.any { it.id == detail.summary.id }) {
                        prev.collabTopics.map { if (it.id == detail.summary.id) detail.summary else it }
                    } else {
                        listOf(detail.summary) + prev.collabTopics
                    }
                    prev.copy(
                        collabAvailable = true,
                        collabOffline = false,
                        collabTopics = replaced,
                        collabCounts = CollabParser.computeCounts(replaced),
                        sectionErrors = prev.sectionErrors - BacklogModels.SECTION_COLLAB,
                    )
                }
                withContext(Dispatchers.Main) { onResult(detail, null) }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                val msg = PocketErrorHumanizer.format(t, scene = "workbench", context = appContext)
                withContext(Dispatchers.Main) { onResult(null, msg) }
            }
        }
    }

    private fun runMutation(
        opKey: String,
        successRes: Int,
        onComplete: (Boolean) -> Unit,
        block: () -> Unit,
    ) {
        if (cache.currentHub.collabOffline) {
            showToast(appContext.localizedString(R.string.hub_collab_toast_offline_readonly))
            onComplete(false)
            return
        }
        if (!inFlightOps.add(opKey)) return
        scope.launch(Dispatchers.IO) {
            var ok = false
            try {
                block()
                ok = true
                showToast(appContext.localizedString(successRes))
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                showToast(PocketErrorHumanizer.format(t, scene = "workbench", context = appContext))
            } finally {
                inFlightOps.remove(opKey)
                withContext(Dispatchers.Main) { onComplete(ok) }
            }
        }
    }

    fun resolveConflict(
        topicId: String,
        scopeKey: String,
        expectedHeadEntryId: String,
        expectedCandidateIds: List<String>,
        winningEntryId: String?,
        summary: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        runMutation(
            opKey = "resolve:$topicId:$scopeKey",
            successRes = R.string.hub_collab_toast_resolved,
            onComplete = onDone,
        ) {
            remote.resolveConflict(
                topicId = topicId,
                scopeKey = scopeKey,
                expectedHeadEntryId = expectedHeadEntryId,
                expectedCandidateIds = expectedCandidateIds,
                winningEntryId = winningEntryId,
                summary = summary,
            )
        }
    }

    fun acceptHandoff(
        topicId: String,
        handoffId: String,
        handoffVersion: Int,
        summary: String = "",
        onDone: (Boolean) -> Unit = {},
    ) {
        runMutation(
            opKey = "accept:$topicId:$handoffId:$handoffVersion",
            successRes = R.string.hub_collab_toast_accepted,
            onComplete = onDone,
        ) {
            remote.acceptHandoff(topicId, handoffId, handoffVersion, summary)
        }
    }

    fun rejectHandoff(
        topicId: String,
        handoffId: String,
        handoffVersion: Int,
        reason: String,
        nextStep: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (reason.isBlank() || nextStep.isBlank()) {
            showToast(appContext.localizedString(R.string.hub_collab_err_reject_required))
            onDone(false)
            return
        }
        runMutation(
            opKey = "reject:$topicId:$handoffId:$handoffVersion",
            successRes = R.string.hub_collab_toast_rejected,
            onComplete = onDone,
        ) {
            remote.rejectHandoff(topicId, handoffId, handoffVersion, reason, nextStep)
        }
    }

    fun setDecision(
        topicId: String,
        scopeKey: String,
        summary: String,
        baseEntryId: String? = null,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (scopeKey.isBlank() || summary.isBlank()) {
            showToast(appContext.localizedString(R.string.hub_collab_err_decision_required))
            onDone(false)
            return
        }
        runMutation(
            opKey = "decision:$topicId:$scopeKey",
            successRes = R.string.hub_collab_toast_decision_saved,
            onComplete = onDone,
        ) {
            remote.setDecision(topicId, scopeKey, summary, baseEntryId)
        }
    }

    fun withdrawDecision(
        topicId: String,
        scopeKey: String,
        baseEntryId: String,
        reason: String = "",
        onDone: (Boolean) -> Unit = {},
    ) {
        runMutation(
            opKey = "withdraw:$topicId:$scopeKey:$baseEntryId",
            successRes = R.string.hub_collab_toast_withdrawn,
            onComplete = onDone,
        ) {
            remote.withdrawDecision(topicId, scopeKey, baseEntryId, reason)
        }
    }

    fun postNote(
        topicId: String,
        summary: String,
        onDone: (Boolean) -> Unit = {},
    ) {
        if (summary.isBlank()) return
        runMutation(
            opKey = "note:$topicId",
            successRes = R.string.hub_collab_toast_note_saved,
            onComplete = onDone,
        ) {
            remote.postNote(topicId, summary)
        }
    }
}
