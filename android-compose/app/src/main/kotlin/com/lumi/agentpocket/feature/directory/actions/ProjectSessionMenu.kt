package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal class ProjectActions(
    val available: Boolean,
    val choices: List<TimelineModel.ProjectGroup>,
    val select: (String?) -> Unit,
    val change: (String, String, String?) -> Unit,
    val unassigned: () -> List<PocketModels.SessionItem>
)

internal val LocalProjectActions = compositionLocalOf<ProjectActions?> { null }

internal data class ProjectWork(val members: List<PocketModels.SessionItem>, val count: Int)

@Composable
internal fun selectedProjectWork(
    state: AgentPocketUiState,
    group: TimelineModel.ProjectGroup?,
    openSheet: TimelineModel.ProjectGroup?,
    sessionsForProject: (TimelineModel.ProjectGroup, String?) -> List<PocketModels.SessionItem>
): ProjectWork {
    val select = LocalProjectActions.current?.select
    val scopeId = openSheet?.id ?: group?.id
    LaunchedEffect(scopeId) { select?.invoke(scopeId) }
    return remember(group, state.sessions, state.perspective, state.platformFilter) {
        val platform = state.platformFilter.takeUnless { it == "all" }
        val members = when {
            group != null -> sessionsForProject(group, platform)
            state.perspective == "platform" -> state.sessions.filter { platform == null || it.agent == platform }
            else -> emptyList()
        }
        ProjectWork(members, group?.visibleCount(state.platformFilter, members.size) ?: members.size)
    }
}

@Composable
internal fun UnassignedEntry(night: Boolean, open: () -> Unit) {
    val tokens = rememberUiSkinTokens(night, "mint")
    Text(stringResource(R.string.home_unassigned_name), color = tokens.colors.inkPrimary, fontSize = 14.sp,
        modifier = Modifier.clickable(onClick = open).padding(vertical = 12.dp, horizontal = 8.dp))
}

@Composable
internal fun ProjectOverflow(session: PocketModels.SessionItem, night: Boolean, palette: String) {
    if (LocalProjectActions.current?.available != true) return
    var expanded by remember(session.id) { mutableStateOf(false) }
    val tokens = rememberUiSkinTokens(night, palette)
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Rounded.MoreVert, stringResource(R.string.home_cd_session_project_menu), tint = tokens.colors.inkPrimary)
        }
        AdaptiveDropdownMenu(expanded, { expanded = false }, night, palette) {
            ProjectMenuItems(session.forTheme(), night, palette, tokens = tokens) { expanded = false }
        }
    }
}

@Composable
internal fun ProjectMenuItems(
    session: SessionProjection,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens = rememberUiSkinTokens(night, palette),
    close: () -> Unit
) {
    val actions = LocalProjectActions.current ?: return
    if (!actions.available) return
    var choosing by remember(session.id) { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    val spec = AdaptiveMenuTokens.resolve(tokens = tokens)
    val source = when (session.projectSource) {
        "manual" -> stringResource(R.string.home_project_source_manual)
        "apm_mission" -> stringResource(R.string.home_project_source_mission)
        "worktree_git_root" -> stringResource(R.string.home_project_source_worktree)
        "cwd_prefix" -> stringResource(R.string.home_project_source_path)
        else -> ""
    }
    val current = if (session.projectName.isBlank() || session.projectName == UNASSIGNED_NAME) {
        stringResource(R.string.home_unassigned_name)
    } else {
        session.projectName
    }
    fun apply(action: String, id: String? = null) {
        close()
        actions.change(session.id, action, id)
    }
    Text(listOf(current, source).filter(String::isNotBlank).joinToString(" · "), color = spec.textPrimary,
        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp), fontSize = 13.sp)
    val projectAssignHintRes = PocketExtensionRegistry
        .resolveChatPlatform(session.agent, session.id)
        ?.projectAssignHintRes(session.id)
        ?.takeIf { it != 0 }
    if (projectAssignHintRes != null) {
        Text(
            text = stringResource(projectAssignHintRes),
            color = spec.textSecondary,
            modifier = Modifier.padding(horizontal = 12.dp),
            fontSize = 12.sp,
        )
    }
    if (choosing) {
        BasicTextField(value = query, onValueChange = { query = it }, singleLine = true,
            textStyle = TextStyle(color = spec.textPrimary, fontSize = 14.sp), cursorBrush = SolidColor(spec.textPrimary),
            modifier = Modifier.width(180.dp).padding(horizontal = 8.dp, vertical = 4.dp)
                .border(1.dp, spec.textSecondary, RoundedCornerShape(if (tokens.capabilities.floatingChrome) 12.dp else 4.dp)).padding(8.dp),
            decorationBox = { input ->
                Box {
                    if (query.isEmpty()) Text(stringResource(R.string.home_project_search_placeholder), color = spec.textSecondary, fontSize = 14.sp)
                    input()
                }
            })
        val matches = actions.choices.filter { it.name.contains(query, true) || it.id.contains(query, true) }
        for (project in matches) AdaptiveDropdownMenuItem(project.name, { apply("set", project.id) })
        if (matches.isEmpty()) Text(stringResource(R.string.home_project_no_matches), color = spec.textSecondary, modifier = Modifier.padding(12.dp))
    } else {
        AdaptiveDropdownMenuItem(stringResource(R.string.home_project_assign), { choosing = true })
        AdaptiveDropdownMenuItem(stringResource(R.string.home_project_remove), { apply("clear") })
        AdaptiveDropdownMenuItem(stringResource(R.string.home_project_auto), { apply("auto") })
    }
}
