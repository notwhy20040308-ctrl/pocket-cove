package com.lumi.agentpocket.core.port

import com.lumi.agentpocket.DirectoryProjection
import com.lumi.agentpocket.HomeLayoutSection
import com.lumi.agentpocket.PlatformDescriptor
import com.lumi.agentpocket.SessionProjection
import com.lumi.agentpocket.WorkbenchModels
import com.lumi.agentpocket.PocketExtensionRegistry
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Layer 1 Headless Home Port contract (Section 4.2 aligned).
 *
 * Pure JVM Kotlin with ZERO Compose or Android UI runtime dependencies so the same
 * derivation, sorting, filtering, grouping, and quick-jump rules stay portable across
 * Liquid Glass, Paper Journal, and future KMP / iOS targets.
 */
enum class HomeRecentGroupingKind {
    TIME,
    PLATFORM,
    PROJECT
}

internal enum class HomePresentation {
    CARDS,
    INDEX;

    companion object {
        fun fromPreset(preset: String?): HomePresentation =
            if (preset == "index") INDEX else CARDS
    }
}

internal enum class HomeEmptyStateMode {
    FreshUnpaired,
    PairedOffline,
    ConnectedEmpty,
    ActiveSessions,
}

data class HomeContinuitySnapshot(
    val perspective: String = "platform",
    val directorySubroute: String = "home",
    val sessionsTabIndex: Int = 1,
    val groupingKind: HomeRecentGroupingKind = HomeRecentGroupingKind.TIME,
    val scrollAnchorKey: String? = null,
    val scrollOffsetPx: Int = 0
)

/**
 * Pure-Kotlin action contract for Home directory shells (zero UI runtime coupling).
 */
internal interface HomePortActions {
    fun openSession(session: SessionProjection)
    fun refresh()
    fun loadMoreSessions() {}
    fun searchSessions(query: String) {}
    fun toggleNight()
    fun cyclePalette()
    fun openTelemetry()
    fun openSettings()
    fun openUpdate()
    fun dismissUpdate(versionCode: Long)
    fun openCreateSession(platform: String)
    fun requestArchiveSession(session: SessionProjection)
    fun openUsageHeatmap(agent: String?)
    fun openProjectHub(initialTab: Int)
    fun openArchitecture()
    fun toggleNotifications()
    fun enterOfflineDemo() {}
    fun exitOfflineDemo() {}
    fun resetOfflineDemo() {}
    fun openConnectionSettings() {}
}

/**
 * Immutable read-only projection of all derived headless directory state consumed by
 * both Liquid Glass (`PlatformWorkbenchScreen`) and Paper Journal (`JournalDirectoryScreen`).
 */
internal data class HomeDirectoryDerivation(
    val offline: Boolean,
    val loading: Boolean,
    val initialLoading: Boolean,
    val sortedSessions: List<SessionProjection>,
    val sessionsByPlatform: Map<String, List<SessionProjection>>,
    val visiblePlatforms: List<String>,
    val runningSessions: List<SessionProjection>,
    val accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>>,
    val unassignedSessions: List<SessionProjection>,
    val effectiveSectionOrder: List<HomeLayoutSection>,
    val quickJumpSession: SessionProjection?,
    val emptyStateMode: HomeEmptyStateMode = HomeEmptyStateMode.ActiveSessions,
    val platformCounts: Map<String, Int> = emptyMap(),
) {
    fun sessionsForPlatform(platform: String): List<SessionProjection> =
        sessionsByPlatform[platform].orEmpty()

    fun sessionCountForPlatform(platform: String): Int =
        maxOf(sessionsForPlatform(platform).size, platformCounts[platform] ?: 0)

    fun accountsForPlatform(platform: String): List<WorkbenchModels.AccountQuotaOverview> =
        accountsByPlatform[platform].orEmpty()

    fun quickJumpSessionsForPlatform(
        platform: String,
        limit: Int = DEFAULT_QUICK_JUMP_LIMIT
    ): List<SessionProjection> = sessionsForPlatform(platform).take(limit.coerceAtLeast(0))

    companion object {
        const val DEFAULT_QUICK_JUMP_LIMIT: Int = 4
    }
}

/**
 * Single source of truth for Home directory state derivation shared across all skins.
 */
internal object HomeHeadlessPresenter {

    val ACTIVE_SESSION_STATES: Set<String> = setOf("running", "streaming")

    val PLATFORM_DISPLAY_NAMES: Map<String, String> = linkedMapOf(
        "codex" to "Codex",
        "antigravity" to "Antigravity",
    )

