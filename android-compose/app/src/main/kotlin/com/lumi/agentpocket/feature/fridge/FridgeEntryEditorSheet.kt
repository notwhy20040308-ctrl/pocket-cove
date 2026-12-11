package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.math.BigDecimal
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import com.lumi.agentpocket.ui.components.sheet.PocketBottomSheetHost
import com.lumi.agentpocket.ui.components.sheet.PocketSheetCloseButton
import com.lumi.agentpocket.ui.contract.sheet.UiBottomSheetSpec
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FridgeEntryEditorSheet(
    kind: String,
    item: JSONObject?,
    capabilities: JSONObject?,
    onSubmit: (String, AgentPocketViewModel.FridgeEntryDraft) -> Unit,
    onDismiss: () -> Unit,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val locationsEnum = remember(capabilities) { fridgeEnumList(capabilities, "locations", FRIDGE_LOCATIONS) }
    val approxPresetsEnum = remember(capabilities) { fridgeEnumList(capabilities, "approx_presets", FRIDGE_APPROX_PRESETS) }
    val categoryPresetsEnum = remember(capabilities) { fridgeEnumList(capabilities, "categories", FRIDGE_CATEGORY_PRESETS) }
    val tagPresetsEnum = remember(capabilities) { fridgeEnumList(capabilities, "tags", FRIDGE_TAG_PRESETS) }
    val discardReasonsEnum = remember(capabilities) { fridgeEnumList(capabilities, "discard_reasons", FRIDGE_DISCARD_REASONS) }

    val night = tokens.night
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val divider = tokens.colors.divider

    val isFullEdit = kind == "adjust" || (kind == "purchase" && item == null) || kind == "fulfill"
    val isWish = kind == "wish_add" || kind == "wish_edit"
    val isDiscard = kind == "discard"
    val isQuickDelta = (kind == "consume") || isDiscard || (kind == "purchase" && item != null)

    var name by remember(kind, item) { mutableStateOf(if (item == null) "" else PocketStore.fact(item, "name")) }
    var quantityMode by remember(kind, item) {
        mutableStateOf(
            if (item != null && PocketStore.fact(item, "quantity_mode") == "approx") "approx" else "exact"
        )
    }
    var quantityLabel by remember(kind, item) {
        mutableStateOf(if (item == null) "" else PocketStore.fact(item, "quantity_label"))
    }
    var qty by remember(kind, item) {
        mutableStateOf(
            when {
                isDiscard && item != null -> PocketStore.fact(item, "quantity").takeIf { it.isNotBlank() && it != "0" } ?: "1"
                isQuickDelta -> ""
                item == null -> ""
                else -> PocketStore.fact(item, "quantity")
            }
        )
    }
    var unit by remember(kind, item) {
        mutableStateOf(if (item == null) "份" else PocketStore.fact(item, "unit").ifBlank { "份" })
    }
    var loc by remember(kind, item) {
        mutableStateOf(if (item == null) "冷藏" else PocketStore.fact(item, "location").ifBlank { if (isWish) "" else "冷藏" })
    }
    var packSpec by remember(kind, item) {
        mutableStateOf(if (item == null) "" else PocketStore.fact(item, "pack_spec"))
    }
    var category by remember(kind, item) {
        mutableStateOf(if (item == null) "" else PocketStore.fact(item, "category"))
    }
    var selectedColorKey by remember(kind, item) {
        mutableStateOf(extractManualColorKey(item) ?: "auto")
    }
    var tagsText by remember(kind, item) {
        mutableStateOf(visibleFridgeTags(item).joinToString("，"))
    }
    var aliasesText by remember(kind, item) {
        mutableStateOf(jsonStringList(item, "aliases").joinToString("，"))
    }
    var note by remember(kind, item) {
        mutableStateOf(
            when {
                kind == "consume" || isDiscard -> ""
                item != null -> PocketStore.fact(item, "note")
                else -> ""
            }
        )
    }
    var showAdvanced by remember(kind, item) { mutableStateOf(false) }

    val title = when (kind) {
        "adjust" -> "编辑食材信息"
        "consume" -> "记录用掉 · ${name.ifBlank { "食材" }}"
        "discard" -> "丢弃食材 · ${name.ifBlank { "食材" }}"
        "purchase" -> if (item == null) "新增买入入库" else "再买入 · ${name.ifBlank { "食材" }}"
        "wish_add" -> "添加待购食材"
        "wish_edit" -> "编辑待购食材"
        "fulfill" -> "确认已买入 · ${name.ifBlank { "待购" }}"
        else -> "记录食材"
    }

    fun buildDraft(overrideQty: String? = null): AgentPocketViewModel.FridgeEntryDraft {
        val cleanColor = if (selectedColorKey != "auto" && selectedColorKey in FRIDGE_COLOR_BY_KEY) {
            selectedColorKey
        } else {
            ""
        }
        return AgentPocketViewModel.FridgeEntryDraft(
            name = name,
            quantity = overrideQty ?: qty,
            unit = unit,
            location = loc,
            note = note,
            quantityMode = quantityMode,
            quantityLabel = quantityLabel,
            packSpec = packSpec,
            category = category,
            color = cleanColor,
            tags = parseDelimitedTokens(tagsText),
            aliases = parseDelimitedTokens(aliasesText)
        )
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedContainerColor = tokens.colors.cardBg,
        unfocusedContainerColor = tokens.colors.insetBg,
        focusedBorderColor = accent.copy(alpha = 0.85f),
        unfocusedBorderColor = divider,
        focusedTextColor = inkMain,
        unfocusedTextColor = inkMain,
        focusedLabelColor = accent,
        unfocusedLabelColor = inkSub,
    )
    val fieldShape = tokens.shapes.input
    val chipShape = tokens.shapes.chip
    val selectionTint = tokens.colors.sealAccent
    val primaryBtnBg = if (isDiscard) tokens.colors.danger else tokens.colors.sealAccent

    PocketBottomSheetHost(
        onDismiss = onDismiss,
        spec = UiBottomSheetSpec(
            cornerRadius = tokens.shapes.sheetTopCorner,
            contentColor = tokens.colors.inkPrimary,
            animateEntrance = !LocalReduceMotion.current,
            windowBlur = provider.supportsLiveBackdrop,
        ),
        tokens = tokens,
        provider = provider,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 650.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(11.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        fontSize = 17.5.sp,
                        fontWeight = FontWeight.Bold,
                        fontFamily = tokens.typography.titleFont,
                        color = inkMain,
                    )
                    if (isQuickDelta && item != null) {
                        val (curQty, curPack) = formatFridgeQuantityDisplay(item, false)
                        Text(
                            text = "当前：$curQty" + if (curPack.isNotEmpty()) "（$curPack）" else "",
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            color = inkSub,
                        )
                    }
                }
                PocketSheetCloseButton(
                    onClick = onDismiss,
                    contentDescription = stringResource(R.string.common_close_panel),
                    tokens = tokens,
                    provider = provider,
                )
            }

            if (isFullEdit || isWish) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("食材名称") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (isFullEdit || isWish || (kind == "purchase" && item != null)) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "存放分区",
                        fontSize = 12.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(7.dp),
                    ) {
                        val locChoices = if (isWish) locationsEnum + "位置待定" else locationsEnum
                        locChoices.forEach { choice ->
                            val selected = if (choice == "位置待定") loc.isBlank() || loc == "位置待定" else loc == choice
                            val choiceMod = with(provider) {
                                Modifier
                                    .clip(chipShape)
                                    .chipSurface(tokens = tokens, tint = selectionTint, selected = selected)
                                    .clickable { loc = if (choice == "位置待定") "" else choice }
                                    .padding(horizontal = 13.dp, vertical = 6.dp)
                            }
                            Box(modifier = choiceMod) {
                                Text(
                                    text = choice,
                                    fontSize = 12.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) selectionTint.fridgeReadableOnTint(tokens) else inkMain,
                                )
                            }
                        }
                    }
                }
            }

            // Color Strip Picker for inventory items
            if (isFullEdit) {
                val autoSpec = FRIDGE_COLOR_BY_KEY[inferAutoColorKey(name, category)] ?: FRIDGE_COLOR_PALETTE.last()
                val activeSpec = if (selectedColorKey == "auto") autoSpec else (FRIDGE_COLOR_BY_KEY[selectedColorKey] ?: autoSpec)
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "卡片色标",
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (selectedColorKey == "auto") "自动 · ${autoSpec.label}" else "${activeSpec.label}（${activeSpec.hint}）",
                            fontSize = 11.sp,
                            fontFamily = tokens.typography.metaFont,
                            color = activeSpec.resolve(night),
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        item("auto") {
                            val selected = selectedColorKey == "auto"
                            val autoMod = with(provider) {
                                Modifier
                                    .clip(chipShape)
                                    .chipSurface(tokens = tokens, tint = accent, selected = selected)
                                    .clickable { selectedColorKey = "auto" }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            }
                            Box(modifier = autoMod) {
                                Text(
                                    text = "自动",
                                    fontSize = 11.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) accent.fridgeReadableOnTint(tokens) else inkMain,
                                )
                            }
                        }
                        items(FRIDGE_COLOR_PALETTE, key = { it.key }) { spec ->
                            val selected = selectedColorKey == spec.key
                            val dotCol = spec.resolve(night)
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(dotCol.copy(alpha = if (selected) 0.24f else 0.10f))
                                    .border(
                                        width = if (selected) 1.8.dp else 0.8.dp,
                                        color = if (selected) dotCol else divider,
                                        shape = CircleShape,
                                    )
                                    .clickable { selectedColorKey = spec.key },
                                contentAlignment = Alignment.Center,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(14.dp)
                                        .clip(CircleShape)
                                        .background(dotCol),
                                )
                            }
                        }
                    }
                }
            }

            if (isFullEdit) {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(chipShape)
                            .background(tokens.colors.insetBg)
                            .border(0.85.dp, divider, chipShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        listOf("exact" to "精确数量", "approx" to "估量约数").forEach { (m, label) ->
                            val active = quantityMode == m
                            val segMod = Modifier
                                .weight(1f)
                                .let { base ->
                                    if (active) {
                                        with(provider) {
                                            base.controlPillSurface(
                                                tokens = tokens,
                                                shape = chipShape,
                                                active = true,
                                                tint = accent,
                                            )
                                        }
                                    } else {
                                        base.clip(chipShape)
                                    }
                                }
                                .clickable {
                                    quantityMode = m
                                    if (m == "approx" && quantityLabel.isBlank()) quantityLabel = "若干"
                                }
                                .padding(vertical = 7.dp)
                            Box(modifier = segMod, contentAlignment = Alignment.Center) {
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

                    if (quantityMode == "approx") {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            approxPresetsEnum.forEach { preset ->
                                val selected = quantityLabel == preset
                                val presetMod = with(provider) {
                                    Modifier
                                        .clip(chipShape)
                                        .chipSurface(tokens = tokens, tint = selectionTint, selected = selected)
                                        .clickable { quantityLabel = preset }
                                        .padding(horizontal = 11.dp, vertical = 5.dp)
                                }
                                Box(modifier = presetMod) {
                                    Text(
                                        text = preset,
                                        fontSize = 11.5.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        color = if (selected) selectionTint.fridgeReadableOnTint(tokens) else inkMain,
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = quantityLabel,
                            onValueChange = { quantityLabel = it },
                            label = { Text("估量描述（若干 / 少许 / 半包）") },
                            singleLine = true,
                            shape = fieldShape,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }

            if (isDiscard && item != null) {
                val itemQtyBd = remember(item) { runCatching { BigDecimal(PocketStore.fact(item, "quantity")) }.getOrNull() }
                val itemUnit = remember(item) { PocketStore.fact(item, "unit").ifBlank { "份" } }
                val fullQtyStr = itemQtyBd?.let { PocketStore.qty(it) }.orEmpty()
                val halfQtyStr = itemQtyBd?.takeIf { it > BigDecimal.ZERO && quantityMode != "approx" }?.let {
                    PocketStore.qty(it.divide(BigDecimal("2")).stripTrailingZeros())
                }.orEmpty()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    if (fullQtyStr.isNotEmpty()) {
                        val isAll = qty.trim() == fullQtyStr && unit.trim() == itemUnit
                        val allMod = with(provider) {
                            Modifier
                                .clip(chipShape)
                                .chipSurface(tokens = tokens, tint = tokens.colors.danger, selected = isAll)
                                .clickable {
                                    qty = fullQtyStr
                                    unit = itemUnit
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        }
                        Box(modifier = allMod) {
                            Text(
                                text = "全部丢弃",
                                fontSize = 12.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = if (isAll) FontWeight.Bold else FontWeight.Medium,
                                color = if (isAll) tokens.colors.danger.fridgeReadableOnTint(tokens) else inkMain,
                            )
                        }
                    }
                    if (halfQtyStr.isNotEmpty() && halfQtyStr != fullQtyStr) {
                        val isHalf = qty.trim() == halfQtyStr && unit.trim() == itemUnit
                        val halfMod = with(provider) {
                            Modifier
                                .clip(chipShape)
                                .chipSurface(tokens = tokens, tint = tokens.colors.warn, selected = isHalf)
                                .clickable {
                                    qty = halfQtyStr
                                    unit = itemUnit
                                }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        }
                        Box(modifier = halfMod) {
                            Text(
                                text = "丢掉一半（$halfQtyStr$itemUnit）",
                                fontSize = 12.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = if (isHalf) FontWeight.Bold else FontWeight.Medium,
                                color = if (isHalf) tokens.colors.warn.fridgeReadableOnTint(tokens) else inkMain,
                            )
                        }
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = qty,
                    onValueChange = { qty = it },
                    label = {
                        Text(
                            when {
                                kind == "consume" -> "用掉数量"
                                isDiscard -> "丢弃数量"
                                kind == "purchase" && item != null -> "买入数量"
                                quantityMode == "approx" && isFullEdit -> "参考数值（可选）"
                                isWish -> "数量（可选）"
                                else -> "当前数量"
                            }
                        )
                    },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(1.25f),
                )
                OutlinedTextField(
                    value = unit,
                    onValueChange = { unit = it },
                    label = { Text("单位") },
                    singleLine = true,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.weight(0.9f),
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = when {
                            kind == "consume" -> "消耗备注（可选）"
                            isDiscard -> "丢弃原因（可选）"
                            else -> "备注"
                        },
                        fontSize = 12.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkSub,
                        modifier = Modifier.weight(1f),
                    )
                    if (note.isNotEmpty()) {
                        Text(
                            text = "清空",
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.warn,
                            modifier = Modifier
                                .clip(chipShape)
                                .clickable { note = "" }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                if (isDiscard) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        discardReasonsEnum.forEach { reason ->
                            val selected = note.trim() == reason
                            val reasonMod = with(provider) {
                                Modifier
                                    .clip(chipShape)
                                    .chipSurface(tokens = tokens, tint = tokens.colors.danger, selected = selected)
                                    .clickable { note = if (selected) "" else reason }
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            }
                            Box(modifier = reasonMod) {
                                Text(
                                    text = reason,
                                    fontSize = 11.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) tokens.colors.danger.fridgeReadableOnTint(tokens) else inkMain,
                                )
                            }
                        }
                    }
                }
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    placeholder = {
                        Text(
                            text = if (isDiscard) "如：过期了、变质发霉、放太久清理…" else "写保质期、买价或提醒…",
                            fontSize = 12.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            color = inkSub,
                        )
                    },
                    minLines = 2,
                    maxLines = 4,
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            if (isFullEdit) {
                val advancedMod = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .groupedContainerSurface(tokens = tokens, cornerDp = Dp.Unspecified)
                        .clickable { showAdvanced = !showAdvanced }
                        .padding(horizontal = 12.dp, vertical = 9.dp)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = advancedMod,
                ) {
                    Text(
                        text = "更多（分类 / 标签 / 规格 / 别名）",
                        fontSize = 12.5.sp,
                        fontFamily = tokens.typography.bodyFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = if (showAdvanced) "收起 ▴" else "展开 ▾",
                        fontSize = 11.5.sp,
                        fontFamily = tokens.typography.metaFont,
                        color = accent,
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (showAdvanced) {
                    OutlinedTextField(
                        value = packSpec,
                        onValueChange = { packSpec = it },
                        label = { Text("规格换算（如：13块≈250g）") },
                        singleLine = true,
                        shape = fieldShape,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "分类",
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            categoryPresetsEnum.forEach { cat ->
                                val selected = category == cat
                                val catMod = with(provider) {
                                    Modifier
                                        .clip(chipShape)
                                        .chipSurface(tokens = tokens, tint = selectionTint, selected = selected)
                                        .clickable { category = if (selected) "" else cat }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                }
                                Box(modifier = catMod) {
                                    Text(
                                        text = cat,
                                        fontSize = 11.5.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        color = if (selected) selectionTint.fridgeReadableOnTint(tokens) else inkMain,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = category,
                            onValueChange = { category = it },
                            label = { Text("自定义分类") },
                            singleLine = true,
                            shape = fieldShape,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "标签",
                            fontSize = 12.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                        )
                        val curTags = parseDelimitedTokens(tagsText)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            tagPresetsEnum.forEach { preset ->
                                val selected = preset in curTags
                                val tagMod = with(provider) {
                                    Modifier
                                        .clip(chipShape)
                                        .chipSurface(tokens = tokens, tint = selectionTint, selected = selected)
                                        .clickable {
                                            val updated = if (selected) curTags - preset else curTags + preset
                                            tagsText = updated.joinToString("，")
                                        }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                }
                                Box(modifier = tagMod) {
                                    Text(
                                        text = "#$preset",
                                        fontSize = 11.5.sp,
                                        fontFamily = tokens.typography.metaFont,
                                        color = if (selected) selectionTint.fridgeReadableOnTint(tokens) else inkMain,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            value = tagsText,
                            onValueChange = { tagsText = it },
                            label = { Text("自定义标签（逗号分隔）") },
                            singleLine = true,
                            shape = fieldShape,
                            colors = fieldColors,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }

                    OutlinedTextField(
                        value = aliasesText,
                        onValueChange = { aliasesText = it },
                        label = { Text("别名（逗号分隔）") },
                        singleLine = true,
                        shape = fieldShape,
                        colors = fieldColors,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (kind == "adjust" && item != null && !isItemDepleted(item)) {
                    val emptyMod = with(provider) {
                        Modifier
                            .controlPillSurface(
                                tokens = tokens,
                                shape = chipShape,
                                active = true,
                                tint = tokens.colors.danger,
                            )
                            .clickable { onSubmit("adjust", buildDraft(overrideQty = "0")) }
                            .padding(horizontal = 14.dp, vertical = 11.dp)
                    }
                    Box(modifier = emptyMod) {
                        Text(
                            text = "已用完",
                            fontSize = 12.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tokens.colors.danger.fridgeReadableOnTint(tokens),
                        )
                    }
                }
                Surface(
                    shape = chipShape,
                    color = primaryBtnBg,
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp)
                        .clickable { onSubmit(kind, buildDraft()) },
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                        Text(
                            text = when {
                                isDiscard -> "确认丢弃"
                                kind == "adjust" || kind == "wish_edit" -> "保存并同步"
                                else -> "确认记录"
                            },
                            fontSize = 14.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.onAccent,
                        )
                    }
                }
            }
        }
    }
}
