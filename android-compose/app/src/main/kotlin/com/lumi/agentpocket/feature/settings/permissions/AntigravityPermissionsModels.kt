package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Antigravity platform-global permissions models, JSON parser, retry-safe operationId tracker,
 * in-memory state store, and gateway HTTP transport (ISS-260).
 */
const val ANTIGRAVITY_PERMISSIONS_PATH = "/api/agents/antigravity/permissions"

fun isAntigravitySession(agent: String?, sessionId: String?): Boolean {
    val normAgent = agent?.trim().orEmpty()
    if (normAgent.equals("antigravity", ignoreCase = true)) return true
    val normId = sessionId?.trim().orEmpty()
    return normId.startsWith("antigravity:", ignoreCase = true)
}

data class AntigravityIdeBaseline(
    val terminalAutoExecution: String? = null,
    val artifactReviewMode: String? = null,
    val secureMode: Boolean = false,
    val allowNonWorkspaceFiles: Boolean = false,
    val allowGitignoreFiles: Boolean = false
)

data class AntigravityPlatformPermissionsSnapshot(
    val scope: String = "platform",
    val platform: String = "antigravity",
    val terminalAutoExecution: String? = null,
    val artifactReviewMode: String? = null,
    val permissionMode: String? = null,
    val terminalAutoExecutionOptions: List<String> = emptyList(),
    val artifactReviewModeOptions: List<String> = emptyList(),
    val writable: Boolean = false,
    val effective: String? = null,
    val revision: String? = null,
    val source: String? = null,
    val ideBaseline: AntigravityIdeBaseline? = null,
    val reason: String? = null,
    val replayed: Boolean = false
) {
    val isGatewayGlobalOverride: Boolean
        get() = source?.trim().equals("gateway_global", ignoreCase = true)
}

private fun JSONObject.optAgyCleanString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) ?: return null
    val str = raw.toString().trim()
    return str.ifEmpty { null }
}

private fun parseAgyOptionArray(arr: JSONArray?): List<String> {
    if (arr == null || arr.length() == 0) return emptyList()
    val out = ArrayList<String>(arr.length())
    val seen = LinkedHashSet<String>()
    for (i in 0 until arr.length()) {
        if (arr.isNull(i)) continue
        val item = arr.optString(i, "").trim()
        if (item.isNotEmpty() && seen.add(item)) {
            out.add(item)
        }
    }
    return out
}

fun parseAntigravityPlatformPermissions(json: JSONObject): AntigravityPlatformPermissionsSnapshot {
    val optionsObj = json.optJSONObject("options")
    val baselineObj = json.optJSONObject("ideBaseline")
    val baseline = baselineObj?.let { b ->
        AntigravityIdeBaseline(
            terminalAutoExecution = b.optAgyCleanString("terminalAutoExecution"),
            artifactReviewMode = b.optAgyCleanString("artifactReviewMode"),
            secureMode = b.optBoolean("secureMode", false),
            allowNonWorkspaceFiles = b.optBoolean("allowNonWorkspaceFiles", false),
            allowGitignoreFiles = b.optBoolean("allowGitignoreFiles", false)
        )
    }
    val terminalOpts = parseAgyOptionArray(optionsObj?.optJSONArray("terminalAutoExecution"))
    val artifactOpts = parseAgyOptionArray(optionsObj?.optJSONArray("artifactReviewMode"))
    return AntigravityPlatformPermissionsSnapshot(
        scope = json.optAgyCleanString("scope") ?: "platform",
        platform = json.optAgyCleanString("platform") ?: "antigravity",
        terminalAutoExecution = json.optAgyCleanString("terminalAutoExecution"),
        artifactReviewMode = json.optAgyCleanString("artifactReviewMode"),
        permissionMode = json.optAgyCleanString("permissionMode"),
        terminalAutoExecutionOptions = terminalOpts,
        artifactReviewModeOptions = artifactOpts,
        writable = json.optBoolean("writable", false),
        effective = json.optAgyCleanString("effective"),
        revision = json.optAgyCleanString("revision"),
        source = json.optAgyCleanString("source"),
        ideBaseline = baseline,
        reason = json.optAgyCleanString("reason"),
        replayed = json.optBoolean("replayed", false)
    )
}

fun buildAntigravityPermissionsPatchBody(
    operationId: String,
    expectedRevision: String,
    terminalAutoExecution: String? = null,
    artifactReviewMode: String? = null,
    followIde: Boolean = false
): JSONObject {
    val body = JSONObject()
        .put("operationId", operationId.trim())
        .put("expectedRevision", expectedRevision.trim())
    if (followIde) {
        body.put("followIde", true)
        return body
    }
    val normTerminal = terminalAutoExecution?.trim().orEmpty()
    val normArtifact = artifactReviewMode?.trim().orEmpty()
    if (normTerminal.isNotEmpty()) body.put("terminalAutoExecution", normTerminal)
    if (normArtifact.isNotEmpty()) body.put("artifactReviewMode", normArtifact)
    return body
}

