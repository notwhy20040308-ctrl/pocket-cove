package com.lumi.agentpocket

import android.media.AudioAttributes
import android.media.MediaPlayer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.util.Locale

internal fun normalizeUploadedAttachmentMime(rawMime: String?, fileName: String): String {
    val clean = rawMime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
    val canonical = when (clean) {
        "image/jpg" -> "image/jpeg"
        "audio/mp3", "audio/x-mpeg", "audio/mpeg3", "audio/x-mpeg-3" -> "audio/mpeg"
        "audio/x-wav", "audio/wave", "audio/vnd.wave" -> "audio/wav"
        "audio/x-m4a" -> "audio/mp4"
        else -> clean
    }
    if (canonical.isNotEmpty() && canonical != "application/octet-stream") return canonical
    val lower = fileName.trim().lowercase(Locale.ROOT)
    return when {
        lower.endsWith(".mp3") -> "audio/mpeg"
        lower.endsWith(".wav") -> "audio/wav"
        lower.endsWith(".m4a") -> "audio/mp4"
        lower.endsWith(".ogg") -> "audio/ogg"
        lower.endsWith(".flac") -> "audio/flac"
        lower.endsWith(".aac") -> "audio/aac"
        else -> canonical.ifEmpty { "application/octet-stream" }
    }
}

internal fun formatAudioDuration(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val minutes = totalSec / 60L
    val seconds = totalSec % 60L
    return String.format(Locale.ROOT, "%d:%02d", minutes, seconds)
}

internal fun formatAudioFileSize(bytes: Long): String {
    if (bytes <= 0L) return ""
    return when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> String.format(Locale.ROOT, "%.0f KB", bytes / 1024.0)
        else -> String.format(Locale.ROOT, "%.1f MB", bytes / (1024.0 * 1024.0))
    }
}

@Composable
private fun PauseGlyph(tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val barW = size.width * 0.28f
        val barH = size.height * 0.72f
        val top = (size.height - barH) / 2f
        val radius = CornerRadius(barW / 2f, barW / 2f)
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.16f, top),
            size = Size(barW, barH),
            cornerRadius = radius,
        )
        drawRoundRect(
            color = tint,
            topLeft = Offset(size.width * 0.56f, top),
            size = Size(barW, barH),
            cornerRadius = radius,
        )
    }
}

