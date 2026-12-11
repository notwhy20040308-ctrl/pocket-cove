package com.lumi.agentpocket

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.m3.markdownTypography
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import kotlin.math.*
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

internal data class IslandGeo(
    val chapter: PocketModels.ChapterIsland,
    val cx: Float,
    val cy: Float,
    val rx: Float,
    val ry: Float,
    val color: Color,
    val totalTools: Int,
    val totalErrors: Int,
    val nodes: List<TurnGeo>
)

internal data class TurnGeo(
    val turn: PocketModels.TurnNode,
    val x: Float,
    val y: Float,
    val islandColor: Color
)

internal data class AtlasWorld(
    val islands: List<IslandGeo>,
    val allNodes: List<TurnGeo>,
    val minX: Float,
    val minY: Float,
    val maxX: Float,
    val maxY: Float
)

private val ArchipelagoIslandHues = listOf(
    Color(0xFF188668),
    Color(0xFF1A6CF0),
    Color(0xFFD66884),
    Color(0xFF3E689B),
    Color(0xFFC86442),
    Color(0xFF6B65B8),
)


@Composable
internal fun OrganicArchipelagoCanvas(
    mapData: PocketModels.ConversationMapData,
    resources: ChatResources,
    nightMode: Boolean,
    streamingActive: Boolean,
    hasOlder: Boolean,
    loadingHistory: Boolean,
    loadingHistoryHint: String,
    justSentNonce: Long,
    onLoadOlder: () -> Unit,
    onTurnTap: (PocketModels.TurnNode) -> Unit,
    isSecondarySession: Boolean = false,
    sessionRunning: Boolean = false,
    liveProgressTitle: String = "",
    liveProgressDetail: String = "",
    onOpenSubagents: (() -> Unit)? = null
) {
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val skinTokens = LocalUiSkinTokens.current
    val warnColor = skinTokens.colors.warn
    val dangerColor = skinTokens.colors.danger
    val liveColor = skinTokens.colors.live
    val codexColor = skinTokens.colors.platformAccent("codex")
    val antigravityColor = skinTokens.colors.platformAccent("antigravity")
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val world = remember(mapData, density) { buildAtlasWorld(mapData, density.density) }

    var zoom by remember(mapData.sessionId) { mutableFloatStateOf(0.86f) }
    var camX by remember(mapData.sessionId) { mutableFloatStateOf(400f) }
    var camY by remember(mapData.sessionId) { mutableFloatStateOf(360f) }
    var initialized by remember(mapData.sessionId) { mutableStateOf(false) }
    var highlightLatestUntil by remember(mapData.sessionId) { mutableLongStateOf(0L) }

    fun saveCameraNow() {
        if (initialized && mapData.sessionId.isNotEmpty()) {
            resources.saveCamera(String.format(java.util.Locale.US, "%.2f,%.2f,%.4f", camX, camY, zoom))
        }
    }

    fun fitAtlas() {
        if (canvasSize.width <= 0 || world.allNodes.isEmpty()) return
        val spanX = maxOf(320f, world.maxX - world.minX)
        val spanY = maxOf(260f, world.maxY - world.minY)
        zoom = minOf((canvasSize.width * 0.86f) / spanX, (canvasSize.height * 0.80f) / spanY).coerceIn(0.28f, 1.05f)
        camX = (world.minX + world.maxX) * 0.5f
        camY = (world.minY + world.maxY) * 0.5f
        saveCameraNow()
    }

    fun focusLatestTurn(pulse: Boolean = true) {
        val last = world.allNodes.lastOrNull() ?: return
        camX = last.x
        camY = last.y
        zoom = if (zoom < 0.72f) 0.94f else zoom.coerceIn(0.84f, 1.50f)
        if (pulse) highlightLatestUntil = System.currentTimeMillis() + 1400L
        saveCameraNow()
    }

    // Restore exact saved camera position across reconnect / mode switch / rotation; NEVER yank user on refresh!
    LaunchedEffect(mapData.sessionId, canvasSize, world.allNodes.isNotEmpty()) {
        if (canvasSize.width > 0 && world.allNodes.isNotEmpty() && !initialized) {
            initialized = true
            val raw = resources.camera()
            val parts = raw.split(",")
            val rx = parts.getOrNull(0)?.toFloatOrNull()
            val ry = parts.getOrNull(1)?.toFloatOrNull()
            val rz = parts.getOrNull(2)?.toFloatOrNull()
            if (rx != null && ry != null && rz != null && rz in 0.25f..2.3f) {
                camX = rx.coerceIn(world.minX - 180f, world.maxX + 180f)
                camY = ry.coerceIn(world.minY - 180f, world.maxY + 180f)
                zoom = rz.coerceIn(0.28f, 2.2f)
            } else if (world.islands.size >= 2) {
                fitAtlas()
            } else {
                val last = world.allNodes.last()
                camX = last.x; camY = last.y; zoom = 0.90f
            }
        }
    }

    // Debounced camera persistence after pan/zoom gestures + immediate save on exit
    LaunchedEffect(camX, camY, zoom, initialized) {
        if (!initialized || mapData.sessionId.isEmpty()) return@LaunchedEffect
        delay(220L)
        saveCameraNow()
    }
    DisposableEffect(mapData.sessionId) {
        onDispose { saveCameraNow() }
    }

    // When the USER explicitly sends a new message, smoothly center on their newly sent turn
    LaunchedEffect(justSentNonce) {
        if (justSentNonce > 0L && initialized && world.allNodes.isNotEmpty()) {
            focusLatestTurn(pulse = true)
        }
    }

    // Clear highlight beacon cleanly after pulse expires
    LaunchedEffect(highlightLatestUntil) {
        if (highlightLatestUntil > 0L) {
            val rem = highlightLatestUntil - System.currentTimeMillis()
            if (rem > 0L) delay(rem)
            highlightLatestUntil = 0L
        }
    }

    val latestNode = world.allNodes.lastOrNull()
    val latestOffscreen = remember(latestNode, camX, camY, zoom, canvasSize) {
        if (latestNode == null || canvasSize.width == 0) false
        else {
            val sx = canvasSize.width * 0.5f + (latestNode.x - camX) * zoom
            val sy = canvasSize.height * 0.5f + (latestNode.y - camY) * zoom
            zoom < 0.58f || sx < canvasSize.width * 0.14f || sx > canvasSize.width * 0.86f ||
                sy < canvasSize.height * 0.14f || sy > canvasSize.height * 0.82f
        }
    }

    val textPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
        }
    }
    val subPaint = remember {
        android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
        }
    }

    Box(modifier = Modifier.fillMaxSize().clipToBounds()) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds()
                .onSizeChanged { canvasSize = it }
                .pointerInput(world) {
                    detectTransformGestures { centroid, pan, gestureZoom, _ ->
                        val prevZoom = zoom
                        val nextZoom = (zoom * gestureZoom).coerceIn(0.28f, 2.2f)
                        val fx = centroid.x - size.width * 0.5f
                        val fy = centroid.y - size.height * 0.5f
                        val focusWx = camX + fx / prevZoom
                        val focusWy = camY + fy / prevZoom
                        zoom = nextZoom
                        camX = (focusWx - fx / zoom - pan.x / zoom).coerceIn(world.minX - 160f, world.maxX + 160f)
                        camY = (focusWy - fy / zoom - pan.y / zoom).coerceIn(world.minY - 160f, world.maxY + 160f)
                    }
                }
                .pointerInput(world) {
                    detectTapGestures(
                        onDoubleTap = { tap ->
                            val fx = tap.x - size.width * 0.5f
                            val fy = tap.y - size.height * 0.5f
                            val fwx = camX + fx / zoom
                            val fwy = camY + fy / zoom
                            zoom = when {
                                zoom < 0.56f -> 0.94f
                                zoom < 1.24f -> 1.50f
                                else -> 0.40f
                            }
                            camX = fwx - fx / zoom
                            camY = fwy - fy / zoom
                        },
                        onTap = { tap ->
                            val rw = 114.dp.toPx(); val rh = 70.dp.toPx(); val pad = 10.dp.toPx()
                            val rRect = Rect(size.width - rw - pad, size.height - rh - pad, size.width - pad, size.height - pad)
                            if (rRect.contains(tap)) {
                                val rx = ((tap.x - rRect.left) / rw).coerceIn(0f, 1f)
                                val ry = ((tap.y - rRect.top) / rh).coerceIn(0f, 1f)
                                camX = world.minX + rx * (world.maxX - world.minX)
                                camY = world.minY + ry * (world.maxY - world.minY)
                                return@detectTapGestures
                            }

                            val wx = camX + (tap.x - size.width * 0.5f) / zoom
                            val wy = camY + (tap.y - size.height * 0.5f) / zoom

                            if (zoom < 0.56f) {
                                val hitIsland = world.islands.firstOrNull { il ->
                                    val dx = (wx - il.cx) / il.rx
                                    val dy = (wy - il.cy) / il.ry
                                    dx * dx + dy * dy <= 1.30f
                                }
                                if (hitIsland != null) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    camX = hitIsland.cx; camY = hitIsland.cy; zoom = 0.95f
                                    return@detectTapGestures
                                }
                            } else {
                                val hitR = if (zoom >= 1.24f) 115f / zoom else 46f / zoom
                                val hitNode = world.allNodes.minByOrNull { hypot(it.x - wx, it.y - wy) }
                                if (hitNode != null && hypot(hitNode.x - wx, hitNode.y - wy) <= hitR) {
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    onTurnTap(hitNode.turn)
                                }
                            }
                        }
                    )
                }
        ) {
            val w = size.width; val h = size.height
            fun sx(wx: Float) = w * 0.5f + (wx - camX) * zoom
            fun sy(wy: Float) = h * 0.5f + (wy - camY) * zoom

            // Subtle nautical latitude/longitude grid
            val grid = 86.dp.toPx() * zoom.coerceIn(0.45f, 1.3f)
            val ox = (w * 0.5f - camX * zoom) % grid
            val oy = (h * 0.5f - camY * zoom) % grid
            val gridCol = Color.White.copy(alpha = 0.11f)
            var gx = ox
            while (gx < w) { drawLine(gridCol, Offset(gx, 0f), Offset(gx, h), strokeWidth = 0.7.dp.toPx()); gx += grid }
            var gy = oy
            while (gy < h) { drawLine(gridCol, Offset(0f, gy), Offset(w, gy), strokeWidth = 0.7.dp.toPx()); gy += grid }

            if (world.allNodes.isEmpty()) return@Canvas

            val macro = zoom < 0.56f
            val deep = zoom >= 1.24f

            // Inter-island glowing river
            if (world.islands.size >= 2) {
                val river = Path()
                world.islands.forEachIndexed { i, il ->
                    val x = sx(il.cx); val y = sy(il.cy)
                    if (i == 0) river.moveTo(x, y)
                    else {
                        val prev = world.islands[i - 1]
                        val px = sx(prev.cx); val py = sy(prev.cy)
                        val mx = (px + x) * 0.5f
                        river.cubicTo(mx, py, mx, y, x, y)
                    }
                }
                drawPath(river, color = Color.White.copy(alpha = 0.45f), style = Stroke(width = (4.5.dp.toPx() * zoom).coerceAtLeast(2.dp.toPx()), cap = StrokeCap.Round))
            }

            // Organic contour-ring Topic Islands
            for (il in world.islands) {
                val ix = sx(il.cx); val iy = sy(il.cy)
                val irx = il.rx * zoom; val iry = il.ry * zoom
                if (ix + irx * 1.4f < 0 || ix - irx * 1.4f > w || iy + iry * 1.4f < 0 || iy - iry * 1.4f > h) continue
                val seed = abs(il.chapter.id.hashCode()) % 100

                for (ring in 2 downTo 1) {
                    val m = 1f + ring * 0.14f
                    drawPath(
                        path = buildOrganicPath(ix, iy, irx * m, iry * m, seed),
                        color = Color.White.copy(alpha = 0.12f + (2 - ring) * 0.08f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
                val bodyPath = buildOrganicPath(ix, iy, irx, iry, seed)
                drawPath(
                    path = bodyPath,
                    brush = Brush.radialGradient(
                        colors = listOf(il.color.copy(alpha = 0.34f), il.color.copy(alpha = 0.12f)),
                        center = Offset(ix, iy),
                        radius = maxOf(irx, iry) * 1.1f
                    )
                )
                drawPath(path = bodyPath, color = Color.White.copy(alpha = 0.62f), style = Stroke(width = 1.5.dp.toPx()))

                val titleText = "🏝 ${il.chapter.title}"
                textPaint.textSize = (if (macro) 12.5.dp else 11.5.dp).toPx()
                val tw = textPaint.measureText(titleText) + 20.dp.toPx()
                val th = 24.dp.toPx()
                val ty = iy - iry - th - 6.dp.toPx()
                drawRoundRect(
                    color = Color.Black.copy(alpha = if (nightMode) 0.46f else 0.26f),
                    topLeft = Offset(ix - tw * 0.5f, ty),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(th * 0.5f)
                )
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.34f),
                    topLeft = Offset(ix - tw * 0.5f, ty),
                    size = Size(tw, th),
                    cornerRadius = CornerRadius(th * 0.5f),
                    style = Stroke(0.8.dp.toPx())
                )
                drawIntoCanvas { c ->
                    textPaint.color = android.graphics.Color.WHITE
                    c.nativeCanvas.drawText(titleText, ix, ty + th * 0.68f, textPaint)
                    if (macro) {
                        subPaint.textSize = 10.dp.toPx()
                        subPaint.color = android.graphics.Color.argb(235, 244, 250, 255)
                        val info = "${il.nodes.size}轮" + (if (il.totalTools > 0) " · ⚙${il.totalTools}" else "") + (if (il.totalErrors > 0) " · ⚠${il.totalErrors}" else "")
                        c.nativeCanvas.drawText(info, ix, iy + iry + 15.dp.toPx(), subPaint)
                    }
                }
            }

            // Connect turn trajectory smoothly inside every island (always visible!)
            for (il in world.islands) {
                if (il.nodes.size < 2) continue
                val p = Path()
                il.nodes.forEachIndexed { idx, n ->
                    val x = sx(n.x); val y = sy(n.y)
                    if (idx == 0) p.moveTo(x, y)
                    else {
                        val pr = il.nodes[idx - 1]
                        val px = sx(pr.x); val py = sy(pr.y)
                        p.quadraticTo((px + x) * 0.5f, py, x, y)
                    }
                }
                drawPath(
                    p,
                    color = Color.White.copy(alpha = if (macro) 0.36f else 0.52f),
                    style = Stroke(width = (if (macro) 1.4.dp else 2.dp).toPx(), cap = StrokeCap.Round)
                )
            }

            // Visible Turn Nodes & Branching Tool Moons
            val cull = 200.dp.toPx()
            world.allNodes.forEachIndexed { idx, nl ->
                val x = sx(nl.x); val y = sy(nl.y)
                if (x < -cull || x > w + cull || y < -cull || y > h + cull) return@forEachIndexed
                val t = nl.turn
                val isUser = t.role == "user"
                val isLast = idx == world.allNodes.lastIndex
                val hue = when {
                    t.status == "uncertain" -> warnColor
                    t.status == "rejected" || t.tools.errorCount > 0 -> dangerColor
                    isUser -> ArchipelagoIslandHues[2]
                    else -> nl.islandColor
                }

                if (macro) {
                    val r = (if (isLast && streamingActive) 8.dp else if (t.tools.total() > 0) 6.dp else 4.5.dp).toPx()
                    drawCircle(Color.White.copy(alpha = 0.35f), radius = r * 1.9f, center = Offset(x, y))
                    drawCircle(hue, radius = r, center = Offset(x, y))
                    drawCircle(Color.White.copy(alpha = 0.9f), radius = r, center = Offset(x, y), style = Stroke(1.dp.toPx()))
                } else if (!deep) {
                    val r = (if (isLast && streamingActive) 28.dp else 24.dp).toPx() * zoom.coerceIn(0.84f, 1.15f)
                    val moons = buildList {
                        if (t.tools.readCount > 0) add("📖${t.tools.readCount}" to codexColor)
                        if (t.tools.editCount > 0) add("✏️${t.tools.editCount}" to antigravityColor)
                        if (t.tools.cmdCount > 0) add("⚡${t.tools.cmdCount}" to liveColor)
                        if (t.tools.errorCount > 0) add("⚠${t.tools.errorCount}" to dangerColor)
                        if (t.hasAttachment) add("🖼" to ArchipelagoIslandHues[3])
                    }
                    val orbit = r + 16.dp.toPx()
                    moons.forEachIndexed { mi, (lbl, col) ->
                        val ang = -PI * 0.78 + mi * 0.64
                        val mx = x + (cos(ang) * orbit).toFloat()
                        val my = y + (sin(ang) * orbit).toFloat()
                        drawLine(Color.White.copy(alpha = 0.55f), Offset(x, y), Offset(mx, my), strokeWidth = 1.2.dp.toPx())
                        drawCircle(col.copy(alpha = 0.92f), radius = 11.dp.toPx(), center = Offset(mx, my))
                        drawIntoCanvas { c ->
                            subPaint.textSize = 8.dp.toPx()
                            subPaint.color = android.graphics.Color.WHITE
                            c.nativeCanvas.drawText(lbl, mx, my + 3.dp.toPx(), subPaint)
                        }
                    }
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(Color.White.copy(alpha = 0.12f), hue.copy(alpha = 0.30f), hue.copy(alpha = 0.78f)),
                            center = Offset(x - r * 0.22f, y - r * 0.28f),
                            radius = r * 1.1f
                        ),
                        radius = r,
                        center = Offset(x, y)
                    )
                    // Mini bubble specular highlight glint
                    drawCircle(
                        color = Color.White.copy(alpha = 0.85f),
                        radius = r * 0.16f,
                        center = Offset(x - r * 0.42f, y - r * 0.42f)
                    )
                    drawCircle(
                        color = if (isLast && (streamingActive || highlightLatestUntil > 0L)) liveColor else Color.White.copy(alpha = 0.90f),
                        radius = r,
                        center = Offset(x, y),
                        style = Stroke(width = (if (isLast && (streamingActive || highlightLatestUntil > 0L)) 2.6.dp else 1.5.dp).toPx())
                    )
                    if (isLast && highlightLatestUntil > 0L) {
                        drawCircle(
                            color = liveColor.copy(alpha = 0.42f),
                            radius = r * 1.42f,
                            center = Offset(x, y),
                            style = Stroke(width = 2.2.dp.toPx())
                        )
                    }
                    val lbl = PocketModels.truncate(t.shortLabel, 11)
                    subPaint.textSize = 9.5.dp.toPx()
                    val lw = subPaint.measureText(lbl) + 12.dp.toPx()
                    val lh = 17.dp.toPx()
                    drawRoundRect(
                        color = Color.Black.copy(alpha = if (nightMode) 0.42f else 0.26f),
                        topLeft = Offset(x - lw * 0.5f, y + r + 4.dp.toPx()),
                        size = Size(lw, lh),
                        cornerRadius = CornerRadius(lh * 0.5f)
                    )
                    drawIntoCanvas { c ->
                        textPaint.textSize = 10.5.dp.toPx()
                        textPaint.color = android.graphics.Color.WHITE
                        c.nativeCanvas.drawText("${if (isUser) "你" else "AI"} #${t.turnIndex + 1}", x, y + 3.5.dp.toPx(), textPaint)
                        subPaint.color = android.graphics.Color.WHITE
                        c.nativeCanvas.drawText(lbl, x, y + r + 15.dp.toPx(), subPaint)
                    }
                } else {
                    val cw = 188.dp.toPx(); val ch = 118.dp.toPx()
                    val left = x - cw * 0.5f; val top = y - ch * 0.5f
                    drawRoundRect(
                        color = if (nightMode) Color(0xDC131E34) else Color(0xECFFFFFF),
                        topLeft = Offset(left, top),
                        size = Size(cw, ch),
                        cornerRadius = CornerRadius(18.dp.toPx())
                    )
                    drawRoundRect(
                        color = hue.copy(alpha = 0.78f),
                        topLeft = Offset(left, top),
                        size = Size(cw, ch),
                        cornerRadius = CornerRadius(18.dp.toPx()),
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                    drawIntoCanvas { c ->
                        textPaint.textSize = 11.dp.toPx()
                        textPaint.color = hue.toArgb()
                        c.nativeCanvas.drawText("${if (isUser) "你" else "AI"} · 轮次 #${t.turnIndex + 1}", x, top + 18.dp.toPx(), textPaint)
                        subPaint.textSize = 11.dp.toPx()
                        subPaint.color = (if (nightMode) Color(0xFFEAF2FC) else Color(0xFF192B38)).toArgb()
                        val txt = PocketModels.truncate((t.fullText.ifBlank { t.shortLabel }).replace(Regex("\\s+"), " "), 46)
                        val mid = (txt.length / 2).coerceAtLeast(1)
                        c.nativeCanvas.drawText(txt.take(mid), x, top + 46.dp.toPx(), subPaint)
                        if (txt.length > mid) c.nativeCanvas.drawText(txt.drop(mid), x, top + 64.dp.toPx(), subPaint)
                        subPaint.textSize = 9.5.dp.toPx()
                        subPaint.color = (if (nightMode) Color(0xFF5CD6C6) else Color(0xFF126E6A)).toArgb()
                        c.nativeCanvas.drawText("点开完整 Markdown 精读", x, top + ch - 12.dp.toPx(), subPaint)
                    }
                }
            }

            // 2D Mini-Atlas Radar
            val rw = 114.dp.toPx(); val rh = 70.dp.toPx(); val pad = 10.dp.toPx()
            val rx0 = w - rw - pad; val ry0 = h - rh - pad
            drawRoundRect(Color.Black.copy(alpha = 0.34f), Offset(rx0, ry0), Size(rw, rh), CornerRadius(12.dp.toPx()))
            drawRoundRect(Color.White.copy(alpha = 0.35f), Offset(rx0, ry0), Size(rw, rh), CornerRadius(12.dp.toPx()), style = Stroke(1.dp.toPx()))
            val spanX = maxOf(1f, world.maxX - world.minX)
            val spanY = maxOf(1f, world.maxY - world.minY)
            for (il in world.islands) {
                val ix = rx0 + 6.dp.toPx() + ((il.cx - world.minX) / spanX) * (rw - 12.dp.toPx())
                val iy = ry0 + 6.dp.toPx() + ((il.cy - world.minY) / spanY) * (rh - 12.dp.toPx())
                drawCircle(il.color.copy(alpha = 0.85f), radius = 5.dp.toPx(), center = Offset(ix, iy))
            }
            val vx = rx0 + 6.dp.toPx() + ((camX - world.minX) / spanX) * (rw - 12.dp.toPx())
            val vy = ry0 + 6.dp.toPx() + ((camY - world.minY) / spanY) * (rh - 12.dp.toPx())
            drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(vx.coerceIn(rx0 + 6, rx0 + rw - 6), vy.coerceIn(ry0 + 6, ry0 + rh - 6)))
        }

        // Top-right quick LOD presets
        Row(
            modifier = Modifier.align(Alignment.TopEnd).padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("全景" to 0.42f, "群岛" to 0.92f, "精读" to 1.48f).forEach { (lbl, target) ->
                HeaderPill(lbl) {
                    if (target < 0.5f) fitAtlas() else {
                        zoom = target
                        saveCameraNow()
                    }
                }
            }
        }

        // Bottom-left 1-tap "Jump to Latest Turn" + optional "Load Earlier" glass pills
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (latestNode != null) {
                val activeGlow = latestOffscreen || streamingActive
                Row(
                    modifier = Modifier
                        .semantics { contentDescription = "回到最近一轮" }
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(
                            if (activeGlow) liveColor.copy(alpha = if (nightMode) 0.36f else 0.84f)
                            else Color.Black.copy(alpha = if (nightMode) 0.44f else 0.28f)
                        )
                        .border(
                            width = if (activeGlow) 1.2.dp else 0.9.dp,
                            color = if (activeGlow) Color.White.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.36f),
                            shape = CircleShape
                        )
                        .clickable {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            focusLatestTurn(pulse = true)
                        }
                        .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (activeGlow) Color.White else liveColor)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "最新 #${latestNode.turn.turnIndex + 1}",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White
                    )
                }
            }
            if (hasOlder) {
                Row(
                    modifier = Modifier
                        .semantics { contentDescription = "加载更早消息" }
                        .height(36.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = if (nightMode) 0.44f else 0.28f))
                        .border(0.9.dp, Color.White.copy(alpha = 0.42f), CircleShape)
                        .clickable(enabled = !loadingHistory) { onLoadOlder() }
                        .padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (loadingHistory) {
                        CircularProgressIndicator(modifier = Modifier.size(13.dp), strokeWidth = 1.8.dp, color = Color.White)
                        Spacer(Modifier.width(6.dp))
                        Text("查找更早…", fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    } else {
                        Text("↑ 加载更早", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                    }
                }
            }
        }

        // Empty-canvas state: clearly show history-walk progress or manual continue button instead of blank grid
        if (world.allNodes.isEmpty()) {
            HistoryEmptyOverlay(
                loadingHistory = loadingHistory,
                loadingHistoryHint = loadingHistoryHint,
                hasOlder = hasOlder,
                nightMode = nightMode,
                onLoadOlder = onLoadOlder,
                modifier = Modifier.align(Alignment.Center),
                isSecondarySession = isSecondarySession,
                sessionRunning = sessionRunning,
                liveProgressTitle = liveProgressTitle,
                liveProgressDetail = liveProgressDetail,
                onOpenSubagents = onOpenSubagents
            )
        }

        // Top-left live atlas badge
        Box(
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(10.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.26f))
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            val modeName = if (zoom < 0.56f) "宏观全景" else if (zoom >= 1.24f) "卡片精读" else "群岛漫游"
            Text("$modeName · ${world.islands.size}岛 ${mapData.totalTurns}轮 · ${(zoom * 100).roundToInt()}%", fontSize = 11.sp, color = Color.White)
        }
    }
}

