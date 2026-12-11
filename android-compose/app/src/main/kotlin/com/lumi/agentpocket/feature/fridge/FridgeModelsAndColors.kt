package com.lumi.agentpocket

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import org.json.JSONObject
import java.math.BigDecimal
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

private val FRIDGE_WARN_FALLBACK = Color(0xFFD9822B)
private val FRIDGE_CONSUME_DAY = Color(0xFFD66884)
private val FRIDGE_CONSUME_NIGHT = Color(0xFFF07EA0)

internal fun fridgeEnumList(capabilities: JSONObject?, key: String, fallback: List<String>): List<String> {
    val arr = capabilities?.optJSONObject("enums")?.optJSONArray(key) ?: return fallback
    val out = buildList {
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) add(s)
        }
    }
    return out.ifEmpty { fallback }
}

internal val FRIDGE_LOCATIONS = listOf("冷藏", "冷冻", "常温", "待确认")
internal val FRIDGE_APPROX_PRESETS = listOf("若干", "少许", "一些", "半份", "还剩一点")
internal val FRIDGE_CATEGORY_PRESETS = listOf("蔬菜", "肉禽蛋", "调味香料", "甜品零食", "主食", "饮品", "水果")
internal val FRIDGE_TAG_PRESETS = listOf("临期", "待清理", "冻货", "开封", "常备", "熟食")
internal val FRIDGE_DISCARD_REASONS = listOf("过期", "变质发霉", "放太久", "不想要了", "清理空间")

internal data class FridgeColorSpec(
    val key: String,
    val label: String,
    val dayColor: Color,
    val nightColor: Color,
    val hint: String
)

internal val FRIDGE_COLOR_PALETTE = listOf(
    FridgeColorSpec("coral", "珊瑚橘", Color(0xFFE06D53), Color(0xFFF08A73), "肉禽蛋 / 海鲜 / 熟食"),
    FridgeColorSpec("mint", "薄荷绿", Color(0xFF2FB37A), Color(0xFF4ED199), "蔬菜 / 叶菜 / 菌菇"),
    FridgeColorSpec("amber", "琥珀金", Color(0xFFD99A2B), Color(0xFFF0B954), "调味 / 香料 / 辣椒酱料"),
    FridgeColorSpec("berry", "莓果紫", Color(0xFF9B6CE2), Color(0xFFB691F2), "甜品 / 零食 / 冰淇淋"),
    FridgeColorSpec("sky", "晴空蓝", Color(0xFF3C8CE7), Color(0xFF64A9F5), "饮品 / 乳制品 / 芝士"),
    FridgeColorSpec("wheat", "麦穗棕", Color(0xFFC2884A), Color(0xFFD9A46B), "主食 / 米面 / 坚果根茎"),
    FridgeColorSpec("rose", "莓红粉", Color(0xFFDE5D83), Color(0xFFF07EA0), "水果 / 鲜果切"),
    FridgeColorSpec("slate", "雾岩灰", Color(0xFF7B8A9B), Color(0xFF99A8B8), "其他 / 未分类")
)

internal val FRIDGE_COLOR_BY_KEY = FRIDGE_COLOR_PALETTE.associateBy { it.key }

internal fun jsonStringList(obj: JSONObject?, key: String): List<String> {
    val arr = obj?.optJSONArray(key) ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val s = arr.optString(i, "").trim()
            if (s.isNotEmpty()) add(s)
        }
    }
}

internal fun visibleFridgeTags(obj: JSONObject?): List<String> =
    jsonStringList(obj, "tags").filterNot { it.startsWith("color:", ignoreCase = true) }

internal fun extractManualColorKey(obj: JSONObject?): String? {
    if (obj == null) return null
    val direct = PocketStore.fact(obj, "color").trim().lowercase()
    if (direct in FRIDGE_COLOR_BY_KEY) return direct
    val fromTag = jsonStringList(obj, "tags")
        .firstOrNull { it.startsWith("color:", ignoreCase = true) }
        ?.substringAfter(':')
        ?.trim()
        ?.lowercase()
    if (fromTag != null && fromTag in FRIDGE_COLOR_BY_KEY) return fromTag
    return null
}

internal fun inferAutoColorKey(name: String, category: String): String {
    when (category.trim()) {
        "肉禽蛋", "海鲜", "熟食" -> return "coral"
        "蔬菜", "菌菇", "豆制品" -> return "mint"
        "调味香料", "调料", "酱料", "佐料" -> return "amber"
        "甜品零食", "零食", "甜品", "冷饮" -> return "berry"
        "饮品", "乳制品", "饮料" -> return "sky"
        "主食", "米面", "烘焙" -> return "wheat"
        "水果" -> return "rose"
    }
    val n = name.lowercase()
    return when {
        "冰淇淋" in n || "雪糕" in n || "甜" in n || "蛋糕" in n || "巧克力" in n -> "berry"
        "奶" in n || "芝士" in n || "奶酪" in n || "酸奶" in n || "茶" in n || "咖啡" in n || "汁" in n || "可乐" in n -> "sky"
        "鸡" in n || "牛" in n || "猪" in n || "五花肉" in n || "排骨" in n || "肉" in n || "肠" in n || "鱼" in n || "虾" in n || "蛋" in n -> "coral"
        "辣椒" in n || "泡椒" in n || "椒" in n || "酱" in n || "醋" in n || "油" in n || "盐" in n || "料" in n -> "amber"
        "苹果" in n || "香蕉" in n || "橙" in n || "橘" in n || "莓" in n || "葡萄" in n || "瓜" in n || "桃" in n || "梨" in n -> "rose"
        "板栗" in n || "米" in n || "面" in n || "饺" in n || "面包" in n || "吐司" in n || "馒头" in n || "红薯" in n -> "wheat"
        "菜" in n || "萝卜" in n || "葱" in n || "蒜" in n || "笋" in n || "玉米" in n || "番茄" in n || "土豆" in n || "菇" in n -> "mint"
        else -> "slate"
    }
}

