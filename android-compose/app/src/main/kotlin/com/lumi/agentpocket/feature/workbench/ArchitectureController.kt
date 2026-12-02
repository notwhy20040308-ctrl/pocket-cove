package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Domain controller for Developer Architecture View (ISS-029 Phase 2).
 * Fetches manifest & on-demand slices from GET /api/workbench/architecture with
 * PocketStore caching keyed by section sha256 (zero re-download for unchanged slices).
 */
internal class ArchitectureController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    fun loadInitialState(): ArchitectureModels.UiState {
        val rawToggle = store.get(KEY_DEV_ARCH_ENABLED, "")
        val enabled = when (rawToggle) {
            "1" -> true
            "0" -> false
            else -> ArchitectureModels.ENABLE_DEV_ARCHITECTURE_VIEW_DEFAULT
        }
        val audience = ArchitectureModels.Audience.parse(store.get(KEY_DEV_ARCH_AUDIENCE, "human"))
        val cachedManifest = loadCachedManifest(ArchitectureModels.DEFAULT_PROJECT_ID, audience)
        val firstId = cachedManifest?.sections?.firstOrNull { audience.includes(it.audience) }?.id
        return ArchitectureModels.UiState(
            developerEnabled = enabled,
            project = ArchitectureModels.DEFAULT_PROJECT_ID,
            audience = audience,
            manifest = cachedManifest,
            selectedSectionId = firstId
        )
    }

    fun setDeveloperEnabled(enabled: Boolean) {
        store.put(KEY_DEV_ARCH_ENABLED, if (enabled) "1" else "0")
        state.update { it.copy(architecture = it.architecture.copy(developerEnabled = enabled)) }
        showToast(appContext.localizedString(if (enabled) R.string.arch_toast_enabled else R.string.arch_toast_hidden))
    }

    fun setAudience(audience: ArchitectureModels.Audience) {
        store.put(KEY_DEV_ARCH_AUDIENCE, audience.wire)
        val current = state.value.architecture
        val cached = loadCachedManifest(current.project, audience)
        val nextManifest = cached ?: current.manifest
        val nextSelected = nextManifest?.sections
            ?.firstOrNull { it.id == current.selectedSectionId && audience.includes(it.audience) }?.id
            ?: nextManifest?.sections?.firstOrNull { audience.includes(it.audience) }?.id
        state.update {
            it.copy(
                architecture = it.architecture.copy(
                    audience = audience,
                    manifest = nextManifest,
                    selectedSectionId = nextSelected,
                    error = null
                )
            )
        }
        fetchManifest(project = current.project, audience = audience, forceRefresh = false)
    }

    fun selectSection(sectionId: String) {
        state.update {
            it.copy(architecture = it.architecture.copy(selectedSectionId = sectionId, error = null))
        }
        fetchSection(sectionId, forceRefresh = false)
    }

    fun fetchManifest(
        project: String = state.value.architecture.project,
        audience: ArchitectureModels.Audience = state.value.architecture.audience,
        forceRefresh: Boolean = false
    ) {
        if (!state.value.architecture.developerEnabled) return
        state.update {
            it.copy(
                architecture = it.architecture.copy(
                    project = project,
                    audience = audience,
                    loadingManifest = true,
                    error = null,
                    endpointUnavailable = false
                )
            )
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encProject = URLEncoder.encode(project, "UTF-8")
                val encAudience = URLEncoder.encode(audience.wire, "UTF-8")
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/workbench/architecture?project=$encProject&audience=$encAudience",
                    null
                )
                val parsed = ArchitectureModels.parseManifest(res)
                    ?: throw IllegalStateException(appContext.localizedString(R.string.arch_err_invalid_manifest))
                saveCachedManifest(project, audience, res)

                val preloadedSections = LinkedHashMap(state.value.architecture.sectionsById)
                for (sec in parsed.sections) {
                    val existing = preloadedSections[sec.id]
                    if (existing != null && sec.sha256.isNotEmpty() && !existing.section.sha256.equals(sec.sha256, ignoreCase = true)) {
                        preloadedSections.remove(sec.id)
                    }
                    if (!preloadedSections.containsKey(sec.id)) {
                        loadCachedSection(project, sec)?.let { preloadedSections[sec.id] = it }
                    }
                }
                val currentSel = state.value.architecture.selectedSectionId
                val nextSel = parsed.sections.firstOrNull { it.id == currentSel && audience.includes(it.audience) }?.id
                    ?: parsed.sections.firstOrNull { audience.includes(it.audience) }?.id

                state.update {
                    if (it.architecture.audience != audience || it.architecture.project != project) return@update it
                    it.copy(
                        architecture = it.architecture.copy(
                            manifest = parsed,
                            selectedSectionId = nextSel,
                            sectionsById = preloadedSections,
                            loadingManifest = false,
                            error = null,
                            endpointUnavailable = false
                        )
                    )
                }
                if (state.value.architecture.audience == audience && nextSel != null && (forceRefresh || !preloadedSections.containsKey(nextSel))) {
                    fetchSection(nextSel, forceRefresh = forceRefresh)
                }
            } catch (ae: PocketHttp.ApiError) {
                val missingRoute = ae.status == 404 && ae.code in setOf("NOT_FOUND", "RELAY_ROUTE", "PRIVATE_ROUTE", "")
                val msg = if (missingRoute) {
                    appContext.localizedString(R.string.arch_err_endpoint_unavailable)
                } else {
                    ae.message ?: appContext.localizedString(R.string.arch_err_manifest_http, ae.status)
                }
                state.update {
                    if (it.architecture.audience != audience || it.architecture.project != project) return@update it
                    it.copy(
                        architecture = it.architecture.copy(
                            loadingManifest = false,
                            error = msg,
                            endpointUnavailable = missingRoute
                        )
                    )
                }
            } catch (e: Exception) {
                state.update {
                    if (it.architecture.audience != audience || it.architecture.project != project) return@update it
                    it.copy(
                        architecture = it.architecture.copy(
                            loadingManifest = false,
                            error = e.message ?: appContext.localizedString(R.string.arch_err_manifest_failed)
                        )
                    )
                }
            }
        }
    }

    fun fetchSection(sectionId: String, forceRefresh: Boolean = false) {
        val arch = state.value.architecture
        if (!arch.developerEnabled || sectionId.isBlank()) return
        val expectedMeta = arch.manifest?.sections?.firstOrNull { it.id == sectionId }
        if (!forceRefresh) {
            val inMem = arch.sectionsById[sectionId]
            if (inMem != null && (expectedMeta == null || expectedMeta.sha256.isEmpty() ||
                    inMem.section.sha256.equals(expectedMeta.sha256, ignoreCase = true))
            ) {
                return
            }
            if (expectedMeta != null) {
                val diskHit = loadCachedSection(arch.project, expectedMeta)
                if (diskHit != null) {
                    state.update {
                        it.copy(
                            architecture = it.architecture.copy(
                                sectionsById = it.architecture.sectionsById + (sectionId to diskHit),
                                loadingSectionId = null,
                                error = null
                            )
                        )
                    }
                    return
                }
            }
        }
        state.update {
            it.copy(architecture = it.architecture.copy(loadingSectionId = sectionId, error = null))
        }
        scope.launch(Dispatchers.IO) {
            try {
                val encProject = URLEncoder.encode(arch.project, "UTF-8")
                val encSection = URLEncoder.encode(sectionId, "UTF-8")
                val encAudience = URLEncoder.encode(arch.audience.wire, "UTF-8")
                val res = PocketHttp.request(
                    appContext,
                    store,
                    "GET",
                    "/api/workbench/architecture?project=$encProject&section=$encSection&audience=$encAudience",
                    null
                )
                val parsed = ArchitectureModels.parseSectionResponse(res, fromCache = false)
                    ?: throw IllegalStateException(appContext.localizedString(R.string.arch_err_invalid_section))
                require(parsed.section.id == sectionId && parsed.integrityVerified &&
                    parsed.computedSha256 == expectedMeta?.sha256
                ) { appContext.localizedString(R.string.arch_err_digest_mismatch) }
                saveCachedSection(arch.project, parsed)
                state.update {
                    it.copy(
                        architecture = it.architecture.copy(
                            sectionsById = it.architecture.sectionsById + (sectionId to parsed),
                            loadingSectionId = if (it.architecture.loadingSectionId == sectionId) null else it.architecture.loadingSectionId,
                            error = null
                        )
                    )
                }
            } catch (ae: PocketHttp.ApiError) {
                state.update {
                    it.copy(
                        architecture = it.architecture.copy(
                            loadingSectionId = if (it.architecture.loadingSectionId == sectionId) null else it.architecture.loadingSectionId,
                            error = ae.message ?: appContext.localizedString(R.string.arch_err_section_http, ae.status)
                        )
                    )
                }
            } catch (e: Exception) {
                state.update {
                    it.copy(
                        architecture = it.architecture.copy(
                            loadingSectionId = if (it.architecture.loadingSectionId == sectionId) null else it.architecture.loadingSectionId,
                            error = e.message ?: appContext.localizedString(R.string.arch_err_section_failed)
                        )
                    )
                }
            }
        }
    }

    private fun manifestCacheKey(project: String, audience: ArchitectureModels.Audience): String =
        "arch_manifest_v1:$project:${audience.wire}"

    private fun sectionCacheKey(project: String, sectionId: String): String =
        "arch_section_v1:$project:$sectionId"

    private fun loadCachedManifest(project: String, audience: ArchitectureModels.Audience): ArchitectureModels.Manifest? {
        val raw = store.get(manifestCacheKey(project, audience), "").trim()
        if (raw.isEmpty()) return null
        return runCatching { ArchitectureModels.parseManifest(JSONObject(raw)) }.getOrNull()
    }

    private fun saveCachedManifest(project: String, audience: ArchitectureModels.Audience, payload: JSONObject) {
        runCatching { store.put(manifestCacheKey(project, audience), payload.toString()) }
    }

    private fun loadCachedSection(project: String, meta: ArchitectureModels.SectionMeta): ArchitectureModels.SectionContent? {
        val raw = store.get(sectionCacheKey(project, meta.id), "").trim()
        if (raw.isEmpty()) return null
        return runCatching {
            val obj = JSONObject(raw)
            val cached = ArchitectureModels.parseSectionResponse(obj, fromCache = true) ?: return null
            if (meta.sha256.isNotEmpty() && !cached.computedSha256.equals(meta.sha256, ignoreCase = true)) {
                return null
            }
            cached.copy(section = meta)
        }.getOrNull()
    }

    private fun saveCachedSection(project: String, content: ArchitectureModels.SectionContent) {
        runCatching {
            val sectionObj = JSONObject()
                .put("id", content.section.id)
                .put("order", content.section.order)
                .put("title", content.section.title)
                .put("shortTitle", content.section.shortTitle)
                .put("file", content.section.file)
                .put("audience", content.section.audience)
                .put("renderKind", content.section.renderKind.wire)
                .put("summary", content.section.summary)
                .put("hasDiagrams", content.section.hasDiagrams)
                .put("sha256", content.section.sha256)
                .put("bytes", content.section.bytes)
                .put("lineCount", content.section.lineCount)
            val wrapper = JSONObject()
                .put("section", sectionObj)
                .put("markdown", content.markdown)
            store.put(sectionCacheKey(project, content.section.id), wrapper.toString())
        }
    }

    companion object {
        private const val KEY_DEV_ARCH_ENABLED = "dev_architecture_view_enabled"
        private const val KEY_DEV_ARCH_AUDIENCE = "dev_architecture_view_audience"
    }
}
