package com.lumi.agentpocket

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

private val linkLabel = Regex("""\[([^\[\]]+)]\(""")

internal fun formatPreviewMarkdown(raw: String, strongColor: Color, codeColor: Color, codeBg: Color): AnnotatedString {
    val line = PocketModels.flattenPreview(raw)
    if (line.none { it in "*_`~[\\" }) return AnnotatedString(line)

    val bold = SpanStyle(fontWeight = FontWeight.Bold, color = strongColor)
    val italic = SpanStyle(fontStyle = FontStyle.Italic)
    val strike = SpanStyle(textDecoration = TextDecoration.LineThrough)
    val code = SpanStyle(fontFamily = FontFamily.Monospace, color = codeColor, background = codeBg)
    return buildAnnotatedString {
        // Each link label has its own emphasis stack. Code spans keep their contents literal.
        fun appendInline(start: Int, end: Int) {
            val open = ArrayDeque<String>()
            var i = start
            while (i < end) {
                val c = line[i]
                when {
                    c == '\\' && i + 1 < end && line[i + 1] in "*_`~[]()\\" -> {
                        append(line[i + 1])
                        i += 2
                    }
                    c == '`' -> {
                        val close = line.indexOf('`', i + 1).takeIf { it in i + 1 until end } ?: end
                        withStyle(code) { append(line, i + 1, close) }
                        i = close + 1
                    }
                    c == '[' -> {
                        val label = linkLabel.matchAt(line, i)
                        if (label == null || label.range.last >= end) {
                            append(line[i++])
                            continue
                        }
                        val range = label.groups[1]!!.range
                        appendInline(range.first, range.last + 1)
                        i = label.range.last + 1
                        var depth = 1
                        while (i < end && depth > 0) {
                            when (line[i++]) {
                                '(' -> depth++
                                ')' -> depth--
                                '\\' -> if (i < end) i++
                            }
                        }
                        if (depth > 0 && line.endsWith('…')) append('…')
                    }
                    c == '*' || c == '_' || c == '~' -> {
                        var after = i + 1
                        while (after < end && line[after] == c) after++
                        val beforeChar = line.getOrNull(i - 1)
                        val afterChar = line.getOrNull(after)
                        val identifier = c == '_' && beforeChar.isAsciiWord() && afterChar.isAsciiWord()
                        val product = c == '*' && beforeChar?.isDigit() == true && afterChar?.isDigit() == true
                        if (identifier || product) {
                            append(line, i, after)
                            i = after
                            continue
                        }
                        // Close innermost spans first, so *** can close italic and bold together.
                        while (i < after && beforeChar?.isWhitespace() == false) {
                            val top = open.lastOrNull() ?: break
                            if (top.first() != c || top.length > after - i) break
                            i += top.length
                            open.removeLast()
                            pop()
                        }
                        val canOpen = after < end && afterChar?.isWhitespace() == false && afterChar != '…'
                        while (i < after) {
                            val pair = after - i >= 2
                            if (!pair && c != '*' || !canOpen) {
                                if ((!pair && c != '*') || (after < end && afterChar != '…')) append(line, i, after)
                                break
                            }
                            val token = if (pair) line.substring(i, i + 2) else "*"
                            open.addLast(token)
                            pushStyle(when (token) {
                                "*" -> italic
                                "~~" -> strike
                                else -> bold
                            })
                            i += token.length
                        }
                        i = after
                    }
                    else -> append(line[i++])
                }
            }
            repeat(open.size) { pop() }
        }
        appendInline(0, line.length)
    }
}

private fun Char?.isAsciiWord() = this != null && (this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9')

@Composable
internal fun rememberPreviewMarkdown(preview: String, night: Boolean, primaryInk: Color): AnnotatedString {
    val tokens = LocalUiSkinTokens.current
    val strong = if (!tokens.capabilities.floatingChrome) tokens.colors.inkPrimary else primaryInk
    val code = if (!tokens.capabilities.floatingChrome) tokens.colors.sealAccent else primaryInk
    val bg = if (!tokens.capabilities.floatingChrome) tokens.colors.insetBg else primaryInk.copy(alpha = if (night) 0.16f else 0.085f)
    return remember(preview, strong, code, bg) { formatPreviewMarkdown(preview, strong, code, bg) }
}
