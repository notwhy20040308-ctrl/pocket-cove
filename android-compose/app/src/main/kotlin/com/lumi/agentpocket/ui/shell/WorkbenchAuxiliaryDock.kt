package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.lumi.agentpocket.R
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

internal class WorkbenchAuxiliaryDock : ShellAuxiliaryDock {
    private val panels = mutableStateListOf<Panel>()
    val hasPanel: Boolean get() = panels.isNotEmpty()

    override @Composable
    fun Present(kind: ShellAuxiliaryKind, onDismiss: () -> Unit, content: @Composable () -> Unit) {
        val body = rememberUpdatedState(content)
        val dismiss = rememberUpdatedState(onDismiss)
        val origin = rememberUpdatedState(currentCompositionLocalContext)
        val panel = remember(this, kind) { Panel(kind, body, dismiss, origin) }
        DisposableEffect(this, panel) {
            panels.add(panel)
            onDispose { panels.remove(panel) }
        }
    }

    fun dismiss() {
        panels.lastOrNull()?.dismiss?.value?.invoke()
    }

    fun dismissAll() {
        val closing = panels.toList().asReversed()
        panels.clear()
        closing.forEach { it.dismiss.value() }
    }

    @Composable
    fun Body(tokens: UiSkinTokens, night: Boolean) {
        val active = panels.lastOrNull() ?: return
        val dividerColor = shellPaneDividerColor(tokens, night)
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(active.kind.title()),
                    Modifier.weight(1f),
                    color = tokens.colors.inkPrimary,
                    style = MaterialTheme.typography.titleMedium,
                )
                ShellRailIconPill(
                    icon = Icons.Rounded.Close,
                    contentDescription = stringResource(R.string.common_close_panel),
                    tokens = tokens,
                    night = night,
                    onClick = ::dismiss,
                )
            }
            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
            key(active) {
                Box(Modifier.weight(1f).fillMaxSize()) {
                    CompositionLocalProvider(active.origin.value) { active.body.value.invoke() }
                }
            }
        }
    }

    private class Panel(
        val kind: ShellAuxiliaryKind,
        val body: State<@Composable () -> Unit>,
        val dismiss: State<() -> Unit>,
        val origin: State<CompositionLocalContext>,
    )
}

@Composable
internal fun WorkbenchAuxiliaryPane(
    dock: WorkbenchAuxiliaryDock,
    tokens: UiSkinTokens,
    night: Boolean = false,
    modifier: Modifier = Modifier,
) {
    if (!dock.hasPanel) return
    Row(modifier.fillMaxHeight().background(shellPaneColor(tokens, night, elevated = false))) {
        VerticalDivider(
            modifier = Modifier.fillMaxHeight(),
            thickness = if (tokens.capabilities.floatingChrome) 0.75.dp else 0.5.dp,
            color = shellPaneDividerColor(tokens, night),
        )
        Box(Modifier.weight(1f).fillMaxHeight()) { dock.Body(tokens, night) }
    }
}

private fun ShellAuxiliaryKind.title() = when (this) {
    ShellAuxiliaryKind.Reader -> R.string.workbench_shell_reader
    ShellAuxiliaryKind.Inspector -> R.string.workbench_shell_inspector
    ShellAuxiliaryKind.Outline -> R.string.workbench_shell_outline
    ShellAuxiliaryKind.Telemetry -> R.string.workbench_shell_telemetry
}
