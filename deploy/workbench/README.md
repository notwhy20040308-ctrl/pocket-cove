# Docker workbench (optional)

For normal use, run `START.cmd`, pair the phone and turn on **Settings → Engineering Hub**. The built-in workbench keeps its ledger on this PC.

To keep a **separate ledger in Docker**, start the local Linux containers engine and run the following command from the Pocket Cove repository:

```sh
node deploy/workbench/up.mjs
```

Reopen `START.cmd`. The command builds the optional service (the first build may download the official Node base image), chooses a free loopback port, generates the credential, checks the service and connects this gateway profile. A profile that already uses a different external APM keeps its existing connection. For a non-default profile, add `--config <gateway.json>`.

To return to the built-in workbench, run the following and reopen `START.cmd`:

```sh
node deploy/workbench/up.mjs --local
```

Each profile gets its own Compose project and named database volume. Switching between built-in and Docker selects the corresponding ledger and preserves both. Rerunning the start command reuses that profile’s volume and credential. The generated connection file lives under `local/pocket-cove-hub-…/` beside the profile configuration. It contains a secret; keep it private.

The phone always connects to its paired gateway. Only the gateway talks to the ledger over the PC’s loopback interface. This container hosts the workbench, while the Codex and Antigravity desktop bridges continue running on Windows.

## 中文

日常使用只需启动网关、手机配对，然后点「设置 → 工程中枢」。想把账本单独放进 Docker 时，启动 Docker Desktop 的 Linux 引擎，运行上面的第一条命令，再重新打开 `START.cmd`。端口、凭据和连接文件都会自动准备。想切回内置账本时运行带 `--local` 的命令；两个账本各自保留。
