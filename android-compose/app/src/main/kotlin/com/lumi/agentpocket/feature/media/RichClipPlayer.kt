package com.lumi.agentpocket

import android.media.MediaDataSource
import android.media.MediaPlayer
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.lumi.agentpocket.core.theme.LocalizedAlertDialog
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean

private enum class Playback { Loading, Playing, Paused, Ended, Failed }

private class ClipPlayer(
    private val reader: ClipRangeReader,
    private val report: (Playback) -> Unit,
    private val aspect: (Float) -> Unit
) : Closeable {
    private val thread = HandlerThread("PocketClipPlayer").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean()
    private var player: MediaPlayer? = null

    private fun publish(action: () -> Unit) { main.post { if (!closed.get()) action() } }

    fun prepare(holder: SurfaceHolder) {
        worker.post {
            if (closed.get()) return@post
            try {
                val mp = MediaPlayer()
                player = mp
                mp.setDisplay(holder)
                mp.setOnPreparedListener {
                    if (!closed.get()) {
                        it.start()
                        publish { report(Playback.Playing) }
                    }
                }
                mp.setOnVideoSizeChangedListener { _, width, height ->
                    if (width > 0 && height > 0) publish { aspect(width.toFloat() / height) }
                }
                mp.setOnCompletionListener { publish { report(Playback.Ended) } }
                mp.setOnErrorListener { _, _, _ ->
                    reader.close()
                    publish { report(Playback.Failed) }
                    true
                }
                mp.setDataSource(object : MediaDataSource() {
                    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int) =
                        reader.read(position, buffer, offset, size)
                    override fun getSize() = reader.size()
                    override fun close() = reader.close()
                })
                mp.prepareAsync()
            } catch (_: Exception) {
                reader.close()
                publish { report(Playback.Failed) }
            }
        }
    }

    fun toggle() {
        worker.post {
            if (closed.get()) return@post
            try {
                val mp = player ?: return@post
                val next = if (mp.isPlaying) { mp.pause(); Playback.Paused } else { mp.start(); Playback.Playing }
                publish { report(next) }
            } catch (_: IllegalStateException) { publish { report(Playback.Failed) } }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        reader.close()
        worker.post {
            player?.release()
            player = null
            thread.quitSafely()
        }
    }
}

@Composable
internal fun RichClipDialog(item: OpenedRichMediaImage, resources: ChatResources, onDismiss: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val dismiss by rememberUpdatedState(onDismiss)
    var attempt by remember(item) { mutableIntStateOf(0) }
    var state by remember(item, attempt) { mutableStateOf(Playback.Loading) }
    var ratio by remember(item) { mutableFloatStateOf(item.ref.aspectRatio ?: (16f / 9f)) }
    class Session(var player: ClipPlayer? = null)
    val session = remember(item, resources, attempt) { Session() }

    DisposableEffect(session, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { session.player?.close(); dismiss() }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); session.player?.close() }
    }

    LocalizedAlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(item.ref.label.ifBlank { stringResource(R.string.rich_media_clip) }) },
        text = {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (state != Playback.Failed) key(session) {
                    AndroidView(factory = { context ->
                        SurfaceView(context).also { view ->
                            view.holder.addCallback(object : SurfaceHolder.Callback {
                                override fun surfaceCreated(holder: SurfaceHolder) {
                                    val source = resources.openRichClip(item.sessionId, item.ref)
                                    if (source == null) { state = Playback.Failed; return }
                                    session.player = ClipPlayer(source, { state = it }, { ratio = it }).also { it.prepare(holder) }
                                }
                                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
                                override fun surfaceDestroyed(holder: SurfaceHolder) { session.player?.close() }
                            })
                        }
                    }, modifier = Modifier.fillMaxWidth().heightIn(max = 410.dp).aspectRatio(ratio.coerceIn(0.35f, 4f)),
                    onRelease = { session.player?.close() })
                }
                when (state) {
                    Playback.Loading -> CircularProgressIndicator(Modifier.size(28.dp))
                    Playback.Failed -> Text(stringResource(R.string.rich_media_clip_failed))
                    else -> Unit
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { if (state == Playback.Failed) attempt++ else session.player?.toggle() },
                enabled = state != Playback.Loading) {
                Text(stringResource(when (state) {
                    Playback.Playing -> R.string.rich_media_pause
                    Playback.Failed -> R.string.common_retry
                    else -> R.string.rich_media_play
                }))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_close)) } }
    )
}