internal fun resolveFridgeColorSpec(item: JSONObject): FridgeColorSpec {
    val key = extractManualColorKey(item)
        ?: inferAutoColorKey(item.optString("name"), PocketStore.fact(item, "category"))
    return FRIDGE_COLOR_BY_KEY[key] ?: FRIDGE_COLOR_PALETTE.last()
}

internal fun FridgeColorSpec.resolve(night: Boolean): Color = if (night) nightColor else dayColor

internal fun FridgeColorSpec.resolveText(night: Boolean, inkMain: Color): Color {
    val base = resolve(night)
    return if (night) lerp(base, Color.White, 0.22f) else lerp(base, inkMain, 0.24f)
}

internal fun FridgeColorSpec.resolveGlow(night: Boolean): Color =
    if (night) lerp(nightColor, Color.White, 0.14f) else dayColor

internal fun Color.fridgeReadableOnTint(tokens: UiSkinTokens): Color =
    lerp(this, tokens.colors.inkPrimary, if (tokens.night) 0.36f else 0.08f)

internal fun fridgeZoneDotColor(
    location: String,
    night: Boolean,
    warnColor: Color = FRIDGE_WARN_FALLBACK,
): Color = when (location) {
    "冷冻" -> if (night) Color(0xFF64B5F6) else Color(0xFF2B87D3)
    "冷藏" -> if (night) Color(0xFF4ED1B2) else Color(0xFF1F9D85)
    "常温" -> if (night) Color(0xFFE0B16B) else Color(0xFFC48636)
    "待确认" -> warnColor
    else -> if (night) Color(0xFF99A8B8) else Color(0xFF7B8A9B)
}

internal fun parseDelimitedTokens(raw: String): List<String> =
    raw.split(',', '，', '、', ';', '；', '\n')
        .map { it.trim().removePrefix("#").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("color:", ignoreCase = true) }
        .distinct()

internal fun isItemDepleted(item: JSONObject): Boolean =
    runCatching { BigDecimal(item.optString("quantity", "0")).signum() <= 0 }.getOrDefault(false)

internal fun formatFridgeQuantityDisplay(item: JSONObject, isWish: Boolean): Pair<String, String> {
    val qtyRaw = PocketStore.fact(item, "quantity").trim()
    val unit = PocketStore.fact(item, "unit").trim()
    val mode = PocketStore.fact(item, "quantity_mode").ifBlank { "exact" }
    val label = PocketStore.fact(item, "quantity_label").trim()
    val packSpec = PocketStore.fact(item, "pack_spec").trim()

    if (isWish) {
        val main = if (qtyRaw.isEmpty()) "待定" else "$qtyRaw $unit".trim()
        return main to packSpec
    }

    val bd = runCatching { BigDecimal(qtyRaw) }.getOrNull()
    if (bd != null && bd.signum() <= 0) {
        return "已用完" to packSpec
    }

    if (mode == "approx" && label.isNotEmpty()) {
        val isPlaceholder = (qtyRaw == "1" || qtyRaw == "1.0" || qtyRaw.isEmpty()) && (unit == "份" || unit.isEmpty())
        val main = if (isPlaceholder) label else "$label · $qtyRaw$unit"
        return main to packSpec
    }

    val main = if (qtyRaw.isEmpty()) "待定" else "$qtyRaw $unit".trim()
    return main to packSpec
}

internal fun fridgeEventKindLabel(kind: String): String = when (kind) {
    "opening_balance" -> "期初盘点"
    "purchase", "fulfill" -> "买入"
    "consume" -> "用掉"
    "discard" -> "丢弃"
    "adjust" -> "编辑"
    "reverse" -> "撤回"
    "wish_add" -> "加入待购"
    "wish_edit" -> "改待购"
    "wish_remove" -> "移待购"
    else -> "记录"
}

internal fun fridgeEventKindColor(kind: String, tokens: UiSkinTokens): Color = when (kind) {
    "purchase", "fulfill", "opening_balance" -> tokens.colors.live
    "consume" -> if (tokens.night) FRIDGE_CONSUME_NIGHT else FRIDGE_CONSUME_DAY
    "discard" -> tokens.colors.danger
    "wish_add", "wish_edit" -> tokens.colors.runningAccent
    "adjust" -> tokens.colors.warn
    "reverse", "wish_remove" -> tokens.colors.accent
    else -> tokens.colors.accent
}

internal fun fridgeEventQuantityText(event: JSONObject): String? {
    val unit = PocketStore.fact(event, "unit").trim()
    val deltaRaw = PocketStore.fact(event, "delta").trim()
    if (deltaRaw.isNotEmpty()) {
        val bd = runCatching { BigDecimal(deltaRaw) }.getOrNull()
        if (bd != null && bd.signum() != 0) {
            val signed = (if (bd.signum() > 0) "+" else "") + PocketStore.qty(bd)
            return if (unit.isNotEmpty()) "$signed $unit" else signed
        }
    }
    val qtyRaw = PocketStore.fact(event, "quantity").trim()
    if (qtyRaw.isNotEmpty()) {
        val bd = runCatching { BigDecimal(qtyRaw) }.getOrNull()
        if (bd != null && bd.signum() > 0) {
            val clean = PocketStore.qty(bd)
            return if (unit.isNotEmpty()) "$clean $unit" else clean
        }
    }
    return null
}
