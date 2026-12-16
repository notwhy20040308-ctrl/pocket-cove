package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import java.util.Locale

internal data class SessionProjection(
    val id: String,
    val agent: String,
    val displayTitle: String,
    val preview: String,
    val status: String,
    val updatedAt: String,
    val accountRef: String,
    val runHeadline: String,
    val turnStartedAt: String,
    val sessionKind: String,
    val modelId: String,
    val timestampMs: Long,
    val writable: Boolean,
    val capabilities: Set<String>,
    val subagentCount: Int,
    val activeSubagentCount: Int,
    val projectId: String,
    val projectName: String,
    val backgroundActive: Boolean = false,
    val backgroundTaskCount: Int = 0,
    val projectSource: String = "",
    val projectReason: String = "",
    val pinPending: Boolean = false,
    val pinned: Boolean = false,
    val pinnedAt: String? = null,
    val pinSource: String = "none",
    val projectRevision: String = "",
    val parentSessionId: String = "",
    val subagentRole: String = "",
    val subagentNickname: String = "",
    val summary: String = "",
    val hasExplicitActiveSubagentCount: Boolean = false,
    val cwd: String = "",
    val searchSnippet: String = "",
    val searchMatchedIn: String = "",
    val searchExcerpt: SearchExcerpt? = null,
    val archived: Boolean = false,
    val archivedAt: String = "",
)

internal fun SessionProjection.isSecondarySession(): Boolean =
    sessionKind.equals("subagent", ignoreCase = true) ||
        sessionKind.equals("secondary", ignoreCase = true) ||
        parentSessionId.isNotBlank()

internal fun PocketModels.SessionItem.isSecondarySession(): Boolean =
    sessionKind.orEmpty().equals("subagent", ignoreCase = true) ||
        sessionKind.orEmpty().equals("secondary", ignoreCase = true) ||
        !parentSessionId.isNullOrBlank()

internal fun hasActiveLiveRunProgress(
    runProgress: RunProgressModels.RunProgressSnapshot?,
    liveTools: List<LiveToolActivity> = emptyList(),
    planSteps: List<WorkbenchModels.PlanStepItem> = emptyList()
): Boolean {
    val activeStates = setOf("running", "streaming", "in_progress")
    val terminalStates = setOf("completed", "done", "idle", "failed", "error", "cancelled", "stopped")
    val progStatus = runProgress?.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val progActive = runProgress != null && progStatus !in terminalStates && (
        progStatus in activeStates ||
            !runProgress.focus.isNullOrBlank() ||
            runProgress.activities.any {
                !it.toolKind.equals("background", ignoreCase = true) &&
                    it.state.trim().lowercase(Locale.ROOT) in activeStates
            }
        )
    return progActive ||
        liveTools.any {
            !it.toolKind.equals("background", ignoreCase = true) &&
                it.state.trim().lowercase(Locale.ROOT) in activeStates
        } ||
        planSteps.any { it.state.trim().lowercase(Locale.ROOT) in activeStates }
}

private val BARE_SUBAGENT_TYPE_NAMES = setOf(
    "self",
    "research",
    "browser",
    "image-generator",
    "image_generator",
    "subagent",
    "secondary",
    "worker",
    "helper",
    "assistant"
)

private val SUBAGENT_PREFIX_REGEX = Regex("""^子代理\s*[·:：\-]\s*""")

private fun stripSubagentTitlePrefix(raw: String): String =
    raw.trim().replace(SUBAGENT_PREFIX_REGEX, "").trim()

internal fun isBareSubagentTypeName(raw: String): Boolean {
    val core = stripSubagentTitlePrefix(raw).lowercase(Locale.ROOT)
    return core.isNotEmpty() && core in BARE_SUBAGENT_TYPE_NAMES
}

private fun localizedBareSubagentTitle(rawType: String): String = when (stripSubagentTitlePrefix(rawType).lowercase(Locale.ROOT)) {
    "research" -> "研究子代理"
    "browser" -> "浏览子代理"
    "image-generator", "image_generator" -> "图像子代理"
    else -> "子代理会话"
}

