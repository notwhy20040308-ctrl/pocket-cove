package com.lumi.agentpocket

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.components.data.PocketNeutralProgressBar
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlin.math.roundToInt

@Composable
fun AppUpdateBanner(
    update: AppUpdater.AppUpdateUiState,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    @Suppress("UNUSED_PARAMETER") palette: String,
    onOpenSheet: () -> Unit,
    onDismiss: (Long) -> Unit
) {
    val rel = update.availableRelease ?: return
    if (!update.hasUnreadUpdate && !update.downloading) return
    val uiTokens = LocalUiSkinTokens.current
    val inkMain = uiTokens.colors.inkPrimary
    val inkSub = uiTokens.colors.inkSecondary
    val accent = uiTokens.colors.accent
    val liveInk = uiTokens.colors.live
    val onAccentInk = uiTokens.colors.onAccent
    val bannerShape = uiTokens.shapes.card
    val controlShape = uiTokens.shapes.control

    val bannerCd = stringResource(R.string.app_update_banner_cd)
    val dismissCd = stringResource(R.string.app_update_dismiss_cd)

    PocketSurface(
        role = UiSurfaceRole.INSET,
        shape = bannerShape,
        tint = accent,
        active = true,
        modifier = Modifier
            .fillMaxWidth()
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
                        .clip(controlShape)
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
                                    style = Stroke(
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
                                    style = Stroke(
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
                            .clip(controlShape)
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
                PocketNeutralProgressBar(
                    fraction = progress,
                    height = 4.dp,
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
    val uiTokens = LocalUiSkinTokens.current
    val uiProvider = LocalUiSurfaceProvider.current
    val inkMain = uiTokens.colors.inkPrimary
    val inkSub = uiTokens.colors.inkSecondary
    val accent = uiTokens.colors.accent
    val pillShape = uiTokens.shapes.chip
    val cardShape = uiTokens.shapes.card
    val alertShape = uiTokens.shapes.input
    val liveInk = uiTokens.colors.live
    val warnInk = uiTokens.colors.warn
    val dangerInk = uiTokens.colors.danger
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
                    Text(
                        text = stringResource(R.string.app_update_sheet_title),
                        fontSize = 18.sp,
                        fontFamily = uiTokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = inkMain
                    )
                    Text(
                        text = stringResource(R.string.app_update_installed_version, update.currentVersionName, update.currentVersionCode),
                        fontSize = 12.sp,
                        color = inkSub
                    )
                }
                PocketButton(
                    text = stringResource(if (update.checking) R.string.app_update_checking else R.string.app_update_check_now),
                    onClick = onCheckNow,
                    tone = PocketButtonTone.SECONDARY,
                    enabled = !update.checking && !update.downloading,
                    compact = true,
                    shape = pillShape,
                    modifier = Modifier.semantics { contentDescription = checkUpdateCd }
                )
                Spacer(Modifier.width(8.dp))
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            if (rel != null) {
                PocketSurface(
                    role = UiSurfaceRole.CARD,
                    shape = cardShape,
                    modifier = Modifier.fillMaxWidth()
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
                            uiProvider.ChromeDivider(uiTokens)
                            Text(rel.notes, fontSize = 12.5.sp, color = inkMain, lineHeight = 18.sp)
                        }
                    }
                }
            } else {
                PocketSurface(
                    role = UiSurfaceRole.CARD,
                    shape = cardShape,
                    modifier = Modifier.fillMaxWidth()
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
                    PocketNeutralProgressBar(
                        fraction = (pct / 100f).coerceIn(0f, 1f),
                        height = 6.dp,
                    )
                }
            }

            if (update.needsInstallPermission) {
                PocketSurface(
                    role = UiSurfaceRole.INSET,
                    shape = alertShape,
                    tint = warnInk,
                    active = false,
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
                        PocketButton(
                            text = stringResource(R.string.app_update_permission_action),
                            onClick = onOpenPermissionSettings,
                            tone = PocketButtonTone.GHOST,
                            compact = true,
                            accentColor = accent,
                        )
                    }
                }
            }

            if (update.errorMessage.isNotBlank()) {
                PocketSurface(
                    role = UiSurfaceRole.INSET,
                    shape = alertShape,
                    tint = dangerInk,
                    active = false,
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
                PocketButton(
                    text = when {
                        update.downloading -> stringResource(R.string.app_update_btn_downloading)
                        update.readyToInstall -> stringResource(R.string.app_update_btn_install_now, rel.versionName)
                        else -> stringResource(
                            R.string.app_update_btn_download_install,
                            rel.versionName,
                            AppUpdater.formatBytes(update.delta?.bytes ?: rel.bytes)
                        )
                    },
                    onClick = onDownloadOrInstall,
                    tone = PocketButtonTone.PRIMARY,
                    enabled = !update.downloading,
                    shape = pillShape,
                    modifier = Modifier.fillMaxWidth().height(46.dp)
                )
            }
        }
    }
}
