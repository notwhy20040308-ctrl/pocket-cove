package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun GlassHomeSearchBar(
    query: String,
    loading: Boolean,
    night: Boolean,
    tokens: AdaptiveSheetTokens,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    focusOnOpen: Boolean = true,
    onFocusRequested: () -> Unit = {}
) {
    val focusRequester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(focusOnOpen) {
        if (focusOnOpen) {
            focusRequester.requestFocus()
            onFocusRequested()
        }
    }
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val inkMain = skinTokens.inkPrimary
    val inkSub = skinTokens.inkSecondary
    val accent = skinTokens.accent
    val searchDesc = stringResource(R.string.home_cd_search_sessions)
    val clearDesc = stringResource(R.string.home_search_clear_desc)
    val closeDesc = stringResource(R.string.home_search_close_desc)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            textStyle = TextStyle(color = inkMain, fontSize = 13.5.sp),
            cursorBrush = SolidColor(accent),
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 38.dp)
                .focusRequester(focusRequester)
                .let { mod ->
                    with(surfaceProvider) {
                        mod.floatingOverlaySurface(
                            tokens = skinTokens,
                            tint = Color.Unspecified,
                            shape = skinTokens.chipShape,
                        )
                    }
                }
                .semantics { contentDescription = searchDesc },
            decorationBox = { inner ->
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = inkSub,
                        modifier = Modifier.size(16.dp)
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.home_search_sessions_placeholder),
                                color = inkSub.copy(alpha = 0.78f),
                                fontSize = 12.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        inner()
                    }
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp,
                            color = accent
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(CircleShape)
                                .semantics { contentDescription = clearDesc }
                                .clickable(role = Role.Button) { onQueryChange("") }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = inkSub,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        )
        WorkbenchOrbButton(
            desc = closeDesc,
            night = night,
            paper = !skinTokens.floatingChrome,
            onClick = onClose
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = inkSub,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

@Composable
internal fun GlassLoadMoreSessionsFooter(
    loadedCount: Int,
    totalCount: Int,
    loading: Boolean,
    night: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier
) {
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val inkMain = skinTokens.inkPrimary
    val inkSub = skinTokens.inkSecondary
    val accent = skinTokens.accent
    val effectiveTotal = maxOf(totalCount, loadedCount)
    val loadMoreDesc = stringResource(R.string.home_load_more_sessions)

    Row(
        modifier = modifier
            .fillMaxWidth()
            .let { mod ->
                with(surfaceProvider) {
                    mod.controlPillSurface(
                        tokens = skinTokens,
                        shape = skinTokens.chipShape,
                        active = false,
                        tint = accent,
                    )
                }
            }
            .semantics { contentDescription = loadMoreDesc }
            .clickable(enabled = !loading, role = Role.Button, onClick = onLoadMore)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(14.dp),
                strokeWidth = 1.8.dp,
                color = accent
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_loading_more_sessions),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain
            )
        } else {
            Text(
                text = stringResource(R.string.home_load_more_sessions),
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
            if (effectiveTotal > loadedCount) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_sessions_shown_progress, loadedCount, effectiveTotal),
                    fontSize = 11.sp,
                    color = inkSub,
                    style = TabularNumStyle
                )
            }
        }
    }
}
