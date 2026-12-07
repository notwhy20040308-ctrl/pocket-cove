# 写域与定向发布交接

- 在实际 worktree 登记项目后，创建任务用 `APM.cmd create --write-root <worktree> --write-scope <相对目录>`，可以重复指定目录。领取和恢复会检查当前项目和其他项目实际使用的物理路径。
- 扩域用 `APM.cmd expand-write-scope <任务短号> --write-scope <相对目录>`。扩域与任务修订同一事务提交。
- 用 `submit --receiver <APM 身份> --release-ref <发布清单>` 定向提交。任务与发件箱一起落盘，部署资料维护在发布清单。
- 在已接纳接收人的 `sync/policy.json` 中配置 `agent_pocket.config` 指向本机网关配置（例如 `~/.agent-pocket/gateway.json`）：

```json
{
  "agent_pocket": {
    "config": "~/.agent-pocket/gateway.json",
    "recipients": {
      "<APM 接收身份>": "antigravity:<会话 ID>"
    }
  }
}
```
