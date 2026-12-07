package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.io.File

private const val STREAM_SAMPLE_ID = "studio-stream"

@Composable
internal fun StudioStreamSample(
    dark: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens,
    frameShape: Shape,
    base: Color,
    lastSent: String,
    onEditSample: (String) -> Unit,
    composer: @Composable (replayReply: () -> Unit) -> Unit
) {
    val editorialSurface = !LocalPocketSkinTokens.current.floatingChrome
    val continuity = remember { ChatContinuity() }
    val title = stringResource(R.string.pocket_studio_sample_title)
    val question = lastSent.ifBlank { stringResource(R.string.pocket_studio_sample_user) }
    val stepOne = stringResource(R.string.pocket_studio_sample_step_one)
    val stepTwo = stringResource(R.string.pocket_studio_sample_step_two)
    val reply = stringResource(R.string.pocket_studio_sample_reply)
    val replyTail = stringResource(R.string.studio_stream_sample_reply_tail)

    // A new map per update models transport snapshots and lets the host own pacing and scroll.
    var replay by remember { mutableIntStateOf(0) }
    var stage by remember { mutableIntStateOf(2) }
    val reduceMotion = LocalReduceMotion.current ||
        LocalPocketPack.current?.materialRecipe(PocketSlot.Chat, dark)?.snapMotion == true
    val currentStage = if (reduceMotion) 2 else stage
    val replayReply = {
        replay++
        stage = if (reduceMotion) 2 else 0
    }
    LaunchedEffect(replay, reduceMotion) {
        if (reduceMotion) stage = 2
        if (stage != 2) {
            delay(550)
            stage = 1
            delay(950)
            stage = 2
        }
    }
    val streaming = currentStage < 2
    val sampleTools = remember(stepOne, stepTwo) {
        listOf(LiveToolActivity("sample-read", stepOne, "completed"), LiveToolActivity("sample-check", stepTwo, "completed"))
    }
    val sampleResources = remember(sampleTools) {
        object : ChatResources by StreamSampleResources {
            override suspend fun visibleTurnTools(messageId: String) = TurnProcessDetail("", sampleTools)
        }
    }
    val conversation = remember(question, stepOne, stepTwo, reply, replyTail, currentStage, replay) {
        val history = listOf(
            sampleStreamTurn(0, "user", "", question),
            sampleStreamTurn(1, "assistant", "commentary", stepOne),
            sampleStreamTurn(2, "assistant", "commentary", stepTwo),
            sampleStreamTurn(
                3, "assistant", "final_answer",
                if (currentStage == 0) reply else "$reply\n\n$replyTail", streaming
            ).apply {
                // The host keys reveal state to a reply, so each playback gets a fresh reply.
                if (replay != 0) id = "$id-$replay"
                meta.put("thoughts", stepOne)
            }
        )
        PocketModels.ConversationMapData().apply {
            sessionId = STREAM_SAMPLE_ID
            turns.addAll(history)
            totalTurns = turns.size
        }
    }

    var outline by remember { mutableStateOf(false) }
    var jumpTarget by remember { mutableStateOf<String?>(null) }
    var jumpNonce by remember { mutableIntStateOf(0) }
    var selectedTurn by continuity.turnInspectorSelection
    var processId by continuity.processTurn
    val openProcess: (String) -> Boolean = { id ->
        if (processId == null && canOpenChatProcess(STREAM_SAMPLE_ID, conversation, id)) {
            selectedTurn = null
            processId = id
            true
        } else false
    }
    val inspect: (PocketModels.TurnNode) -> Unit = { selectedTurn = TurnInspectorSelection.from(STREAM_SAMPLE_ID, it) }
    val edit: (PocketModels.TurnNode) -> Unit = { onEditSample(it.fullText) }
    val quote: (PocketModels.TurnNode) -> Unit = { node ->
        onEditSample(node.fullText.lineSequence().joinToString("\n") { "> $it" } + "\n\n")
    }
    val viewProcess: (PocketModels.TurnNode) -> Unit = { openProcess(it.id) }
    val packIntent: (PackIntent) -> Boolean = {
        dispatchChatPackIntent(it, STREAM_SAMPLE_ID, conversation, openProcess)
    }
    val openOutline: () -> Unit = { outline = true }
    val noHistory: (String, (Boolean) -> Unit) -> Unit = { _, complete -> complete(false) }

    CompositionLocalProvider(
        LocalTurnActions provides null,
        LocalToolChatResources provides null
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(title, Modifier.weight(1f), color = tokens.inkMain, style = MaterialTheme.typography.titleSmall)
            if (!reduceMotion) {
                IconButton(
                    onClick = replayReply, enabled = !streaming, modifier = Modifier.testTag("studio-stream-replay")
                ) {
                    Icon(Icons.Filled.PlayArrow, stringResource(R.string.studio_stream_replay), tint = tokens.inkMain)
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().padding(top = 8.dp).height(346.dp)
                .clip(frameShape).background(base).testTag("studio-sample-stream")
        ) {
            ChatPackSurface(PackSlotProjection(PocketSlot.Chat, STREAM_SAMPLE_ID, mapOf("title" to title)), dark, Modifier.matchParentSize()) {
                if (editorialSurface) JournalBackdrop(dark, Modifier.matchParentSize())
                else DreamyStaticBackdrop(dark, palette, Modifier.matchParentSize())
                if (editorialSurface) {
                    JournalMessageStream(
                        onOpenOutline = openOutline, continuity = continuity, mapData = conversation,
                        resources = sampleResources, agent = "", chatActive = streaming,
                        nightMode = dark, palette = palette,
                        hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                        justSentNonce = replay.toLong(), chatOpenNonce = 0L, chatLoadedNonce = 0L,
                        jumpTargetMessageId = jumpTarget, jumpNonce = jumpNonce.toLong(),
                        pureReadingMode = false, streamPacePreset = StreamingRenderPacer.PacePreset.BALANCED,
                        onEdgeLevels = {}, topContentPadding = 10.dp, bottomContentPadding = 10.dp,
                        onLoadOlder = {}, onLoadAnchor = noHistory, onTurnTap = inspect,
                        onReEditTurn = edit, onQuoteTurn = quote, onViewProcess = viewProcess,
                        dispatchPackIntent = packIntent, onImageTap = {}
                    )
                } else {
                    VerticalMarkdownStream(
                        onOpenOutline = openOutline, continuity = continuity, mapData = conversation,
                        resources = sampleResources, chatActive = streaming, nightMode = dark, palette = palette,
                        hasOlder = false, loadingHistory = false, loadingHistoryHint = "",
                        justSentNonce = replay.toLong(), chatOpenNonce = 0L, chatLoadedNonce = 0L,
                        jumpTargetMessageId = jumpTarget, jumpNonce = jumpNonce.toLong(),
                        onLoadOlder = {}, onLoadAnchor = noHistory, onTurnTap = inspect,
                        onReEditTurn = edit, onQuoteTurn = quote, onViewProcess = viewProcess,
                        dispatchPackIntent = packIntent, onImageTap = {}
                    )
                }
            }
        }
        composer(replayReply)

        selectedTurn?.resolve(STREAM_SAMPLE_ID, conversation)?.let { node ->
            ChatInspectorBottomSheet(onDismissRequest = { selectedTurn = null }, night = dark, palette = palette) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Text(node.fullText, color = tokens.inkMain)
                    FlowRow {
                        TextButton(onClick = { selectedTurn = null; quote(node) }) {
                            Text(stringResource(R.string.chat_turn_action_quote), color = tokens.inkMain)
                        }
                        if (node.role == "user") {
                            TextButton(onClick = { selectedTurn = null; edit(node) }) {
                                Text(stringResource(R.string.common_edit), color = tokens.inkMain)
                            }
                        }
                        if (node.canViewProcess()) {
                            TextButton(onClick = { openProcess(node.id) }) {
                                Text(stringResource(R.string.pocket_studio_sample_view_process), color = tokens.inkMain)
                            }
                        }
                    }
                }
            }
        }
        if (outline) {
            ChatInspectorBottomSheet(onDismissRequest = { outline = false }, night = dark, palette = palette) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp)) {
                    Text(
                        stringResource(R.string.chat_outline_title),
                        color = tokens.inkMain, style = MaterialTheme.typography.titleSmall
                    )
                    for (node in conversation.turns) {
                        TextButton(onClick = {
                            outline = false
                            jumpTarget = node.id
                            jumpNonce++
                        }) { Text(node.shortLabel, color = tokens.inkMain) }
                    }
                }
            }
        }
        processId?.let { id ->
            val source = conversation.turns.find { it.id == id }
            val renderer = LocalChatPlatformRegistry.current.resolve("").renderer
            val tools = sampleTools.takeIf { source == conversation.turns.lastOrNull() }.orEmpty()
            val process = TurnProcessProjection(
                STREAM_SAMPLE_ID, TurnProcessDetail("", tools), dark, palette, id,
                source?.let { rememberStreamMessage(it, renderer).platform.thoughts }.orEmpty(),
                processEntries = rememberStreamProcessEntries(continuity, id),
                resources = sampleResources,
                renderer = renderer,
            )
            ProvideTurnProcessReading(process.sessionId, id) {
                if (editorialSurface) PaperTurnProcessPage(process, onClose = { processId = null })
                else TurnProcessPage(process, onClose = { processId = null })
            }
        }
    }
}

private fun sampleStreamTurn(
    index: Int, role: String, phase: String, text: String, streaming: Boolean = false
) = PocketModels.TurnNode().apply {
    id = "$STREAM_SAMPLE_ID-$index"
    turnIndex = index
    this.role = role
    status = if (streaming) "streaming" else "final"
    fullText = text
    shortLabel = text.lineSequence().first()
    createdAt = "2026-01-10T10:0${index}:00"
    reference = ""
    operationId = ""
    if (phase.isNotEmpty()) meta = JSONObject().put("phase", phase)
}

private object StreamSampleResources : ChatResources {
    override fun initialMode(canSteer: Boolean) = WorkbenchModels.SendActionKind.QUEUE
    override fun camera() = ""
    override fun saveCamera(value: String) = Unit
    override fun thumbnail(url: String): android.graphics.Bitmap? = null
    override fun attachment(url: String): File = error("The stream sample contains no attachments")
    override fun children() = emptyList<PocketModels.SessionItem>()
    override fun childDetail(id: String) = SubagentInspectorModels.SubagentDetailView("", "", "", emptyList(), 0)
}