    private const val STATUS_PREFIX_SYNCING: String = "正在"
    private const val STATUS_PREFIX_LOCAL_CACHE: String = "本地缓存"

    val DIRECTORY_SESSION_ORDER: Comparator<SessionProjection> =
        compareByDescending<SessionProjection> { it.pinned }
            .thenByDescending { it.pinnedAt }
            .thenByDescending { it.timestampMs }
            .thenBy { it.id }

    fun derive(
        state: DirectoryProjection,
        configuredSectionOrder: List<HomeLayoutSection> = HomeLayoutSection.DEFAULT_ORDER,
        engineeringHubEnabled: Boolean = true,
        hasPairedHost: Boolean = state.hasPairedHost
    ): HomeDirectoryDerivation {
        val sortedSessions = sortSessions(state.sessions)
        val sessionsByPlatform = mergePlatformSessions(
            base = groupSessionsByPlatform(sortedSessions),
            perPlatform = state.platformSessionsByAgent,
        )
        val visiblePlatforms = resolveVisiblePlatforms(
            sessionsByPlatform = sessionsByPlatform,
            descriptors = state.platformDescriptors,
            accountPlatforms = state.directoryAccounts.values.map { it.platform },
            platformCounts = state.platformCounts,
            offlineDemoMode = state.offlineDemoMode
        )
        val offline = if (state.offlineDemoMode) false else isOffline(stale = state.connMeta.stale, online = state.connMeta.online)
        val loading = if (state.offlineDemoMode) false else isDirectorySyncing(statusLine = state.statusLine, offline = offline)
        val initialLoading = if (state.offlineDemoMode) false else isDirectoryLoading(
            statusLine = state.statusLine,
            sessionsEmpty = sortedSessions.isEmpty(),
            offline = offline
        )
        val runningSessions = filterRunningSessions(
            sortedSessions = sortedSessions,
            offline = offline,
            loading = loading
        )
        val accountsByPlatform = resolveAccountsByPlatform(
            visiblePlatforms = visiblePlatforms,
            directoryAccounts = state.directoryAccounts,
            fixtureScenario = state.fixtureScenario,
            sessionsByPlatform = sessionsByPlatform
        )
        val unassignedSessions = filterUnassignedSessions(sortedSessions)
        val emptyStateMode = resolveEmptyStateMode(
            sessionsEmpty = sortedSessions.isEmpty(),
            offline = offline,
            offlineDemoMode = state.offlineDemoMode,
            hasPairedHost = hasPairedHost
        )
        val effectiveSectionOrder = effectiveHomeSectionOrder(
            configuredOrder = configuredSectionOrder,
            engineeringHubEnabled = engineeringHubEnabled,
            suppressSecondarySections = emptyStateMode == HomeEmptyStateMode.FreshUnpaired
        )
        val quickJumpSession = resolveQuickJumpSession(sortedSessions)

        return HomeDirectoryDerivation(
            offline = offline,
            loading = loading,
            initialLoading = initialLoading,
            sortedSessions = sortedSessions,
            sessionsByPlatform = sessionsByPlatform,
            visiblePlatforms = visiblePlatforms,
            runningSessions = runningSessions,
            accountsByPlatform = accountsByPlatform,
            unassignedSessions = unassignedSessions,
            effectiveSectionOrder = effectiveSectionOrder,
            quickJumpSession = quickJumpSession,
            emptyStateMode = emptyStateMode,
            platformCounts = state.platformCounts,
        )
    }

    fun resolveEmptyStateMode(
        sessionsEmpty: Boolean,
        offline: Boolean,
        offlineDemoMode: Boolean,
        hasPairedHost: Boolean
    ): HomeEmptyStateMode = when {
        !sessionsEmpty || offlineDemoMode -> HomeEmptyStateMode.ActiveSessions
        offline && !hasPairedHost -> HomeEmptyStateMode.FreshUnpaired
        offline -> HomeEmptyStateMode.PairedOffline
        else -> HomeEmptyStateMode.ConnectedEmpty
    }

    fun resolveFirstReadyPlatform(
        visiblePlatforms: List<String>,
        accountsByPlatform: Map<String, List<WorkbenchModels.AccountQuotaOverview>> = emptyMap(),
        fallback: String = "codex"
    ): String = visiblePlatforms.firstOrNull { it.isNotBlank() }
        ?: accountsByPlatform.keys.firstOrNull { it.isNotBlank() }
        ?: fallback

