# 本机配置页的防火墙历史

使用配置页已有的本机令牌及回环地址。历史保存在该网关状态目录的 `setup-firewall-history.sqlite`，换端口或重启后继续使用。Windows 手动执行的命令在下次读取防火墙时核对；时间表示网关首次观察到变化的时间。

| 接口 | 前端用法 |
| --- | --- |
| `GET /__agent_pocket/setup/state` | `firewallHistory.hasUnread` 控制「更多」红点。`available` 表示历史库可用，`observed` 表示本次读到了系统规则。 |
| `GET /__agent_pocket/setup/firewall/history` | 返回 `revision, seenRevision, hasUnread, entries, nextBefore`。按新到旧排列，每页最多 50 条；用 `?before=<nextBefore>` 读取下一页。 |
| `POST /__agent_pocket/setup/firewall/history/seen` | 列表确实显示后提交 JSON `{"revision":7}`，传刚显示的版本。其他页面上的刷新不消费红点。 |

每条记录包含 `id, kind, port, name, active, observedAt, restoreCommand`。对于 `kind=allow`，`active=true` 表示观察到网关专用入站 TCP 放行，恢复命令移除该端口的放行规则。对于 `kind=block`，`active=true` 表示先看到了相关的启用中拦截规则，随后看到了它被停用，恢复命令重新启用拦截。后者的端口表示最初观察它的网关端口，规则本身可能覆盖多个端口。恢复后手机可能断连。

仅在 `restoreCommand` 有值时提供复制按钮，由用户在管理员 CMD 执行。已恢复、同名规则有歧义或本次读不到系统规则时，保留历史并隐藏复制入口。更新前已存在、当前仍能识别的专用放行规则会在第一次观察时登记。已在两次观察之间创建又删除的手动规则没有历史证据。
