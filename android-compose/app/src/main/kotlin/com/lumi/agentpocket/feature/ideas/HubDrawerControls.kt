package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun HubDrawerHeader(
    project: String,
    projects: Map<String, String>,
    material: SidebarMaterial,
    tab: HubDrawerTab,
    hasDetail: Boolean,
    onBack: () -> Unit,
    onClose: () -> Unit,
    onProject: (String) -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val style = material.style
    val shape = if (skinTokens.capabilities.floatingChrome) RoundedCornerShape(12.dp) else skinTokens.shapes.badge
    val inlay = style.ink.copy(alpha = .07f)
    val inlayInk = sidebarReadableColor(style.ink, inlay.compositeOver(material.readableSurface))
    var choosing by remember { mutableStateOf(false) }
    val tabLabel = stringResource(tab.labelRes)
    val switchProjectLabel = stringResource(R.string.hub_drawer_cd_switch_project)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (hasDetail) {
            HubDrawerIconButton(stringResource(R.string.hub_drawer_cd_back_list, tabLabel), onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.size(19.dp), tint = style.ink)
            }
        }
        Box(Modifier.weight(1f).padding(end = 5.dp)) {
            Row(
                Modifier.heightIn(min = 32.dp).clip(shape).background(inlay)
                    .clickable(role = Role.Button, onClickLabel = switchProjectLabel) { choosing = true }
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(projects[project] ?: drawerProjectDisplayName(project, project), Modifier.weight(1f, fill = false), color = inlayInk,
                    style = material.title.copy(fontSize = 16.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp), tint = style.ink)
            }
            AdaptiveDropdownMenu(
                expanded = choosing,
                onDismissRequest = { choosing = false },
                night = material.night,
                palette = material.palette,
            ) {
                projects.forEach { (key, label) ->
                    AdaptiveDropdownMenuItem(if (key == project) "✓ $label" else label, {
                        choosing = false
                        onProject(key)
                    })
                }
            }
        }
        HubDrawerIconButton(stringResource(R.string.hub_drawer_cd_close), onClose) {
            Icon(Icons.Rounded.Close, null, Modifier.size(19.dp), tint = style.ink)
        }
    }
}

@Composable
internal fun HubDrawerRail(
    material: SidebarMaterial, tab: HubDrawerTab, searching: Boolean,
    onTab: (HubDrawerTab) -> Unit, onSearch: () -> Unit
) {
    val skinTokens = LocalUiSkinTokens.current
    val style = material.style
    val shape = if (skinTokens.capabilities.floatingChrome) RoundedCornerShape(12.dp) else skinTokens.shapes.chip
    val selectedFill = style.accent.copy(alpha = .16f)
    val selectedInk = sidebarReadableColor(style.ink, selectedFill.compositeOver(material.readableSurface))
    BoxWithConstraints(Modifier.width(44.dp).fillMaxHeight()) {
        val gap = if (maxHeight >= 146.dp) 5.dp else 2.dp
        val cellHeight = ((maxHeight - gap * 2 - 4.dp) / 3).coerceIn(0.dp, 46.dp)
        val stackLabel = cellHeight >= 38.dp
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = 4.dp),
            verticalArrangement = Arrangement.spacedBy(gap),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
                HubDrawerTab.entries.forEach { option ->
                    val selected = option == tab
                    val label = stringResource(option.labelRes)
                    Box(
                        Modifier.width(40.dp).height(cellHeight).clip(shape)
                            .background(if (selected) selectedFill else Color.Transparent)
                            .semantics { contentDescription = label }
                            .selectable(selected, role = Role.Tab, onClick = { onTab(option) }),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = if (stackLabel && label.length <= 2) label.toList().joinToString("\n") else label,
                            color = if (selected) selectedInk else style.ink,
                            style = material.action.copy(
                                fontSize = if (label.length > 3) 10.sp else 12.sp,
                                lineHeight = if (label.length > 3) 13.sp else 15.sp
                            ),
                            maxLines = if (stackLabel && label.length <= 2) 2 else 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                        )
                    }
                }
            }
            val searchDesc = stringResource(if (searching) R.string.hub_drawer_cd_close_search else R.string.hub_drawer_cd_search)
            Box(
                Modifier.width(40.dp).height(cellHeight.coerceAtMost(40.dp)).clip(shape)
                    .background(if (searching) selectedFill else Color.Transparent)
                    .semantics { contentDescription = searchDesc }
                    .toggleable(value = searching, role = Role.Button, onValueChange = { onSearch() }),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Rounded.Search, null, Modifier.size(19.dp), tint = if (searching) selectedInk else style.ink)
            }
        }
    }
}

@Composable
private fun HubDrawerIconButton(label: String, onClick: () -> Unit, size: androidx.compose.ui.unit.Dp = 36.dp,
                                content: @Composable () -> Unit) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(9.dp))
            .semantics { contentDescription = label }.clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
internal fun HubDrawerRecordRow(
    entry: HubDrawerEntry,
    material: SidebarMaterial,
    copied: Boolean,
    onSelect: () -> Unit,
    onCopy: () -> Unit,
    onInsert: (() -> Unit)?
) {
    val style = material.style
    val statusText = if (entry.statusRes != 0) stringResource(entry.statusRes) else entry.status
    val itemRef = entry.id.ifBlank { entry.title }
    Row(Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(entry.title, color = style.ink, style = material.body.copy(fontSize = 13.5.sp, lineHeight = 17.sp),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            val emphasized = entry.statusRes == R.string.hub_status_pending_acceptance || entry.status == BacklogModels.PENDING_ACCEPTANCE_LABEL
            val fill = (if (emphasized) style.accent else style.ink).copy(alpha = .1f)
            val ink = sidebarReadableColor(
                if (emphasized) style.accent else style.muted, fill.compositeOver(material.readableSurface)
            )
            Text(statusText, Modifier.background(fill, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = ink, style = material.caption.copy(fontSize = 10.sp, lineHeight = 13.sp), maxLines = 1)
        }
        HubDrawerIconButton(
            label = stringResource(if (copied) R.string.hub_drawer_cd_copied_item else R.string.hub_drawer_cd_copy_item, itemRef),
            onClick = onCopy,
            size = 32.dp
        ) {
            if (copied) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = style.accent)
            else IdeaCopyIcon(style.ink, 16.dp)
        }
        if (onInsert != null) HubDrawerIconButton(stringResource(R.string.hub_drawer_cd_insert_item, itemRef), onInsert, 32.dp) {
            DraftInsertIcon(style.ink)
        }
    }
}

@Composable
private fun DraftInsertIcon(ink: Color) {
    Canvas(Modifier.size(16.dp)) {
        val w = size.width
        val stroke = 1.4.dp.toPx()
        drawLine(ink, Offset(w * .1f, w * .5f), Offset(w * .64f, w * .5f), stroke)
        drawLine(ink, Offset(w * .4f, w * .27f), Offset(w * .64f, w * .5f), stroke)
        drawLine(ink, Offset(w * .4f, w * .73f), Offset(w * .64f, w * .5f), stroke)
        drawLine(ink, Offset(w * .84f, w * .15f), Offset(w * .84f, w * .85f), stroke)
    }
}
