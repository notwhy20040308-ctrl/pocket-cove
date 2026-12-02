package com.lumi.agentpocket

import org.json.JSONArray
import org.json.JSONObject

internal object BacklogJson {
    fun optStr(obj: JSONObject, key: String, fallback: String = ""): String =
        if (obj.isNull(key)) fallback else obj.optString(key, fallback).trim()

    fun optNullableStr(obj: JSONObject, key: String): String? =
        if (!obj.has(key) || obj.isNull(key)) null else obj.optString(key, "").trim().ifBlank { null }

    fun optLongAny(obj: JSONObject?, vararg keys: String, default: Long = 0L): Long {
        if (obj == null) return default
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) return obj.optLong(k, default)
        }
        return default
    }

    fun optIntAny(obj: JSONObject?, vararg keys: String, default: Int = 0): Int {
        if (obj == null) return default
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) return obj.optInt(k, default)
        }
        return default
    }

    fun optBoolNullable(obj: JSONObject?, vararg keys: String): Boolean? {
        if (obj == null) return null
        for (k in keys) {
            if (obj.has(k) && !obj.isNull(k)) return obj.optBoolean(k, false)
        }
        return null
    }

    fun parseStringList(arr: JSONArray?): List<String> {
        if (arr == null || arr.length() == 0) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val v = arr.optString(i, "").trim()
                if (v.isNotEmpty()) add(v)
            }
        }
    }
}
