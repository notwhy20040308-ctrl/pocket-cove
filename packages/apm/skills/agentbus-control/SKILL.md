---
name: agentbus-control
description: 使用零账本依赖的 AGENTBUS.cmd（或 APM.cmd agent）直接操控本机 Agent 执行控制面（RuntimeBus /api/runtime/v1/*）：查询多平台就绪能力、列会话、多模式发信、读写模型与思考强度、打断/急停、查状态与遥测。
---

# AgentBus 执行控制面操作（零 APM 账本依赖）

入口位于 `packages/apm/AGENTBUS.cmd`（等价于 `python -B -X utf8 -m apm.agent_cli`），同时挂载在 `APM.cmd agent <子命令>`。

## 1. 连接与鉴权优先级

1. 显式参数：`--url <基础URL> --token <Token>`（可选 `--auth-header`、`--route-prefix`）；
2. 配置文件：`--config <gateway.json>`（默认读取 `AGENTBUS_CONFIG`、`AGENT_POCKET_CONFIG` 或 `~/.agent-pocket/gateway.json`）；
3. 环境变量：`AGENTBUS_URL` / `AGENTBUS_TOKEN` / `AGENTBUS_CONFIG`（或 `APM_RUNTIME_BUS_*`）。

默认采用标准 `Authorization: Bearer <token/appKey>` 鉴权，优先走 `/api/runtime/v1/*`，遇旧网关 404/405 自动降级兼容 `/api/agents/*`。

## 2. 高频命令速查

- **查平台能力矩阵**：`AGENTBUS.cmd platforms --text`
- **列会话**：`AGENTBUS.cmd sessions [--platform all|codex|antigravity|mobile] [--limit 30] [--include-subagents] [--parent <父会话键>] [--text]`
- **多模式发信**：`AGENTBUS.cmd send <sessionKey> --text "消息内容" --mode immediate --fallback-queue [--wait 15]`
- **查看与切换模型**：`AGENTBUS.cmd model <sessionKey> --show --text` / `--set-model <modelId> --thinking high`
- **打断 / 急停**：`AGENTBUS.cmd interrupt <sessionKey> [--mode interrupt_turn|emergency_stop] [--text]`
- **状态与遥测**：`AGENTBUS.cmd status <sessionKey> --text`、`AGENTBUS.cmd telemetry <sessionKey> --text`

## 3. Python 编程调用（`RuntimeBusClient`）

```python
from pathlib import Path
from apm.executors.runtime_bus_client import RuntimeBusClient

bus = RuntimeBusClient.from_config_file(Path.home() / ".agent-pocket" / "gateway.json")
settings = bus.get_model_settings(session_key)
bus.update_model(session_key, model_id="...", thinking="high")
receipt = bus.dispatch_message(
    session_key,
    operation_id="op-unique-id",
    text="...",
    mode="immediate",
    fallback_to_queue=True,
    wait_receipt_sec=10.0,
)
```