class AntigravityPermissionOperationIdTracker(
    private val idGenerator: () -> String = { "agy-perm-${UUID.randomUUID()}" }
) {
    private var lastFingerprint: String? = null
    private var currentOperationId: String? = null

    fun operationIdFor(
        expectedRevision: String,
        terminalAutoExecution: String?,
        artifactReviewMode: String?,
        followIde: Boolean = false
    ): String {
        val fingerprint = listOf(
            expectedRevision.trim(),
            if (followIde) "followIde" else "override",
            terminalAutoExecution?.trim().orEmpty(),
            artifactReviewMode?.trim().orEmpty()
        ).joinToString("|")
        val existing = currentOperationId
        if (existing != null && fingerprint == lastFingerprint) {
            return existing
        }
        val fresh = idGenerator()
        lastFingerprint = fingerprint
        currentOperationId = fresh
        return fresh
    }

    fun reset() {
        lastFingerprint = null
        currentOperationId = null
    }
}

fun isHighRiskAntigravityPolicyCombination(
    terminalAutoExecution: String?,
    artifactReviewMode: String?
): Boolean =
    terminalAutoExecution?.trim().equals("eager", ignoreCase = true) &&
        artifactReviewMode?.trim().equals("turbo", ignoreCase = true)

@StringRes
fun resolveAntigravityTerminalLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "off" -> R.string.chat_agy_perm_terminal_off
        "auto" -> R.string.chat_agy_perm_terminal_auto
        "sandbox" -> R.string.chat_agy_perm_terminal_sandbox
        "eager" -> R.string.chat_agy_perm_terminal_eager
        else -> null
    }

@StringRes
fun resolveAntigravityTerminalDescRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "off" -> R.string.chat_agy_perm_terminal_off_desc
        "auto" -> R.string.chat_agy_perm_terminal_auto_desc
        "sandbox" -> R.string.chat_agy_perm_terminal_sandbox_desc
        "eager" -> R.string.chat_agy_perm_terminal_eager_desc
        else -> null
    }

@StringRes
fun resolveAntigravityArtifactReviewLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "always" -> R.string.chat_agy_perm_artifact_always
        "auto" -> R.string.chat_agy_perm_artifact_auto
        "turbo" -> R.string.chat_agy_perm_artifact_turbo
        else -> null
    }

@StringRes
fun resolveAntigravityArtifactReviewDescRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "always" -> R.string.chat_agy_perm_artifact_always_desc
        "auto" -> R.string.chat_agy_perm_artifact_auto_desc
        "turbo" -> R.string.chat_agy_perm_artifact_turbo_desc
        else -> null
    }

@StringRes
fun resolveAntigravityTerminalSegmentLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "off" -> R.string.chat_agy_perm_seg_terminal_off
        "auto" -> R.string.chat_agy_perm_seg_terminal_auto
        "sandbox" -> R.string.chat_agy_perm_seg_terminal_sandbox
        "eager" -> R.string.chat_agy_perm_seg_terminal_eager
        else -> resolveAntigravityTerminalLabelRes(wireValue)
    }

@StringRes
fun resolveAntigravityArtifactSegmentLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "always" -> R.string.chat_agy_perm_seg_artifact_always
        "auto" -> R.string.chat_agy_perm_seg_artifact_auto
        "turbo" -> R.string.chat_agy_perm_seg_artifact_turbo
        else -> resolveAntigravityArtifactReviewLabelRes(wireValue)
    }

@StringRes
fun resolveAntigravitySourceShortLabelRes(source: String?): Int =
    when (source?.trim()?.lowercase(Locale.ROOT)) {
        "ide_global" -> R.string.chat_agy_perm_source_ide_short
        "gateway_global" -> R.string.chat_agy_perm_source_override_short
        else -> R.string.chat_agy_perm_source_unknown
    }

@StringRes
fun resolveAntigravitySourceLabelRes(source: String?): Int =
    when (source?.trim()?.lowercase(Locale.ROOT)) {
        "ide_global" -> R.string.chat_agy_perm_source_ide_global
        "gateway_global" -> R.string.chat_agy_perm_source_gateway_global
        else -> R.string.chat_agy_perm_source_unknown
    }

fun antigravitySourceUsesBrandPlaceholder(source: String?): Boolean =
    source?.trim().equals("gateway_global", ignoreCase = true)

