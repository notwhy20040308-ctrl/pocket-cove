package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun GroupsDeckBodyItems(
    snapshot: DeckSnapshot,
    directory: GroupDirectory,
    deck: DeckActions,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    chrome: DeckChromeTokens,
    aiDrawerOpen: Boolean,
    onToggleAiDrawer: () -> Unit,
    inboxOpen: Boolean,
    onToggleInbox: () -> Unit,
    showAllInbox: Boolean,
    onToggleShowAllInbox: () -> Unit,
    defaultExpandRunning: Boolean,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    val liveDotColor = chrome.liveDotColor
    val liveInkColor = chrome.liveInkColor
    val dividerThickness = chrome.dividerThickness
    val dividerColor = chrome.dividerColor
    val runningSessions = snapshot.runningSessions
    val pins = snapshot.pins
    val humanGroups = snapshot.humanGroups
    val aiGroups = snapshot.aiGroups
    val aiTotalSessions = snapshot.aiTotalSessions
    val aiRunningCount = snapshot.aiRunningCount
    val inbox = snapshot.inbox
    val inboxRunningCount = snapshot.inboxRunningCount
    val byGroup = snapshot.byGroup
    val groupNames = snapshot.groupNames

    var hasRenderedAbove = false
    if (runningSessions.isNotEmpty()) {
        QuickDiscoveryFolio(
            key = if (defaultExpandRunning) "quick_running_full" else "quick_running",
            title = stringResource(R.string.deck_active),
            rows = runningSessions,
            railColor = liveDotColor,
            countTint = liveInkColor,
            showLiveDot = true,
            showPinIcon = false,
            defaultExpanded = defaultExpandRunning,
            directory = directory,
            groupNames = groupNames,
            night = night,
            palette = palette,
            tokens = tokens,
            colors = colors,
            dividerThickness = dividerThickness,
            dividerColor = dividerColor,
            open = open,
            archiveSession = archiveSession
        )
        hasRenderedAbove = true
    }
    if (pins.isNotEmpty()) {
        if (hasRenderedAbove) {
            HorizontalDivider(thickness = dividerThickness, color = dividerColor, modifier = Modifier.padding(horizontal = 12.dp))
        }
        QuickDiscoveryFolio(
            key = if (defaultExpandRunning) "quick_pins_full" else "quick_pins",
            title = stringResource(R.string.groups_pinned_section),
            rows = pins,
            railColor = skinTokens.colors.accent,
            countTint = tokens.colors.inkSecondary,
            showLiveDot = false,
            showPinIcon = true,
            defaultExpanded = false,
            directory = directory,
            groupNames = groupNames,
            night = night,
            palette = palette,
            tokens = tokens,
            colors = colors,
            dividerThickness = dividerThickness,
            dividerColor = dividerColor,
            open = open,
            archiveSession = archiveSession
        )
        hasRenderedAbove = true
    }

    humanGroups.forEachIndexed { idx, group ->
        if (idx > 0 || hasRenderedAbove) {
            HorizontalDivider(
                thickness = dividerThickness,
                color = dividerColor,
                modifier = Modifier.padding(horizontal = 12.dp)
            )
        }
        key(group.id) {
            FolioSection(
                group = group,
                rows = byGroup[group.id].orEmpty(),
                deck = deck,
                night = night,
                palette = palette,
                tokens = tokens,
                colors = colors,
                dividerThickness = dividerThickness,
                dividerColor = dividerColor,
                open = open,
                archiveSession = archiveSession
            )
        }
    }

    if (aiGroups.isNotEmpty()) {
        if (humanGroups.isNotEmpty() || hasRenderedAbove) {
            HorizontalDivider(
                thickness = dividerThickness,
                color = dividerColor,
                modifier = Modifier.padding(horizontal = if (floatingChrome) 12.dp else 0.dp)
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleAiDrawer)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(
                text = stringResource(R.string.groups_ai_background_section),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkSecondary
            )
            Text(
                text = stringResource(R.string.groups_ai_background_summary, aiGroups.size, aiTotalSessions),
                fontSize = 11.sp,
                color = tokens.colors.inkSecondary.copy(alpha = 0.8f),
                style = TabularNumStyle
            )
            if (aiRunningCount > 0) {
                Box(Modifier.size(5.5.dp).clip(CircleShape).background(liveDotColor))
                Text(
                    text = "$aiRunningCount",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = liveInkColor,
                    style = TabularNumStyle
                )
            }
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = if (aiDrawerOpen) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (aiDrawerOpen) {
            aiGroups.forEach { group ->
                HorizontalDivider(
                    thickness = dividerThickness,
                    color = dividerColor,
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
                key(group.id) {
                    FolioSection(
                        group = group,
                        rows = byGroup[group.id].orEmpty(),
                        deck = deck,
                        night = night,
                        palette = palette,
                        tokens = tokens,
                        colors = colors,
                        dividerThickness = dividerThickness,
                        dividerColor = dividerColor,
                        open = open,
                        archiveSession = archiveSession
                    )
                }
            }
        }
    }

    if (inbox.isNotEmpty()) {
        HorizontalDivider(
            thickness = dividerThickness,
            color = dividerColor,
            modifier = Modifier.padding(horizontal = if (floatingChrome) 12.dp else 0.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleInbox)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Text(
                text = "${stringResource(R.string.deck_inbox)} · ${inbox.size}",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = tokens.colors.inkSecondary,
                style = TabularNumStyle
            )
            if (inboxRunningCount > 0) {
                Box(Modifier.size(5.5.dp).clip(CircleShape).background(liveDotColor))
                Text(
                    text = "$inboxRunningCount",
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = liveInkColor,
                    style = TabularNumStyle
                )
            }
            Spacer(Modifier.weight(1f))
            Icon(
                imageVector = if (inboxOpen) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (inboxOpen) {
            val visibleInbox = if (showAllInbox) inbox else inbox.take(4)
            visibleInbox.forEachIndexed { idx, row ->
                if (idx > 0) {
                    HorizontalDivider(
                        thickness = dividerThickness,
                        color = dividerColor,
                        modifier = Modifier.padding(start = if (floatingChrome) 50.dp else 12.dp, end = 14.dp)
                    )
                }
                DeckSessionRow(
                    row = row,
                    facts = directory.members[row.id],
                    tagBadge = null,
                    indent = false,
                    lead = false,
                    night = night,
                    palette = palette,
                    tokens = tokens,
                    colors = colors,
                    open = open,
                    archiveSession = archiveSession
                )
            }
            if (inbox.size > 4) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                    horizontalArrangement = Arrangement.Start,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onToggleShowAllInbox) {
                        Text(
                            text = stringResource(if (showAllInbox) R.string.deck_fold else R.string.deck_more_remaining, inbox.size - 4),
                            fontSize = 11.5.sp,
                            color = tokens.colors.accent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickDiscoveryFolio(
    key: String,
    title: String,
    rows: List<SessionProjection>,
    railColor: Color,
    countTint: Color,
    showLiveDot: Boolean,
    showPinIcon: Boolean,
    defaultExpanded: Boolean,
    directory: GroupDirectory,
    groupNames: Map<String, String>,
    night: Boolean,
    palette: String,
    tokens: UiSkinTokens,
    colors: HomeSessionsTabBarColors,
    dividerThickness: Dp,
    dividerColor: Color,
    open: (SessionProjection) -> Unit,
    archiveSession: (SessionProjection) -> Unit,
) {
    val skinTokens = tokens
    val floatingChrome = skinTokens.capabilities.floatingChrome
    var expanded by rememberSaveable(key) { mutableStateOf(defaultExpanded) }
    var showAll by rememberSaveable("${key}_all") { mutableStateOf(false) }

    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(horizontal = 13.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            Box(
                Modifier
                    .size(width = 3.5.dp, height = 22.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(railColor)
            )
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (showPinIcon) {
                    SessionPinIcon(railColor, description = null, size = 11.5.dp)
                }
                Text(
                    text = title,
                    color = tokens.colors.inkPrimary,
                    fontSize = 13.5.sp,
                    fontFamily = skinTokens.typography.titleFont,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (showLiveDot) {
                Box(Modifier.size(5.5.dp).clip(CircleShape).background(railColor))
            }
            Text(
                text = rows.size.toString(),
                color = countTint,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                fontWeight = if (showLiveDot) FontWeight.Bold else FontWeight.Medium,
                style = TabularNumStyle
            )
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(18.dp)
            )
        }
        if (expanded) {
            val visible = if (showAll || rows.size <= 5) rows else rows.take(5)
            visible.forEach { row ->
                HorizontalDivider(
                    thickness = dividerThickness,
                    color = dividerColor,
                    modifier = Modifier.padding(start = if (floatingChrome) 48.dp else 14.dp, end = 14.dp)
                )
                DeckSessionRow(
                    row = row,
                    facts = directory.members[row.id],
                    tagBadge = groupNames[directory.assignments[row.id]],
                    indent = false,
                    lead = false,
                    night = night,
                    palette = palette,
                    tokens = tokens,
                    colors = colors,
                    open = open,
                    archiveSession = archiveSession
                )
            }
            if (rows.size > 5) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showAll = !showAll }
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (showAll) stringResource(R.string.deck_fold)
                        else stringResource(R.string.deck_more_remaining, rows.size - 5),
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.colors.accent
                    )
                }
            }
        }
    }
}
