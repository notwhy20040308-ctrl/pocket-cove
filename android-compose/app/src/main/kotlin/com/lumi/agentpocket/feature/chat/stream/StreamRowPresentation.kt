package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R

internal enum class StreamRowEdge { Top, Bottom }

internal class StreamRowPresentation(
    val policy: StreamPolicy,
    private val isUser: Boolean,
    private val reading: Boolean,
    private val canViewProcess: Boolean,
    val requiredMetadata: Boolean = false,
) {
    val form get() = policy.form
    val isConversation get() = form == StreamPolicy.Form.BUBBLES
    val detailReplacesToggle get() = policy.process == StreamPolicy.Process.DETAIL && canViewProcess

    fun metadataEdge(native: StreamRowEdge): StreamRowEdge? = if (reading && !requiredMetadata) null else when (policy.metadata) {
        StreamPolicy.Metadata.NATIVE -> native
        StreamPolicy.Metadata.LEADING -> StreamRowEdge.Top
        StreamPolicy.Metadata.TRAILING -> StreamRowEdge.Bottom
    }

    val menuEdge: StreamRowEdge?
        get() = if (reading) null else when (policy.actions) {
            StreamPolicy.Actions.NATIVE -> null
            StreamPolicy.Actions.HEADER -> StreamRowEdge.Top
            StreamPolicy.Actions.FOOTER -> StreamRowEdge.Bottom
        }

    fun processEdge(nativeDetail: Boolean): StreamRowEdge? =
        if (!reading && canViewProcess && (nativeDetail || detailReplacesToggle)) {
            menuEdge ?: StreamRowEdge.Bottom
        } else null

    fun alignment(native: Alignment.Horizontal): Alignment.Horizontal = when (form) {
        StreamPolicy.Form.NATIVE -> native
        StreamPolicy.Form.BUBBLES -> if (isUser) Alignment.End else Alignment.Start
        StreamPolicy.Form.TERMINAL, StreamPolicy.Form.JOURNAL -> Alignment.Start
        StreamPolicy.Form.READER -> Alignment.CenterHorizontally
    }

    fun width(native: Modifier): Modifier = when (form) {
        StreamPolicy.Form.NATIVE -> native
        StreamPolicy.Form.BUBBLES -> Modifier
            .padding(start = if (isUser) 28.dp else 0.dp, end = if (isUser) 0.dp else 22.dp)
            .widthIn(max = if (isUser) 320.dp else 500.dp)
        StreamPolicy.Form.TERMINAL, StreamPolicy.Form.JOURNAL -> Modifier.fillMaxWidth()
        StreamPolicy.Form.READER -> Modifier.widthIn(max = 432.dp).fillMaxWidth().padding(horizontal = 12.dp)
    }

    fun padding(native: PaddingValues): PaddingValues = when (form) {
        StreamPolicy.Form.NATIVE -> native
        StreamPolicy.Form.BUBBLES -> PaddingValues(horizontal = 14.dp, vertical = 10.dp)
        StreamPolicy.Form.TERMINAL -> PaddingValues(horizontal = 10.dp, vertical = 4.dp)
        StreamPolicy.Form.JOURNAL -> PaddingValues(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 12.dp)
        StreamPolicy.Form.READER -> PaddingValues(horizontal = 4.dp, vertical = 10.dp)
    }

    fun shapedSurface(
        native: ChatSurfaces,
        bubbleStyle: ChatPackBubbleStyle?,
        shape: Shape,
        night: Boolean,
        accent: Color,
        ink: Color,
        highlighted: Boolean,
        packInk: Color?,
        skinTokens: PocketSkinTokens? = null,
    ): Modifier {
        val editorialTokens = skinTokens?.takeIf { !it.floatingChrome }
        val rule = editorialTokens?.divider ?: ink.copy(alpha = 0.19f)
        val glow = editorialTokens?.insetBg ?: accent.copy(alpha = 0.13f)
        val focus = if (highlighted) {
            Modifier.border(0.75.dp, (packInk ?: accent).copy(alpha = 0.7f), shape)
        } else Modifier
        return when (form) {
            StreamPolicy.Form.NATIVE -> bubbleStyle.messageSurface(native, shape, night, isUser, accent, highlighted, packInk)
            StreamPolicy.Form.BUBBLES -> when {
                packInk != null -> focus
                editorialTokens != null -> Modifier
                    .background(if (isUser) editorialTokens.insetBg else editorialTokens.cardBg, shape)
                    .border(0.5.dp, rule, shape)
                    .then(focus)
                else -> native.message(shape, night, isUser, accent, highlighted)
            }
            StreamPolicy.Form.TERMINAL -> {
                val terminal = RoundedCornerShape(4.dp)
                val stock = editorialTokens?.insetBg ?: ink.copy(alpha = 0.055f)
                (if (packInk == null) Modifier.background(stock, terminal) else Modifier)
                    .border(0.5.dp, if (highlighted) accent else rule, terminal)
            }
            StreamPolicy.Form.JOURNAL -> (if (highlighted && packInk == null) Modifier.background(glow) else Modifier)
                .drawBehind {
                    val stroke = (if (isUser) 1.5.dp else 0.75.dp).toPx()
                    val x = if (layoutDirection == LayoutDirection.Ltr) {
                        stroke / 2
                    } else size.width - stroke / 2
                    drawLine(
                        if (isUser || highlighted) accent else rule,
                        Offset(x, 0f), Offset(x, size.height), stroke,
                    )
                }
            StreamPolicy.Form.READER -> (if (highlighted && packInk == null) Modifier.background(glow, shape) else Modifier)
                .then(focus)
        }
    }
}

