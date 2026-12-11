package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.lumi.agentpocket.R
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Per-session Codex approval policy options for `POST /api/agents/sessions`.
 * Selecting [DEFAULT] omits the `approvalPolicy` key so the gateway inherits desktop defaults.
 */
enum class CodexApprovalPolicyOption(
    val wireValue: String,
    val label: String,
    val description: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int
) {
    DEFAULT(
        "",
        "默认",
        "跟随桌面配置",
        R.string.common_default,
        R.string.dialog_codex_policy_default_desc
    ),
    UNTRUSTED(
        "untrusted",
        "每次询问",
        "执行前均需审批",
        R.string.dialog_codex_approval_untrusted,
        R.string.dialog_codex_approval_untrusted_desc
    ),
    ON_REQUEST(
        "on-request",
        "按需审批",
        "越界或高危操作时审批",
        R.string.dialog_codex_approval_on_request,
        R.string.dialog_codex_approval_on_request_desc
    ),
    NEVER(
        "never",
        "自动批准",
        "无需逐次审批",
        R.string.dialog_codex_approval_never,
        R.string.dialog_codex_approval_never_desc
    );

    companion object {
        fun fromWireValue(raw: String?): CodexApprovalPolicyOption {
            val key = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(key, ignoreCase = true) } ?: DEFAULT
        }
    }
}

/**
 * Per-session Codex sandbox permission options for `POST /api/agents/sessions`.
 * Selecting [DEFAULT] omits the `sandbox` key so the gateway inherits desktop defaults.
 */
enum class CodexSandboxOption(
    val wireValue: String,
    val label: String,
    val description: String,
    @StringRes val labelRes: Int,
    @StringRes val descriptionRes: Int
) {
    DEFAULT(
        "",
        "默认",
        "跟随桌面配置",
        R.string.common_default,
        R.string.dialog_codex_policy_default_desc
    ),
    READ_ONLY(
        "read-only",
        "只读",
        "仅查看代码不修改",
        R.string.dialog_codex_sandbox_read_only,
        R.string.dialog_codex_sandbox_read_only_desc
    ),
    WORKSPACE_WRITE(
        "workspace-write",
        "工作区可写",
        "仅限当前项目目录写入",
        R.string.dialog_codex_sandbox_workspace_write,
        R.string.dialog_codex_sandbox_workspace_write_desc
    ),
    DANGER_FULL_ACCESS(
        "danger-full-access",
        "完全访问",
        "不受沙盒限制",
        R.string.dialog_codex_sandbox_full_access,
        R.string.dialog_codex_sandbox_full_access_desc
    );

    companion object {
        fun fromWireValue(raw: String?): CodexSandboxOption {
            val key = raw?.trim().orEmpty()
            return entries.firstOrNull { it.wireValue.equals(key, ignoreCase = true) } ?: DEFAULT
        }
    }
}

const val CODEX_HIGH_RISK_POLICY_WARNING = "自动批准 + 完全访问将跳过沙盒与审批拦截，请谨慎使用"

@get:StringRes
val codexHighRiskPolicyWarningRes: Int
    get() = R.string.dialog_codex_high_risk_warning

/**
 * Only Codex supports explicit per-session `approvalPolicy` and `sandbox` overrides at creation.
 * Other platforms (e.g. Antigravity) reject those keys with 422 CREATE_POLICY_UNSUPPORTED.
 */
fun supportsCreateSessionPermissionPolicy(agent: String): Boolean =
    agent.trim().equals("codex", ignoreCase = true)

/**
 * Builds the canonical `POST /api/agents/sessions` request body (before `operationId`).
 * Because [WorkbenchDirectoryController.createSession] fingerprints the serialized JSON returned
 * here to derive idempotency `operationId`, changing `approvalPolicy` or `sandbox` automatically
 * invalidates any prior failed-attempt fingerprint and mints a fresh operation ID.
 */
fun buildCreateSessionPayload(
    agent: String,
    cwd: String = "",
    title: String = "",
    initialMessage: String = "",
    approvalPolicy: String = "",
    sandbox: String = ""
): JSONObject {
    val normalizedAgent = agent.trim()
    val payload = JSONObject().put("agent", normalizedAgent)
    if (cwd.isNotBlank()) payload.put("cwd", cwd.trim())
    if (title.isNotBlank()) payload.put("title", title.trim())
    if (initialMessage.isNotBlank()) payload.put("initialMessage", initialMessage.trim())
    if (supportsCreateSessionPermissionPolicy(normalizedAgent)) {
        val normalizedApproval = approvalPolicy.trim()
        val normalizedSandbox = sandbox.trim()
        if (normalizedApproval.isNotEmpty()) payload.put("approvalPolicy", normalizedApproval)
        if (normalizedSandbox.isNotEmpty()) payload.put("sandbox", normalizedSandbox)
    }
    return payload
}

