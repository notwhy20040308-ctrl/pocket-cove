package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

/**
 * Dual-skin tactile document reference pills rendered beneath chat bubbles, turn inspector bodies,
 * and turn process entries whenever a message carries server-projected `documentRefs` (ISS-388 / P-3B2).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DocumentRefChipsRow(
    sessionId: String,
    messageId: String,
    documentRefs: List<PocketModels.DocumentRef>,
    nightMode: Boolean,
    onAccentSurface: Boolean,
    onOpenMarkdownDoc: (ReaderSheetRequest.MessageMarkdownDoc) -> Unit,
    modifier: Modifier = Modifier
) {
    val distinctRefs = remember(documentRefs) {
        documentRefs.distinctBy { it.refIndex }
    }
    if (distinctRefs.isEmpty()) return

    val activeTokens = LocalUiSkinTokens.current
    val provider = LocalUiSurfaceProvider.current
    val skinTokens = if (activeTokens.night == nightMode) {
        activeTokens
    } else {
        remember(provider, nightMode, activeTokens.palette) {
            provider.resolveTokens(night = nightMode, palette = activeTokens.palette)
        }
    }

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        distinctRefs.take(8).forEach { ref ->
            val request = remember(sessionId, messageId, ref) {
                buildMarkdownDocRequestFromRef(sessionId, messageId, ref)
            }
            DocumentRefChip(
                fileName = request.fileName,
                extBadge = formatDocumentRefBadge(ref.ext, ref.docKind),
                nightMode = nightMode,
                skinTokens = skinTokens,
                onAccentSurface = onAccentSurface,
                onClick = { onOpenMarkdownDoc(request) }
            )
        }
    }
}

internal fun formatDocumentRefBadge(rawExt: String?, docKind: String? = null): String {
    val cleaned = rawExt?.trim()?.trimStart('.')?.uppercase(java.util.Locale.ROOT).orEmpty()
    val kind = docKind?.trim()?.lowercase(java.util.Locale.ROOT).orEmpty()
    return when {
        cleaned == "HTML" || cleaned == "HTM" -> "HTML"
        cleaned == "MD" || cleaned == "MARKDOWN" -> "MD"
        cleaned.isEmpty() && kind == "html" -> "HTML"
        cleaned.isEmpty() -> "MD"
        cleaned.length <= 4 -> cleaned
        else -> "DOC"
    }
}

@Composable
private fun DocumentRefChip(
    fileName: String,
    extBadge: String,
    nightMode: Boolean,
    skinTokens: UiSkinTokens,
    onAccentSurface: Boolean,
    onClick: () -> Unit
) {
    val accent = skinTokens.colors.accent
    val shape = skinTokens.shapes.chip
    val badgeShape = skinTokens.shapes.badge
    val bgColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.17f)
        !skinTokens.capabilities.floatingChrome -> skinTokens.colors.badgeBacking.copy(alpha = 0.96f)
        else -> accent.copy(alpha = if (nightMode) 0.14f else 0.085f)
    }
    val borderColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.34f)
        !skinTokens.capabilities.floatingChrome -> accent.copy(alpha = if (nightMode) 0.34f else 0.28f)
        else -> accent.copy(alpha = if (nightMode) 0.34f else 0.22f)
    }
    val badgeBgColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.22f)
        !skinTokens.capabilities.floatingChrome -> accent.copy(alpha = if (nightMode) 0.22f else 0.14f)
        else -> accent.copy(alpha = if (nightMode) 0.24f else 0.16f)
    }
    val badgeInk = when {
        onAccentSurface -> Color.White
        else -> accent
    }
    val textColor = when {
        onAccentSurface -> Color.White.copy(alpha = 0.96f)
        else -> skinTokens.colors.inkPrimary
    }
    val arrowTint = when {
        onAccentSurface -> Color.White.copy(alpha = 0.86f)
        else -> accent
    }
    val openDesc = stringResource(R.string.chat_reader_open_doc_desc, fileName)

    Row(
        modifier = Modifier
            .clip(shape)
            .background(bgColor)
            .border(width = if (skinTokens.capabilities.floatingChrome) 0.75.dp else 0.85.dp, color = borderColor, shape = shape)
            .semantics {
                role = Role.Button
                contentDescription = openDesc
            }
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 8.dp, top = 4.5.dp, bottom = 4.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.5.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .clip(badgeShape)
                .background(badgeBgColor)
                .padding(horizontal = 4.5.dp, vertical = 1.dp)
        ) {
            Text(
                text = extBadge,
                fontSize = 9.5.sp,
                lineHeight = 12.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = badgeInk,
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            text = fileName,
            fontSize = 11.8.sp,
            lineHeight = 15.sp,
            fontFamily = skinTokens.typography.bodyFont,
            fontWeight = FontWeight.Medium,
            color = textColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 216.dp)
        )
        Text(
            text = "↗",
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = arrowTint,
            maxLines = 1
        )
    }
}