/**
 * Resolves a human-readable top-bar title for a session (ISS-209).
 * Primary sessions keep their exact [SessionProjection.displayTitle].
 * Secondary / subagent sessions avoid exposing bare internal type tokens like `"self"` or `"research"`,
 * preferring meaningful role / nickname / summary labels and falling back to localized Chinese titles.
 */
internal fun resolveChatTopBarTitle(session: SessionProjection?): String {
    if (session == null) return ""
    val rawTitle = session.displayTitle.trim()
    if (!session.isSecondarySession()) return rawTitle

    val role = session.subagentRole.trim()
    val nickname = session.subagentNickname.trim()
    val summary = session.summary.trim()

    if (rawTitle.isNotEmpty() && !isBareSubagentTypeName(rawTitle)) {
        return rawTitle
    }
    if (role.isNotEmpty() && !isBareSubagentTypeName(role)) {
        return role
    }
    if (nickname.isNotEmpty() && !isBareSubagentTypeName(nickname)) {
        return nickname
    }
    if (summary.isNotEmpty() && !isBareSubagentTypeName(summary)) {
        return summary
    }
    val typeHint = when {
        rawTitle.isNotEmpty() -> rawTitle
        role.isNotEmpty() -> role
        nickname.isNotEmpty() -> nickname
        else -> ""
    }
    return localizedBareSubagentTitle(typeHint)
}

private fun localizedBareSubagentTitleRes(rawType: String): Int = when (stripSubagentTitlePrefix(rawType).lowercase(Locale.ROOT)) {
    "research" -> R.string.subagent_title_research
    "browser" -> R.string.subagent_title_browser
    "image-generator", "image_generator" -> R.string.subagent_title_image
    else -> R.string.subagent_title_generic
}

@Composable
internal fun localizedChatTopBarTitle(session: SessionProjection?): String {
    if (session == null) return ""
    val rawTitle = session.displayTitle.trim()
    if (!session.isSecondarySession()) return rawTitle

    val role = session.subagentRole.trim()
    val nickname = session.subagentNickname.trim()
    val summary = session.summary.trim()

    if (rawTitle.isNotEmpty() && !isBareSubagentTypeName(rawTitle)) return rawTitle
    if (role.isNotEmpty() && !isBareSubagentTypeName(role)) return role
    if (nickname.isNotEmpty() && !isBareSubagentTypeName(nickname)) return nickname
    if (summary.isNotEmpty() && !isBareSubagentTypeName(summary)) return summary
    val typeHint = when {
        rawTitle.isNotEmpty() -> rawTitle
        role.isNotEmpty() -> role
        nickname.isNotEmpty() -> nickname
        else -> ""
    }
    return stringResource(localizedBareSubagentTitleRes(typeHint))
}

internal fun resolveChatTopBarSubtitle(
    session: SessionProjection,
    displayStatus: SessionDisplayStatus,
    chatStatus: String,
    chatStatusExtra: String,
    hasLiveTools: Boolean,
    paper: Boolean
): String = buildString {
    if (session.isSecondarySession()) append("子代理 · ")
    val isRunning = displayStatus.kind == SessionDisplayKind.RUNNING
    val isWaiting = displayStatus.kind == SessionDisplayKind.WAITING
    val active = isRunning || isWaiting
    val statusText = when {
        paper && isRunning && chatStatus == "streaming" -> "落笔中"
        isWaiting -> "后台待唤醒"
        else -> displayStatus.topBarLabel
    }
    append(statusText)
    val extraText = chatStatusExtra.trim()
    if (extraText.isNotBlank() && extraText != statusText && (!hasLiveTools || !active)) {
        append(" · ").append(extraText)
    }
}

internal fun isChatSessionRunning(
    chatStatus: String?,
    sessionStatus: String?,
    runProgress: RunProgressModels.RunProgressSnapshot? = null
): Boolean {
    val activeStates = setOf("running", "streaming", "in_progress")
    val chatNorm = chatStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val sessNorm = sessionStatus?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val progNorm = runProgress?.status?.trim()?.lowercase(Locale.ROOT).orEmpty()
    return chatNorm in activeStates ||
        sessNorm in activeStates ||
        (runProgress != null && progNorm in activeStates)
}

