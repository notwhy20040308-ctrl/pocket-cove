package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*
import com.lumi.agentpocket.R

internal typealias IdeaThemeStyle = PanelStyle

@Composable
internal fun rememberIdeaThemeStyle(night: Boolean, palette: String): IdeaThemeStyle {
    val adaptive = rememberAdaptiveSheetTokens(night, palette)
    val skinTokens = adaptive.skinTokens
    val tokens = LocalThemeDocument.current?.tokens
    return remember(tokens, night, palette, adaptive, skinTokens) {
        val colors = if (night) tokens?.dark else tokens?.light
        val muted = colors?.muted?.let(::Color) ?: adaptive.inkSub
        IdeaThemeStyle(
            colors?.surface?.let(::Color) ?: skinTokens.modalBg,
            colors?.ink?.let(::Color) ?: adaptive.inkMain,
            muted, colors?.accent?.let(::Color) ?: adaptive.accent,
            colors?.divider?.let(::Color) ?: muted.copy(alpha = .26f),
            (tokens?.titleSp ?: 18).sp, (tokens?.bodySp ?: 14).sp,
            (tokens?.insetDp ?: 12).dp, (tokens?.gapDp ?: 8).dp,
            (tokens?.radiusDp ?: if (skinTokens.floatingChrome) 22 else 8).dp,
            tokens?.treatment != ThemeTreatment.Plain
        )
    }
}

@Composable
internal fun ThemeIdeaPanes(
    container: IdeaContainer, hasSelection: Boolean, list: @Composable () -> Unit,
    detail: @Composable () -> Unit, modifier: Modifier = Modifier
) {
    if (container == IdeaContainer.Split) {
        Row(modifier.fillMaxSize()) {
            Box(Modifier.weight(.44f).fillMaxHeight()) { list() }
            Box(Modifier.weight(.56f).fillMaxHeight()) { detail() }
        }
    } else Box(modifier.fillMaxSize()) { if (hasSelection) detail() else list() }
}

@Composable
internal fun ThemeIdeaRow(
    page: IdeaPage, style: IdeaThemeStyle, idea: BacklogModels.IdeaItem, onSelect: () -> Unit,
    onCopy: (() -> Unit)?, copied: Boolean = false, modifier: Modifier = Modifier
) {
    val parts = page.row.filter { part ->
        when (part) {
            IdeaRowPart.Copy -> onCopy != null
            IdeaRowPart.Preview -> !idea.originalText.isNullOrBlank() && idea.originalText.trim() != idea.title.trim()
            else -> true
        }
    }
    val copyIndex = parts.indexOf(IdeaRowPart.Copy)
    Row(modifier.fillMaxWidth().clickable(onClick = onSelect).padding(vertical = style.gap / 2),
        horizontalArrangement = Arrangement.spacedBy(style.gap), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun TextGroup(fields: List<IdeaRowPart>) {
            if (fields.isEmpty()) return
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(style.gap / 2)) {
                fields.forEach { field ->
                    when (field) {
                        IdeaRowPart.Id -> Text(idea.id, color = style.muted, fontSize = style.bodySize)
                        IdeaRowPart.Title -> Text(idea.title, color = style.ink, fontSize = style.titleSize,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IdeaRowPart.Preview -> Text(idea.originalText.orEmpty(), color = style.muted, fontSize = style.bodySize,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        IdeaRowPart.Copy -> Unit
                    }
                }
            }
        }
        if (copyIndex < 0) TextGroup(parts) else {
            TextGroup(parts.take(copyIndex))
            val copyDesc = if (copied) stringResource(R.string.common_copied) else stringResource(R.string.hub_drawer_cd_copy_item, idea.title)
            IconButton(onClick = requireNotNull(onCopy), modifier = Modifier.semantics {
                contentDescription = copyDesc
            }) {
                if (copied) Icon(Icons.Rounded.Check, null, tint = style.accent) else IdeaCopyIcon(style.accent)
            }
            TextGroup(parts.drop(copyIndex + 1))
        }
    }
}

@Composable
internal fun ThemeIdeaDetail(
    page: IdeaPage, style: IdeaThemeStyle, title: @Composable () -> Unit,
    body: @Composable () -> Unit, actions: @Composable () -> Unit, modifier: Modifier = Modifier
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(style.gap)) {
        page.detail.forEach { part ->
            when (part) {
                IdeaDetailPart.Title -> title()
                IdeaDetailPart.Body -> body()
                IdeaDetailPart.Actions -> actions()
            }
        }
    }
}
