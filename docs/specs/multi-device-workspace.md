# Multi-device workspace · 多电脑协作

## Update a paired Windows PC

Run `git pull --ff-only origin main` in the existing Pocket Cove checkout. Let current sends finish, then double-click `START.cmd` once to restart the managed gateway. Keep the same configuration and data directory. Restart custom installations with their existing launcher and arguments. The gateway version for this change is `0.1.0-coordination.246`. Updating the gateway does not update an installed Android app.

工位电脑在原仓库目录执行 `git pull --ff-only origin main`。等当前发送完成后双击 `START.cmd`，沿用原配置。若原来指定了配置路径或端口，沿用原启动入口重启。手机已有的配对继续使用。两台电脑互传文件需要发起端电脑也能直连目标网关。

## Send a file and get the result

On the sending PC, run `python gateway/tools/device-handoff/pair.pyw` with Python and Tk, or use the CLI below. Keep a file containing the other PC’s pairing link outside the repository. The profile stores its path and reads it again when connecting. Use the current gateway configuration file and its listening URL when adding the local PC. Substitute actual paths, URLs and disposable test session IDs below.

```text
node gateway/tools/device-handoff/cli.mjs pair --alias desk --connection-file "desk-link.txt"
node gateway/tools/device-handoff/cli.mjs pair --alias here --connection-file "gateway.json" --url http://127.0.0.1:8899
node gateway/tools/device-handoff/cli.mjs bind --alias reviewer --gateway desk --session antigravity:REVIEW_SESSION
node gateway/tools/device-handoff/cli.mjs bind --alias author --gateway here --session codex:SOURCE_SESSION
node gateway/tools/device-handoff/cli.mjs directory
node gateway/tools/device-handoff/cli.mjs submit --id review-example-001 --from author --to reviewer --text "Check this file" --file "report.txt"
node gateway/tools/device-handoff/cli.mjs status --id review-example-001
node gateway/tools/device-handoff/cli.mjs result --id review-example-001
```

Each destination combines gateway and session IDs. Changing network routes keeps that identity. Use a new ID for each new task and keep the original ID if a response is lost. `accepted` means the target took the message. `checking` means the outcome still needs confirmation. Include `--from` for a return message. Add `--stage` to save for later and use `run --id review-example-001` to start it.

电脑之间的配对独立于手机扫码。发起电脑用本地配对文件绑定目标电脑和会话。带上 `--from` 可将结果传回指定会话。发起电脑保持在线时，手机熄屏不影响电脑间传输。遇到待核对，先查原任务和目标会话，别换号重发。文件按块传输，常规附件上限 20 MiB，支持大文件的目标可接收最大 64 MiB 的文件。旧网关能力不足时请先升级目标端。
