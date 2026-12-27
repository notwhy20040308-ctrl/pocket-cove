package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import kotlinx.coroutines.delay
import java.util.Locale

@StringRes
private fun mermaidKindLabelRes(kind: MermaidDiagramKind): Int = when (kind) {
    MermaidDiagramKind.FLOWCHART -> R.string.chat_mermaid_kind_flowchart
    MermaidDiagramKind.SEQUENCE -> R.string.chat_mermaid_kind_sequence
    MermaidDiagramKind.STATE -> R.string.chat_mermaid_kind_state
    MermaidDiagramKind.CLASS -> R.string.chat_mermaid_kind_class
    MermaidDiagramKind.ER -> R.string.chat_mermaid_kind_er
    MermaidDiagramKind.GANTT -> R.string.chat_mermaid_kind_gantt
    MermaidDiagramKind.PIE -> R.string.chat_mermaid_kind_pie
    MermaidDiagramKind.MINDMAP -> R.string.chat_mermaid_kind_mindmap
    MermaidDiagramKind.TIMELINE -> R.string.chat_mermaid_kind_timeline
    MermaidDiagramKind.GITGRAPH -> R.string.chat_mermaid_kind_gitgraph
    MermaidDiagramKind.GENERIC -> R.string.chat_mermaid_kind_generic
}

private fun blendOpaque(fg: Color, alpha: Float, bg: Color): Color =
    fg.copy(alpha = alpha).compositeOver(bg.copy(alpha = 1f))

private fun resolveMermaidPalette(tokens: UiSkinTokens): Pair<MermaidPaletteHex, Int> {
    val night = tokens.night
    val baseBg = tokens.colors.cardBg.compositeOver(tokens.colors.modalBg.copy(alpha = 1f))
    val diagramBg = if (night) {
        blendOpaque(Color.Black, 0.22f, baseBg)
    } else {
        blendOpaque(tokens.colors.accent, 0.03f, baseBg)
    }
    val surface = baseBg
    val ink = tokens.colors.inkPrimary.copy(alpha = 1f)
    val inkSoft = tokens.colors.inkSecondary.copy(alpha = 1f)
    val accent = tokens.colors.accent.copy(alpha = 1f)
    val accentSoft = blendOpaque(accent, if (night) 0.16f else 0.12f, diagramBg)
    val accentBorder = blendOpaque(accent, if (night) 0.44f else 0.38f, diagramBg)
    val nodeFill = if (night) {
        blendOpaque(Color.White, 0.06f, diagramBg)
    } else {
        Color.White
    }
    val edgeStroke = blendOpaque(inkSoft, if (night) 0.82f else 0.78f, diagramBg)
    val clusterBg = if (night) {
        blendOpaque(accent, 0.06f, diagramBg)
    } else {
        blendOpaque(accent, 0.055f, diagramBg)
    }
    val clusterBorder = blendOpaque(accent, if (night) 0.36f else 0.34f, diagramBg)
    val edgeLabelBg = if (night) {
        blendOpaque(Color.White, 0.05f, diagramBg)
    } else {
        blendOpaque(Color.White, 0.90f, diagramBg)
    }
    val rule = blendOpaque(tokens.colors.divider.copy(alpha = 1f), if (night) 0.32f else 0.22f, diagramBg)

    val hex = MermaidPaletteHex(
        bg = composeColorToRgbHex(diagramBg),
        surface = composeColorToRgbHex(surface),
        ink = composeColorToRgbHex(ink),
        inkSoft = composeColorToRgbHex(inkSoft),
        accent = composeColorToRgbHex(accent),
        accentSoft = composeColorToRgbHex(accentSoft),
        accentBorder = composeColorToRgbHex(accentBorder),
        nodeFill = composeColorToRgbHex(nodeFill),
        nodeStroke = composeColorToRgbHex(accent),
        edgeStroke = composeColorToRgbHex(edgeStroke),
        clusterBg = composeColorToRgbHex(clusterBg),
        clusterBorder = composeColorToRgbHex(clusterBorder),
        edgeLabelBg = composeColorToRgbHex(edgeLabelBg),
        rule = composeColorToRgbHex(rule),
    )
    return hex to diagramBg.toArgb()
}

private object MermaidCardTemplateCache {
    @Volatile
    private var cached: String? = null

