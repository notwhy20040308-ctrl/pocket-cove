package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
internal fun StudioStreamFields(
    policy: StreamPolicy,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    palette: String,
    enabled: Boolean,
    modifier: Modifier,
    onChange: (StreamPolicy) -> Unit
) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        StudioStreamPicker(
            "form", R.string.studio_stream_form, policy.form,
            listOf(
                StreamPolicy.Form.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Form.BUBBLES to R.string.studio_stream_bubbles,
                StreamPolicy.Form.TERMINAL to R.string.studio_stream_terminal,
                StreamPolicy.Form.JOURNAL to R.string.studio_stream_journal,
                StreamPolicy.Form.READER to R.string.studio_stream_reader
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(form = it)) }
        StudioStreamPicker(
            "density", R.string.studio_stream_density, policy.density,
            listOf(
                StreamPolicy.Density.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Density.COMPACT to R.string.studio_stream_compact,
                StreamPolicy.Density.COMFORTABLE to R.string.studio_stream_comfortable
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(density = it)) }
        StudioStreamPicker(
            "process", R.string.studio_stream_process, policy.process,
            listOf(
                StreamPolicy.Process.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Process.INLINE to R.string.studio_stream_inline,
                StreamPolicy.Process.CAPSULE to R.string.studio_stream_capsule,
                StreamPolicy.Process.DETAIL to R.string.studio_stream_detail
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(process = it)) }
        StudioStreamPicker(
            "grouping", R.string.studio_stream_grouping, policy.grouping,
            listOf(
                StreamPolicy.Grouping.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Grouping.COMPACT to R.string.studio_stream_compact,
                StreamPolicy.Grouping.SEPARATE to R.string.studio_stream_separate
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(grouping = it)) }
        StudioStreamPicker(
            "metadata", R.string.studio_stream_metadata, policy.metadata,
            listOf(
                StreamPolicy.Metadata.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Metadata.LEADING to R.string.studio_stream_leading,
                StreamPolicy.Metadata.TRAILING to R.string.studio_stream_trailing
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(metadata = it)) }
        StudioStreamPicker(
            "actions", R.string.studio_stream_actions, policy.actions,
            listOf(
                StreamPolicy.Actions.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Actions.HEADER to R.string.studio_stream_header,
                StreamPolicy.Actions.FOOTER to R.string.studio_stream_footer
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(actions = it)) }
        StudioStreamPicker(
            "rhythm", R.string.studio_stream_rhythm, policy.rhythm,
            listOf(
                StreamPolicy.Rhythm.NATIVE to R.string.studio_stream_native,
                StreamPolicy.Rhythm.INSTANT to R.string.studio_stream_instant,
                StreamPolicy.Rhythm.SMOOTH to R.string.studio_stream_smooth,
                StreamPolicy.Rhythm.FADE to R.string.studio_stream_fade
            ), tokens, night, palette, enabled
        ) { onChange(policy.copy(rhythm = it)) }
    }
}

@Composable
private fun <E : Enum<E>> StudioStreamPicker(
    field: String,
    @StringRes label: Int,
    selected: E,
    options: List<Pair<E, Int>>,
    tokens: AdaptiveSheetTokens,
    night: Boolean,
    palette: String,
    enabled: Boolean,
    onSelect: (E) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    val labelText = stringResource(label)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(labelText, Modifier.weight(1f), color = tokens.inkMain, style = MaterialTheme.typography.bodyMedium)
        Box {
            TextButton(
                onClick = { expanded = true }, enabled = enabled,
                modifier = Modifier.testTag("studio-stream-field-$field")
            ) {
                Text(stringResource(options.first { it.first == selected }.second), color = tokens.inkMain)
                Icon(Icons.Filled.ArrowDropDown, contentDescription = labelText, tint = tokens.inkSub)
            }
            AdaptiveDropdownMenu(expanded, { expanded = false }, night, palette, paper = !tokens.skinTokens.floatingChrome) {
                for ((value, title) in options) {
                    AdaptiveDropdownMenuItem(
                        label = stringResource(title),
                        modifier = Modifier.testTag("studio-stream-option-$field-${value.name.lowercase()}"),
                        emphasized = selected == value,
                        onClick = {
                            expanded = false
                            onSelect(value)
                        },
                        enabled = enabled
                    )
                }
            }
        }
    }
    HorizontalDivider(thickness = 0.6.dp, color = tokens.edge)
}