fun formatAntigravitySourceShortLabel(
    source: String?,
    brandShort: String,
    resolveTemplate: (Int) -> String
): String {
    val template = resolveTemplate(resolveAntigravitySourceShortLabelRes(source))
    return if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatTemplate(template, brandShort)
    } else {
        template
    }
}

fun formatAntigravitySourceLabel(
    source: String?,
    brandShort: String,
    resolveTemplate: (Int) -> String
): String {
    val template = resolveTemplate(resolveAntigravitySourceLabelRes(source))
    return if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatTemplate(template, brandShort)
    } else {
        template
    }
}

fun formatAntigravitySourceShortLabel(context: Context, source: String?): String =
    if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatWithBrandShort(context, R.string.chat_agy_perm_source_override_short)
    } else {
        context.localizedString(resolveAntigravitySourceShortLabelRes(source))
    }

fun formatAntigravitySourceLabel(context: Context, source: String?): String =
    if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatWithBrandShort(context, R.string.chat_agy_perm_source_gateway_global)
    } else {
        context.localizedString(resolveAntigravitySourceLabelRes(source))
    }

@Composable
fun antigravitySourceShortLabel(source: String?): String =
    if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatWithBrandShort(R.string.chat_agy_perm_source_override_short)
    } else {
        stringResource(resolveAntigravitySourceShortLabelRes(source))
    }

@Composable
fun antigravitySourceLabel(source: String?): String =
    if (antigravitySourceUsesBrandPlaceholder(source)) {
        PocketBrand.formatWithBrandShort(R.string.chat_agy_perm_source_gateway_global)
    } else {
        stringResource(resolveAntigravitySourceLabelRes(source))
    }

@StringRes
fun resolveAntigravityPermissionHttpErrorRes(status: Int, code: String?): Int? {
    val normCode = code?.trim()?.uppercase(Locale.ROOT).orEmpty()
    when (normCode) {
        "PERMISSIONS_REJECTED" -> return R.string.chat_agy_perm_err_rejected
    }
    if (status == 404) return R.string.chat_agy_perm_err_not_found
    return resolveCodexPermissionHttpErrorRes(status = status, code = code)
}

sealed class AntigravityPermissionsFetchResult {
    data class Success(val snapshot: AntigravityPlatformPermissionsSnapshot) : AntigravityPermissionsFetchResult()
    data class Failure(
        val status: Int = 0,
        val code: String = "",
        val message: String = ""
    ) : AntigravityPermissionsFetchResult()
}

sealed class AntigravityPermissionsPatchResult {
    data class Success(val snapshot: AntigravityPlatformPermissionsSnapshot) : AntigravityPermissionsPatchResult()
    data class ConflictReloadRequired(
        val status: Int,
        val code: String,
        val message: String
    ) : AntigravityPermissionsPatchResult()
    data class UnconfirmedRefreshRequired(
        val status: Int,
        val code: String,
        val message: String
    ) : AntigravityPermissionsPatchResult()
    data class Failure(
        val status: Int = 0,
        val code: String = "",
        val message: String = ""
    ) : AntigravityPermissionsPatchResult()
}

fun classifyAntigravityPermissionsPatchError(
    status: Int,
    code: String?,
    message: String?
): AntigravityPermissionsPatchResult {
    val normCode = code?.trim().orEmpty()
    val normMsg = message?.trim().orEmpty()
    val upper = normCode.uppercase(Locale.ROOT)
    return when {
        status == 409 ||
            upper == "PERMISSIONS_CHANGED" ||
            upper == "OP_CONFLICT" ||
            upper == "SESSION_CHANGE_UNCERTAIN" -> {
            AntigravityPermissionsPatchResult.ConflictReloadRequired(status, normCode, normMsg)
        }
        status == 502 || upper == "PERMISSIONS_UNCONFIRMED" -> {
            AntigravityPermissionsPatchResult.UnconfirmedRefreshRequired(status, normCode, normMsg)
        }
        else -> {
            AntigravityPermissionsPatchResult.Failure(status, normCode, normMsg)
        }
    }
}

/**
 * Shared in-memory Antigravity platform-global permission snapshot store so any update from
 * Settings, Telemetry sheet, Overflow menu, or Composer pill reflects immediately in open chats.
 */
object AntigravityGlobalPermissionsStore {
    private val _snapshot = MutableStateFlow<AntigravityPlatformPermissionsSnapshot?>(null)
    val snapshot: StateFlow<AntigravityPlatformPermissionsSnapshot?> = _snapshot.asStateFlow()

    @Volatile
    private var demoModeActive: Boolean = false
    @Volatile
    private var demoSnapshot: AntigravityPlatformPermissionsSnapshot? = null

    fun setOfflineDemoActive(active: Boolean) {
        demoModeActive = active
        if (!active) {
            demoSnapshot = null
        }
    }

