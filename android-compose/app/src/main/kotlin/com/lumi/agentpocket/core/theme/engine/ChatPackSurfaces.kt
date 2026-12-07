package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

internal enum class ChatPackBubbleStyle {
    GlassIsland, PaperNote, MinimalFlat;

    companion object {
        fun fromWire(value: String?): ChatPackBubbleStyle? = when (value) {
            "glass_island" -> GlassIsland
            "paper_note" -> PaperNote
            "minimal_flat" -> MinimalFlat
            else -> null
        }
    }
}

@Composable
internal fun currentChatPackBubbleStyle(): ChatPackBubbleStyle? =
    ChatPackBubbleStyle.fromWire(LocalPocketPack.current?.layout(PocketSlot.Chat)?.optString("bubbleStyle"))

internal fun ChatPackBubbleStyle?.userUsesAccentSurface(paper: Boolean): Boolean =
    !paper && (this == null || this == ChatPackBubbleStyle.GlassIsland)

internal fun ChatPackBubbleStyle?.messageSurface(
    native: ChatSurfaces,
    shape: Shape,
    night: Boolean,
    user: Boolean,
    accent: Color,
    highlighted: Boolean,
    packInk: Color? = null
): Modifier {
    if (packInk != null) {
        return if (highlighted) Modifier.border(0.75.dp, packInk.copy(alpha = 0.7f), shape) else Modifier
    }
    return when (this) {
        ChatPackBubbleStyle.MinimalFlat -> if (user || highlighted) {
            Modifier.background(accent.copy(alpha = if (highlighted) 0.19f else 0.10f), RoundedCornerShape(6.dp))
        } else Modifier
        ChatPackBubbleStyle.PaperNote -> JournalChatSurfaces.message(shape, night, user, accent, highlighted)
        ChatPackBubbleStyle.GlassIsland -> if (native.isPaperSurface) {
            val stock = if (user || highlighted) JournalPaper.note(night) else JournalPaper.page(night)
            Modifier.background(stock, shape).border(0.5.dp, JournalPaper.rule(night), shape)
        } else GlassChatSurfaces.message(shape, night, user, accent, highlighted)
        null -> native.message(shape, night, user, accent, highlighted)
    }
}

/** Retain native content when the host attaches or detaches a package renderer. */
@Composable
internal fun ChatPackSurface(
    projection: PackSlotProjection,
    dark: Boolean,
    modifier: Modifier = Modifier,
    dispatch: (PackIntent) -> Boolean = { false },
    content: @Composable () -> Unit
) {
    val pack = LocalPocketPack.current
    val renderer = LocalPocketRenderer.current
    if (pack == null || renderer == null) {
        content()
        return
    }
    val latestContent by rememberUpdatedState(content)
    val nativeContent = remember(projection.slot, projection.contentId) {
        movableContentOf { latestContent() }
    }
    PocketPackSurface(projection, dark, modifier, dispatch, nativeContent)
}

@Composable
internal fun rememberChatPackDispatch(
    state: ChatProjection,
    continuity: ChatContinuity,
    onOpenProcess: (String) -> Boolean
): (PackIntent) -> Boolean {
    val sessionId = state.activeSession?.id
    val currentState by rememberUpdatedState(state)
    val openProcess by rememberUpdatedState(onOpenProcess)
    return remember(sessionId, continuity) {
        { intent ->
            val live = currentState
            if (sessionId == null || live.activeSession?.id != sessionId || live.useMapMode ||
                continuity.edgeArcActive.value || continuity.processTurn.value != null
            ) {
                false
            } else {
                dispatchChatPackIntent(intent, sessionId, live.mapData) { messageId ->
                    continuity.capture()
                    openProcess(messageId)
                }
            }
        }
    }
}

internal fun shouldPaintPackMessage(pack: PocketPack?, renderer: PocketSurfaceRenderer?, dark: Boolean): Boolean =
    renderer != null && pack?.materialRecipe(PocketSlot.Message, dark) != null

internal val LocalChatMessagePackPaint = staticCompositionLocalOf { false }

@Composable
internal fun ChatPackMessageSurface(
    sessionId: String,
    node: PocketModels.TurnNode,
    dark: Boolean,
    interactive: Boolean,
    ownsGesture: () -> Boolean,
    dispatch: (PackIntent) -> Boolean,
    content: @Composable () -> Unit
) {
    val pack = LocalPocketPack.current
    val renderer = LocalPocketRenderer.current
    if (pack == null || renderer == null) {
        content()
        return
    }
    val paintMessage = remember(pack, renderer, dark) { shouldPaintPackMessage(pack, renderer, dark) }
    val contentId = node.id.orEmpty()
    val eligible = interactive && node.canViewProcess()
    val actions = if (eligible) setOf(PACK_OPEN_PROCESS) else emptySet()
    val mounted = remember(sessionId, contentId) { mutableStateOf(false) }
    DisposableEffect(mounted) {
        mounted.value = true
        onDispose { mounted.value = false }
    }
    val stillEligible by rememberUpdatedState(eligible)
    val stillOwnsGesture by rememberUpdatedState(ownsGesture)
    val latestDispatch by rememberUpdatedState(dispatch)
    ChatPackSurface(
        projection = PackSlotProjection(PocketSlot.Message, contentId, actions = actions),
        dark = dark,
        dispatch = { intent ->
            mounted.value && stillEligible && stillOwnsGesture() &&
                intent.id == PACK_OPEN_PROCESS && intent.contentId == contentId && latestDispatch(intent)
        }
    ) {
        CompositionLocalProvider(LocalChatMessagePackPaint provides paintMessage, content = content)
    }
}

/** Use the same message jump as search if the source moved out of the viewport behind the reader. */
@Composable
internal fun RestoreChatProcessOrigin(
    continuity: ChatContinuity,
    isVisible: (String) -> Boolean,
    jumpToMessage: suspend (String) -> Unit
) {
    val processId by continuity.processTurn
    var previousProcessId by remember(continuity) { mutableStateOf(processId) }
    val currentIsVisible by rememberUpdatedState(isVisible)
    val currentJumpToMessage by rememberUpdatedState(jumpToMessage)
    LaunchedEffect(processId) {
        val origin = previousProcessId
        previousProcessId = processId
        if (processId == null && origin != null && !currentIsVisible(origin)) {
            currentJumpToMessage(origin)
        }
    }
}
