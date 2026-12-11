package com.lumi.agentpocket.ui.components.controls

import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

/**
 * Skin-native text input primitive backed by [LocalUiSurfaceProvider.inputFieldSurface] and
 * [LocalUiSkinTokens] shapes/colors. Eliminates raw Material3 OutlinedTextField chrome across skins.
 */
@Composable
public fun PocketTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    textStyle: TextStyle? = null,
) {
    val tokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()

    val effectiveTextColor = if (enabled) {
        tokens.colors.inkPrimary
    } else {
        tokens.colors.inkSecondary.copy(alpha = 0.65f)
    }
    val resolvedTextStyle = (textStyle ?: TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontFamily = tokens.typography.bodyFont,
    )).copy(color = effectiveTextColor)

    val cursorColor = if (isError) tokens.colors.danger else tokens.colors.accent
    val labelColor = when {
        isError -> tokens.colors.danger
        focused -> tokens.colors.accent
        else -> tokens.colors.inkSecondary
    }
    val inputSurfaceMod = with(provider) {
        Modifier.inputFieldSurface(tokens = tokens, focused = focused)
    }.let { base ->
        if (isError) {
            base.border(1.25.dp, tokens.colors.danger, tokens.shapes.input)
        } else {
            base
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                fontFamily = tokens.typography.metaFont,
                fontWeight = FontWeight.SemiBold,
                color = labelColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth(),
            enabled = enabled,
            readOnly = readOnly,
            textStyle = resolvedTextStyle,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            visualTransformation = visualTransformation,
            interactionSource = interactionSource,
            cursorBrush = SolidColor(cursorColor),
            decorationBox = { innerTextField ->
                Row(
                    verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .then(inputSurfaceMod)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    if (leadingIcon != null) {
                        Box(contentAlignment = Alignment.Center) { leadingIcon() }
                    }
                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = if (singleLine) Alignment.CenterStart else Alignment.TopStart,
                    ) {
                        if (value.isEmpty() && !placeholder.isNullOrBlank()) {
                            Text(
                                text = placeholder,
                                fontSize = resolvedTextStyle.fontSize,
                                lineHeight = resolvedTextStyle.lineHeight,
                                fontFamily = resolvedTextStyle.fontFamily,
                                color = tokens.colors.inkSecondary.copy(alpha = 0.72f),
                                maxLines = if (singleLine) 1 else maxLines,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                    if (trailingIcon != null) {
                        Box(contentAlignment = Alignment.Center) { trailingIcon() }
                    }
                }
            },
        )
        if (!supportingText.isNullOrBlank()) {
            Text(
                text = supportingText,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                fontFamily = tokens.typography.metaFont,
                color = if (isError) tokens.colors.danger else tokens.colors.inkSecondary,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
        }
    }
}
