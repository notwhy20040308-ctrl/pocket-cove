package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketSwitch
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal fun groupColorAccent(token: String, groupId: String, tokens: UiSkinTokens): Color {
    val resolved = when (token) {
        "sky", "cream", "mint" -> token
        else -> listOf("sky", "cream", "mint")[Math.floorMod(groupId.hashCode(), 3)]
    }
    return if (!tokens.capabilities.floatingChrome) {
        BuiltInSkinsBootstrap.resolveTokens(skinId = tokens.skinId, night = tokens.night, palette = resolved).colors.accent
    } else if (!tokens.night) {
        BuiltInSkinsBootstrap.resolveTokens(skinId = tokens.skinId, night = false, palette = resolved).colors.accent
    } else {
        // Night glass palette shares a uniform blue accent; keep 3 distinct luminous accents for group rails/swatches.
        when (resolved) {
            "sky" -> Color(0xFF60A5FA)
            "cream" -> Color(0xFFE8956B)
            else -> Color(0xFF34D399)
        }
    }
}

internal fun groupColorAccent(token: String, groupId: String, paper: Boolean, night: Boolean): Color =
    groupColorAccent(
        token = token,
        groupId = groupId,
        tokens = BuiltInSkinsBootstrap.resolveSkinTokens(editorialSurface = paper, night = night),
    )

@Composable
private fun GroupSheetHeader(title: String, subtitle: String? = null, tokens: UiSkinTokens) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = title,
            fontSize = 18.sp,
            fontFamily = tokens.typography.titleFont,
            fontWeight = FontWeight.Bold,
            color = tokens.colors.inkPrimary
        )
        if (!subtitle.isNullOrBlank()) {
            Text(text = subtitle, fontSize = 12.sp, color = tokens.colors.inkSecondary, lineHeight = 17.sp)
        }
    }
}

