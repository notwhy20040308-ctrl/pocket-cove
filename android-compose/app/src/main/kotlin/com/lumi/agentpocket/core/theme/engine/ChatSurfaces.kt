package com.lumi.agentpocket

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.HoverInteraction
import androidx.compose.foundation.interaction.Interaction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.node.DrawModifierNode
import com.lumi.agentpocket.skin.glass.GlassMaterialSource
import kotlinx.coroutines.launch

internal fun resolveChatFloatingIslandCore(
    night: Boolean,
    palette: String,
    tint: Color = Color.Unspecified,
): Color = GlassMaterialSource.resolve(night = night, palette = palette).floatingIslandCore

internal interface ChatSurfaces {
    val isPaperSurface: Boolean
        get() = false

    fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean): Modifier
}

internal object GlassChatSurfaces : ChatSurfaces {
    override val isPaperSurface: Boolean = false

    override fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean) =
        Modifier.chatBubbleGlass(shape, night, user, accent, highlighted)
}

internal object JournalChatSurfaces : ChatSurfaces {
    override val isPaperSurface: Boolean = true

    override fun message(shape: Shape, night: Boolean, user: Boolean, accent: Color, highlighted: Boolean) =
        Modifier.journalEntry(night, user, highlighted)
}

internal val LocalChatSurfaces = staticCompositionLocalOf<ChatSurfaces> { GlassChatSurfaces }

internal data class GlassChromeIndication(val ink: Color) : IndicationNodeFactory {
    override fun create(interactionSource: InteractionSource): Modifier.Node = object : Modifier.Node(), DrawModifierNode {
        private var active by mutableStateOf(false)
        private val wash = Brush.radialGradient(
            0f to ink.copy(alpha = 0.19f), 0.45f to ink.copy(alpha = 0.15f),
            0.75f to ink.copy(alpha = 0.06f), 1f to ink.copy(alpha = 0f),
            center = Offset.Zero, radius = 1f
        )

        override fun onAttach() {
            val interactions = mutableSetOf<Interaction>()
            coroutineScope.launch {
                interactionSource.interactions.collect {
                    when (it) {
                        is PressInteraction.Press, is FocusInteraction.Focus, is HoverInteraction.Enter -> interactions.add(it)
                        is PressInteraction.Release -> interactions.remove(it.press)
                        is PressInteraction.Cancel -> interactions.remove(it.press)
                        is FocusInteraction.Unfocus -> interactions.remove(it.focus)
                        is HoverInteraction.Exit -> interactions.remove(it.enter)
                    }
                    active = interactions.isNotEmpty()
                }
            }
        }

        override fun onDetach() { active = false }

        override fun ContentDrawScope.draw() {
            if (active) withTransform({
                translate(center.x, center.y)
                scale(size.width / 2f, size.height / 2f, Offset.Zero)
            }) { drawCircle(wash, radius = 1f, center = Offset.Zero) }
            drawContent()
        }
    }
}
