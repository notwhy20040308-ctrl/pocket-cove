package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun AppUpdateBanner(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onOpenSheet: () -> Unit,
    onDismiss: (Long) -> Unit
) {
    val rel = update.availableRelease ?: return
    if (!update.hasUnreadUpdate && !update.downloading) return
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val bannerShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(20.dp)
    val pillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val liveInk = if (paper) JournalPaper.pine(night) else DreamColors.Live
    val onAccentInk = if (paper) JournalPaper.onSeal(night) else Color.White

    val bannerCd = stringResource(R.string.app_update_banner_cd)
    val dismissCd = stringResource(R.string.app_update_dismiss_cd)

    Surface(
        shape = bannerShape,
        color = if (paper) JournalPaper.note(night) else accent.copy(alpha = if (night) 0.18f else 0.11f),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, accent.copy(alpha = 0.38f), bannerShape)
            .semantics { contentDescription = bannerCd }
            .clickable(onClick = onOpenSheet)
    ) {
        Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(liveInk)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            if (update.downloading) R.string.app_update_banner_downloading else R.string.app_update_banner_new_version,
                            rel.versionName
                        ),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val sub = when {
                        update.downloading && update.totalBytes > 0L ->
                            "${AppUpdater.formatBytes(update.downloadedBytes)} / ${AppUpdater.formatBytes(update.totalBytes)}"
                        update.readyToInstall -> stringResource(R.string.app_update_banner_ready_sub)
                        else -> stringResource(R.string.app_update_banner_size_sub, AppUpdater.formatBytes(update.delta?.bytes ?: rel.bytes))
                    }
                    Text(sub, fontSize = 11.sp, color = inkSub, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.width(8.dp))
                val actionDesc = stringResource(
                    when {
                        update.readyToInstall -> R.string.app_update_action_install
                        update.downloading -> R.string.app_update_action_progress
                        else -> R.string.app_update_action_upgrade
                    }
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(34.dp)
                        .clip(if (paper) RoundedCornerShape(8.dp) else CircleShape)
                        .background(accent)
                        .semantics { contentDescription = actionDesc }
                ) {
                    if (update.downloading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = onAccentInk
                        )
                    } else {
                        Canvas(modifier = Modifier.size(16.dp)) {
                            val sw = 1.8.dp.toPx()
                            val w = size.width
                            val h = size.height
                            if (update.readyToInstall) {
                                val check = Path().apply {
                                    moveTo(w * 0.22f, h * 0.52f)
                                    lineTo(w * 0.43f, h * 0.72f)
                                    lineTo(w * 0.80f, h * 0.30f)
                                }
                                drawPath(
                                    path = check,
                                    color = onAccentInk,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = sw,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                            } else {
                                drawLine(onAccentInk, Offset(w * 0.50f, h * 0.16f), Offset(w * 0.50f, h * 0.66f), sw, StrokeCap.Round)
                                val head = Path().apply {
                                    moveTo(w * 0.28f, h * 0.46f)
                                    lineTo(w * 0.50f, h * 0.68f)
                                    lineTo(w * 0.72f, h * 0.46f)
                                }
                                drawPath(
                                    path = head,
                                    color = onAccentInk,
                                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                                        width = sw,
                                        cap = StrokeCap.Round,
                                        join = StrokeJoin.Round
                                    )
                                )
                                drawLine(onAccentInk, Offset(w * 0.22f, h * 0.84f), Offset(w * 0.78f, h * 0.84f), sw, StrokeCap.Round)
                            }
                        }
                    }
                }
                if (!update.downloading) {
                    Spacer(Modifier.width(2.dp))
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(if (paper) RoundedCornerShape(6.dp) else CircleShape)
                            .semantics { contentDescription = dismissCd }
                            .clickable(role = Role.Button, onClick = { onDismiss(rel.versionCode) })
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, tint = inkSub, modifier = Modifier.size(16.dp))
                    }
                }
            }
            if (update.downloading && update.totalBytes > 0L) {
                Spacer(Modifier.height(7.dp))
                val progress = (update.downloadedBytes.toFloat() / update.totalBytes.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    color = accent,
                    trackColor = inkSub.copy(alpha = 0.18f),
                    modifier = Modifier.fillMaxWidth().height(4.dp).clip(pillShape)
                )
            }
        }
    }
}

