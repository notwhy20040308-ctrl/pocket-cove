package com.lumi.agentpocket

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.lumi.agentpocket.core.theme.PocketDialog
import com.lumi.agentpocket.core.theme.ProvideAppLanguageLocals
import java.util.Locale
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens

@Composable
internal fun ArchitectureViewerSheet(
    arch: ArchitectureModels.UiState,
    @Suppress("UNUSED_PARAMETER") night: Boolean,
    @Suppress("UNUSED_PARAMETER") palette: String = "mint",
    onRefresh: () -> Unit,
    onSelectAudience: (ArchitectureModels.Audience) -> Unit,
    onSelectSection: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalUiSkinTokens.current
    val surfaceProvider = LocalUiSurfaceProvider.current
    val isNight = tokens.night
    val activePalette = tokens.palette
    val inkMain = tokens.colors.inkPrimary
    val inkSub = tokens.colors.inkSecondary
    val accent = tokens.colors.accent
    val pillShape = tokens.shapes.chip
    val iconBtnShape = tokens.shapes.control
    val badgeShape = tokens.shapes.badge
    val errorShape = tokens.shapes.card
    val indexBoxShape = tokens.shapes.input
    val warnInk = tokens.colors.warn
    val liveInk = tokens.colors.live
    val opaqueBg = if (tokens.capabilities.floatingChrome) {
        accent.copy(alpha = if (isNight) 0.04f else 0.05f)
            .compositeOver(tokens.colors.modalBg.copy(alpha = 1f))
    } else {
        tokens.colors.modalBg.copy(alpha = 1f)
    }

    var directory by rememberSaveable { mutableStateOf(true) }
    val sections = arch.visibleSections
    val section = arch.activeSectionMeta
    val content = arch.activeContent
    var original by rememberSaveable(section?.id) { mutableStateOf(false) }
    val activeIdx = remember(sections, section?.id) { sections.indexOfFirst { it.id == section?.id } }

    PocketDialog(
        onDismissRequest = { if (directory) onDismiss() else directory = true },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            if (window != null) {
                WindowCompat.setDecorFitsSystemWindows(window, false)
                window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(opaqueBg.toArgb()))
                window.statusBarColor = android.graphics.Color.TRANSPARENT
                window.navigationBarColor = android.graphics.Color.TRANSPARENT
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !isNight
                    isAppearanceLightNavigationBars = !isNight
                }
            }
        }

        ProvideAppLanguageLocals {
            surfaceProvider.ScreenBackdrop(
                tokens = tokens,
                captureContent = false,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                // Skin-driven Top Bar
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (!directory) {
                        val backPillMod = with(surfaceProvider) {
                            Modifier.controlPillSurface(
                                tokens = tokens,
                                shape = pillShape,
                                active = false,
                                tint = accent,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = backPillMod
                                .clickable { directory = true }
                                .padding(start = 6.dp, end = 11.dp, top = 6.dp, bottom = 6.dp)
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                contentDescription = stringResource(R.string.arch_back_to_dir_cd),
                                tint = accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                stringResource(R.string.arch_dir_label),
                                color = inkMain,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f)) {
                        val archTitleDefault = stringResource(R.string.arch_title_default)
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (directory) archTitleDefault else section?.title ?: archTitleDefault,
                                color = inkMain,
                                fontSize = if (directory) 18.sp else 15.5.sp,
                                fontFamily = tokens.typography.titleFont,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            if (directory) {
                                val devBadgeMod = with(surfaceProvider) {
                                    Modifier.tintedBadgeSurface(
                                        tokens = tokens,
                                        tone = accent,
                                        selected = false,
                                        shape = badgeShape,
                                    )
                                }
                                Box(
                                    modifier = devBadgeMod.padding(horizontal = 7.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        stringResource(R.string.arch_dev_badge),
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = accent,
                                    )
                                }
                            }
                        }
                        if (!directory && section != null) {
                            val kindText = localizedArchRenderKind(section.renderKind)
                            val sz = ArchitectureModels.formatByteSize(section.bytes)
                            val verifySuffix = if (content != null && content.integrityVerified) {
                                stringResource(if (content.fromCache) R.string.arch_meta_offline else R.string.arch_meta_verified)
                            } else ""
                            val metaLine = buildString {
                                append(kindText)
                                if (sz.isNotEmpty()) append(" · $sz")
                                append(verifySuffix)
                            }
                            Text(
                                metaLine,
                                color = inkSub,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    if (directory) {
                        val refreshBtnMod = with(surfaceProvider) {
                            Modifier.controlPillSurface(tokens = tokens, shape = iconBtnShape, active = false, tint = tokens.colors.accent)
                        }
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .size(34.dp)
                                .then(refreshBtnMod)
                                .clickable(enabled = !arch.loadingManifest, onClick = onRefresh)
                        ) {
                            if (arch.loadingManifest) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = accent)
                            } else {
                                Icon(
                                    Icons.Rounded.Refresh,
                                    contentDescription = stringResource(R.string.arch_refresh_cd),
                                    tint = inkMain,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }
                    } else if (content != null) {
                        val rawToggleMod = with(surfaceProvider) {
                            Modifier.controlPillSurface(
                                tokens = tokens,
                                shape = pillShape,
                                active = original,
                                tint = accent,
                            )
                        }
                        Box(
                            modifier = rawToggleMod
                                .clickable { original = !original }
                                .padding(horizontal = 11.dp, vertical = 6.dp)
                        ) {
                            Text(
                                text = stringResource(if (original) R.string.arch_toggle_rendered else R.string.arch_toggle_raw),
                                color = if (original) accent else inkMain,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    val closeBtnMod = with(surfaceProvider) {
                        Modifier.controlPillSurface(tokens = tokens, shape = iconBtnShape, active = false, tint = tokens.colors.accent)
                    }
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .then(closeBtnMod)
                            .clickable(onClick = onDismiss)
                    ) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.arch_close_cd),
                            tint = inkMain,
                            modifier = Modifier.size(17.dp),
                        )
                    }
                }

                if (arch.error != null) {
                    val errorMod = with(surfaceProvider) {
                        Modifier.tintedBadgeSurface(
                            tokens = tokens,
                            tone = warnInk,
                            selected = true,
                            shape = errorShape,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .then(errorMod)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(arch.error, Modifier.weight(1f), fontSize = 12.sp, color = inkMain)
                        Text(
                            stringResource(R.string.common_retry),
                            color = accent,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.clickable(onClick = onRefresh)
                        )
                    }
                }

                if (directory) {
                    // Unified recessed segmented control track (clear active/inactive contrast, zero floating-pill clash)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp)
                            .clip(pillShape)
                            .background(tokens.colors.insetBg)
                            .border(0.6.dp, tokens.colors.divider, pillShape)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        ArchitectureModels.Audience.entries.forEach { aud ->
                            val selected = arch.audience == aud
                            val audMod = if (selected) {
                                with(surfaceProvider) {
                                    Modifier
                                        .weight(1f)
                                        .cardSurface(tokens = tokens, elevated = false, accentEdge = null)
                                }
                            } else {
                                Modifier
                                    .weight(1f)
                                    .clip(pillShape)
                            }
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = audMod
                                    .clickable { onSelectAudience(aud) }
                                    .padding(vertical = 8.dp, horizontal = 6.dp)
                            ) {
                                Text(
                                    text = localizedArchAudience(aud),
                                    fontSize = 12.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) accent else inkSub,
                                    maxLines = 1,
                                )
                            }
                        }
                    }

                    val dirListState = rememberLazyListState()
                    val hasHero = arch.manifest != null
                    val dirRowCount = sections.size + if (hasHero) 1 else 0
                    val showDirRail by remember(dirListState, dirRowCount) {
                        derivedStateOf { dirListState.showOverflowFastScroller(dirRowCount, minItems = 3) }
                    }
                    Box(modifier = Modifier.fillMaxSize()) {
                        LazyColumn(
                            state = dirListState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 14.dp,
                                end = if (showDirRail) 26.dp else 14.dp,
                                top = 12.dp,
                                bottom = 14.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            arch.manifest?.let { manifest ->
                                item(key = "hero_baseline") {
                                    val heroMod = with(surfaceProvider) {
                                        Modifier
                                            .fillMaxWidth()
                                            .cardSurface(
                                                tokens = tokens,
                                                elevated = false,
                                                accentEdge = accent,
                                            )
                                    }
                                    Box(modifier = heroMod.padding(14.dp)) {
                                        Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Box(Modifier.size(7.dp).clip(CircleShape).background(liveInk))
                                                Text(
                                                    text = manifest.stage.label.ifBlank { stringResource(R.string.arch_stage_sot) },
                                                    color = inkMain,
                                                    fontSize = 13.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    modifier = Modifier.weight(1f)
                                                )
                                                Text(
                                                    text = stringResource(R.string.arch_chapters_count, sections.size),
                                                    color = accent,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.SemiBold
                                                )
                                            }
                                            if (manifest.stage.principles.isNotEmpty()) {
                                                Text(
                                                    text = manifest.stage.principles.take(3).joinToString(" · "),
                                                    color = inkSub,
                                                    fontSize = 11.5.sp,
                                                    lineHeight = 16.sp
                                                )
                                            }
                                            val commitChip = manifest.baseline.repoCommit.takeIf { it.isNotEmpty() }?.let {
                                                stringResource(R.string.arch_baseline_commit, it)
                                            }
                                            val gwChip = manifest.baseline.gatewayVersion.takeIf { it.isNotEmpty() }?.let {
                                                stringResource(R.string.arch_baseline_gateway, it.substringAfterLast('.'))
                                            }
                                            val appChip = manifest.baseline.androidVersion.takeIf { it.isNotEmpty() }?.let { "App $it" }
                                            val chips = listOfNotNull(commitChip, gwChip, appChip)
                                            if (chips.isNotEmpty()) {
                                                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    chips.forEach { label ->
                                                        val chipMod = with(surfaceProvider) {
                                                            Modifier.codeBlockSurface(tokens = tokens, shape = badgeShape)
                                                        }
                                                        Box(
                                                            modifier = chipMod.padding(horizontal = 8.dp, vertical = 3.dp)
                                                        ) {
                                                            Text(
                                                                label,
                                                                fontSize = 10.5.sp,
                                                                color = inkSub,
                                                                fontWeight = FontWeight.Medium,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            items(sections, key = { it.id }) { item ->
                                val itemCardMod = with(surfaceProvider) {
                                    Modifier
                                        .fillMaxWidth()
                                        .cardSurface(tokens = tokens)
                                }
                                Box(
                                    modifier = itemCardMod
                                        .clickable {
                                            onSelectSection(item.id)
                                            directory = false
                                        }
                                        .padding(horizontal = 14.dp, vertical = 12.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        val idxMod = with(surfaceProvider) {
                                            Modifier
                                                .size(34.dp)
                                                .tintedBadgeSurface(
                                                    tokens = tokens,
                                                    tone = accent,
                                                    selected = false,
                                                    shape = indexBoxShape,
                                                )
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = idxMod
                                        ) {
                                            Text(
                                                text = String.format(Locale.US, "%02d", item.order),
                                                color = accent,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                        }

                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            Text(
                                                text = item.title,
                                                color = inkMain,
                                                fontSize = 15.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            if (item.summary.isNotBlank()) {
                                                Text(
                                                    text = item.summary,
                                                    color = inkSub,
                                                    fontSize = 12.sp,
                                                    maxLines = 2,
                                                    overflow = TextOverflow.Ellipsis,
                                                    lineHeight = 16.5.sp
                                                )
                                            }
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                val kindBadgeMod = with(surfaceProvider) {
                                                    Modifier.codeBlockSurface(tokens = tokens, shape = badgeShape)
                                                }
                                                Box(
                                                    modifier = kindBadgeMod.padding(horizontal = 7.dp, vertical = 2.dp)
                                                ) {
                                                    Text(
                                                        localizedArchRenderKind(item.renderKind),
                                                        fontSize = 10.sp,
                                                        color = inkSub,
                                                        fontWeight = FontWeight.Medium,
                                                    )
                                                }
                                                if (item.hasDiagrams) {
                                                    val diagBadgeMod = with(surfaceProvider) {
                                                        Modifier.tintedBadgeSurface(
                                                            tokens = tokens,
                                                            tone = accent,
                                                            selected = false,
                                                            shape = badgeShape,
                                                        )
                                                    }
                                                    Box(
                                                        modifier = diagBadgeMod.padding(horizontal = 7.dp, vertical = 2.dp)
                                                    ) {
                                                        Text(
                                                            stringResource(R.string.arch_has_diagrams),
                                                            fontSize = 10.sp,
                                                            color = accent,
                                                            fontWeight = FontWeight.SemiBold,
                                                        )
                                                    }
                                                }
                                                val sz = ArchitectureModels.formatByteSize(item.bytes)
                                                if (sz.isNotEmpty()) {
                                                    Text(sz, fontSize = 10.5.sp, color = inkSub)
                                                }
                                            }
                                        }

                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            contentDescription = null,
                                            tint = inkSub,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                        if (showDirRail && sections.isNotEmpty()) {
                            val archFallback = stringResource(R.string.arch_stage_sot)
                            ListFastScroller(
                                rowCount = sections.size,
                                description = stringResource(
                                    R.string.common_fast_scroll_named,
                                    stringResource(R.string.settings_arch_view)
                                ),
                                previewAt = { idx ->
                                    sections.getOrNull(idx)?.let { sec ->
                                        FastScrollPreview(
                                            position = String.format(Locale.US, "%02d", sec.order),
                                            title = sec.title.ifBlank { archFallback }
                                        )
                                    }
                                },
                                listState = dirListState,
                                hasHeaderRow = hasHero,
                                paper = !tokens.capabilities.floatingChrome,
                                night = isNight,
                                palette = activePalette,
                                ink = inkMain,
                                secondary = inkSub,
                                accent = accent,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                } else {
                    // Quick horizontal chapter switcher pill bar
                    if (sections.size > 1) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 14.dp)
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            sections.forEach { sec ->
                                val selected = sec.id == section?.id
                                val chapPillMod = with(surfaceProvider) {
                                    Modifier.controlPillSurface(
                                        tokens = tokens,
                                        shape = pillShape,
                                        active = selected,
                                        tint = accent,
                                    )
                                }
                                Box(
                                    modifier = chapPillMod
                                        .clickable { onSelectSection(sec.id) }
                                        .padding(horizontal = 10.dp, vertical = 5.dp)
                                ) {
                                    Text(
                                        text = "${String.format(Locale.US, "%02d", sec.order)} ${sec.shortTitle}",
                                        color = if (selected) accent else inkSub,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    surfaceProvider.ChromeDivider(tokens)

                    // Main chapter content
                    Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
                        if (content != null && section != null && content.integrityVerified &&
                            section.sha256 == content.computedSha256
                        ) {
                            if (original) {
                                val rawScroll = rememberScrollState()
                                val showRawRail by remember(rawScroll) {
                                    derivedStateOf { ScrollStateFastScrollMath.shouldShow(rawScroll.maxValue) }
                                }
                                val rawBoxMod = with(surfaceProvider) {
                                    Modifier.codeBlockSurface(tokens = tokens, shape = tokens.shapes.card)
                                }
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(horizontal = 12.dp, vertical = 10.dp)
                                        .then(rawBoxMod)
                                ) {
                                    SelectionContainer(
                                        Modifier
                                            .fillMaxSize()
                                            .verticalScroll(rawScroll)
                                            .padding(
                                                start = 14.dp,
                                                top = 14.dp,
                                                end = if (showRawRail) 26.dp else 14.dp,
                                                bottom = 14.dp,
                                            )
                                    ) {
                                        Text(
                                            content.markdown,
                                            color = inkMain,
                                            fontSize = 13.5.sp,
                                            lineHeight = 20.sp,
                                            fontFamily = FontFamily.Monospace
                                        )
                                    }
                                    ScrollStateFastScroller(
                                        scrollState = rawScroll,
                                        description = stringResource(
                                            R.string.common_fast_scroll_named,
                                            section.title.ifBlank { stringResource(R.string.settings_arch_view) }
                                        ),
                                        paper = !tokens.capabilities.floatingChrome,
                                        night = isNight,
                                        secondary = inkSub,
                                        accent = accent,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                            } else {
                                ArchitectureChapter(
                                    content = content,
                                    night = isNight,
                                    palette = activePalette,
                                    modifier = Modifier.fillMaxSize(),
                                    onFailure = { original = true }
                                )
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                if (arch.loadingManifest || (arch.loadingSectionId == section?.id && section != null)) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        CircularProgressIndicator(color = accent)
                                        Text(
                                            stringResource(
                                                R.string.arch_loading_section,
                                                section?.title ?: stringResource(R.string.arch_section_fallback)
                                            ),
                                            color = inkSub,
                                            fontSize = 12.5.sp
                                        )
                                    }
                                } else {
                                    TextButton(onClick = onRefresh) {
                                        Text(
                                            stringResource(
                                                if (content == null) R.string.arch_reload_section
                                                else R.string.arch_digest_changed_refresh
                                            ),
                                            color = accent
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Bottom seamless Prev / Next chapter bar
                    if (activeIdx >= 0 && sections.size > 1) {
                        surfaceProvider.ChromeDivider(tokens)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val prev = sections.getOrNull(activeIdx - 1)
                            val next = sections.getOrNull(activeIdx + 1)
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                if (prev != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(pillShape)
                                            .clickable { onSelectSection(prev.id) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowLeft,
                                            null,
                                            tint = accent,
                                            modifier = Modifier.size(17.dp)
                                        )
                                        Text(
                                            prev.shortTitle,
                                            color = inkMain,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                            Text(
                                "${activeIdx + 1} / ${sections.size}",
                                color = inkSub,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace
                            )
                            Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                                if (next != null) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier
                                            .clip(pillShape)
                                            .clickable { onSelectSection(next.id) }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text(
                                            next.shortTitle,
                                            color = inkMain,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Icon(
                                            Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                                            null,
                                            tint = accent,
                                            modifier = Modifier.size(17.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            }
        }
    }
}

@Composable
private fun localizedArchAudience(aud: ArchitectureModels.Audience): String = when (aud) {
    ArchitectureModels.Audience.HUMAN -> stringResource(R.string.arch_aud_human)
    ArchitectureModels.Audience.ALL -> stringResource(R.string.common_all)
    ArchitectureModels.Audience.AGENT -> stringResource(R.string.arch_aud_agent)
}

@Composable
private fun localizedArchRenderKind(kind: ArchitectureModels.RenderKind): String = when (kind) {
    ArchitectureModels.RenderKind.NARRATIVE -> stringResource(R.string.arch_kind_narrative)
    ArchitectureModels.RenderKind.DIAGRAM -> stringResource(R.string.arch_kind_diagram)
    ArchitectureModels.RenderKind.TREE -> stringResource(R.string.arch_kind_tree)
    ArchitectureModels.RenderKind.MATRIX -> stringResource(R.string.arch_kind_matrix)
    ArchitectureModels.RenderKind.API_TABLE -> stringResource(R.string.arch_kind_api_table)
    ArchitectureModels.RenderKind.QUICK_CARD -> stringResource(R.string.arch_kind_quick_card)
}
