package com.lumi.agentpocket

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Pure FridgeLedger command payload builder (JVM-unit-testable without Android Context).
 */
internal object FridgePayloadBuilder {
    fun buildCommandPayload(
        kind: String,
        item: JSONObject?,
        draft: AgentPocketViewModel.FridgeEntryDraft
    ): JSONObject {
        val plan = kind == "wish_add" || kind == "wish_edit"
        val isAdjust = kind == "adjust"
        val isDiscard = kind == "discard"
        val isDeltaOut = kind == "consume" || isDiscard
        val isApprox = !plan && !isDeltaOut && draft.quantityMode == "approx"
        val rawQty = draft.quantity.trim()
        val num: BigDecimal? = when {
            rawQty.isNotEmpty() -> BigDecimal(rawQty)
            isDiscard && item != null -> runCatching { BigDecimal(PocketStore.fact(item, "quantity")) }
                .getOrNull()?.takeIf { it.signum() > 0 }
                ?: throw IllegalArgumentException("当前余量为零，无法丢弃")
            plan || isApprox || isAdjust -> null
            else -> throw IllegalArgumentException("请填写数量")
        }
        if (isDeltaOut && (num == null || num.signum() <= 0)) {
            throw IllegalArgumentException(if (isDiscard) "丢弃数量需要大于 0" else "消耗数量需要大于 0")
        }
        val cleanName = draft.name.trim()
        if (cleanName.isEmpty() && (item == null || isAdjust || plan)) {
            throw IllegalArgumentException("请填写食材名称")
        }
        val cleanUnit = draft.unit.trim()
        val cleanLoc = draft.location.trim()
        val d = JSONObject()
        if (cleanName.isNotEmpty()) d.put("name", cleanName)
        if (num != null) {
            d.put("quantity", PocketStore.qty(num))
        } else if (plan) {
            d.put("quantity", JSONObject.NULL)
        }
        if (cleanUnit.isNotEmpty()) {
            d.put("unit", cleanUnit)
        } else if (plan) {
            d.put("unit", JSONObject.NULL)
        } else if (isApprox && item == null) {
            d.put("unit", "份")
        }
        if (cleanLoc.isNotEmpty() && cleanLoc != "位置待定") {
            d.put("location", cleanLoc)
        } else if (plan) {
            d.put("location", JSONObject.NULL)
        }
        d.put("note", draft.note.trim())

        if (!plan && kind in listOf("adjust", "purchase", "fulfill")) {
            d.put("quantity_mode", if (isApprox) "approx" else "exact")
            d.put("quantity_label", if (isApprox) draft.quantityLabel.trim() else "")
            d.put("pack_spec", draft.packSpec.trim())
            d.put("category", draft.category.trim())
            d.put("color", draft.color.trim().lowercase(Locale.ROOT))
            d.put("tags", JSONArray(draft.tags.map { it.trim() }.filter { it.isNotEmpty() }.distinct()))
            d.put("aliases", JSONArray(draft.aliases.map { it.trim() }.filter { it.isNotEmpty() }.distinct()))
        }
        if (kind == "fulfill" && PocketStore.fact(item, "quantity").isEmpty()) {
            d.put("complete_wish", true)
        }
        return d
    }
}

/**
 * Domain controller for FridgeLedger state, offline queue mutations, and remote sync.
 */
