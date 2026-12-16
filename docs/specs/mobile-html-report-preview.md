# Spec: 移动端交互式 HTML 报告安全沙盒预览与省流增量传输

- **关联台账**：APM `IDEA-052`（项目 `agent-pocket`）
- **状态**：`ready-for-tickets`（已对齐范围、边界与测试接缝）
- **遵循基线**：[GLOSSARY.md](../../GLOSSARY.md) · [ADR 0001](../adr/0001-single-ui-contract-and-hard-material-gates.md)

---

## Problem Statement

当 AI 在本机通过 `/improve-codebase-architecture` 或其他分析工作流生成交互式 HTML 报告（包含前后对比卡片、折叠面板、Mermaid 架构图、SVG 示意图与 Tailwind 样式）时，用户在手机或平板的 AgentPocket 上无法直接点开查看：

1. 网关当前仅放行工作区 / 脑区 / 产物根目录下的 Markdown（`.md` / `.markdown`），既拒绝 `.html` 类型，也拦截系统临时目录生成的报告路径，导致消息里只剩不可点的纯文本或报错；
2. 即使把 HTML 传到手机，原版报告常引用外网 CDN（如 Tailwind Play CDN、Mermaid CDN），在弱网、无代理或严格沙盒环境下会直接白屏、样式丢失，且放开 WebView 任意联网会引入隐私外泄风险；
3. HTML 报告通常包含较多结构化内容，如果预拉进消息列表或每次修订都全量重传，会明显浪费移动端流量并拖慢聊天流。

---

## Solution

将交互式 HTML 报告无缝纳入 AgentPocket 现有的「虚拟引用 + 按需审阅台」体系，让用户在手机与平板上像点开 Markdown 文档一样，**零流量预拉、一键打开、零外网沙盒安全交互预览、并可直接回传审阅决策**：

1. **安全投影与按需拉取**：网关识别允许目录及受限临时报告白名单内的真实 `.html` 文件，在消息中统一投影为安全虚拟链接 `pocket-doc://ref/<n>` 与文档卡片（不暴露本机绝对路径，且仅对磁盘真实存在的文件投影）；
2. **省流复用**：沿用 `gzip` 压缩、`ETag / 304` 缓存与 `line-ops-v1` 行级增量补丁机制，不点开消耗 0 流量，同一份报告修订时只传局部变更并通过 SHA-256 完整性校验；
3. **零外网沙盒交互渲染**：复用并抽离现有的零外网沙盒 WebView 架构（独立虚拟 Origin、禁止 `file://` 与任意外网访问），在本地资源拦截器中将报告引用的 Mermaid 与 Tailwind CDN 脚本无缝映射到 App 内置离线资产，离线与弱网环境下秒开且保留折叠、Tab 切换、Mermaid 图表缩放等本地交互；
4. **统一审阅体验与主题适配**：在现有模块化审阅台（手机全高弹窗、悬浮停靠与平板分屏）内支持 HTML「渲染｜源码｜变更」视图切换、遵循当前 **Theme**（**Skin** + `night` + **Palette**）的明暗视觉适配，并直接复用底部审阅意见回传栏完成拍板或提修改意见。

---

## User Stories

