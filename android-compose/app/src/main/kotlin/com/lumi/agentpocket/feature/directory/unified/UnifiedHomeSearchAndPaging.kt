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
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun UnifiedHomeSearchBar(
    query: String,
    loading: Boolean,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    focusOnOpen: Boolean = true,
    onFocusRequested: () -> Unit = {},
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val focusRequester = remember { FocusRequester() }
    val focus = LocalFocusManager.current
    LaunchedEffect(focusOnOpen) {
        if (focusOnOpen) {
            focusRequester.requestFocus()
            onFocusRequested()
        }
    }
    val searchDesc = stringResource(R.string.home_cd_search_sessions)
    val clearDesc = stringResource(R.string.home_search_clear_desc)
    val closeDesc = stringResource(R.string.home_search_close_desc)
    val horizontalPad = if (tokens.capabilities.floatingChrome) 12.dp else 14.dp

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPad)
            .padding(bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val inputModifier = with(provider) {
            Modifier
                .weight(1f)
                .heightIn(min = 38.dp)
                .focusRequester(focusRequester)
                .inputFieldSurface(tokens = tokens, focused = query.isNotEmpty())
                .semantics { contentDescription = searchDesc }
        }
        BasicTextField(
            value = query,
            onValueChange = onQueryChange,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
            textStyle = TextStyle(
                color = tokens.colors.inkPrimary,
                fontSize = 13.5.sp,
                fontFamily = tokens.typography.bodyFont,
            ),
            cursorBrush = SolidColor(tokens.colors.accent),
            modifier = inputModifier,
            decorationBox = { inner ->
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = tokens.colors.inkSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = stringResource(R.string.home_search_sessions_placeholder),
                                color = tokens.colors.inkSecondary.copy(alpha = 0.80f),
                                fontSize = 12.5.sp,
                                fontFamily = tokens.typography.bodyFont,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        inner()
                    }
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(13.dp),
                            strokeWidth = 1.6.dp,
                            color = tokens.colors.accent,
                        )
                        Spacer(Modifier.width(6.dp))
                    }
                    if (query.isNotEmpty()) {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(24.dp)
                                .clip(tokens.shapes.control)
                                .semantics { contentDescription = clearDesc }
                                .clickable(role = Role.Button) { onQueryChange("") },
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = tokens.colors.inkSecondary,
                                modifier = Modifier.size(14.dp),
                            )
                        }
                    }
                }
            },
        )
        UnifiedHeaderActionButton(
            desc = closeDesc,
            onClick = onClose,
            tokens = tokens,
            provider = provider,
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = null,
                tint = tokens.colors.inkSecondary,
                modifier = Modifier.size(15.5.dp),
            )
        }
    }
}

@Composable
internal fun UnifiedHomeLoadMoreFooter(
    loadedCount: Int,
    totalCount: Int,
    loading: Boolean,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val effectiveTotal = maxOf(totalCount, loadedCount)
    val loadMoreDesc = stringResource(R.string.home_load_more_sessions)
    val footerModifier = with(provider) {
        modifier
            .fillMaxWidth()
            .clip(tokens.shapes.chip)
            .chipSurface(tokens = tokens, tint = tokens.colors.accent, selected = false)
            .semantics { contentDescription = loadMoreDesc }
            .clickable(enabled = !loading, role = Role.Button, onClick = onLoadMore)
            .padding(horizontal = 15.dp, vertical = 10.dp)
    }

    Row(
        modifier = footerModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.5.dp),
                strokeWidth = 1.7.dp,
                color = tokens.colors.accent,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.home_loading_more_sessions),
                fontSize = 12.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.Medium,
                color = tokens.colors.inkPrimary,
            )
        } else {
            Text(
                text = stringResource(R.string.home_load_more_sessions),
                fontSize = 12.5.sp,
                fontFamily = tokens.typography.titleFont,
                fontWeight = if (tokens.capabilities.showEditorialDoubleRules) FontWeight.Bold else FontWeight.SemiBold,
                color = tokens.colors.accent,
            )
            if (effectiveTotal > loadedCount) {
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.home_sessions_shown_progress, loadedCount, effectiveTotal),
                    fontSize = 11.sp,
                    fontFamily = tokens.typography.metaFont,
                    color = tokens.colors.inkSecondary,
                    style = TabularNumStyle,
                )
            }
        }
    }
}
