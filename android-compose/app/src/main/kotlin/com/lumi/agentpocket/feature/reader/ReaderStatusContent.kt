package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ReaderTruncatedFootnote(tokens: ReaderSheetVisualTokens) {
    Text(
        text = stringResource(R.string.chat_reader_truncated_footnote),
        fontSize = 11.sp,
        lineHeight = 15.sp,
        color = tokens.inkSecondary,
        modifier = Modifier.padding(horizontal = 2.dp)
    )
}

@Composable
internal fun ReaderLoadingBody(
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(15.dp),
                strokeWidth = 1.8.dp,
                color = tokens.accent
            )
            Text(
                text = stringResource(R.string.chat_reader_loading),
                fontSize = 12.5.sp,
                color = tokens.inkSecondary
            )
        }
    }
}

@Composable
internal fun ReaderEmptyNote(
    message: String,
    tokens: ReaderSheetVisualTokens,
    modifier: Modifier = Modifier
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Text(
            text = message,
            fontSize = 12.5.sp,
            color = tokens.inkSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 20.dp)
        )
    }
}

internal data class ReaderErrorPresentation(
    val title: String,
    val detail: String,
    val showRetry: Boolean
)

internal fun resolveReaderErrorPresentation(
    reason: ReaderUnavailableReason,
    errorCode: String,
    detail: String,
    isDiff: Boolean,
    fallbackTitle: String = ""
): ReaderErrorPresentation {
    val code = errorCode.trim().uppercase(java.util.Locale.ROOT)
    val cleanDetail = detail.trim()
    val (title, defaultDetail) = when (code) {
        "DOCUMENT_FILE_MISSING" -> "文档文件不存在" to "该文件可能尚未生成、已被删除，或消息中仅包含示例路径"
        "DOCUMENT_OUTSIDE_ROOT" -> "文档目录未对网关开放" to "目标文件位于网关允许访问的根目录之外"
        "DOCUMENT_NOT_FOUND" -> "当前消息中未找到该文档引用" to "请返回聊天刷新消息后再试"
        "DOCUMENT_UNSUPPORTED_TYPE" -> "仅支持预览 Markdown / HTML 文档" to "当前阅读器仅支持预览 Markdown（.md / .markdown）与 HTML（.html / .htm）文件"
        "DOCUMENT_FORBIDDEN", "UNAUTHORIZED" -> "无权读取该文档" to "请检查连接设置中的鉴权配置或文件读取权限"
        else -> when (reason) {
            ReaderUnavailableReason.UNAUTHORIZED -> "无权读取该文档" to "请检查连接设置中的鉴权配置"
            ReaderUnavailableReason.NETWORK_OR_SERVER -> "无法连接网关读取文档" to "请确认网关在线且网络畅通后重试"
            ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED -> {
                val fallback = fallbackTitle.ifBlank {
                    if (isDiff) "当前网关暂未返回该文件的行级变更" else "无法读取该文档"
                }
                fallback to ""
            }
        }
    }
    val effectiveDetail = when {
        cleanDetail.isNotEmpty() && code == "DOCUMENT_FILE_MISSING" ->
            "$cleanDetail\n（文件可能尚未生成、已被删除，或仅为示例路径）"
        cleanDetail.isNotEmpty() -> cleanDetail
        else -> defaultDetail
    }
    val showRetry = reason == ReaderUnavailableReason.NETWORK_OR_SERVER ||
        reason == ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED ||
        code == "DOCUMENT_FILE_MISSING"
    return ReaderErrorPresentation(
        title = title,
        detail = effectiveDetail,
        showRetry = showRetry
    )
}

@Composable
internal fun ReaderUnavailableBody(
    reason: ReaderUnavailableReason,
    isDiff: Boolean,
    tokens: ReaderSheetVisualTokens,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String = "",
    errorCode: String = ""
) {
    val fallbackRes = when (reason) {
        ReaderUnavailableReason.UNAUTHORIZED -> R.string.chat_reader_unavailable_auth
        ReaderUnavailableReason.NOT_FOUND_OR_UNSUPPORTED ->
            if (isDiff) R.string.chat_reader_unavailable_diff else R.string.chat_reader_unavailable_doc
        ReaderUnavailableReason.NETWORK_OR_SERVER -> R.string.chat_reader_unavailable_network
    }
    val presentation = resolveReaderErrorPresentation(
        reason = reason,
        errorCode = errorCode,
        detail = detail,
        isDiff = isDiff,
        fallbackTitle = stringResource(fallbackRes)
    )
    val skinTokens = LocalUiSkinTokens.current
    val boxShape: Shape = skinTokens.shapes.card
    val retryShape: Shape = skinTokens.shapes.chip

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.fillMaxWidth()
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .clip(boxShape)
                .background(tokens.viewportBg)
                .border(0.85.dp, tokens.hairlineBorder, boxShape)
                .padding(horizontal = 16.dp, vertical = 18.dp)
        ) {
            Text(
                text = presentation.title,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = tokens.inkPrimary,
                textAlign = TextAlign.Center
            )
            if (presentation.detail.isNotBlank()) {
                Text(
                    text = presentation.detail,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = tokens.inkSecondary,
                    textAlign = TextAlign.Center
                )
            }
            if (presentation.showRetry) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(retryShape)
                        .clickable(role = Role.Button, onClick = onRetry)
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.common_retry),
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = tokens.accent
                    )
                }
            }
        }
    }
}
