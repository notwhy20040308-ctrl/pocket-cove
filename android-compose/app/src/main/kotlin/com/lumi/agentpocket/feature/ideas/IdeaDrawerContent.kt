package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

internal fun ideaTakeText(idea: BacklogModels.IdeaItem): String {
    val title = idea.title.trim()
    val original = idea.originalText?.trim().orEmpty()
    return if (original.isBlank() || original == title) title else "$title\n$original"
}

@Composable
internal fun IdeaDrawerContent(
    project: String,
    projects: Map<String, String>,
    tab: HubDrawerTab,
    sessionId: String,
    preferences: IdeaPanelPreferences,
    material: SidebarMaterial,
    hub: BacklogModels.ProjectHubState,
    query: String,
    searching: Boolean,
    focusSearch: Boolean,
    selected: HubDrawerEntry?,
    onProject: (String) -> Unit,
    onTab: (HubDrawerTab) -> Unit,
    onQuery: (String) -> Unit,
    onSearch: (Boolean) -> Unit,
    onSelect: (HubDrawerEntry?) -> Unit,
    onClose: () -> Unit,
    retry: () -> Unit,
    canInsert: Boolean,
    canCapture: Boolean,
    captureNotice: String?,
    onCaptureFocus: (Boolean) -> Unit,
    onCapture: (String) -> Boolean,
    insert: (String) -> Boolean,
    sessionDocuments: List<SessionDocumentMention> = emptyList(),
    onOpenDocument: ((ReaderSheetRequest.MessageMarkdownDoc) -> Unit)? = null,
    onJumpToSession: ((String) -> Unit)? = null,
) {
    val style = material.style
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val starredHost = LocalStarredDocumentHost.current
    val navController = LocalSessionNavigationController.current
    var notice by remember { mutableStateOf("") }
    var copied by remember(tab, project) { mutableStateOf<HubDrawerEntry?>(null) }
    var feedback by remember { mutableIntStateOf(0) }
    val groups = remember(hub, tab, query) { hub.drawerGroups(tab, query) }

    LaunchedEffect(feedback) {
        if (feedback > 0) {
            delay(1600)
            notice = ""
            copied = null
        }
    }
    fun copy(entry: HubDrawerEntry) {
        if (runCatching { clipboard.setText(AnnotatedString(entry.takeText)) }.isSuccess) {
            copied = entry
        } else notice = ctx.getString(R.string.hub_drawer_copy_failed)
        feedback++
    }
    fun insertEntry(entry: HubDrawerEntry) {
        if (!insert(entry.takeText)) {
            notice = ctx.getString(R.string.hub_drawer_draft_updated_retry)
            feedback++
        }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = style.inset.coerceAtMost(12.dp), vertical = 7.dp)) {
        HubDrawerHeader(
            project,
            projects,
            material,
            tab,
            selected != null,
            onBack = { onSelect(null) },
            onClose = onClose,
            onProject = onProject,
        )
        if (canCapture && tab != HubDrawerTab.Docs) {
            DrawerQuickComposer(
                project = project,
                sessionId = sessionId,
                preferences = preferences,
                material = material,
                notice = captureNotice,
                onFocus = onCaptureFocus,
                onCapture = onCapture,
                modifier = Modifier.fillMaxWidth().padding(top = 5.dp, bottom = 7.dp),
            )
        }
        Row(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                if (tab != HubDrawerTab.Docs) {
                    val section = if (tab == HubDrawerTab.Ideas) BacklogModels.SECTION_IDEAS else BacklogModels.SECTION_ISSUES
                    if (hub.sectionError(section) != null) {
                        Text(
                            stringResource(R.string.hub_drawer_sync_failed_retry),
                            Modifier.clickable(onClick = retry).padding(4.dp),
                            color = style.accent,
                            style = material.caption,
                        )
                    }
                }
                if (selected != null && tab != HubDrawerTab.Docs) {
                    val selectedStatus = if (selected.statusRes != 0) stringResource(selected.statusRes) else selected.status
                    val selectedMeta = listOf(selectedStatus, selected.date.take(10)).filter(String::isNotBlank).joinToString(" · ")
                    Column(
                        Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(selected.title, color = style.ink, style = material.title, fontWeight = FontWeight.Bold)
                        Text(selectedMeta, color = style.muted, style = material.caption)
                        if (selected.summary.isNotBlank()) Text(selected.summary, color = style.ink, style = material.body)
                        Row {
                            TextButton(onClick = { copy(selected) }) {
                                Text(stringResource(if (copied == selected) R.string.common_copied else R.string.common_copy), color = style.accent)
                            }
                            if (canInsert) {
                                TextButton(onClick = { insertEntry(selected) }) {
                                    Text(stringResource(R.string.hub_drawer_insert_draft), color = style.accent)
                                }
                            }
                        }
                    }
                } else {
                    if (searching) {
                        val focus = remember { FocusRequester() }
                        val searchPlaceholder = stringResource(R.string.hub_drawer_search_placeholder)
                        BasicTextField(
                            value = query,
                            onValueChange = onQuery,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).focusRequester(focus),
                            singleLine = true,
                            textStyle = material.body.copy(color = style.ink),
                            cursorBrush = SolidColor(style.accent),
                            decorationBox = { field ->
                                Box(
                                    Modifier.fillMaxWidth().heightIn(min = 34.dp)
                                        .background(style.ink.copy(alpha = .055f), RoundedCornerShape(8.dp))
                                        .padding(horizontal = 9.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (query.isEmpty()) Text(searchPlaceholder, color = style.muted, style = material.body)
                                    field()
                                }
                            },
                        )
                        LaunchedEffect(focusSearch) { if (focusSearch) focus.requestFocus() }
                    }
                    if (tab == HubDrawerTab.Docs) {
                        SideDrawerDocsContent(
                            sessionId = sessionId,
                            sessionDocuments = sessionDocuments,
                            query = query,
                            onOpenDocument = { docReq ->
                                if (onOpenDocument != null) {
                                    onOpenDocument(docReq)
                                } else {
                                    starredHost?.onOpenDocument?.invoke(docReq)
                                }
                                onClose()
                            },
                            onJumpToSession = { targetSessionId ->
                                if (onJumpToSession != null) {
                                    onJumpToSession(targetSessionId)
                                } else {
                                    val jumped = starredHost?.onJumpToSession?.invoke(targetSessionId) == true ||
                                        navController.onOpenSessionById(targetSessionId)
                                    if (jumped) Unit
                                }
                                onClose()
                            },
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                                .padding(top = 4.dp, end = 6.dp),
                        )
                    } else if (groups.isEmpty()) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth().padding(vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            val tabLabel = stringResource(tab.labelRes)
                            val message = when {
                                hub.loading -> stringResource(R.string.hub_drawer_loading)
                                query.isNotBlank() -> stringResource(R.string.hub_drawer_empty_query)
                                else -> stringResource(R.string.hub_drawer_empty_project, tabLabel)
                            }
                            Text(message, color = style.ink, style = material.body)
                            if (!hub.loading && query.isBlank()) {
                                Text(stringResource(R.string.hub_drawer_switch_project_hint), color = style.muted, style = material.caption)
                            }
                        }
                    } else key(project, tab, query.trim()) {
                        val list = if (query.isBlank()) {
                            rememberDrawerListState(preferences, sessionId, project, tab)
                        } else rememberLazyListState()
                        val scope = rememberCoroutineScope()
                        val showTop by remember { derivedStateOf { list.firstVisibleItemIndex >= 3 } }
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 32.dp)) {
                                groups.forEach { group ->
                                    if (group.label.isNotEmpty() || group.labelRes != 0) item {
                                        val groupLabel = if (group.labelRes != 0) stringResource(group.labelRes) else group.label
                                        Text(
                                            groupLabel,
                                            Modifier.padding(top = 6.dp, bottom = 2.dp),
                                            color = style.muted,
                                            style = material.caption.copy(fontSize = 11.sp, lineHeight = 14.sp),
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                    items(group.entries) { entry ->
                                        HubDrawerRecordRow(
                                            entry,
                                            material,
                                            copied == entry,
                                            { onSelect(entry) },
                                            { copy(entry) },
                                            if (canInsert) ({ insertEntry(entry) }) else null,
                                        )
                                        HorizontalDivider(color = style.divider, thickness = .5.dp)
                                    }
                                }
                            }
                            if (showTop) {
                                val skinTokens = LocalUiSkinTokens.current
                                Surface(
                                    onClick = { scope.launch { list.animateScrollToItem(0) } },
                                    modifier = Modifier.align(Alignment.BottomStart).padding(bottom = 4.dp),
                                    shape = skinTokens.shapes.chip,
                                    color = material.readableSurface,
                                    contentColor = style.ink,
                                ) {
                                    Row(Modifier.padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Rounded.KeyboardArrowUp, null, Modifier.size(15.dp))
                                        Text(stringResource(R.string.hub_drawer_top), style = material.caption)
                                    }
                                }
                            }
                        }
                    }
                }
                if (notice.isNotEmpty()) Text(notice, color = style.accent, style = material.caption)
            }
            if (selected == null || tab == HubDrawerTab.Docs) {
                VerticalDivider(color = style.divider, thickness = .5.dp, modifier = Modifier.fillMaxHeight())
                HubDrawerRail(material, tab, searching, onTab) { onSearch(!searching) }
            }
        }
    }
}