    fun isOffline(stale: Boolean, online: Boolean): Boolean = stale || !online

    /**
     * Returns true while the directory is actively refreshing or warming from local cache online.
     * Used for pull-to-refresh indicators and suppressing stale running rows during sync.
     */
    fun isDirectorySyncing(statusLine: String, offline: Boolean = false): Boolean =
        statusLine.startsWith(STATUS_PREFIX_SYNCING) ||
            statusLine.startsWith("Syncing", ignoreCase = true) ||
            statusLine.startsWith("Connecting", ignoreCase = true) ||
            (!offline && (statusLine.startsWith(STATUS_PREFIX_LOCAL_CACHE) ||
                statusLine.startsWith("Local cache", ignoreCase = true)))

    /**
     * Single source of truth deciding whether an empty directory/subroute surface should render
     * its loading state instead of an empty state.
     */
    fun isDirectoryLoading(
        statusLine: String,
        sessionsEmpty: Boolean,
        offline: Boolean = false
    ): Boolean = sessionsEmpty && isDirectorySyncing(statusLine = statusLine, offline = offline)

    fun sortSessions(sessions: List<SessionProjection>): List<SessionProjection> =
        sessions.distinctBy { it.id }.sortedWith(DIRECTORY_SESSION_ORDER)

    fun groupSessionsByPlatform(
        sortedSessions: List<SessionProjection>
    ): Map<String, List<SessionProjection>> = sortedSessions.groupBy { it.agent }

    fun mergePlatformSessions(
        base: Map<String, List<SessionProjection>>,
        perPlatform: Map<String, List<SessionProjection>>,
    ): Map<String, List<SessionProjection>> {
        if (perPlatform.isEmpty()) return base
        val merged = LinkedHashMap<String, List<SessionProjection>>(base.size + perPlatform.size)
        for (platform in (base.keys + perPlatform.keys)) {
            if (platform.isBlank()) continue
            val globalList = base[platform].orEmpty()
            val dedicatedList = perPlatform[platform].orEmpty()
            merged[platform] = when {
                dedicatedList.isEmpty() -> globalList
                globalList.isEmpty() -> sortSessions(dedicatedList)
                else -> sortSessions(globalList + dedicatedList)
            }
        }
        return merged
    }

    fun resolveVisiblePlatforms(
        sessionsByPlatform: Map<String, List<SessionProjection>>,
        descriptors: Map<String, PlatformDescriptor> = emptyMap(),
        accountPlatforms: Collection<String> = emptyList(),
        platformCounts: Map<String, Int> = emptyMap(),
        offlineDemoMode: Boolean = false
    ): List<String> {
        val observed = sessionsByPlatform.keys.filter { !sessionsByPlatform[it].isNullOrEmpty() }
        if (offlineDemoMode) return observed
        val counted = platformCounts.entries.filter { it.value > 0 }.map { it.key }
        return (descriptors.keys + accountPlatforms + observed + counted).filter(String::isNotBlank).distinct()
    }

    fun filterRunningSessions(
        sortedSessions: List<SessionProjection>,
        offline: Boolean = false,
        loading: Boolean = false
    ): List<SessionProjection> =
        if (offline || loading) emptyList()
        else sortedSessions.filter { it.status.trim().lowercase(Locale.ROOT) in ACTIVE_SESSION_STATES }

    fun resolveDirectoryAccounts(
        directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
        fixtureScenario: WorkbenchModels.FixtureScenario,
        platform: String,
        platformSessions: List<SessionProjection>
    ): List<WorkbenchModels.AccountQuotaOverview> {
        if (fixtureScenario != WorkbenchModels.FixtureScenario.LIVE) {
            return listOf(WorkbenchModels.fixtureAccountOverview(fixtureScenario, platform))
        }
        val fromSessions = platformSessions.mapNotNull { directoryAccounts[it.accountRef] }
        val byPlatform = directoryAccounts.values.filter {
            it.platform.equals(platform, ignoreCase = true) || it.accountRef.startsWith("$platform:")
        }
        return (fromSessions + byPlatform).distinctBy { it.accountRef }
    }

    fun resolveAccountsByPlatform(
        visiblePlatforms: List<String>,
        directoryAccounts: Map<String, WorkbenchModels.AccountQuotaOverview>,
        fixtureScenario: WorkbenchModels.FixtureScenario,
        sessionsByPlatform: Map<String, List<SessionProjection>>
    ): Map<String, List<WorkbenchModels.AccountQuotaOverview>> =
        visiblePlatforms.associateWith { platform ->
            resolveDirectoryAccounts(
                directoryAccounts = directoryAccounts,
                fixtureScenario = fixtureScenario,
                platform = platform,
                platformSessions = sessionsByPlatform[platform].orEmpty()
            )
        }

