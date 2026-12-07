package com.lumi.agentpocket

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropGlowOverlay
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropImageScale
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropLayerSpec
import com.lumi.agentpocket.ui.contract.backdrop.UiBackdropSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runtime renderer for [UiBackdropLayerSpec] (P-2OC).
 * Supports swappable base sources (procedural silk shader, solid paper stock, or ordinary local image assets)
 * paired with optional luminous overlays (soft backlight curves or ambient glow halos) plus readability scrim.
 * Upper-layer real-time GLES 3.0 glass lenses automatically sample and refract whatever this layer draws.
 */
@Composable
internal fun BackdropLayerHost(
    spec: UiBackdropLayerSpec,
    nightMode: Boolean,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val normalized = spec.normalized()
    Box(modifier = modifier.fillMaxSize()) {
        when (val source = normalized.source) {
            is UiBackdropSource.ProceduralShader -> {
                DreamyStaticBackdrop(
                    nightMode = nightMode,
                    palette = source.palette,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is UiBackdropSource.SolidPaper -> {
                JournalBackdrop(
                    night = nightMode,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            is UiBackdropSource.ImageAsset -> {
                val bitmapState = produceState<ImageBitmap?>(initialValue = null, key1 = source.uri) {
                    value = withContext(Dispatchers.IO) {
                        runCatching {
                            val file = File(source.uri.removePrefix("file://"))
                            if (file.isFile) BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap() else null
                        }.getOrNull()
                    }
                }
                val bmp = bitmapState.value
                if (bmp != null) {
                    Image(
                        bitmap = bmp,
                        contentDescription = null,
                        contentScale = when (source.scaleMode) {
                            UiBackdropImageScale.COVER -> ContentScale.Crop
                            UiBackdropImageScale.CONTAIN -> ContentScale.Fit
                            UiBackdropImageScale.TILE -> ContentScale.FillBounds
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    DreamyStaticBackdrop(
                        nightMode = nightMode,
                        palette = "mint",
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }

        when (val glow = normalized.glowOverlay) {
            UiBackdropGlowOverlay.None -> Unit

            is UiBackdropGlowOverlay.BacklightCurve -> {
                val alphaBoost = (glow.intensity * if (nightMode) 0.22f else 0.18f).coerceIn(0f, 0.45f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                accentColor.copy(alpha = alphaBoost),
                                Color.White.copy(alpha = alphaBoost * 0.45f),
                                Color.Transparent,
                                accentColor.copy(alpha = alphaBoost * 0.55f),
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height),
                        ),
                    )
                }
            }

            is UiBackdropGlowOverlay.AmbientGlow -> {
                val alphaBoost = (glow.intensity * if (nightMode) 0.26f else 0.20f).coerceIn(0f, 0.50f)
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val center = Offset(size.width * glow.anchorX, size.height * glow.anchorY)
                    val radius = size.maxDimension * 0.72f
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                accentColor.copy(alpha = alphaBoost),
                                Color.White.copy(alpha = alphaBoost * 0.28f),
                                Color.Transparent,
                            ),
                            center = center,
                            radius = radius.coerceAtLeast(1f),
                        ),
                    )
                }
            }
        }

        if (normalized.scrimAlpha > 0.001f) {
            val scrimBase = if (nightMode) Color.Black else Color.White
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(scrimBase.copy(alpha = normalized.scrimAlpha)),
            )
        }
    }
}
