# `java/com/lumi/agentpocket/` — Android Java 底层通信、存储与模型

承载 Android 端底层的 HTTP/mTLS/中继传输、SSE 实时流、附件传输、OTA 下载、SQLite 本地缓存及共享数据模型。

| 成员 | 说明 |
| --- | --- |
| `BuildConfigLocal.java` | 本地构建配置注入常量（网关基址、应用密钥与内置证书口令） |
| `ConnectionProbe.java` | 多路径连通性探测记录与安全错误归因模型 |
| `FridgeSyncClient.java` | FridgeLedger 离线队列回放、epoch 冲突保护与 `/v1/capabilities` 同步 |
| `FridgeSyncJob.java` | 后台小冰箱同步 `JobService` |
| `MobileTransport.java` | `/m/v1/` 移动传输能力探测缓存与目标路径映射 |
| `PocketAttachmentClient.java` | 分片/直传附件上传、64 MiB 磁盘 LRU 缓存与采样位图加载 |
| `PocketDiagnostics.java` | 端侧网络与运行链路诊断事件记录 |
| `PocketHttp.java` | 核心 HTTP 传输门面、公共类型（`Endpoint`/`ApiError`/`PingResult`/`ConditionalResult`）与稳定入口 |
| `PocketHttpExchange.java` | `PocketHttp` 连接建连、`/m/v1/` 探针、多路径故障转移、ETag 条件请求与回执补查 |
| `PocketHttpJsonAndCrypto.java` | `PocketHttp` JSON/错误体解析、限长流读取、诊断归类与文件 SHA-256 摘要 |
| `PocketHttpRouting.java` | `PocketHttp` 路由排序、冷却计时、LAN/Tailscale 后台回切、RTT 与网关身份观测 |
| `PocketHttpTls.java` | `PocketHttp` mTLS 证书导入/缓存、组合 TrustManager、App Key 解析与明文传输安全守卫 |
| `PocketModels.java` | 会话、消息、目标与 2D 群岛地图解析模型 |
| `PocketRelay.java` | 云中继设备配对与端到端请求签名鉴权 |
| `PocketStore.java` | SQLite Schema v2 本地缓存（会话、消息、草稿、操作回执、小冰箱快照/队列） |
| `PocketStreamClient.java` | SSE 实时流、断线退避重连、路由故障转移与 `cursorExpired` 重置 |
| `PocketUpdateDownloader.java` | 签名 APK / bsdiff 差分包断点续传下载与摘要校验 |
| `StreamRouteRecovery.java` | SSE 实时流断线重连路由选择与故障恢复状态机 |
| `Theme.java` | Java 层共享颜色与视觉常量 |
| `TimelineModel.java` | 时间线项目组与里程碑数据模型 |
