package com.lumi.agentpocket

import android.content.Context
import androidx.annotation.StringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

/**
 * Live Codex session permission status, JSON parser, retry-safe operationId tracker,
 * and gateway HTTP transport aligned with `gateway/CODEX-SESSION-PERMISSIONS.md` (ISS-252).
 */
fun isCodexSession(agent: String?, sessionId: String?): Boolean {
    val normAgent = agent?.trim().orEmpty()
    if (normAgent.equals("codex", ignoreCase = true)) return true
    val normId = sessionId?.trim().orEmpty()
    return normId.startsWith("codex:", ignoreCase = true)
}

data class LastTurnPermissionEvidence(
    val turnId: String? = null,
    val observedAt: String? = null,
    val sandbox: String? = null,
    val approvalPolicy: String? = null,
    val permissionMode: String? = null
)

data class CodexSessionPermissionsSnapshot(
    val scope: String = "session",
    val sandbox: String? = null,
    val approvalPolicy: String? = null,
    val permissionMode: String? = null,
    val sandboxOptions: List<String> = emptyList(),
    val approvalPolicyOptions: List<String> = emptyList(),
    val writable: Boolean = false,
    val effective: String? = null,
    val revision: String? = null,
    val source: String? = null,
    val namedProfile: String? = null,
    val reason: String? = null,
    val lastTurn: LastTurnPermissionEvidence? = null,
    val replayed: Boolean = false
) {
    /**
     * True when the last executed turn ran under a different sandbox or approval policy than
     * the session's current next-turn / effective snapshot.
     */
    fun hasLastTurnMismatch(): Boolean {
        val lt = lastTurn ?: return false
        val ltSandbox = lt.sandbox?.trim()?.takeIf { it.isNotEmpty() }
        val ltApproval = lt.approvalPolicy?.trim()?.takeIf { it.isNotEmpty() }
        if (ltSandbox == null && ltApproval == null) return false
        val curSandbox = sandbox?.trim()?.takeIf { it.isNotEmpty() }
        val curApproval = approvalPolicy?.trim()?.takeIf { it.isNotEmpty() }
        val sandboxMismatch = !equalsIgnoreCaseNullable(ltSandbox, curSandbox)
        val approvalMismatch = !equalsIgnoreCaseNullable(ltApproval, curApproval)
        return sandboxMismatch || approvalMismatch
    }
}

private fun equalsIgnoreCaseNullable(a: String?, b: String?): Boolean {
    if (a == null && b == null) return true
    if (a == null || b == null) return false
    return a.equals(b, ignoreCase = true)
}

private fun JSONObject.optNullableCleanString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) ?: return null
    val str = raw.toString().trim()
    return str.ifEmpty { null }
}

