package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    onProject: (String) -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val style = material.style
    val shape = skinTokens.shapes.input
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
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    projects[project] ?: drawerProjectDisplayName(project, project),
                    Modifier.weight(1f, fill = false),
                    color = inlayInk,
                    style = material.title.copy(fontSize = 16.sp, lineHeight = 20.sp),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Rounded.ArrowDropDown, null, Modifier.size(18.dp), tint = style.ink)
            }
            AdaptiveDropdownMenu(
                expanded = choosing,
                onDismissRequest = { choosing = false },
                night = material.night,
                palette = material.palette,
            ) {
                projects.forEach { (key, label) ->
                    AdaptiveDropdownMenuItem(
                        if (key == project) "✓ $label" else label,
                        {
                            choosing = false
                            onProject(key)
                        },
                    )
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
    material: SidebarMaterial,
    tab: HubDrawerTab,
    searching: Boolean,
    onTab: (HubDrawerTab) -> Unit,
    onSearch: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val style = material.style
    val shape = skinTokens.shapes.input
    val selectedFill = style.accent.copy(alpha = .16f)
    val selectedInk = sidebarReadableColor(style.accent, selectedFill.compositeOver(material.readableSurface))
    val idleInk = style.ink.copy(alpha = 0.78f)
    BoxWithConstraints(Modifier.width(44.dp).fillMaxHeight()) {
        val itemCount = HubDrawerTab.entries.size + 1
        val gap = if (maxHeight >= 196.dp) 6.dp else 3.dp
        val cellHeight = ((maxHeight - gap * (itemCount - 1) - 8.dp) / itemCount).coerceIn(0.dp, 40.dp)
        Column(
            modifier = Modifier
                .fillMaxHeight()
                .align(Alignment.Center)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                modifier = Modifier.selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(gap),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                HubDrawerTab.entries.forEach { option ->
                    val selected = option == tab
                    val label = stringResource(option.labelRes)
                    val isDocs = option == HubDrawerTab.Docs
                    val cellBg = when {
                        selected && isDocs -> skinTokens.colors.softTint(skinTokens.colors.warn, strong = true)
                        selected -> selectedFill
                        else -> Color.Transparent
                    }
                    val iconTint = when {
                        selected && isDocs -> skinTokens.colors.warn
                        selected -> selectedInk
                        else -> idleInk
                    }
                    Box(
                        modifier = Modifier
                            .width(38.dp)
                            .height(cellHeight)
                            .clip(shape)
                            .background(cellBg)
                            .semantics { contentDescription = label }
                            .selectable(selected, role = Role.Tab, onClick = { onTab(option) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        when (option) {
                            HubDrawerTab.Issues -> HubIssuesVectorIcon(
                                tint = iconTint,
                                modifier = Modifier.size(18.dp),
                            )
                            HubDrawerTab.Ideas -> HubIdeasVectorIcon(
                                tint = iconTint,
                                modifier = Modifier.size(18.dp),
                            )
                            HubDrawerTab.Docs -> StarBookmarkVectorIcon(
                                filled = selected,
                                tint = iconTint,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
            val searchDesc = stringResource(if (searching) R.string.hub_drawer_cd_close_search else R.string.hub_drawer_cd_search)
            Box(
                modifier = Modifier
                    .width(38.dp)
                    .height(cellHeight.coerceAtMost(38.dp))
                    .clip(shape)
                    .background(if (searching) selectedFill else Color.Transparent)
                    .semantics { contentDescription = searchDesc }
                    .toggleable(value = searching, role = Role.Button, onValueChange = { onSearch() }),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    modifier = Modifier.size(18.5.dp),
                    tint = if (searching) selectedInk else idleInk,
                )
            }
        }
    }
}

@Composable
private fun HubIssuesVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.5.dp.toPx()
        val inset = size.width * 0.14f
        val boxSide = size.width - inset * 2f
        val radius = 3.2.dp.toPx()
        drawRoundRect(
            color = tint,
            topLeft = Offset(inset, inset),
            size = Size(boxSide, boxSide),
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        val check = Path().apply {
            moveTo(size.width * 0.30f, size.height * 0.51f)
            lineTo(size.width * 0.44f, size.height * 0.65f)
            lineTo(size.width * 0.71f, size.height * 0.36f)
        }
        drawPath(
            path = check,
            color = tint,
            style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun HubIdeasVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.45.dp.toPx()
        val cx = size.width * 0.5f
        val bulbR = size.width * 0.27f
        val bulbCy = size.height * 0.39f
        drawCircle(
            color = tint,
            radius = bulbR,
            center = Offset(cx, bulbCy),
            style = Stroke(width = sw),
        )
        val baseY1 = size.height * 0.73f
        val baseY2 = size.height * 0.85f
        drawLine(
            color = tint,
            start = Offset(cx - bulbR * 0.56f, baseY1),
            end = Offset(cx + bulbR * 0.56f, baseY1),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = tint,
            start = Offset(cx - bulbR * 0.36f, baseY2),
            end = Offset(cx + bulbR * 0.36f, baseY2),
            strokeWidth = sw,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun HubDrawerIconButton(
    label: String,
    onClick: () -> Unit,
    size: Dp = 36.dp,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(9.dp))
            .semantics { contentDescription = label }.clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { content() }
}

@Composable
internal fun HubDrawerRecordRow(
    entry: HubDrawerEntry,
    material: SidebarMaterial,
    copied: Boolean,
    onSelect: () -> Unit,
    onCopy: () -> Unit,
    onInsert: (() -> Unit)?,
) {
    val style = material.style
    val statusText = if (entry.statusRes != 0) stringResource(entry.statusRes) else entry.status
    val itemRef = entry.id.ifBlank { entry.title }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                entry.title,
                color = style.ink,
                style = material.body.copy(fontSize = 13.5.sp, lineHeight = 17.sp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val emphasized = entry.statusRes == R.string.hub_status_pending_acceptance || entry.status == BacklogModels.PENDING_ACCEPTANCE_LABEL
            val fill = (if (emphasized) style.accent else style.ink).copy(alpha = .1f)
            val ink = sidebarReadableColor(
                if (emphasized) style.accent else style.muted,
                fill.compositeOver(material.readableSurface),
            )
            Text(
                statusText,
                Modifier.background(fill, RoundedCornerShape(4.dp)).padding(horizontal = 4.dp),
                color = ink,
                style = material.caption.copy(fontSize = 10.sp, lineHeight = 13.sp),
                maxLines = 1,
            )
        }
        HubDrawerIconButton(
            label = stringResource(if (copied) R.string.hub_drawer_cd_copied_item else R.string.hub_drawer_cd_copy_item, itemRef),
            onClick = onCopy,
            size = 32.dp,
        ) {
            if (copied) Icon(Icons.Rounded.Check, null, Modifier.size(16.dp), tint = style.accent)
            else IdeaCopyIcon(style.ink, 16.dp)
        }
        if (onInsert != null) {
            HubDrawerIconButton(stringResource(R.string.hub_drawer_cd_insert_item, itemRef), onInsert, 32.dp) {
                DraftInsertIcon(style.ink)
            }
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