@Composable
internal fun PocketLocalAudioPlayerCard(
    file: File,
    title: String,
    subtitle: String? = null,
    initialDurationMs: Long = 0L,
    autoPlay: Boolean = false,
    onShare: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val skinTokens = LocalUiSkinTokens.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val cardShape = skinTokens.shapes.card
    val cardBg = skinTokens.colors.cardBg
    val borderColor = skinTokens.colors.divider
    val borderWidth = 0.8.dp

    var player by remember(file.absolutePath) { mutableStateOf<MediaPlayer?>(null) }
    var prepared by remember(file.absolutePath) { mutableStateOf(false) }
    var playing by remember(file.absolutePath) { mutableStateOf(false) }
    var positionMs by remember(file.absolutePath) { mutableLongStateOf(0L) }
    var durationMs by remember(file.absolutePath) { mutableLongStateOf(initialDurationMs.coerceAtLeast(0L)) }
    var failed by remember(file.absolutePath) { mutableStateOf(false) }

    DisposableEffect(file.absolutePath) {
        var mp: MediaPlayer? = null
        var fis: FileInputStream? = null
        try {
            mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                fis = FileInputStream(file)
                setDataSource(fis!!.fd)
                setOnPreparedListener { readyPlayer ->
                    prepared = true
                    failed = false
                    val measured = readyPlayer.duration.toLong()
                    if (measured > 0L) durationMs = measured
                    if (autoPlay) {
                        runCatching {
                            readyPlayer.start()
                            playing = true
                        }.onFailure { failed = true }
                    }
                }
                setOnCompletionListener {
                    playing = false
                    positionMs = durationMs
                }
                setOnErrorListener { _, _, _ ->
                    playing = false
                    prepared = false
                    failed = true
                    true
                }
                prepareAsync()
            }
            player = mp
        } catch (_: Exception) {
            failed = true
            runCatching { mp?.release() }
        } finally {
            runCatching { fis?.close() }
        }
        onDispose {
            playing = false
            prepared = false
            runCatching { mp?.stop() }
            runCatching { mp?.release() }
            player = null
        }
    }

    DisposableEffect(lifecycleOwner, player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val active = player
                if (active != null && playing) {
                    runCatching { active.pause() }
                    playing = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(playing, player) {
        while (isActive && playing) {
            val active = player ?: break
            val pos = runCatching { active.currentPosition.toLong() }.getOrDefault(positionMs)
            positionMs = pos.coerceAtLeast(0L)
            val dur = runCatching { active.duration.toLong() }.getOrDefault(durationMs)
            if (dur > 0L) durationMs = dur
            delay(120L)
        }
    }

    fun togglePlayback() {
        val active = player ?: return
        if (!prepared || failed) return
        if (playing) {
            runCatching { active.pause() }
            playing = false
        } else {
            runCatching {
                if (durationMs > 0L && positionMs >= durationMs - 150L) {
                    active.seekTo(0)
                    positionMs = 0L
                }
                active.start()
                playing = true
            }.onFailure { failed = true }
        }
    }

    fun seekFraction(fraction: Float) {
        val active = player ?: return
        if (!prepared || durationMs <= 0L) return
        val target = (durationMs * fraction.coerceIn(0f, 1f)).toLong()
        runCatching { active.seekTo(target.toInt()) }
        positionMs = target
    }

    val playLabel = stringResource(if (playing) R.string.rich_media_pause else R.string.rich_media_play)
    val shareCd = stringResource(R.string.media_lightbox_share_cd)
    val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardBg)
            .border(borderWidth, borderColor, cardShape)
            .padding(horizontal = 11.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(accent.copy(alpha = if (prepared && !failed) 0.16f else 0.08f))
                    .border(0.7.dp, accent.copy(alpha = 0.35f), CircleShape)
                    .semantics { contentDescription = playLabel }
                    .clickable(enabled = prepared && !failed) { togglePlayback() },
            ) {
                when {
                    !prepared && !failed -> CircularProgressIndicator(
                        color = accent,
                        strokeWidth = 1.8.dp,
                        modifier = Modifier.size(16.dp),
                    )
                    playing -> PauseGlyph(tint = accent, modifier = Modifier.size(16.dp))
                    else -> Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = playLabel,
                        tint = accent,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title.ifBlank { stringResource(R.string.rich_media_audio) },
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    color = inkMain,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val info = buildString {
                    if (failed) {
                        append(stringResource(R.string.rich_media_audio_failed))
                    } else {
                        append(formatAudioDuration(positionMs))
                        if (durationMs > 0L) {
                            append(" / ")
                            append(formatAudioDuration(durationMs))
                        }
                        if (!subtitle.isNullOrBlank()) {
                            append(" · ")
                            append(subtitle)
                        }
                    }
                }
                Text(
                    text = info,
                    fontSize = 11.sp,
                    color = if (failed) skinTokens.colors.danger else inkSub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(fontFeatureSettings = "tnum"),
                )
            }
            if (onShare != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable { onShare() },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = shareCd,
                        tint = inkSub,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }
        val trackBg = inkMain.copy(alpha = if (skinTokens.night) 0.14f else 0.10f)
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxWidth()
                .height(20.dp)
                .pointerInput(prepared, durationMs) {
                    detectTapGestures { offset ->
                        if (size.width > 0) seekFraction(offset.x / size.width.toFloat())
                    }
                }
                .pointerInput(prepared, durationMs) {
                    detectHorizontalDragGestures { change, _ ->
                        change.consume()
                        if (size.width > 0) seekFraction(change.position.x / size.width.toFloat())
                    }
                },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(10.dp),
            ) {
                val trackH = 3.5.dp.toPx()
                val cy = size.height / 2f
                val corner = CornerRadius(trackH / 2f, trackH / 2f)
                drawRoundRect(
                    color = trackBg,
                    topLeft = Offset(0f, cy - trackH / 2f),
                    size = Size(size.width, trackH),
                    cornerRadius = corner,
                )
                val fillW = (size.width * progress).coerceIn(0f, size.width)
                if (fillW > 0f) {
                    drawRoundRect(
                        color = accent,
                        topLeft = Offset(0f, cy - trackH / 2f),
                        size = Size(fillW, trackH),
                        cornerRadius = corner,
                    )
                }
                drawCircle(
                    color = accent,
                    radius = 4.5.dp.toPx(),
                    center = Offset(fillW.coerceIn(4.5.dp.toPx(), (size.width - 4.5.dp.toPx()).coerceAtLeast(4.5.dp.toPx())), cy),
                )
            }
        }
    }
}

