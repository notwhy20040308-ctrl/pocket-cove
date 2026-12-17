# 在独立浏览器窗口运行 AI Studio

在 Windows 双击 `launch-ai-studio-chrome.cmd`，或从本机 `/setup` 的 AI Studio 卡片复制启动命令。启动器优先查找 Edge，其次查找 Chrome，在打开 AI Studio 前用网关配置生成扩展。Chrome 的专用用户数据目录为 `%LOCALAPPDATA%\AgentPocket\StudioChrome`，Edge 为 `%LOCALAPPDATA%\AgentPocket\StudioEdge`。以后从同一入口启动，可沿用登录状态和扩展。

首次启动会一起打开扩展管理页。普通 Google Chrome 需要手动安装。打开开发者模式，选择“加载已解压的扩展程序”，选中终端显示的扩展目录。Edge 或 Chromium 启动时会带上扩展目录，若管理页没有显示 AgentPocket，同样从这里手动安装。回到 AI Studio，登录后在要使用的已保存会话中接入。

配置文件依次从 `AGENT_POCKET_CONFIG` 与 `%USERPROFILE%\.agent-pocket\gateway.json` 查找。扩展默认生成在配置文件旁的 `extensions\ai-studio-bridge`。以下参数可以指定浏览器、网关配置、专用用户数据和扩展目录。

```bat
launch-ai-studio-chrome.cmd --chrome "C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe" --gateway-config "%USERPROFILE%\.agent-pocket\gateway.json" --profile-dir "%LOCALAPPDATA%\AgentPocket\StudioEdge" --extension-dir "%LOCALAPPDATA%\AgentPocket\StudioBridge"
```

启动后在 Windows 右下角通知区域找「AI Studio 后台保活」图标。Windows 折叠图标时，点通知区域的上箭头即可找到它。

- 点最小化或按 Win+D 后，托盘会把专用窗口恢复到透明、可穿透的后台保活态。让已接入的 AI Studio 标签页保持打开，手机端可以继续发消息。
- 单击或双击图标切换显示与隐身。右键可单独显示窗口、隐身、开关「防最小化自动隐身」，或选「退出托盘托管」恢复窗口原样。
- 加 `--start-hidden` 直接隐身。首次登录和安装扩展时用默认启动方式。加 `--no-tray` 只启动浏览器。
- 专用浏览器已经打开时，重跑默认命令会挂接托盘并沿用现有窗口。若浏览器最初是从其他入口打开的，请退出该专用浏览器后用本启动器重开，以加载 Chromium 后台运行参数。
