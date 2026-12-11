package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.R
import kotlin.math.roundToInt
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider

@Composable
internal fun AccountPanel(accounts: List<WorkbenchModels.AccountQuotaOverview>, night: Boolean, palette: String) {
    val tokens = rememberUiSkinTokens(night, palette)
    val skinTokens = tokens
    val surfaceProvider = LocalUiSurfaceProvider.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val dividerColor = skinTokens.colors.divider
    val validAccounts = accounts.filter {
        it.status != WorkbenchModels.ObservationStatus.UNAVAILABLE ||
            it.isSignedOut ||
            it.quotaPools.isNotEmpty() ||
            it.billing != null
    }
    if (validAccounts.isEmpty()) return

    var expanded by remember(validAccounts.firstOrNull()?.accountRef) {
        mutableStateOf(false)
    }
    val chevronRot by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.8f, stiffness = 420f),
        label = "accountChevronRot"
    )
    val primary = validAccounts.first()
    val primaryStale = primary.status == WorkbenchModels.ObservationStatus.STALE
    val primarySignedOut = primary.isSignedOut
    val primaryObserved = remember(primary.observedAt) {
        primary.observedAt.takeIf { it.isNotBlank() }?.let { PocketModels.shortTime(it) }.orEmpty()
    }
    val accountFallback = stringResource(R.string.home_card_account_fallback)
    val quotaFallback = stringResource(R.string.home_card_quota_label)
    val primaryBadge = localizedQuotaAccountBadge(primary).ifBlank { primary.accountAlias ?: accountFallback }
    // Pick up to 2 concise quota summaries (lowest remaining per distinct window duration across pools)
    val compactWindows = remember(validAccounts, quotaFallback) {
        validAccounts
            .flatMap { it.quotaPools }
            .flatMap { it.windows }
            .filter { it.remainingPercent() != null }
            .groupBy { WorkbenchModels.formatCompactWindowDuration(it.durationSeconds, quotaFallback) }
            .entries
            .sortedBy { it.value.minOfOrNull { w -> w.durationSeconds } ?: Long.MAX_VALUE }
            .take(2)
            .mapNotNull { (label, wins) ->
                val minRem = wins.mapNotNull { it.remainingPercent() }.minOrNull() ?: return@mapNotNull null
                label to minRem
            }
    }

    val quotaCardMod = with(surfaceProvider) {
        Modifier
            .fillMaxWidth()
            .cardSurface(
                tokens = skinTokens,
                elevated = true,
                accentEdge = accent,
            )
    }
    Box(modifier = quotaCardMod) {
        Column(Modifier.fillMaxWidth()) {
            // Compact 1-line summary header (always visible; tap to toggle full quota pools)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(if (primaryStale || primarySignedOut) skinTokens.colors.warn else skinTokens.colors.live)
                )
                Text(
                    text = primaryBadge,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (primarySignedOut) {
                    Text(
                        text = stringResource(R.string.home_card_quota_status_signed_out),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = skinTokens.colors.warn,
                        maxLines = 1,
                        modifier = Modifier.weight(1f)
                    )
                } else if (compactWindows.isNotEmpty()) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        compactWindows.forEach { (durLabel, rem) ->
                            val col = quotaBarColor(
                                remainingPercent = rem,
                                stale = primaryStale,
                                warnColor = skinTokens.colors.warn,
                                dangerColor = skinTokens.colors.danger,
                                liveColor = skinTokens.colors.live,
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(durLabel, fontSize = 11.5.sp, color = inkSub, maxLines = 1)
                                Text("${rem.roundToInt()}%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = col, maxLines = 1)
                            }
                        }
                        if (primaryStale && primaryObserved.isNotEmpty()) {
                            Text(
                                text = primaryObserved,
                                fontSize = 10.5.sp,
                                color = skinTokens.colors.warn,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Text(
                    text = stringResource(if (expanded) R.string.common_collapse else R.string.home_card_quota_label),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkSub
                )
                Icon(
                    imageVector = Icons.Rounded.KeyboardArrowDown,
                    contentDescription = stringResource(
                        if (expanded) R.string.home_card_cd_collapse_quota else R.string.home_card_cd_expand_quota
                    ),
                    tint = inkSub,
                    modifier = Modifier
                        .size(18.dp)
                        .graphicsLayer { rotationZ = chevronRot }
                )
            }

            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeIn(),
                exit = shrinkVertically(animationSpec = spring(stiffness = Spring.StiffnessMediumLow)) + fadeOut()
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HorizontalDivider(thickness = 0.6.dp, color = dividerColor.copy(alpha = if (night) 0.22f else 0.55f))
                    validAccounts.forEach { account ->
                        val stale = account.status == WorkbenchModels.ObservationStatus.STALE
                        val statusLabel = if (account.isSignedOut) {
                            stringResource(R.string.home_card_quota_status_signed_out)
                        } else {
                            account.status.localizedLabel()
                        }
                        val statusTone = if (stale || account.isSignedOut) skinTokens.colors.warn else skinTokens.colors.live
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                text = localizedQuotaAccountBadge(account).ifBlank { account.accountAlias ?: accountFallback },
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = inkMain,
                                modifier = Modifier.weight(1f)
                            )
                            val obs = PocketModels.shortTime(account.observedAt)
                            Box(
                                modifier = with(surfaceProvider) {
                                    Modifier.tintedBadgeSurface(
                                        tokens = skinTokens,
                                        tone = statusTone,
                                        selected = false,
                                        shape = skinTokens.shapes.badge,
                                    )
                                }
                            ) {
                                Text(
                                    text = if (obs.isNotEmpty()) "$statusLabel · $obs" else statusLabel,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = statusTone,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        account.quotaPools.forEach { pool ->
                            Surface(
                                shape = skinTokens.shapes.input,
                                color = skinTokens.colors.insetBg,
                                border = BorderStroke(0.75.dp, dividerColor)
                            ) {
                                Column(Modifier.fillMaxWidth().padding(11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (account.quotaPools.size > 1 && pool.name.isNotBlank()) {
                                        Text(pool.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = inkMain)
                                    }
                                    pool.windows.sortedBy { it.durationSeconds }.forEach { window ->
                                        val rem = window.remainingPercent()
                                        val col = if (rem != null) {
                                            quotaBarColor(
                                                remainingPercent = rem,
                                                stale = stale,
                                                warnColor = skinTokens.colors.warn,
                                                dangerColor = skinTokens.colors.danger,
                                                liveColor = skinTokens.colors.live,
                                            )
                                        } else {
                                            accent
                                        }
                                        val reset = WorkbenchModels.formatUnixSecondsLocal(window.resetsAtSec)
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                                Text(
                                                    WorkbenchModels.localizedWindowDuration(window.durationSeconds),
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = inkMain
                                                )
                                                if (reset.isNotEmpty()) {
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(stringResource(R.string.home_card_resets_at, reset), fontSize = 10.5.sp, color = inkSub)
                                                }
                                                Spacer(Modifier.weight(1f))
                                                Text(
                                                    text = rem?.let { stringResource(R.string.home_card_remaining_pct, it.roundToInt()) } ?: "--",
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = col
                                                )
                                            }
                                            if (rem != null) {
                                                LinearProgressIndicator(
                                                    progress = { (rem / 100.0).toFloat().coerceIn(0f, 1f) },
                                                    color = col,
                                                    trackColor = inkSub.copy(alpha = 0.16f),
                                                    modifier = Modifier.fillMaxWidth().height(5.dp).clip(skinTokens.shapes.badge)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        account.billing?.amount?.let { amt ->
                            val period = localizedBillingPeriod(account.billing.period.orEmpty())
                            val cur = localizedBillingUnit(account.billing.currency.orEmpty())
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(period.ifBlank { stringResource(R.string.home_card_today_usage) }, fontSize = 12.sp, color = inkSub, modifier = Modifier.weight(1f))
                                Text("${WorkbenchModels.formatNumberClean(amt)} $cur".trim(), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = accent)
                            }
                        }
                    }
                }
            }
        }
    }
}
