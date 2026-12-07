package com.lumi.agentpocket

import kotlinx.serialization.json.*
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

// Theme v1 only has objects, arrays, strings and numeric values. Bound nesting before
// constructing a tree, and reject duplicate names before a map can erase them.
private class ThemeJson(private val source: String) {
    private var pos = 0

    fun document(): JsonElement {
        val result = value(0)
        space()
        require(pos == source.length)
        return result
    }

    private fun space() {
        while (pos < source.length && source[pos] in " \n\r\t") pos++
    }

    private fun take(c: Char): Boolean {
        space()
        if (source.getOrNull(pos) != c) return false
        pos++
        return true
    }

    private fun string(): String {
        require(take('"'))
        val start = pos - 1
        while (pos < source.length) {
            val c = source[pos++]
            require(c >= ' ')
            if (c == '\\') {
                require(pos < source.length && source[pos++] in "\"\\/bfnrtu")
            } else if (c == '"') {
                return Json.decodeFromString<String>(source.substring(start, pos))
            }
        }
        throw IllegalArgumentException("Unterminated theme string")
    }

    private fun value(depth: Int): JsonElement {
        require(depth <= 6)
        space()
        if (take('{')) {
            val fields = mutableMapOf<String, JsonElement>()
            if (!take('}')) {
                do {
                    val name = string()
                    require(name !in fields && take(':'))
                    fields[name] = value(depth + 1)
                } while (take(','))
                require(take('}'))
            }
            return JsonObject(fields)
        }
        if (take('[')) {
            val elements = mutableListOf<JsonElement>()
            if (!take(']')) {
                do { elements += value(depth + 1) } while (take(','))
                require(take(']'))
            }
            return JsonArray(elements)
        }
        if (source.getOrNull(pos) == '"') return JsonPrimitive(string())
        val start = pos
        while (pos < source.length && source[pos] in "-0123456789.Ee+") pos++
        val token = source.substring(start, pos)
        require(number.matches(token))
        val numeric = token.toBigDecimalOrNull()
        require(numeric != null && numeric >= java.math.BigDecimal.ZERO && numeric <= maxValue)
        return JsonPrimitive(try { numeric.intValueExact() } catch (e: ArithmeticException) {
            throw IllegalArgumentException("Expected an integer", e)
        })
    }

    companion object {
        private val number = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
        private val maxValue = 500.toBigDecimal()
    }
}

private fun JsonElement.fields(vararg allowed: String): JsonObject {
    require(this is JsonObject && keys.all { it in allowed })
    return this
}
private fun JsonElement.stringValue(): String {
    require(this is JsonPrimitive && isString)
    return content
}
private fun JsonObject.integer(key: String, range: IntRange): Int? = get(key)?.let {
    require(it is JsonPrimitive && !it.isString && it.int in range)
    it.int
}
private inline fun <reified E : Enum<E>> wire(name: String): E =
    enumValues<E>().firstOrNull { it.name.replaceFirstChar(Char::lowercaseChar) == name }
        ?: throw IllegalArgumentException("Unsupported theme value: $name")

private inline fun <reified E : Enum<E>> JsonObject.choice(key: String): E? =
    get(key)?.let { wire<E>(it.stringValue()) }

private inline fun <reified E : Enum<E>> JsonObject.parts(key: String, vararg required: E): List<E> {
    val array = get(key) ?: return enumValues<E>().toList()
    require(array is JsonArray)
    val parts = array.map { wire<E>(it.stringValue()) }
    require(parts.toSet().size == parts.size && required.all { it in parts })
    return parts
}

private fun JsonElement.palette(): ThemePaletteOverrides {
    val fields = fields("surface", "ink", "muted", "accent", "divider")
    fun color(name: String) = fields[name]?.stringValue()?.let {
        require(Regex("#[0-9A-Fa-f]{6}").matches(it))
        it.substring(1).toInt(16) or (0xff shl 24)
    }
    return ThemePaletteOverrides(color("surface"), color("ink"), color("muted"), color("accent"), color("divider"))
}

internal fun parseThemeDocument(bytes: ByteArray): ThemeDocument {
    require(bytes.size in 1..65536)
    val text = try { Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString() }
        catch (e: CharacterCodingException) { throw IllegalArgumentException("Invalid UTF-8 theme", e) }
    val root = ThemeJson(text).document().fields("schemaVersion", "id", "version", "label", "tokens", "pages")
    require(root.integer("schemaVersion", 1..1) == 1)
    fun required(key: String) = requireNotNull(root[key]).stringValue()
    val id = required("id")
    val version = required("version")
    val label = required("label")
    require(Regex("[a-z][a-z0-9-]{0,63}").matches(id))
    require(Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(version))
    require(label.codePointCount(0, label.length) in 1..80)
    val pages = requireNotNull(root["pages"]).fields("project.ideas")
    val page = requireNotNull(pages["project.ideas"]).fields("entry", "compact", "wide", "row", "detail")
    val compact = page.choice<IdeaContainer>("compact") ?: IdeaContainer.Drawer
    require(compact != IdeaContainer.Split)
    val ideas = IdeaPage(page.choice("entry") ?: IdeaEntry.EdgeTab, compact,
        page.choice("wide") ?: IdeaContainer.Split, page.parts("row", IdeaRowPart.Title),
        page.parts("detail", IdeaDetailPart.Body, IdeaDetailPart.Actions))
    val tokens = root["tokens"]?.fields("colors", "type", "space", "shape", "material", "motion")
    val colors = tokens?.get("colors")?.fields("light", "dark")
    val type = tokens?.get("type")?.fields("titleSp", "bodySp")
    val space = tokens?.get("space")?.fields("insetDp", "gapDp")
    val shape = tokens?.get("shape")?.fields("radiusDp")
    val material = tokens?.get("material")?.fields("treatment")
    val motion = tokens?.get("motion")?.fields("transition", "openMs", "closeMs")
    return ThemeDocument(id, version, label, ThemeTokens(
        colors?.get("light")?.palette(), colors?.get("dark")?.palette(),
        type?.integer("titleSp", 16..32), type?.integer("bodySp", 14..24),
        space?.integer("insetDp", 4..24), space?.integer("gapDp", 0..24), shape?.integer("radiusDp", 0..32),
        material?.choice<ThemeTreatment>("treatment"), motion?.choice<ThemeTransition>("transition"),
        motion?.integer("openMs", 0..500), motion?.integer("closeMs", 0..500)
    ), ideas)
}
