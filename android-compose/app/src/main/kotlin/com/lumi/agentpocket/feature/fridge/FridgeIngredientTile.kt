package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun FridgeIngredientTile(
    item: JSONObject,
    showZoneTag: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tokens: UiSkinTokens = LocalUiSkinTokens.current,
    provider: UiSurfaceProvider = LocalUiSurfaceProvider.current,
) {
    val night = tokens.night
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val name = item.optString("name")
    val category = PocketStore.fact(item, "category").trim()
    val (qtyText, _) = formatFridgeQuantityDisplay(item, isWish = false)
    val tags = visibleFridgeTags(item)
    val urgentTag = tags.firstOrNull { it in listOf("临期", "过期", "待清理", "尽快吃") }
    val pending = item.optBoolean("_pending")
    val hasNote = PocketStore.fact(item, "note").isNotBlank()
    val depleted = qtyText == "已用完"

    val colorSpec = resolveFridgeColorSpec(item)
    val tone = colorSpec.resolve(night)
    val toneText = colorSpec.resolveText(night, inkMain)
    val toneGlow = colorSpec.resolveGlow(night)
    val stripeColor = when {
        depleted -> tokens.colors.divider
        urgentTag != null -> tokens.colors.warn
        else -> tone
    }

    val cardMod = with(provider) {
        modifier
            .cardSurfaceWithNote(
                tokens = tokens,
                elevated = false,
                accentEdge = when {
                    urgentTag != null -> tokens.colors.warn
                    !depleted -> tone
                    else -> null
                },
                shape = tokens.shapes.card,
                note = urgentTag != null,
            )
            .clickable(onClick = onClick)
    }

    val washBrush = if (depleted) {
        null
    } else {
        Brush.linearGradient(
            colors = listOf(
                tone.copy(alpha = if (night) 0.14f else 0.08f),
                tone.copy(alpha = if (night) 0.04f else 0.02f),
                Color.Transparent,
            ),
            start = Offset(0f, 0f),
            end = Offset(420f, 360f),
        )
    }

    Box(modifier = cardMod) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(tokens.shapes.card)
                .then(if (washBrush != null) Modifier.background(washBrush) else Modifier),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.8.dp)
                    .background(stripeColor),
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 11.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(CircleShape)
                            .background(tone.copy(alpha = if (depleted) 0.12f else if (night) 0.26f else 0.18f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(5.5.dp)
                                .clip(CircleShape)
                                .background(if (depleted) tone.copy(alpha = 0.45f) else toneGlow),
                        )
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = category.ifEmpty { colorSpec.label },
                        fontSize = 10.sp,
                        fontFamily = tokens.typography.metaFont,
                        fontWeight = FontWeight.Bold,
                        color = if (depleted) inkSub.copy(alpha = 0.65f) else toneText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    when {
                        pending -> {
                            val badgeMod = with(provider) {
                                Modifier
                                    .clip(tokens.shapes.badge)
                                    .chipSurface(tokens = tokens, tint = tokens.colors.warn, selected = true)
                                    .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
                            }
                            Box(modifier = badgeMod) {
                                Text(
                                    text = "待同步",
                                    fontSize = 9.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.colors.warn.fridgeReadableOnTint(tokens),
                                )
                            }
                        }
                        urgentTag != null -> {
                            val badgeMod = with(provider) {
                                Modifier
                                    .clip(tokens.shapes.badge)
                                    .chipSurface(tokens = tokens, tint = tokens.colors.warn, selected = true)
                                    .padding(horizontal = 5.5.dp, vertical = 1.5.dp)
                            }
                            Box(modifier = badgeMod) {
                                Text(
                                    text = urgentTag,
                                    fontSize = 9.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    fontWeight = FontWeight.Bold,
                                    color = tokens.colors.warn.fridgeReadableOnTint(tokens),
                                )
                            }
                        }
                        showZoneTag -> {
                            val loc = PocketStore.fact(item, "location")
                            if (loc.isNotEmpty()) {
                                Text(
                                    text = loc,
                                    fontSize = 9.5.sp,
                                    fontFamily = tokens.typography.metaFont,
                                    color = inkSub,
                                )
                            }
                        }
                    }
                }

                Text(
                    text = name,
                    fontSize = 14.5.sp,
                    lineHeight = 19.sp,
                    fontFamily = tokens.typography.titleFont,
                    fontWeight = FontWeight.Bold,
                    color = if (depleted) inkSub else inkMain,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val qtyBadgeMod = with(provider) {
                        Modifier
                            .clip(tokens.shapes.badge)
                            .chipSurface(
                                tokens = tokens,
                                tint = if (depleted) tokens.colors.divider else tone,
                                selected = !depleted,
                            )
                            .padding(horizontal = 8.dp, vertical = 2.5.dp)
                    }
                    Box(modifier = qtyBadgeMod) {
                        Text(
                            text = qtyText,
                            fontSize = 11.5.sp,
                            fontFamily = tokens.typography.metaFont,
                            fontWeight = FontWeight.Bold,
                            color = if (depleted) inkSub.copy(alpha = 0.72f) else toneText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (hasNote && !depleted) {
                        Box(
                            modifier = Modifier
                                .size(5.5.dp)
                                .clip(CircleShape)
                                .background(toneGlow.copy(alpha = 0.65f)),
                        )
                    }
                }
            }
        }
    }
}
