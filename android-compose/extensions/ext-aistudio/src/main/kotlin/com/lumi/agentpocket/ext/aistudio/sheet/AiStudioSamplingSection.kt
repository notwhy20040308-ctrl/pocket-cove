package com.lumi.agentpocket.ext.aistudio.sheet

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ext.aistudio.R
import com.lumi.agentpocket.ui.components.controls.PocketSlider
import com.lumi.agentpocket.ui.components.controls.PocketTextField
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens
import java.util.Locale
import kotlin.math.roundToInt

@Composable
internal fun AiStudioSamplingSection(
    temperatureState: MutableState<Float?>,
    topPState: MutableState<Float?>,
    maxOutputTextState: MutableState<String>,
    parsedMaxOutput: Int?,
    editable: Boolean,
    tokens: UiSkinTokens,
) {
    var temperature by temperatureState
    var topP by topPState
    var maxOutputText by maxOutputTextState
    val surfaceProvider = LocalUiSurfaceProvider.current
    val accent = tokens.colors.accent
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AiStudioSectionTitle(
            title = stringResource(R.string.aistudio_sampling_title),
            subtitle = stringResource(R.string.aistudio_sampling_sub),
            inkMain = inkMain,
            inkSub = inkSub,
        )

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = tokens)
        }
        Column(
            modifier = cardMod.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AiStudioSliderRow(
                label = "Temperature",
                value = temperature,
                defaultValue = 1.0f,
                valueRange = 0.0f..2.0f,
                steps = 39,
                enabled = editable,
                accent = accent,
                inkMain = inkMain,
                inkSub = inkSub,
                onValueChange = { temperature = it },
            )

            surfaceProvider.ChromeDivider(tokens)

            AiStudioSliderRow(
                label = "Top-P",
                value = topP,
                defaultValue = 0.95f,
                valueRange = 0.0f..1.0f,
                steps = 19,
                enabled = editable,
                accent = accent,
                inkMain = inkMain,
                inkSub = inkSub,
                onValueChange = { topP = it },
            )

            surfaceProvider.ChromeDivider(tokens)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "Max Output Length",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkMain,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = parsedMaxOutput?.toString() ?: stringResource(R.string.aistudio_web_default),
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (parsedMaxOutput != null) accent else inkSub,
                    )
                }
                PocketTextField(
                    value = maxOutputText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(7)
                        maxOutputText = digits
                    },
                    enabled = editable,
                    singleLine = true,
                    placeholder = stringResource(R.string.aistudio_max_output_hint),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun AiStudioSliderRow(
    label: String,
    value: Float?,
    defaultValue: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    steps: Int,
    enabled: Boolean,
    accent: Color,
    inkMain: Color,
    inkSub: Color,
    onValueChange: (Float) -> Unit,
) {
    val sliderVal = (value ?: defaultValue).coerceIn(valueRange.start, valueRange.endInclusive)
    val displayVal = value?.let { String.format(Locale.US, "%.2f", it) } ?: stringResource(R.string.aistudio_web_default)

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = displayVal,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (value != null) FontWeight.SemiBold else FontWeight.Normal,
                color = if (value != null) accent else inkSub,
            )
        }
        PocketSlider(
            value = sliderVal,
            onValueChange = { raw ->
                val snapped = ((raw * 20f).roundToInt() / 20f)
                    .coerceIn(valueRange.start, valueRange.endInclusive)
                onValueChange(snapped)
            },
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            accentColor = accent,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