1. As a mobile user reviewing an agent's architecture report, I want `.html` report links in assistant messages to appear as clickable virtual links and document chips, so that I can open the report with one tap without seeing or copying PC file paths.
2. As a mobile user viewing a message while a background agent is still generating a report, I want non-existent `.html` paths not to render as broken clickable chips until the file actually exists on disk, so that I never tap dead links.
3. As a mobile user tapping an HTML report generated in the OS temporary directory (such as `architecture-review-*.html`), I want the gateway to serve that report cleanly while blocking all unrelated temporary files and subdirectories, so that reports work out of the box without weakening host privacy.
4. As a mobile user attempting to open a disallowed or missing HTML path, I want the reader to show the exact gateway error reason (`DOCUMENT_FILE_MISSING`, `DOCUMENT_OUTSIDE_ROOT`, `DOCUMENT_UNSUPPORTED_TYPE`) with a retry action, so that I know why it failed instead of seeing a generic error.
5. As a user browsing a chat list or long conversation without opening reports, I want zero HTML bytes to be fetched until I explicitly tap a report link, so that chat scrolling stays fast and bandwidth usage stays minimal.
6. As a user reviewing iterative revisions of the same HTML report, I want subsequent opens to reuse cached content via `ETag / 304` or `line-ops-v1` delta patches with SHA-256 verification (falling back cleanly to full fetch on mismatch), so that edits consume minimal mobile data.
7. As a user on a weak network, cellular connection, or behind a firewall without CDN access, I want Tailwind-styled and Mermaid-powered HTML reports to render completely offline using the app's bundled assets, so that reports never blank out waiting on external CDNs.
8. As a security-conscious user, I want the HTML report sandbox to block all external network requests, cookies, local file URLs, and arbitrary navigation, so that untrusted or generated HTML can never exfiltrate data or hijack the app.
9. As a user reading an interactive HTML report on my phone, I want in-page local JavaScript interactions (such as expanding/collapsing comparison cards, switching tabs, and inspecting Mermaid/SVG visuals) to work smoothly inside the full-height reader sheet, so that I can explore every candidate clearly.
10. As a user switching between Day and Night lighting modes or across Skins (`liquid_glass`, `paper_journal`, `v3:*`, or companion skins), I want the reader chrome to strictly follow `UiSurfaceProvider` / `UiSkinTokens` and pass the active lighting/palette hints into the HTML sandbox, so that the report frame never clashes visually or flashes white in Night mode.
11. As a user who wants to inspect the underlying HTML markup or see what changed since the last revision, I want to switch between Rendered HTML, Raw Source, and Local Diff views inside the same reader bench, so that I have full transparency without leaving the sheet.
12. As a user finished reviewing an HTML architecture report, I want to use the existing compact review action bar at the bottom of the reader to approve or send structured feedback back to the active session, so that I can pick a candidate and move forward immediately.
13. As a tablet user on a wide screen, I want HTML reports to open cleanly inside the existing auxiliary split dock alongside the chat stream, so that I can discuss candidates while viewing the side-by-side diagrams.
14. As a user opening an unusually large HTML report exceeding the gateway's safety cap, I want the gateway to enforce an explicit byte cap and signal truncation or size-limit feedback gracefully instead of causing OOM or UI freezes on the phone.
15. As a user whose WebView renderer process crashes or encounters a render error, I want the reader to catch the failure cleanly, avoid crashing the host app, and offer one-tap fallback to Raw Source or Retry, so that the session remains stable.

---

## Implementation Decisions

### 1. 网关安全边界与文档类型扩展
- **受控文档根目录与临时报告白名单**：
  - 保留现有 `documentRoots` 安全边界（工作区、本会话脑区、`toolMediaWorkspaces` 产物目录），**严禁开放整个 OS 临时目录**。
  - 新增受限临时报告匹配规则：仅允许 OS 临时目录**顶层单文件**且文件名严格匹配受控报告前缀（如 `architecture-review-*.html`、`*-report-*.html`），强制拒绝路径穿越、子目录进入与符号链接逃逸（真实路径 `realpath` 仍须落在允许目录或顶层临时目录内）。
- **文档类型契约扩展**：
  - 文档预览契约由单一 Markdown 扩展为显式 `docKind: "markdown" | "html"`（或沿用 `mimeType` / `ext` 明确区分），仅允许 `.md` / `.markdown` / `.html` / `.htm`，其余扩展名继续返回 `403 DOCUMENT_UNSUPPORTED_TYPE`。
  - 消息投影的 `documentRefs` 条目继续只暴露非敏感元数据（`refIndex`、`label`、`ext`、`rev`、可选 `docKind`），沿用 3 秒 TTL 存在性缓存，确保未落盘或占位路径不会生成无效卡片。
