# Security Policy

## Trust Model

Pocket Cove (codename `agent-pocket`) is designed as a **local-first** personal workbench with strict transport boundaries:

1. **Bind Modes (`0.0.0.0` LAN Pairing vs Loopback-Only)**:
   - One-command setup (`npm run up` / `START.cmd`) detects your local LAN/Tailscale IPv4 interface and binds `0.0.0.0` so your phone can pair on the same private network.
   - For USB-only (`adb reverse`) or single-host usage, pass `--bind loopback` (`npm run up -- --bind loopback` or `npm run init -- --loopback`) to restrict the gateway strictly to `127.0.0.1`.
   - Local control routes (`/__agent_pocket/stop`, `/__agent_pocket/artifacts` in [gateway/http/local-control-routes.mjs](gateway/http/local-control-routes.mjs)) enforce strict loopback-only access (`403` for non-loopback on `/stop`, `405` for wrong method, `401` for invalid `X-Pocket-Control` token).
2. **High-Entropy Bearer Authentication**:
   - Every protected HTTP and SSE route requires the `appKey` configured in your local `gateway.json` (`0600`).
   - Startup automatically rejects short (`<16` chars), placeholder (`replace-with*`, `change-me*`, `your-app-key*`), or repeated-character keys. Never commit `gateway.json` to version control.
3. **Transport Security**:
   - On Android ([PocketHttp.java](android-compose/app/src/main/java/com/lumi/agentpocket/PocketHttp.java), [network_security_config.xml](android-compose/app/src/main/res/xml/network_security_config.xml)), plaintext `http://` is permitted **only** on the direct LAN channel for verified loopback (`127.0.0.0/8`, `localhost`, `::1`), RFC1918 private LAN (`10/8`, `172.16/12`, `192.168/16`), link-local (`169.254/16`, `fe80::/10`), ULA (`fc00::/7`), Tailscale CGNAT (`100.64/10`), and `.local` hosts — public IP/domain `http://` is hard-blocked in app code.
   - Public `direct_mtls` and relay channels strictly enforce `https://` and never transmit `X-Pocket-App-Key` over cleartext connections.
4. **No Embedded Production Secrets**:
   - This open-source repository ships zero release keystores, zero mTLS certificates, zero real `appKey` values, zero personal session data, and zero embedded release trust roots (verified by [scripts/oss-hygiene-check.mjs](scripts/oss-hygiene-check.mjs)).

## In-App Self-Update (`REQUEST_INSTALL_PACKAGES`) Security Model

[AndroidManifest.xml](android-compose/app/src/main/AndroidManifest.xml) declares `android.permission.REQUEST_INSTALL_PACKAGES` solely so the app can hand a verified update APK to Android's system PackageInstaller (`Intent.ACTION_VIEW` with `application/vnd.android.package-archive`, using a scoped `FileProvider` rooted at `cache/app-updates/` in [attachment_paths.xml](android-compose/app/src/main/res/xml/attachment_paths.xml)). Updates never install silently — Android always prompts the user and independently enforces matching APK signing certificates on in-place upgrades.

Every in-app update passes through a five-stage cryptographic and integrity chain before reaching the Android PackageInstaller:

1. **Embedded ECDSA P-256 Trust Root**:
   - Official release builds embed a Base64URL-encoded X.509 SPKI `EC` public key in `assets/agent-pocket-update-root.txt`, verified with `SHA256withECDSA` in [UpdateDelta.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/UpdateDelta.kt) (`UpdateDelta.offer`) and [UiConfigStore.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/UiConfigStore.kt) (`UiConfigStore.readEmbeddedRootKey`).
2. **Signed Publisher Grant (`signedUpdate.grant`)**:
   - Verified against the embedded root public key (payload capped at `2,048` bytes). The grant pins `schema == 1`, exact `packageName`, exact `channel` (`stable` or `dev`), an explicit version window (`firstVersion..lastVersion`), and an `expiresAt` deadline (`expiresAt > nowMs`), delegating release signing to a scoped publisher `publicKey` ([UpdateDelta.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/UpdateDelta.kt)).
3. **Signed Release Manifest (`signedUpdate.release`)**:
   - Verified against the publisher key from the grant (payload capped at `16,384` bytes). Every manifest attribute (`schema`, `channel`, `packageName`, `versionCode`, `versionName`, `bytes`, `sha256`, `signerSha256`, `downloadPath`, `publishedAt`) must match the served manifest ([gateway/bff/app-releases.mjs](gateway/bff/app-releases.mjs)) verbatim, and [AppUpdateController.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/AppUpdateController.kt) enforces per-channel monotonic anti-rollback (`highest_signed_update_version`).
4. **APK Signer SHA-256 Pinning**:
   - [AppUpdater.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/AppUpdater.kt) reads the installed app's signing certificate SHA-256 (`GET_SIGNING_CERTIFICATES` on API 28+) and enforces matching `packageName`, `versionCode`, and `signerSha256` both when evaluating a manifest (`evaluateRelease`) and when inspecting the downloaded/reconstructed APK archive (`verifyDownloadedApkArchive`).