internal fun buildOrganicPath(cx: Float, cy: Float, rx: Float, ry: Float, seed: Int): Path {
    val p = Path()
    val steps = 36
    for (i in 0..steps) {
        val t = (2.0 * PI * i / steps).toFloat()
        val wave = 1f + 0.065f * sin(3f * t + seed) + 0.045f * cos(5f * t - seed * 1.4f)
        val px = cx + cos(t) * rx * wave
        val py = cy + sin(t) * ry * wave
        if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
    }
    p.close()
    return p
}

internal fun buildAtlasWorld(data: PocketModels.ConversationMapData, d: Float): AtlasWorld {
    if (data.turns.isEmpty()) return AtlasWorld(emptyList(), emptyList(), 0f, 0f, 800f, 600f)
    val chList = if (data.chapters.isNotEmpty()) data.chapters else listOf(
        PocketModels.ChapterIsland().apply {
            id = "ch-0"; title = "主航线"; startTurn = 0; endTurn = data.turns.lastIndex; color = 0xFF1CC2B0.toInt()
        }
    )
    val buckets = LinkedHashMap<String, MutableList<PocketModels.TurnNode>>()
    chList.forEach { buckets[it.id] = mutableListOf() }
    data.turns.forEach { t -> (buckets[t.chapterId] ?: buckets.values.first()).add(t) }

    val islands = mutableListOf<IslandGeo>()
    val allNodes = mutableListOf<TurnGeo>()
    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
    var maxX = -Float.MAX_VALUE; var maxY = -Float.MAX_VALUE

    var idx = 0
    for (ch in chList) {
        val turns = buckets[ch.id].orEmpty()
        if (turns.isEmpty()) continue
        val ix = 260f * d + idx * 460f * d
        val iy = 360f * d + sin(idx * 1.15f) * 190f * d + (if (idx % 2 == 0) -35f else 45f) * d
        val cols = ceil(sqrt(turns.size * 1.4)).toInt().coerceIn(2, 4)
        val rows = ceil(turns.size.toDouble() / cols).toInt()
        val spreadX = 150f * d; val spreadY = 110f * d
        val halfW = (cols - 1) * spreadX * 0.5f; val halfH = (rows - 1) * spreadY * 0.5f
        val rx = maxOf(170f * d, halfW + 120f * d); val ry = maxOf(140f * d, halfH + 102f * d)
        val col = ArchipelagoIslandHues[idx % ArchipelagoIslandHues.size]

        val nodeGeos = turns.mapIndexed { k, t ->
            val r = k / cols; val cInR = k % cols
            val c = if (r % 2 == 0) cInR else (cols - 1 - cInR)
            val nx = ix - halfW + c * spreadX + cos(k * 1.3f + idx) * 12f * d
            val ny = iy - halfH + r * spreadY + sin(k * 1.9f + idx) * 18f * d
            TurnGeo(t, nx, ny, col)
        }
        allNodes.addAll(nodeGeos)
        islands.add(IslandGeo(ch, ix, iy, rx, ry, col, turns.sumOf { it.tools.total() }, turns.sumOf { it.tools.errorCount }, nodeGeos))
        minX = minOf(minX, ix - rx - 80f * d); maxX = maxOf(maxX, ix + rx + 80f * d)
        minY = minOf(minY, iy - ry - 80f * d); maxY = maxOf(maxY, iy + ry + 80f * d)
        idx++
    }
    return AtlasWorld(islands, allNodes, minX, minY, maxX, maxY)
}

@Composable
internal fun HeaderPill(label: String, desc: String = label, nightMode: Boolean = false, onClick: () -> Unit) {
    val skinTokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val resolvedTokens = if (skinTokens.night == nightMode) {
        skinTokens
    } else {
        remember(surfaceProvider, nightMode, skinTokens.palette) {
            surfaceProvider.resolveTokens(night = nightMode, palette = skinTokens.palette)
        }
    }
    Box(
        modifier = Modifier
            .semantics { contentDescription = desc }
            .height(30.dp)
            .let { mod ->
                with(surfaceProvider) {
                    mod.controlPillSurface(
                        tokens = resolvedTokens,
                        shape = CircleShape,
                        active = false,
                        tint = resolvedTokens.colors.accent,
                    )
                }
            }
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = resolvedTokens.colors.inkPrimary)
    }
}