@Composable
private fun GroupSheetPrimaryButton(
    label: String,
    enabled: Boolean,
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = when {
        destructive -> tokens.colors.danger
        else -> tokens.colors.accent
    }
    val shape = tokens.shapes.control
    Box(
        modifier = modifier
            .clip(shape)
            .background(if (enabled) bg else bg.copy(alpha = 0.35f))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = tokens.colors.onAccent,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GroupSheetSecondaryButton(
    label: String,
    enabled: Boolean = true,
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    onClick: () -> Unit,
) {
    val ink = tint ?: tokens.colors.inkPrimary
    val shape = tokens.shapes.control
    val bg = if (tokens.capabilities.floatingChrome) tokens.colors.pillIdleBg else tokens.colors.insetBg
    Box(
        modifier = modifier
            .clip(shape)
            .background(bg)
            .border(0.6.dp, tokens.colors.divider, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 13.dp, vertical = 9.5.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.Medium,
            color = if (enabled) ink else ink.copy(alpha = 0.4f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun GroupInsetSurface(
    tokens: UiSkinTokens,
    night: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = if (tokens.capabilities.floatingChrome) RoundedCornerShape(14.dp) else tokens.shapes.card
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(tokens.colors.insetBg)
            .border(0.6.dp, tokens.colors.divider, shape),
        content = content
    )
}

@Composable
internal fun GroupHostsSheet(
    index: HostIndex,
    activeHost: HostEntry,
    initialAlias: String,
    initialTailscale: String,
    tokens: UiSkinTokens,
    night: Boolean,
    onSelectHost: (String) -> Unit,
    onRemoveHost: (String) -> Unit,
    onSaveHostMeta: (String, String) -> Unit,
    onOpenConnection: () -> Unit,
    onOpenScan: () -> Unit,
) {
    var alias by remember(activeHost.hostId, initialAlias) { mutableStateOf(initialAlias) }
    var tail by remember(activeHost.hostId, initialTailscale) { mutableStateOf(initialTailscale) }
    val normalized = normalizePairingEndpointUrl(tail, false)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GroupSheetHeader(stringResource(R.string.groups_computers), tokens = tokens)

        GroupInsetSurface(tokens, night) {
            index.hosts.forEachIndexed { idx, entry ->
                if (idx > 0) HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                val isCurrent = entry.hostId == activeHost.hostId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectHost(entry.hostId) }
                        .padding(horizontal = 13.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(
                        Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    entry.online -> tokens.colors.live
                                    isCurrent -> tokens.colors.accent
                                    else -> tokens.colors.inkSecondary.copy(alpha = 0.4f)
                                }
                            )
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = entry.alias.ifBlank { stringResource(R.string.groups_host_default) },
                                fontSize = 14.sp,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (isCurrent) {
                                Text(
                                    text = stringResource(R.string.groups_current),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.colors.accent,
                                    modifier = Modifier
                                        .clip(tokens.shapes.badge)
                                        .background(tokens.colors.accent.copy(alpha = if (night) 0.22f else 0.12f))
                                        .padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                        if (entry.lastConnectedAt > 0) {
                            Text(
                                text = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                                    .format(java.util.Date(entry.lastConnectedAt)),
                                fontSize = 11.sp,
                                color = tokens.colors.inkSecondary
                            )
                        }
                    }
                    if (index.hosts.size > 1) {
                        IconButton(onClick = { onRemoveHost(entry.hostId) }, modifier = Modifier.size(32.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Delete,
                                contentDescription = stringResource(R.string.groups_remove),
                                tint = tokens.colors.inkSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }

        GroupInsetSurface(tokens, night, Modifier.padding(top = 2.dp)) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = alias,
                    onValueChange = { alias = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.groups_alias)) },
                    colors = dialogFieldColors(tokens),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = tail,
                    onValueChange = { tail = it },
                    singleLine = true,
                    label = { Text("Tailscale URL") },
                    colors = dialogFieldColors(tokens),
                    modifier = Modifier.fillMaxWidth()
                )
                GroupSheetPrimaryButton(
                    label = stringResource(R.string.groups_rename),
                    enabled = alias.isNotBlank() && (tail.isBlank() || normalized != null),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onSaveHostMeta(alias, normalized.orEmpty()) }
                )
            }
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GroupSheetSecondaryButton(
                label = stringResource(R.string.groups_scan),
                tokens = tokens,
                night = night,
                tint = tokens.colors.accent,
                modifier = Modifier.weight(1f),
                onClick = onOpenScan
            )
            GroupSheetSecondaryButton(
                label = stringResource(R.string.groups_connection),
                tokens = tokens,
                night = night,
                modifier = Modifier.weight(1f),
                onClick = onOpenConnection
            )
        }
    }
}

@Composable
internal fun GroupMoveSheet(
    moveSessionId: String,
    sessionTitle: String,
    sessionAgent: String,
    directory: GroupDirectory,
    busy: Boolean,
    tokens: UiSkinTokens,
    night: Boolean,
    onAssign: (String?) -> Unit,
    onCreateAndAssign: (String) -> Unit,
) {
    val currentGroupId = directory.assignments[moveSessionId]
    var newName by remember { mutableStateOf("") }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GroupSheetHeader(stringResource(R.string.groups_move), tokens = tokens)

        if (sessionTitle.isNotBlank()) {
            GroupInsetSurface(tokens, night) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(9.dp)
                ) {
                    PocketRoleTile(sessionAgent.ifBlank { "codex" }, 22.dp, night)
                    Text(
                        text = sessionTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        if (directory.groups.isNotEmpty()) {
            GroupInsetSurface(tokens, night) {
                directory.groups.forEachIndexed { idx, group ->
                    if (idx > 0) HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                    val selected = currentGroupId == group.id
                    val rail = groupColorAccent(group.colorToken, group.id, tokens)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { onAssign(group.id) }
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(rail))
                        Text(
                            text = group.name,
                            fontSize = 14.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = tokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "${group.totalCount}",
                            fontSize = 11.5.sp,
                            color = tokens.colors.inkSecondary,
                            style = TabularNumStyle
                        )
                        if (selected) {
                            Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.colors.accent, modifier = Modifier.size(17.dp))
                        }
                    }
                }
                if (currentGroupId != null) {
                    HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !busy) { onAssign(null) }
                            .padding(horizontal = 13.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = stringResource(R.string.groups_unassign),
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkSecondary
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = newName,
                onValueChange = { newName = it },
                singleLine = true,
                label = { Text(stringResource(R.string.groups_name)) },
                colors = dialogFieldColors(tokens),
                modifier = Modifier.weight(1f)
            )
            GroupSheetPrimaryButton(
                label = stringResource(R.string.groups_create_and_move),
                enabled = !busy && newName.isNotBlank(),
                tokens = tokens,
                night = night,
                onClick = {
                    val trimmed = newName.trim()
                    if (trimmed.isNotEmpty()) {
                        onCreateAndAssign(trimmed)
                        newName = ""
                    }
                }
            )
        }
    }
}

@Composable
internal fun GroupEditorSheet(
    editingGroup: SessionGroup?,
    busy: Boolean,
    tokens: UiSkinTokens,
    night: Boolean,
    onSave: (name: String, colorToken: String, pinned: Boolean) -> Unit,
    onDelete: (() -> Unit)? = null,
    onArchive: (() -> Unit)? = null,
) {
    var name by remember(editingGroup?.id) { mutableStateOf(editingGroup?.name.orEmpty()) }
    var colorToken by remember(editingGroup?.id) {
        mutableStateOf(
            when (editingGroup?.colorToken) {
                "sky", "cream", "mint" -> editingGroup.colorToken
                else -> "sky"
            }
        )
    }
    var pinned by remember(editingGroup?.id) { mutableStateOf(editingGroup?.pinned == true) }
    var confirmDelete by remember(editingGroup?.id) { mutableStateOf(false) }

    val colorChoices = listOf(
        "sky" to stringResource(R.string.groups_color_sky),
        "cream" to stringResource(R.string.groups_color_cream),
        "mint" to stringResource(R.string.groups_color_mint),
    )

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GroupSheetHeader(
            title = stringResource(if (editingGroup == null) R.string.deck_new_group else R.string.groups_edit),
            tokens = tokens
        )

        OutlinedTextField(
            value = name,
            onValueChange = { name = it },
            singleLine = true,
            label = { Text(stringResource(R.string.groups_name)) },
            colors = dialogFieldColors(tokens),
            modifier = Modifier.fillMaxWidth()
        )

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.groups_color), fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = tokens.colors.inkSecondary)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                colorChoices.forEach { (tokenKey, label) ->
                    val swatch = groupColorAccent(tokenKey, tokenKey, tokens)
                    val selected = colorToken == tokenKey
                    val shape = tokens.shapes.chip
                    val idleBg = if (tokens.capabilities.floatingChrome) tokens.colors.pillIdleBg else tokens.colors.insetBg
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .clip(shape)
                            .background(if (selected) swatch.copy(alpha = if (night) 0.24f else 0.14f) else idleBg)
                            .border(if (selected) 1.2.dp else 0.6.dp, if (selected) swatch else tokens.colors.divider, shape)
                            .clickable(enabled = !busy) { colorToken = tokenKey }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)
                    ) {
                        Box(Modifier.size(10.dp).clip(CircleShape).background(swatch))
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            color = if (selected) tokens.colors.inkPrimary else tokens.colors.inkSecondary
                        )
                    }
                }
            }
        }

        GroupInsetSurface(tokens, night) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !busy) { pinned = !pinned }
                    .padding(horizontal = 13.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.groups_pin_toggle), fontSize = 13.5.sp, color = tokens.colors.inkPrimary)
                PocketSwitch(
                    checked = pinned,
                    onCheckedChange = { if (!busy) pinned = it },
                    enabled = !busy,
                    accentColor = tokens.colors.accent,
                )
            }
        }

        GroupSheetPrimaryButton(
            label = stringResource(if (editingGroup == null) R.string.groups_create else R.string.groups_rename),
            enabled = !busy && name.isNotBlank(),
            tokens = tokens,
            night = night,
            modifier = Modifier.fillMaxWidth(),
            onClick = { onSave(name.trim(), colorToken, pinned) }
        )

        if (editingGroup != null) {
            if (onArchive != null) {
                GroupSheetSecondaryButton(
                    label = stringResource(R.string.deck_archive),
                    enabled = !busy,
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onArchive
                )
            }
            if (onDelete != null) {
                if (!confirmDelete) {
                    GroupSheetSecondaryButton(
                        label = stringResource(R.string.groups_delete),
                        enabled = !busy,
                        tokens = tokens,
                        night = night,
                        tint = tokens.colors.danger,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { confirmDelete = true }
                    )
                } else {
                    GroupInsetSurface(tokens, night) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = stringResource(R.string.groups_delete_confirm, editingGroup.name),
                                fontSize = 12.5.sp,
                                color = tokens.colors.inkPrimary,
                                lineHeight = 18.sp
                            )
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                GroupSheetSecondaryButton(
                                    label = stringResource(R.string.groups_cancel),
                                    enabled = !busy,
                                    tokens = tokens,
                                    night = night,
                                    modifier = Modifier.weight(1f),
                                    onClick = { confirmDelete = false }
                                )
                                GroupSheetPrimaryButton(
                                    label = stringResource(R.string.groups_delete),
                                    enabled = !busy,
                                    tokens = tokens,
                                    night = night,
                                    destructive = true,
                                    modifier = Modifier.weight(1f),
                                    onClick = onDelete
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GroupArchiveSheet(
    group: SessionGroup?,
    preview: JSONObject?,
    busy: Boolean,
    tokens: UiSkinTokens,
    night: Boolean,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GroupSheetHeader(
            title = stringResource(R.string.deck_archive) + (group?.let { " · ${it.name}" }.orEmpty()),
            subtitle = stringResource(R.string.groups_archive_guard),
            tokens = tokens
        )
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
        if (preview != null) {
            val candidates = preview.getJSONArray("candidates")
            if (candidates.length() == 0) {
                GroupInsetSurface(tokens, night) {
                    Text(
                        text = stringResource(R.string.groups_archive_empty),
                        fontSize = 13.sp,
                        color = tokens.colors.inkSecondary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                Text(
                    text = stringResource(R.string.deck_archive_prompt, candidates.length()),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.inkPrimary
                )
                GroupInsetSurface(tokens, night) {
                    val count = candidates.length()
                    for (i in 0 until count) {
                        if (i > 0) HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                        val item = candidates.getJSONObject(i)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PocketRoleTile(item.optString("agent", "codex"), 20.dp, night)
                            Text(
                                text = item.optString("title").ifBlank { item.optString("id") },
                                fontSize = 13.sp,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
                GroupSheetPrimaryButton(
                    label = stringResource(R.string.deck_confirm_archive),
                    enabled = !busy,
                    tokens = tokens,
                    night = night,
                    destructive = true,
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { onConfirm(preview.getString("confirmationId")) }
                )
            }
        }
        GroupSheetSecondaryButton(
            label = stringResource(R.string.groups_cancel),
            tokens = tokens,
            night = night,
            modifier = Modifier.fillMaxWidth(),
            onClick = onDismiss
        )
    }
}

private data class PlanDiffItem(val sessionId: String, val title: String, val fromName: String, val agent: String)
private data class PlanGroupBucket(
    val groupName: String,
    val isNew: Boolean,
    val colorToken: String,
    val audience: String,
    val items: List<PlanDiffItem>,
)
internal const val EPHEMERAL_AI_PLANNER_ID = "ephemeral:codex"

internal data class PlannerCandidate(val id: String, val agent: String, val title: String)

private const val SMART_PLAN_PREVIEW_ROWS = 3

@Composable
internal fun GroupSmartPlanSheet(
    plan: JSONObject?,
    directory: GroupDirectory,
    busy: Boolean,
    tokens: UiSkinTokens,
    night: Boolean,
    palette: String = "mint",
    errorMessage: String = "",
    plannerCandidates: List<PlannerCandidate> = emptyList(),
    aiPlanningTarget: String = "",
    onAskAiPlan: ((PlannerCandidate) -> Unit)? = null,
    onApply: (String) -> Unit,
    onRegenerate: () -> Unit,
    onUndo: () -> Unit,
) {
    val unassignedLabel = stringResource(R.string.groups_unassigned)
    val fastScrollDesc = stringResource(R.string.groups_fast_scroll)
    val planId = plan?.optString("planId").orEmpty()
    val planSource = plan?.optString("source").orEmpty()
    var selectedPlannerId by remember(plannerCandidates) {
        mutableStateOf(plannerCandidates.firstOrNull()?.id.orEmpty())
    }
    var showPlannerPicker by remember { mutableStateOf(false) }
    val selectedPlanner = remember(plannerCandidates, selectedPlannerId) {
        plannerCandidates.firstOrNull { it.id == selectedPlannerId } ?: plannerCandidates.firstOrNull()
    }
    val buckets = remember(plan, directory.groups, directory.members, unassignedLabel) {
        if (plan == null) emptyList()
        else {
            val additions = plan.optJSONArray("additions")
            val newNames = HashSet<String>()
            val colorByName = HashMap<String, String>()
            val audienceByName = HashMap<String, String>()
            if (additions != null) {
                for (i in 0 until additions.length()) {
                    val obj = additions.getJSONObject(i)
                    val name = obj.optString("name")
                    newNames.add(name)
                    val c = obj.optString("colorToken")
                    if (c.isNotBlank()) colorByName[name] = c
                    val aud = obj.optString("audience")
                    if (aud.isNotBlank()) audienceByName[name] = aud
                }
            }
            val groupById = directory.groups.associateBy { it.id }
            directory.groups.forEach { g ->
                colorByName.putIfAbsent(g.name, g.colorToken)
                audienceByName.putIfAbsent(g.name, g.audience)
            }
            val diff = plan.optJSONArray("diff")
            val grouped = LinkedHashMap<String, MutableList<PlanDiffItem>>()
            if (diff != null) {
                for (i in 0 until diff.length()) {
                    val row = diff.getJSONObject(i)
                    val sid = row.optString("sessionId")
                    val fromId = row.optString("from")
                    val fromName = groupById[fromId]?.name ?: unassignedLabel
                    val gName = row.optString("groupName")
                    val rowAud = row.optString("audience")
                    if (rowAud.isNotBlank()) audienceByName.putIfAbsent(gName, rowAud)
                    val agent = sid.substringBefore(':', "codex")
                    grouped.getOrPut(gName) { mutableListOf() }
                        .add(PlanDiffItem(sid, row.optString("title", sid), fromName, agent))
                }
            }
            grouped.entries.map { (gName, list) ->
                val aud = audienceByName[gName] ?: if (gName.trim().startsWith("AI 后台") || gName.trim() == "测试与探针") "ai" else "human"
                PlanGroupBucket(
                    groupName = gName,
                    isNew = gName in newNames,
                    colorToken = colorByName[gName] ?: "accent",
                    audience = aud,
                    items = list,
                )
            }
        }
    }
    val totalMoves = remember(buckets) { buckets.sumOf { it.items.size } }
    val newGroupCount = remember(buckets) { buckets.count { it.isNew } }
    val stale = plan != null && plan.optLong("revision", -1L) != directory.revision

    // Collapsible bucket state: each bucket defaults open with top 3 preview rows so user sees every group + scroller immediately.
    val collapsedBuckets = remember(planId) { mutableStateMapOf<String, Boolean>() }
    val fullyExpandedBuckets = remember(planId) { mutableStateMapOf<String, Boolean>() }
    val allCollapsed = buckets.isNotEmpty() && buckets.all { collapsedBuckets[it.groupName] == true }

    val listState = rememberLazyListState()
    val showFastScroller by remember(listState, buckets.size) {
        derivedStateOf { listState.showOverflowFastScroller(rowCount = buckets.size, minItems = 2) }
    }
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.dp
    val maxListHeight = (screenHeightDp * 0.44f).coerceIn(200.dp, 420.dp)

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    Text(
                        text = stringResource(R.string.groups_smart),
                        fontSize = 18.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.inkPrimary
                    )
                    if (plan != null) {
                        val isAi = planSource == "ai"
                        val badgeColor = if (isAi) tokens.colors.live else tokens.colors.inkSecondary
                        Text(
                            text = stringResource(if (isAi) R.string.groups_ai_plan_badge else R.string.groups_rule_plan_badge),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeColor,
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .background(badgeColor.copy(alpha = if (night) 0.20f else 0.11f))
                                .padding(horizontal = 6.dp, vertical = 1.5.dp)
                        )
                    }
                }
                if (plan != null) {
                    Text(
                        text = stringResource(R.string.groups_summary, newGroupCount, totalMoves),
                        fontSize = 12.sp,
                        color = tokens.colors.inkSecondary,
                        lineHeight = 17.sp
                    )
                }
            }
            if (buckets.size > 1) {
                val toggleShape = tokens.shapes.chip
                Text(
                    text = stringResource(if (allCollapsed) R.string.groups_expand_all else R.string.groups_collapse_all),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tokens.colors.accent,
                    modifier = Modifier
                        .clip(toggleShape)
                        .background(tokens.colors.accent.copy(alpha = if (night) 0.18f else 0.10f))
                        .clickable {
                            val nextCollapsed = !allCollapsed
                            buckets.forEach { b ->
                                collapsedBuckets[b.groupName] = nextCollapsed
                                if (nextCollapsed) fullyExpandedBuckets[b.groupName] = false
                            }
                        }
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                )
            }
        }
        if (busy) LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)

        // Real PC AI semantic grouping trigger & live status strip
        if (aiPlanningTarget.isNotBlank()) {
            GroupInsetSurface(tokens, night) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = if (aiPlanningTarget == EPHEMERAL_AI_PLANNER_ID) stringResource(R.string.groups_ai_ephemeral_running)
                        else stringResource(R.string.groups_ai_plan_pending, aiPlanningTarget),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = tokens.colors.inkPrimary,
                        lineHeight = 17.sp
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = tokens.colors.accent)
                }
            }
        } else if (onAskAiPlan != null && selectedPlanner != null) {
            GroupInsetSurface(tokens, night) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    PocketRoleTile(selectedPlanner.agent, 22.dp, night)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        Text(
                            text = stringResource(R.string.groups_ai_plan_title),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.accent
                        )
                        Text(
                            text = selectedPlanner.title.ifBlank { selectedPlanner.id },
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = stringResource(R.string.groups_ai_prompt_hint),
                            fontSize = 10.sp,
                            color = tokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (plannerCandidates.size > 1) {
                        Text(
                            text = stringResource(R.string.groups_ai_plan_switch),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = tokens.colors.inkSecondary,
                            modifier = Modifier
                                .clip(tokens.shapes.badge)
                                .clickable(enabled = !busy) { showPlannerPicker = !showPlannerPicker }
                                .padding(horizontal = 7.dp, vertical = 4.dp)
                        )
                    }
                    val actionShape = tokens.shapes.chip
                    Text(
                        text = stringResource(R.string.groups_ai_plan_action),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.onAccent,
                        modifier = Modifier
                            .clip(actionShape)
                            .background(if (!busy) tokens.colors.accent else tokens.colors.accent.copy(alpha = 0.35f))
                            .clickable(enabled = !busy) {
                                showPlannerPicker = false
                                onAskAiPlan(selectedPlanner)
                            }
                            .padding(horizontal = 10.dp, vertical = 5.5.dp)
                    )
                }
                if (showPlannerPicker && plannerCandidates.size > 1) {
                    plannerCandidates.take(6).forEach { candidate ->
                        HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                        val picked = candidate.id == selectedPlanner.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    selectedPlannerId = candidate.id
                                    showPlannerPicker = false
                                }
                                .padding(horizontal = 12.dp, vertical = 7.5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PocketRoleTile(candidate.agent, 18.dp, night)
                            Text(
                                text = candidate.title.ifBlank { candidate.id },
                                fontSize = 12.sp,
                                fontWeight = if (picked) FontWeight.Bold else FontWeight.Normal,
                                color = tokens.colors.inkPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (picked) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.colors.accent, modifier = Modifier.size(15.dp))
                            }
                        }
                    }
                }
            }
        }

        if (plan != null) {
            if (buckets.isEmpty()) {
                GroupInsetSurface(tokens, night) {
                    Text(
                        text = stringResource(R.string.groups_plan_empty),
                        fontSize = 13.sp,
                        color = tokens.colors.inkSecondary,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxListHeight)
                ) {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier.fillMaxWidth(),
                        contentPadding = PaddingValues(end = if (showFastScroller) FastScrollHitWidth else 0.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        itemsIndexed(buckets, key = { _, b -> b.groupName }) { _, bucket ->
                            val rail = groupColorAccent(bucket.colorToken, bucket.groupName, tokens)
                            val isCollapsed = collapsedBuckets[bucket.groupName] == true
                            val isFull = fullyExpandedBuckets[bucket.groupName] == true
                            val visibleItems = when {
                                isCollapsed -> emptyList()
                                isFull || bucket.items.size <= SMART_PLAN_PREVIEW_ROWS -> bucket.items
                                else -> bucket.items.take(SMART_PLAN_PREVIEW_ROWS)
                            }
                            val hiddenCount = if (isCollapsed) 0 else (bucket.items.size - visibleItems.size).coerceAtLeast(0)

                            GroupInsetSurface(tokens, night) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable {
                                            collapsedBuckets[bucket.groupName] = !isCollapsed
                                            if (!isCollapsed) fullyExpandedBuckets[bucket.groupName] = false
                                        }
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                                ) {
                                    Box(Modifier.size(width = 3.dp, height = 16.dp).clip(RoundedCornerShape(2.dp)).background(rail))
                                    Icon(
                                        imageVector = if (isCollapsed) Icons.AutoMirrored.Rounded.KeyboardArrowRight else Icons.Rounded.KeyboardArrowDown,
                                        contentDescription = null,
                                        tint = tokens.colors.inkSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Row(
                                        modifier = Modifier.weight(1f),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = bucket.groupName,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = tokens.colors.inkPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        val isAiBucket = bucket.audience == "ai"
                                        val audColor = if (isAiBucket) tokens.colors.inkSecondary else tokens.colors.live
                                        Text(
                                            text = stringResource(if (isAiBucket) R.string.groups_audience_ai else R.string.groups_audience_human),
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = audColor,
                                            modifier = Modifier
                                                .clip(tokens.shapes.badge)
                                                .background(audColor.copy(alpha = if (night) 0.18f else 0.10f))
                                                .padding(horizontal = 5.5.dp, vertical = 1.dp)
                                        )
                                        if (bucket.isNew) {
                                            Text(
                                                text = stringResource(R.string.groups_new_badge),
                                                fontSize = 9.5.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = tokens.colors.accent,
                                                modifier = Modifier
                                                    .clip(tokens.shapes.badge)
                                                    .background(tokens.colors.accent.copy(alpha = if (night) 0.22f else 0.12f))
                                                    .padding(horizontal = 6.dp, vertical = 1.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${bucket.items.size}",
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = tokens.colors.inkSecondary,
                                        style = TabularNumStyle
                                    )
                                }
                                visibleItems.forEach { item ->
                                    HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        PocketRoleTile(item.agent, 20.dp, night)
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = item.title,
                                                fontSize = 12.5.sp,
                                                color = tokens.colors.inkPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = stringResource(R.string.groups_from_prefix, item.fromName),
                                                fontSize = 10.5.sp,
                                                color = tokens.colors.inkSecondary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                                if (!isCollapsed && (hiddenCount > 0 || (isFull && bucket.items.size > SMART_PLAN_PREVIEW_ROWS))) {
                                    HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { fullyExpandedBuckets[bucket.groupName] = !isFull }
                                            .padding(horizontal = 12.dp, vertical = 7.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center
                                    ) {
                                        Text(
                                            text = if (isFull) stringResource(R.string.deck_fold)
                                            else stringResource(R.string.deck_more_remaining, hiddenCount),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = tokens.colors.accent
                                        )
                                    }
                                }
                            }
                        }
                    }
                    if (showFastScroller) {
                        ListFastScroller(
                            rowCount = buckets.size,
                            description = fastScrollDesc,
                            previewAt = { idx ->
                                buckets.getOrNull(idx)?.let { b ->
                                    FastScrollPreview(
                                        position = "${idx + 1}/${buckets.size}",
                                        title = b.groupName,
                                        detail = "${b.items.size}",
                                    )
                                }
                            },
                            listState = listState,
                            hasHeaderRow = false,
                            night = night,
                            palette = palette,
                            ink = tokens.colors.inkPrimary,
                            secondary = tokens.colors.inkSecondary,
                            accent = tokens.colors.accent,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                }
            }
        }

        if (errorMessage.isNotBlank()) {
            Text(
                text = errorMessage,
                fontSize = 12.sp,
                color = tokens.colors.danger
            )
        }

        // Sticky footer actions always reachable without scrolling
        if (plan != null || directory.canUndo) {
            HorizontalDivider(thickness = 0.5.dp, color = tokens.colors.divider)
        }
        if (plan != null && totalMoves > 0) {
            GroupSheetPrimaryButton(
                label = stringResource(R.string.groups_apply) + " ($totalMoves)",
                enabled = !busy && !stale,
                tokens = tokens,
                night = night,
                modifier = Modifier.fillMaxWidth(),
                onClick = { onApply(plan.getString("planId")) }
            )
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!busy) {
                GroupSheetSecondaryButton(
                    label = stringResource(R.string.groups_retry),
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = onRegenerate
                )
            }
            if (directory.canUndo) {
                GroupSheetSecondaryButton(
                    label = stringResource(R.string.groups_undo),
                    enabled = !busy,
                    tokens = tokens,
                    night = night,
                    modifier = Modifier.weight(1f),
                    onClick = onUndo
                )
            }
        }
    }
}