@Composable
private fun DrawerQuickComposer(
    project: String,
    sessionId: String,
    preferences: IdeaPanelPreferences,
    material: SidebarMaterial,
    notice: String?,
    onFocus: (Boolean) -> Unit,
    onCapture: (String) -> Boolean,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val style = material.style
    val shape = skinTokens.shapes.input
    var draft by remember(preferences, sessionId, project) {
        mutableStateOf(preferences.captureDraft(sessionId, project))
    }
    var failed by remember(sessionId, project) { mutableStateOf(false) }

    fun changeDraft(value: String) {
        draft = value
        failed = false
        preferences.saveCaptureDraft(sessionId, project, value)
    }
    fun submit() {
        val title = draft.trim()
        if (title.isEmpty()) return
        if (onCapture(title)) changeDraft("") else failed = true
    }

    val enabled = draft.isNotBlank()
    val fieldStyle = material.body.copy(color = style.ink, fontSize = 14.sp, lineHeight = 19.sp)
    val draftDesc = stringResource(R.string.hub_quick_note_cd_draft)
    val placeholderText = stringResource(R.string.hub_quick_note_placeholder)
    val saveDesc = stringResource(R.string.hub_quick_note_cd_save)
    Column(modifier) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).background(style.ink.copy(alpha = .055f), shape)
                .border(.5.dp, style.divider, shape).padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BasicTextField(
                value = draft,
                onValueChange = ::changeDraft,
                minLines = 2,
                maxLines = 4,
                modifier = Modifier.weight(1f).onFocusChanged { onFocus(it.isFocused) }
                    .semantics { contentDescription = draftDesc },
                textStyle = fieldStyle,
                cursorBrush = SolidColor(style.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { submit() }),
                decorationBox = { field ->
                    Box(Modifier.fillMaxWidth()) {
                        if (draft.isEmpty()) Text(placeholderText, color = style.muted, style = fieldStyle)
                        field()
                    }
                },
            )
            Box(
                Modifier.size(40.dp).clip(CircleShape)
                    .background(if (enabled) style.accent else style.ink.copy(alpha = .06f))
                    .semantics { contentDescription = saveDesc }
                    .clickable(enabled = enabled, role = Role.Button, onClick = ::submit),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    null,
                    Modifier.size(19.dp),
                    tint = if (enabled) material.onAccent else style.muted.copy(alpha = .45f),
                )
            }
        }
        val feedback = if (failed) stringResource(R.string.hub_quick_note_save_failed) else notice
        if (feedback != null) {
            Text(
                feedback,
                Modifier.padding(top = 3.dp),
                color = style.accent,
                style = material.caption,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun rememberDrawerListState(
    preferences: IdeaPanelPreferences,
    sessionId: String,
    project: String,
    tab: HubDrawerTab,
): LazyListState {
    val saved = remember(preferences, sessionId, project, tab) {
        preferences.scrollPosition(sessionId, project, tab)
    }
    val list = rememberLazyListState(saved.index, saved.offset)
    var restoring by remember(list) { mutableStateOf(saved != HubDrawerScrollPosition()) }
    fun position() = HubDrawerScrollPosition(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset)
    fun save(value: HubDrawerScrollPosition) = preferences.saveScrollPosition(sessionId, project, tab, value)

    LaunchedEffect(list) {
        if (restoring) {
            // Wait for delayed cache rows. A new gesture takes precedence over the saved read position.
            snapshotFlow { list.layoutInfo.totalItemsCount > saved.index || list.isScrollInProgress }.first { it }
            if (!list.isScrollInProgress && position() != saved) list.scrollToItem(saved.index, saved.offset)
            restoring = false
        }
        snapshotFlow {
            if (!list.isScrollInProgress && list.layoutInfo.totalItemsCount > 0) position() else null
        }.filterNotNull().collect { save(it) }
    }
    DisposableEffect(list) {
        onDispose {
            if (!restoring && list.layoutInfo.totalItemsCount > 0) save(position())
        }
    }
    return list
}

@Composable
internal fun IdeaCopyIcon(tint: Color, iconSize: Dp = 18.dp) {
    Canvas(Modifier.size(iconSize)) {
        val line = Stroke(1.4.dp.toPx())
        val w = size.width
        drawRoundRect(
            tint,
            Offset(w * .32f, w * .32f),
            Size(w * .55f, w * .58f),
            CornerRadius(2.dp.toPx()),
            style = line,
        )
        drawLine(tint, Offset(w * .15f, w * .67f), Offset(w * .15f, w * .14f), line.width)
        drawLine(tint, Offset(w * .15f, w * .14f), Offset(w * .67f, w * .14f), line.width)
    }
}
