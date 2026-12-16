package com.lumi.agentpocket

import kotlinx.serialization.Serializable
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

@Serializable
data class ApiTokenEstimate(
    val priced: Long,
    val total: Long,
    val usd: Double?,
    val cny: Double?,
    val fxDate: String?
) {
    fun toJson(): JSONObject = JSONObject().put("priced", priced).put("total", total)
        .put("usd", usd).put("cny", cny).put("fxDate", fxDate)

    companion object {
        fun parse(json: JSONObject?): ApiTokenEstimate? {
            json ?: return null
            val priced = json.optLong("priced", -1)
            val total = json.optLong("total", 0)
            if (total <= 0 || priced !in 0..total) return null
            val usd = json.optDouble("usd", Double.NaN).takeIf { priced > 0 && it.isFinite() && it >= 0 }
            val date = (json.opt("fxDate") as? String)?.takeIf { it.isNotBlank() }
            val cny = json.optDouble("cny", Double.NaN).takeIf {
                usd != null && date != null && it.isFinite() && it >= 0
            }
            return ApiTokenEstimate(priced, total, usd, cny, date)
        }

        fun amount(value: Double): String {
            val pattern = if (value > 0 && value < 0.01) "#,##0.00#######" else "#,##0.00"
            return DecimalFormat(pattern, DecimalFormatSymbols.getInstance(Locale.US)).format(value)
        }
    }
}
