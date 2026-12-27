package com.lumi.agentpocket

import android.webkit.WebView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume

internal data class PendingProjectBoardUpdate(
    val etag: String,
    val contentRevision: String,
    val mtimeMs: Long,
    val payload: MarkdownDocPayload,
    val prepared: PreparedSourceDocument? = null,
    val boardTitle: String,
)

private const val CLOSE_HTML_OVERLAY_JS = """
(function() {
  try {
    if (typeof window.__pocketCloseTopOverlay === 'function') {
      return window.__pocketCloseTopOverlay() ? 'true' : 'false';
    }
    var dialogs = document.querySelectorAll('dialog[open]');
    if (dialogs && dialogs.length > 0) {
      var top = dialogs[dialogs.length - 1];
      if (typeof top.close === 'function') top.close();
      else top.removeAttribute('open');
      return 'true';
    }
  } catch (e) {}
  return 'false';
})();
"""

internal suspend fun tryCloseHtmlOverlayInWebView(webView: WebView?): Boolean {
    if (webView == null) return false
    val rawResult = withTimeoutOrNull(220L) {
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<String?> { cont ->
                runCatching {
                    webView.evaluateJavascript(CLOSE_HTML_OVERLAY_JS) { value ->
                        if (cont.isActive) cont.resume(value)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    } ?: return false
    val cleaned = rawResult.trim().trim('"')
    return cleaned.equals("true", ignoreCase = true)
}

internal data class ExtractedWebViewBoardContext(
    val anchorTitle: String = "",
    val mediaTitle: String = "",
    val mediaTimeSec: Int? = null,
)

private const val EXTRACT_BOARD_CONTEXT_JS = """
(function() {
  try {
    var out = { anchor: '', media: '', time: -1 };
    var hash = (window.location && window.location.hash) ? window.location.hash.replace(/^#/, '') : '';
    if (hash) {
      var el = document.getElementById(decodeURIComponent(hash));
      if (el) {
        var h = el.querySelector('h1,h2,h3') || el;
        out.anchor = (h.textContent || '').trim().slice(0, 48);
      }
    }
    if (!out.anchor) {
      var headings = document.querySelectorAll('section h1, section h2, h1, h2');
      var best = '';
      var bestTop = -999999;
      for (var i = 0; i < headings.length; i++) {
        var r = headings[i].getBoundingClientRect();
        if (r.top <= 160 && r.top > bestTop) {
          bestTop = r.top;
          best = (headings[i].textContent || '').trim().slice(0, 48);
        }
      }
      out.anchor = best;
    }
    var mediaEls = document.querySelectorAll('video, audio');
    for (var j = 0; j < mediaEls.length; j++) {
      var m = mediaEls[j];
      if (!m.paused || m.currentTime > 0) {
        var card = m.closest('figure, article, .card, [data-title], li, div');
        var label = m.getAttribute('title') || m.getAttribute('aria-label') ||
          (card && (card.getAttribute('data-title') || (card.querySelector('figcaption, h3, h4, .title') || {}).textContent)) || '';
        out.media = String(label || '').trim().slice(0, 48);
        if (isFinite(m.currentTime) && m.currentTime >= 0) {
          out.time = Math.floor(m.currentTime);
        }
        if (!m.paused) break;
      }
    }
    return JSON.stringify(out);
  } catch (e) {
    return '{}';
  }
})();
"""

internal suspend fun extractBoardFeedbackContextFromWebView(
    webView: WebView?,
): ExtractedWebViewBoardContext {
    if (webView == null) return ExtractedWebViewBoardContext()
    val rawResult = withTimeoutOrNull(250L) {
        withContext(Dispatchers.Main.immediate) {
            suspendCancellableCoroutine<String?> { cont ->
                runCatching {
                    webView.evaluateJavascript(EXTRACT_BOARD_CONTEXT_JS) { value ->
                        if (cont.isActive) cont.resume(value)
                    }
                }.onFailure {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    } ?: return ExtractedWebViewBoardContext()
    return runCatching {
        val unwrapped = if (rawResult.startsWith("\"") && rawResult.endsWith("\"")) {
            JSONObject("{\"v\":$rawResult}").optString("v", "")
        } else {
            rawResult
        }
        val obj = JSONObject(unwrapped)
        val anchor = obj.optString("anchor", "").trim()
        val media = obj.optString("media", "").trim()
        val time = obj.optInt("time", -1).takeIf { it >= 0 }
        ExtractedWebViewBoardContext(anchorTitle = anchor, mediaTitle = media, mediaTimeSec = time)
    }.getOrDefault(ExtractedWebViewBoardContext())
}

@Composable
internal fun ProjectBoardPendingUpdatePill(
    visible: Boolean,
    mtimeMs: Long,
    onApplyUpdate: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val timeLabel = formatBoardShortTimestamp(mtimeMs)
    val label = if (timeLabel.isNotEmpty()) {
        stringResource(R.string.project_board_new_version_pill, timeLabel)
    } else {
        stringResource(R.string.project_board_new_version_pill_plain)
    }

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { -it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { -it / 2 },
        modifier = modifier,
    ) {
        val pillShape = skinTokens.shapes.chip
        val pillMod = with(surfaceProvider) {
            Modifier.controlPillSurface(
                tokens = skinTokens,
                shape = pillShape,
                active = true,
                tint = skinTokens.colors.accent,
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .clip(pillShape)
                .then(pillMod)
                .clickable(role = Role.Button, onClick = onApplyUpdate)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.Refresh,
                contentDescription = null,
                tint = skinTokens.colors.accent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = label,
                fontSize = 12.sp,
                fontFamily = skinTokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = skinTokens.colors.inkPrimary,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
internal fun ProjectBoardFloatingBottomDock(
    visible: Boolean,
    feedbackTarget: ProjectBoardFeedbackTarget?,
    onJumpFeedback: (() -> Unit)?,
    onEnterFullscreen: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    if (onJumpFeedback == null && onEnterFullscreen == null) return

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
        exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier.fillMaxWidth(),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.fillMaxWidth(),
        ) {
            PocketSurface(
                role = UiSurfaceRole.CHROME,
                shape = skinTokens.shapes.chip,
                tint = skinTokens.colors.accent,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    if (feedbackTarget != null && onJumpFeedback != null) {
                        val desc = stringResource(R.string.project_board_feedback_desc)
                        val label = stringResource(
                            if (feedbackTarget.isCoordinator) {
                                R.string.project_board_feedback_coordinator
                            } else {
                                R.string.project_board_feedback_source
                            },
                        )
                        val pillShape = skinTokens.shapes.chip
                        val pillMod = with(surfaceProvider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = skinTokens.colors.accent,
                                selected = false,
                                shape = pillShape,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier
                                .heightIn(min = 34.dp)
                                .widthIn(max = 176.dp)
                                .then(pillMod)
                                .semantics { contentDescription = desc }
                                .clickable(role = Role.Button, onClick = onJumpFeedback)
                                .padding(horizontal = 11.dp, vertical = 6.dp),
                        ) {
                            Text(
                                text = label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = skinTokens.colors.accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            JumpNorthEastVectorIcon(
                                tint = skinTokens.colors.accent,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }

                    if (onEnterFullscreen != null) {
                        val fsDesc = stringResource(R.string.chat_reader_html_fullscreen)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(skinTokens.shapes.control)
                                .semantics { contentDescription = fsDesc }
                                .clickable(role = Role.Button, onClick = onEnterFullscreen),
                        ) {
                            BoardFullscreenVectorIcon(
                                tint = skinTokens.colors.inkPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BoardFullscreenVectorIcon(
    tint: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier) {
        val sw = 1.55.dp.toPx()
        val m = size.width * 0.14f
        val arm = size.width * 0.28f
        val w = size.width
        val h = size.height
        // Top-left corner
        drawLine(tint, Offset(m, m + arm), Offset(m, m), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(m, m), Offset(m + arm, m), strokeWidth = sw, cap = StrokeCap.Round)
        // Top-right corner
        drawLine(tint, Offset(w - m - arm, m), Offset(w - m, m), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w - m, m), Offset(w - m, m + arm), strokeWidth = sw, cap = StrokeCap.Round)
        // Bottom-left corner
        drawLine(tint, Offset(m, h - m - arm), Offset(m, h - m), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(m, h - m), Offset(m + arm, h - m), strokeWidth = sw, cap = StrokeCap.Round)
        // Bottom-right corner
        drawLine(tint, Offset(w - m - arm, h - m), Offset(w - m, h - m), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(tint, Offset(w - m, h - m), Offset(w - m, h - m - arm), strokeWidth = sw, cap = StrokeCap.Round)
    }
}
