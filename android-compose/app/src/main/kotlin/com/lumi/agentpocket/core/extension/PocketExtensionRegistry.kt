package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.lumi.agentpocket.ui.contract.extension.ChatPlatformExtension
import com.lumi.agentpocket.ui.contract.extension.ExtensionDiagnosticRoute
import com.lumi.agentpocket.ui.contract.extension.ExtensionRoleIcon
import com.lumi.agentpocket.ui.contract.extension.RunProgressExtension
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Process-wide extension registry bridging discovered `:extensions:ext-*` capabilities
 * (diagnostic routes/codes, vector role tiles, chat platforms, and run-progress plugins)
 * into Java/Kotlin host lookup points without compile-time imports of any optional module.
 */
internal object PocketExtensionRegistry {
    private val diagnosticRoutes = CopyOnWriteArrayList<ExtensionDiagnosticRoute>()
    private val diagnosticCodes = CopyOnWriteArraySet<String>()
    private val roleIcons = CopyOnWriteArrayList<ExtensionRoleIcon>()
    private val chatPlatformsList = CopyOnWriteArrayList<ChatPlatformExtension>()
    private val runProgressPluginsList = CopyOnWriteArrayList<RunProgressExtension>()

    @JvmStatic
    fun registerDiagnosticRoute(route: ExtensionDiagnosticRoute) {
        diagnosticRoutes.removeAll { it.pathPrefix == route.pathPrefix }
        diagnosticRoutes.add(route)
    }

    @JvmStatic
    fun registerDiagnosticCode(code: String?) {
        val clean = code?.trim().orEmpty()
        if (clean.isNotEmpty() && clean.length <= 32) {
            diagnosticCodes.add(clean)
        }
    }

    @JvmStatic
    fun isRegisteredDiagnosticCode(code: String?): Boolean {
        if (code.isNullOrEmpty()) return false
        return diagnosticCodes.contains(code)
    }

    @JvmStatic
    fun diagnosticActionForPath(path: String?): String? {
        if (path.isNullOrEmpty()) return null
        return diagnosticRoutes
            .filter { path.startsWith(it.pathPrefix) }
            .maxByOrNull { it.pathPrefix.length }
            ?.action
    }

    @JvmStatic
    fun isRegisteredDiagnosticAction(action: String?): Boolean {
        if (action.isNullOrEmpty()) return false
        return diagnosticRoutes.any { it.action == action }
    }

    @JvmStatic
    @StringRes
    fun diagnosticLabelRes(action: String?, category: String?): Int {
        if (action.isNullOrEmpty()) return 0
        val route = diagnosticRoutes.firstOrNull { it.action == action } ?: return 0
        return if (category == "ui") {
            if (route.uiLabelRes != 0) route.uiLabelRes else route.networkLabelRes
        } else {
            if (route.networkLabelRes != 0) route.networkLabelRes else route.uiLabelRes
        }
    }

    @JvmStatic
    fun registerRoleIcon(icon: ExtensionRoleIcon) {
        val className = icon::class.java.name
        roleIcons.removeAll { it::class.java.name == className }
        roleIcons.add(icon)
    }

    @JvmStatic
    fun resolveRoleIcon(iconKeyOrRole: String?): ExtensionRoleIcon? {
        if (iconKeyOrRole.isNullOrBlank()) return null
        return roleIcons.firstOrNull { it.matches(iconKeyOrRole) }
    }

    @JvmStatic
    fun resolveRoleAccentArgb(key: String?, nightMode: Boolean): Int? {
        val icon = resolveRoleIcon(key)
        if (icon != null) return icon.fallbackAccent(nightMode).toArgb()
        val platformColor = resolvePlatformAccentColor(key, nightMode)
        return platformColor?.toArgb()
    }

    @JvmStatic
    fun registerChatPlatform(platform: ChatPlatformExtension) {
        chatPlatformsList.removeAll { it.platformId.equals(platform.platformId, ignoreCase = true) }
        chatPlatformsList.add(platform)
    }

    @JvmStatic
    fun chatPlatforms(): List<ChatPlatformExtension> = chatPlatformsList.toList()

