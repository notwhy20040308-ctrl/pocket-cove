package com.lumi.agentpocket

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DOCUMENT_REFRESH_MS = 1_500L

private data class StudioNotice(@param:StringRes val message: Int, val detail: String? = null)

@Composable
internal fun PocketPackStudioPanel(
    studio: PocketPackStudio,
    night: Boolean,
    palette: String,
    activeSkinId: String,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    // Capture the Activity lifecycle before the sheet mounts its own dialog window.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    var showPreview by rememberSaveable { mutableStateOf(studio.candidate != null) }
    var showMenu by remember { mutableStateOf(false) }
    var liveDocument by rememberSaveable { mutableStateOf<Uri?>(null) }
    var pendingExport by remember { mutableStateOf<PocketPack?>(null) }
    var exportDigest by rememberSaveable { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<PocketStudioDraft?>(null) }
    var workingCopy by remember { mutableStateOf<Pair<String, PocketStudioDraft>?>(null) }
    var streamPreviewRequest by rememberSaveable { mutableIntStateOf(0) }
    val previewState = rememberSaveableStateHolder()
    var aiInput by remember { mutableStateOf<String?>(null) }
    var authorDraft by remember { mutableStateOf<PocketStudioAuthorDraft?>(null) }
    var authorSource by remember { mutableStateOf<PocketPack?>(null) }
    var notice by remember { mutableStateOf<StudioNotice?>(null) }
    var invalidPreview by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var committing by remember { mutableStateOf(false) }
    var closeAfterCommit by remember { mutableStateOf(false) }
    val selected = studio.candidate
    val current = studio.active ?: studio.choices.firstOrNull {
        it.origin == PackOrigin.Builtin && it.identity.baseSkin == activeSkinId
    }
    val shown = selected ?: current ?: studio.choices.firstOrNull()
    val editing = draft != null || aiInput != null || authorDraft != null

    fun authorSources() = listOfNotNull(authorSource, studio.candidate, studio.active) + studio.choices

    fun submit(mutation: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        committing = mutation
        scope.launch {
            try {
                if (mutation) withContext(NonCancellable) { action() } else action()
            } finally {
                busy = false
                committing = false
            }
        }
    }

    fun previewResult(result: Result<Boolean>, previousPolicy: StreamPolicy = shown?.streamPolicy ?: StreamPolicy.Native) {
        invalidPreview = result.getOrNull() != true
        notice = when (val error = result.exceptionOrNull()) {
            null -> null
            is PocketStudioSizeException -> StudioNotice(R.string.pocket_studio_too_large)
            is PocketStudioSourceMissingException -> StudioNotice(R.string.pocket_studio_author_missing_source)
            else -> StudioNotice(R.string.pocket_studio_invalid, error.message)
        }
        if (!invalidPreview) {
            showPreview = true
            val policy = studio.candidate?.streamPolicy
            if (policy != null && policy != previousPolicy) streamPreviewRequest++
        }
    }

    fun clearCandidate() {
        liveDocument = null
        invalidPreview = false
        notice = null
        workingCopy = null
        studio.cancel()
    }

    fun holdLastPreview() {
        invalidPreview = false
        notice = null
        val pack = studio.candidate
        if (pack == null) studio.cancel() else studio.preview(pack)
    }

    fun dismiss() {
        if (committing) {
            closeAfterCommit = true
        } else {
            clearCandidate()
            onClose()
        }
    }

    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) submit {
            liveDocument = null
            notice = null
            val read = pocketStudioResult { readPocketStudioDocument(context, uri) }
            val bytes = read.getOrNull()
            if (bytes == null) {
                invalidPreview = true
                notice = StudioNotice(if (read.exceptionOrNull() is PocketStudioSizeException) {
                    R.string.pocket_studio_too_large
                } else R.string.pocket_studio_read_failed)
            } else previewResult(pocketStudioResult { previewPocketStudioDocument(studio, bytes, authorSources()) })
        }
    }
    val openImport = { importPicker.launch(arrayOf("*/*")) }
    val livePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            invalidPreview = true
            notice = null
            showPreview = true
            liveDocument = uri
        }
    }
    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(POCKET_STUDIO_MIME)) { uri ->
        val pack = pendingExport ?: (listOfNotNull(studio.candidate, studio.active) + studio.choices)
            .firstOrNull { it.digest == exportDigest }
        pendingExport = null
        exportDigest = null
        if (uri != null) submit {
            val saved = pack != null && pocketStudioResult { exportPocketStudioPack(context, uri, pack) }.isSuccess
            notice = StudioNotice(if (saved) R.string.pocket_studio_exported else R.string.pocket_studio_export_failed)
        }
    }

    LaunchedEffect(studio.candidate?.digest) {
        if (studio.candidate != null) showPreview = true
    }
    LaunchedEffect(committing, closeAfterCommit) {
        if (!committing && closeAfterCommit) dismiss()
    }
    LaunchedEffect(studio, lifecycle, liveDocument) {
        val uri = liveDocument ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var previous: String? = null
            while (isActive && liveDocument == uri) {
                val read = pocketStudioResult {
                    val bytes = readPocketStudioDocument(context, uri)
                    val digest = withContext(Dispatchers.IO) { pocketStudioFingerprint(bytes) }
                    bytes to digest
                }
                if (liveDocument != uri) break
                val snapshot = read.getOrNull()
                if (snapshot == null) {
                    previous = null
                    invalidPreview = true
                    notice = StudioNotice(if (read.exceptionOrNull() is PocketStudioSizeException) {
                        R.string.pocket_studio_too_large
                    } else R.string.pocket_studio_read_failed)
                } else if (snapshot.second != previous) {
                    previous = snapshot.second
                    val previousPolicy = studio.candidate?.streamPolicy ?: current?.streamPolicy ?: StreamPolicy.Native
                    val parsed = pocketStudioResult { previewPocketStudioDocument(studio, snapshot.first, authorSources()) }
                    if (liveDocument == uri) previewResult(parsed, previousPolicy)
                }
                delay(DOCUMENT_REFRESH_MS)
            }
        }
    }

    fun back() {
        if (committing) return
        if (editing) {
            if (!busy) {
                draft = null
                aiInput = null
                authorDraft = null
                holdLastPreview()
            }
        } else {
            dismiss()
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = ::dismiss, night = night, palette = palette, contentColor = tokens.inkMain,
        interceptBackPress = editing || committing, onBackPress = ::back,
        windowBlur = false, animateEntrance = !LocalReduceMotion.current
    ) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.9f).imePadding().padding(horizontal = 16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(when {
                        draft != null -> R.string.pocket_studio_edit
                        authorDraft != null -> R.string.pocket_studio_author
                        aiInput != null -> R.string.pocket_studio_ai
                        else -> R.string.pocket_studio_title
                    }),
                    modifier = Modifier.weight(1f), color = tokens.inkMain,
                    style = MaterialTheme.typography.titleLarge
                )
                if (!editing) {
                    Box {
                        IconButton(enabled = !busy, onClick = { showMenu = true }) {
                            Icon(Icons.Filled.MoreVert, stringResource(R.string.pocket_studio_actions), tint = tokens.inkMain)
                        }
                        AdaptiveDropdownMenu(showMenu, { showMenu = false }, night, palette) {
                            if (showPreview && shown != null) {
                                StudioMenuItem(R.string.pocket_studio_import, { showMenu = false }, onClick = openImport)
                            }
                            StudioMenuItem(
                                if (liveDocument == null) R.string.pocket_studio_live else R.string.pocket_studio_stop_live,
                                { showMenu = false }
                            ) {
                                if (liveDocument == null) livePicker.launch(arrayOf("*/*"))
                                else {
                                    liveDocument = null
                                    holdLastPreview()
                                }
                            }
                            StudioMenuItem(R.string.pocket_studio_author, { showMenu = false }, shown != null) {
                                shown?.let { pack ->
                                    liveDocument = null
                                    notice = null
                                    authorDraft = PocketStudioAuthorDraft(pack)
                                }
                            }
                            StudioMenuItem(R.string.pocket_studio_ai, { showMenu = false }) {
                                liveDocument = null
                                notice = null
                                aiInput = ""
                            }
                            StudioMenuItem(R.string.pocket_studio_export, { showMenu = false }, shown != null) {
                                shown?.let { pack ->
                                    pendingExport = pack
                                    exportDigest = pack.digest
                                    exportPicker.launch(pocketStudioFilename(pack))
                                }
                            }
                            StudioMenuItem(R.string.pocket_studio_share, { showMenu = false }, shown != null) {
                                shown?.let { pack ->
                                    submit {
                                        val result = pocketStudioResult { sharePocketStudioPack(context, pack) }
                                        notice = if (result.isSuccess) null else StudioNotice(R.string.pocket_studio_share_failed)
                                    }
                                }
                            }
                            StudioMenuItem(R.string.pocket_studio_undo, { showMenu = false }, studio.canUndo) {
                                submit(mutation = true) {
                                    liveDocument = null
                                    notice = null
                                    studio.undo()
                                    invalidPreview = false
                                    studio.error?.let { notice = StudioNotice(R.string.pocket_studio_undo_failed, it) }
                                }
                            }
                        }
                    }
                }
                AdaptiveSheetCloseButton(night, tokens.inkMain, ::back)
            }

            val status = notice ?: studio.error?.let { StudioNotice(R.string.pocket_studio_invalid, it) }
            status?.let { StudioStatus(it, tokens) }

            val editDraft = draft
            val pasted = aiInput
            val author = authorDraft
            when {
                editDraft != null -> {
                    StudioDraftFields(editDraft, tokens, night, palette, Modifier.weight(1f), !busy) { draft = it }
                    StudioFooter(tokens, busy, ::back, R.string.pocket_studio_refresh_preview) {
                        submit {
                            val result = pocketStudioResult {
                                val archive = withContext(Dispatchers.IO) { editDraft.archive() }
                                studio.preview(archive)
                            }
                            previewResult(result)
                            if (result.getOrNull() == true) {
                                workingCopy = studio.candidate?.let { it.digest to editDraft }
                                draft = null
                            }
                        }
                    }
                }
                author != null -> {
                    val label = stringResource(R.string.pocket_studio_author)
                    val instructions = stringResource(R.string.pocket_studio_author_instructions) + "\n\n" +
                        stringResource(R.string.studio_stream_author_instructions, studioStreamPolicyChoices)
                    StudioAuthorEditor(
                        author, tokens, Modifier.weight(1f), !busy,
                        onEdit = { authorDraft = author.copy(style = it.take(POCKET_STUDIO_STYLE_LIMIT)) },
                        onPaste = {
                            notice = null
                            authorDraft = null
                            aiInput = ""
                        }
                    ) { share ->
                        submit {
                            notice = null
                            val delivered = pocketStudioResult {
                                val request = withContext(Dispatchers.IO) { author.request(instructions) }
                                if (share) sharePocketStudioAuthorRequest(context, label, request)
                                else copyPocketStudioAuthorRequest(context, label, request)
                            }
                            notice = when (delivered.exceptionOrNull()) {
                                null -> {
                                    authorSource = author.source
                                    if (share) null else StudioNotice(R.string.pocket_studio_request_copied)
                                }
                                is PocketStudioSizeException -> StudioNotice(R.string.pocket_studio_too_large)
                                else -> StudioNotice(R.string.pocket_studio_request_failed)
                            }
                        }
                    }
                }
                pasted != null -> {
                    StudioField(
                        pasted, R.string.pocket_studio_ai_json, tokens,
                        Modifier.weight(1f).fillMaxWidth(), singleLine = false, monospaced = true, enabled = !busy
                    ) { next ->
                        if (next.length <= POCKET_STUDIO_PASTE_LIMIT) aiInput = next
                        else notice = StudioNotice(R.string.pocket_studio_too_large)
                    }
                    StudioFooter(tokens, busy || pasted.isBlank(), ::back, R.string.pocket_studio_refresh_preview) {
                        submit {
                            val result = pocketStudioResult {
                                val sources = authorSources()
                                val archive = withContext(Dispatchers.IO) { pocketStudioAiCandidate(pasted, sources) }
                                studio.preview(archive)
                            }
                            previewResult(result)
                            if (result.getOrNull() == true) aiInput = null
                        }
                    }
                }
                else -> {
                    PocketStudioTabs(
                        listOf(false to R.string.pocket_studio_library, true to R.string.pocket_studio_preview),
                        showPreview, tokens, onSelect = { showPreview = it }
                    )
                    if (showPreview && shown != null) {
                        Column(
                            Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                                .padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            StudioPackTitle(shown, current, tokens)
                            if (liveDocument != null) {
                                StudioStatus(StudioNotice(R.string.pocket_studio_live_running), tokens)
                            }
                            previewState.SaveableStateProvider("theme-preview") {
                                PocketStudioPreview(shown, night, palette, tokens, streamPreviewRequest)
                            }
                        }
                        val copyName = stringResource(R.string.pocket_studio_copy_name, packTitle(shown).limitPackLabel(36))
                        val existingCopy = workingCopy?.takeIf { it.first == selected?.digest }?.second
                        StudioFooter(
                            tokens, busy || selected == null || invalidPreview, ::clearCandidate,
                            R.string.pocket_studio_apply,
                            extra = {
                                TextButton(enabled = !busy, onClick = {
                                    liveDocument = null
                                    notice = null
                                    draft = existingCopy ?: PocketStudioDraft.copyOf(shown, copyName)
                                }) {
                                    Text(
                                        stringResource(if (existingCopy == null) R.string.pocket_studio_edit else R.string.pocket_studio_edit_again),
                                        color = tokens.inkMain
                                    )
                                }
                            },
                            showCancel = selected != null || liveDocument != null || invalidPreview,
                            cancelEnabled = !busy
                        ) {
                            submit(mutation = true) {
                                notice = null
                                notice = if (studio.apply()) StudioNotice(R.string.pocket_studio_applied)
                                    else StudioNotice(R.string.pocket_studio_apply_failed, studio.error)
                            }
                        }
                    } else {
                        TextButton(enabled = !busy, onClick = openImport) {
                            Text(stringResource(R.string.pocket_studio_import), color = tokens.inkMain)
                        }
                        StudioLibrary(studio.choices, current, selected, tokens, !busy, Modifier.weight(1f)) { pack ->
                            liveDocument = null
                            notice = null
                            invalidPreview = false
                            studio.preview(pack)
                            if (pack.streamPolicy != StreamPolicy.Native) streamPreviewRequest++
                            showPreview = true
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StudioAuthorEditor(
    draft: PocketStudioAuthorDraft,
    tokens: AdaptiveSheetTokens,
    modifier: Modifier,
    enabled: Boolean,
    onEdit: (String) -> Unit,
    onPaste: () -> Unit,
    onDeliver: (share: Boolean) -> Unit
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(packTitle(draft.source), color = tokens.inkMain, fontWeight = FontWeight.SemiBold)
        StudioField(
            draft.style, R.string.pocket_studio_author_style, tokens, Modifier.fillMaxWidth().weight(1f),
            singleLine = false, enabled = enabled, onChange = onEdit
        )
        TextButton(onClick = onPaste, enabled = enabled) {
            Text(stringResource(R.string.pocket_studio_ai), color = tokens.inkMain)
        }
        HorizontalDivider(thickness = 0.6.dp, color = tokens.edge)
        FlowRow(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.End
        ) {
            val canDeliver = enabled && draft.style.isNotBlank()
            TextButton(onClick = { onDeliver(false) }, enabled = canDeliver) {
                Text(stringResource(R.string.pocket_studio_copy_request), color = tokens.inkMain)
            }
            Button(
                onClick = { onDeliver(true) }, enabled = canDeliver,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.inkMain, contentColor = tokens.cardBg.copy(alpha = 1f)
                )
            ) {
                Text(stringResource(R.string.pocket_studio_share_request))
            }
        }
    }
}

@Composable
internal fun <T> PocketStudioTabs(
    items: List<Pair<T, Int>>,
    selected: T,
    tokens: AdaptiveSheetTokens,
    onSelect: (T) -> Unit
) {
    val shape = if (!tokens.skinTokens.floatingChrome) RoundedCornerShape(6.dp) else CircleShape
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((value, label) in items) {
            val active = value == selected
            Box(
                Modifier.weight(1f).heightIn(min = 45.dp).clip(shape)
                    .background(if (active) tokens.insetBg else Color.Transparent)
                    .selectable(active, role = Role.Tab) { onSelect(value) }.padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    stringResource(label), color = if (active) tokens.inkMain else tokens.inkSub,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
}

@Composable
private fun StudioLibrary(
    packs: List<PocketPack>, current: PocketPack?, selected: PocketPack?, tokens: AdaptiveSheetTokens,
    enabled: Boolean, modifier: Modifier, onPick: (PocketPack) -> Unit
) {
    LazyColumn(modifier.fillMaxWidth()) {
        items(packs, key = { it.digest }) { pack ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp)
                    .selectable(selected?.digest == pack.digest, enabled = enabled, role = Role.RadioButton) { onPick(pack) }
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) { StudioPackTitle(pack, current, tokens) }
                if (selected?.digest == pack.digest) {
                    Icon(Icons.Filled.Check, null, Modifier.size(20.dp), tint = tokens.inkMain)
                }
            }
            HorizontalDivider(thickness = 0.6.dp, color = tokens.edge)
        }
    }
}

@Composable
private fun StudioPackTitle(pack: PocketPack, current: PocketPack?, tokens: AdaptiveSheetTokens) {
    Text(packTitle(pack), color = tokens.inkMain, fontWeight = FontWeight.SemiBold, maxLines = 2,
        overflow = TextOverflow.Ellipsis)
    val origin = stringResource(when (pack.origin) {
        PackOrigin.Builtin -> R.string.pocket_studio_builtin
        PackOrigin.Personal -> R.string.pocket_studio_personal
        PackOrigin.Signed -> R.string.pocket_studio_signed
    })
    val metadata = if (current?.digest == pack.digest) {
        stringResource(R.string.pocket_studio_current, origin, pack.identity.version)
    } else stringResource(R.string.pocket_studio_pack_meta, origin, pack.identity.version)
    Text(metadata, color = tokens.inkSub, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun packTitle(pack: PocketPack): String = when {
    pack.origin != PackOrigin.Builtin -> pack.identity.name
    pack.identity.baseSkin == "paper_journal" -> stringResource(R.string.skin_paper_journal_title)
    pack.identity.baseSkin == "liquid_glass" -> stringResource(R.string.skin_liquid_glass_title)
    else -> pack.identity.name
}

@Composable
private fun StudioMenuItem(@StringRes title: Int, dismiss: () -> Unit, enabled: Boolean = true, onClick: () -> Unit) {
    AdaptiveDropdownMenuItem(
        stringResource(title),
        onClick = {
            dismiss()
            onClick()
        },
        enabled = enabled
    )
}

@Composable
private fun StudioStatus(notice: StudioNotice, tokens: AdaptiveSheetTokens) {
    val title = stringResource(notice.message)
    val detail = notice.detail?.lineSequence()?.firstOrNull()?.trim()?.take(140).orEmpty()
    Text(
        if (detail.isBlank()) title else stringResource(R.string.pocket_studio_error_detail, title, detail),
        color = tokens.inkSub,
        style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp).semantics { liveRegion = LiveRegionMode.Polite }
    )
}

@Composable
private fun StudioFooter(
    tokens: AdaptiveSheetTokens, applyDisabled: Boolean, cancel: () -> Unit, @StringRes label: Int,
    extra: @Composable (() -> Unit)? = null, showCancel: Boolean = true, cancelEnabled: Boolean = true,
    apply: () -> Unit
) {
    HorizontalDivider(thickness = 0.6.dp, color = tokens.edge)
    FlowRow(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (showCancel) TextButton(onClick = cancel, enabled = cancelEnabled) {
            Text(stringResource(R.string.pocket_studio_cancel), color = tokens.inkMain)
        }
        extra?.invoke()
        if (showCancel || extra == null) {
            Button(
                onClick = apply, enabled = !applyDisabled,
                colors = ButtonDefaults.buttonColors(containerColor = tokens.inkMain, contentColor = tokens.cardBg.copy(alpha = 1f))
            ) { Text(stringResource(label)) }
        }
    }
}

private enum class StudioEditTab(@param:StringRes val label: Int) {
    Stream(R.string.studio_stream_tab),
    Tokens(R.string.studio_stream_appearance),
    Layouts(R.string.pocket_studio_layouts)
}

@Composable
private fun StudioDraftFields(
    draft: PocketStudioDraft, tokens: AdaptiveSheetTokens, night: Boolean, palette: String,
    modifier: Modifier, enabled: Boolean, onChange: (PocketStudioDraft) -> Unit
) {
    var tab by rememberSaveable { mutableStateOf(StudioEditTab.Stream) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StudioField(draft.name, R.string.pocket_studio_name, tokens, Modifier.fillMaxWidth(), singleLine = true, enabled = enabled) {
            onChange(draft.copy(name = it.limitPackLabel()))
        }
        PocketStudioTabs(StudioEditTab.entries.map { it to it.label }, tab, tokens, onSelect = { tab = it })
        if (tab == StudioEditTab.Stream) {
            StudioStreamFields(draft.streamPolicy, tokens, night, palette, enabled, Modifier.weight(1f)) {
                onChange(draft.copy(streamPolicy = it))
            }
        } else key(tab) {
            val showLayouts = tab == StudioEditTab.Layouts
            StudioField(
                if (showLayouts) draft.layouts else draft.tokens,
                if (showLayouts) R.string.pocket_studio_layouts else R.string.pocket_studio_tokens,
                tokens, Modifier.fillMaxWidth().weight(1f), singleLine = false, monospaced = true, enabled = enabled
            ) { value ->
                if (value.length <= POCKET_STUDIO_PASTE_LIMIT) {
                    onChange(if (showLayouts) draft.copy(layouts = value) else draft.copy(tokens = value))
                }
            }
        }
    }
}

@Composable
private fun StudioField(
    value: String, @StringRes title: Int, tokens: AdaptiveSheetTokens, modifier: Modifier,
    singleLine: Boolean, monospaced: Boolean = false, enabled: Boolean, onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier, singleLine = singleLine, enabled = enabled,
        label = { Text(stringResource(title)) },
        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = if (monospaced) FontFamily.Monospace else null),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = tokens.inkMain, unfocusedTextColor = tokens.inkMain,
            focusedContainerColor = tokens.insetBg, unfocusedContainerColor = tokens.insetBg,
            focusedBorderColor = tokens.accent, unfocusedBorderColor = tokens.edge,
            focusedLabelColor = tokens.inkMain, unfocusedLabelColor = tokens.inkSub,
            cursorColor = tokens.inkMain
        )
    )
}