    fun effectiveHomeSectionOrder(
        configuredOrder: List<HomeLayoutSection>,
        engineeringHubEnabled: Boolean,
        suppressSecondarySections: Boolean = false
    ): List<HomeLayoutSection> = when {
        suppressSecondarySections -> configuredOrder.filter { it == HomeLayoutSection.SESSIONS }
        engineeringHubEnabled -> configuredOrder
        else -> configuredOrder.filter { it != HomeLayoutSection.PROJECT_HUB }
    }

    fun filterUnassignedSessions(sessions: List<SessionProjection>): List<SessionProjection> =
        sessions.filter { it.projectId.isBlank() }

    fun platformDisplayName(id: String): String =
        PLATFORM_DISPLAY_NAMES[id]
            ?: PocketExtensionRegistry.resolvePlatformDisplayName(id)
            ?: id

    fun groupSessionsByProject(
        sessions: List<SessionProjection>,
        projectNames: Map<String, String>,
        unassignedLabel: String
    ): Map<String, List<SessionProjection>> {
        val byId = sessions.groupBy { it.projectId }
        val names = byId.mapValues { (id, entries) ->
            if (id.isBlank()) unassignedLabel
            else projectNames[id] ?: entries.first().projectName
                .takeIf(String::isNotBlank) ?: id
        }
        val duplicateNames = names.values.groupingBy { it }.eachCount()
        return byId.mapKeys { (id, _) ->
            val name = names.getValue(id)
            if (id.isNotBlank() && duplicateNames.getValue(name) > 1) "$name · $id" else name
        }
    }

    fun groupRecentSessions(
        sessions: List<SessionProjection>,
        grouping: HomeRecentGroupingKind,
        projectNames: Map<String, String>,
        pinnedLabel: String,
        unassignedLabel: String,
        earlierLabel: String,
        todayLabel: String,
        platformLabelOf: (String) -> String = ::platformDisplayName,
        nowMs: Long = System.currentTimeMillis()
    ): Map<String, List<SessionProjection>> {
        val pinned = sessions.filter { it.pinned }
        if (pinned.isNotEmpty()) {
            val rest = groupRecentSessions(
                sessions = sessions.filterNot { it.pinned },
                grouping = grouping,
                projectNames = projectNames,
                pinnedLabel = pinnedLabel,
                unassignedLabel = unassignedLabel,
                earlierLabel = earlierLabel,
                todayLabel = todayLabel,
                platformLabelOf = platformLabelOf,
                nowMs = nowMs
            )
            val heading = generateSequence(pinnedLabel) { "$it ·" }.first { it !in rest }
            return linkedMapOf(heading to pinned.sortedWith(DIRECTORY_SESSION_ORDER)) + rest
        }
        return when (grouping) {
            HomeRecentGroupingKind.PROJECT -> groupSessionsByProject(
                sessions = sessions,
                projectNames = projectNames,
                unassignedLabel = unassignedLabel
            )
            HomeRecentGroupingKind.PLATFORM -> sessions.groupBy { platformLabelOf(it.agent) }
            HomeRecentGroupingKind.TIME -> {
                val date = SimpleDateFormat("M/d", Locale.getDefault())
                val today = date.format(Date(nowMs))
                sessions.groupBy { session ->
                    if (session.timestampMs <= 0L) earlierLabel
                    else date.format(Date(session.timestampMs)).let { if (it == today) todayLabel else it }
                }
            }
        }
    }

    /**
     * Resolves the quick-jump session target (defaulting to the highest-priority quick-jump
     * extension platform, with optional fallback to the top-sorted directory session).
     */
    fun resolveQuickJumpSession(
        sessions: List<SessionProjection>,
        preferredAgent: String? = PocketExtensionRegistry.preferredQuickJumpPlatform()?.platformId,
        fallbackToFirst: Boolean = false
    ): SessionProjection? {
        if (sessions.isEmpty()) return null
        val ordered = sortSessions(sessions)
        val matched = preferredAgent?.takeIf { it.isNotBlank() }?.let { target ->
            ordered.firstOrNull { it.agent.equals(target, ignoreCase = true) }
        }
        return matched ?: if (fallbackToFirst) ordered.firstOrNull() else null
    }
}