@Composable
internal fun currentStreamPolicy(): StreamPolicy =
    LocalPocketPack.current?.streamPolicy ?: StreamPolicy.Native

@Composable
internal fun StreamRowTypography(form: StreamPolicy.Form, content: @Composable () -> Unit) {
    val family = when (form) {
        StreamPolicy.Form.TERMINAL -> FontFamily.Monospace
        StreamPolicy.Form.JOURNAL, StreamPolicy.Form.READER -> FontFamily.Serif
        StreamPolicy.Form.NATIVE, StreamPolicy.Form.BUBBLES -> null
    }
    // Keep Markdown, attachments, and in-row state mounted across a live pack change.
    val latest = rememberUpdatedState(content)
    val body = remember { movableContentOf { latest.value() } }
    if (family == null) {
        body()
    } else {
        val typography = MaterialTheme.typography
        val ink = LocalContentColor.current
        MaterialTheme(typography = typography.copy(bodyMedium = typography.bodyMedium.copy(fontFamily = family))) {
            CompositionLocalProvider(LocalContentColor provides ink) {
                body()
            }
        }
    }
}

@Composable
private fun StreamRowChrome(
    modifier: Modifier,
    metadata: (@Composable () -> Unit)?,
    menu: (@Composable () -> Unit)?,
    process: (@Composable () -> Unit)?,
) {
    if (metadata != null && menu == null && process == null) {
        Box(modifier) { metadata() }
    } else if (menu != null || process != null) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            if (metadata != null) {
                Box(Modifier.weight(1f, fill = false)) { metadata() }
            }
            process?.invoke()
            menu?.invoke()
        }
    }
}

@Composable
internal fun StreamRowChrome(
    edge: StreamRowEdge,
    row: StreamRowPresentation,
    nativeMetadata: StreamRowEdge,
    nativeDetail: Boolean,
    modifier: Modifier = Modifier,
    hasMetadata: Boolean = true,
    ink: Color,
    onMenu: () -> Unit,
    process: @Composable () -> Unit,
    metadata: @Composable () -> Unit,
) {
    StreamRowChrome(
        modifier = modifier,
        metadata = metadata.takeIf { hasMetadata && row.metadataEdge(nativeMetadata) == edge },
        menu = if (row.menuEdge == edge) {
            { StreamRowMenuButton(ink, onMenu) }
        } else null,
        process = process.takeIf { row.processEdge(nativeDetail) == edge },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StreamRowMetadataLine(
    modifier: Modifier,
    wrap: Boolean,
    gap: Dp,
    paperRule: Color? = null,
    content: @Composable () -> Unit,
) {
    if (wrap) {
        FlowRow(
            modifier = modifier,
            horizontalArrangement = Arrangement.spacedBy(gap),
            verticalArrangement = Arrangement.spacedBy(3.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            content = { content() },
        )
    } else {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            content()
            if (paperRule != null) {
                Box(Modifier.weight(1f).padding(start = 4.dp).height(0.65.dp).background(paperRule))
            }
        }
    }
}

@Composable
internal fun StreamRowMenuButton(ink: Color, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(Icons.Rounded.MoreVert, stringResource(R.string.stream_message_more_actions), tint = ink)
    }
}

/** Receipt origin and status come from the host and follow the current app language. */
@Composable
internal fun streamMessageMetadata(node: PocketModels.TurnNode): String {
    val wire = node.status.orEmpty()
    val status = when (wire) {
        "", "final" -> ""
        "streaming" -> stringResource(R.string.status_running)
        "sending", "pending" -> stringResource(R.string.chat_composer_sending)
        "failed" -> stringResource(R.string.status_error)
        "delivered" -> stringResource(R.string.settings_status_accepted)
        "running", "unknown", "waiting", "accepted", "queued", "applied", "uncertain", "cancelled",
        "rejected", "error", "done", "verified", "completed", "idle" -> stringResource(streamStatusLabelRes(wire))
        else -> wire
    }
    val ref = if (wire == "final") "" else WorkbenchModels.formatDisplayRef(node.reference, node.operationId)
    return listOf(PocketModels.shortTime(node.createdAt), status, ref).filter { it.isNotBlank() }.joinToString(" · ")
}

private fun streamStatusLabelRes(status: String): Int = when (status) {
    "running" -> R.string.status_running
    "unknown" -> R.string.settings_status_syncing
    "waiting" -> R.string.status_waiting
    "accepted" -> R.string.settings_status_accepted
    "queued" -> R.string.settings_status_queued
    "applied" -> R.string.settings_status_applied
    "uncertain" -> R.string.settings_status_uncertain
    "cancelled" -> R.string.settings_status_cancelled
    "rejected", "error" -> R.string.status_error
    "done", "verified", "completed" -> R.string.settings_status_completed
    else -> R.string.status_idle
}
