package com.lumi.agentpocket

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousCapsule

internal val LocalOpenAboutLicenses = compositionLocalOf<() -> Unit> { {} }

internal data class OpenSourceCredit(
    val id: String,
    val name: String,
    val license: String,
    @StringRes val descriptionRes: Int,
    @StringRes val noticeRes: Int
)

internal fun aboutOpenSourceCredits(): List<OpenSourceCredit> = listOf(
    OpenSourceCredit(
        id = "compose",
        name = "Jetpack Compose",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_compose_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "material3",
        name = "Material 3",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_m3_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "kotlin",
        name = "Kotlin",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_kotlin_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "kyant",
        name = "Kyant Backdrop & Capsule",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_kyant_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "coil",
        name = "Coil",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_coil_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "markdown-m3",
        name = "Markdown-M3",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_markdown_desc,
        noticeRes = R.string.about_oss_apache2_note
    ),
    OpenSourceCredit(
        id = "commons-compress",
        name = "Apache Commons Compress",
        license = "Apache-2.0",
        descriptionRes = R.string.about_oss_compress_desc,
        noticeRes = R.string.about_oss_apache2_note
    )
)

@Composable
internal fun AboutLicenseSheet(
    night: Boolean,
    palette: String,
    versionName: String,
    versionCode: Long
) {
    val tokens = rememberAdaptiveSheetTokens(night, palette)
    val paper = tokens.paper
    val inkMain = tokens.inkMain
    val inkSub = tokens.inkSub
    val accent = tokens.accent
    val edge = tokens.edge
    val dividerColor = if (paper) edge else edge.copy(alpha = if (night) 0.16f else 0.72f)
    val badgeShape = if (paper) RoundedCornerShape(5.dp) else ContinuousCapsule
    val badgeBg = accent.copy(alpha = if (night) 0.18f else 0.11f)
    val badgeBorder = accent.copy(alpha = if (night) 0.36f else 0.28f)
    val titleFont = if (paper) FontFamily.Serif else FontFamily.Default
    val credits = aboutOpenSourceCredits()
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val showRail by remember(listState) {
        derivedStateOf { listState.showOverflowFastScroller(rowCount = 3, minItems = 2) }
    }
    val appTitle = stringResource(R.string.app_name)
    val licenseTitle = stringResource(R.string.about_section_license)
    val ossTitle = stringResource(R.string.about_section_oss)
    val sectionPreviews = remember(appTitle, licenseTitle, ossTitle) {
        listOf(
            FastScrollPreview("1 / 3", appTitle),
            FastScrollPreview("2 / 3", licenseTitle),
            FastScrollPreview("3 / 3", ossTitle)
        )
    }

    Box(modifier = Modifier.fillMaxSize()) {
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 18.dp, top = 10.dp, end = if (showRail) 26.dp else 18.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Brand Identity & Build Version
        item(key = "about_brand") {
            SettingsCardGroup(night = night, glassEdge = edge) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            fontSize = 20.sp,
                            lineHeight = 25.sp,
                            fontFamily = titleFont,
                            fontWeight = FontWeight.Bold,
                            color = inkMain,
                            modifier = Modifier.weight(1f)
                        )
                        val displayVer = versionName.ifBlank { "1.0" }
                        Box(
                            modifier = Modifier
                                .clip(badgeShape)
                                .background(badgeBg, badgeShape)
                                .border(0.75.dp, badgeBorder, badgeShape)
                                .padding(horizontal = 9.dp, vertical = 3.5.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.about_version_fmt, displayVer, versionCode),
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = accent,
                                style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1
                            )
                        }
                    }
                    Text(
                        text = stringResource(R.string.about_tagline),
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = inkSub
                    )
                }
            }
        }

        // Dual License & Trademark Notice
        item(key = "about_legal") {
            SettingsCardGroup(night = night, glassEdge = edge) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_section_license),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        color = accent
                    )
                    Text(
                        text = stringResource(R.string.about_license_headline),
                        fontSize = 14.5.sp,
                        lineHeight = 20.sp,
                        fontFamily = titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain
                    )
                    Text(
                        text = stringResource(R.string.about_license_body),
                        fontSize = 12.5.sp,
                        lineHeight = 18.5.sp,
                        color = inkSub
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    thickness = 0.75.dp,
                    color = dividerColor
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_section_trademark),
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp,
                        color = accent
                    )
                    Text(
                        text = stringResource(R.string.about_trademark_headline),
                        fontSize = 14.sp,
                        lineHeight = 19.5.sp,
                        fontFamily = titleFont,
                        fontWeight = FontWeight.SemiBold,
                        color = inkMain
                    )
                    Text(
                        text = stringResource(R.string.about_trademark_body),
                        fontSize = 12.5.sp,
                        lineHeight = 18.5.sp,
                        color = inkSub
                    )
                }
            }
        }

        // Third-Party Open-Source Credits
        item(key = "about_oss_credits") {
            SettingsCardGroup(night = night, glassEdge = edge) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = stringResource(R.string.about_section_oss),
                        fontSize = 13.5.sp,
                        fontFamily = titleFont,
                        fontWeight = FontWeight.Bold,
                        color = inkMain
                    )
                    Text(
                        text = stringResource(R.string.about_oss_subtitle),
                        fontSize = 11.5.sp,
                        color = inkSub
                    )
                }
                credits.forEach { credit ->
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 14.dp),
                        thickness = 0.75.dp,
                        color = dividerColor
                    )
                    val isExpanded = expandedId == credit.id
                    AboutCreditRow(
                        credit = credit,
                        expanded = isExpanded,
                        inkMain = inkMain,
                        inkSub = inkSub,
                        accent = accent,
                        badgeShape = badgeShape,
                        badgeBg = badgeBg,
                        badgeBorder = badgeBorder,
                        onToggle = {
                            expandedId = if (isExpanded) null else credit.id
                        }
                    )
                }
            }
        }
    }
    if (showRail) {
        ListFastScroller(
            rowCount = sectionPreviews.size,
            description = stringResource(
                R.string.common_fast_scroll_named,
                stringResource(R.string.settings_dest_about)
            ),
            previewAt = { idx -> sectionPreviews.getOrNull(idx) },
            listState = listState,
            hasHeaderRow = false,
            paper = paper,
            night = night,
            palette = palette,
            ink = inkMain,
            secondary = inkSub,
            accent = accent,
            modifier = Modifier.fillMaxSize()
        )
    }
    }
}

