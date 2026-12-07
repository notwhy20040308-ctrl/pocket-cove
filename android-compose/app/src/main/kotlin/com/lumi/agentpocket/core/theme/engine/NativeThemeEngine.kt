package com.lumi.agentpocket

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lumi.agentpocket.ui.contract.registry.UiSkinMeta
import com.lumi.agentpocket.ui.contract.registry.UiSkinPlugin
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import java.util.concurrent.ConcurrentHashMap

internal enum class ThemeSurface {
    Recent, Chat, Process, Settings, SessionMenu, SendMode, Composer,
    MessageDetail, DraftEditor, Attachments, Outline, ModelSettings, RunProgress,
    Subagents, Rename, Empty, Loading, Error
}

internal data class NativeSkinMeta(
    val id: String,
    val title: String,
    val subtitle: String,
    val tagline: String = "",
    val badge: String = ""
)

internal fun normalizeSkinPreference(storedSkinId: String?, legacyChatSkin: String?): String {
    val clean = storedSkinId?.trim().orEmpty()
    if (clean.isNotEmpty()) {
        return when (clean) {
            "paper", "paper_journal" -> "paper_journal"
            "glass", "liquid_glass" -> "liquid_glass"
            else -> clean
        }
    }
    return if (legacyChatSkin?.trim() == "paper") "paper_journal" else "liquid_glass"
}

internal open class NativeSkin(
    val id: String,
    val surfaces: Set<ThemeSurface>,
    pages: NativePages,
    val controls: ChatSurfaces = GlassChatSurfaces,
    val meta: NativeSkinMeta = NativeSkinMeta(id = id, title = id, subtitle = "")
) : NativePages by pages {
    val paper get() = controls.isPaperSurface
}

// Liquid Glass uses the glass pages; Paper Journal overrides Directory, ProjectHome, Chat, Process and Settings
// with an independent editorial-stationery page architecture.
private object GlassPages : NativePages
private object JournalPages : NativePages {
    @androidx.compose.runtime.Composable
    override fun ProjectHome(
        state: AgentPocketUiState,
        onToggleNight: () -> Unit,
        onCyclePalette: () -> Unit,
        onQuickLumi: () -> Unit,
        onToggleList: () -> Unit,
        onPerspectiveChange: (String) -> Unit,
        onPlatformFilterChange: (String) -> Unit,
        onOpenFixtureSheet: () -> Unit,
        onOpenUpdateSheet: () -> Unit,
        onDismissUpdateBanner: (Long) -> Unit,
        onRefresh: () -> Unit,
        onOpenTelemetry: () -> Unit,
        onOpenConnection: () -> Unit,
        onOpenSession: (PocketModels.SessionItem) -> Unit,
        onOpenFridge: () -> Unit,
        onSaveHeroId: (String) -> Unit,
        onToast: (String) -> Unit,
        sessionsForProject: (TimelineModel.ProjectGroup, String?) -> List<PocketModels.SessionItem>,
        notificationsReady: Boolean,
        onOpenCreateSession: (String) -> Unit,
        onToggleNotifications: () -> Unit,
        bottomNav: (@androidx.compose.runtime.Composable (androidx.compose.ui.Modifier) -> Unit)?
    ) {
        JournalProjectHomeScreen(
            state = state,
            onToggleNight = onToggleNight,
            onCyclePalette = onCyclePalette,
            onQuickLumi = onQuickLumi,
            onToggleList = onToggleList,
            onPerspectiveChange = onPerspectiveChange,
            onPlatformFilterChange = onPlatformFilterChange,
            onOpenFixtureSheet = onOpenFixtureSheet,
            onOpenUpdateSheet = onOpenUpdateSheet,
            onDismissUpdateBanner = onDismissUpdateBanner,
            onRefresh = onRefresh,
            onOpenTelemetry = onOpenTelemetry,
            onOpenConnection = onOpenConnection,
            onOpenSession = onOpenSession,
            onOpenFridge = onOpenFridge,
            onSaveHeroId = onSaveHeroId,
            onToast = onToast,
            sessionsForProject = sessionsForProject,
            notificationsReady = notificationsReady,
            onOpenCreateSession = onOpenCreateSession,
            onToggleNotifications = onToggleNotifications,
            bottomNav = bottomNav
        )
    }

    @androidx.compose.runtime.Composable
    override fun Chat(
        state: ChatProjection,
        resources: ChatResources,
        continuity: ChatContinuity,
        dispatch: PocketDispatch
    ) {
        NativeChatScreen(state, resources, continuity, dispatch, paper = true)
    }

    @androidx.compose.runtime.Composable
    override fun Process(state: TurnProcessProjection, dispatch: PocketDispatch) {
        val hostTheme = rememberTurnProcessHostTheme(
            night = state.night,
            palette = state.palette,
            surfaceProvider = LocalPocketSurfaceProvider.current,
        )
        PaperTurnProcessPage(
            state = state,
            hostTheme = hostTheme,
            onToast = { message -> dispatch(PocketIntent.Toast(message)) },
            onClose = { dispatch(PocketIntent.CloseProcess) }
        )
    }
}