    fun resetOfflineDemoSnapshot() {
        demoSnapshot = null
    }

    fun isOfflineDemoActive(): Boolean = demoModeActive

    fun currentDemoSnapshot(): AntigravityPlatformPermissionsSnapshot =
        demoSnapshot ?: WorkbenchFixtures.offlineDemoAntigravityPermissions().also { demoSnapshot = it }

    fun updateDemoSnapshot(next: AntigravityPlatformPermissionsSnapshot) {
        demoSnapshot = next
    }

    fun update(next: AntigravityPlatformPermissionsSnapshot) {
        _snapshot.value = next
    }

    fun current(): AntigravityPlatformPermissionsSnapshot? =
        if (demoModeActive) currentDemoSnapshot() else _snapshot.value
}

suspend fun fetchAntigravityPermissions(
    context: Context
): AntigravityPermissionsFetchResult = withContext(Dispatchers.IO) {
    if (AntigravityGlobalPermissionsStore.isOfflineDemoActive()) {
        return@withContext AntigravityPermissionsFetchResult.Success(
            AntigravityGlobalPermissionsStore.currentDemoSnapshot()
        )
    }
    val appCtx = context.applicationContext
    try {
        val json = PocketStore(appCtx).use { store ->
            PocketHttp.request(appCtx, store, "GET", ANTIGRAVITY_PERMISSIONS_PATH, null)
        }
        val parsed = parseAntigravityPlatformPermissions(json)
        AntigravityGlobalPermissionsStore.update(parsed)
        AntigravityPermissionsFetchResult.Success(parsed)
    } catch (ae: PocketHttp.ApiError) {
        AntigravityPermissionsFetchResult.Failure(
            status = ae.status,
            code = ae.code.orEmpty(),
            message = ae.message.orEmpty()
        )
    } catch (e: Exception) {
        AntigravityPermissionsFetchResult.Failure(
            status = 0,
            code = "",
            message = e.message ?: e.javaClass.simpleName
        )
    }
}

suspend fun patchAntigravityPermissions(
    context: Context,
    operationId: String,
    expectedRevision: String,
    terminalAutoExecution: String? = null,
    artifactReviewMode: String? = null,
    followIde: Boolean = false
): AntigravityPermissionsPatchResult = withContext(Dispatchers.IO) {
    if (AntigravityGlobalPermissionsStore.isOfflineDemoActive()) {
        val prev = AntigravityGlobalPermissionsStore.currentDemoSnapshot()
        val nextRevNum = prev.revision?.substringAfterLast("r")?.toIntOrNull()?.plus(1) ?: 2
        val updated = if (followIde) {
            WorkbenchFixtures.offlineDemoAntigravityPermissions().copy(
                revision = "demo-agy-perm-r$nextRevNum"
            )
        } else {
            val nextTerm = terminalAutoExecution?.takeIf { it.isNotBlank() } ?: prev.terminalAutoExecution
            val nextArt = artifactReviewMode?.takeIf { it.isNotBlank() } ?: prev.artifactReviewMode
            val nextMode = when {
                nextTerm.equals("eager", ignoreCase = true) && nextArt.equals("turbo", ignoreCase = true) -> "full"
                nextTerm.equals("off", ignoreCase = true) -> "approval"
                else -> "workspace"
            }
            prev.copy(
                terminalAutoExecution = nextTerm,
                artifactReviewMode = nextArt,
                permissionMode = nextMode,
                source = "gateway_global",
                revision = "demo-agy-perm-r$nextRevNum"
            )
        }
        AntigravityGlobalPermissionsStore.updateDemoSnapshot(updated)
        return@withContext AntigravityPermissionsPatchResult.Success(updated)
    }
    val appCtx = context.applicationContext
    try {
        val body = buildAntigravityPermissionsPatchBody(
            operationId = operationId,
            expectedRevision = expectedRevision,
            terminalAutoExecution = terminalAutoExecution,
            artifactReviewMode = artifactReviewMode,
            followIde = followIde
        )
        val json = PocketStore(appCtx).use { store ->
            PocketHttp.request(appCtx, store, "PATCH", ANTIGRAVITY_PERMISSIONS_PATH, body)
        }
        val parsed = parseAntigravityPlatformPermissions(json)
        AntigravityGlobalPermissionsStore.update(parsed)
        AntigravityPermissionsPatchResult.Success(parsed)
    } catch (ae: PocketHttp.ApiError) {
        classifyAntigravityPermissionsPatchError(ae.status, ae.code, ae.message)
    } catch (e: Exception) {
        AntigravityPermissionsPatchResult.Failure(
            status = 0,
            code = "",
            message = e.message ?: e.javaClass.simpleName
        )
    }
}
