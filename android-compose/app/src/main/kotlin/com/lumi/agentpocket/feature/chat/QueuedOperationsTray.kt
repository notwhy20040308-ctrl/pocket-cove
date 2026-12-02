package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.lumi.agentpocket.R
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule
import com.kyant.capsule.ContinuousRoundedRectangle
import kotlinx.coroutines.delay
import org.json.JSONObject
import java.util.Locale

/**
 * First-class representation of a queued/waiting message shown in the dedicated
 * composer-docked [QueuedMessagesTray] instead of polluting the committed chat stream (ISS-037 / ISS-091).
 */
data class QueuedOperationItem(
    val operationId: String,
    val reference: String = "",
    val text: String = "",
    val receiptState: String = "queued",
    val waitReason: String = "",
    val waitingAhead: String = "",
    val createdAt: String = "",
    val canCancel: Boolean? = null,
    val canPromote: Boolean? = null,
    val textTruncated: Boolean = false
) {
    fun displayRef(): String = WorkbenchModels.formatDisplayRef(reference, operationId)

    fun waitReasonLabel(): String {
        val reason = waitReason.trim().uppercase(Locale.ROOT)
        val ahead = waitingAhead.trim()
        return when {
            reason == "WAITING_FOR_QUEUE_HEAD" && ahead.isNotEmpty() -> "排在 $ahead 后"
            reason == "WAITING_FOR_ACTIVE_TURN" -> "等待本轮结束"
            reason == "WAITING_FOR_NATIVE_CONFIRMATION" -> "等待平台确认"
            reason == "WAITING_FOR_NATIVE_PREPARATION" -> "准备入队"
            receiptState.equals("accepted", ignoreCase = true) -> "已受理排队"
            else -> "排队等待中"
        }
    }

    @Composable
    fun localizedWaitReasonLabel(): String {
        val reason = waitReason.trim().uppercase(Locale.ROOT)
        val ahead = waitingAhead.trim()
        return when {
            reason == "WAITING_FOR_QUEUE_HEAD" && ahead.isNotEmpty() -> stringResource(R.string.chat_queue_wait_behind, ahead)
            reason == "WAITING_FOR_ACTIVE_TURN" -> stringResource(R.string.chat_queue_wait_active_turn)
            reason == "WAITING_FOR_NATIVE_CONFIRMATION" -> stringResource(R.string.chat_queue_wait_native_confirm)
            reason == "WAITING_FOR_NATIVE_PREPARATION" -> stringResource(R.string.chat_queue_wait_preparing)
            receiptState.equals("accepted", ignoreCase = true) -> stringResource(R.string.chat_queue_wait_accepted)
            else -> stringResource(R.string.chat_queue_waiting)
        }
    }
}

internal data class QueuedItemActionAvailability(
    val effectiveCanCancel: Boolean,
    val effectiveCanPromote: Boolean,
    val canPromote: Boolean,
    val canEdit: Boolean,
    val canCancel: Boolean,
    val showPollReceipt: Boolean
) {
    val hasPrimaryActions: Boolean
        get() = canPromote || canEdit || canCancel || showPollReceipt
}

internal object QueuedOperationsLogic {
    private val QUEUED_STATES = setOf("queued", "accepted")
    private val ABNORMAL_RECEIPT_STATES = setOf("uncertain", "error", "rejected")

    fun isQueuedWaitState(status: String, receiptState: String): Boolean {
        val effective = receiptState.ifBlank { status }.trim().lowercase(Locale.ROOT)
        return effective in QUEUED_STATES
    }

    fun optNullableBoolean(obj: JSONObject, key: String): Boolean? {
        if (!obj.has(key) || obj.isNull(key)) return null
        return when (val raw = obj.opt(key)) {
            is Boolean -> raw
            is String -> when (raw.trim().lowercase(Locale.ROOT)) {
                "true" -> true
                "false" -> false
                else -> null
            }
            else -> null
        }
    }

    /**
     * Resolves effective per-item capabilities with backwards-compatible fallback for older gateways:
     * - `canCancel`: server item flag if present, else session-level `canCancelQueued`
     * - `canPromote`: server item flag if present, else `effectiveCanCancel && supportsSteer`
     * - Mutating actions activate only when `writable && online`.
     * - Receipt poll button is shown directly ONLY when the item cannot be cancelled or is uncertain/pending confirmation.
     */
    fun resolveItemActions(
        item: QueuedOperationItem,
        canCancelQueued: Boolean,
        supportsSteer: Boolean,
        writable: Boolean,
        online: Boolean
    ): QueuedItemActionAvailability {
        val effectiveCanCancel = item.canCancel ?: canCancelQueued
        val effectiveCanPromote = item.canPromote ?: (effectiveCanCancel && supportsSteer)
        val interactive = writable && online
        val normalizedState = item.receiptState.trim().lowercase(Locale.ROOT)
        val normalizedReason = item.waitReason.trim().uppercase(Locale.ROOT)
        val needsVerification = normalizedState in ABNORMAL_RECEIPT_STATES ||
            normalizedReason == "WAITING_FOR_NATIVE_CONFIRMATION"
        return QueuedItemActionAvailability(
            effectiveCanCancel = effectiveCanCancel,
            effectiveCanPromote = effectiveCanPromote,
            canPromote = interactive && effectiveCanPromote,
            canEdit = interactive && effectiveCanCancel,
            canCancel = interactive && effectiveCanCancel,
            showPollReceipt = online && (!effectiveCanCancel || needsVerification)
        )
    }