internal fun shouldShowSubagentTopBadge(
    counts: SubagentCounts,
    isSecondarySession: Boolean
): Boolean = counts.total > 0 || isSecondarySession

internal val PocketModels.SessionItem.canSetPin: Boolean
    get() = raw?.optJSONArray("capabilities")?.let { caps ->
        (0 until caps.length()).any { caps.optString(it) == "pin" }
    } ?: ("pin" in capabilities)

internal fun PocketModels.SessionItem.forTheme() = SessionProjection(
    id = id.orEmpty(),
    agent = agent.orEmpty(),
    displayTitle = displayTitle.orEmpty(),
    preview = preview.orEmpty(),
    status = status.orEmpty(),
    updatedAt = updatedAt.orEmpty(),
    accountRef = accountRef.orEmpty(),
    runHeadline = runHeadline.orEmpty(),
    turnStartedAt = turnStartedAt.orEmpty(),
    sessionKind = sessionKind.orEmpty(),
    modelId = modelId.orEmpty(),
    timestampMs = timestampMs,
    writable = writable,
    capabilities = if (canSetPin) capabilities + "pin" else capabilities - "pin",
    subagentCount = subagentCount,
    activeSubagentCount = activeSubagentCount,
    hasExplicitActiveSubagentCount = hasExplicitActiveSubagentCount,
    projectId = projectId.orEmpty(),
    projectName = projectName.orEmpty(),
    projectSource = projectSource.orEmpty(),
    projectReason = projectReason.orEmpty(),
    projectRevision = projectRevision.orEmpty(),
    pinned = raw?.optBoolean("pinned") == true,
    pinnedAt = raw?.takeUnless { it.isNull("pinnedAt") }?.optString("pinnedAt"),
    pinSource = raw?.optString("pinSource", "none") ?: "none",
    backgroundActive = backgroundActive,
    backgroundTaskCount = backgroundTaskCount,
    parentSessionId = parentSessionId.orEmpty(),
    subagentRole = subagentRole.orEmpty().ifBlank {
        raw?.takeUnless { it.isNull("subagentRole") }?.optString("subagentRole", "").orEmpty()
    },
    subagentNickname = subagentNickname.orEmpty().ifBlank {
        raw?.takeUnless { it.isNull("subagentNickname") }?.optString("subagentNickname", "").orEmpty()
    },
    summary = raw?.takeUnless { it.isNull("summary") }?.optString("summary", "").orEmpty().trim(),
    cwd = raw?.takeUnless { it.isNull("cwd") }?.optString("cwd", "").orEmpty().ifBlank {
        raw?.takeUnless { it.isNull("workspace") }?.optString("workspace", "").orEmpty()
    },
    searchSnippet = raw?.takeUnless { it.isNull("searchSnippet") }?.optString("searchSnippet", "")
        .orEmpty().trim().ifBlank { searchSnippet.orEmpty() },
    searchMatchedIn = searchMatchedIn.orEmpty().ifBlank {
        raw?.takeUnless { it.isNull("searchMatchedIn") }?.optString("searchMatchedIn", "").orEmpty().trim()
    },
    archived = archived || raw?.optBoolean("archived") == true,
    archivedAt = archivedAt.orEmpty().ifBlank {
        raw?.takeUnless { it.isNull("archivedAt") }?.optString("archivedAt", "").orEmpty().trim()
    },
)

internal data class SubagentCounts(val active: Int, val total: Int)

internal fun SessionProjection.subagentCounts(progress: RunProgressModels.RunProgressSnapshot?): SubagentCounts {
    val safeTotal = subagentCount.coerceAtLeast(0)
    if (hasExplicitActiveSubagentCount) {
        return SubagentCounts(activeSubagentCount.coerceIn(0, safeTotal), safeTotal)
    }
    val live = progress?.subagents.orEmpty().count {
        it.status == "running" || it.status == "streaming" || it.status == "waiting"
    }
    return SubagentCounts(maxOf(activeSubagentCount, live).coerceAtMost(safeTotal), safeTotal)
}

internal data class ConnectionProjection(val online: Boolean, val stale: Boolean, val via: String)
internal fun PocketModels.ConnectionMeta.forTheme() = ConnectionProjection(online, stale, via.orEmpty())
