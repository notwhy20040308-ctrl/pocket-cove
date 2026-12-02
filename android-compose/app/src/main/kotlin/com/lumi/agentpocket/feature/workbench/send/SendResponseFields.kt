package com.lumi.agentpocket

import org.json.JSONObject

internal fun optNonNullString(obj: JSONObject, key: String): String =
    if (obj.has(key) && !obj.isNull(key)) obj.optString(key, "").trim() else ""

internal fun firstNonBlankField(vararg pairs: Any): String {
    var i = 0
    while (i + 1 < pairs.size) {
        val obj = pairs[i] as JSONObject
        val key = pairs[i + 1] as String
        val v = optNonNullString(obj, key)
        if (v.isNotEmpty()) return v
        i += 2
    }
    return ""
}
