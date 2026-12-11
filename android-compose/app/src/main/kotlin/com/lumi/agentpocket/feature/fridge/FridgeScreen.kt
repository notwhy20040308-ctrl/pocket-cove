package com.lumi.agentpocket

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.compose.ui.unit.Dp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
fun FridgeGlassScreen(
    state: AgentPocketUiState,
    onSync: () -> Unit,
    onSubTab: (String) -> Unit,
    onFilter: (String) -> Unit,
    onQuery: (String) -> Unit,
    onSubmitEntry: (kind: String, item: JSONObject?, draft: AgentPocketViewModel.FridgeEntryDraft) -> Unit,
    onRemoveWish: ((JSONObject) -> Unit)? = null,
    onReverseEvent: ((JSONObject) -> Unit)? = null,
    bottomNav: (@Composable (Modifier) -> Unit)? = null
) {
    val provider = LocalUiSurfaceProvider.current
    val tokens = rememberUiSkinTokens(night = state.nightMode, palette = state.themePalette)
    provider.ScreenBackdrop(
        tokens = tokens,
        captureContent = false,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            FridgeGlassContent(
                state = state,
                onSync = onSync,
                onSubTab = onSubTab,
                onFilter = onFilter,
                onQuery = onQuery,
                onSubmitEntry = onSubmitEntry,
                onRemoveWish = onRemoveWish,
                onReverseEvent = onReverseEvent,
                onClose = null,
                inSheet = false,
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .padding(bottom = if (bottomNav != null) 78.dp else 0.dp)
            )
            bottomNav?.invoke(Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
fun FridgeGlassContent(
    state: AgentPocketUiState,
    onSync: () -> Unit,
    onSubTab: (String) -> Unit,
    onFilter: (String) -> Unit,
    onQuery: (String) -> Unit,
    onSubmitEntry: (kind: String, item: JSONObject?, draft: AgentPocketViewModel.FridgeEntryDraft) -> Unit,
    onRemoveWish: ((JSONObject) -> Unit)? = null,
    onReverseEvent: ((JSONObject) -> Unit)? = null,
    onClose: (() -> Unit)? = null,
    inSheet: Boolean = true,
    modifier: Modifier = Modifier
) {
    var inspectedItem by remember { mutableStateOf<Pair<Boolean, JSONObject>?>(null) }
    var entryDialog by remember { mutableStateOf<Pair<String, JSONObject?>?>(null) }
    var searchOpen by remember { mutableStateOf(state.fridgeQuery.isNotBlank()) }
    var expandedEventId by remember { mutableStateOf<String?>(null) }

    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val night = tokens.night
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val divider = tokens.colors.divider
    val seal = tokens.colors.sealAccent

    LaunchedEffect(state.fridgeView) {
        val current = inspectedItem ?: return@LaunchedEffect
        val (isWish, oldObj) = current
        val id = oldObj.optString("id")
        if (id.isNotEmpty()) {
            val arr = state.fridgeView.optJSONArray(if (isWish) "wishes" else "items")
            val updated = PocketStore.find(arr, id)
            inspectedItem = if (updated != null) isWish to updated else null
        }
    }

    val allItems = remember(state.fridgeView) {
        val arr = state.fridgeView.optJSONArray("items")
        buildList {
            if (arr != null) {
                for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { add(it) }
            }
        }
    }
    val activeItemsCount = remember(allItems) { allItems.count { !isItemDepleted(it) } }
    val depletedCount = remember(allItems) { allItems.count { isItemDepleted(it) } }
    val unknownLocCount = remember(allItems) { allItems.count { !isItemDepleted(it) && it.optString("location") == "待确认" } }
    val wishesCount = remember(state.fridgeView) { state.fridgeView.optJSONArray("wishes")?.length() ?: 0 }

    val rows = remember(state.fridgeView, state.fridgeSubTab, state.fridgeFilter, state.fridgeQuery) {
        val arr = state.fridgeView.optJSONArray(state.fridgeSubTab)
        val out = mutableListOf<JSONObject>()
        if (arr != null) {
            val q = state.fridgeQuery.trim().lowercase()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val kindLbl = fridgeEventKindLabel(item.optString("kind"))
                val colorLabel = resolveFridgeColorSpec(item).label
                val hay = listOf(
                    item.optString("name"),
                    kindLbl,
                    colorLabel,
                    item.optString("note"),
                    item.optString("actor"),
                    item.optString("category"),
                    item.optString("location"),
                    item.optString("quantity_label"),
                    item.optString("pack_spec"),
                    jsonStringList(item, "aliases").joinToString(" "),
                    visibleFridgeTags(item).joinToString(" ")
                ).joinToString(" ").lowercase()
                if (q.isNotEmpty() && q !in hay) continue
                if (state.fridgeSubTab != "events") {
                    val zero = state.fridgeSubTab == "items" && isItemDepleted(item)
                    if (state.fridgeFilter == "已用完") {
                        if (!zero || state.fridgeSubTab != "items") continue
                    } else {
                        if (state.fridgeFilter.isNotBlank() && state.fridgeFilter != item.optString("location")) continue
                        if (state.fridgeSubTab == "items" && zero) continue
                    }
                }
                out.add(item)
            }
        }
        out
    }

    val groupedInventory = remember(rows, state.fridgeSubTab, state.fridgeFilter) {
        if (state.fridgeSubTab != "items") return@remember emptyList<Pair<String, List<JSONObject>>>()
        if (state.fridgeFilter.isNotBlank()) return@remember listOf("" to rows)
        val order = listOf("冷藏", "冷冻", "常温", "待确认")
        val buckets = linkedMapOf<String, MutableList<JSONObject>>()
        order.forEach { buckets[it] = mutableListOf() }
        rows.forEach { item ->
            val loc = PocketStore.fact(item, "location").ifBlank { "待确认" }
            buckets.getOrPut(loc) { mutableListOf() }.add(item)
        }
        buckets.entries.filter { it.value.isNotEmpty() }.map { it.key to it.value.toList() }
    }

    Column(
        modifier = modifier.padding(horizontal = 16.dp, vertical = if (inSheet) 2.dp else 10.dp)
    ) {
        // Minimalist Header
        Row(verticalAlignment = Alignment.CenterVertically) {
            PocketRoleTile(roleKey = "fridge", size = 34.dp, nightMode = night)
            Spacer(Modifier.width(9.dp))
            Column(modifier = Modifier.weight(1f)) {
                if (tokens.capabilities.showEditorialDoubleRules) {
                    Text(
                        text = "PANTRY LEDGER",
                        fontSize = 9.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.sp,
                        color = seal,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = when (state.fridgeSubTab) {
                            "wishes" -> "待购清单"
                            "events" -> "变更记录"
                            else -> "小冰箱"
                        },
                        fontSize = 18.sp,
                        fontFamily = tokens.typography.titleFont,
                        fontWeight = FontWeight.Bold,
                        color = inkMain,
                    )
                    if (state.fridgeSubTab == "items") {
                        Text(
                            text = "${activeItemsCount} 种",
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                        )
                    }
                }
                if (state.fridgeSyncing || state.fridgeQueueCount > 0 || "离线" in state.fridgeStatus || "冲突" in state.fridgeStatus) {
                    Text(
                        text = state.fridgeStatus,
                        fontSize = 11.sp,
                        fontFamily = tokens.typography.bodyFont,
                        color = if ("冲突" in state.fridgeStatus) tokens.colors.warn else inkSub,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            val searchBtnMod = with(provider) {
                Modifier
                    .size(34.dp)
                    .clip(tokens.shapes.control)
                    .toolbarButtonSurface(tokens = tokens, active = searchOpen)
                    .clickable {
                        if (searchOpen) {
                            searchOpen = false
                            if (state.fridgeQuery.isNotEmpty()) onQuery("")
                        } else {
                            searchOpen = true
                        }
                    }
            }
            Box(modifier = searchBtnMod, contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = "搜索食材",
                    tint = when {
                        !searchOpen -> inkMain
                        tokens.capabilities.floatingChrome -> tokens.colors.onAccent
                        else -> accent
                    },
                    modifier = Modifier.size(17.dp),
                )
            }
            Spacer(Modifier.width(7.dp))
            val syncBtnMod = with(provider) {
                Modifier
                    .size(34.dp)
                    .clip(tokens.shapes.control)
                    .toolbarButtonSurface(tokens = tokens, active = false)
                    .clickable(onClick = onSync)
            }
            Box(modifier = syncBtnMod, contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "同步小冰箱",
                    tint = inkMain,
                    modifier = Modifier.size(17.dp),
                )
            }
            if (onClose != null) {
                Spacer(Modifier.width(7.dp))
                val closeBtnMod = with(provider) {
                    Modifier
                        .size(34.dp)
                        .clip(tokens.shapes.control)
                        .toolbarButtonSurface(tokens = tokens, active = false)
                        .semantics { contentDescription = "关闭小冰箱" }
                        .clickable(onClick = onClose)
                }
                Box(modifier = closeBtnMod, contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "关闭小冰箱",
                        tint = inkMain,
                        modifier = Modifier.size(17.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // Unified skin-agnostic Segmented Tabs
        val subTabs = listOf(
            "items" to "库存",
            "wishes" to if (wishesCount > 0) "待购 $wishesCount" else "待购",
            "events" to "记录"
        )
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(tokens.shapes.chip)
                    .background(tokens.colors.insetBg)
                    .border(0.85.dp, divider, tokens.shapes.chip)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                subTabs.forEach { (k, label) ->
                    val active = state.fridgeSubTab == k
                    val tabTint = if (k == "wishes") seal else accent
                    val tabMod = Modifier
                        .weight(1f)
                        .let { base ->
                            if (active) {
                                with(provider) {
                                    base.controlPillSurface(
                                        tokens = tokens,
                                        shape = tokens.shapes.chip,
                                        active = true,
                                        tint = tabTint,
                                    )
                                }
                            } else {
                                base.clip(tokens.shapes.chip)
                            }
                        }
                        .clickable { onSubTab(k) }
                        .padding(vertical = 7.dp)
                    Box(modifier = tabMod, contentAlignment = Alignment.Center) {
                        Text(
                            text = label,
                            fontSize = 12.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) inkMain else inkSub,
                        )
                    }
                }
            }
            if (tokens.capabilities.showEditorialDoubleRules) {
                Spacer(Modifier.height(6.dp))
                provider.ChromeDivider(tokens)
            }
        }

        AnimatedVisibility(visible = searchOpen) {
            OutlinedTextField(
                value = state.fridgeQuery,
                onValueChange = onQuery,
                singleLine = true,
                placeholder = {
                    Text(
                        text = "搜食材、别名、分类、标签或备注…",
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.bodyFont,
                        color = inkSub,
                    )
                },
                trailingIcon = if (state.fridgeQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { onQuery("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清空搜索",
                                tint = inkSub,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                } else null,
                shape = tokens.shapes.input,
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = tokens.colors.cardBg,
                    unfocusedContainerColor = tokens.colors.insetBg,
                    focusedBorderColor = accent.copy(alpha = 0.85f),
                    unfocusedBorderColor = divider,
                    focusedTextColor = inkMain,
                    unfocusedTextColor = inkMain,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp),
            )
        }

        if (state.fridgeSubTab != "events") {
            Spacer(Modifier.height(8.dp))
            val filters = buildList {
                add("全部")
                add("冷藏")
                add("冷冻")
                add("常温")
                if (unknownLocCount > 0 || state.fridgeFilter == "待确认") add("待确认")
                if (state.fridgeSubTab == "items" && (depletedCount > 0 || state.fridgeFilter == "已用完")) add("已用完")
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                items(filters) { f ->
                    val active = (f == "全部" && state.fridgeFilter.isEmpty()) || f == state.fridgeFilter
                    val chipMod = with(provider) {
                        Modifier
                            .clip(tokens.shapes.chip)
                            .chipSurface(tokens = tokens, tint = accent, selected = active)
                            .clickable { onFilter(if (f == "全部") "" else f) }
                            .padding(horizontal = 12.dp, vertical = 5.5.dp)
                    }
                    Box(modifier = chipMod) {
                        Text(
                            text = f,
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                            color = if (active) accent.fridgeReadableOnTint(tokens) else inkMain,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(9.dp))

        LazyColumn(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (rows.isEmpty()) {
                item("empty") {
                    val emptyMod = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .groupedContainerSurface(tokens = tokens, cornerDp = Dp.Unspecified)
                    }
                    Box(modifier = emptyMod) {
                        Text(
                            text = when (state.fridgeSubTab) {
                                "wishes" -> "待购清单空空的，点下方添加。"
                                "events" -> "暂无变更记录。"
                                else -> "这里目前空空的，点下方记一笔。"
                            },
                            fontSize = 13.sp,
                            fontFamily = tokens.typography.bodyFont,
                            color = inkSub,
                            modifier = Modifier.padding(18.dp),
                        )
                    }
                }
            } else if (state.fridgeSubTab == "items") {
                groupedInventory.forEach { (zoneName, zoneItems) ->
                    if (zoneName.isNotEmpty()) {
                        item(key = "hdr_$zoneName") {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp, bottom = 1.dp, start = 2.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(fridgeZoneDotColor(zoneName, night, warnColor = tokens.colors.warn)),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = zoneName,
                                    fontSize = 12.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = inkSub,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "${zoneItems.size}",
                                    fontSize = 11.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    color = inkSub.copy(alpha = 0.72f),
                                )
                            }
                        }
                    }
                    val pairs = zoneItems.chunked(2)
                    items(
                        items = pairs,
                        key = { pair -> "row_" + pair.joinToString("_") { it.optString("id") } },
                    ) { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            pair.forEach { item ->
                                FridgeIngredientTile(
                                    item = item,
                                    showZoneTag = state.fridgeFilter == "已用完",
                                    onClick = { inspectedItem = false to item },
                                    modifier = Modifier.weight(1f),
                                    tokens = tokens,
                                    provider = provider,
                                )
                            }
                            if (pair.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            } else if (state.fridgeSubTab == "wishes") {
                items(rows, key = { it.optString("id").ifBlank { it.hashCode().toString() } }) { item ->
                    val (qtyText, _) = formatFridgeQuantityDisplay(item, isWish = true)
                    val loc = PocketStore.fact(item, "location")
                    val hasNote = PocketStore.fact(item, "note").isNotBlank()
                    val stripeCol = resolveFridgeColorSpec(item).resolve(night)
                    val wishCardMod = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .cardSurface(
                                tokens = tokens,
                                elevated = false,
                                accentEdge = stripeCol,
                            )
                            .clickable { inspectedItem = true to item }
                    }
                    Box(modifier = wishCardMod) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Min)
                                .padding(horizontal = 11.dp, vertical = 10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(3.5.dp)
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(stripeCol),
                            )
                            Spacer(Modifier.width(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.optString("name"),
                                    fontSize = 14.5.sp,
                                    fontFamily = tokens.typography.titleFont,
                                    fontWeight = FontWeight.Bold,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val sub = buildList {
                                    if (qtyText != "待定") add(qtyText)
                                    if (loc.isNotEmpty()) add(loc)
                                    if (hasNote) add("有备注")
                                }.joinToString(" · ")
                                if (sub.isNotEmpty()) {
                                    Text(
                                        text = sub,
                                        fontSize = 11.5.sp,
                                        fontFamily = tokens.typography.bodyFont,
                                        color = inkSub,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            val fulfillBtnMod = with(provider) {
                                Modifier
                                    .controlPillSurface(
                                        tokens = tokens,
                                        shape = tokens.shapes.chip,
                                        active = true,
                                        tint = accent,
                                    )
                                    .clickable { entryDialog = "fulfill" to item }
                                    .padding(horizontal = 11.dp, vertical = 5.dp)
                            }
                            Box(modifier = fulfillBtnMod) {
                                Text(
                                    text = "已买",
                                    fontSize = 12.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = accent.fridgeReadableOnTint(tokens),
                                )
                            }
                        }
                    }
                }
            } else {
                items(rows, key = { it.optString("id").ifBlank { it.hashCode().toString() } }) { item ->
                    val evId = item.optString("id")
                    val expanded = expandedEventId == evId && evId.isNotEmpty()
                    val kind = item.optString("kind")
                    val kindLabel = fridgeEventKindLabel(kind)
                    val kindColor = fridgeEventKindColor(kind, tokens)
                    val qtyBadge = fridgeEventQuantityText(item)
                    val actor = item.optString("actor").ifBlank { "账本" }
                    val stamp = SimpleDateFormat("M/d HH:mm", Locale.CHINA).format(Date(item.optLong("created") * 1000))
                    val noteText = item.optString("note").trim()

                    val eventCardMod = with(provider) {
                        Modifier
                            .fillMaxWidth()
                            .cardSurface(tokens = tokens)
                            .clickable { expandedEventId = if (expanded) null else evId }
                    }
                    Box(modifier = eventCardMod) {
                        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Surface(
                                    color = kindColor.copy(alpha = 0.14f),
                                    shape = tokens.shapes.badge,
                                ) {
                                    Text(
                                        text = kindLabel,
                                        fontSize = 10.5.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        fontWeight = FontWeight.SemiBold,
                                        color = kindColor.fridgeReadableOnTint(tokens),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.5.dp),
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = item.optString("name"),
                                    fontSize = 14.sp,
                                    fontFamily = tokens.typography.titleFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = inkMain,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                if (qtyBadge != null) {
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = qtyBadge,
                                        fontSize = 13.5.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        fontWeight = FontWeight.Bold,
                                        color = kindColor.fridgeReadableOnTint(tokens),
                                    )
                                }
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = "$actor · $stamp" + if (!expanded && noteText.isNotEmpty()) " · $noteText" else "",
                                fontSize = 11.5.sp,
                                fontFamily = tokens.typography.metaFont,
                                color = inkSub,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (expanded) {
                                if (noteText.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = noteText,
                                        fontSize = 12.sp,
                                        fontFamily = tokens.typography.bodyFont,
                                        color = inkMain.copy(alpha = 0.85f),
                                        lineHeight = 17.sp,
                                    )
                                }
                                val sourceText = item.optJSONObject("source")?.optString("text", "")?.trim().orEmpty()
                                if (sourceText.isNotEmpty() && sourceText != noteText) {
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = "依据：$sourceText",
                                        fontSize = 11.sp,
                                        fontFamily = tokens.typography.bodyFont,
                                        color = inkSub,
                                    )
                                }
                                if (onReverseEvent != null && kind in listOf("purchase", "opening_balance", "consume", "discard", "adjust", "fulfill")) {
                                    val eventsArr = state.fridgeView.optJSONArray("events")
                                    var reversed = false
                                    if (eventsArr != null && evId.isNotEmpty()) {
                                        for (idx in 0 until eventsArr.length()) {
                                            if (eventsArr.optJSONObject(idx)?.optString("reverse_of") == evId) {
                                                reversed = true
                                                break
                                            }
                                        }
                                    }
                                    if (!reversed) {
                                        Spacer(Modifier.height(8.dp))
                                        val reverseMod = with(provider) {
                                            Modifier
                                                .controlPillSurface(
                                                    tokens = tokens,
                                                    shape = tokens.shapes.chip,
                                                    active = false,
                                                    tint = tokens.colors.accent,
                                                )
                                                .clickable { onReverseEvent(item) }
                                                .padding(horizontal = 12.dp, vertical = 5.dp)
                                        }
                                        Box(modifier = reverseMod) {
                                            Text(
                                                text = "撤回这笔记录",
                                                fontSize = 11.5.sp,
                                                fontFamily = tokens.typography.metaFont,
                                                fontWeight = FontWeight.Medium,
                                                color = inkMain,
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

        if (state.fridgeSubTab != "events") {
            Spacer(Modifier.height(6.dp))
            Surface(
                shape = tokens.shapes.chip,
                color = seal,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
                    .height(42.dp)
                    .clickable { entryDialog = (if (state.fridgeSubTab == "wishes") "wish_add" else "purchase") to null },
            ) {
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = tokens.colors.onAccent,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (state.fridgeSubTab == "wishes") "添加待购" else "记一笔入库",
                        fontSize = 13.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                        fontWeight = FontWeight.Bold,
                        color = tokens.colors.onAccent,
                    )
                }
            }
        }
    }

    inspectedItem?.let { (isWish, item) ->
        FridgeItemDetailSheet(
            item = item,
            isWish = isWish,
            onEdit = {
                inspectedItem = null
                entryDialog = (if (isWish) "wish_edit" else "adjust") to item
            },
            onConsume = {
                inspectedItem = null
                entryDialog = "consume" to item
            },
            onDiscard = {
                inspectedItem = null
                entryDialog = "discard" to item
            },
            onPurchaseMore = {
                inspectedItem = null
                entryDialog = (if (isWish) "fulfill" else "purchase") to item
            },
            onMarkEmpty = {
                val draft = AgentPocketViewModel.FridgeEntryDraft(
                    name = PocketStore.fact(item, "name"),
                    quantity = "0",
                    unit = PocketStore.fact(item, "unit").ifBlank { "份" },
                    location = PocketStore.fact(item, "location").ifBlank { "冷藏" },
                    note = PocketStore.fact(item, "note"),
                    quantityMode = PocketStore.fact(item, "quantity_mode").ifBlank { "exact" },
                    quantityLabel = PocketStore.fact(item, "quantity_label"),
                    packSpec = PocketStore.fact(item, "pack_spec"),
                    category = PocketStore.fact(item, "category"),
                    color = extractManualColorKey(item).orEmpty(),
                    tags = visibleFridgeTags(item),
                    aliases = jsonStringList(item, "aliases"),
                )
                onSubmitEntry("adjust", item, draft)
                inspectedItem = null
            },
            onRemoveWish = if (isWish && onRemoveWish != null) {
                {
                    onRemoveWish(item)
                    inspectedItem = null
                }
            } else null,
            onDismiss = { inspectedItem = null },
            tokens = tokens,
            provider = provider,
        )
    }

    entryDialog?.let { (kind, item) ->
        FridgeEntryEditorSheet(
            kind = kind,
            item = item,
            capabilities = state.fridgeCapabilities,
            onSubmit = { submitKind, draft ->
                onSubmitEntry(submitKind, item, draft)
                entryDialog = null
            },
            onDismiss = { entryDialog = null },
            tokens = tokens,
            provider = provider,
        )
    }
}