@Composable
private fun AboutCreditRow(
    credit: OpenSourceCredit,
    expanded: Boolean,
    inkMain: Color,
    inkSub: Color,
    accent: Color,
    badgeShape: androidx.compose.ui.graphics.Shape,
    badgeBg: Color,
    badgeBorder: Color,
    onToggle: () -> Unit
) {
    val toggleDesc = stringResource(
        if (expanded) R.string.about_oss_collapse_cd else R.string.about_oss_expand_cd,
        credit.name
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { contentDescription = toggleDesc }
            .clickable(onClick = onToggle)
            .padding(horizontal = 16.dp, vertical = 11.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = credit.name,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = inkMain,
                modifier = Modifier.weight(1f)
            )
            Box(
                modifier = Modifier
                    .clip(badgeShape)
                    .background(badgeBg, badgeShape)
                    .border(0.6.dp, badgeBorder, badgeShape)
                    .padding(horizontal = 7.dp, vertical = 2.dp)
            ) {
                Text(
                    text = credit.license,
                    fontSize = 10.5.sp,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = accent,
                    maxLines = 1
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = inkSub,
                modifier = Modifier.size(18.dp)
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column(
                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(credit.descriptionRes),
                    fontSize = 12.sp,
                    lineHeight = 17.5.sp,
                    color = inkSub
                )
                Text(
                    text = stringResource(credit.noticeRes),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                    fontFamily = FontFamily.Monospace,
                    color = inkSub.copy(alpha = 0.85f)
                )
            }
        }
    }
}
