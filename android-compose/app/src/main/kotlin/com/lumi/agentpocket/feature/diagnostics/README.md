# `feature/diagnostics/` — 链路诊断、错误人性化与日志导出

承载端侧链路诊断抽屉、错误码人性化文案转换与诊断导出状态管理。

| 成员 | 说明 |
| --- | --- |
| `DiagnosticExportUiState.kt` | 诊断导出范围状态机、快捷档位与文件名生成 |
| `PocketDiagnosticsScopePanels.kt` | 双皮肤导出范围快捷档位、数字步进器与本地化提示辅助 |
| `PocketDiagnosticsSections.kt` | 诊断状态摘要、ANR/崩溃栈折叠预览、分享/复制动作与事件行渲染 |
| `PocketDiagnosticsSheet.kt` | 链路诊断抽屉主入口、SAF 导出调度与双皮肤范围面板入口 |
| `PocketErrorHumanizer.kt` | 网络与网关错误码人性化文案映射 |
