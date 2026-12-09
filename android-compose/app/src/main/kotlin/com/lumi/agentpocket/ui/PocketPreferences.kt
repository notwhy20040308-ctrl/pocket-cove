package com.lumi.agentpocket

import android.content.Context
import android.content.SharedPreferences
import com.lumi.agentpocket.R
import com.lumi.agentpocket.core.theme.AppLanguageStore
import com.lumi.agentpocket.ui.contract.registry.UiSkinRegistry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class PocketPreferences(
    private val appContext: Context,
    private val store: PocketStore,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val scope: CoroutineScope,
    private val prefDispatcher: CoroutineDispatcher,
    private val userModifiedPrefs: MutableSet<String>,
    private val appearanceMirror: SharedPreferences?,
    private val richMediaCache: RichMediaCache,
    private val richMediaClient: RichMediaClient,
    private val showToast: (String) -> Unit,
) {
    fun saveHeroId(id: String) {
        if (id.isNotBlank() && id != state.value.savedHeroId) {
            userModifiedPrefs.add("last_hero_id")
            state.update { it.copy(savedHeroId = id) }
            scope.launch(prefDispatcher) { runCatching { store.put("last_hero_id", id) } }
        }
    }

    fun toggleNightMode() {
        val next = !state.value.nightMode
        userModifiedPrefs.add("theme_night")
        state.update { it.copy(nightMode = next) }
        appearanceMirror.syncAppearanceMirror(night = next)
        scope.launch(prefDispatcher) { runCatching { store.put("theme_night", if (next) "1" else "0") } }
    }

    fun cycleDayPalette() {
        val cur = state.value
        val activeNight = cur.nightMode
        val skinMeta = UiSkinRegistry.resolve(cur.activeSkinId)?.meta
        val options = skinMeta?.palettesFor(activeNight).orEmpty()
        val next = if (options.isNotEmpty()) {
            val idx = options.indexOfFirst { it.id == cur.themePalette }
            options[(if (idx >= 0) idx + 1 else 0) % options.size].id
        } else {
            nextDefaultPalette(cur.themePalette)
        }
        setTheme(night = activeNight, palette = next)
        val builtInIds = setOf("mint", "sky", "cream", SNOWGLOBE_PALETTE_ID)
        val pluginLabel = options.firstOrNull { it.id == next }?.label?.takeIf {
            it.isNotBlank() && (
                next !in builtInIds ||
                    (cur.activeSkinId != "liquid_glass" && cur.activeSkinId != "paper_journal")
                )
        }
        val label = pluginLabel ?: appContext.localizedString(
            localizedPaletteLabelRes(cur.activeSkinId, next, activeNight)
        )
        showToast(appContext.localizedString(R.string.vm_toast_palette, label))
    }

    fun setActiveSkin(skinId: String) {
        val resolved = normalizeSkinPreference(storedSkinId = skinId, legacyChatSkin = "")
        userModifiedPrefs.add("active_skin_id")
        state.update { it.copy(activeSkinId = resolved, paperJournal = resolved == "paper_journal") }
        appearanceMirror.syncAppearanceMirror(skinId = resolved)
        scope.launch(prefDispatcher) {
            runCatching {
                store.putAll(
                    mapOf(
                        "active_skin_id" to resolved,
                        "chat_skin" to if (resolved == "paper_journal") "paper" else "glass"
                    )
                )
            }
        }
    }

    fun setPaperJournal(enabled: Boolean) {
        setActiveSkin(if (enabled) "paper_journal" else "liquid_glass")
    }

    fun setTheme(night: Boolean, palette: String = state.value.themePalette) {
        val resolvedPalette = palette.ifBlank { "mint" }
        userModifiedPrefs.add("theme_night")
        userModifiedPrefs.add("theme_palette")
        state.update { it.copy(nightMode = night, themePalette = resolvedPalette) }
        appearanceMirror.syncAppearanceMirror(night = night, palette = resolvedPalette)
        scope.launch(prefDispatcher) {
            runCatching {
                store.putAll(
                    mapOf(
                        "theme_night" to if (night) "1" else "0",
                        "theme_palette" to resolvedPalette
                    )
                )
            }
        }
    }

    fun setStreamPacePreset(preset: StreamingRenderPacer.PacePreset) {
        userModifiedPrefs.add("stream_render_pace")
        state.update { it.copy(streamPacePreset = preset) }
        appearanceMirror.syncAppearanceMirror(streamPace = preset)
        scope.launch(prefDispatcher) { runCatching { store.put("stream_render_pace", preset.wire) } }
    }

    fun setEdgeHandleLeft(left: Boolean) {
        userModifiedPrefs.add(IDEA_PANEL_SIDE_KEY)
        state.update { it.copy(edgeHandleLeft = left) }
        appearanceMirror.syncAppearanceMirror(edgeLeft = left)
        scope.launch(prefDispatcher) { runCatching { store.put(IDEA_PANEL_SIDE_KEY, encodeEdgeHandleSide(left)) } }
    }

    fun setRichMediaCacheQuota(quotaMb: Int) {
        val tier = RichMediaCacheQuota.fromMb(quotaMb)
        userModifiedPrefs.add(RichMediaCacheQuota.STORE_KEY)
        state.update { it.copy(richMediaCacheQuotaMb = tier.mb) }
        scope.launch(prefDispatcher) {
            runCatching { store.put(RichMediaCacheQuota.STORE_KEY, tier.mb.toString()) }
            richMediaCache.setQuotaBytes(tier.bytes)
            val used = richMediaCache.usageSnapshot().totalBytes
            state.update { it.copy(richMediaCacheQuotaMb = tier.mb, richMediaCacheUsedBytes = used) }
        }
        showToast(appContext.localizedString(R.string.vm_toast_preview_cache_limit, tier.mb))
    }

    fun setSessionCacheRetention(days: Int) {
        val tier = SessionCacheRetention.fromDays(days)
        userModifiedPrefs.add(PocketStore.SESSION_CACHE_RETENTION_KEY)
        state.update { it.copy(sessionCacheRetentionDays = tier.days) }
        scope.launch(prefDispatcher) {
            runCatching { store.setSessionCacheRetentionDays(tier.days) }
        }
        val localizedCtx = AppLanguageStore.wrapContext(appContext)
        val labelRes = when (tier) {
            SessionCacheRetention.DAYS_7 -> R.string.settings_session_cache_retention_7d
            SessionCacheRetention.DAYS_14 -> R.string.settings_session_cache_retention_14d
            SessionCacheRetention.DAYS_30 -> R.string.settings_session_cache_retention_30d
            SessionCacheRetention.UNLIMITED -> R.string.settings_session_cache_retention_unlimited
        }
        showToast(localizedCtx.getString(R.string.settings_session_cache_retention_toast, localizedCtx.getString(labelRes)))
    }

    fun clearRichMediaCache() {
        scope.launch(Dispatchers.IO) {
            richMediaClient.clearAll()
            val used = richMediaCache.usageSnapshot().totalBytes
            state.update { it.copy(richMediaCacheUsedBytes = used) }
        }
        showToast(appContext.localizedString(R.string.vm_toast_preview_cache_cleared))
    }

    fun refreshRichMediaCacheUsage() {
        scope.launch(Dispatchers.IO) {
            val used = richMediaCache.usageSnapshot().totalBytes
            state.update { it.copy(richMediaCacheUsedBytes = used) }
        }
    }

    fun cycleStreamPacePreset() {
        val all = StreamingRenderPacer.PacePreset.entries
        val curIdx = all.indexOf(state.value.streamPacePreset).coerceAtLeast(0)
        val next = all[(curIdx + 1) % all.size]
        setStreamPacePreset(next)
        showToast(appContext.localizedString(R.string.vm_toast_stream_pace, next.label, next.summary))
    }

    fun toggleBubbleCanvas() {
        val next = !state.value.useBubbleCanvas
        userModifiedPrefs.add("dir_use_bubbles")
        state.update { it.copy(useBubbleCanvas = next) }
        appearanceMirror.syncAppearanceMirror(bubbles = next)
        scope.launch(prefDispatcher) { runCatching { store.put("dir_use_bubbles", if (next) "1" else "0") } }
    }

    fun toggleMapMode() {
        val next = !state.value.useMapMode
        userModifiedPrefs.add("chat_use_map")
        state.update { it.copy(useMapMode = next) }
        appearanceMirror.syncAppearanceMirror(useMap = next)
        scope.launch(prefDispatcher) { runCatching { store.put("chat_use_map", if (next) "1" else "0") } }
    }

    fun saveXmlTagRules(rules: List<XmlTagRule>) {
        userModifiedPrefs.add("xml_tag_rules")
        state.update { it.copy(xmlTagRules = rules) }
        scope.launch(prefDispatcher) { runCatching { RichTagParser.saveRules(store, rules) } }
        showToast(appContext.localizedString(R.string.vm_toast_xml_rules_saved))
    }

    fun resetXmlTagRules() {
        userModifiedPrefs.add("xml_tag_rules")
        state.update { it.copy(xmlTagRules = RichTagParser.DEFAULT_RULES) }
        scope.launch(prefDispatcher) { runCatching { RichTagParser.saveRules(store, RichTagParser.DEFAULT_RULES) } }
        showToast(appContext.localizedString(R.string.vm_toast_xml_rules_reset))
    }

}

internal fun nextDefaultPalette(current: String): String = when (current) {
    "mint" -> "sky"
    "sky" -> "cream"
    else -> "mint"
}

internal fun localizedPaletteLabelRes(skinId: String, palette: String, nightMode: Boolean): Int = when {
    !nightMode -> when (palette) {
        "sky" -> R.string.settings_palette_sky
        "cream" -> R.string.settings_palette_cream
        SNOWGLOBE_PALETTE_ID -> R.string.settings_palette_snowglobe
        else -> R.string.settings_palette_mint
    }
    skinId == "paper_journal" -> when (palette) {
        "sky" -> R.string.settings_palette_paper_night_sky
        "cream" -> R.string.settings_palette_paper_night_cream
        else -> R.string.settings_palette_paper_night_mint
    }
    else -> when (palette) {
        "sky" -> R.string.settings_palette_glass_night_sky
        "cream" -> R.string.settings_palette_glass_night_cream
        SNOWGLOBE_PALETTE_ID -> R.string.settings_palette_glass_night_snowglobe
        else -> R.string.settings_palette_glass_night_mint
    }
}