internal val liquidGlassSkin = NativeSkin(
    id = "liquid_glass",
    surfaces = setOf(
        ThemeSurface.Recent, ThemeSurface.Chat, ThemeSurface.Process, ThemeSurface.Settings,
        ThemeSurface.SessionMenu, ThemeSurface.SendMode, ThemeSurface.Composer,
        ThemeSurface.MessageDetail, ThemeSurface.DraftEditor, ThemeSurface.Attachments,
        ThemeSurface.Outline, ThemeSurface.ModelSettings, ThemeSurface.RunProgress,
        ThemeSurface.Subagents, ThemeSurface.Rename, ThemeSurface.Empty, ThemeSurface.Loading, ThemeSurface.Error
    ),
    pages = GlassPages,
    controls = GlassChatSurfaces,
    meta = NativeSkinMeta(
        id = "liquid_glass",
        title = "液态玻璃",
        subtitle = "通透折光 · 悬浮胶囊",
        tagline = "默认原生",
        badge = "默认"
    )
)

internal val paperJournalSkin = NativeSkin(
    id = "paper_journal",
    surfaces = setOf(
        ThemeSurface.Recent, ThemeSurface.Chat, ThemeSurface.Process, ThemeSurface.Settings,
        ThemeSurface.SessionMenu, ThemeSurface.SendMode, ThemeSurface.Composer,
        ThemeSurface.MessageDetail, ThemeSurface.DraftEditor, ThemeSurface.Attachments,
        ThemeSurface.Outline, ThemeSurface.ModelSettings, ThemeSurface.RunProgress,
        ThemeSurface.Subagents, ThemeSurface.Rename, ThemeSurface.Empty, ThemeSurface.Loading, ThemeSurface.Error
    ),
    pages = JournalPages,
    controls = JournalChatSurfaces,
    meta = NativeSkinMeta(
        id = "paper_journal",
        title = "纸质手账",
        subtitle = "棉纸刊物 · 便签与印章",
        tagline = "独立骨架",
        badge = "手账"
    )
)

internal fun UiSkinMeta.toNativeSkinMeta(): NativeSkinMeta = NativeSkinMeta(
    id = id,
    title = title,
    subtitle = subtitle,
    tagline = tagline,
    badge = badge,
)

internal fun resolveAvailableSkinMetas(
    baseMetas: List<NativeSkinMeta> = builtInSkins.map { it.meta },
): List<NativeSkinMeta> {
    val merged = LinkedHashMap<String, NativeSkinMeta>(baseMetas.size + 4)
    for (meta in baseMetas) {
        merged[meta.id] = meta
    }
    for (pluginMeta in UiSkinRegistry.allMetas()) {
        if (pluginMeta.id !in merged) {
            merged[pluginMeta.id] = pluginMeta.toNativeSkinMeta()
        }
    }
    return merged.values.toList()
}

internal val builtInSkins: List<NativeSkin> = listOf(liquidGlassSkin, paperJournalSkin)
internal val builtInSkinMetas: List<NativeSkinMeta>
    get() = resolveAvailableSkinMetas(builtInSkins.map { it.meta })

internal class NativeThemeEngine(
    skins: List<NativeSkin> = builtInSkins
) {
    private val baseSkins = skins.toList()
    private val registry = baseSkins.associateBy { it.id }
    private val dynamicPluginSkins = ConcurrentHashMap<String, Pair<UiSkinPlugin, NativeSkin>>()
    val availableSkins: List<NativeSkin>
        get() {
            val extra = UiSkinRegistry.registeredIds()
                .filterNot(registry::containsKey)
                .mapNotNull(::resolvePluginSkin)
            return if (extra.isEmpty()) baseSkins else baseSkins + extra
        }
    val availableMetas: List<NativeSkinMeta>
        get() = resolveAvailableSkinMetas(baseSkins.map { it.meta })
    var handoff: ThemeHandoff? = null
        private set
    private val fallback = registry.getValue("liquid_glass")
    private var lastMounted = fallback
    private var previous = fallback
    var active by mutableStateOf(fallback)
        private set

    init {
        require(registry.size == baseSkins.size && fallback.surfaces.containsAll(ThemeSurface.entries))
    }

    fun hasSkin(id: String): Boolean = registry.containsKey(id) || UiSkinRegistry.isRegistered(id)

    fun select(id: String, capture: () -> ThemeHandoff? = { null }): List<String> {
        val next = registry[id] ?: resolvePluginSkin(id) ?: return listOf(id)
        val missing = ThemeSurface.entries.filterNot(next.surfaces::contains)
        if (missing.isNotEmpty()) return missing.map { it.name }
        if (next != active) {
            handoff = capture()
            previous = lastMounted
            active = next
        }
        return emptyList()
    }

    private fun resolvePluginSkin(id: String): NativeSkin? {
        val plugin = UiSkinRegistry.resolve(id)
        if (plugin == null) {
            dynamicPluginSkins.remove(id)
            return null
        }
        val cached = dynamicPluginSkins[id]
        if (cached != null && cached.first === plugin) {
            return cached.second
        }
        val isPaperLike = !plugin.surfaceProvider
            .resolveTokens(night = false, palette = "mint")
            .capabilities
            .floatingChrome
        val skin = NativeSkin(
            id = plugin.id,
            surfaces = ThemeSurface.entries.toSet(),
            pages = GlassPages,
            controls = if (isPaperLike) JournalChatSurfaces else GlassChatSurfaces,
            meta = plugin.meta.toNativeSkinMeta(),
        )
        dynamicPluginSkins[id] = plugin to skin
        return skin
    }

    fun mounted(skin: NativeSkin) {
        if (skin == active) lastMounted = skin
    }

    fun failed(skin: NativeSkin, capture: () -> ThemeHandoff? = { null }): Boolean {
        if (skin != active) return false
        val target = previous.takeUnless { it == skin } ?: fallback
        if (target == skin) return false
        handoff = capture() ?: handoff
        active = target
        lastMounted = target
        previous = fallback
        return true
    }
}
