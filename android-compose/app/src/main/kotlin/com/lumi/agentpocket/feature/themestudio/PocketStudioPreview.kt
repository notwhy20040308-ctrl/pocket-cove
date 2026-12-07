package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.core.port.HomePresentation
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

private const val SAMPLE_SESSION_ID = "studio-sample"
private const val SAMPLE_ASSISTANT_ID = "studio-assistant"

private val previewPages = linkedMapOf(
    PocketSlot.Home to R.string.pocket_studio_sample_home,
    PocketSlot.Chat to R.string.pocket_studio_sample_chat,
    PocketSlot.Message to R.string.studio_stream_title,
    PocketSlot.Process to R.string.pocket_studio_sample_process,
    PocketSlot.Search to R.string.common_search,
    PocketSlot.Results to R.string.pocket_studio_sample_results,
    PocketSlot.Settings to R.string.common_settings,
    PocketSlot.Sheet to R.string.pocket_studio_sample_sheet,
    PocketSlot.Empty to R.string.common_empty,
    PocketSlot.Loading to R.string.common_loading,
    PocketSlot.Error to R.string.status_error
)

@Composable
internal fun PocketStudioPreview(
    pack: PocketPack, night: Boolean, palette: String, tokens: AdaptiveSheetTokens, streamPreviewRequest: Int = 0
) {
    val declaredStream = remember(pack) { pack.manifest.declaresStudioStreamPolicy() }
    var pageName by rememberSaveable {
        mutableStateOf(if (declaredStream) PocketSlot.Message.name else PocketSlot.Home.name)
    }
    var seenStreamRequest by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(streamPreviewRequest) {
        if (streamPreviewRequest != seenStreamRequest) {
            seenStreamRequest = streamPreviewRequest
            pageName = PocketSlot.Message.name
        }
    }
    val page = PocketSlot.valueOf(pageName)
    var dark by rememberSaveable(night) { mutableStateOf(night) }
    var draft by rememberSaveable { mutableStateOf("") }
    var lastSent by rememberSaveable { mutableStateOf("") }
    val submitDraft = {
        lastSent = draft.trim()
        draft = ""
    }
    val sampleTitle = stringResource(R.string.pocket_studio_sample_title)
    var query by rememberSaveable(sampleTitle) { mutableStateOf(sampleTitle) }
    val select: (PocketSlot) -> Unit = { pageName = it.name }
    val nativeSkin = builtInSkins.firstOrNull { it.id == pack.identity.baseSkin } ?: liquidGlassSkin
    val previewProvider = remember(nativeSkin.id) { PocketSkinRegistry.resolve(nativeSkin.id) }
    val previewTokens = remember(previewProvider, dark, palette) {
        previewProvider.resolveTokens(night = dark, palette = palette)
    }
    val previewUiProvider = remember(previewProvider) { PocketSurfaceToUiAdapter(previewProvider) }
    val editorialPreview = !previewTokens.floatingChrome

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        StudioSamplePicker(page, dark, palette, editorialPreview, tokens, Modifier.weight(1f), select)
        TextButton(onClick = { dark = !dark }) {
            Text(
                stringResource(if (dark) R.string.pocket_studio_sample_light else R.string.pocket_studio_sample_dark),
                color = tokens.inkMain
            )
        }
    }
    CompositionLocalProvider(
        LocalPocketPack provides pack,
        LocalPocketSurfaceProvider provides previewProvider,
        LocalPocketSkinTokens provides previewTokens,
        LocalUiSurfaceProvider provides previewUiProvider,
        LocalUiSkinTokens provides previewTokens.toUiSkinTokens(),
        LocalActiveSkinId provides nativeSkin.id,
        LocalChatSurfaces provides nativeSkin.controls,
        LocalThemePalette provides palette
    ) {
        val skin = rememberAdaptiveSheetTokens(dark, palette)
        val base = remember(editorialPreview, dark, palette, previewTokens) {
            if (editorialPreview) previewTokens.canvasBg else buildDreamBackdropSpec(palette, dark).baseGradient.first()
        }
        val radius = pack.tokens.optDouble("radiusDp", if (editorialPreview) 6.0 else 18.0).coerceIn(0.0, 32.0)
        val frameShape = RoundedCornerShape(radius.dp)
        if (page == PocketSlot.Message || (page == PocketSlot.Chat && declaredStream)) {
            // Keep the same conversation and composer mounted when the picker changes sample.
            Column(Modifier.fillMaxWidth().testTag("studio-sample-${page.wire}")) {
                StudioStreamSample(
                    dark, palette, skin, frameShape, base, lastSent,
                    onEditSample = { text ->
                        draft = text
                        select(PocketSlot.Chat)
                    }
                ) { replayReply ->
                    if (declaredStream) {
                        StudioComposer(draft, { draft = it }, dark, frameShape, skin) {
                            submitDraft()
                            replayReply()
                        }
                    }
                }
            }
            return@CompositionLocalProvider
        }
        val paintPage = studioUsesPackPaint(page, dark)
        val processPresentation = if (page == PocketSlot.Process) {
            val fallback = TurnProcessPresentation.fromWire(pack.layout(PocketSlot.Process)?.optString("presentation"))
            pocketPresentation(TurnProcessPresentation.entries, fallback)
        } else null
        val insetSheet = page == PocketSlot.Sheet || processPresentation == TurnProcessPresentation.Sheet
        val window = if (insetSheet) Modifier.padding(start = 10.dp, top = 14.dp, end = 10.dp, bottom = 10.dp)
            else Modifier
        val nativeSheet = if (insetSheet && !paintPage) Modifier.background(skin.cardBg, frameShape) else Modifier

        Box(
            Modifier.fillMaxWidth().padding(top = 8.dp).clip(frameShape).background(base)
        ) {
            if (!paintPage && (page == PocketSlot.Home || page == PocketSlot.Chat)) {
                if (editorialPreview) JournalBackdrop(dark, Modifier.matchParentSize())
                else DreamyStaticBackdrop(dark, palette, Modifier.matchParentSize())
            }
            Box(Modifier.fillMaxWidth().then(window).then(nativeSheet)) {
                PocketPackSurface(
                    projection = PackSlotProjection(
                        page, if (page == PocketSlot.Process) SAMPLE_ASSISTANT_ID else SAMPLE_SESSION_ID,
                        mapOf("title" to sampleTitle)
                    ),
                    dark = dark,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    val colors = studioSampleColors(skin, paintPage)
                    Column(
                        Modifier.fillMaxWidth().testTag("studio-sample-${page.wire}").padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(9.dp)
                    ) {
                        when (page) {
                            PocketSlot.Home -> {
                                val fallback = HomePresentation.fromPreset(pack.layout(PocketSlot.Home)?.optString("presentation"))
                                val presentation = pocketPresentation(HomePresentation.entries, fallback)
                                Text(
                                    stringResource(R.string.pocket_studio_sample_recent),
                                    color = colors.ink,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                StudioHomeSession(
                                    presentation, sampleTitle, frameShape, colors,
                                    if (paintPage) Color.Transparent else skin.cardBg,
                                    onOpen = { select(PocketSlot.Chat) }
                                )
                            }
                            PocketSlot.Chat -> {
                                Text(sampleTitle, color = colors.ink, style = MaterialTheme.typography.titleSmall)
                                StudioMessage(
                                    text = lastSent.ifBlank { stringResource(R.string.pocket_studio_sample_user) },
                                    user = true, dark = dark, shape = frameShape, tokens = skin
                                )
                                StudioMessage(
                                    text = stringResource(R.string.pocket_studio_sample_reply),
                                    user = false, dark = dark, shape = frameShape, tokens = skin,
                                    onOpenProcess = { select(PocketSlot.Process) }
                                )
                                StudioComposer(draft, { draft = it }, dark, frameShape, skin, onSend = submitDraft)
                            }
                            PocketSlot.Process -> StudioProcessSample(insetSheet, colors)
                            PocketSlot.Search -> StudioSampleSearch(query, { query = it }, frameShape, colors) {
                                select(if (sampleTitle.contains(query.trim(), ignoreCase = true)) PocketSlot.Results else PocketSlot.Empty)
                            }
                            PocketSlot.Results -> StudioSampleResults(sampleTitle, colors) { select(PocketSlot.Chat) }
                            PocketSlot.Settings -> StudioSampleSettings(dark, colors, { dark = it }) {
                                select(PocketSlot.Sheet)
                            }
                            PocketSlot.Sheet -> StudioSampleSheet(sampleTitle, colors) { select(PocketSlot.Settings) }
                            PocketSlot.Empty, PocketSlot.Loading, PocketSlot.Error -> StudioSampleStatus(page, colors, select)
                            PocketSlot.Message, PocketSlot.Composer -> Unit
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioSamplePicker(
    selected: PocketSlot,
    dark: Boolean,
    palette: String,
    paper: Boolean,
    tokens: AdaptiveSheetTokens,
    modifier: Modifier,
    onSelect: (PocketSlot) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("studio-sample-picker")) {
            Text(stringResource(previewPages.getValue(selected)), color = tokens.inkMain)
            Icon(Icons.Filled.ArrowDropDown, stringResource(R.string.pocket_studio_sample), tint = tokens.inkSub)
        }
        AdaptiveDropdownMenu(expanded, { expanded = false }, dark, palette, paper = paper) {
            for ((slot, label) in previewPages) {
                AdaptiveDropdownMenuItem(
                    label = stringResource(label),
                    modifier = Modifier.testTag("studio-select-${slot.wire}"),
                    emphasized = selected == slot,
                    onClick = {
                        expanded = false
                        onSelect(slot)
                    }
                )
            }
        }
    }
}

@Composable
private fun StudioComposer(
    draft: String,
    onDraft: (String) -> Unit,
    dark: Boolean,
    shape: RoundedCornerShape,
    skin: AdaptiveSheetTokens,
    onSend: () -> Unit
) {
    val painted = studioUsesPackPaint(PocketSlot.Composer, dark)
    PocketPackSurface(PackSlotProjection(PocketSlot.Composer, "studio-draft"), dark, Modifier.fillMaxWidth()) {
        val colors = studioSampleColors(skin, painted)
        Row(
            Modifier.fillMaxWidth().testTag("studio-sample-composer").padding(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            StudioSampleInput(
                draft, onDraft, stringResource(R.string.pocket_studio_sample_draft), shape, colors,
                Modifier.weight(1f).testTag("studio-composer-field")
            )
            Button(
                onClick = onSend,
                enabled = draft.isNotBlank(),
                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.onAccent)
            ) {
                Text(stringResource(R.string.pocket_studio_sample_send))
            }
        }
    }
}

@Composable
private fun StudioProcessSample(insetSheet: Boolean, colors: StudioSampleColors) {
    Column(
        Modifier.fillMaxWidth().testTag(if (insetSheet) "studio-process-sheet" else "studio-process-page"),
        verticalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(stringResource(R.string.pocket_studio_sample_process), color = colors.ink, fontWeight = FontWeight.SemiBold)
        HorizontalDivider(color = colors.edge)
        Text(stringResource(R.string.pocket_studio_sample_step_one), color = colors.ink)
        Text(stringResource(R.string.pocket_studio_sample_step_two), color = colors.ink)
    }
}

@Composable
private fun StudioHomeSession(
    presentation: HomePresentation,
    title: String,
    shape: RoundedCornerShape,
    colors: StudioSampleColors,
    nativePanel: Color,
    onOpen: () -> Unit
) {
    if (presentation == HomePresentation.INDEX) {
        Column(Modifier.fillMaxWidth().testTag("studio-home-index")) {
            HorizontalDivider(color = colors.edge)
            StudioSessionSummary(
                title, colors,
                Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(horizontal = 10.dp, vertical = 7.dp)
            )
            HorizontalDivider(color = colors.edge)
        }
    } else {
        Column(
            Modifier.fillMaxWidth().testTag("studio-home-cards").background(nativePanel, shape)
                .border(0.5.dp, colors.edge, shape).padding(horizontal = 10.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StudioSessionSummary(title, colors)
            TextButton(onClick = onOpen) {
                Text(stringResource(R.string.pocket_studio_sample_open_chat), color = colors.ink)
            }
        }
    }
}

@Composable
private fun StudioMessage(
    text: String,
    user: Boolean,
    dark: Boolean,
    shape: RoundedCornerShape,
    tokens: AdaptiveSheetTokens,
    onOpenProcess: (() -> Unit)? = null
) {
    val message = remember(user) {
        PocketModels.TurnNode().apply {
            id = if (user) "studio-user" else SAMPLE_ASSISTANT_ID
            role = if (user) "user" else "assistant"
            status = "final"
        }
    }
    val native = LocalChatSurfaces.current
    val skinTokens = LocalPocketSkinTokens.current
    val editorialSurface = !skinTokens.floatingChrome
    val style = currentChatPackBubbleStyle()
    val paperInk = remember(dark) {
        PocketSkinRegistry.resolveTokens(skinId = "paper_journal", night = dark).inkPrimary
    }
    val nativeInk = when {
        user && style.userUsesAccentSurface(editorialSurface) -> glassUserMessageInk(dark)
        editorialSurface || style == ChatPackBubbleStyle.PaperNote -> paperInk
        else -> tokens.inkMain
    }
    val width = if (user) skinTokens.userBubbleMaxWidthFraction else 1f
    Box(Modifier.fillMaxWidth(), contentAlignment = if (user) Alignment.CenterEnd else Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth(width).testTag(message.id)) {
            ChatPackMessageSurface(
                sessionId = SAMPLE_SESSION_ID,
                node = message,
                dark = dark,
                interactive = onOpenProcess != null,
                ownsGesture = { true },
                dispatch = {
                    if (onOpenProcess == null) false
                    else {
                        onOpenProcess()
                        true
                    }
                }
            ) {
                val paintMessage = LocalChatMessagePackPaint.current
                val ink = if (paintMessage) LocalContentColor.current else nativeInk
                Box {
                    if (!paintMessage) {
                        Box(Modifier.matchParentSize().then(
                            style.messageSurface(native, shape, dark, user, tokens.accent, highlighted = false)
                        ))
                    }
                    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 9.dp)) {
                        Text(text, color = ink)
                        if (onOpenProcess != null) {
                            TextButton(onClick = onOpenProcess) {
                                Text(stringResource(R.string.pocket_studio_sample_view_process), color = ink)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun studioUsesPackPaint(slot: PocketSlot, dark: Boolean): Boolean {
    val pack = LocalPocketPack.current
    val renderer = LocalPocketRenderer.current
    return remember(pack, renderer, slot, dark) { renderer != null && pack?.materialRecipe(slot, dark) != null }
}