    fun fromJson(obj: JSONObject): QueuedOperationItem? {
        val opId = obj.optString("operationId", obj.optString("id", "")).trim()
        if (opId.isEmpty()) return null
        val ref = if (obj.isNull("reference")) "" else obj.optString("reference", "").trim()
        val rState = obj.optString("receiptState", obj.optString("status", "queued")).trim().ifBlank { "queued" }
        val waitReason = if (obj.isNull("waitReason")) "" else obj.optString("waitReason", "").trim()
        val waitingAhead = if (obj.isNull("waitingAhead")) "" else obj.optString("waitingAhead", "").trim()
        val rawText = if (obj.isNull("text")) "" else obj.optString("text", "").trim()
        val createdAt = if (obj.isNull("createdAt")) "" else obj.optString("createdAt", "").trim()
        val canCancel = optNullableBoolean(obj, "canCancel")
        val canPromote = optNullableBoolean(obj, "canPromote")
        val textTruncated = obj.optBoolean("textTruncated", false)
        return QueuedOperationItem(
            operationId = opId,
            reference = ref,
            text = rawText,
            receiptState = rState,
            waitReason = waitReason,
            waitingAhead = waitingAhead,
            createdAt = createdAt,
            canCancel = canCancel,
            canPromote = canPromote,
            textTruncated = textTruncated
        )
    }

