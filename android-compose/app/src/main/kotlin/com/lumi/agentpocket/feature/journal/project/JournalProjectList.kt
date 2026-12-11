package com.lumi.agentpocket

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ColumnScope.JournalProjectList(
    state: AgentPocketUiState,
    title: String,
    count: Int,
    sessions: List<PocketModels.SessionItem>,
    onToggleList: () -> Unit,
    onOpenSession: (PocketModels.SessionItem) -> Unit
) {
    val night = state.nightMode
    val palette = state.themePalette
    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val tokens = remember(activeTokens, provider, night, palette) {
        if (activeTokens.night == night && activeTokens.palette == palette) activeTokens
        else provider.resolveTokens(night = night, palette = palette)
    }
    val ink = tokens.colors.inkPrimary
    val stamp = tokens.colors.accent
    val toggleViewDesc = stringResource(R.string.home_cd_toggle_view)

    // Full List View Mode (toggled via "All N")
    Column(modifier = Modifier.fillMaxWidth().weight(1f)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = "$title ($count)",
                fontSize = 14.sp,
                fontFamily = FontFamily.Serif,
                fontWeight = FontWeight.Bold,
                color = ink,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = with(provider) {
                    Modifier
                        .semantics { contentDescription = toggleViewDesc }
                        .clip(RoundedCornerShape(4.dp))
                        .chipSurfaceWithRadius(tokens = tokens, tint = stamp, selected = true, cornerRadius = 4.dp)
                        .clickable(onClick = onToggleList)
                        .padding(horizontal = 10.dp, vertical = 5.dp)
                }
            ) {
                Text(
                    text = stringResource(R.string.home_project_back_to_focus),
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = stamp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            contentPadding = PaddingValues(top = 2.dp, bottom = 104.dp)
        ) {
            items(sessions, key = { it.id }) { session ->
                Box(
                    modifier = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .cardSurface(tokens = tokens, elevated = false, accentEdge = null, shape = RoundedCornerShape(5.dp))
                    }
                ) {
                    JournalProjectSessionRow(session, session.id in state.draftSessionIds, night) { onOpenSession(session) }
                }
            }
        }
    }
}