@Composable
internal fun RichMediaAudioList(
    sessionId: String,
    messageId: String,
    refs: List<PocketModels.RichMediaRef>,
    resources: ChatResources,
    nightMode: Boolean,
    palette: String,
    modifier: Modifier = Modifier,
) {
    if (refs.isEmpty()) return
    DisableSelection {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            refs.forEach { ref ->
                RichMediaAudioTile(
                    sessionId = sessionId,
                    messageId = messageId,
                    ref = ref,
                    resources = resources,
                    nightMode = nightMode,
                    palette = palette,
                )
            }
        }
    }
}

@Composable
private fun RichMediaAudioTile(
    sessionId: String,
    messageId: String,
    ref: PocketModels.RichMediaRef,
    resources: ChatResources,
    nightMode: Boolean,
    palette: String,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val skinTokens = rememberUiSkinTokens(nightMode, palette)
    val inkMain = skinTokens.colors.inkPrimary
    val inkSub = skinTokens.colors.inkSecondary
    val accent = skinTokens.colors.accent
    val cardShape = skinTokens.shapes.card
    val cardBg = skinTokens.colors.cardBg
    val borderColor = skinTokens.colors.divider
    val borderWidth = 0.8.dp

    val stableKey = remember(resources, sessionId, ref.revision, ref.mediaId) {
        listOf(resources, sessionId, ref.revision.ifBlank { ref.mediaId })
    }
    var audioFile by remember(stableKey) { mutableStateOf<File?>(null) }
    var loading by remember(stableKey) { mutableStateOf(false) }
    var errorMsg by remember(stableKey) { mutableStateOf("") }
    var retryNonce by remember(stableKey) { mutableIntStateOf(0) }

    val caption = ref.label.ifBlank { stringResource(R.string.rich_media_audio) }
    val sizeLabel = remember(ref.sizeBytes) { formatAudioFileSize(ref.sizeBytes) }
    val metaSubtitle = remember(sizeLabel, ref.durationMs) {
        listOfNotNull(
            "MP3",
            sizeLabel.takeIf { it.isNotEmpty() },
            ref.durationMs.takeIf { it > 0L }?.let { formatAudioDuration(it) },
        ).joinToString(" · ")
    }

    fun startLoad() {
        if (loading) return
        loading = true
        errorMsg = ""
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching { resources.richMediaAudioFile(messageId, ref) }.getOrNull()
            }
            when (outcome) {
                is RichMediaOutcome.Success -> {
                    audioFile = outcome.file
                    errorMsg = ""
                }
                is RichMediaOutcome.Expired -> {
                    errorMsg = outcome.message
                }
                is RichMediaOutcome.Failed -> {
                    errorMsg = outcome.message
                }
                else -> {
                    errorMsg = ctx.localizedString(R.string.rich_media_audio_failed)
                }
            }
            loading = false
        }
    }

    val ready = audioFile
    if (ready != null && ready.isFile && ready.length() > 0L) {
        val shareName = if (caption.endsWith(".mp3", ignoreCase = true)) caption else "$caption.mp3"
        PocketLocalAudioPlayerCard(
            file = ready,
            title = caption,
            subtitle = sizeLabel.takeIf { it.isNotEmpty() },
            initialDurationMs = ref.durationMs,
            autoPlay = true,
            onShare = {
                scope.launch {
                    MediaExportHelper.shareMediaFile(
                        context = ctx,
                        sourceFile = ready,
                        displayName = shareName,
                        mimeType = "audio/mpeg",
                    )
                }
            },
        )
        return
    }

    val playDesc = stringResource(R.string.rich_media_play_audio, caption)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(cardBg)
            .border(borderWidth, borderColor, cardShape)
            .semantics { contentDescription = playDesc }
            .clickable {
                retryNonce++
                startLoad()
            }
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .background(accent.copy(alpha = 0.14f))
                .border(0.7.dp, accent.copy(alpha = 0.32f), CircleShape),
        ) {
            when {
                loading -> CircularProgressIndicator(
                    color = accent,
                    strokeWidth = 1.8.dp,
                    modifier = Modifier.size(16.dp),
                )
                errorMsg.isNotEmpty() -> Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = stringResource(R.string.common_retry),
                    tint = accent,
                    modifier = Modifier.size(17.dp),
                )
                else -> Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = playDesc,
                    tint = accent,
                    modifier = Modifier.size(19.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = caption,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    loading -> stringResource(R.string.rich_media_audio_loading)
                    errorMsg.isNotEmpty() -> errorMsg
                    else -> metaSubtitle
                },
                fontSize = 11.sp,
                color = if (errorMsg.isNotEmpty()) skinTokens.colors.danger else inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(fontFeatureSettings = "tnum"),
            )
        }
    }
}
