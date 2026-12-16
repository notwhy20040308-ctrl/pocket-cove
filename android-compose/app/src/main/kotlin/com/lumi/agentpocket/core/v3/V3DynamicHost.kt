package com.lumi.agentpocket

import android.content.Context
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.block.host.V3DynamicCatalog
import com.lumi.agentpocket.skin.glass.GlassLiveOverrides
import com.lumi.agentpocket.material.engine.LocalMaterialThemeV3
import com.lumi.agentpocket.material.engine.UiDesignTokensV3
import com.lumi.agentpocket.material.engine.V3MaterialBackdrop
import com.lumi.agentpocket.material.engine.V3MaterialTheme
import com.lumi.agentpocket.material.engine.v3MaterialSurface
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.sheet.UiSheetChromeSpec
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.QuotaLayoutMode
import com.lumi.agentpocket.ui.contract.tokens.UiColorTokens
import com.lumi.agentpocket.ui.contract.tokens.UiMetricsTokens
import com.lumi.agentpocket.ui.contract.tokens.UiShapeTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinCapabilities
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiTypographyTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

internal val LocalV3DynamicCatalog = compositionLocalOf { V3DynamicCatalog() }

/**
 * Runtime host for gateway-driven v3 dynamic themes (unified [UiDesignTokensV3] + GLES 3.0 `.frag`)
 * and DivKit building blocks (`/api/app/v3/catalog` + SSE `event: v3Catalog`).
 *
 * Adding, editing, or deleting a theme folder on PC dynamically registers, updates, or unregisters
 * `"v3:<themeId>"` plugins in [UiSkinRegistry] with ZERO APK rebuild on both Phone & Android 12 Tablet.
 */
internal object V3CatalogRuntime {
    internal const val SKIN_PREFIX: String = "v3:"
    private const val CACHE_FILENAME: String = "v3-catalog-cache.json"

    private val lock = Any()
    private val _catalogFlow = MutableStateFlow(V3DynamicCatalog())
    val catalogFlow: StateFlow<V3DynamicCatalog> = _catalogFlow.asStateFlow()
    private val _glassLiveRevisionFlow = MutableStateFlow("builtin")
    val glassLiveRevisionFlow: StateFlow<String> = _glassLiveRevisionFlow.asStateFlow()

    @Volatile
    private var initialized = false
    @Volatile
    private var cacheFile: File? = null
    @Volatile
    private var lastEtag: String? = null
    @Volatile
    private var lastCatalogSource: String? = null
    private val registeredDynamicIds = LinkedHashSet<String>()

    fun isV3SkinId(skinId: String?): Boolean =
        skinId?.startsWith(SKIN_PREFIX) == true

    fun rawThemeId(skinId: String?): String? =
        skinId?.takeIf { it.startsWith(SKIN_PREFIX) }?.removePrefix(SKIN_PREFIX)?.takeIf { it.isNotBlank() }

    fun skinIdFor(themeId: String): String = "$SKIN_PREFIX${themeId.trim().lowercase()}"

    fun initialize(context: Context) {
        synchronized(lock) {
            if (initialized) return
            val f = File(context.applicationContext.filesDir, CACHE_FILENAME)
            cacheFile = f
            initialized = true
            runCatching {
                if (f.isFile && f.length() in 2..2_097_152) {
                    applyIncomingCatalogJson(JSONObject(f.readText(Charsets.UTF_8)), persist = false)
                }
            }
        }
    }

    fun applyIncomingCatalogJson(raw: JSONObject?, persist: Boolean = true): V3DynamicCatalog {
        if (raw == null) return _catalogFlow.value
        val parsed = V3DynamicCatalog.fromJson(raw)
        synchronized(lock) {
            syncDynamicSkinsLocked(parsed)
            GlassLiveThemeParser.applyFromCatalog(parsed)
            _glassLiveRevisionFlow.value = GlassLiveOverrides.currentBundle.revision
            _catalogFlow.value = parsed
            if (persist) {
                cacheFile?.let { file ->
                    runCatching {
                        val tmp = File(file.parentFile, "$CACHE_FILENAME.tmp")
                        tmp.writeText(raw.toString(), Charsets.UTF_8)
                        tmp.renameTo(file)
                    }
                }
            }
        }
        return parsed
    }

    private var catalogFlight: Pair<String, CompletableDeferred<Boolean>>? = null

