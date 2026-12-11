package com.lumi.agentpocket

import android.text.TextUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun ArchitectureChapter(
    content: ArchitectureModels.SectionContent,
    night: Boolean,
    palette: String = "mint",
    modifier: Modifier,
    onFailure: () -> Unit,
) {
    val context = LocalContext.current
    val paletteClass = when (palette) {
        "sky" -> "pal-sky"
        "cream" -> "pal-cream"
        else -> "pal-mint"
    }
    val bgColor = when {
        night -> 0xff0c1218.toInt()
        palette == "sky" -> 0xfff2f6fc.toInt()
        palette == "cream" -> 0xfffbf7f2.toInt()
        else -> 0xfff3f7f6.toInt()
    }
    val chapterHtml = remember(content.section.id, content.computedSha256, night, paletteClass) {
        runCatching {
            val template = context.applicationContext.assets
                .open("architecture-reader/reader.html")
                .bufferedReader()
                .use { it.readText() }
            template
                .replace("READER_THEME", if (night) "dark" else "light")
                .replace("READER_PALETTE", paletteClass)
                .replace("READER_MARKDOWN", TextUtils.htmlEncode(content.markdown))
        }.getOrNull()
    }
    if (chapterHtml == null) {
        LaunchedEffect(content.section.id, content.computedSha256) {
            onFailure()
        }
        return
    }
    OfflineSandboxWebView(
        profile = SandboxProfile.ARCHITECTURE_CHAPTER,
        documentHtml = chapterHtml,
        stableKey = "${content.section.id}:${content.computedSha256}:$night:$paletteClass",
        backgroundColorArgb = bgColor,
        modifier = modifier,
        enablePinchZoom = false,
        useWideViewPort = false,
        onRenderFailure = onFailure,
    )
}
