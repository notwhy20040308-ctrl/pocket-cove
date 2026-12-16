# Remote Access Over 5G with Tailscale / 5G 远程访问指南（Tailscale）

[中文指南](#中文指南) · [English Guide](#english-guide)

---

## 中文指南

**直接结论**：Pocket Cove **没有中心云服务器**，你的代码、会话和密钥始终只留在你自己的设备上。对于没有自备公网 VPS / 域名的 99% 用户，使用 **Tailscale（免费个人版）** 是在 5G 移动网络或公司 Wi-Fi 下控制本机电脑最简单、最安全的方案。

### 三步完成配置

1. **在电脑和 Android 手机上安装 Tailscale，并登录同一个账号**
   - 官网下载：<https://tailscale.com/download>（Android 手机可在 Google Play 或官网安装）
   - 命令行快速安装：
     - Windows：`winget install -e --id Tailscale.Tailscale`
     - macOS：`brew install --cask tailscale`
   - 两端连接成功后，确认都拿到了 `100.x.y.z` 网段的 Tailscale IP。

2. **打开电脑端 `/setup` 配置页**
   - 双击 **`START.cmd`**，或在浏览器打开 `http://127.0.0.1:8899/setup`（使用终端打印的 `#token=` 链接）。
   - Pocket Cove 会自动探测并把 **`Tailscale · 100.x.y.z`** 排在二维码上方作为优先推荐线路。

3. **用手机 Pocket Cove 扫码配对**
   - 打开手机端 Pocket Cove，扫描二维码即可接入。
   - 如果这台电脑此前已在家里局域网配对过，重新扫码会**自动合并到同一台电脑档案中**（不会创建重复电脑）——在家走局域网，出门切 5G 自动走 Tailscale。

### 3 个常见坑与速解

- **Windows Defender 防火墙拦截 `8899` 端口**
  直接在 `/setup` 页面点击端口卡片里的一键 **「放行端口」** 按钮即可自动创建入站规则（如提示需管理员权限，按页面复制的命令在管理员命令提示符执行一次）。
- **人离开后电脑自动深度休眠导致断连**
  在 Windows 电源计划中将接通电源时的“使计算机进入睡眠状态”设为 **`从不（Never）`**，并在 `/setup` 页面开启 **「开机自启动」**，重启登录桌面后网关会自动在后台拉起。
- **公司 / 校园网严格 NAT 挡住 UDP 直连**
  无需折腾路由器端口映射；Tailscale 在直连受阻时会自动回退到端到端加密的 DERP 中继节点，保持稳定连通。

### 进阶备选（自备公网服务器）

如果你已有自己的公网 VPS 与域名，也可以将本机网关放在 HTTPS 反向代理后暴露（可选搭配 `.p12` mTLS 客户端证书）。Android 客户端出于安全策略会主动拦截公网明文 `http://` 地址。

---

## English Guide

**Direct Answer**: Pocket Cove has **no central cloud server** — your code, sessions, and keys never leave your devices. For 99% of users who do not run a public VPS and domain, **Tailscale (free personal plan)** is the simplest and safest way to control your PC over 5G or office Wi-Fi.

### 3-Step Setup

1. **Install Tailscale on both your PC and Android phone and sign into the same account**
   - Download: <https://tailscale.com/download> (Android app available via Google Play or the download page)
   - CLI quick install:
     - Windows: `winget install -e --id Tailscale.Tailscale`
     - macOS: `brew install --cask tailscale`
   - Confirm both devices show an active `100.x.y.z` IP address.

2. **Open your PC gateway `/setup` page**
   - Double-click **`START.cmd`**, or open `http://127.0.0.1:8899/setup` (using the `#token=` URL printed at startup).
   - Pocket Cove automatically detects Tailscale and prioritizes **`Tailscale · 100.x.y.z`** above the QR code.

3. **Scan the QR code in Pocket Cove on your phone**
   - Open Pocket Cove on Android and scan the QR code.
   - If you already paired this PC on home Wi-Fi, re-scanning **merges automatically into the same PC profile** (no duplicate computer created) — LAN at home, Tailscale automatically when you leave Wi-Fi.

### 3 Common Pitfalls & Quick Fixes

- **Windows Defender Firewall blocking port `8899`**
  Click the 1-click **Allow Port** button directly inside `/setup` (if Windows requests elevation, run the copied command once in an administrator Command Prompt).
- **PC going into deep sleep while you are away**
  Set your Windows Power Plan **"Put computer to sleep"** (Plugged in) to **`Never`**, and enable **Start on Login** in `/setup` so the gateway starts automatically in the background after a reboot.
- **Corporate / campus NAT blocking direct UDP**
  No router port forwarding is needed — Tailscale automatically falls back to end-to-end encrypted DERP relays whenever direct peer-to-peer UDP is blocked.

### Optional Power-User Note

Users with their own VPS and domain can alternatively expose the gateway behind an HTTPS reverse proxy (with optional `.p12` mTLS client cert). Public plaintext `http://` is intentionally blocked by Android.