    suspend fun refreshFromGateway(context: Context, store: PocketStore): Boolean = withContext(Dispatchers.IO) {
        val source = runCatching {
            val ep = PocketHttp.activeEndpoint(store) ?: return@withContext false
            listOf(store.hostId, ep.channel, ep.baseUrl, PocketHttp.knownGatewayId(store, ep)).joinToString("|")
        }.getOrElse { return@withContext false }
        refreshCatalog(source) { etag ->
            PocketHttp.requestWithEtag(context, store, "/api/app/v3/catalog", etag)
        }
    }

    internal suspend fun refreshCatalog(
        source: String,
        fetch: suspend (String?) -> PocketHttp.ConditionalResult,
    ): Boolean {
        val request = CompletableDeferred<Boolean>()
        val existing = synchronized(lock) {
            val current = catalogFlight
            if (current?.first == source) current.second else {
                catalogFlight = source to request
                null
            }
        }
        if (existing != null) return existing.await()
        var applied = false
        try {
            val etag = synchronized(lock) { lastEtag.takeIf { lastCatalogSource == source } }
            val response = fetch(etag)
            synchronized(lock) {
                if (catalogFlight?.second !== request) return false
                if (!response.notModified) {
                    val body = response.body ?: return false
                    applyIncomingCatalogJson(body, persist = true)
                    lastCatalogSource = source
                    lastEtag = response.etag
                }
                applied = true
            }
            return true
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        } finally {
            synchronized(lock) { if (catalogFlight?.second === request) catalogFlight = null }
            request.complete(applied)
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            for (skinId in registeredDynamicIds) {
                UiSkinRegistry.unregister(skinId)
            }
            registeredDynamicIds.clear()
            GlassLiveOverrides.reset()
            _glassLiveRevisionFlow.value = "builtin"
            _catalogFlow.value = V3DynamicCatalog()
            lastEtag = null
            lastCatalogSource = null
            catalogFlight = null
        }
    }

    private fun syncDynamicSkinsLocked(catalog: V3DynamicCatalog) {
        val nextIds = LinkedHashSet<String>()
        for (theme in catalog.themeCatalog.themes) {
            // Never expose the internal fallback placeholder theme as a selectable dynamic skin.
            if (theme.id == V3MaterialTheme.BUILTIN_DEFAULT.id) continue
            val skinId = skinIdFor(theme.id)
            nextIds.add(skinId)
            UiSkinRegistry.register(V3DynamicSkinPlugin(skinId = skinId, theme = theme))
        }
        val removed = registeredDynamicIds.filter { it !in nextIds }
        for (oldId in removed) {
            UiSkinRegistry.unregister(oldId)
        }
        registeredDynamicIds.clear()
        registeredDynamicIds.addAll(nextIds)
    }
}

internal class V3DynamicSkinPlugin(
    private val skinId: String,
    private val theme: V3MaterialTheme,
) : UiSkinPlugin {
    override val meta: UiSkinMeta = UiSkinMeta(
        id = skinId,
        title = theme.displayName,
        subtitle = if (theme.hasCustomShaders) "GLES 3.0 动态材质" else "v3 动态主题",
        badge = if (theme.hasCustomShaders) "GLES 3.0" else "v3",
        supportsLiveBackdrop = false,
        supportsDayMode = true,
        supportsNightMode = true,
    )

    override val surfaceProvider: UiSurfaceProvider = V3DynamicSurfaceProvider(skinId = skinId, theme = theme)
}

