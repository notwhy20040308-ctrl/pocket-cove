package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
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
internal fun FridgeItemDetailSheet(
    item: JSONObject,
    isWish: Boolean,
    onEdit: () -> Unit,
    onConsume: () -> Unit,
    onDiscard: () -> Unit,
    onPurchaseMore: () -> Unit,
    onMarkEmpty: () -> Unit,
    onRemoveWish: (() -> Unit)?,
    onDismiss: () -> Unit,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val night = tokens.night
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val seal = tokens.colors.sealAccent

    val name = item.optString("name")
    val location = PocketStore.fact(item, "location").ifBlank { "位置待定" }
    val category = PocketStore.fact(item, "category").trim()
    val (qtyText, packSpec) = formatFridgeQuantityDisplay(item, isWish)
    val note = PocketStore.fact(item, "note").trim()
    val tags = visibleFridgeTags(item)
    val aliases = jsonStringList(item, "aliases")
    val updatedSec = item.optLong("updated", 0L)
    val depleted = !isWish && isItemDepleted(item)
    val colorSpec = resolveFridgeColorSpec(item)
    val stripeColor = colorSpec.resolve(night)
    val heroTextTone = colorSpec.resolveText(night, inkMain)
    val heroGlow = colorSpec.resolveGlow(night)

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
                .heightIn(max = 600.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val heroCardMod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .cardSurface(
                        tokens = tokens,
                        elevated = false,
                        accentEdge = stripeColor,
                    )
            }
            Box(modifier = heroCardMod) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(tokens.shapes.card)
                        .background(
                            Brush.linearGradient(
                                colors = listOf(
                                    stripeColor.copy(alpha = if (night) 0.18f else 0.11f),
                                    stripeColor.copy(alpha = if (night) 0.05f else 0.02f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(verticalAlignment = Alignment.Top, modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(11.dp)
                                        .clip(CircleShape)
                                        .background(stripeColor.copy(alpha = if (night) 0.30f else 0.20f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(5.5.dp)
                                            .clip(CircleShape)
                                            .background(heroGlow),
                                    )
                                }
                                val meta = buildList {
                                    add(location)
                                    if (category.isNotEmpty()) add(category)
                                    add(colorSpec.label)
                                }.joinToString(" · ")
                                Text(
                                    text = meta,
                                    fontSize = 11.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.SemiBold,
                                    color = heroTextTone,
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = name,
                                fontSize = 20.sp,
                                fontFamily = tokens.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                color = inkMain,
                            )
                            if (updatedSec > 0L) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = "更新于 ${SimpleDateFormat("M/d HH:mm", Locale.CHINA).format(Date(updatedSec * 1000))}",
                                    fontSize = 11.sp,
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

                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        val qtyMod = with(provider) {
                            Modifier
                                .clip(tokens.shapes.chip)
                                .chipSurface(
                                    tokens = tokens,
                                    tint = if (depleted) tokens.colors.divider else stripeColor,
                                    selected = !depleted,
                                )
                                .padding(horizontal = 13.dp, vertical = 5.5.dp)
                        }
                        Box(modifier = qtyMod) {
                            Text(
                                text = qtyText,
                                fontSize = 16.5.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.Bold,
                                color = if (depleted) inkSub else heroTextTone,
                            )
                        }
                        if (packSpec.isNotEmpty()) {
                            Spacer(Modifier.width(8.dp))
                            val packMod = with(provider) {
                                Modifier
                                    .clip(tokens.shapes.chip)
                                    .chipSurface(tokens = tokens, tint = accent, selected = false)
                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                            }
                            Box(modifier = packMod) {
                                Text(
                                    text = packSpec,
                                    fontSize = 12.sp,
                                    fontFamily = tokens.typography.bodyFont,
                                    fontWeight = FontWeight.Medium,
                                    color = inkMain,
                                )
                            }
                        }
                    }
                }
            }

            // Note Block
            val noteMod = with(provider) {
                Modifier
                    .fillMaxWidth()
                    .groupedContainerSurface(tokens = tokens, cornerDp = Dp.Unspecified)
                    .clickable(onClick = onEdit)
            }
            Box(modifier = noteMod) {
                Column(modifier = Modifier.padding(horizontal = 13.dp, vertical = 11.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = "备注",
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = accent,
                                modifier = Modifier.size(13.dp),
                            )
                            Text(
                                text = "编辑",
                                fontSize = 11.5.sp,
                                fontFamily = tokens.typography.metaFont,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                            )
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = note.ifEmpty { "暂无备注，点此添加或修改" },
                        fontSize = 13.sp,
                        fontFamily = tokens.typography.bodyFont,
                        color = if (note.isEmpty()) inkSub.copy(alpha = 0.72f) else inkMain,
                        lineHeight = 19.sp,
                    )
                }
            }

            if (tags.isNotEmpty() || aliases.isNotEmpty()) {
                val metaBlockMod = with(provider) {
                    Modifier
                        .fillMaxWidth()
                        .groupedContainerSurface(tokens = tokens, cornerDp = Dp.Unspecified)
                }
                Box(modifier = metaBlockMod) {
                    Column(
                        modifier = Modifier.padding(13.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (tags.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                tags.forEach { tg ->
                                    val warnTag = tg in listOf("临期", "待清理", "过期", "尽快吃")
                                    val tagMod = with(provider) {
                                        Modifier
                                            .clip(tokens.shapes.chip)
                                            .chipSurface(
                                                tokens = tokens,
                                                tint = if (warnTag) tokens.colors.warn else accent,
                                                selected = warnTag,
                                            )
                                            .padding(horizontal = 9.dp, vertical = 4.dp)
                                    }
                                    Box(modifier = tagMod) {
                                        Text(
                                            text = "#$tg",
                                            fontSize = 11.5.sp,
                                            fontFamily = tokens.typography.metaFont,
                                            fontWeight = if (warnTag) FontWeight.Bold else FontWeight.Medium,
                                            color = if (warnTag) tokens.colors.warn.fridgeReadableOnTint(tokens) else inkMain,
                                        )
                                    }
                                }
                            }
                        }
                        if (aliases.isNotEmpty()) {
                            Text(
                                text = "别名：${aliases.joinToString(" / ")}",
                                fontSize = 12.sp,
                                fontFamily = tokens.typography.bodyFont,
                                color = inkSub,
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isWish) {
                    Surface(
                        shape = tokens.shapes.chip,
                        color = seal,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable(onClick = onPurchaseMore),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "已买入入库",
                                fontSize = 13.5.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.onAccent,
                            )
                        }
                    }
                    val editBtnMod = with(provider) {
                        Modifier
                            .weight(0.8f)
                            .height(42.dp)
                            .controlPillSurface(tokens = tokens, shape = tokens.shapes.chip, active = false, tint = tokens.colors.accent)
                            .clickable(onClick = onEdit)
                    }
                    Box(contentAlignment = Alignment.Center, modifier = editBtnMod) {
                        Text(
                            text = "编辑",
                            fontSize = 13.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                        )
                    }
                    if (onRemoveWish != null) {
                        val removeMod = with(provider) {
                            Modifier
                                .height(42.dp)
                                .controlPillSurface(
                                    tokens = tokens,
                                    shape = tokens.shapes.chip,
                                    active = true,
                                    tint = tokens.colors.danger,
                                )
                                .clickable(onClick = onRemoveWish)
                                .padding(horizontal = 14.dp)
                        }
                        Box(contentAlignment = Alignment.Center, modifier = removeMod) {
                            Text(
                                text = "移除",
                                fontSize = 13.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.SemiBold,
                                color = tokens.colors.danger.fridgeReadableOnTint(tokens),
                            )
                        }
                    }
                } else {
                    Surface(
                        shape = tokens.shapes.chip,
                        color = seal,
                        modifier = Modifier
                            .weight(1f)
                            .height(42.dp)
                            .clickable(onClick = onEdit),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(
                                text = "编辑信息",
                                fontSize = 13.5.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.Bold,
                                color = tokens.colors.onAccent,
                            )
                        }
                    }
                    if (!depleted) {
                        val consumeMod = with(provider) {
                            Modifier
                                .weight(0.75f)
                                .height(42.dp)
                                .controlPillSurface(tokens = tokens, shape = tokens.shapes.chip, active = false, tint = tokens.colors.accent)
                                .clickable(onClick = onConsume)
                        }
                        Box(contentAlignment = Alignment.Center, modifier = consumeMod) {
                            Text(
                                text = "用掉",
                                fontSize = 13.sp,
                                fontFamily = tokens.typography.bodyFont,
                                fontWeight = FontWeight.SemiBold,
                                color = inkMain,
                            )
                        }
                    }
                    val purchaseMod = with(provider) {
                        Modifier
                            .weight(0.75f)
                            .height(42.dp)
                            .controlPillSurface(tokens = tokens, shape = tokens.shapes.chip, active = false, tint = tokens.colors.accent)
                            .clickable(onClick = onPurchaseMore)
                    }
                    Box(contentAlignment = Alignment.Center, modifier = purchaseMod) {
                        Text(
                            text = "再买入",
                            fontSize = 13.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkMain,
                        )
                    }
                }
            }

            if (!isWish && !depleted) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val discardMod = with(provider) {
                        Modifier
                            .weight(1f)
                            .controlPillSurface(
                                tokens = tokens,
                                shape = tokens.shapes.chip,
                                active = true,
                                tint = tokens.colors.danger,
                            )
                            .clickable(onClick = onDiscard)
                            .padding(vertical = 9.5.dp)
                    }
                    Box(modifier = discardMod, contentAlignment = Alignment.Center) {
                        Text(
                            text = "丢弃食材",
                            fontSize = 12.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.Bold,
                            color = tokens.colors.danger.fridgeReadableOnTint(tokens),
                        )
                    }
                    val emptyMod = with(provider) {
                        Modifier
                            .weight(1f)
                            .controlPillSurface(tokens = tokens, shape = tokens.shapes.chip, active = false, tint = tokens.colors.accent)
                            .clickable(onClick = onMarkEmpty)
                            .padding(vertical = 9.5.dp)
                    }
                    Box(modifier = emptyMod, contentAlignment = Alignment.Center) {
                        Text(
                            text = "标为已用完",
                            fontSize = 12.5.sp,
                            fontFamily = tokens.typography.bodyFont,
                            fontWeight = FontWeight.SemiBold,
                            color = inkSub,
                        )
                    }
                }
            }
        }
    }
}
