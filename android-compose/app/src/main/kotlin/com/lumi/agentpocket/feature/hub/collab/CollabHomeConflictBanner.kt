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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Conditional Home conflict / director-ruling strip.
 * Zero height when idle; only appears when active collab conflicts or director acceptances exist.
 */
@Composable
internal fun CollabHomeConflictBanner(
    summary: BacklogModels.ProjectHubSummary,
    onOpenCollab: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!summary.collabAvailable || (summary.collabConflicts <= 0 && summary.collabWaitingDirector <= 0)) {
        return
    }
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val isConflict = summary.collabConflicts > 0
    val tone = if (isConflict) tokens.colors.danger else tokens.colors.warn
    val titleText = if (isConflict) {
        stringResource(R.string.hub_collab_home_conflict_fmt, summary.collabConflicts)
    } else {
        stringResource(R.string.hub_collab_home_waiting_fmt, summary.collabWaitingDirector)
    }
    val subtitleText = buildString {
        if (summary.collabTopAttentionProject.isNotBlank()) {
            append(ProjectCoordinatorStore.projectDisplayName(summary.collabTopAttentionProject))
            append(" · ")
        }
        append(
            summary.collabTopAttentionTitle.ifBlank {
                stringResource(R.string.hub_collab_home_default_sub)
            }
        )
    }
    val bannerMod = with(provider) {
        modifier
            .fillMaxWidth()
            .cardSurfaceWithNote(
                tokens = tokens,
                elevated = true,
                accentEdge = tone,
                shape = tokens.shapes.card,
                note = true,
            )
            .clickable(onClick = onOpenCollab)
            .padding(horizontal = 13.dp, vertical = 10.dp)
    }
    val ctaMod = with(provider) {
        Modifier
            .controlPillSurface(
                tokens = tokens,
                shape = tokens.shapes.chip,
                active = true,
                tint = tone,
            )
            .padding(horizontal = 10.dp, vertical = 5.dp)
    }
    Box(modifier = bannerMod) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(tone)
            )
            Spacer(Modifier.width(10.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = titleText,
                    fontSize = 12.5.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = tone,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitleText,
                    fontSize = 11.5.sp,
                    color = tokens.colors.inkSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.width(8.dp))
            Box(modifier = ctaMod, contentAlignment = Alignment.Center) {
                Text(
                    text = stringResource(if (isConflict) R.string.hub_collab_action_resolve else R.string.hub_collab_open_cta),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = tone,
                )
            }
        }
    }
}
