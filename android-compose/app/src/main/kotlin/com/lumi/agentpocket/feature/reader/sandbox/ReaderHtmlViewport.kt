package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.components.controls.PocketButton
import com.lumi.agentpocket.ui.components.controls.PocketButtonTone
import com.lumi.agentpocket.ui.components.controls.PocketSurface
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceRole
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import java.util.Locale

internal fun composeColorToRgbHex(color: Color): String {
    val rgb = color.toArgb() and 0x00FFFFFF
    return String.format(Locale.US, "#%06x", rgb)
}

@Composable
internal fun ReaderHtmlViewport(
    rawHtml: String,
    stableKey: String,
    truncated: Boolean,
    onOpenExternalLink: (String) -> Unit,
    onSwitchToRaw: () -> Unit,
    modifier: Modifier = Modifier,
    viewportMode: HtmlReportViewportMode = HtmlReportViewportMode.MOBILE_FIT,
    textZoomPercent: Int = 100,
    immersiveFullscreen: Boolean = false,
    onExitFullscreen: (() -> Unit)? = null,
    onRetry: () -> Unit = {},
) {
    val uiTokens = LocalUiSkinTokens.current
    val opaqueSurface = remember(uiTokens.colors.cardBg, uiTokens.colors.modalBg) {
        uiTokens.colors.cardBg.compositeOver(uiTokens.colors.modalBg.copy(alpha = 1f))
    }
    val surfaceBgHex = remember(opaqueSurface) { composeColorToRgbHex(opaqueSurface) }
    val accentHex = remember(uiTokens.colors.accent) { composeColorToRgbHex(uiTokens.colors.accent) }
    val inkPrimaryHex = remember(uiTokens.colors.inkPrimary) { composeColorToRgbHex(uiTokens.colors.inkPrimary) }
    val preparedHtml = remember(rawHtml, uiTokens.night, accentHex, surfaceBgHex, inkPrimaryHex, viewportMode) {
        prepareHtmlReportDocument(
            rawHtml = rawHtml,
            night = uiTokens.night,
            accentHex = accentHex,
            surfaceBgHex = surfaceBgHex,
            inkPrimaryHex = inkPrimaryHex,
            viewportMode = viewportMode,
        )
    }

    var viewportState by remember(stableKey) {
        mutableStateOf(HtmlSandboxViewportState())
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (viewportState.phase == HtmlSandboxRenderPhase.FAILED) {
            PocketSurface(
                role = UiSurfaceRole.CARD,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 22.dp),
                ) {
                    Text(
                        text = stringResource(R.string.chat_reader_html_render_failed_title),
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontFamily = uiTokens.typography.titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = uiTokens.colors.inkPrimary,
                        textAlign = TextAlign.Center,
                    )
                    Text(
                        text = stringResource(R.string.chat_reader_html_render_failed_detail),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        fontFamily = uiTokens.typography.bodyFont,
                        color = uiTokens.colors.inkSecondary,
                        textAlign = TextAlign.Center,
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        PocketButton(
                            text = stringResource(R.string.chat_reader_html_switch_to_raw),
                            tone = PocketButtonTone.PRIMARY,
                            compact = true,
                            onClick = {
                                val next = reduceHtmlSandboxViewportState(
                                    current = viewportState,
                                    action = HtmlSandboxViewportAction.SwitchToRaw,
                                )
                                viewportState = next.state
                                if (next.shouldSwitchToRaw) {
                                    onSwitchToRaw()
                                }
                            },
                        )
                        PocketButton(
                            text = stringResource(R.string.common_retry),
                            tone = PocketButtonTone.SECONDARY,
                            compact = true,
                            onClick = {
                                val next = reduceHtmlSandboxViewportState(
                                    current = viewportState,
                                    action = HtmlSandboxViewportAction.Retry,
                                )
                                viewportState = next.state
                                onRetry()
                            },
                        )
                    }
                }
            }
        } else {
            val isDesktopPanorama = viewportMode == HtmlReportViewportMode.DESKTOP_PANORAMA
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                OfflineSandboxWebView(
                    profile = SandboxProfile.HTML_REPORT,
                    documentHtml = preparedHtml,
                    stableKey = "$stableKey:${uiTokens.night}:$surfaceBgHex:$accentHex:${viewportMode.name}:#${viewportState.attempt}",
                    backgroundColorArgb = opaqueSurface.toArgb(),
                    modifier = Modifier.fillMaxSize(),
                    enablePinchZoom = true,
                    useWideViewPort = true,
                    loadWithOverviewMode = isDesktopPanorama,
                    textZoomPercent = if (isDesktopPanorama) 100 else textZoomPercent,
                    onExternalLinkClick = onOpenExternalLink,
                    onRenderFailure = {
                        viewportState = reduceHtmlSandboxViewportState(
                            current = viewportState,
                            action = HtmlSandboxViewportAction.RenderFailed("webview_render_failure"),
                        ).state
                    },
                )
                if (immersiveFullscreen && onExitFullscreen != null) {
                    PocketButton(
                        text = stringResource(R.string.chat_reader_html_exit_fullscreen),
                        tone = PocketButtonTone.SECONDARY,
                        compact = true,
                        onClick = onExitFullscreen,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 10.dp),
                    )
                }
            }
        }
        if (truncated && !immersiveFullscreen) {
            Text(
                text = stringResource(R.string.chat_reader_truncated_footnote),
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = uiTokens.typography.metaFont,
                color = uiTokens.colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 12.dp),
            )
        }
    }
}
