package com.lumi.agentpocket

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.lumi.agentpocket.core.theme.LocalEngineeringHubController
import com.lumi.agentpocket.core.theme.EngineeringHubController
import com.lumi.agentpocket.skin.glass.GlassSkinManifest
import com.lumi.agentpocket.ui.contract.render.LocalUiRenderPolicy
import com.lumi.agentpocket.ui.contract.surface.LocalUiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.LocalUiSkinTokens
import com.lumi.agentpocket.ui.contract.surface.UiSurfaceProvider
import com.lumi.agentpocket.ui.contract.tokens.UiSkinTokens

@Composable
private fun PreviewGlassHost(
    night: Boolean,
    palette: String,
    content: @Composable (UiSkinTokens, UiSurfaceProvider) -> Unit,
) {
    val provider = remember { BuiltInSkinsBootstrap.resolveProvider(GlassSkinManifest.SKIN_ID) }
    val tokens = remember(provider, night, palette) { provider.resolveTokens(night = night, palette = palette) }
    val renderPolicy = remember {
        resolvePocketRenderPolicy(
            tier = RenderPerformanceTier.QUALITY_FIRST,
            supportsLiveBackdrop = true,
        )
    }
    val uiRenderPolicy = remember(renderPolicy) { renderPolicy.toUiRenderPolicy() }
    CompositionLocalProvider(
        LocalRenderPolicy provides renderPolicy,
        LocalUiRenderPolicy provides uiRenderPolicy,
        LocalGlassRenderMode provides renderPolicy.glassRenderMode,
        LocalUiSurfaceProvider provides provider,
        LocalUiSkinTokens provides tokens,
        LocalThemePalette provides palette,
        LocalEngineeringHubController provides EngineeringHubController(enabled = true),
    ) {
        content(tokens, provider)
    }
}

