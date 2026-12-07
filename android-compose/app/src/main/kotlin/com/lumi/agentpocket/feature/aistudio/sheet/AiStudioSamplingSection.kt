package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import kotlin.math.roundToInt
import androidx.compose.runtime.MutableState

@Composable
internal fun AiStudioSamplingSection(
    temperatureState: MutableState<Float?>,
    topPState: MutableState<Float?>,
    maxOutputTextState: MutableState<String>,
    parsedMaxOutput: Int?,
    editable: Boolean,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    tokens: AdaptiveSheetTokens,
    fieldShape: Shape,
    fieldColors: TextFieldColors
) {
    var temperature by temperatureState
    var topP by topPState
    var maxOutputText by maxOutputTextState
    val skinTokens = tokens.skinTokens
    val surfaceProvider = LocalPocketSurfaceProvider.current
    val accent = skinTokens.accent
    val inkMain = skinTokens.inkPrimary
    val inkSub = skinTokens.inkSecondary
    val edge = skinTokens.divider

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        AiStudioSectionTitle(
            title = stringResource(R.string.aistudio_sampling_title),
            subtitle = stringResource(R.string.aistudio_sampling_sub),
            inkMain = inkMain,
            inkSub = inkSub
        )

        val cardMod = with(surfaceProvider) {
            Modifier
                .fillMaxWidth()
                .cardSurface(tokens = skinTokens)
        }
        Column(
            modifier = cardMod.padding(horizontal = 12.dp, vertical = 11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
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
                edge = edge,
                onValueChange = { temperature = it }
            )

            HorizontalDivider(thickness = 0.75.dp, color = edge)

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
                edge = edge,
                onValueChange = { topP = it }
            )

            HorizontalDivider(thickness = 0.75.dp, color = edge)

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Max Output Length",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = inkMain,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = parsedMaxOutput?.toString() ?: stringResource(R.string.aistudio_web_default),
                        fontSize = 11.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = if (parsedMaxOutput != null) accent else inkSub
                    )
                }
                OutlinedTextField(
                    value = maxOutputText,
                    onValueChange = { raw ->
                        val digits = raw.filter { it.isDigit() }.take(7)
                        maxOutputText = digits
                    },
                    enabled = editable,
                    singleLine = true,
                    placeholder = {
                        Text(
                            text = stringResource(R.string.aistudio_max_output_hint),
                            fontSize = 12.sp,
                            color = inkSub.copy(alpha = 0.72f)
                        )
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = fieldShape,
                    colors = fieldColors,
                    modifier = Modifier.fillMaxWidth()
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
    edge: Color,
    onValueChange: (Float) -> Unit
) {
    val sliderVal = (value ?: defaultValue).coerceIn(valueRange.start, valueRange.endInclusive)
    val displayVal = value?.let { String.format(Locale.US, "%.2f", it) } ?: stringResource(R.string.aistudio_web_default)

    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = displayVal,
                fontSize = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = if (value != null) FontWeight.SemiBold else FontWeight.Normal,
                color = if (value != null) accent else inkSub
            )
        }
        Slider(
            value = sliderVal,
            onValueChange = { raw ->
                val snapped = ((raw * 20f).roundToInt() / 20f)
                    .coerceIn(valueRange.start, valueRange.endInclusive)
                onValueChange(snapped)
            },
            valueRange = valueRange,
            steps = steps,
            enabled = enabled,
            colors = SliderDefaults.colors(
                thumbColor = accent,
                activeTrackColor = accent,
                inactiveTrackColor = edge
            ),
            modifier = Modifier.fillMaxWidth()
        )
    }
}