- **大小上限与安全脱敏**：
  - 为 HTML 预览设定明确字节上限（与现有文档上限同级或适度放宽至适合自包含报告的安全上限，如 512 KiB，超限显式标记截断/拒绝原因）；保留服务端基础凭据脱敏并禁止在错误载荷中泄露本机绝对路径。

### 2. 传输省流与版本复用
- 完整复用现有 `document-preview` 传输栈：
  - 按需 `GET`（列表/消息投影阶段零正文拉取）；
  - 响应支持 `gzip` 压缩与 `ETag` / `If-None-Match` 304 零体复用；
  - 支持沿用既有 `line-ops-v1` 行级增量补丁 + SHA-256 校验与异常自动全量回退；
  - 客户端本地缓存继续按 `(gatewayScope, sessionId, messageId, refIndex, rev)` 隔离，复用本地 Unified Diff 能力驱动「渲染｜源码｜变更」三视图切换。

### 3. Android 零外网沙盒 HTML 视口与本地资产拦截
- **抽离通用沙盒视口组件**：
  - 将现有架构阅读器中的离线沙盒 WebView 能力抽离为可复用的通用 HTML 视口模块，供架构文档与审阅台 HTML 报告共同消费，避免维护两套 WebView 安全实现。
- **零外网硬安全策略**：
  - 强制配置 `allowFileAccess = false`、`allowContentAccess = false`、`blockNetworkLoads = true`、`allowUniversalAccessFromFileURLs = false`、禁用 Cookie/表单保存，并绑定独立不可路由虚拟 Origin（如 `https://report.invalid/`）。
  - 拦截并阻断所有顶层导航跳转（`shouldOverrideUrlLoading = true`）；若遇外链点击，按既有安全外部链接策略经用户确认或在允许范围外直接阻断。
  - 注入严格响应头 `Content-Security-Policy`（仅允许虚拟 Origin 自身脚本/样式、`unsafe-inline` 适配自包含报告内联脚本与 Tailwind 动态样式、`data:` 内联图片/SVG；禁止 `connect-src`、`frame-src`、`object-src`、`form-action`）。
- **CDN 本地资源重写映射**：
  - `shouldInterceptRequest` 识别报告中常见的受支持 CDN 路径（Mermaid、Tailwind Play Runtime），改写为直接流式返回 App 本地 `assets` 内置资产（复用已有 `mermaid.min.js`，新增一份压缩离线 Tailwind 运行时及对应许可证声明）；
  - 所有未命中的外网 URL 一律返回 `403 Forbidden`，保证离线/弱网秒开且零外泄。
- **渲染进程异常自愈**：
  - 完整处理 `onRenderProcessGone` 与主帧错误回调，销毁受损 WebView 实例并平滑降级为错误提示卡片（提供「查看源码」与「重试」操作），绝不拖垮宿主进程。

### 4. 模块化审阅台接入与 Theme / MaterialRatchet 合规
- **复用既有审阅台骨架**：
  - 审阅台根据负载类型（`docKind` / `ext`）自动路由至「Markdown 视口」或「HTML 沙盒视口」，自动继承手机全高弹窗、悬浮停靠、平板分屏、目录/源码/变更切换与底部审阅意见回传栏。
  - 向沙盒注入轻量主题桥接类/CSS 变量（`dark` / `light` + 当前 **Palette** 强调色与背景底色），消除日/夜间打开瞬间的白屏闪烁。
- **严格遵守 ADR 0001 与 MaterialRatchet**：
  - 所有新增 UI 控件与容器 chrome 必须完全消费 `:core:ui-contract`（**UiSurfaceProvider** / **UiSurfaceRole** / `UiSkinTokens`）与 `:core:ui-components` 原语控件，严禁引入裸 Material3 控件、硬编码 `Color(0x...)`、`if (paper)` / `floatingChrome` 皮肤分支或扩展已冻结的旧 `PocketSurfaceProvider`。

---

## Testing Decisions

测试原则：严格验证跨接缝的**外部可观测行为与安全不变量**，不测试内部私有函数或样式镜像（遵循 `testing-discipline` 与 `ADR 0001`）。

