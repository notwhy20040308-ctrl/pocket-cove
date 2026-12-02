package com.lumi.agentpocket

import android.content.Context
import com.lumi.agentpocket.core.theme.AppLanguageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

internal class SessionModelSettingsQueries(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit,
    private val connectionGenerationProvider: () -> Long,
    private val refreshTelemetry: () -> Unit
) {
    private val modelSettingsMachine = ModelSettingsStateMachine()

    fun clear() {
        modelSettingsMachine.clearAll()
    }

    fun fetchModelSettings(targetSid: String?) {
        val session = state.value.activeSession ?: return
        val sid = targetSid ?: session.id
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            val current = state.value.modelSettings?.takeIf { it.sessionId == sid }
                ?: WorkbenchFixtures.offlineDemoModelSettings(sid, session.agent, appContext)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        modelSettings = current,
                        modelSettingsLoading = false,
                        modelSettingsConflict = null,
                        modelSettingsError = null
                    )
                } else it
            }
            return
        }
        val preserveConflict = state.value.activeSession?.id == sid && !state.value.modelSettingsConflict.isNullOrBlank()
        fetchModelSettingsInternal(sid, preserveConflict = preserveConflict)
    }

    private fun fetchModelSettingsInternal(sid: String, preserveConflict: Boolean) {
        val reqConnGen = connectionGenerationProvider()
        val reqSeq = modelSettingsMachine.beginFetch(sid)
        state.update {
            if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                it.copy(modelSettingsLoading = true, modelSettingsError = null)
            } else it
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/agents/sessions/$encoded/model-settings?observed=1",
                    null
                )
                val curConnGen = connectionGenerationProvider()
                if (reqConnGen != curConnGen) return@launch
                val parsed = SessionCapabilities.parseModelSettings(res, sid)
                if (parsed == null) {
                    if (!modelSettingsMachine.isSequenceCurrent(sid, reqSeq, reqConnGen, curConnGen)) return@launch
                    state.update {
                        if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                            it.copy(
                                modelSettingsLoading = false,
                                modelSettingsError = appContext.localizedString(R.string.model_settings_missing_current)
                            )
                        } else it
                    }
                    return@launch
                }
                val projected = modelSettingsMachine.commitFetch(
                    sid = sid,
                    seq = reqSeq,
                    snapshot = ModelSettingsStateMachine.Snapshot(
                        modelId = parsed.currentModelId,
                        thinking = parsed.currentThinking,
                        revision = parsed.revision
                    ),
                    preserveConflict = preserveConflict,
                    requestConnectionGeneration = reqConnGen,
                    currentConnectionGeneration = curConnGen
                )
                if (!projected.applied) return@launch
                val mergedSettings = parsed.copy(
                    currentModelId = projected.serverModelId.ifBlank { parsed.currentModelId },
                    currentThinking = if (projected.serverModelId.isNotBlank()) projected.serverThinking else parsed.currentThinking,
                    revision = projected.serverRevision
                )
                state.update {
                    if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                        it.copy(
                            modelSettings = mergedSettings,
                            modelSettingsLoading = false,
                            modelSettingsConflict = projected.conflictMessage,
                            modelSettingsError = null
                        )
                    } else it
                }
            } catch (e: Exception) {
                val curConnGen = connectionGenerationProvider()
                if (!modelSettingsMachine.isSequenceCurrent(sid, reqSeq, reqConnGen, curConnGen)) return@launch
                state.update {
                    if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                        it.copy(
                            modelSettingsLoading = false,
                            modelSettingsError = e.message ?: e.javaClass.simpleName
                        )
                    } else it
                }
            }
        }
    }

    fun saveModelSettings(modelId: String, thinking: String, onDone: (Boolean) -> Unit) {
        val session = state.value.activeSession ?: return
        val cur = state.value.modelSettings ?: return
        if (!cur.writable) {
            scope.launch(Dispatchers.Main) { onDone(false) }
            return
        }
        val sid = session.id
        if (WorkbenchFixtures.isOfflineDemoSessionId(sid)) {
            val nextRevNum = cur.revision.substringAfterLast("r").toIntOrNull()?.plus(1) ?: 2
            val updated = cur.copy(
                currentModelId = modelId.ifBlank { cur.currentModelId },
                currentThinking = thinking.ifBlank { cur.currentThinking },
                revision = "demo-r$nextRevNum"
            )
            val localized = runCatching { AppLanguageStore.wrapContext(appContext) }.getOrDefault(appContext)
            state.update {
                if (it.activeSession?.id == sid) {
                    it.copy(
                        modelSettings = updated,
                        modelSettingsSaving = false,
                        modelSettingsConflict = null,
                        modelSettingsError = null
                    )
                } else it
            }
            refreshTelemetry()
            showToast(localized.getString(R.string.demo_toast_model_updated))
            scope.launch(Dispatchers.Main) { onDone(true) }
            return
        }
        val selectedOpt = cur.options.firstOrNull { it.id == modelId }
        val isProfileThinking = cur.controls.thinking == "profile" || (selectedOpt != null && selectedOpt.thinking.isEmpty())
        val serverSnap = modelSettingsMachine.currentServerSnapshot(sid)
        val baseRevision = serverSnap?.revision?.ifBlank { cur.revision } ?: cur.revision
        val baseModelId = serverSnap?.modelId ?: cur.currentModelId
        val baseThinking = serverSnap?.thinking ?: cur.currentThinking
        val reqConnGen = connectionGenerationProvider()
        val reqSeq = modelSettingsMachine.beginSave(sid, modelId, thinking)
        // Never overwrite confirmed modelSettings.current* optimistically before PATCH succeeds.
        state.update {
            if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                it.copy(
                    modelSettingsSaving = true,
                    modelSettingsConflict = null,
                    modelSettingsError = null
                )
            } else it
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encoded = URLEncoder.encode(sid, "UTF-8")
                val body = JSONObject().put("revision", baseRevision)
                if (modelId.isNotBlank() && (modelId != baseModelId || thinking == baseThinking)) {
                    body.put("modelId", modelId)
                }
                if (!isProfileThinking && thinking.isNotBlank()) {
                    body.put("thinking", thinking)
                }
                val res = PocketHttp.request(appContext, store, "PATCH", "/api/agents/sessions/$encoded/model-settings", body)
                val curConnGen = connectionGenerationProvider()
                if (reqConnGen != curConnGen) {
                    scope.launch(Dispatchers.Main) { onDone(false) }
                    return@launch
                }
                val updated = SessionCapabilities.parseModelSettings(res, sid)
                val committedSnap = ModelSettingsStateMachine.Snapshot(
                    modelId = updated?.currentModelId ?: modelId,
                    thinking = updated?.currentThinking ?: thinking,
                    revision = updated?.revision?.ifBlank { baseRevision } ?: baseRevision
                )
                val projected = modelSettingsMachine.commitSaveSuccess(
                    sid = sid,
                    seq = reqSeq,
                    snapshot = committedSnap,
                    requestConnectionGeneration = reqConnGen,
                    currentConnectionGeneration = curConnGen
                )
                if (!projected.applied) {
                    scope.launch(Dispatchers.Main) { onDone(false) }
                    return@launch
                }
                state.update {
                    if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                        val baseModel = updated ?: it.modelSettings ?: cur
                        it.copy(
                            modelSettings = baseModel.copy(
                                currentModelId = projected.serverModelId,
                                currentThinking = projected.serverThinking,
                                revision = projected.serverRevision
                            ),
                            modelSettingsSaving = false,
                            modelSettingsConflict = null,
                            modelSettingsError = null
                        )
                    } else it
                }
                showToast(appContext.localizedString(R.string.model_settings_saved))
                refreshTelemetry()
                scope.launch(Dispatchers.Main) { onDone(true) }
            } catch (ae: PocketHttp.ApiError) {
                val curConnGen = connectionGenerationProvider()
                if (reqConnGen != curConnGen) {
                    scope.launch(Dispatchers.Main) { onDone(false) }
                    return@launch
                }
                if (ae.status == 409) {
                    val (conflictParsed, conflictRev) = extractConflictServerSnapshot(ae.detail, sid)
                    val msg = appContext.localizedString(R.string.model_settings_conflict_409)
                    val serverSnapshotFrom409 = conflictParsed?.let {
                        ModelSettingsStateMachine.Snapshot(
                            modelId = it.currentModelId,
                            thinking = it.currentThinking,
                            revision = it.revision
                        )
                    }
                    val projected = modelSettingsMachine.commitSaveConflict(
                        sid = sid,
                        seq = reqSeq,
                        selectedModelId = modelId,
                        selectedThinking = thinking,
                        conflictMessage = msg,
                        serverSnapshot = serverSnapshotFrom409,
                        serverRevision = conflictRev,
                        requestConnectionGeneration = reqConnGen,
                        currentConnectionGeneration = curConnGen
                    )
                    if (projected.applied) {
                        state.update {
                            if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                                val baseSettings = conflictParsed ?: it.modelSettings ?: cur
                                it.copy(
                                    modelSettings = baseSettings.copy(
                                        currentModelId = projected.serverModelId.ifBlank { baseSettings.currentModelId },
                                        currentThinking = if (projected.serverModelId.isNotBlank()) projected.serverThinking else baseSettings.currentThinking,
                                        revision = projected.serverRevision.ifBlank { baseSettings.revision }
                                    ),
                                    modelSettingsSaving = false,
                                    modelSettingsConflict = projected.conflictMessage
                                )
                            } else it
                        }
                    }
                    showToast(msg)
                    if (projected.needsRevisionRefresh) {
                        fetchModelSettingsInternal(sid, preserveConflict = true)
                    }
                } else {
                    modelSettingsMachine.commitSaveFailure(sid, reqSeq, reqConnGen, curConnGen)
                    state.update {
                        if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                            it.copy(modelSettingsSaving = false)
                        } else it
                    }
                    showToast(
                        appContext.localizedString(
                            R.string.model_settings_save_failed,
                            ae.message ?: appContext.localizedString(R.string.model_settings_retry_later)
                        )
                    )
                }
                scope.launch(Dispatchers.Main) { onDone(false) }
            } catch (e: Exception) {
                val curConnGen = connectionGenerationProvider()
                if (reqConnGen == curConnGen) {
                    modelSettingsMachine.commitSaveFailure(sid, reqSeq, reqConnGen, curConnGen)
                    state.update {
                        if (it.activeSession?.id == sid && reqConnGen == connectionGenerationProvider()) {
                            it.copy(modelSettingsSaving = false)
                        } else it
                    }
                    showToast(
                        appContext.localizedString(
                            R.string.model_settings_save_failed,
                            e.message ?: appContext.localizedString(R.string.model_settings_network_error)
                        )
                    )
                }
                scope.launch(Dispatchers.Main) { onDone(false) }
            }
        }
    }

    private fun extractConflictServerSnapshot(
        detail: JSONObject?,
        sid: String
    ): Pair<SessionCapabilities.ModelSettingsState?, String> {
        if (detail == null) return null to ""
        val candidates = listOfNotNull(
            detail,
            detail.optJSONObject("modelSettings"),
            detail.optJSONObject("snapshot"),
            detail.optJSONObject("latest")
        )
        var parsed: SessionCapabilities.ModelSettingsState? = null
        for (obj in candidates) {
            val attempt = SessionCapabilities.parseModelSettings(obj, sid)
            if (attempt != null) {
                parsed = attempt
                break
            }
        }
        val explicitRev = listOf(
            parsed?.revision.orEmpty(),
            detail.optString("revision", ""),
            detail.optString("currentRevision", ""),
            detail.optString("latestRevision", ""),
            detail.optString("serverRevision", ""),
            detail.optJSONObject("current")?.optString("revision", "").orEmpty(),
            detail.optJSONObject("modelSettings")?.optString("revision", "").orEmpty(),
            detail.optJSONObject("snapshot")?.optString("revision", "").orEmpty()
        ).firstOrNull { it.isNotBlank() }.orEmpty().trim()
        return parsed to explicitRev
    }
}
