package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalSessionNavigationController
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetPreset
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ChatSessionDocsSheetHost(
    state: ChatProjection,
    session: SessionProjection,
    continuity: ChatContinuity,
) {
    var mountedSessionId by remember { mutableStateOf(session.id) }
    LaunchedEffect(session.id) {
        if (mountedSessionId != session.id) {
            mountedSessionId = session.id
            continuity.showSessionDocsSheet.value = false
        }
    }
    if (!continuity.showSessionDocsSheet.value) return

    val projectIdeas = LocalProjectIdeas.current
    val starredHost = LocalStarredDocumentHost.current
    val sessionNav = LocalSessionNavigationController.current
    val sessionTitle = localizedChatTopBarTitle(session)
    val projectKey = remember(projectIdeas, session.projectId, session.projectName) {
        projectIdeas?.key(session.projectId, session.projectName) ?: session.projectId
    }
    val sessionDocuments = remember(session.id, sessionTitle, projectKey, state.mapData.turns) {
        collectSessionDocumentMentions(
            sessionId = session.id,
            sessionTitle = sessionTitle,
            projectKey = projectKey,
            turns = state.mapData.turns,
        )
    }
    LaunchedEffect(starredHost, session.id, sessionDocuments) {
        if (starredHost != null && sessionDocuments.isNotEmpty()) {
            starredHost.store.observeMentions(sessionDocuments)
        }
    }

    ChatSessionDocsSheet(
        sessionId = session.id,
        sessionDocuments = sessionDocuments,
        onOpenDocument = { docReq ->
            continuity.showSessionDocsSheet.value = false
            continuity.openedReaderRequest.value = docReq
        },
        onJumpToSession = { targetSessionId ->
            continuity.showSessionDocsSheet.value = false
            if (targetSessionId != session.id) {
                val handled = starredHost?.onJumpToSession?.invoke(targetSessionId) == true
                if (!handled) {
                    sessionNav.onOpenSessionById(targetSessionId)
                }
            }
        },
        onDismiss = { continuity.showSessionDocsSheet.value = false },
    )
}

@Composable
internal fun ChatSessionDocsSheet(
    sessionId: String,
    sessionDocuments: List<SessionDocumentMention>,
    onOpenDocument: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    onJumpToSession: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val starredHost = LocalStarredDocumentHost.current
    val allStarred = starredHost?.store?.records?.value.orEmpty()
    var query by remember(sessionId) { mutableStateOf("") }

    val sessionDocCount = remember(sessionDocuments, allStarred, sessionId) {
        val keys = HashSet<String>(sessionDocuments.size + allStarred.size)
        sessionDocuments.forEach { keys.add(it.docKey) }
        allStarred.forEach { rec ->
            if (rec.roleOf(sessionId) != StarredDocumentRole.NONE) keys.add(rec.docKey)
        }
        keys.size
    }

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = skinTokens.shapes.sheetTopCorner,
            contentColor = skinTokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            preset = UiSheetPreset.DENSE_READER,
            windowBlur = surfaceProvider.supportsLiveBackdrop,
        ),
        tokens = skinTokens,
        provider = surfaceProvider,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                EdgeDocsPageIcon(
                    tint = skinTokens.colors.accent,
                    sizeDp = 18.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_session_docs_sheet_title),
                            fontSize = 16.sp,
                            lineHeight = 20.sp,
                            fontFamily = skinTokens.typography.titleFont,
                            fontWeight = FontWeight.Bold,
                            color = skinTokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (sessionDocCount > 0) {
                            val countMod = with(surfaceProvider) {
                                Modifier.tintedBadgeSurface(
                                    tokens = skinTokens,
                                    tone = skinTokens.colors.accent,
                                    selected = false,
                                    shape = skinTokens.shapes.badge,
                                )
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = countMod.padding(horizontal = 7.dp, vertical = 1.5.dp),
                            ) {
                                Text(
                                    text = sessionDocCount.toString(),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = skinTokens.colors.accent,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                    Text(
                        text = stringResource(R.string.chat_session_docs_sheet_subtitle),
                        fontSize = 11.5.sp,
                        lineHeight = 15.sp,
                        fontFamily = skinTokens.typography.metaFont,
                        color = skinTokens.colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                )
            }

            // Compact single-component filter bar
            val searchPlaceholder = stringResource(R.string.chat_session_docs_search_placeholder)
            val clearSearchDesc = stringResource(R.string.chat_session_docs_search_clear)
            val searchMod = with(surfaceProvider) {
                Modifier
                    .fillMaxWidth()
                    .codeBlockSurface(tokens = skinTokens, shape = skinTokens.shapes.input)
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = searchMod
                    .heightIn(min = 36.dp)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (query.isEmpty()) {
                        Text(
                            text = searchPlaceholder,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            fontFamily = skinTokens.typography.bodyFont,
                            color = skinTokens.colors.inkSecondary.copy(alpha = 0.72f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = skinTokens.colors.inkPrimary,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            fontFamily = skinTokens.typography.bodyFont,
                        ),
                        cursorBrush = SolidColor(skinTokens.colors.accent),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (query.isNotEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(24.dp)
                            .semantics { contentDescription = clearSearchDesc }
                            .clickable(role = Role.Button) { query = "" },
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = null,
                            tint = skinTokens.colors.inkSecondary,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }

            surfaceProvider.ChromeDivider(skinTokens)

            SideDrawerDocsContent(
                sessionId = sessionId,
                sessionDocuments = sessionDocuments,
                query = query,
                onOpenDocument = onOpenDocument,
                onJumpToSession = onJumpToSession,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 460.dp),
            )
        }
    }
}
