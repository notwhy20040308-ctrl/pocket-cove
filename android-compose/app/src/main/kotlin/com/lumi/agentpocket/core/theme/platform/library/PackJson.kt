package com.lumi.agentpocket

import kotlinx.serialization.json.Json
import org.json.JSONArray
import org.json.JSONObject

/** Parse one strict UTF-8 object with bounded nesting and unique keys on Android and the JVM. */
internal fun parsePackJson(bytes: ByteArray, file: String): JSONObject {
    requirePack(bytes.size in 1..MAX_PACK_JSON_BYTES, PackProblem.EntrySize, file)
    return try {
        PackJson(bytes.strictUtf8()).read()
    } catch (e: Exception) {
        failPack(PackProblem.JsonInvalid, file, cause = e)
    }
}

private class PackJson(private val source: String) {
    private var cursor = 0

    fun read(): JSONObject {
        val root = value(0)
        require(root is JSONObject && peek() == null)
        return root
    }

    private fun peek(): Char? {
        while (source.getOrNull(cursor)?.let { it in " \t\r\n" } == true) cursor++
        return source.getOrNull(cursor)
    }

    private fun take(char: Char): Boolean {
        if (peek() != char) return false
        cursor++
        return true
    }

    private fun value(depth: Int): Any {
        require(depth <= 16)
        return when (peek()) {
            '{' -> {
                cursor++
                val fields = JSONObject()
                if (!take('}')) {
                    do {
                        val key = string()
                        require(!fields.has(key) && take(':'))
                        fields.put(key, value(depth + 1))
                    } while (take(','))
                    require(take('}'))
                }
                fields
            }
            '[' -> {
                cursor++
                val items = JSONArray()
                if (!take(']')) {
                    do {
                        items.put(value(depth + 1))
                    } while (take(','))
                    require(take(']'))
                }
                items
            }
            '"' -> string()
            't' -> literal("true", true)
            'f' -> literal("false", false)
            'n' -> literal("null", JSONObject.NULL)
            else -> number()
        }
    }

    private fun string(): String {
        require(take('"'))
        val start = cursor - 1
        while (cursor < source.length) {
            val char = source[cursor++]
            require(char >= ' ')
            when (char) {
                '"' -> return Json.decodeFromString<String>(source.substring(start, cursor))
                '\\' -> require(source.getOrNull(cursor++)?.let { it in "\"\\/bfnrtu" } == true)
            }
        }
        throw IllegalArgumentException("Unterminated string")
    }

    private fun literal(text: String, result: Any): Any {
        require(source.startsWith(text, cursor))
        cursor += text.length
        return result
    }

    private fun number(): Number {
        val start = cursor
        while (source.getOrNull(cursor)?.let { it in "-0123456789.Ee+" } == true) cursor++
        val token = source.substring(start, cursor)
        require(jsonNumber.matches(token))
        return token.toLongOrNull() ?: token.toDouble().also { require(it.isFinite()) }
    }

    companion object {
        private val jsonNumber = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")
    }
}

internal fun JSONObject.packString(key: String, scope: String): String =
    (opt(key) as? String) ?: failPack(PackProblem.ExpectedString, "$scope.$key")

internal fun JSONObject.packObject(key: String, scope: String): JSONObject =
    optJSONObject(key) ?: failPack(PackProblem.ExpectedObject, "$scope.$key")

internal fun JSONObject.packNumber(key: String, scope: String): Double =
    (opt(key) as? Number)?.toDouble() ?: failPack(PackProblem.ExpectedNumber, "$scope.$key")
