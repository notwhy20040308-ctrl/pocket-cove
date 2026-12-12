package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Restrained single-line coordinator strip rendered ONLY on the Project Hub Overview root.
 * Zero GlassProbe hits in Paper Journal mode.
 */
@Composable
internal fun HubCoordinatorStrip(
    resolved: ResolvedProjectCoordinator?,
    registry: ProjectCoordinators,
    manageRoles: Boolean,
    isCoordinatorRunning: Boolean,
    night: Boolean,
    theme: UiSkinTokens,
    onClick: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val skinTokens = theme
    val dotColor = when {
        resolved == null -> skinTokens.colors.accent
        isCoordinatorRunning -> skinTokens.colors.live
        resolved.isLiveInSessions -> skinTokens.colors.accent
        else -> skinTokens.colors.inkSecondary.copy(alpha = 0.60f)
    }
    val official = registry is ProjectCoordinators.Registered && resolved != null
    val prompt = when (registry) {
        ProjectCoordinators.Local -> R.string.hub_role_directory
        ProjectCoordinators.Unavailable -> R.string.hub_contact_unavailable
        is ProjectCoordinators.Registered -> R.string.hub_contact_unassigned
    }
    val desc = when {
        manageRoles -> stringResource(R.string.hub_role_directory)
        resolved == null -> stringResource(prompt)
        official -> stringResource(R.string.hub_contact_open, resolved.displayTitle)
        else -> stringResource(R.string.hub_contact_edit, resolved.displayTitle)
    }
    val stripMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                elevated = false,
                accentEdge = if (resolved != null && skinTokens.capabilities.floatingChrome) {
                    skinTokens.colors.accent.copy(alpha = if (night) 0.28f else 0.22f)
                } else {
                    null
                },
            )
            .semantics { contentDescription = desc }
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.5.dp)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        modifier = stripMod
    ) {
        Box(
            modifier = Modifier
                .size(6.5.dp)
                .clip(CircleShape)
                .background(dotColor)
        )
        if (resolved != null) {
            Text(
                text = stringResource(if (official) R.string.hub_contact_apm else R.string.hub_role_primary),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontFamily = skinTokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.inkSecondary,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = "·",
                fontSize = 11.5.sp,
                color = theme.colors.inkSecondary.copy(alpha = 0.55f),
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = resolved.displayTitle,
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(when {
                    manageRoles -> R.string.hub_role_manage
                    official -> R.string.hub_contact_view
                    else -> R.string.hub_coord_change
                }),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.accent,
                maxLines = 1,
                softWrap = false
            )
        } else {
            Text(
                text = stringResource(prompt),
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = theme.colors.inkPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = stringResource(R.string.hub_coord_select),
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = theme.colors.accent,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/**
 * Compact dual-skin bottom sheet for binding a project's default coordinator session.
 * Prioritizes current-project & active sessions, supports instant search, and keeps 0 GlassProbe hits in Paper Journal.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun HubCoordinatorPickerSheet(
    projectId: String,
    sessions: List<PocketModels.SessionItem>,
    currentBoundSessionId: String?,
    pendingItemLabel: String? = null,
    night: Boolean,
    palette: String,
    onSelect: (PocketModels.SessionItem) -> Unit,
    onClearBinding: (() -> Unit)? = null,
    pickerTitle: String? = null,
    onDismiss: () -> Unit
) {
    val surfaceProvider = LocalUiSurfaceProvider.current
    val theme = rememberUiSkinTokens(night, palette)
    val skinTokens = theme
    var query by remember(projectId) { mutableStateOf("") }
    val candidates = remember(sessions, projectId, currentBoundSessionId, query) {
        ProjectCoordinatorStore.rankCoordinatorCandidates(
            sessions = sessions,
            projectId = projectId,
            currentBoundSessionId = currentBoundSessionId,
            query = query
        )
    }
    val projectLabel = remember(projectId) { ProjectCoordinatorStore.projectDisplayName(projectId) }
    val searchShape = skinTokens.shapes.chip
    val searchBg = skinTokens.colors.insetBg

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = 28.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.74f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HubComposerHeader(
                title = pickerTitle ?: stringResource(R.string.hub_contact_once),
                theme = theme,
                night = night,
                badgeText = projectLabel,
                badgeColor = theme.colors.accent,
                onDismiss = onDismiss
            )

            if (!pendingItemLabel.isNullOrBlank()) {
                val hintMod = with(surfaceProvider) {
                    Modifier
                        .fillMaxWidth()
                        .tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = skinTokens.colors.accent,
                            selected = false,
                            shape = skinTokens.shapes.input,
                        )
                        .padding(horizontal = 11.dp, vertical = 7.dp)
                }
                Box(modifier = hintMod) {
                    Text(
                        text = stringResource(R.string.hub_contact_draft, pendingItemLabel),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        color = theme.colors.inkPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            // Compact search input
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(searchShape)
                    .background(searchBg)
                    .border(0.8.dp, theme.colors.divider, searchShape)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = theme.colors.inkSecondary,
                    modifier = Modifier.size(16.dp)
                )
                HubComposerTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = stringResource(R.string.hub_coord_picker_search_placeholder),
                    theme = theme,
                    night = night,
                    fontSize = 13.sp,
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                if (query.isNotEmpty()) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.hub_coord_picker_cd_clear_search),
                        tint = theme.colors.inkSecondary,
                        modifier = Modifier
                            .size(16.dp)
                            .clip(CircleShape)
                            .clickable { query = "" }
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 14.dp)
            ) {
                if (candidates.isEmpty()) {
                    item("empty") {
                        HubGroupCard(night = night, theme = theme) {
                            OverviewEmptyRow(
                                label = if (query.isBlank()) {
                                    stringResource(R.string.hub_coord_picker_empty)
                                } else {
                                    stringResource(R.string.hub_coord_picker_empty_query, query)
                                },
                                theme = theme
                            )
                        }
                    }
                } else {
                    itemsIndexed(candidates, key = { _, c -> c.session.id.orEmpty() }) { idx, candidate ->
                        CoordinatorCandidateRow(
                            candidate = candidate,
                            position = hubPositionFor(idx, candidates.size),
                            night = night,
                            theme = theme,
                            onClick = { onSelect(candidate.session) }
                        )
                    }
                }
            }

            if (onClearBinding != null && !currentBoundSessionId.isNullOrBlank() && pendingItemLabel.isNullOrBlank()) {
                val clearBtnMod = with(surfaceProvider) {
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .controlPillSurface(
                            tokens = skinTokens,
                            shape = skinTokens.shapes.chip,
                            active = false,
                            tint = skinTokens.colors.accent,
                        )
                        .clickable(onClick = onClearBinding)
                        .padding(vertical = 9.dp)
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = clearBtnMod
                ) {
                    Text(
                        text = stringResource(R.string.hub_contact_clear),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = theme.colors.inkSecondary
                    )
                }
            }
        }
    }
}

@Composable
private fun CoordinatorCandidateRow(
    candidate: CoordinatorCandidate,
    position: HubGroupPosition,
    night: Boolean,
    theme: UiSkinTokens,
    onClick: () -> Unit
) {
    val session = candidate.session
    val agentKey = session.agent?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val agentLabel = when (agentKey) {
        "antigravity" -> "AGY"
        "codex" -> "Codex"
        else -> localizedPlatformLabel(agentKey).ifBlank { stringResource(R.string.hub_coord_agent_fallback) }
    }
    val skinTokens = theme
    val agentColor = skinTokens.colors.platformAccent(agentKey)
    val rowBg = if (candidate.isBound) {
        if (skinTokens.capabilities.floatingChrome) {
            skinTokens.colors.accent.copy(alpha = if (night) 0.14f else 0.08f)
        } else {
            skinTokens.colors.insetBg.copy(alpha = if (night) 0.56f else 0.70f)
        }
    } else {
        Color.Transparent
    }
    val time = PocketModels.shortTime(session.updatedAt.orEmpty()).substringAfterLast(' ')
    val runningLabel = stringResource(R.string.status_running)
    val metaParts = buildList {
        add(agentLabel)
        val projName = session.projectName?.trim().orEmpty().ifBlank {
            session.projectId?.takeIf { it.isNotBlank() }?.let { ProjectCoordinatorStore.projectDisplayName(it) }.orEmpty()
        }
        if (projName.isNotEmpty()) add(projName)
        if (candidate.isActive) add(runningLabel)
        if (time.isNotBlank()) add(time)
    }

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .hubGroupedRowSurface(position = position, night = night, theme = theme, dividerStartInset = 32.dp)
            .background(rowBg)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 11.dp)
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(if (candidate.isActive) skinTokens.colors.live else agentColor)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = session.displayTitle?.takeIf { it.isNotBlank() } ?: BacklogModels.shortSessionTag(session.id),
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (candidate.isBound) FontWeight.SemiBold else FontWeight.Medium,
                    color = theme.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (candidate.isSameProject && !candidate.isBound) {
                    HubTagPill(stringResource(R.string.hub_coord_same_project), theme.colors.accent, night)
                }
            }
            Text(
                text = metaParts.joinToString(" · "),
                fontSize = 11.sp,
                lineHeight = 14.5.sp,
                color = theme.colors.inkSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (candidate.isBound) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = stringResource(R.string.hub_contact_local),
                tint = theme.colors.accent,
                modifier = Modifier.size(18.dp)
            )
        }
    }
}