private fun sampleDirectoryProjection(night: Boolean, palette: String): DirectoryProjection {
    val nowMs = 1796533500000L
    val nowSec = nowMs / 1000L
    val sessions = listOf(
        SessionProjection(
            id = "codex:1",
            agent = "codex",
            displayTitle = "查找大肥鱼的 AI 流窜",
            preview = "B站 大肥鱼 ai 流窜，你知道...",
            status = "idle",
            updatedAt = "2026-12-06T01:59:00Z",
            accountRef = "codex-main",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "primary",
            modelId = "gpt-6.2-sol",
            timestampMs = nowMs - 3600_000L,
            writable = true,
            capabilities = setOf("send"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "agent-pocket",
            projectName = "AgentPocket",
        ),
        SessionProjection(
            id = "antigravity:1",
            agent = "antigravity",
            displayTitle = "AgentPocket 主统筹 · 接班窗口",
            preview = "正在用本机渲染链逐张核对玻璃质感与色块层级...",
            status = "running",
            updatedAt = "2026-12-06T05:30:00Z",
            accountRef = "ag-main",
            runHeadline = "渲染实测中",
            turnStartedAt = "2026-12-06T05:29:00Z",
            sessionKind = "primary",
            modelId = "gemini-4-neon",
            timestampMs = nowMs - 60_000L,
            writable = true,
            capabilities = setOf("send"),
            subagentCount = 2,
            activeSubagentCount = 1,
            projectId = "agent-pocket",
            projectName = "AgentPocket",
            pinned = true,
        ),
        SessionProjection(
            id = "lumi:1",
            agent = "lumi",
            displayTitle = "露米日常互动",
            preview = "今日互动 266 次",
            status = "idle",
            updatedAt = "2026-12-06T05:02:00Z",
            accountRef = "lumi-main",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "primary",
            modelId = "lumi",
            timestampMs = nowMs - 120_000L,
            writable = true,
            capabilities = setOf("send"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "lumi",
            projectName = "露米",
        ),
        SessionProjection(
            id = "aistudio:1",
            agent = "aistudio",
            displayTitle = "AI Studio 灵感实验",
            preview = "探索液态玻璃折射物理模型",
            status = "idle",
            updatedAt = "2026-12-05T06:24:00Z",
            accountRef = "aistudio-main",
            runHeadline = "",
            turnStartedAt = "",
            sessionKind = "primary",
            modelId = "gemini-2.5-pro",
            timestampMs = nowMs - 86_400_000L,
            writable = true,
            capabilities = setOf("send"),
            subagentCount = 0,
            activeSubagentCount = 0,
            projectId = "lab",
            projectName = "实验室",
        ),
    )
    val accounts = mapOf(
        "codex-main" to WorkbenchModels.AccountQuotaOverview(
            accountRef = "codex-main",
            platform = "codex",
            accountAlias = "Pro",
            loginState = "signed_in",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "preview",
            observedAt = "2026-12-06T05:30:00Z",
            plan = WorkbenchModels.PlanInfo(type = "Pro"),
            quotaPools = listOf(
                WorkbenchModels.QuotaPool(
                    id = "codex-7d",
                    name = "Codex",
                    windows = listOf(
                        WorkbenchModels.QuotaWindow(
                            durationSeconds = 604800L,
                            usedPercent = 28.0,
                            resetsAtSec = nowSec + 352800L,
                        ),
                    ),
                ),
            ),
        ),
        "ag-main" to WorkbenchModels.AccountQuotaOverview(
            accountRef = "ag-main",
            platform = "antigravity",
            accountAlias = "Antigravity",
            loginState = "signed_in",
            status = WorkbenchModels.ObservationStatus.AVAILABLE,
            source = "preview",
            observedAt = "2026-12-06T05:30:00Z",
            quotaPools = listOf(
                WorkbenchModels.QuotaPool(
                    id = "gemini",
                    name = "Gemini",
                    windows = listOf(
                        WorkbenchModels.QuotaWindow(18000L, 9.0, nowSec + 13500L),
                        WorkbenchModels.QuotaWindow(604800L, 2.0, nowSec + 597600L),
                    ),
                ),
                WorkbenchModels.QuotaPool(
                    id = "claude",
                    name = "Claude & GPT",
                    windows = listOf(
                        WorkbenchModels.QuotaWindow(18000L, 0.0, null),
                        WorkbenchModels.QuotaWindow(604800L, 94.0, nowSec + 74940L),
                    ),
                ),
            ),
        ),
    )
    return DirectoryProjection(
        appUpdate = AppUpdater.AppUpdateUiState(),
        archivingSessionIds = emptySet(),
        connMeta = ConnectionProjection(online = true, stale = false, via = "lan"),
        developerArchitecture = true,
        directoryAccounts = accounts,
        fixtureScenario = WorkbenchModels.FixtureScenario.LIVE,
        nightMode = night,
        projectHub = BacklogModels.ProjectHubSummary(openIssues = 24, p0Issues = 4, activeIdeas = 14),
        projectNames = mapOf("agent-pocket" to "AgentPocket"),
        rttMs = 18L,
        sessions = sessions,
        statusLine = "online",
        themePalette = palette,
        offlineDemoMode = false,
        hasMoreSessions = true,
        totalSessionCount = 173,
    )
}

@Preview(name = "HomeDaySky", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
internal fun PreviewHomeDaySky() {
    PreviewGlassHost(night = false, palette = "sky") { tokens, _ ->
        UnifiedHomeScreen(
            state = sampleDirectoryProjection(night = false, palette = "sky"),
            onOpenSession = {},
            onRefresh = {},
            onOpenSettings = {},
            onOpenUpdate = {},
            onDismissUpdate = {},
            bottomNav = { mod ->
                WorkbenchBottomNav(
                    perspective = "platform",
                    night = false,
                    palette = "sky",
                    fridgeQueueCount = 0,
                    onPerspectiveChange = {},
                    onOpenFridge = {},
                    modifier = mod.padding(bottom = 18.dp),
                )
            },
        )
    }
}

@Preview(name = "HomeNightSky", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
internal fun PreviewHomeNightSky() {
    PreviewGlassHost(night = true, palette = "sky") { _, _ ->
        UnifiedHomeScreen(
            state = sampleDirectoryProjection(night = true, palette = "sky"),
            onOpenSession = {},
            onRefresh = {},
            onOpenSettings = {},
            onOpenUpdate = {},
            onDismissUpdate = {},
            bottomNav = { mod ->
                WorkbenchBottomNav(
                    perspective = "platform",
                    night = true,
                    palette = "sky",
                    fridgeQueueCount = 0,
                    onPerspectiveChange = {},
                    onOpenFridge = {},
                    modifier = mod.padding(bottom = 18.dp),
                )
            },
        )
    }
}

@Composable
private fun PreviewChatGlassShowcase(night: Boolean, palette: String) {
    PreviewGlassHost(night = night, palette = palette) { tokens, provider ->
        provider.ViewportBackdropHost(
            tokens = tokens,
            captureContent = true,
            provideScreenBackdrop = true,
            content = {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 104.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.End)
                            .then(
                                with(provider) {
                                    Modifier.messageSurface(
                                        tokens = tokens,
                                        shape = RoundedCornerShape(20.dp),
                                        isUser = true,
                                        highlighted = false,
                                    )
                                }
                            )
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = "不要堆色块和假糊，做成通透立体有切面折射的真液态玻璃。",
                            color = if (night) Color.White else tokens.colors.inkPrimary,
                            fontSize = 15.sp,
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                with(provider) {
                                    Modifier.cardSurface(tokens = tokens)
                                }
                            )
                            .padding(16.dp),
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(
                                text = "液态玻璃光学验收基线",
                                color = tokens.colors.inkPrimary,
                                fontSize = 17.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "1. 卡片本体保持高透晶面与弯月切边吸光，不再是 78% 乳白或灰黑实心色卡。\n2. 顶栏、跳楼胶囊与输入框统一真实景深折射 + 45°/225° 晶棱高光，零黑底叠块。\n3. 去掉主页上下蓝色雾幕，底栏与卡片之间保持清透层次。",
                                color = tokens.colors.inkPrimary.copy(alpha = 0.88f),
                                fontSize = 14.sp,
                                lineHeight = 22.sp,
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                        listOf("问题" to "24", "灵感" to "14", "蜂群" to "2").forEach { (title, num) ->
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .then(with(provider) { Modifier.cardSurface(tokens = tokens) })
                                    .padding(14.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(title, color = tokens.colors.inkSecondary, fontSize = 13.sp)
                                    Text(num, color = tokens.colors.inkPrimary, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        }
                    }
                }
            },
            overlay = {
                // Top floating glass bar
                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(horizontal = 14.dp, vertical = 22.dp)
                        .fillMaxWidth()
                        .then(with(provider) { Modifier.chromeBarSurface(tokens = tokens, topBar = true, focused = false, edgeLevel = { 0 }) })
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "AgentPocket 主统筹 · 接班窗口",
                            color = tokens.colors.inkPrimary,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "✦ Gemini 4 Neon · 高   ·   83%",
                            color = tokens.colors.inkSecondary,
                            fontSize = 12.sp,
                        )
                    }
                }

                // Bottom jump pill + composer
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 18.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.End)
                            .then(with(provider) { Modifier.floatingOverlaySurface(tokens = tokens, tint = tokens.colors.accent) })
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text("↑   ≡   ↓   ⬇", color = tokens.colors.inkPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(with(provider) { Modifier.chromeBarSurface(tokens = tokens, topBar = false, focused = false, edgeLevel = { 0 }) })
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("输入消息或指令…", color = tokens.colors.inkSecondary, fontSize = 15.sp)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .then(with(provider) { Modifier.toolbarButtonSurface(tokens, active = false, danger = false) }),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = null, tint = tokens.colors.inkPrimary, modifier = Modifier.size(18.dp))
                                }
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(CircleShape)
                                        .then(with(provider) { Modifier.toolbarButtonSurface(tokens, active = false, danger = false) }),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text("/", color = tokens.colors.inkPrimary, fontWeight = FontWeight.SemiBold)
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .then(with(provider) { Modifier.toolbarButtonSurface(tokens, active = true, danger = false) }),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            },
        )
    }
}

@Preview(name = "ChatDaySky", widthDp = 412, heightDp = 915, showBackground = true)
@Composable
internal fun PreviewChatDaySky() {
    PreviewChatGlassShowcase(night = false, palette = "sky")
}

@Preview(name = "ChatNightPad", widthDp = 960, heightDp = 600, showBackground = true)
@Composable
internal fun PreviewChatNightPad() {
    PreviewChatGlassShowcase(night = true, palette = "sky")
}