    fun load(context: android.content.Context): String? {
        cached?.let { return it }
        val loaded = runCatching {
            context.applicationContext.assets
                .open("architecture-reader/mermaid-card.html")
                .bufferedReader()
                .use { it.readText() }
        }.getOrNull()
        if (loaded != null) cached = loaded
        return loaded
    }
}

@Composable
internal fun PocketMarkdownMermaidCard(
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    block: ExtractedCodeBlock,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = LocalUiSkinTokens.current
    val isNight = skinTokens.night
    val blockKey = remember(block.code) { "mmd:${block.code.length}:${block.code.hashCode()}" }
    val kind = remember(block.code) { detectMermaidDiagramKind(block.code) }
    val kindLabel = stringResource(mermaidKindLabelRes(kind))
    val headerTitle = stringResource(R.string.chat_mermaid_title_fmt, kindLabel)
    val langTag = remember(context) {
        val loc = context.resources.configuration.locales[0] ?: Locale.getDefault()
        if (loc.language.equals("zh", ignoreCase = true)) "zh" else "en"
    }

    var showSource by rememberSaveable(blockKey) { mutableStateOf(false) }
    var wrapLines by rememberSaveable(blockKey) { mutableStateOf(true) }
    var copied by remember { mutableStateOf(false) }
    var renderError by remember(blockKey) { mutableStateOf<String?>(null) }
    var rendered by remember(blockKey, isNight) { mutableStateOf(false) }
    var lightboxOpen by remember { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    val (paletteHex, diagramBgArgb) = remember(
        isNight,
        skinTokens.palette,
        skinTokens.colors.cardBg,
        skinTokens.colors.modalBg,
        skinTokens.colors.accent,
        skinTokens.colors.inkPrimary,
    ) {
        resolveMermaidPalette(skinTokens)
    }

    val templateHtml = remember(context) { MermaidCardTemplateCache.load(context) }
    val inlineHtml = remember(templateHtml, block.code, isNight, langTag, paletteHex) {
        templateHtml?.let { tpl ->
            prepareMermaidDiagramHtml(
                templateHtml = tpl,
                sourceCode = block.code,
                mode = MermaidRenderMode.INLINE,
                night = isNight,
                lang = langTag,
                palette = paletteHex,
            )
        }
    }

    val cardShape = skinTokens.shapes.card
    val surfaceMod = with(provider) {
        Modifier.codeBlockSurface(tokens = skinTokens, shape = cardShape)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .excludeMessageTuck()
            .then(surfaceMod),
    ) {
        // Header bar: Mermaid kind + Source/Diagram toggle + Copy + Fullscreen
        DisableSelection {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(skinTokens.colors.insetBg)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = headerTitle,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = skinTokens.colors.inkPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (showSource || renderError != null) {
                    Box(
                        modifier = with(provider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = if (wrapLines) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                                selected = wrapLines,
                                shape = skinTokens.shapes.badge,
                            )
                        }
                            .clickable { wrapLines = !wrapLines }
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                    ) {
                        Text(
                            text = stringResource(if (wrapLines) R.string.chat_code_wrap_lines else R.string.chat_code_scroll_lines),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (wrapLines) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                        )
                    }
                }
                if (inlineHtml != null && renderError == null) {
                    Box(
                        modifier = with(provider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = if (showSource) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                                selected = showSource,
                                shape = skinTokens.shapes.badge,
                            )
                        }
                            .clickable { showSource = !showSource }
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                    ) {
                        Text(
                            text = stringResource(if (showSource) R.string.chat_mermaid_view_diagram else R.string.chat_mermaid_view_source),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (showSource) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                        )
                    }
                }
                Box(
                    modifier = with(provider) {
                        Modifier.tintedBadgeSurface(
                            tokens = skinTokens,
                            tone = if (copied) skinTokens.colors.live else skinTokens.colors.inkSecondary,
                            selected = copied,
                            shape = skinTokens.shapes.badge,
                        )
                    }
                        .clickable {
                            clipboard.setText(AnnotatedString(block.code))
                            copied = true
                        }
                        .padding(horizontal = 8.dp, vertical = 2.5.dp),
                ) {
                    Text(
                        text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (copied) skinTokens.colors.live else skinTokens.colors.inkPrimary,
                    )
                }
                if (!showSource && inlineHtml != null && renderError == null) {
                    Box(
                        modifier = with(provider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = skinTokens.colors.accent,
                                selected = true,
                                shape = skinTokens.shapes.badge,
                            )
                        }
                            .clickable { lightboxOpen = true }
                            .padding(horizontal = 8.dp, vertical = 2.5.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.chat_mermaid_fullscreen),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = skinTokens.colors.accent,
                        )
                    }
                }
            }
        }

        provider.ChromeDivider(skinTokens)

        if (showSource || inlineHtml == null || renderError != null) {
            if (renderError != null) {
                DisableSelection {
                    Text(
                        text = stringResource(R.string.chat_mermaid_render_fallback_note),
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = skinTokens.colors.warn,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(skinTokens.colors.insetBg)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            MermaidRawSourceBody(
                code = block.code,
                wrapLines = wrapLines,
                inkColor = skinTokens.colors.inkPrimary,
            )
        } else {
            DisableSelection {
                BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                    val availWidthDp = maxWidth.value.coerceAtLeast(180f)
                    val widthBucket = ((availWidthDp / 24f).toInt() * 24).coerceAtLeast(180)
                    var targetHeightDp by remember(blockKey, isNight, widthBucket) {
                        mutableFloatStateOf(
                            MermaidMeasuredHeightCache.get(block.code, isNight, widthBucket) ?: 200f
                        )
                    }
                    val animatedHeight by animateDpAsState(
                        targetValue = targetHeightDp.dp,
                        animationSpec = tween(durationMillis = 160),
                        label = "mermaid_inline_height",
                    )
                    val contentAlpha by animateFloatAsState(
                        targetValue = if (rendered) 1f else 0f,
                        animationSpec = tween(durationMillis = 160),
                        label = "mermaid_inline_alpha",
                    )
                    val callbacks = remember(blockKey, isNight, widthBucket, availWidthDp) {
                        MermaidSandboxCallbacks(
                            onRendered = { _, renderedH, natW, natH ->
                                val clamped = clampInlineMermaidHeightDp(
                                    reportedHeightCss = renderedH,
                                    naturalWidth = natW,
                                    naturalHeight = natH,
                                    availableWidthDp = availWidthDp,
                                )
                                MermaidMeasuredHeightCache.put(block.code, isNight, widthBucket, clamped)
                                targetHeightDp = clamped
                                rendered = true
                            },
                            onError = { msg ->
                                renderError = msg.ifBlank { "render_error" }
                            },
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(animatedHeight)
                            .background(Color(diagramBgArgb)),
                    ) {
                        OfflineSandboxWebView(
                            profile = SandboxProfile.MERMAID_DIAGRAM,
                            documentHtml = inlineHtml,
                            stableKey = "$blockKey:$isNight:$langTag:${paletteHex.accent}",
                            backgroundColorArgb = diagramBgArgb,
                            modifier = Modifier
                                .fillMaxSize()
                                .alpha(contentAlpha),
                            enablePinchZoom = false,
                            useWideViewPort = false,
                            interactiveTouch = false,
                            mermaidCallbacks = callbacks,
                            onRenderFailure = {
                                renderError = "webview_error"
                            },
                        )
                        if (!rendered) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = stringResource(R.string.chat_mermaid_rendering),
                                    fontSize = 11.5.sp,
                                    color = skinTokens.colors.inkSecondary,
                                )
                            }
                        }
                        // Transparent Compose click catcher keeps LazyColumn vertical flings 100% native
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clickable { lightboxOpen = true },
                        )
                    }
                }

                provider.ChromeDivider(skinTokens)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(skinTokens.colors.insetBg)
                        .clickable { lightboxOpen = true }
                        .padding(horizontal = 10.dp, vertical = 5.5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(R.string.chat_mermaid_inline_hint),
                        fontSize = 10.5.sp,
                        color = skinTokens.colors.inkSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = "⤢",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = skinTokens.colors.accent,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }

    if (lightboxOpen && templateHtml != null) {
        val lightboxHtml = remember(templateHtml, block.code, isNight, langTag, paletteHex) {
            prepareMermaidDiagramHtml(
                templateHtml = templateHtml,
                sourceCode = block.code,
                mode = MermaidRenderMode.LIGHTBOX,
                night = isNight,
                lang = langTag,
                palette = paletteHex,
            )
        }
        MermaidFullscreenLightboxDialog(
            title = headerTitle,
            sourceCode = block.code,
            lightboxHtml = lightboxHtml,
            diagramBgArgb = diagramBgArgb,
            stableKey = "lb:$blockKey:$isNight:$langTag:${paletteHex.accent}",
            onDismiss = { lightboxOpen = false },
        )
    }
}