/**
 * High-risk combination that disables both interactive approval prompts and sandbox isolation.
 */
fun isHighRiskCodexPolicyCombination(approvalPolicy: String, sandbox: String): Boolean =
    approvalPolicy.trim().equals(CodexApprovalPolicyOption.NEVER.wireValue, ignoreCase = true) &&
        sandbox.trim().equals(CodexSandboxOption.DANGER_FULL_ACCESS.wireValue, ignoreCase = true)

/**
 * Compact 1-line summary shown in the collapsed Create Session policy header row.
 */
fun formatCodexPolicySummary(
    approvalPolicy: CodexApprovalPolicyOption,
    sandbox: CodexSandboxOption
): String =
    if (approvalPolicy == CodexApprovalPolicyOption.DEFAULT && sandbox == CodexSandboxOption.DEFAULT) {
        "跟随默认"
    } else {
        "${approvalPolicy.label} · ${sandbox.label}"
    }

@Composable
fun formatCodexPolicySummaryLocalized(
    approvalPolicy: CodexApprovalPolicyOption,
    sandbox: CodexSandboxOption
): String =
    if (approvalPolicy == CodexApprovalPolicyOption.DEFAULT && sandbox == CodexSandboxOption.DEFAULT) {
        stringResource(R.string.dialog_codex_policy_follow_default)
    } else {
        stringResource(
            R.string.dialog_codex_policy_summary_pair,
            stringResource(approvalPolicy.labelRes),
            stringResource(sandbox.labelRes)
        )
    }

/**
 * Resolved dual-skin visual specification for the Create Session policy section.
 * Keeps Paper Journal strictly glass-free (0 GlassProbe hits) and Liquid Glass on single-layer
 * INLAY_CONTROL fills with restrained single-accent active selection.
 */
internal data class CodexPolicySectionStyleSpec(
    val paper: Boolean,
    val containerFill: Color,
    val containerBorder: Color,
    val headerInk: Color,
    val subInk: Color,
    val accentInk: Color,
    val warnInk: Color,
    val chipIdleFill: Color,
    val chipSelectedFill: Color,
    val chipIdleBorder: Color,
    val chipSelectedBorder: Color,
    val chipIdleInk: Color,
    val chipSelectedInk: Color
)

internal fun resolveCodexPolicySectionStyle(
    tokens: UiSkinTokens
): CodexPolicySectionStyleSpec {
    val night = tokens.night
    val accent = tokens.colors.accent
    val ink = tokens.colors.inkPrimary
    return if (!tokens.capabilities.floatingChrome) {
        CodexPolicySectionStyleSpec(
            paper = true,
            containerFill = tokens.colors.cardBg,
            containerBorder = tokens.colors.divider,
            headerInk = ink,
            subInk = tokens.colors.inkSecondary,
            accentInk = accent,
            warnInk = tokens.colors.warn,
            chipIdleFill = tokens.colors.cardBg,
            chipSelectedFill = accent.copy(alpha = if (night) 0.09f else 0.055f),
            chipIdleBorder = tokens.colors.divider,
            chipSelectedBorder = accent,
            chipIdleInk = ink,
            chipSelectedInk = accent
        )
    } else {
        val sub = tokens.colors.inkSecondary
        val well = if (night) Color.White.copy(alpha = 0.085f) else ink.copy(alpha = 0.075f)
        CodexPolicySectionStyleSpec(
            paper = false,
            containerFill = well,
            containerBorder = if (night) Color.White.copy(alpha = 0.14f) else ink.copy(alpha = 0.10f),
            headerInk = ink,
            subInk = sub,
            accentInk = accent,
            warnInk = tokens.colors.warn,
            chipIdleFill = if (night) Color.White.copy(alpha = 0.06f) else ink.copy(alpha = 0.055f),
            chipSelectedFill = accent.copy(alpha = if (night) 0.22f else 0.14f),
            chipIdleBorder = if (night) Color.White.copy(alpha = 0.12f) else ink.copy(alpha = 0.10f),
            chipSelectedBorder = accent.copy(alpha = if (night) 0.62f else 0.50f),
            chipIdleInk = ink,
            chipSelectedInk = if (night) ink else accent
        )
    }
}

internal fun resolveCodexPolicySectionStyle(
    paper: Boolean,
    night: Boolean,
    palette: String
): CodexPolicySectionStyleSpec = resolveCodexPolicySectionStyle(
    tokens = BuiltInSkinsBootstrap.resolveSkinTokens(
        editorialSurface = paper,
        night = night,
        palette = palette,
    )
)