    fun toMessageSig(
        item: QueuedOperationItem,
        rawObj: JSONObject? = null,
        rawTextOverride: String? = null
    ): MessageReconcile.MessageSig {
        val attIds = mutableListOf<String>()
        val arr = rawObj?.optJSONArray("attachments")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val aid = arr.optJSONObject(i)?.optString("id", "").orEmpty()
                if (aid.isNotEmpty()) attIds.add(aid)
            }
        }
        val cleanText = PocketModels.cleanMessageText(rawTextOverride ?: item.text)
        val rawTs = rawObj?.optLong("timestampMs", 0L) ?: 0L
        val tsMs = if (rawTs > 0L) rawTs else PocketModels.parseIsoMs(item.createdAt)
        return MessageReconcile.MessageSig(
            id = "pending-${item.operationId}",
            operationId = item.operationId,
            role = "user",
            text = cleanText,
            attachmentIds = attIds,
            isLocalOptimistic = true,
            timestampMs = tsMs,
            precedingMessageId = rawObj?.optString("precedingMessageId", "").orEmpty(),
            reference = MessageReconcile.receiptReference(item.reference, cleanText),
            textTruncated = item.textTruncated
        )
    }

    /**
     * Merges local persisted pending operations and authoritative server `pendingOperations`
     * into an ordered, deduplicated list of queued messages for [QueuedMessagesTray].
     */
    fun buildQueuedList(
        localPending: List<JSONObject>,
        serverPending: List<JSONObject>,
        formalSigs: List<MessageReconcile.MessageSig>,
        hasAuthoritativeServerList: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ): List<QueuedOperationItem> {
        val localByOpId = LinkedHashMap<String, JSONObject>()
        for (op in localPending) {
            val opId = op.optString("operationId", op.optString("id", "")).trim()
            if (opId.isNotEmpty()) localByOpId[opId] = op
        }

        data class QueuedCandidate(
            val item: QueuedOperationItem,
            val rawText: String,
            val sig: MessageReconcile.MessageSig
        )

        val candidates = ArrayList<QueuedCandidate>()
        val seen = HashSet<String>()

        if (hasAuthoritativeServerList) {
            for (srv in serverPending) {
                val parsed = fromJson(srv) ?: continue
                if (!isQueuedWaitState(parsed.receiptState, parsed.receiptState)) continue
                if (!seen.add(parsed.operationId)) continue
                val local = localByOpId[parsed.operationId]
                val localText = local?.optString("text", "")?.trim().orEmpty()
                val localRef = local?.let { if (it.isNull("reference")) "" else it.optString("reference", "").trim() }.orEmpty()
                val localCreatedAt = local?.let { if (it.isNull("createdAt")) "" else it.optString("createdAt", "").trim() }.orEmpty()
                val usedLocalLonger = localText.length > parsed.text.length
                val bestText = when {
                    usedLocalLonger -> localText
                    parsed.text.isNotEmpty() -> parsed.text
                    localText.isNotEmpty() -> localText
                    else -> ""
                }
                val effectiveTruncated = if (usedLocalLonger) {
                    local?.optBoolean("textTruncated", false) == true
                } else {
                    parsed.textTruncated
                }
                val merged = parsed.copy(
                    reference = parsed.reference.ifBlank { localRef },
                    createdAt = parsed.createdAt.ifBlank { localCreatedAt },
                    textTruncated = effectiveTruncated
                )
                val finalItem = merged.copy(
                    text = bestText.ifBlank {
                        val tag = merged.displayRef()
                        if (tag.isNotBlank()) "排队等待中（$tag）" else "排队等待中"
                    }
                )
                val sig = toMessageSig(merged, local ?: srv, rawTextOverride = bestText)
                candidates.add(QueuedCandidate(finalItem, bestText, sig))
            }
        } else {
            // Local-only / Frame-1 hydration path (offline or before authoritative GET /messages returns)
            for (op in localPending) {
                val st = op.optString("status", "")
                val rState = op.optString("receiptState", "")
                if (!isQueuedWaitState(st, rState)) continue
                val rawTs = op.optLong("timestampMs", 0L)
                val createdMs = if (rawTs > 0L) rawTs else PocketModels.parseIsoMs(op.optString("createdAt", ""))
                if (!MessageReconcile.shouldRetainPendingAfterServerSync(st, rState, createdMs, nowMs)) continue
                val parsed = fromJson(op) ?: continue
                if (!seen.add(parsed.operationId)) continue
                val finalItem = parsed.copy(
                    text = parsed.text.ifBlank {
                        val tag = parsed.displayRef()
                        if (tag.isNotBlank()) "排队等待中（$tag）" else "排队等待中"
                    }
                )
                val sig = toMessageSig(parsed, op, rawTextOverride = parsed.text)
                candidates.add(QueuedCandidate(finalItem, parsed.text, sig))
            }
        }

        if (candidates.isEmpty()) return emptyList()
        val candidateSigs = candidates.map { it.sig }
        val out = ArrayList<QueuedOperationItem>(candidates.size)
        for ((idx, candidate) in candidates.withIndex()) {
            if (MessageReconcile.isPendingAlreadyCommitted(formalSigs, candidateSigs[idx], candidateSigs)) {
                continue
            }
            out.add(candidate.item)
        }
        return out
    }

    fun upsertQueuedItem(existing: List<QueuedOperationItem>, item: QueuedOperationItem): List<QueuedOperationItem> {
        val idx = existing.indexOfFirst { it.operationId == item.operationId }
        return if (idx >= 0) {
            existing.toMutableList().apply { this[idx] = item }
        } else {
            existing + item
        }
    }

    fun removeQueuedItem(existing: List<QueuedOperationItem>, operationId: String): List<QueuedOperationItem> {
        val clean = operationId.trim()
        if (clean.isEmpty()) return existing
        return existing.filterNot { it.operationId == clean }
    }

    /**
     * Prunes queued items represented by an incoming formal SSE user message (`formalSig`),
     * matching by `operationId`, `MessageReconcile.isPendingAlreadyCommitted` (including 600-char
     * truncated prefixes and duplicate-count safety), and a single FIFO head echo fallback for
     * ID-less live echoes whose wait time exceeded the short-text echo window.
     */
    fun pruneCommittedByFormalMessage(
        existing: List<QueuedOperationItem>,
        formalSig: MessageReconcile.MessageSig,
        allFormalSigs: List<MessageReconcile.MessageSig> = listOf(formalSig),
        allowFifoEchoFallback: Boolean = true
    ): List<QueuedOperationItem> {
        if (existing.isEmpty() || formalSig.isLocalOptimistic || formalSig.role != "user") return existing
        val effectiveFormals = when {
            allFormalSigs.isEmpty() -> listOf(formalSig)
            formalSig.id.isNotEmpty() && allFormalSigs.any { it.id == formalSig.id } -> allFormalSigs
            else -> allFormalSigs + formalSig
        }
        val queuedSigs = existing.map { toMessageSig(it) }
        val cleanOp = formalSig.operationId.trim()
        val kept = ArrayList<QueuedOperationItem>(existing.size)
        var removedCount = 0
        for ((idx, item) in existing.withIndex()) {
            val matchedByOpId = cleanOp.isNotEmpty() && item.operationId == cleanOp
            val matchedByReconcile = !matchedByOpId &&
                MessageReconcile.isPendingAlreadyCommitted(effectiveFormals, queuedSigs[idx], queuedSigs)
            if (matchedByOpId || matchedByReconcile) {
                removedCount++
            } else {
                kept.add(item)
            }
        }
        if (removedCount > 0 || !allowFifoEchoFallback || cleanOp.isNotEmpty()) {
            return kept
        }
        // Single FIFO head match for a freshly arrived ID-less SSE user echo (e.g., waited >30s in queue).
        val headIdx = existing.indices.firstOrNull { idx ->
            val qSig = queuedSigs[idx]
            MessageReconcile.referencesCompatible(qSig, formalSig) &&
                (qSig.timestampMs <= 0L || formalSig.timestampMs <= 0L || formalSig.timestampMs >= qSig.timestampMs - 5_000L) &&
                MessageReconcile.pendingTextMatchesFormal(qSig, formalSig)
        } ?: return existing
        return existing.filterIndexed { idx, _ -> idx != headIdx }
    }

    fun pruneCommittedUserMessage(
        existing: List<QueuedOperationItem>,
        incomingOperationId: String,
        incomingText: String
    ): List<QueuedOperationItem> {
        if (existing.isEmpty()) return existing
        val cleanOp = incomingOperationId.trim()
        val cleanText = PocketModels.cleanMessageText(incomingText).trim()
        val formalSig = MessageReconcile.MessageSig(
            id = "",
            operationId = cleanOp,
            role = "user",
            text = cleanText,
            attachmentIds = emptyList(),
            isLocalOptimistic = false
        )
        return pruneCommittedByFormalMessage(existing, formalSig, listOf(formalSig), allowFifoEchoFallback = true)
    }
}