internal class FridgeController(
    private val appContext: Context,
    private val store: PocketStore,
    private val scope: CoroutineScope,
    private val state: MutableStateFlow<AgentPocketUiState>,
    private val showToast: (String) -> Unit
) {
    fun openSheet() {
        state.update { it.copy(fridgeSheetOpen = true) }
        refreshLocal()
        sync()
    }

    fun closeSheet() {
        state.update { it.copy(fridgeSheetOpen = false) }
    }

    fun setSubTab(t: String) {
        state.update { it.copy(fridgeSubTab = t, fridgeFilter = "", fridgeQuery = "") }
        refreshLocal()
    }

    fun setFilter(f: String) {
        state.update { it.copy(fridgeFilter = f) }
    }

    fun setQuery(q: String) {
        state.update { it.copy(fridgeQuery = q) }
    }

    fun refreshLocal() {
        try {
            val view = store.fridgeView()
            val caps = store.get("fridge_capabilities", "").takeIf { it.isNotBlank() }?.let {
                runCatching { JSONObject(it) }.getOrNull()
            }
            val queue = store.fridgeQueue()
            val synced = store.get("fridge_last_sync", "0").toLongOrNull() ?: 0L
            val whenStr = if (synced == 0L) "尚未同步" else "同步于 ${SimpleDateFormat("M/d HH:mm", Locale.CHINA).format(Date(synced))}"
            val tail = if (queue.isEmpty()) "" else " · 待同步 ${queue.size} 项"
            state.update {
                it.copy(
                    fridgeView = view,
                    fridgeCapabilities = caps,
                    fridgeQueueCount = queue.size,
                    fridgeStatus = whenStr + tail
                )
            }
        } catch (_: Exception) {
        }
    }

    fun sync() {
        if (state.value.fridgeSyncing) return
        state.update { it.copy(fridgeSyncing = true, fridgeStatus = "正在同步小冰箱…") }
        scope.launch(Dispatchers.IO) {
            try {
                val conflicts = FridgeSyncClient.syncFridge(appContext)
                refreshLocal()
                state.update {
                    it.copy(
                        fridgeSyncing = false,
                        fridgeStatus = if (conflicts) "存在冲突记录" else it.fridgeStatus
                    )
                }
            } catch (e: Exception) {
                refreshLocal()
                val msg = e.message.orEmpty()
                val cleanErr = if ("unexpected" in msg || "Unable to" in msg || "Failed to connect" in msg || "Socket" in msg) {
                    "本地缓存 · 离线模式"
                } else "本地缓存 · ${msg.ifBlank { "未连接" }}"
                state.update { it.copy(fridgeSyncing = false, fridgeStatus = cleanErr) }
            }
        }
    }

    fun enqueueEntry(kind: String, item: JSONObject?, draft: AgentPocketViewModel.FridgeEntryDraft) {
        try {
            val payload = FridgePayloadBuilder.buildCommandPayload(kind, item, draft)
            val id = item?.optString("id") ?: UUID.randomUUID().toString()
            val ver = item?.optInt("version", 0) ?: 0
            store.enqueueFridge(kind, id, ver, payload)
            refreshLocal()
            sync()
            showToast(
                when (kind) {
                    "discard" -> "已记录丢弃并同步"
                    "adjust" -> "已保存并同步"
                    else -> "已记录并同步"
                }
            )
        } catch (_: NumberFormatException) {
            showToast("数量格式有误，请输入数字")
        } catch (e: Exception) {
            showToast(e.message ?: "记录失败")
        }
    }

    fun removeWish(item: JSONObject) {
        try {
            store.enqueueFridge("wish_remove", item.getString("id"), item.optInt("version", 0), JSONObject().put("note", "移出待购"))
            refreshLocal()
            sync()
        } catch (e: Exception) {
            showToast(e.message ?: "移除失败")
        }
    }

    fun reverseEvent(event: JSONObject) {
        try {
            val items = store.fridgeView().optJSONArray("items")
            val item = PocketStore.find(items, event.optString("item_id"))
                ?: throw IllegalStateException("请先同步这项食材")
            val after = BigDecimal(item.getString("quantity")).subtract(BigDecimal(event.optString("delta", "0")))
            if (after.signum() < 0) throw IllegalStateException("撤回后余量将小于零")
            store.enqueueFridge(
                "reverse",
                item.getString("id"),
                item.optInt("version", 0),
                JSONObject().put("event_id", event.getString("id")).put("note", "撤回原记录")
            )
            refreshLocal()
            sync()
        } catch (e: Exception) {
            showToast(e.message ?: "撤回失败")
        }
    }
}