### 接缝 1：网关 HTTP 文档投影与预览契约接缝
- **覆盖模块**：文档根目录校验、消息 `documentRefs` 投影与 `document-preview` HTTP 端点。
- **核心行为用例**：
  1. 允许根目录（如 `toolMediaWorkspaces.*.roots` 配置的产物目录）与 OS 临时目录顶层白名单报告（`architecture-review-*.html`）存在时正确投影 `pocket-doc://ref/<n>` 并返回 `200` + `docKind: "html"`；
  2. 不存在的 `.html` 文件不生成 `documentRefs`，直接请求返回 `404 DOCUMENT_FILE_MISSING`；
  3. OS 临时目录中的非白名单文件、子目录路径、路径穿越（`..`）与指向目录外的符号链接一律返回 `403 DOCUMENT_OUTSIDE_ROOT`；
  4. 非白名单扩展名（如 `.exe` / `.json`）返回 `403 DOCUMENT_UNSUPPORTED_TYPE`；
  5. 同份 `.html` 报告二次请求命中 `ETag / 304`，局部改稿返回 `line-ops-v1` 增量补丁且重组后 SHA-256 与原文逐字节一致；超字节上限返回明确截断/超限响应。
- **已有先例**：网关现有 `file-diff-and-document-preview` HTTP 集成测试套。

### 接缝 2：Android 沙盒请求拦截器与审阅台路由接缝
- **覆盖模块**：HTML 沙盒请求路由/拦截策略、文档类型解析与增量缓存恢复、结构门禁。
- **核心行为用例**：
  1. 虚拟 Origin 主文档请求返回注入主题变量与 CSP 头的 HTML 响应；
  2. 受支持 CDN URL（Mermaid / Tailwind）被改写映射到本地内置资产并成功返回 `200` + 正确 MIME；
  3. 任意未授权外网域名、`file://`、`content://`、非 `GET` 请求一律返回 `403 Forbidden`；
  4. 审阅台面对 `.html` 负载自动选择 HTML 渲染视图，并可无损切换「源码」与本地「变更」Diff 视图，且 `ETag` + `line-ops-v1` 校验失败时自动回退全量拉取；
  5. WebView 渲染失败回调触发降级态并提供切换源码/重试路径；
  6. 全仓 `MaterialRatchet`（`check_structure.py` + `verifyStructureGates` + 反例单测）保持 100% 通过。
- **已有先例**：Android 现有 `FileAndDiffReaderTest` 行为单测、网关 `LineDeltaPatcher` 单测与 `test_check_structure.py` 门禁反例测试。

---

## Out of Scope

1. **HTML-to-Native `postMessage` 双向交互指令桥**（例如点击报告内部按钮直接驱动网关发消息或自动触发 `/grilling`）——留作二期演进，首期通过审阅台底部既有「审阅意见回传栏」完成决策回传；
2. **放开 WebView 任意外网访问或外部图片/字体加载**——始终坚持零外网沙盒，不引入在线加载开关；
3. **浏览或开放整个 OS 临时目录**——仅限受控命名白名单的顶层 `.html` 文件；
4. **iOS SwiftUI（`WKWebView`）HTML 报告渲染实现**——留待 iOS 原生 MVP 跑通云编与基础聊天后再同步移植；
5. **在移动端直接编辑 HTML 源码并回写 PC 文件**——本规格严格聚焦只读交互预览与审阅反馈。

---

## Further Notes

- 离线 Tailwind 运行时引入前须同步核对开源许可证并随 `assets/architecture-reader/` 保留完整 LICENSE 文件（与现有 `mermaid-LICENSE.txt`、`markdown-it-LICENSE.txt` 保持一致）。
- 若后续有新技能产出标准 HTML 报告（不局限于 `architecture-review-*.html`），推荐统一写入项目配置的产物根目录（如 `toolMediaWorkspaces.*.roots`）而非散落系统临时目录，以减少对临时目录命名白名单的依赖。
- 下一步可直接基于本 Spec 运行 `/to-tickets` 拆分为网关与 Android 两条可并行推进的垂直任务票。
