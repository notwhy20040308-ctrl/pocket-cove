package com.lumi.agentpocket

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val MAX_TEXTURE_BYTES = 4 * 1024 * 1024
private const val MAX_SOURCE_EDGE = 8192
private const val MAX_DECODED_EDGE = 512
private const val TEXTURE_CACHE_BYTES = 8 * 1024 * 1024

private object PocketTextureCache {
    private data class Key(val digest: String, val path: String)
    private data class Entry(val image: ImageBitmap?)

    private val decodeLock = Mutex()
    private val cache = object : LruCache<Key, Entry>(TEXTURE_CACHE_BYTES) {
        override fun sizeOf(key: Key, value: Entry): Int =
            value.image?.let { it.width * it.height * 4 } ?: 1024
    }

    suspend fun load(pack: PocketPack, name: String): ImageBitmap? {
        val key = Key(pack.digest, name)
        cache.get(key)?.let { return it.image }
        return withContext(Dispatchers.IO) {
            decodeLock.withLock {
                val entry = cache.get(key) ?: Entry(pack.assets[name]?.let(::decode)).also { cache.put(key, it) }
                entry.image
            }
        }
    }

    private fun decode(bytes: ByteArray): ImageBitmap? {
        if (bytes.size !in 1..MAX_TEXTURE_BYTES) return null
        return try {
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth !in 1..MAX_SOURCE_EDGE || options.outHeight !in 1..MAX_SOURCE_EDGE) return null
            if (options.outMimeType !in setOf("image/png", "image/jpeg", "image/webp")) return null

            var sample = 1
            while (maxOf(options.outWidth, options.outHeight) > MAX_DECODED_EDGE * sample) sample *= 2
            options.inJustDecodeBounds = false
            options.inSampleSize = sample
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
            if (bitmap.width <= MAX_DECODED_EDGE && bitmap.height <= MAX_DECODED_EDGE) {
                bitmap.asImageBitmap()
            } else {
                bitmap.recycle()
                null
            }
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

@Composable
internal fun rememberPocketTextures(
    pack: PocketPack,
    layers: List<PocketMaterialLayer>
): Map<String, ImageBitmap> {
    val assets = remember(layers) { layers.filterIsInstance<PocketMaterialLayer.Texture>().map { it.asset }.distinct() }
    var decoded by remember(pack.digest, assets) { mutableStateOf(emptyMap<String, ImageBitmap>()) }
    if (assets.isNotEmpty()) {
        LaunchedEffect(pack.digest, assets) {
            decoded = buildMap {
                for (asset in assets) PocketTextureCache.load(pack, asset)?.let { put(asset, it) }
            }
        }
    }
    return decoded
}

internal fun Modifier.pocketMaterialLayers(
    layers: List<PocketMaterialLayer>,
    shape: Shape,
    dark: Boolean,
    textures: Map<String, ImageBitmap>
): Modifier {
    if (layers.isEmpty()) return this
    return drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val draws = layers.mapNotNull { layer ->
            val draw: (DrawScope.() -> Unit)? = when (layer) {
                is PocketMaterialLayer.Fill -> ({ drawRect(layer.color) })
                is PocketMaterialLayer.Gradient -> {
                    val brush = Brush.verticalGradient(listOf(layer.from, layer.to))
                    val drawGradient: DrawScope.() -> Unit = { drawRect(brush) }
                    drawGradient
                }
                is PocketMaterialLayer.Grain -> PaperTextureCache.overlayBrush(dark)?.let { brush ->
                    val tint = layer.color?.let { ColorFilter.tint(it.copy(alpha = 1f)) }
                    val alpha = layer.opacity * (layer.color?.alpha ?: 1f)
                    val drawGrain: DrawScope.() -> Unit = { drawRect(brush, alpha = alpha, colorFilter = tint) }
                    drawGrain
                }
                is PocketMaterialLayer.Rim -> {
                    val stroke = Stroke(width = 2.dp.toPx())
                    val drawRim: DrawScope.() -> Unit = { drawOutline(outline, layer.color, style = stroke) }
                    drawRim
                }
                is PocketMaterialLayer.Texture -> textures[layer.asset]?.let { image ->
                    val destination = IntSize(size.width.toInt(), size.height.toInt())
                    val drawTexture: DrawScope.() -> Unit = { drawCoveredTexture(image, destination, layer.opacity) }
                    drawTexture
                }
            }
            draw
        }
        onDrawBehind {
            if (size.width > 0f && size.height > 0f) draws.forEach { draw -> draw() }
        }
    }
}

private fun DrawScope.drawCoveredTexture(image: ImageBitmap, destination: IntSize, opacity: Float) {
    if (destination.width < 1 || destination.height < 1) return
    val scale = maxOf(
        destination.width.toFloat() / image.width,
        destination.height.toFloat() / image.height
    )
    val width = (destination.width / scale).toInt().coerceIn(1, image.width)
    val height = (destination.height / scale).toInt().coerceIn(1, image.height)
    drawImage(
        image = image,
        srcOffset = IntOffset((image.width - width) / 2, (image.height - height) / 2),
        srcSize = IntSize(width, height),
        dstSize = destination,
        alpha = opacity
    )
}
