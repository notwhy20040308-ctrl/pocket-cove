package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import kotlinx.coroutines.launch
import org.json.JSONObject

private enum class RolePage { LIST, PRIMARY, EDIT, ASSIGN }

@Composable
internal fun LocalCoordinatorSheet(
    store: PocketStore,
    project: String,
    sessions: List<PocketModels.SessionItem>,
    modals: HubModalState,
    night: Boolean,
    palette: String,
    open: (String) -> Unit,
    close: () -> Unit,
    official: ApmRoleDirectory? = null,
    refresh: () -> Unit = {},
) {
    val projectKey = ProjectCoordinatorStore.normalizeProjectKey(project)
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val remote = remember(store, projectKey, official) { official?.let { ApmRoleEditor(context, store, projectKey, it) } }
    LaunchedEffect(remote) { remote?.reload() }
    val directory = remember(store, projectKey, remote) {
        if (remote == null) LocalCoordinatorRoles(PocketStoreCoordinatorBacking(store), projectKey) else null
    }
    var localRoles by remember(directory) { mutableStateOf(directory?.read().orEmpty()) }
    val roles = remote?.directory?.roles ?: localRoles
    var page by rememberSaveable(store.hostId, projectKey) { mutableStateOf(RolePage.LIST) }
    var editingId by rememberSaveable(store.hostId, projectKey) { mutableStateOf<String?>(null) }
    var editingRevision by rememberSaveable(store.hostId, projectKey) { mutableLongStateOf(0L) }
    val editing = roles.firstOrNull { it.id == editingId }
    var name by rememberSaveable(store.hostId, projectKey) { mutableStateOf("") }
    var duty by rememberSaveable(store.hostId, projectKey) { mutableStateOf("") }
    val primary = remote?.directory?.primary ?: modals.coordinatorBindings[projectKey]
    val theme = rememberUiSkinTokens(night, palette)
    val colors = theme.colors
    fun save(body: JSONObject) {
        if (remote == null || remote.busy) return
        page = RolePage.EDIT
        scope.launch {
            if (remote.save(body)) {
                page = RolePage.LIST
                refresh()
            }
        }
    }
    fun assign(sid: String, title: String) {
        if (remote != null) {
            save(remote.directory.change(editing, name, duty, sid, title))
        } else {
            localRoles = checkNotNull(directory).assign(editing?.id, name, duty, sid, title)
            page = RolePage.LIST
        }
    }
    fun edit(item: NamedCoordinator?) {
        editingId = item?.id
        editingRevision = item?.revision ?: 0L
        name = item?.name.orEmpty()
        duty = item?.duty.orEmpty()
        page = RolePage.EDIT
    }
    fun back() {
        when (page) {
            RolePage.LIST -> close()
            RolePage.ASSIGN -> page = RolePage.EDIT
            else -> page = RolePage.LIST
        }
    }
    val choosingPrimary = page == RolePage.PRIMARY && remote == null
    // A restored draft belongs to the revision displayed before recreation.
    val staleDraft = remote != null && page != RolePage.LIST &&
        !remote.directory.stillEditing(editingId, editingRevision)
    if (choosingPrimary || (page == RolePage.ASSIGN && !staleDraft &&
            (remote == null || (remote.ready && !remote.busy)))) {
        HubCoordinatorPickerSheet(
            projectId = project,
            sessions = sessions,
            currentBoundSessionId = if (choosingPrimary) primary?.sessionId else editing?.sessionId,
            night = night,
            palette = palette,
            pickerTitle = if (choosingPrimary) stringResource(R.string.hub_role_primary)
                else stringResource(R.string.hub_role_owner, name.trim()),
            onSelect = { session ->
                val sid = session.id.orEmpty()
                val title = session.displayTitle?.takeIf { it.isNotBlank() } ?: BacklogModels.shortSessionTag(sid)
                if (choosingPrimary) {
                    modals.coordinatorBindings = ProjectCoordinatorStore.save(store, project, sid, title)
                    page = RolePage.LIST
                } else {
                    assign(sid, title)
                }
            },
            onClearBinding = if (choosingPrimary && primary != null) {
                {
                    modals.coordinatorBindings = ProjectCoordinatorStore.clear(store, project)
                    page = RolePage.LIST
                }
            } else null,
            onDismiss = ::back,
        )
        return
    }
    AdaptiveThemeBottomSheet(onDismissRequest = ::back, night = night, palette = palette, cornerRadius = 28.dp) {
        val editingRole = page == RolePage.EDIT
        LazyColumn(
            Modifier.fillMaxWidth().heightIn(max = 520.dp).imePadding().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 18.dp),
        ) {
            item {
                HubComposerHeader(
                    title = stringResource(if (editingRole) R.string.hub_role_edit else R.string.hub_role_directory),
                    theme = theme,
                    night = night,
                    badgeText = official?.project ?: ProjectCoordinatorStore.projectDisplayName(project),
                    badgeColor = colors.accent,
                    onDismiss = ::back,
                )
            }
            remote?.notice?.let { message ->
                item { Text(stringResource(message), color = colors.inkPrimary) }
            }
            if (remote != null && (remote.busy || !remote.ready)) {
                item {
                    if (remote.busy) Text(stringResource(R.string.hub_role_sync), color = colors.inkSecondary)
                    else PocketButton(stringResource(R.string.hub_role_retry), { scope.launch { remote.reload() } })
                }
            } else if (staleDraft) {
                item {
                    Text(stringResource(R.string.hub_role_conflict), color = colors.inkPrimary)
                    PocketButton(stringResource(R.string.hub_role_directory), { page = RolePage.LIST })
                }
            } else if (editingRole) {
                val valid = roles.acceptsRole(editingId, name)
                item {
                    PocketTextField(name, { name = it.take(48) }, Modifier.fillMaxWidth(),
                        label = stringResource(R.string.hub_role_name), singleLine = true)
                    if (!valid && name.isNotBlank()) {
                        Text(stringResource(R.string.hub_role_duplicate), color = colors.inkSecondary)
                    }
                }
                item {
                    PocketTextField(duty, { duty = it.take(240) }, Modifier.fillMaxWidth(),
                        label = stringResource(R.string.hub_role_duty), maxLines = 4)
                }
                item {
                    val current = editing
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PocketButton(
                            stringResource(if (current == null) R.string.hub_role_choose else R.string.hub_role_handoff),
                            { page = RolePage.ASSIGN }, enabled = valid,
                        )
                        if (current != null) {
                            PocketButton(
                                stringResource(R.string.hub_role_save, current.title),
                                { assign(current.sessionId, current.title) },
                                enabled = valid, tone = PocketButtonTone.GHOST, compact = true,
                            )
                            PocketButton(
                                stringResource(R.string.hub_role_remove),
                                {
                                    if (remote != null) save(remote.directory.remove(current))
                                    else {
                                        localRoles = checkNotNull(directory).remove(current.id)
                                        page = RolePage.LIST
                                    }
                                },
                                tone = PocketButtonTone.GHOST, compact = true,
                            )
                        }
                    }
                }
            } else {
                item {
                    val label = if (remote == null) R.string.hub_role_scope else R.string.hub_role_apm_scope
                    Text(stringResource(label), color = colors.inkSecondary, fontSize = 12.sp)
                }
                item {
                    CoordinatorRoleRow(
                        name = stringResource(if (remote == null) R.string.hub_role_primary else R.string.hub_contact_apm), duty = "",
                        title = primary?.sessionTitle, onOpen = { primary?.let { open(it.sessionId) } },
                        onChange = if (remote == null) ({ page = RolePage.PRIMARY }) else null,
                    )
                }
                items(roles, key = { it.id }) { role ->
                    CoordinatorRoleRow(role.name, role.duty, role.title, { open(role.sessionId) }, { edit(role) })
                }
                item {
                    PocketButton(stringResource(R.string.hub_role_add), { edit(null) }, compact = true)
                }
            }
        }
    }
}

@Composable
private fun CoordinatorRoleRow(
    name: String,
    duty: String,
    title: String?,
    onOpen: () -> Unit,
    onChange: (() -> Unit)?,
) {
    val colors = com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens.current.colors
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, color = colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (title != null) Text(title, color = colors.accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (duty.isNotBlank()) Text(duty, color = colors.inkSecondary, fontSize = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        if (title != null) {
            PocketButton(stringResource(R.string.hub_contact_view), onOpen, tone = PocketButtonTone.GHOST, compact = true)
        }
        if (onChange != null) PocketButton(
            stringResource(if (title == null) R.string.hub_coord_select else R.string.hub_coord_change),
            onChange, tone = PocketButtonTone.GHOST, compact = true,
        )
    }
}
