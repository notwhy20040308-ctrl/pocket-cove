# `gateway/http/setup/script/` — 本机配对页前端脚本模块

由 [../page-script.mjs](../page-script.mjs) 按固定顺序拼接输出，与重构前浏览器端 JS 产物字节一致。

| 模块 | 职责 |
| --- | --- |
| `localization.mjs` | 文案词典、中英切换与界面文本本地化辅助 |
| `runtime.mjs` | 运行时状态管理、轮询调度与基础 API 封装 |
| `pairing.mjs` | 扫码配对、连接码生成与安全引导流程 |
| `status-and-settings.mjs` | 服务健康状态展示、监听地址与偏好设置读写 |
| `firewall.mjs` | Windows 防火墙规则检测、引导与端口预检交互 |
| `terminal-consent.mjs` | 配对电脑间远端终端接入申请、管理员审批确认与状态轮询交互 |
| `events.mjs` | DOM 事件绑定、页面交互协调与入口启动 |
