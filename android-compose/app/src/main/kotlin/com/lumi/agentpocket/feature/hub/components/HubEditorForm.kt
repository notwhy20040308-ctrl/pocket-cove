package com.lumi.agentpocket

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
internal fun HubEditorForm(
    theme: UiSkinTokens,
    night: Boolean,
    title: String,
    onTitleChange: (String) -> Unit,
    titlePlaceholder: String,
    body: String,
    onBodyChange: (String) -> Unit,
    bodyPlaceholder: String,
    header: @Composable () -> Unit,
    attachments: @Composable () -> Unit,
    attributes: @Composable () -> Unit,
    actions: @Composable () -> Unit
) {
    val density = LocalDensity.current
    val typing = WindowInsets.ime.getBottom(density) > 0
    Column(
        Modifier.fillMaxWidth().fillMaxHeight(if (typing) 1f else 0.84f)
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            // The field scrolls its caret internally. Short windows can also scroll the entire form.
            val bodyHeight = maxOf(maxHeight - 200.dp, with(density) { 20.sp.toDp() * 6 + 4.dp })
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                header()
                HubGroupCard(night, theme) {
                    HubComposerTextField(
                        value = title, onValueChange = onTitleChange, placeholder = titlePlaceholder,
                        theme = theme, night = night, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                    HubInsetDivider(night, theme, startInset = 12.dp)
                    HubComposerTextField(
                        value = body, onValueChange = onBodyChange, placeholder = bodyPlaceholder,
                        theme = theme, night = night, fontSize = 14.sp, maxLines = Int.MAX_VALUE,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                            .height(bodyHeight)
                    )
                    HubInsetDivider(night, theme, startInset = 12.dp)
                    attachments()
                }
                attributes()
            }
        }
        actions()
    }
}