private fun parseStringOptionArray(arr: JSONArray?): List<String> {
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

fun parseCodexSessionPermissions(json: JSONObject): CodexSessionPermissionsSnapshot {
    val optionsObj = json.optJSONObject("options")
    val lastTurnObj = json.optJSONObject("lastTurn")
    val lastTurn = lastTurnObj?.let { lt ->
        LastTurnPermissionEvidence(
            turnId = lt.optNullableCleanString("turnId"),
            observedAt = lt.optNullableCleanString("observedAt"),
            sandbox = lt.optNullableCleanString("sandbox"),
            approvalPolicy = lt.optNullableCleanString("approvalPolicy"),
            permissionMode = lt.optNullableCleanString("permissionMode")
        )
    }
    return CodexSessionPermissionsSnapshot(
        scope = json.optNullableCleanString("scope") ?: "session",
        sandbox = json.optNullableCleanString("sandbox"),
        approvalPolicy = json.optNullableCleanString("approvalPolicy"),
        permissionMode = json.optNullableCleanString("permissionMode"),
        sandboxOptions = parseStringOptionArray(optionsObj?.optJSONArray("sandbox")),
        approvalPolicyOptions = parseStringOptionArray(optionsObj?.optJSONArray("approvalPolicy")),
        writable = json.optBoolean("writable", false),
        effective = json.optNullableCleanString("effective"),
        revision = json.optNullableCleanString("revision"),
        source = json.optNullableCleanString("source"),
        namedProfile = json.optNullableCleanString("namedProfile"),
        reason = json.optNullableCleanString("reason"),
        lastTurn = lastTurn,
        replayed = json.optBoolean("replayed", false)
    )
}

/**
 * Builds the canonical `PATCH /api/agents/sessions/{encoded}/permissions` request body.
 * `sandbox` and `approvalPolicy` can be updated individually or together.
 */
fun buildCodexSessionPermissionsPatchBody(
    operationId: String,
    expectedRevision: String,
    sandbox: String? = null,
    approvalPolicy: String? = null
): JSONObject {
    val body = JSONObject()
        .put("operationId", operationId.trim())
        .put("expectedRevision", expectedRevision.trim())
    val normSandbox = sandbox?.trim().orEmpty()
    val normApproval = approvalPolicy?.trim().orEmpty()
    if (normSandbox.isNotEmpty()) body.put("sandbox", normSandbox)
    if (normApproval.isNotEmpty()) body.put("approvalPolicy", normApproval)
    return body
}

/**
 * Path for both `GET` and `PATCH` Codex session permissions.
 * Strictly omits query parameters because the gateway rejects any query string with 400.
 */
fun codexSessionPermissionsPath(sessionId: String): String =
    "/api/agents/sessions/${URLEncoder.encode(sessionId, "UTF-8")}/permissions"

/**
 * Retry-safe operation ID generator:
 * - Retrying the exact same `(sessionId, expectedRevision, sandbox, approvalPolicy)` reuses the same `operationId`.
 * - Changing selection or reloading a new `expectedRevision` mints a fresh `operationId`.
 */
class CodexPermissionOperationIdTracker(
    private val idGenerator: () -> String = { "codex-perm-${UUID.randomUUID()}" }
) {
    private var lastFingerprint: String? = null
    private var currentOperationId: String? = null

    fun operationIdFor(
        sessionId: String,
        expectedRevision: String,
        sandbox: String?,
        approvalPolicy: String?
    ): String {
        val fingerprint = listOf(
            sessionId.trim(),
            expectedRevision.trim(),
            sandbox?.trim().orEmpty(),
            approvalPolicy?.trim().orEmpty()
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

@StringRes
fun resolveCodexPermissionReasonMessageRes(code: String?): Int =
    when (code?.trim()?.uppercase(Locale.ROOT)) {
        "PERMISSIONS_OWNER_UPGRADE_REQUIRED" -> R.string.chat_codex_perm_reason_upgrade_required
        "PERMISSIONS_OWNER_UNAVAILABLE" -> R.string.chat_codex_perm_reason_owner_unavailable
        "PERMISSIONS_OWNER_SNAPSHOT_MISSING" -> R.string.chat_codex_perm_reason_snapshot_missing
        "SESSION_ARCHIVED" -> R.string.chat_codex_perm_reason_session_archived
        "SESSION_WRITES_HELD" -> R.string.chat_codex_perm_reason_writes_held
        "PERMISSIONS_CHANGED" -> R.string.chat_codex_perm_err_changed
        "OP_CONFLICT" -> R.string.chat_codex_perm_err_op_conflict
        "SESSION_CHANGE_UNCERTAIN" -> R.string.chat_codex_perm_err_change_uncertain
        "INVALID_PERMISSIONS", "INVALID_PERMISSIONS_QUERY" -> R.string.chat_codex_perm_err_invalid
        "PERMISSIONS_REJECTED" -> R.string.chat_codex_perm_err_rejected
        "PERMISSIONS_UNCONFIRMED" -> R.string.chat_codex_perm_err_unconfirmed
        else -> R.string.chat_codex_perm_reason_readonly_generic
    }

@StringRes
fun resolveCodexPermissionHttpErrorRes(status: Int, code: String?): Int? {
    val normCode = code?.trim()?.uppercase(Locale.ROOT).orEmpty()
    when (normCode) {
        "PERMISSIONS_OWNER_UPGRADE_REQUIRED",
        "PERMISSIONS_OWNER_UNAVAILABLE",
        "PERMISSIONS_OWNER_SNAPSHOT_MISSING",
        "SESSION_ARCHIVED",
        "SESSION_WRITES_HELD",
        "PERMISSIONS_CHANGED",
        "OP_CONFLICT",
        "SESSION_CHANGE_UNCERTAIN",
        "INVALID_PERMISSIONS",
        "INVALID_PERMISSIONS_QUERY",
        "PERMISSIONS_REJECTED",
        "PERMISSIONS_UNCONFIRMED" -> return resolveCodexPermissionReasonMessageRes(normCode)
    }
    return when (status) {
        401 -> R.string.chat_codex_perm_err_unauthorized
        404 -> R.string.chat_codex_perm_err_not_found
        409 -> R.string.chat_codex_perm_err_changed
        422 -> R.string.chat_codex_perm_err_invalid
        502 -> R.string.chat_codex_perm_err_unconfirmed
        503 -> R.string.chat_codex_perm_reason_writes_held
        else -> null
    }
}

@StringRes
fun resolveCodexEffectiveLabelRes(effective: String?): Int =
    when (effective?.trim()?.lowercase(Locale.ROOT)) {
        "next_turn" -> R.string.chat_codex_perm_effective_next_turn
        "last_turn" -> R.string.chat_codex_perm_effective_last_turn
        "active_turn" -> R.string.chat_codex_perm_effective_active_turn
        "at_creation" -> R.string.chat_codex_perm_effective_at_creation
        else -> R.string.chat_codex_perm_effective_unknown
    }

@StringRes
fun resolveCodexSourceLabelRes(source: String?): Int =
    when (source?.trim()?.lowercase(Locale.ROOT)) {
        "owner" -> R.string.chat_codex_perm_source_owner
        "rollout" -> R.string.chat_codex_perm_source_rollout
        "creation" -> R.string.chat_codex_perm_source_creation
        else -> R.string.chat_codex_perm_source_unknown
    }

@StringRes
fun resolveCodexPermissionModeLabelRes(mode: String?): Int? =
    when (mode?.trim()?.lowercase(Locale.ROOT)) {
        "readonly" -> R.string.chat_telemetry_perm_readonly
        "workspace" -> R.string.chat_telemetry_perm_workspace
        "approval" -> R.string.chat_telemetry_perm_approval
        "full" -> R.string.chat_telemetry_perm_full
        else -> null
    }

@StringRes
fun resolveCodexSandboxSegmentLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "read-only" -> R.string.chat_codex_perm_seg_sandbox_readonly
        "workspace-write" -> R.string.chat_codex_perm_seg_sandbox_workspace
        "danger-full-access" -> R.string.chat_codex_perm_seg_sandbox_full
        else -> resolveCodexSandboxLabelRes(wireValue)
    }

@StringRes
fun resolveCodexApprovalSegmentLabelRes(wireValue: String?): Int? =
    when (wireValue?.trim()?.lowercase(Locale.ROOT)) {
        "on-request" -> R.string.chat_codex_perm_seg_approval_on_request
        "untrusted" -> R.string.chat_codex_perm_seg_approval_untrusted
        "never" -> R.string.chat_codex_perm_seg_approval_never
        else -> resolveCodexApprovalLabelRes(wireValue)
    }

@StringRes
fun resolveCodexSandboxLabelRes(wireValue: String?): Int? {
    val norm = wireValue?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (norm.isEmpty()) return null
    val opt = CodexSandboxOption.fromWireValue(norm)
    if (opt != CodexSandboxOption.DEFAULT) return opt.labelRes
    return when (norm) {
        "external-sandbox" -> R.string.chat_codex_perm_sandbox_external
        else -> null
    }
}

@StringRes
fun resolveCodexSandboxDescRes(wireValue: String?): Int? {
    val norm = wireValue?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (norm.isEmpty()) return null
    val opt = CodexSandboxOption.fromWireValue(norm)
    return if (opt != CodexSandboxOption.DEFAULT) opt.descriptionRes else null
}

@StringRes
fun resolveCodexApprovalLabelRes(wireValue: String?): Int? {
    val norm = wireValue?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (norm.isEmpty()) return null
    val opt = CodexApprovalPolicyOption.fromWireValue(norm)
    if (opt != CodexApprovalPolicyOption.DEFAULT) return opt.labelRes
    return when (norm) {
        "granular" -> R.string.chat_codex_perm_approval_granular
        "on-failure" -> R.string.chat_codex_perm_approval_on_failure
        "unless-trusted" -> R.string.chat_codex_perm_approval_unless_trusted
        else -> null
    }
}

@StringRes
fun resolveCodexApprovalDescRes(wireValue: String?): Int? {
    val norm = wireValue?.trim()?.lowercase(Locale.ROOT).orEmpty()
    if (norm.isEmpty()) return null
    val opt = CodexApprovalPolicyOption.fromWireValue(norm)
    return if (opt != CodexApprovalPolicyOption.DEFAULT) opt.descriptionRes else null
}

sealed class CodexPermissionsFetchResult {
    data class Success(val snapshot: CodexSessionPermissionsSnapshot) : CodexPermissionsFetchResult()
    data class Failure(
        val status: Int = 0,
        val code: String = "",
        val message: String = ""
    ) : CodexPermissionsFetchResult()
}

sealed class CodexPermissionsPatchResult {
    data class Success(val snapshot: CodexSessionPermissionsSnapshot) : CodexPermissionsPatchResult()
    data class ConflictReloadRequired(
        val status: Int,
        val code: String,
        val message: String
    ) : CodexPermissionsPatchResult()
    data class UnconfirmedRefreshRequired(
        val status: Int,
        val code: String,
        val message: String
    ) : CodexPermissionsPatchResult()
    data class Failure(
        val status: Int = 0,
        val code: String = "",
        val message: String = ""
    ) : CodexPermissionsPatchResult()
}

fun classifyCodexPermissionsPatchError(
    status: Int,
    code: String?,
    message: String?
): CodexPermissionsPatchResult {
    val normCode = code?.trim().orEmpty()
    val normMsg = message?.trim().orEmpty()
    val upper = normCode.uppercase(Locale.ROOT)
    return when {
        status == 409 ||
            upper == "PERMISSIONS_CHANGED" ||
            upper == "OP_CONFLICT" ||
            upper == "SESSION_CHANGE_UNCERTAIN" -> {
            CodexPermissionsPatchResult.ConflictReloadRequired(status, normCode, normMsg)
        }
        status == 502 || upper == "PERMISSIONS_UNCONFIRMED" -> {
            CodexPermissionsPatchResult.UnconfirmedRefreshRequired(status, normCode, normMsg)
        }
        else -> {
            CodexPermissionsPatchResult.Failure(status, normCode, normMsg)
        }
    }
}

suspend fun fetchCodexSessionPermissions(
    context: Context,
    sessionId: String
): CodexPermissionsFetchResult = withContext(Dispatchers.IO) {
    if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
        val snap = CodexSessionPermissionsCache.get(sessionId)
            ?: WorkbenchFixtures.offlineDemoCodexPermissions().also {
                CodexSessionPermissionsCache.update(sessionId, it)
            }
        return@withContext CodexPermissionsFetchResult.Success(snap)
    }
    val appCtx = context.applicationContext
    try {
        val path = codexSessionPermissionsPath(sessionId)
        val json = PocketStore(appCtx).use { store ->
            PocketHttp.request(appCtx, store, "GET", path, null)
        }
        val snapshot = parseCodexSessionPermissions(json)
        CodexSessionPermissionsCache.update(sessionId, snapshot)
        CodexPermissionsFetchResult.Success(snapshot)
    } catch (ae: PocketHttp.ApiError) {
        CodexPermissionsFetchResult.Failure(
            status = ae.status,
            code = ae.code.orEmpty(),
            message = ae.message.orEmpty()
        )
    } catch (e: Exception) {
        CodexPermissionsFetchResult.Failure(
            status = 0,
            code = "",
            message = e.message ?: e.javaClass.simpleName
        )
    }
}

suspend fun patchCodexSessionPermissions(
    context: Context,
    sessionId: String,
    operationId: String,
    expectedRevision: String,
    sandbox: String? = null,
    approvalPolicy: String? = null
): CodexPermissionsPatchResult = withContext(Dispatchers.IO) {
    if (WorkbenchFixtures.isOfflineDemoSessionId(sessionId)) {
        val prev = CodexSessionPermissionsCache.get(sessionId)
            ?: WorkbenchFixtures.offlineDemoCodexPermissions()
        val nextSandbox = sandbox?.takeIf { it.isNotBlank() } ?: prev.sandbox
        val nextApproval = approvalPolicy?.takeIf { it.isNotBlank() } ?: prev.approvalPolicy
        val nextMode = when {
            nextSandbox.equals("read-only", ignoreCase = true) -> "readonly"
            nextSandbox.equals("danger-full-access", ignoreCase = true) && nextApproval.equals("never", ignoreCase = true) -> "full"
            else -> "workspace"
        }
        val nextRevNum = prev.revision?.substringAfterLast("r")?.toIntOrNull()?.plus(1) ?: 2
        val updated = prev.copy(
            sandbox = nextSandbox,
            approvalPolicy = nextApproval,
            permissionMode = nextMode,
            revision = "demo-codex-perm-r$nextRevNum"
        )
        CodexSessionPermissionsCache.update(sessionId, updated)
        return@withContext CodexPermissionsPatchResult.Success(updated)
    }
    val appCtx = context.applicationContext
    try {
        val path = codexSessionPermissionsPath(sessionId)
        val body = buildCodexSessionPermissionsPatchBody(
            operationId = operationId,
            expectedRevision = expectedRevision,
            sandbox = sandbox,
            approvalPolicy = approvalPolicy
        )
        val json = PocketStore(appCtx).use { store ->
            PocketHttp.request(appCtx, store, "PATCH", path, body)
        }
        val snapshot = parseCodexSessionPermissions(json)
        CodexSessionPermissionsCache.update(sessionId, snapshot)
        CodexPermissionsPatchResult.Success(snapshot)
    } catch (ae: PocketHttp.ApiError) {
        classifyCodexPermissionsPatchError(ae.status, ae.code, ae.message)
    } catch (e: Exception) {
        CodexPermissionsPatchResult.Failure(
            status = 0,
            code = "",
            message = e.message ?: e.javaClass.simpleName
        )
    }
}

/**
 * In-memory per-session Codex permission snapshot cache so composer pills and session info cards
 * reflect live fetches & PATCH updates immediately without waiting for telemetry polling.
 */
object CodexSessionPermissionsCache {
    private val _snapshots = MutableStateFlow<Map<String, CodexSessionPermissionsSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, CodexSessionPermissionsSnapshot>> = _snapshots.asStateFlow()

    fun update(sessionId: String, snapshot: CodexSessionPermissionsSnapshot) {
        val key = sessionId.trim()
        if (key.isEmpty()) return
        _snapshots.update { current -> current + (key to snapshot) }
    }

    fun get(sessionId: String): CodexSessionPermissionsSnapshot? =
        _snapshots.value[sessionId.trim()]

    fun clearOfflineDemo() {
        _snapshots.update { current ->
            current.filterKeys { !WorkbenchFixtures.isOfflineDemoSessionId(it) }
        }
    }
}
