# Security Policy

## Trust Model

Pocket Cove (codename `agent-pocket`) is designed as a **local-first** personal workbench with strict transport boundaries:

1. **Bind Modes (`0.0.0.0` LAN Pairing vs Loopback-Only)**:
   - One-command setup (`npm run up` / `START.cmd`) detects your local LAN/Tailscale IPv4 interface and binds `0.0.0.0` so your phone can pair on the same private network.
   - For USB-only (`adb reverse`) or single-host usage, pass `--bind loopback` (`npm run up -- --bind loopback` or `npm run init -- --loopback`) to restrict the gateway strictly to `127.0.0.1`.
   - Local control routes (`/__agent_pocket/stop`) enforce strict loopback-only access (`403` for non-loopback, `405` for non-POST, `401` for invalid control token).
2. **High-Entropy Bearer Authentication**:
   - Every protected HTTP and SSE route requires the `appKey` configured in your local `gateway.json`.
   - Startup automatically rejects short (`<16` chars), placeholder (`replace-with*`, `change-me*`, `your-app-key*`), or repeated-character keys. Never commit `gateway.json` to version control.
3. **Transport Security**:
   - On Android, plaintext `http://` is permitted **only** on the direct LAN channel for verified loopback (`127.0.0.0/8`, `localhost`, `::1`), RFC1918 private LAN (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`, `fe80::/10`), ULA (`fc00::/7`), Tailscale CGNAT (`100.64/10`), and `.local` hosts — public IP/domain `http://` is hard-blocked in app code.
   - Public `direct_mtls` and cloud relay channels strictly enforce `https://` and never transmit `X-Pocket-App-Key` over cleartext connections.
4. **No Embedded Production Secrets**:
   - This open-source repository ships zero release keystores, zero mTLS certificates, zero real `appKey` values, and zero personal session data.

## Reporting a Vulnerability

If you discover a security issue (such as authentication bypass, path traversal, or unintended data exposure), please **do not** open a public issue with exploit details. Contact the repository maintainer privately via GitHub Security Advisories so a fix can be prepared before disclosure.