5. **`bsdiff4` Incremental Reconstruction & Full SHA-256 Verification**:
   - For incremental updates, [AppUpdateController.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/AppUpdateController.kt) hashes the installed base APK (`applicationInfo.sourceDir`) against `delta.baseSha256`.
   - [PocketUpdateDownloader.java](android-compose/app/src/main/java/com/lumi/agentpocket/PocketUpdateDownloader.java) enforces strict `/api/app/updates/<versionCode>/...` paths, a `200 MiB` size ceiling, `ETag`/`If-Range` resume fingerprint matching, exact byte-length verification, and full-file SHA-256 verification on both `.bsdiff` patches and full `.apk` downloads.
   - `UpdateDelta.rebuild` ([UpdateDelta.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/UpdateDelta.kt)) applies the `BSDIFF40` patch under strict bounds (`200 MiB` max output, `1,000,000` instruction cap, full EOF check on control/diff/extra streams).
   - Before handing off to Android's PackageInstaller, [AppUpdateController.kt](android-compose/app/src/main/kotlin/com/lumi/agentpocket/core/update/AppUpdateController.kt) verifies the reconstructed APK's exact byte length, full SHA-256 (`rel.sha256`), and archive signature (`verifyDownloadedApkArchive`). Any rejected delta is recorded and falls back to a verified full APK download; cached APKs are re-verified via `ApkVerificationBinding` immediately before `triggerSystemInstall`.

**Source Builds & Custom Trust Roots**: This open-source repository intentionally ships **without** `assets/agent-pocket-update-root.txt`. Builds compiled directly from source cleanly skip signed `bsdiff4` delta and signed UI-config verification (and refuse unsigned `dev` channel updates, while APK upgrades remain pinned to your build's own signing certificate). If you self-host updates for a fork or private build, you can generate your own ECDSA P-256 keypair and place the Base64URL-encoded SPKI public key at `android-compose/app/src/main/assets/agent-pocket-update-root.txt` during your release build (keep private keys out of version control).

## Local Setup Console (`/setup`) Defense-in-Depth

The local setup console (`/setup` and `/__agent_pocket/setup/*`) is hardened in [gateway/http/setup/security.mjs](gateway/http/setup/security.mjs) and [gateway/http/request.mjs](gateway/http/request.mjs) so that running the gateway on `0.0.0.0` for LAN phone pairing never exposes host configuration to other LAN devices or malicious browser tabs:

- **Loopback-Only Socket Check**: Every `/setup` page and setup API request must originate from a loopback socket (`127.0.0.1` / `::1`); remote LAN peers are rejected with `403 LOCAL_SETUP_REQUIRED`.
- **DNS-Rebinding `Host` Guard**: Requests must carry a loopback `Host` header (`127.0.0.1`, `localhost`, or `[::1]`) matching the gateway's active port (`403 INVALID_LOCAL_HOST`).
- **`Origin` & `Sec-Fetch-Site` CSRF Guard**: All mutating `POST` setup endpoints reject cross-site `Sec-Fetch-Site` values (permitting only `same-origin` or `none`) and any non-loopback or port-mismatched `Origin` header (`403 INVALID_LOCAL_ORIGIN`).
- **Per-Boot `#token=` Authentication**: On startup, the gateway generates a 256-bit random token (`randomBytes(32)`) delivered to the local browser via URL fragment (`#token=`, which is never transmitted in HTTP request paths or `Referrer` headers) and checked on `X-Pocket-Setup-Token` using constant-time comparison.
- **Hardened Browser Headers & Zero Cloud Relay**: Responses set `Cache-Control: no-store`, `X-Frame-Options: DENY`, `X-Content-Type-Options: nosniff`, `Referrer-Policy: no-referrer`, and a strict `Content-Security-Policy` (`default-src 'none'; connect-src 'self'; frame-ancestors 'none'`), omit CORS headers, write config updates atomically (`0600` temp file + validation + `.bak` backup), and operate with zero cloud relay.

## Recommended Deployment Profiles

| Profile | Network & Bind Configuration | Recommended APK Provenance |
| --- | --- | --- |
| **Personal Home / Office LAN** | Default `npm run up -- --open` / `START.cmd` (`0.0.0.0` on trusted private Wi-Fi) with generated high-entropy `appKey` | Official signed GitHub Release APK or local source build |
| **Tailscale / WireGuard Overlay** | Pair over Tailscale CGNAT (`100.64.0.0/10`) for end-to-end encrypted access across networks without opening router ports, or combine `--bind loopback` with SSH / USB `adb reverse tcp:8899 tcp:8899` | Official signed GitHub Release APK or local source build |
| **High-Sensitivity / Regulated / Untrusted Networks** | Bind strictly to loopback (`npm run up -- --bind loopback` or `npm run init -- --loopback`) and connect via USB `adb reverse` or a dedicated TLS/mTLS reverse proxy (`direct_mtls`, strict `https://`) | **Build from source** (`./gradlew --no-daemon :app:assembleRelease` with your own keystore) so you control build provenance, signing keys, and omit any third-party update trust root |

## Reporting a Vulnerability

If you discover a security issue (such as authentication bypass, path traversal, or unintended data exposure), please **do not** open a public issue with exploit details. Contact the repository maintainer privately via GitHub Security Advisories so a fix can be prepared before disclosure.
