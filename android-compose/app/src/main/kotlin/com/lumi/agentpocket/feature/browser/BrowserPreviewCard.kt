package com.lumi.agentpocket

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun BrowserPreviewCard(view: BrowserViewport, load: (String, String?) -> BrowserFrame?, night: Boolean, palette: String) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (!lifecycle.isAtLeast(Lifecycle.State.STARTED)) return
    key(view.sessionId, load) { ActiveBrowserPreview(view, load, night, palette) }
}

@Composable
private fun ActiveBrowserPreview(view: BrowserViewport, load: (String, String?) -> BrowserFrame?, night: Boolean, palette: String) {
    val renderPolicy = LocalRenderPolicy.current
    val latestTier by rememberUpdatedState(renderPolicy.tier)
    var frame by remember { mutableStateOf<BrowserFrame?>(null) }
    var expanded by remember { mutableStateOf(false) }
    val latestExpanded by rememberUpdatedState(expanded)
    var refresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(view.frameSeq, view.updatedAt, refresh) {
        while (true) {
            val prior = frame
            val result = withContext(Dispatchers.IO) {
                try { load(view.sessionId, prior?.etag) } catch (_: Exception) { null }
            }
            frame = if (result != null && result.bitmap == null) prior else result
            if (frame == null) expanded = false
            val pollIntervalMs = if (!latestExpanded && latestTier == RenderPerformanceTier.BATTERY_SAVER) 20_000L else 7_000L
            delay(pollIntervalMs)
        }
    }
    val thumbBitmap = remember(frame) { frame?.bitmap?.asImageBitmap() } ?: return
    var fullBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(expanded, frame) {
        if (!expanded) {
            fullBitmap = null
            return@LaunchedEffect
        }
        val activeFrame = frame ?: return@LaunchedEffect
        fullBitmap = withContext(Dispatchers.Default) {
            activeFrame.decodeFullBitmap()?.asImageBitmap()
        }
    }
    val activeTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val tokens = if (activeTokens.night == night && activeTokens.palette == palette) {
        activeTokens
    } else {
        remember(surfaceProvider, night, palette) {
            surfaceProvider.resolveTokens(night = night, palette = palette)
        }
    }
    val shape = if (tokens.capabilities.floatingChrome) RoundedCornerShape(12.dp) else tokens.shapes.badge
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val description = stringResource(R.string.browser_preview)
    val action = stringResource(browserActionLabel(view.action))
    val subtitle = listOf(view.domain, action, if (view.snapshot) stringResource(R.string.browser_snapshot) else "")
        .filter { it.isNotBlank() }.joinToString(" · ")
    Row(Modifier.fillMaxWidth().padding(top = 4.dp).clip(shape).background(tokens.colors.insetBg)
        .clickable(onClickLabel = description) { expanded = true }.padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Image(thumbBitmap, description, Modifier.size(72.dp, 44.dp).clip(shape), contentScale = ContentScale.Fit)
        Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            Text(view.title, color = tokens.colors.inkPrimary, style = MaterialTheme.typography.labelLarge,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitle, color = tokens.colors.inkSecondary, style = MaterialTheme.typography.labelSmall,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { refresh++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.common_refresh), tint = tokens.colors.inkPrimary) }
    }
    if (expanded) Dialog(onDismissRequest = { expanded = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val dialogBg = if (tokens.colors.canvasBg.alpha >= 0.99f) tokens.colors.canvasBg else tokens.colors.insetBg.copy(alpha = 1f)
        Column(Modifier.fillMaxSize().background(dialogBg)
            .safeDrawingPadding()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { expanded = false }) { Icon(Icons.Default.Close, stringResource(R.string.common_close), tint = tokens.colors.inkPrimary) }
                Text(view.title, Modifier.weight(1f), color = tokens.colors.inkPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { refresh++ }) { Icon(Icons.Default.Refresh, stringResource(R.string.common_refresh), tint = tokens.colors.inkPrimary) }
            }
            Image(fullBitmap ?: thumbBitmap, description, Modifier.fillMaxWidth().weight(1f), contentScale = ContentScale.Fit)
            Text(subtitle, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = tokens.colors.inkSecondary)
            if (view.timeline.size > 1) {
                val time = remember { java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss").withZone(java.time.ZoneId.systemDefault()) }
                Text(view.timeline.takeLast(3).joinToString("   ") { time.format(it.at) + " " + ctx.getString(browserActionLabel(it.action)) },
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp), color = tokens.colors.inkSecondary, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

private fun browserActionLabel(action: String) = when (action) {
    "click" -> R.string.browser_click
    "scroll" -> R.string.browser_scroll
    "refresh" -> R.string.common_refresh
    else -> R.string.browser_open
}