private data class QueuedTrayColors(
    val warnAccent: Color,
    val promoteInk: Color,
    val dangerAccent: Color,
    val dangerInk: Color
)

private fun resolveQueuedTrayColors(tokens: AdaptiveSheetTokens, night: Boolean): QueuedTrayColors {
    val warnAccent = if (tokens.paper) JournalPaper.margin(night) else DreamColors.Warn
    val dangerAccent = if (tokens.paper) JournalPaper.margin(night) else DreamColors.Danger
    return QueuedTrayColors(
        warnAccent = warnAccent,
        promoteInk = if (!tokens.paper && night) Color(0xFF93C5FD) else tokens.accent,
        dangerAccent = dangerAccent,
        dangerInk = if (tokens.paper) dangerAccent else if (night) Color(0xFFFF8A92) else DreamColors.Danger
    )
}

/**
 * Dedicated composer-docked Queued Messages tray (Antigravity Desktop style) for ISS-037 & ISS-091.
 * Renders cleanly in BOTH Paper Journal and Liquid Glass (Day/Night) with zero GlassProbe hits in Paper mode.
 */
@Composable
internal fun QueuedMessagesTray(
    items: List<QueuedOperationItem>,
    canCancelQueued: Boolean,
    supportsSteer: Boolean = false,
    busyOperations: Map<String, String> = emptyMap(),
    writable: Boolean,
    online: Boolean,
    night: Boolean,
    palette: String,
    onPromoteQueued: (QueuedOperationItem) -> Unit = {},
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit = {},
    onPollReceipt: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return
    val tokens = rememberAdaptiveSheetTokens(night = night, palette = palette)
    val paper = tokens.paper
    val trayColors = resolveQueuedTrayColors(tokens, night)
    var expanded by remember { mutableStateOf(true) }
    var expandedItemId by remember { mutableStateOf<String?>(null) }
    var showFullSheet by remember { mutableStateOf(false) }

    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val ruleColor = tokens.edge
    val primaryAccent = tokens.accent
    val (warnAccent, promoteInk, dangerAccent, dangerInk) = trayColors

    val cardMod = if (paper) {
        modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .journalCard(night = night, cornerRadius = 6.dp, note = true, accentEdge = warnAccent, stackedShadow = false)
    } else {
        val trayShape = ContinuousRoundedRectangle(18.dp)
        modifier
            .fillMaxWidth()
            .padding(bottom = 6.dp)
            .liquidGlassTier(
                tier = GlassMaterialTier.FLOATING_ISLAND,
                shape = trayShape,
                night = night,
                palette = palette,
                tint = DreamColors.Warn,
                surfaceCore = resolveComposerFloatingSurfaceCore(night, palette, DreamColors.Warn),
                elevation = if (night) 7.dp else 6.dp
            )
            .composerTopSpecularRim(trayShape, night, DreamColors.Warn)
    }

    Column(modifier = cardMod) {
        val headerDesc = stringResource(R.string.chat_queue_header_desc, items.size)
        val fullscreenDesc = stringResource(R.string.chat_queue_fullscreen_desc)
        val checkReceiptDesc = stringResource(R.string.chat_queue_check_receipt_desc)
        val promoteDesc = stringResource(R.string.chat_queue_promote_desc)
        val editDesc = stringResource(R.string.chat_queue_edit_desc)
        val cancelDesc = stringResource(R.string.chat_queue_cancel_desc)
        // Collapsible Tray Header
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = headerDesc }
                .clickable { expanded = !expanded }
                .padding(horizontal = 10.dp, vertical = 6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(warnAccent)
            )
            Text(
                text = stringResource(R.string.chat_queue_title),
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = inkMain
            )
            Box(
                modifier = Modifier
                    .clip(if (paper) RoundedCornerShape(3.dp) else ContinuousCapsule)
                    .background(warnAccent.copy(alpha = if (night) 0.24f else 0.14f))
                    .padding(horizontal = 5.5.dp, vertical = 1.dp)
            ) {
                Text(
                    text = items.size.toString(),
                    fontSize = 10.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    color = warnAccent
                )
            }
            Text(
                text = stringResource(R.string.chat_queue_auto_send_hint),
                fontSize = 10.5.sp,
                color = inkSub,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(26.dp)
                    .clip(if (paper) RoundedCornerShape(4.dp) else CircleShape)
                    .background(warnAccent.copy(alpha = if (night) 0.22f else 0.13f))
                    .semantics { contentDescription = fullscreenDesc }
                    .clickable(role = Role.Button) { showFullSheet = true }
            ) {
                QueuedFullscreenIcon(tint = warnAccent)
            }
            Text(
                text = if (expanded) "▾" else "▸",
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                color = inkSub
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn() + expandVertically(),
            exit = fadeOut() + shrinkVertically()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 192.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                items.forEach { item ->
                    HorizontalDivider(
                        thickness = 0.6.dp,
                        color = ruleColor.copy(alpha = if (paper) 0.80f else 0.68f),
                        modifier = Modifier.padding(horizontal = 10.dp)
                    )
                    val isItemExpanded = expandedItemId == item.operationId
                    val ref = item.displayRef()
                    val availability = QueuedOperationsLogic.resolveItemActions(
                        item = item,
                        canCancelQueued = canCancelQueued,
                        supportsSteer = supportsSteer,
                        writable = writable,
                        online = online
                    )
                    val busyAction = busyOperations[item.operationId]
                    val isBusy = busyAction != null

                    Column(
                        verticalArrangement = Arrangement.spacedBy(5.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                expandedItemId = if (isItemExpanded) null else item.operationId
                            }
                            .padding(horizontal = 10.dp, vertical = 7.5.dp)
                    ) {
                        // Top metadata row: monospace ref + concise wait status, clean whitespace on right
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (ref.isNotBlank()) {
                                Text(
                                    text = ref,
                                    fontSize = 10.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = warnAccent,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                            Text(
                                text = item.localizedWaitReasonLabel(),
                                fontSize = 10.sp,
                                fontFamily = if (paper) FontFamily.Monospace else FontFamily.Default,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (isItemExpanded && online && !availability.showPollReceipt) {
                                Text(
                                    text = stringResource(R.string.chat_queue_action_verify),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = inkSub.copy(alpha = 0.78f),
                                    modifier = Modifier
                                        .clip(if (paper) RoundedCornerShape(3.dp) else ContinuousCapsule)
                                        .semantics { contentDescription = checkReceiptDesc }
                                        .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                                        .padding(horizontal = 4.dp, vertical = 1.dp)
                                )
                            }
                        }

                        // Full-width message body (2 lines default, tap to expand up to 12 lines)
                        Text(
                            text = item.text.ifBlank { stringResource(R.string.chat_queue_waiting_ellipsis) },
                            fontSize = 12.5.sp,
                            lineHeight = 17.5.sp,
                            color = inkMain,
                            maxLines = if (isItemExpanded) 12 else 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )

                        // Bottom compact action strip (active only when writable && online, or fallback verify)
                        if (availability.hasPrimaryActions) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 1.dp)
                            ) {
                                if (availability.canPromote) {
                                    val activePromote = busyAction == "promote"
                                    val promoteMod = if (paper) {
                                        Modifier
                                            .alpha(if (isBusy && !activePromote) 0.45f else 1f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .journalStamp(night = night, tint = primaryAccent, selected = true, cornerRadius = 4.dp)
                                            .semantics { contentDescription = promoteDesc }
                                            .clickable(enabled = !isBusy) { onPromoteQueued(item) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    } else {
                                        Modifier
                                            .alpha(if (isBusy && !activePromote) 0.45f else 1f)
                                            .clip(ContinuousCapsule)
                                            .background(primaryAccent.copy(alpha = if (night) 0.28f else 0.15f))
                                            .border(0.8.dp, primaryAccent.copy(alpha = if (night) 0.58f else 0.44f), ContinuousCapsule)
                                            .semantics { contentDescription = promoteDesc }
                                            .clickable(enabled = !isBusy) { onPromoteQueued(item) }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    }
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.5.dp),
                                        modifier = promoteMod
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Send,
                                            contentDescription = null,
                                            tint = promoteInk,
                                            modifier = Modifier.size(11.dp)
                                        )
                                        Text(
                                            text = stringResource(if (activePromote) R.string.chat_queue_sending else R.string.chat_queue_send_now),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = promoteInk,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }

                                if (availability.canEdit) {
                                    val activeEdit = busyAction == "edit"
                                    val editMod = if (paper) {
                                        Modifier
                                            .alpha(if (isBusy && !activeEdit) 0.45f else 1f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .journalIconButton(night = night, cornerRadius = 4.dp)
                                            .semantics { contentDescription = editDesc }
                                            .clickable(enabled = !isBusy) { onEditQueued(item) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    } else {
                                        Modifier
                                            .alpha(if (isBusy && !activeEdit) 0.45f else 1f)
                                            .clip(ContinuousCapsule)
                                            .background(if (night) Color.White.copy(alpha = 0.085f) else Color.White.copy(alpha = 0.68f))
                                            .border(
                                                0.75.dp,
                                                if (night) Color.White.copy(alpha = 0.18f) else Color.Black.copy(alpha = 0.10f),
                                                ContinuousCapsule
                                            )
                                            .semantics { contentDescription = editDesc }
                                            .clickable(enabled = !isBusy) { onEditQueued(item) }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    }
                                    Box(modifier = editMod) {
                                        Text(
                                            text = stringResource(if (activeEdit) R.string.chat_queue_recalling else R.string.chat_queue_action_recall_edit),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = inkMain.copy(alpha = if (night) 0.90f else 0.86f),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }

                                if (availability.canCancel) {
                                    val activeCancel = busyAction == "cancel"
                                    val cancelMod = if (paper) {
                                        Modifier
                                            .alpha(if (isBusy && !activeCancel) 0.45f else 1f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(dangerAccent.copy(alpha = if (night) 0.16f else 0.08f))
                                            .border(0.85.dp, dangerAccent.copy(alpha = if (night) 0.50f else 0.42f), RoundedCornerShape(4.dp))
                                            .semantics { contentDescription = cancelDesc }
                                            .clickable(enabled = !isBusy) { onCancelQueuedOnly(item) }
                                            .padding(horizontal = 8.dp, vertical = 4.dp)
                                    } else {
                                        Modifier
                                            .alpha(if (isBusy && !activeCancel) 0.45f else 1f)
                                            .clip(ContinuousCapsule)
                                            .background(DreamColors.Danger.copy(alpha = if (night) 0.16f else 0.09f))
                                            .border(0.75.dp, DreamColors.Danger.copy(alpha = if (night) 0.42f else 0.34f), ContinuousCapsule)
                                            .semantics { contentDescription = cancelDesc }
                                            .clickable(enabled = !isBusy) { onCancelQueuedOnly(item) }
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    }
                                    Box(modifier = cancelMod) {
                                        Text(
                                            text = stringResource(if (activeCancel) R.string.chat_queue_cancelling else R.string.chat_queue_action_cancel),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = dangerInk,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }

                                if (availability.showPollReceipt) {
                                    val pollMod = if (paper) {
                                        Modifier
                                            .alpha(if (isBusy) 0.45f else 1f)
                                            .clip(RoundedCornerShape(4.dp))
                                            .journalIconButton(night = night, cornerRadius = 4.dp)
                                            .semantics { contentDescription = checkReceiptDesc }
                                            .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                                            .padding(horizontal = 7.5.dp, vertical = 4.dp)
                                    } else {
                                        Modifier
                                            .alpha(if (isBusy) 0.45f else 1f)
                                            .clip(ContinuousCapsule)
                                            .background(if (night) Color.White.copy(alpha = 0.08f) else Color.White.copy(alpha = 0.56f))
                                            .border(
                                                0.7.dp,
                                                if (night) Color.White.copy(alpha = 0.16f) else Color.Black.copy(alpha = 0.08f),
                                                ContinuousCapsule
                                            )
                                            .semantics { contentDescription = checkReceiptDesc }
                                            .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                                            .padding(horizontal = 8.5.dp, vertical = 4.dp)
                                    }
                                    Box(modifier = pollMod) {
                                        Text(
                                            text = stringResource(R.string.chat_queue_action_verify),
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = inkSub,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFullSheet) {
        QueuedMessagesFullSheet(
            items = items,
            canCancelQueued = canCancelQueued,
            supportsSteer = supportsSteer,
            busyOperations = busyOperations,
            writable = writable,
            online = online,
            night = night,
            palette = palette,
            tokens = tokens,
            trayColors = trayColors,
            onPromoteQueued = onPromoteQueued,
            onEditQueued = { item ->
                showFullSheet = false
                onEditQueued(item)
            },
            onCancelQueuedOnly = onCancelQueuedOnly,
            onPollReceipt = onPollReceipt,
            onDismiss = { showFullSheet = false }
        )
    }
}

@Composable
private fun QueuedFullscreenIcon(tint: Color) {
    Canvas(Modifier.size(12.5.dp)) {
        val sw = 1.5.dp.toPx()
        val w = size.width
        val h = size.height
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        val topRight = Path().apply {
            moveTo(w * 0.56f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.16f)
            lineTo(w * 0.84f, h * 0.44f)
        }
        val bottomLeft = Path().apply {
            moveTo(w * 0.44f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.84f)
            lineTo(w * 0.16f, h * 0.56f)
        }
        drawPath(topRight, color = tint, style = stroke)
        drawPath(bottomLeft, color = tint, style = stroke)
    }
}

@Composable
private fun QueuedMessagesFullSheet(
    items: List<QueuedOperationItem>,
    canCancelQueued: Boolean,
    supportsSteer: Boolean,
    busyOperations: Map<String, String>,
    writable: Boolean,
    online: Boolean,
    night: Boolean,
    palette: String,
    tokens: AdaptiveSheetTokens,
    trayColors: QueuedTrayColors,
    onPromoteQueued: (QueuedOperationItem) -> Unit,
    onEditQueued: (QueuedOperationItem) -> Unit,
    onCancelQueuedOnly: (QueuedOperationItem) -> Unit,
    onPollReceipt: (String) -> Unit,
    onDismiss: () -> Unit
) {
    LaunchedEffect(items.isEmpty()) {
        if (items.isEmpty()) onDismiss()
    }
    val paper = tokens.paper
    val clipboard = LocalClipboardManager.current
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val ruleColor = tokens.edge
    val primaryAccent = tokens.accent
    val (warnAccent, promoteInk, dangerAccent, dangerInk) = trayColors
    val cardBg = if (paper) tokens.cardBg else DreamColors.frostedSheetTop(night, palette).copy(alpha = if (night) 0.88f else 0.96f)
    val sheetBg = if (paper) Color.Unspecified else DreamColors.frostedSheetTop(night, palette).copy(alpha = if (night) 0.96f else 0.985f)

    var copiedId by remember { mutableStateOf<String?>(null) }
    var confirmClearAll by remember { mutableStateOf(false) }
    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1_100L)
            copiedId = null
        }
    }

    val cancelableItems = remember(items, canCancelQueued, supportsSteer, writable, online, busyOperations) {
        items.filter { item ->
            busyOperations[item.operationId] == null &&
                QueuedOperationsLogic.resolveItemActions(
                    item = item,
                    canCancelQueued = canCancelQueued,
                    supportsSteer = supportsSteer,
                    writable = writable,
                    online = online
                ).canCancel
        }
    }

    AdaptiveThemeBottomSheet(
        onDismissRequest = onDismiss,
        night = night,
        palette = palette,
        cornerRadius = if (paper) 12.dp else 26.dp,
        peekFraction = 0.92f,
        fullBleedTop = true,
        glassContainerColor = sheetBg
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(warnAccent)
                )
                Text(
                    text = stringResource(R.string.chat_queue_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = inkMain
                )
                Box(
                    modifier = Modifier
                        .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                        .background(warnAccent.copy(alpha = if (night) 0.24f else 0.14f))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = items.size.toString(),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = warnAccent
                    )
                }
                Spacer(Modifier.weight(1f))
                if (cancelableItems.size >= 2 && !confirmClearAll) {
                    val cancelAllDesc = stringResource(R.string.chat_queue_cancel_all_desc)
                    Box(
                        modifier = Modifier
                            .clip(if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                            .background(dangerAccent.copy(alpha = if (night) 0.18f else 0.10f))
                            .border(0.8.dp, dangerAccent.copy(alpha = if (night) 0.48f else 0.36f), if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule)
                            .semantics { contentDescription = cancelAllDesc }
                            .clickable { confirmClearAll = true }
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.chat_queue_cancel_all),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = dangerInk
                        )
                    }
                }
                AdaptiveSheetCloseButton(night = night, inkMain = inkMain, onClick = onDismiss)
            }

            if (confirmClearAll && cancelableItems.isNotEmpty()) {
                val barShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(14.dp)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(barShape)
                        .background(dangerAccent.copy(alpha = if (night) 0.18f else 0.09f))
                        .border(0.8.dp, dangerAccent.copy(alpha = 0.42f), barShape)
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.chat_queue_cancel_all_confirm_prompt, cancelableItems.size),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = stringResource(R.string.common_cancel),
                        fontSize = 12.sp,
                        color = inkSub,
                        modifier = Modifier
                            .clickable { confirmClearAll = false }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                    Text(
                        text = stringResource(R.string.chat_queue_confirm_cancel),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        color = dangerInk,
                        modifier = Modifier
                            .clickable {
                                confirmClearAll = false
                                cancelableItems.forEach(onCancelQueuedOnly)
                            }
                            .padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }

            Text(
                text = stringResource(R.string.chat_queue_sheet_subtitle),
                fontSize = 12.sp,
                color = inkSub
            )

            LazyColumn(
                modifier = Modifier.weight(1f).fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 18.dp)
            ) {
                items(items, key = { it.operationId }) { item ->
                    val ref = item.displayRef()
                    val availability = QueuedOperationsLogic.resolveItemActions(
                        item = item,
                        canCancelQueued = canCancelQueued,
                        supportsSteer = supportsSteer,
                        writable = writable,
                        online = online
                    )
                    val busyAction = busyOperations[item.operationId]
                    val isBusy = busyAction != null
                    val itemShape = if (paper) RoundedCornerShape(6.dp) else ContinuousRoundedRectangle(16.dp)
                    val itemMod = if (paper) {
                        Modifier
                            .fillMaxWidth()
                            .journalCard(night = night, cornerRadius = 6.dp, note = true, accentEdge = warnAccent, stackedShadow = false)
                            .padding(12.dp)
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .clip(itemShape)
                            .background(cardBg, itemShape)
                            .border(0.8.dp, ruleColor.copy(alpha = 0.72f), itemShape)
                            .padding(12.dp)
                    }

                    Column(
                        modifier = itemMod,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            if (ref.isNotBlank()) {
                                Text(
                                    text = ref,
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                    color = warnAccent
                                )
                            }
                            Text(
                                text = item.localizedWaitReasonLabel(),
                                fontSize = 11.sp,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (item.text.isNotBlank()) {
                                Text(
                                    text = stringResource(if (copiedId == item.operationId) R.string.common_copied else R.string.common_copy),
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = primaryAccent,
                                    modifier = Modifier
                                        .clickable {
                                            runCatching {
                                                clipboard.setText(AnnotatedString(item.text))
                                                copiedId = item.operationId
                                            }
                                        }
                                        .padding(horizontal = 4.dp, vertical = 2.dp)
                                )
                            }
                        }

                        Text(
                            text = item.text.ifBlank { stringResource(R.string.chat_queue_waiting_ellipsis) },
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = inkMain,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (item.textTruncated) {
                            Text(
                                text = stringResource(R.string.chat_queue_truncated_preview),
                                fontSize = 11.sp,
                                color = inkSub
                            )
                        }

                        if (availability.hasPrimaryActions) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                if (availability.canPromote) {
                                    val activePromote = busyAction == "promote"
                                    val pillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .alpha(if (isBusy && !activePromote) 0.45f else 1f)
                                            .clip(pillShape)
                                            .background(primaryAccent.copy(alpha = if (night) 0.28f else 0.14f))
                                            .border(0.8.dp, primaryAccent.copy(alpha = if (night) 0.56f else 0.42f), pillShape)
                                            .clickable(enabled = !isBusy) { onPromoteQueued(item) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.Send,
                                            contentDescription = null,
                                            tint = promoteInk,
                                            modifier = Modifier.size(12.dp)
                                        )
                                        Text(
                                            text = stringResource(if (activePromote) R.string.chat_queue_sending else R.string.chat_queue_send_now),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = promoteInk
                                        )
                                    }
                                }
                                if (availability.canEdit) {
                                    val activeEdit = busyAction == "edit"
                                    val pillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                                    Box(
                                        modifier = Modifier
                                            .alpha(if (isBusy && !activeEdit) 0.45f else 1f)
                                            .clip(pillShape)
                                            .background(if (paper) tokens.insetBg else if (night) Color.White.copy(alpha = 0.09f) else Color.White.copy(alpha = 0.78f))
                                            .border(0.75.dp, ruleColor, pillShape)
                                            .clickable(enabled = !isBusy) { onEditQueued(item) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(if (activeEdit) R.string.chat_queue_recalling else R.string.chat_queue_action_recall_edit),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = inkMain
                                        )
                                    }
                                }
                                if (availability.canCancel) {
                                    val activeCancel = busyAction == "cancel"
                                    val pillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                                    Box(
                                        modifier = Modifier
                                            .alpha(if (isBusy && !activeCancel) 0.45f else 1f)
                                            .clip(pillShape)
                                            .background(dangerAccent.copy(alpha = if (night) 0.16f else 0.09f))
                                            .border(0.75.dp, dangerAccent.copy(alpha = 0.40f), pillShape)
                                            .clickable(enabled = !isBusy) { onCancelQueuedOnly(item) }
                                            .padding(horizontal = 10.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(if (activeCancel) R.string.chat_queue_cancelling else R.string.chat_queue_action_cancel),
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = dangerInk
                                        )
                                    }
                                }
                                if (availability.showPollReceipt || online) {
                                    val pillShape = if (paper) RoundedCornerShape(4.dp) else ContinuousCapsule
                                    Box(
                                        modifier = Modifier
                                            .alpha(if (isBusy) 0.45f else 1f)
                                            .clip(pillShape)
                                            .clickable(enabled = !isBusy) { onPollReceipt(item.operationId) }
                                            .padding(horizontal = 6.dp, vertical = 5.dp)
                                    ) {
                                        Text(
                                            text = stringResource(R.string.chat_queue_action_verify),
                                            fontSize = 11.sp,
                                            color = inkSub
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
