---
name: apm-development
description: 使用或维护 Pocket Cove 配套 APM 服务（packages/apm）：管理 Issue/Idea 分离台账与 Batch 批次列车（L1/L2/L3 解耦）、DAG 依赖、异构蜂群编排，以及遵守四层架构边界。
---

# APM 操作、蜂群编排与台账维护

工程位于 `packages/apm/`，网关陪伴启动命令为根目录 `npm run apm:up`，独立工作台 CLI 为 `APM.cmd` / `OPEN.cmd`，零账本控制面 CLI 为 `AGENTBUS.cmd`。

## 1. Issue / Idea 分离与批次列车（L1 / L2 / L3 测试解耦）

- **Issue（`ISS-001`）**：`open → in_batch → fixed_unverified → verified → pending_acceptance → closed / wontfix`
- **按项目热主统筹与一键交接（无需改脚本/重启）**：
  - `APM.cmd coordinator list [--table]` / `show --project <项目>`
  - `APM.cmd coordinator set --project <项目> --session <会话ID> [--label <名>] [--alias <别名>...]`
  - `APM.cmd coordinator handoff --project <项目> --to <新会话ID> [--label <名>] [--include-assigned] [--note <说明>] [--notify] [--text]`
  - `APM.cmd coordinator unset --project <项目>`
- **Idea（`IDEA-001`）**：`inbox / exploring / planned / pending_acceptance / shipped / parked`，可晋升为 Issue 或关联 Change
- **Batch（`BATCH-001`）**：`collecting → developing → frozen → verifying → released / failed`（`batch create` → `batch l1` → `batch freeze` → `batch verify` → `batch release`）

## 2. 异构蜂群编排（DAG + Worktree Saga + 60s 哨兵）

- **DAG 依赖**：`APM.cmd create` 支持 `--parent` 与 `--depends-on`
- **工蜂孵化**：`APM.cmd swarm-spawn --project <项目> --title <标题> --platform <平台ID> --base-repo <Git仓> ...`
- **串行合入 / 紧急中止**：`APM.cmd swarm-land <ID>` / `APM.cmd swarm-abort <ID> --mode pause|cancel`

## 3. 源码维护与四层架构守卫

- 四层单向依赖：`apm/domain/` ← `apm/storage/` ← `apm/executors/` ← `apm/api/`
- 改动后运行全量校验：
  ```bash
  cd packages/apm
  python -B -X utf8 -m pytest -q
  ```
