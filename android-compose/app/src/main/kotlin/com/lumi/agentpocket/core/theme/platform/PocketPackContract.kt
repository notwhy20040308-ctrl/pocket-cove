package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import com.lumi.pocket.theme.ScalarWasm
import org.json.JSONObject

/** Stable wire names. Templates can render these roles without knowing the host's Kotlin classes. */
internal enum class PocketSlot(val wire: String) {
    Home("home"), Search("search"), Results("results"), Chat("chat"), Message("message"),
    Composer("composer"), Process("process"), Settings("settings"), Sheet("sheet"),
    Empty("empty"), Loading("loading"), Error("error")
}

private const val PACK_LABEL_CODE_POINTS = 48

internal fun String.isValidPackLabel(): Boolean =
    isNotBlank() && codePointCount(0, length) <= PACK_LABEL_CODE_POINTS

internal fun String.limitPackLabel(maxCodePoints: Int = PACK_LABEL_CODE_POINTS): String =
    if (codePointCount(0, length) <= maxCodePoints) this
    else substring(0, offsetByCodePoints(0, maxCodePoints))

internal enum class PackOrigin { Builtin, Personal, Signed }
internal data class PackIdentity(val id: String, val name: String, val version: String, val baseSkin: String)

/** Read-only after construction. Members come exclusively from the validated package. */
internal class PocketPack(
    val identity: PackIdentity,
    val digest: String,
    val origin: PackOrigin,
    val manifest: JSONObject,
    val tokens: JSONObject,
    val layouts: JSONObject,
    val assets: Map<String, ByteArray>,
    val module: ScalarWasm?,
    val archive: ByteArray,
    val streamPolicy: StreamPolicy = StreamPolicy.fromManifest(manifest)
) {
    fun layout(slot: PocketSlot): JSONObject? = layouts.optJSONObject(slot.wire)
    fun palette(dark: Boolean): JSONObject? = tokens.optJSONObject(if (dark) "dark" else "light")
}

internal object PocketPackCapabilities {
    const val HOST_ABI = 1
    val offered = setOf(StreamPolicy.CAPABILITY, "layout.presets.v1", "material.recipe.v1", "surface.wasm.i32.v1", "input.drag.v1")
}

/** Host supplies IDs, read-only display fields and only the currently eligible intents. */
internal data class PackSlotProjection(
    val slot: PocketSlot, val contentId: String = "", val fields: Map<String, String> = emptyMap(),
    val actions: Set<String> = emptySet()
)
internal data class PackIntent(val id: String, val contentId: String)

/** Compose adapters recheck current ownership and capability when dispatching. */
internal interface PocketSurfaceRenderer {
    @Composable fun Surface(
        pack: PocketPack, projection: PackSlotProjection, dark: Boolean, modifier: Modifier,
        dispatch: (PackIntent) -> Boolean, content: @Composable () -> Unit
    )
}

/** Implementations serialize mutations, verify archive bytes and recover interrupted adoption. */
internal interface PocketPackLibrary {
    fun inspect(bytes: ByteArray): PocketPack
    fun builtins(): List<PocketPack>
    fun installed(): List<PocketPack>
    fun current(): PocketPack?
    fun adopt(pack: PocketPack)
    fun confirmDisplayed(digest: String)
    fun canUndo(): Boolean
    fun restorePrevious(): PocketPack?
    fun restoreBuiltin()
}

/** Preview is memory-only. Library adoption occurs only on explicit application. */
internal interface PocketPackStudio {
    val active: PocketPack?
    val candidate: PocketPack?
    val choices: List<PocketPack>
    val error: String?
    val canUndo: Boolean
    suspend fun preview(bytes: ByteArray): Boolean
    fun preview(pack: PocketPack)
    suspend fun apply(): Boolean
    fun cancel()
    suspend fun undo()
    suspend fun builtin()
}

internal val LocalPocketPack = staticCompositionLocalOf<PocketPack?> { null }
internal val LocalPocketRenderer = staticCompositionLocalOf<PocketSurfaceRenderer?> { null }
internal val LocalPocketStudio = staticCompositionLocalOf<PocketPackStudio?> { null }

@Composable
internal fun PocketPackSurface(
    projection: PackSlotProjection, dark: Boolean, modifier: Modifier = Modifier,
    dispatch: (PackIntent) -> Boolean = { false }, content: @Composable () -> Unit
) {
    val pack = LocalPocketPack.current
    val renderer = LocalPocketRenderer.current
    if (pack == null || renderer == null) content()
    else renderer.Surface(pack, projection, dark, modifier, { intent ->
        intent.contentId == projection.contentId && intent.id in projection.actions && dispatch(intent)
    }, content)
}