    @JvmStatic
    fun resolveChatPlatform(agent: String?, sessionId: String? = null): ChatPlatformExtension? {
        val cleanAgent = agent?.trim()?.takeIf { it.isNotEmpty() }
        val cleanSid = sessionId?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanAgent == null && cleanSid == null) return null
        return chatPlatformsList.firstOrNull { ext ->
            (cleanAgent != null && (
                ext.platformId.equals(cleanAgent, ignoreCase = true) ||
                    ext.aliases.any { it.equals(cleanAgent, ignoreCase = true) }
                )) || ext.matchesSession(cleanAgent, cleanSid)
        }
    }

    @JvmStatic
    fun resolvePlatformDisplayName(agent: String?, context: Context? = null): String? {
        val ext = resolveChatPlatform(agent) ?: return null
        if (context != null && ext.displayNameRes != 0) {
            val localized = runCatching { context.localizedString(ext.displayNameRes) }.getOrNull()
            if (!localized.isNullOrBlank()) return localized
        }
        return ext.displayName.takeIf { it.isNotBlank() }
    }

    fun resolvePlatformAccentColor(agent: String?, nightMode: Boolean): Color? {
        val clean = agent?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val ext = resolveChatPlatform(clean)
        val hex = ext?.defaultAccentHex?.removePrefix("#")?.trim().orEmpty()
        if (hex.length == 6) {
            hex.toIntOrNull(16)?.let { return Color(it or 0xFF000000.toInt()) }
        }
        return resolveRoleIcon(clean)?.fallbackAccent(nightMode)
    }

    @JvmStatic
    fun preferredQuickJumpPlatform(): ChatPlatformExtension? =
        chatPlatformsList
            .filter { it.quickJumpPriority < Int.MAX_VALUE }
            .minWithOrNull(compareBy<ChatPlatformExtension> { it.quickJumpPriority }.thenBy { it.platformId })

    @JvmStatic
    fun defaultExtensionAccountRefs(): List<String> =
        chatPlatformsList.mapNotNull { it.defaultAccountRef.trim().takeIf(String::isNotEmpty) }.distinct()

    @JvmStatic
    fun optimisticMessageIdSkipPrefix(agent: String?, sessionId: String? = null): String =
        resolveChatPlatform(agent, sessionId)?.optimisticMessageIdSkipPrefix.orEmpty()

    @JvmStatic
    fun registerRunProgressPlugin(plugin: RunProgressExtension) {
        runProgressPluginsList.removeAll { it.extensionKey.equals(plugin.extensionKey, ignoreCase = true) }
        runProgressPluginsList.add(plugin)
    }

    @JvmStatic
    fun runProgressPlugins(): List<RunProgressExtension> = runProgressPluginsList.toList()

    fun matchingRunProgressBlocks(
        platform: String,
        extensions: Map<String, Map<String, Any?>>,
    ): List<Pair<RunProgressExtension, Map<String, Any?>>> {
        if (extensions.isEmpty() || runProgressPluginsList.isEmpty()) return emptyList()
        return runProgressPluginsList.mapNotNull { plugin ->
            if (!plugin.matches(platform, extensions)) return@mapNotNull null
            val payload = extensions[plugin.extensionKey] ?: return@mapNotNull null
            if (!plugin.hasContent(payload)) return@mapNotNull null
            plugin to payload
        }
    }

    fun hasRunProgressContent(
        platform: String,
        extensions: Map<String, Map<String, Any?>>,
    ): Boolean = matchingRunProgressBlocks(platform, extensions).isNotEmpty()

    fun resolveRunProgressHeadline(
        platform: String,
        extensions: Map<String, Map<String, Any?>>,
    ): String? {
        for ((plugin, payload) in matchingRunProgressBlocks(platform, extensions)) {
            val headline = plugin.resolveCompactHeadline(payload)?.trim()
            if (!headline.isNullOrBlank()) return headline
        }
        return null
    }

    fun formatArchivedRunTrace(res: JSONObject, context: Context? = null): String? {
        for (plugin in runProgressPluginsList) {
            val obj = res.optJSONObject(plugin.extensionKey) ?: continue
            val payload = WorkbenchModelParsers.jsonObjectToMap(obj)
            val formatted = plugin.formatArchivedTrace(payload, context)
            if (!formatted.isNullOrBlank()) return formatted
        }
        return null
    }

    internal fun normalizePlatformAlias(prefix: String): String {
        val clean = prefix.trim().lowercase(Locale.ROOT)
        if (clean.isEmpty()) return ""
        return resolveChatPlatform(clean)?.platformId ?: clean
    }

    internal fun clearForTest() {
        diagnosticRoutes.clear()
        diagnosticCodes.clear()
        roleIcons.clear()
        chatPlatformsList.clear()
        runProgressPluginsList.clear()
    }
}