/**
 * Full In-App Signed APK Self-Update Sheet:
 * Check release manifest, show SHA-256 & signer alignment, download with resume progress, and launch system installer.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppUpdateSheet(
    update: AppUpdater.AppUpdateUiState,
    night: Boolean,
    palette: String,
    onCheckNow: () -> Unit,
    onDownloadOrInstall: () -> Unit,
    onOpenPermissionSettings: () -> Unit,
    onDismiss: () -> Unit
) {
    val theme = rememberAdaptiveSheetTokens(night, palette)
    val paper = theme.paper
    val inkMain = theme.inkMain
    val inkSub = theme.inkSub
    val accent = theme.accent
    val glassEdge = theme.edge
    val pillShape = if (paper) RoundedCornerShape(6.dp) else ContinuousCapsule
    val cardShape = if (paper) RoundedCornerShape(8.dp) else ContinuousRoundedRectangle(18.dp)
    val alertShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
    val liveInk = if (paper) JournalPaper.pine(night) else DreamColors.Live
    val warnInk = if (paper) JournalPaper.warn(night) else DreamColors.Warn
    val dangerInk = if (paper) JournalPaper.margin(night) else DreamColors.Danger
    val onAccentInk = if (paper) JournalPaper.onSeal(night) else Color.White
    val rel = update.availableRelease

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val checkUpdateCd = stringResource(R.string.app_update_check_cd)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(stringResource(R.string.app_update_sheet_title), fontSize = 18.sp, fontWeight = FontWeight.Bold, color = inkMain)
                    Text(
                        text = stringResource(R.string.app_update_installed_version, update.currentVersionName, update.currentVersionCode),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                }
                Box(
                    modifier = Modifier
                        .semantics { contentDescription = checkUpdateCd }
                        .clip(pillShape)
                        .background(theme.pillIdleBg)
                        .border(0.85.dp, glassEdge, pillShape)
                        .clickable(enabled = !update.checking && !update.downloading, onClick = onCheckNow)
                        .padding(horizontal = 11.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = stringResource(if (update.checking) R.string.app_update_checking else R.string.app_update_check_now),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain
                    )
                }
                Spacer(Modifier.width(8.dp))
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            if (rel != null) {
                Surface(
                    shape = cardShape,
                    color = theme.cardBg,
                    modifier = Modifier.fillMaxWidth().border(0.9.dp, glassEdge, cardShape)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = stringResource(R.string.app_update_available_version, rel.versionName, rel.versionCode),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = inkMain,
                                modifier = Modifier.weight(1f)
                            )
                            val channelInk = if (rel.channel == "dev") warnInk else liveInk
                            Box(
                                modifier = Modifier
                                    .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                                    .background(channelInk.copy(alpha = 0.16f))
                                    .padding(horizontal = 8.dp, vertical = 3.dp)
                            ) {
                                Text(
                                    text = if (rel.channel == "dev") "dev" else "rel",
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = channelInk
                                )
                            }
                        }
                        val pubTime = PocketModels.shortTime(rel.publishedAt)
                        val estDownload = stringResource(
                            R.string.app_update_estimated_download,
                            AppUpdater.formatBytes(update.delta?.bytes ?: rel.bytes)
                        )
                        val pubSuffix = if (pubTime.isNotEmpty()) stringResource(R.string.app_update_published_at, pubTime) else ""
                        Text(
                            text = estDownload + pubSuffix,
                            fontSize = 12.sp,
                            color = inkSub
                        )
                        Text(
                            text = stringResource(R.string.app_update_sha_verified, rel.sha256.take(12)),
                            fontSize = 11.5.sp,
                            color = liveInk
                        )
                        if (rel.notes.isNotBlank()) {
                            HorizontalDivider(color = glassEdge.copy(alpha = 0.5f), thickness = 0.7.dp)
                            Text(rel.notes, fontSize = 12.5.sp, color = inkMain, lineHeight = 18.sp)
                        }
                    }
                }
            } else {
                Surface(
                    shape = cardShape,
                    color = theme.cardBg,
                    modifier = Modifier.fillMaxWidth().border(0.9.dp, glassEdge, cardShape)
                ) {
                    Text(
                        text = update.statusMessage.ifBlank { stringResource(R.string.app_update_default_desc) },
                        fontSize = 12.5.sp,
                        color = inkSub,
                        lineHeight = 19.sp,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            if (update.downloading && update.totalBytes > 0L) {
                val pct = ((update.downloadedBytes.toDouble() / update.totalBytes.toDouble()) * 100.0).roundToInt().coerceIn(0, 100)
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                R.string.app_update_download_progress_line,
                                AppUpdater.formatBytes(update.downloadedBytes),
                                AppUpdater.formatBytes(update.totalBytes)
                            ),
                            fontSize = 12.sp,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        Text("$pct%", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = accent)
                    }
                    LinearProgressIndicator(
                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                        color = accent,
                        trackColor = inkSub.copy(alpha = 0.16f),
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(pillShape)
                    )
                }
            }

            if (update.needsInstallPermission) {
                Surface(
                    shape = alertShape,
                    color = if (paper) JournalPaper.note(night) else warnInk.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_update_permission_prompt),
                            fontSize = 12.sp,
                            color = warnInk,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(8.dp))
                        TextButton(onClick = onOpenPermissionSettings) {
                            Text(stringResource(R.string.app_update_permission_action), fontWeight = FontWeight.Bold, color = accent)
                        }
                    }
                }
            }

            if (update.errorMessage.isNotBlank()) {
                Surface(
                    shape = alertShape,
                    color = if (paper) JournalPaper.note(night) else dangerInk.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = update.errorMessage,
                        fontSize = 12.sp,
                        color = dangerInk,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
            } else if (rel != null && update.statusMessage.isNotBlank() && !update.downloading) {
                Text(update.statusMessage, fontSize = 11.5.sp, color = inkSub)
            }

            if (rel != null) {
                Button(
                    onClick = onDownloadOrInstall,
                    enabled = !update.downloading,
                    shape = pillShape,
                    colors = ButtonDefaults.buttonColors(containerColor = accent, contentColor = onAccentInk),
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                ) {
                    Text(
                        text = when {
                            update.downloading -> stringResource(R.string.app_update_btn_downloading)
                            update.readyToInstall -> stringResource(R.string.app_update_btn_install_now, rel.versionName)
                            else -> stringResource(
                                R.string.app_update_btn_download_install,
                                rel.versionName,
                                AppUpdater.formatBytes(update.delta?.bytes ?: rel.bytes)
                            )
                        },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
        }
    }
}
