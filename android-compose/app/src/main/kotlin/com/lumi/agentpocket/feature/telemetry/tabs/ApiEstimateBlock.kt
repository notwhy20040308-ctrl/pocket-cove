package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ApiEstimateBlock(
    estimate: ApiTokenEstimate,
    primary: Color,
    secondary: Color,
    session: Boolean = false
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        val label = if (session) R.string.api_estimate_session else R.string.api_estimate_period
        Text(stringResource(label), color = primary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        val usd = estimate.usd
        if (usd != null) {
            val dollars = if (estimate.priced < estimate.total) R.string.api_estimate_partial else R.string.api_estimate_usd
            Text(
                stringResource(dollars, ApiTokenEstimate.amount(usd)),
                color = primary, fontSize = 21.sp, lineHeight = 27.sp, fontWeight = FontWeight.Bold
            )
            estimate.cny?.let {
                Text(
                    stringResource(R.string.api_estimate_cny, ApiTokenEstimate.amount(it)),
                    color = primary, fontSize = 15.sp
                )
                Text(stringResource(R.string.api_estimate_fx, estimate.fxDate.orEmpty()), color = secondary, fontSize = 12.sp)
            }
        } else {
            Text(stringResource(R.string.api_estimate_missing), color = secondary, fontSize = 13.sp)
        }
        Text(
            stringResource(R.string.api_estimate_coverage, estimate.priced, estimate.total),
            color = secondary, fontSize = 12.sp, lineHeight = 17.sp
        )
    }
}
