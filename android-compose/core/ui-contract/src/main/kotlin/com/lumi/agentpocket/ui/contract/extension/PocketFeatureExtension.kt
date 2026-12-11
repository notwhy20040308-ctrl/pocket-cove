package com.lumi.agentpocket.ui.contract.extension

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.Dp
import com.lumi.agentpocket.ui.contract.plugin.UiFeaturePanelPlugin
import kotlinx.coroutines.flow.StateFlow
import java.util.ServiceLoader

/**
 * Home/shell navigation entry contributed by an optional feature extension (phone bottom nav,
 * landscape Pad command bar, and/or Pad quick-tools widget).
 */
public interface ExtensionHomeEntry {
    public val id: String
    public val panelId: String

    @get:StringRes
    public val labelRes: Int

    @get:StringRes
    public val compactLabelRes: Int
        get() = labelRes

    public val showInPhoneBottomNav: Boolean
        get() = false

    public val showInPadCommandBar: Boolean
        get() = false

    public val showInPadQuickTools: Boolean
        get() = false

    public val badgeCount: StateFlow<Int>
    public val isOpen: StateFlow<Boolean>

    public fun open()

    public fun close()

    @Composable
    public fun Icon(tint: Color, size: Dp)
}

/**
 * Custom vector role/project tile contributed by an optional feature extension.
 */
public interface ExtensionRoleIcon {
    public fun matches(iconKeyOrRole: String): Boolean

    public fun fallbackAccent(nightMode: Boolean): Color

    public fun drawTile(
        scope: DrawScope,
        w: Float,
        h: Float,
        cr: CornerRadius,
        nightMode: Boolean,
    )
}

/**
 * Live runtime instance produced by a [PocketFeatureExtension] for a paired host session.
 */
public interface PocketFeatureRuntime {
    public val homeEntries: List<ExtensionHomeEntry>
        get() = emptyList()

    public val featurePanels: List<UiFeaturePanelPlugin>
        get() = emptyList()

    public val roleIcons: List<ExtensionRoleIcon>
        get() = emptyList()

    public val chatPlatforms: List<ChatPlatformExtension>
        get() = emptyList()

    public val runProgressPlugins: List<RunProgressExtension>
        get() = emptyList()

    public fun onHostChanged(hostId: String) {}

    public fun onAppStartup() {}

    public fun onCloseAllOverlays() {}
}

/**
 * ServiceLoader SPI entry point implemented by optional `:extensions:ext-*` modules.
 * `:app` discovers extensions strictly via `ServiceLoader` without compile-time module imports.
 */
public interface PocketFeatureExtension {
    public val id: String
    public val priority: Int
        get() = 100

    public fun createRuntime(host: ExtensionHostServices): PocketFeatureRuntime
}

/**
 * Deterministic discovery & ordering helper for [PocketFeatureExtension] implementations.
 */
public object PocketFeatureExtensionLoader {
    public fun sort(extensions: Iterable<PocketFeatureExtension>): List<PocketFeatureExtension> =
        extensions.sortedWith(
            compareBy<PocketFeatureExtension> { it.priority }
                .thenBy { it.id }
                .thenBy { it::class.java.name },
        )

    public fun discover(
        classLoader: ClassLoader? = PocketFeatureExtension::class.java.classLoader,
    ): List<PocketFeatureExtension> {
        val loader = classLoader ?: ClassLoader.getSystemClassLoader()
        return sort(ServiceLoader.load(PocketFeatureExtension::class.java, loader).toList())
    }
}