internal class V3DynamicSurfaceProvider(
    override val skinId: String,
    private val theme: V3MaterialTheme,
) : UiSurfaceProvider {
    override val supportsLiveBackdrop: Boolean = false

    override fun resolveTokens(night: Boolean, palette: String): UiSkinTokens {
        val t: UiDesignTokensV3 = theme.tokensFor(night)
        val r = t.cornerRadiusDp.dp
        val isDarkAccent = (0.2126f * t.accent.red + 0.7152f * t.accent.green + 0.0722f * t.accent.blue) < 0.52f
        return UiSkinTokens(
            skinId = skinId,
            night = night,
            palette = palette,
            colors = UiColorTokens(
                inkPrimary = t.inkPrimary,
                inkSecondary = t.inkSecondary,
                accent = t.accent,
                sealAccent = t.accent,
                warn = if (night) Color(0xFFE5A44D) else Color(0xFFC8740A),
                live = if (night) Color(0xFF4ADE80) else Color(0xFF178B5E),
                danger = if (night) Color(0xFFF87171) else Color(0xFFC73838),
                runningAccent = t.accent,
                divider = t.divider,
                cardBg = t.surfaceBg,
                insetBg = t.insetBg,
                badgeBacking = t.insetBg,
                pillIdleBg = t.insetBg,
                canvasBg = t.canvasBg,
                modalBg = t.surfaceBg,
                onAccent = if (isDarkAccent) Color.White else Color(0xFF12161E),
                connectedAccent = if (night) Color(0xFF4ADE80) else Color(0xFF178B5E),
                scrim = t.scrim,
            ),
            shapes = UiShapeTokens(
                island = RoundedCornerShape((t.cornerRadiusDp + 4f).coerceAtMost(28f).dp),
                card = RoundedCornerShape(r),
                dialog = RoundedCornerShape((t.cornerRadiusDp + 2f).coerceAtMost(26f).dp),
                sheetTopCorner = (t.cornerRadiusDp + 6f).coerceAtMost(28f).dp,
                control = RoundedCornerShape((t.cornerRadiusDp - 4f).coerceIn(12f, 18f).dp),
                chip = RoundedCornerShape((t.cornerRadiusDp - 4f).coerceIn(12f, 18f).dp),
                badge = RoundedCornerShape(10.dp),
                input = RoundedCornerShape((t.cornerRadiusDp - 4f).coerceIn(12f, 18f).dp),
            ),
            typography = UiTypographyTokens(
                titleFont = FontFamily.Default,
                metaFont = FontFamily.Default,
                bodyFont = FontFamily.Default,
                topBarTitleSp = 14f,
            ),
            metrics = UiMetricsTokens(
                chromeHorizontalMargin = 12.dp,
                streamGutter = 12.dp,
                streamPureReadingGutter = 14.dp,
                streamItemSpacing = 12.dp,
                homeSectionSpacing = 14.dp,
                userBubbleMaxWidthFraction = 0.86f,
                sheetTopPadding = 4.dp,
            ),
            capabilities = UiSkinCapabilities(
                floatingChrome = true,
                supportsLiveBackdrop = false,
                alignTucksByRole = false,
                unboxedAssistantMessages = false,
                userMetadataInsideCard = false,
                showEditorialDateDividers = false,
                showEditorialDoubleRules = false,
                quotaLayout = QuotaLayoutMode.BENTO_RINGS,
            ),
        )
    }

    @Composable
    override fun ScreenBackdrop(
        tokens: UiSkinTokens,
        captureContent: Boolean,
        content: @Composable () -> Unit,
    ) {
        val activeTheme = LocalMaterialThemeV3.current.takeIf { it.id == theme.id } ?: theme
        V3MaterialBackdrop(
            night = tokens.night,
            theme = activeTheme,
        ) {
            content()
        }
    }

    @Composable
    override fun Modifier.floatingBarSurface(tokens: UiSkinTokens, focused: Boolean): Modifier {
        val chromeFill = lerp(tokens.colors.cardBg, tokens.colors.insetBg, 0.28f)
        return this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = null,
            shape = tokens.shapes.island,
            baseColorOverride = chromeFill,
            shadowElevationDp = if (tokens.night) 11.0f else 6.8f,
            focused = focused,
        )
    }

    @Composable
    override fun Modifier.floatingOverlaySurface(tokens: UiSkinTokens, tint: Color, shape: Shape): Modifier {
        val chromeFill = lerp(tokens.colors.cardBg, tokens.colors.insetBg, 0.24f)
        return this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = tint.takeIf { it != Color.Unspecified },
            shape = shape,
            baseColorOverride = chromeFill,
            shadowElevationDp = if (tokens.night) 8.5f else 4.2f,
        )
    }

    @Composable
    override fun Modifier.cardSurface(tokens: UiSkinTokens, elevated: Boolean, accentEdge: Color?): Modifier =
        this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = accentEdge,
            shape = tokens.shapes.card,
            shadowElevationDp = if (elevated) (if (tokens.night) 7.0f else 3.6f) else (if (tokens.night) 5.0f else 2.5f),
        )

    @Composable
    override fun Modifier.cardSurface(tokens: UiSkinTokens, elevated: Boolean, accentEdge: Color?, shape: Shape): Modifier =
        this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = accentEdge,
            shape = shape,
            shadowElevationDp = if (elevated) (if (tokens.night) 7.0f else 3.6f) else (if (tokens.night) 5.0f else 2.5f),
        )

    @Composable
    override fun Modifier.chipSurface(tokens: UiSkinTokens, tint: Color, selected: Boolean): Modifier {
        val resolvedTint = tint.takeIf { it != Color.Unspecified } ?: tokens.colors.accent
        val plaqueFill = if (selected) {
            lerp(tokens.colors.cardBg, resolvedTint, if (tokens.night) 0.24f else 0.16f)
        } else {
            lerp(tokens.colors.cardBg, tokens.colors.insetBg, 0.35f)
        }
        return this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = if (selected) resolvedTint else null,
            shape = tokens.shapes.chip,
            baseColorOverride = plaqueFill,
            shadowElevationDp = if (selected) (if (tokens.night) 4.0f else 2.0f) else (if (tokens.night) 2.5f else 1.2f),
        )
    }

    @Composable
    override fun Modifier.controlPillSurface(
        tokens: UiSkinTokens,
        shape: Shape,
        active: Boolean,
        tint: Color,
    ): Modifier {
        val resolvedTint = tint.takeIf { it != Color.Unspecified } ?: tokens.colors.accent
        val plaqueFill = if (active) {
            lerp(tokens.colors.cardBg, resolvedTint, if (tokens.night) 0.24f else 0.16f)
        } else {
            lerp(tokens.colors.cardBg, tokens.colors.insetBg, 0.32f)
        }
        return this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = if (active) resolvedTint else null,
            shape = shape,
            baseColorOverride = plaqueFill,
            shadowElevationDp = if (active) (if (tokens.night) 4.0f else 2.0f) else (if (tokens.night) 2.5f else 1.2f),
        )
    }

    @Composable
    override fun Modifier.toolbarButtonSurface(tokens: UiSkinTokens, active: Boolean, danger: Boolean): Modifier {
        val edge = when {
            danger -> tokens.colors.danger
            active -> tokens.colors.accent
            else -> null
        }
        val fill = if (edge != null) {
            lerp(tokens.colors.cardBg, edge, if (tokens.night) 0.24f else 0.16f)
        } else {
            lerp(tokens.colors.cardBg, tokens.colors.insetBg, 0.30f)
        }
        return this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = edge,
            shape = tokens.shapes.control,
            baseColorOverride = fill,
            shadowElevationDp = if (active || danger) (if (tokens.night) 4.0f else 2.0f) else (if (tokens.night) 2.5f else 1.2f),
        )
    }

    @Composable
    override fun Modifier.inputFieldSurface(tokens: UiSkinTokens, focused: Boolean): Modifier =
        this.v3MaterialSurface(
            night = tokens.night,
            recessed = true,
            accentEdge = null,
            shape = tokens.shapes.input,
            shadowElevationDp = 0f,
            focused = focused,
        )

    @Composable
    override fun Modifier.sheetBackdropSurface(tokens: UiSkinTokens, shape: Shape, hasWindowBlur: Boolean): Modifier =
        this.v3MaterialSurface(
            night = tokens.night,
            recessed = false,
            accentEdge = null,
            shape = shape,
            shadowElevationDp = if (tokens.night) 11.0f else 7.5f,
        )

    override fun resolveSheetChromeSpec(
        tokens: UiSkinTokens,
        spec: UiBottomSheetSpec,
    ): UiSheetChromeSpec = UiSheetChromeSpec(
        scrimColor = tokens.colors.scrim.copy(alpha = 1f),
        maxScrimAlpha = if (tokens.night) 0.60f else 0.30f,
        defaultTopCorner = tokens.shapes.sheetTopCorner,
        supportsPadFloatingCard = true,
        preferOverlayPortal = false,
        topInsetPadding = 12.dp,
    )

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun SheetContainer(
        onDismiss: () -> Unit,
        tokens: UiSkinTokens,
        content: @Composable ColumnScope.() -> Unit,
    ) {
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            shape = RoundedCornerShape(
                topStart = tokens.shapes.sheetTopCorner,
                topEnd = tokens.shapes.sheetTopCorner,
            ),
            containerColor = tokens.colors.modalBg,
            contentColor = tokens.colors.inkPrimary,
            scrimColor = tokens.colors.scrim,
            dragHandle = null,
            content = content,
        )
    }
}