@Composable
private fun MermaidRawSourceBody(
    code: String,
    wrapLines: Boolean,
    inkColor: Color,
) {
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 18.5.sp,
        color = inkColor,
    )
    if (wrapLines) {
        Text(
            text = code,
            style = codeStyle,
            softWrap = true,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
        )
    } else {
        val hScroll = rememberScrollState()
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .padding(horizontal = 10.dp, vertical = 9.dp),
        ) {
            Text(
                text = code,
                style = codeStyle,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun MermaidFullscreenLightboxDialog(
    title: String,
    sourceCode: String,
    lightboxHtml: String,
    diagramBgArgb: Int,
    stableKey: String,
    onDismiss: () -> Unit,
) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val clipboard = LocalClipboardManager.current
    val isNight = skinTokens.night
    var showSource by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    var failed by remember(stableKey) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1_400L)
            copied = false
        }
    }

    DisposableEffect(Unit) {
        ActiveChildLightboxTracker.onOpen()
        onDispose {
            ActiveChildLightboxTracker.onClose()
        }
    }

    val safeDismiss: () -> Unit = {
        ActiveChildLightboxTracker.markDismissing()
        onDismiss()
    }

    PocketDialog(
        onDismissRequest = safeDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        DialogBackPressInterceptor(enabled = true, onBack = safeDismiss)
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(diagramBgArgb))
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isNight
                    isAppearanceLightNavigationBars = !isNight
                }
            }
        }

        ProvideAppLanguageLocals {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(diagramBgArgb))
                    .statusBarsPadding()
                    .navigationBarsPadding(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(skinTokens.colors.cardBg.compositeOver(Color(diagramBgArgb)))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = title,
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = skinTokens.colors.inkPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.chat_mermaid_lightbox_hint),
                            fontSize = 11.sp,
                            color = skinTokens.colors.inkSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = if (showSource) skinTokens.colors.accent else skinTokens.colors.inkSecondary,
                                selected = showSource,
                                shape = skinTokens.shapes.badge,
                            )
                        }
                            .clickable { showSource = !showSource }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(if (showSource) R.string.chat_mermaid_view_diagram else R.string.chat_mermaid_view_source),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (showSource) skinTokens.colors.accent else skinTokens.colors.inkPrimary,
                        )
                    }
                    Box(
                        modifier = with(surfaceProvider) {
                            Modifier.tintedBadgeSurface(
                                tokens = skinTokens,
                                tone = if (copied) skinTokens.colors.live else skinTokens.colors.inkSecondary,
                                selected = copied,
                                shape = skinTokens.shapes.badge,
                            )
                        }
                            .clickable {
                                clipboard.setText(AnnotatedString(sourceCode))
                                copied = true
                            }
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = stringResource(if (copied) R.string.common_copied else R.string.common_copy),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (copied) skinTokens.colors.live else skinTokens.colors.inkPrimary,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(skinTokens.colors.insetBg)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.common_close),
                            tint = skinTokens.colors.inkPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                surfaceProvider.ChromeDivider(skinTokens)

                if (showSource || failed) {
                    val vScroll = rememberScrollState()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                            .verticalScroll(vScroll)
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        SelectionContainer {
                            MermaidRawSourceBody(
                                code = sourceCode,
                                wrapLines = true,
                                inkColor = skinTokens.colors.inkPrimary,
                            )
                        }
                    }
                } else {
                    val callbacks = remember(stableKey) {
                        MermaidSandboxCallbacks(
                            onRendered = { _, _, _, _ -> },
                            onError = { failed = true },
                        )
                    }
                    OfflineSandboxWebView(
                        profile = SandboxProfile.MERMAID_DIAGRAM,
                        documentHtml = lightboxHtml,
                        stableKey = stableKey,
                        backgroundColorArgb = diagramBgArgb,
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        enablePinchZoom = false,
                        useWideViewPort = false,
                        interactiveTouch = true,
                        mermaidCallbacks = callbacks,
                        onRenderFailure = { failed = true },
                    )
                }
            }
        }
    }
}
