import { existsSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { HttpError } from "../../shared/common.mjs";
import { SETUP_CSP } from "./security.mjs";
import { SETUP_PAGE_CSS } from "./page-styles.mjs";
import { renderSetupScript } from "./page-script.mjs";

const __SETUP_DIR = dirname(fileURLToPath(import.meta.url));

function loadAppIconBuffer(assetName, androidMipmapRel) {
  const candidates = [
    join(__SETUP_DIR, "..", "assets", assetName),
    join(__SETUP_DIR, "..", "..", "..", "android-compose", "app", "src", "main", "res", androidMipmapRel),
  ];
  for (const filePath of candidates) {
    if (existsSync(filePath)) {
      return readFileSync(filePath);
    }
  }
  return null;
}

const APP_ICON_DAY_BUFFER = loadAppIconBuffer("app-icon-day.webp", join("mipmap-xxhdpi", "ic_launcher.webp"));
const APP_ICON_NIGHT_BUFFER = loadAppIconBuffer("app-icon-night.webp", join("mipmap-night-xxhdpi", "ic_launcher.webp"));
const APP_ICON_DAY_DATA_URI = APP_ICON_DAY_BUFFER
  ? `data:image/webp;base64,${APP_ICON_DAY_BUFFER.toString("base64")}`
  : "";
const APP_ICON_NIGHT_DATA_URI = APP_ICON_NIGHT_BUFFER
  ? `data:image/webp;base64,${APP_ICON_NIGHT_BUFFER.toString("base64")}`
  : "";

const STATIC_ASSETS = new Map([
  ["/setup/assets/app-icon-day.webp", { buffer: APP_ICON_DAY_BUFFER, contentType: "image/webp" }],
  ["/setup/assets/app-icon-night.webp", { buffer: APP_ICON_NIGHT_BUFFER, contentType: "image/webp" }],
]);

export function renderSetupHtml() {
  return `<!doctype html>
<html lang="zh-CN" data-skin="glass" data-theme="dark">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Pocket Cove · Local Setup</title>
<link id="faviconLink" rel="icon" type="image/webp" href="${APP_ICON_NIGHT_DATA_URI || APP_ICON_DAY_DATA_URI}">
<style>
${SETUP_PAGE_CSS}
</style>
</head>
<body>
<div class="shell">
  <header class="topbar">
    <div class="brand">
      <div class="brand-emblem" aria-label="Pocket Cove">
        <img class="brand-icon brand-icon-day" src="${APP_ICON_DAY_DATA_URI}" alt="Pocket Cove" width="34" height="34">
        <img class="brand-icon brand-icon-night" src="${APP_ICON_NIGHT_DATA_URI}" alt="Pocket Cove" width="34" height="34">
      </div>
      <div class="brand-title">
        <h1 id="brandTitle">Pocket Cove</h1>
        <span class="status-pill" id="liveBadge">
          <span id="liveDot" class="live-dot"></span>
          <span id="liveBadgeText">127.0.0.1</span>
        </span>
      </div>
    </div>

    <div class="header-dock">
      <div class="skin-switch" role="group" aria-label="Skin">
        <button type="button" id="skinGlassBtn">
          <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5"><path d="M8 1.5l1.6 3.9 3.9 1.6-3.9 1.6L8 12.5 6.4 8.6 2.5 7l3.9-1.6L8 1.5z"/></svg>
          <span id="skinGlassLbl"></span>
        </button>
        <button type="button" id="skinPaperBtn">
          <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5"><rect x="3" y="2" width="10" height="12" rx="1.5"/><path d="M5.5 5.5h5M5.5 8h5M5.5 10.5h3.5"/></svg>
          <span id="skinPaperLbl"></span>
        </button>
      </div>
      <button type="button" id="themeBtn" class="dock-btn icon-only" aria-label="Toggle theme"></button>
      <button type="button" id="langBtn" class="dock-btn">EN</button>
      <button type="button" id="refreshBtn" class="dock-btn icon-only hidden" aria-label="Refresh">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M13.5 8a5.5 5.5 0 1 1-1.35-3.6"/><path d="M13.5 2.5v2.7h-2.7"/></svg>
      </button>
      <button type="button" id="checkUpdateBtn" class="dock-btn hidden" aria-label="Check Update">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 12.2V3.8"/><path d="M4.8 6.8 8 3.6l3.2 3.2"/><path d="M3.2 13.4h9.6"/></svg>
        <span id="checkUpdateLbl"></span>
      </button>
      <button type="button" id="stopGatewayBtn" class="dock-btn danger-soft hidden" aria-label="Stop Service">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><path d="M8 2.2v5.1"/><path d="M4.6 4.4a5.2 5.2 0 1 0 6.8 0"/></svg>
        <span id="stopGatewayLbl"></span>
      </button>
      <div class="header-more-wrap hidden" id="moreMenuWrap">
        <button type="button" id="moreMenuBtn" class="dock-btn icon-only header-more-btn" aria-label="More" aria-haspopup="menu" aria-expanded="false" aria-controls="moreMenuDropdown">
          <svg viewBox="0 0 16 16" fill="currentColor" aria-hidden="true">
            <circle cx="3.2" cy="8" r="1.35"/>
            <circle cx="8" cy="8" r="1.35"/>
            <circle cx="12.8" cy="8" r="1.35"/>
          </svg>
          <span id="moreUnreadDot" class="unread-dot hidden" aria-hidden="true"></span>
        </button>
        <div id="moreMenuDropdown" class="header-dropdown hidden" role="menu">
          <button type="button" id="openDesktopBtn" class="header-dropdown-item hidden" role="menuitem"></button>
          <button type="button" id="restoreDesktopBtn" class="header-dropdown-item hidden" role="menuitem"></button>
          <button type="button" id="openFwHistoryBtn" class="header-dropdown-item" role="menuitem">
            <span class="header-dropdown-label">
              <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.5" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
                <path d="M8 1.8 13.2 4v3.8c0 3.1-2.2 5.4-5.2 6.4-3-1-5.2-3.3-5.2-6.4V4L8 1.8z"/>
                <path d="M8 5.2v2.9l1.8 1.2"/>
              </svg>
              <span id="openFwHistoryLbl"></span>
            </span>
            <span id="fwHistoryMenuDot" class="unread-dot-inline hidden" aria-hidden="true"></span>
          </button>
        </div>
      </div>
    </div>
  </header>

  <div id="desktopFeedback" class="banner hidden" role="status" aria-live="polite"></div>
  <div id="updateBanner" class="update-banner hidden" role="status" aria-live="polite">
    <div class="update-banner-main">
      <span id="updateBannerText"></span>
      <a id="updateReleaseLink" class="setup-action mini hidden" href="#" target="_blank" rel="noopener noreferrer"></a>
    </div>
    <div class="btn-group">
      <button type="button" class="mini primary hidden" id="updateApplyOpenBtn"></button>
      <span class="confirm-inline hidden" id="updateConfirmBox">
        <button type="button" class="mini primary" id="updateConfirmBtn"></button>
        <button type="button" class="mini ghost" id="updateCancelBtn"></button>
      </span>
      <button type="button" class="mini ghost icon-only" id="updateDismissBtn" aria-label="Close">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><path d="M4 4l8 8M12 4l-8 8"/></svg>
      </button>
    </div>
  </div>
  <section id="stopConfirmSheet" class="surface-card stop-confirm-card hidden" role="alertdialog" aria-labelledby="stopConfirmTitle" aria-describedby="stopConfirmDesc">
    <div class="stop-confirm-head">
      <div class="stop-power-badge warn" aria-hidden="true">
        <svg viewBox="0 0 20 20" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M10 2.8v6.2"/><path d="M5.7 5.5a6.5 6.5 0 1 0 8.6 0"/></svg>
      </div>
      <div class="stop-confirm-copy">
        <h2 class="card-title" id="stopConfirmTitle"></h2>
        <p class="hero-tip" id="stopConfirmDesc" style="margin:4px 0 0;"></p>
      </div>
    </div>
    <div class="stop-confirm-actions">
      <button type="button" id="stopConfirmBtn" class="danger-solid"></button>
      <button type="button" id="stopCancelBtn" class="ghost"></button>
    </div>
    <div id="stopConfirmErr" class="banner err hidden" style="margin-top:10px;"></div>
  </section>

  <section id="stoppedCard" class="surface-card stopped-card hidden" role="status" aria-live="polite">
    <div class="stopped-hero">
      <div class="stop-power-badge stopped" aria-hidden="true">
        <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"><path d="M12 3.2v7.6"/><path d="M6.8 6.5a7.8 7.8 0 1 0 10.4 0"/></svg>
      </div>
      <h2 class="stopped-title" id="stoppedTitle"></h2>
      <p class="stopped-subtitle" id="stoppedSubtitle"></p>
      <div class="stopped-restart-box">
        <span class="stopped-restart-label" id="stoppedRestartLabel"></span>
        <code class="stopped-restart-cmd" id="stoppedRestartHint"></code>
      </div>
      <div class="stopped-actions">
        <button type="button" id="recheckGatewayBtn" class="primary"></button>
      </div>
      <div id="stoppedStatusBanner" class="banner warn hidden" style="margin-top:14px;width:100%;"></div>
    </div>
  </section>

  <section id="authCard" class="surface-card auth-card hidden">
    <div class="card-head">
      <h2 class="card-title" id="authTitle"></h2>
    </div>
    <p class="hero-tip" id="authHint" style="margin:0 0 14px;"></p>
    <form id="authForm">
      <div style="margin-bottom:12px;">
        <label class="field-label" for="tokenInput" id="tokenLabel"></label>
        <input id="tokenInput" type="password" autocomplete="off" spellcheck="false" required>
      </div>
      <button type="submit" class="primary" id="unlockBtn" style="width:100%;height:36px;"></button>
      <div id="authErr" class="banner err hidden" style="margin-top:10px;"></div>
    </form>
  </section>

  <main id="appMain" class="stack hidden">
    <section id="terminalConsent" class="surface-card hidden" aria-labelledby="terminalTitle">
      <div class="tile-row">
        <h2 class="card-title" id="terminalTitle"></h2>
        <span id="terminalAccount"></span>
      </div>
      <p id="terminalImpact" class="sheet-body"></p>
      <div id="terminalRequests" aria-live="polite"></div>
      <div id="terminalReverse" aria-live="polite"></div>
    </section>

    <!-- ABOVE THE FOLD: 3-STEP ONBOARDING & PAIRING STUDIO -->
    <section class="surface-card">
      <div id="pairSuccessBanner" class="pair-success-banner hidden" role="status" aria-live="polite">
        <div class="pair-success-main">
          <span class="pair-success-icon" aria-hidden="true">
            <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3.2 8.4 6.5 11.7 12.8 4.8"/></svg>
          </span>
          <span id="pairSuccessText" class="pair-success-text"></span>
        </div>
        <button type="button" class="mini primary hidden" id="pairSuccessAutostartBtn"></button>
      </div>

      <div class="hero-grid">
        <!-- LEFT: STEP 2 · SCULPTED QR STAGE -->
        <div class="qr-stage">
          <div class="step-heading step-heading-center">
            <span class="step-badge">2</span>
            <span id="step2Label" class="step-label"></span>
          </div>
          <div class="qr-bezel">
            <span class="qr-tape" aria-hidden="true"></span>
            <div class="qr-inner">
              <div class="qr-wrap" id="qrSlot" aria-live="polite"></div>
            </div>
          </div>
          <div class="qr-endpoint" id="qrCaption"></div>
          <div class="addr-bar" id="addrPills"></div>
          <div class="uri-action">
            <button type="button" class="uri-copy-btn" id="copyUriBtn">
              <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"><rect x="5" y="5" width="8" height="8" rx="1.6"/><path d="M3 10.5V4a1.5 1.5 0 0 1 1.5-1.5H11"/></svg>
              <span id="copyUriLbl"></span>
            </button>
            <div class="uri-preview" id="pairUriText"></div>
          </div>
        </div>

        <!-- RIGHT: FOCUSED 3-STEP CHECKLIST -->
        <div class="right-stack">
          <div class="hero-lead">
            <div class="hero-title-row">
              <h2 class="hero-headline" id="pairTitle"></h2>
              <div class="demo-note">
                <span id="demoText"></span>
              </div>
            </div>
            <div class="hero-scan-callout">
              <span class="hero-scan-icon" aria-hidden="true">
                <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round"><path d="M2.5 5.5V4a1.5 1.5 0 0 1 1.5-1.5h1.5M10.5 2.5H12A1.5 1.5 0 0 1 13.5 4v1.5M13.5 10.5V12a1.5 1.5 0 0 1-1.5 1.5h-1.5M5.5 13.5H4A1.5 1.5 0 0 1 2.5 12v-1.5"/><path d="M4.5 8h7"/></svg>
              </span>
              <p class="hero-tip" id="pairTip"></p>
            </div>
          </div>

          <!-- STEP 1: NETWORK READY + FIREWALL + TAILSCALE -->
          <div class="step-group">
            <div class="step-heading">
              <span class="step-badge">1</span>
              <span id="step1Label" class="step-label"></span>
            </div>

            <!-- FIREWALL TACTILE ROW -->
            <div class="tile">
              <div class="tile-row">
                <div class="tile-left">
                  <span class="dot neutral" id="fwDot"></span>
                  <span class="tile-title" id="fwTitle"></span>
                  <span class="tag neutral" id="fwStatusTag"></span>
                  <span class="tag neutral" id="scopeTag"></span>
                </div>
                <div class="btn-group">
                  <button type="button" class="mini ghost icon-only" id="fwInfoBtn" aria-label="Firewall info" title="Details">
                    <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.6"><circle cx="8" cy="8" r="6"/><path d="M8 7.2v3.6M8 5h.01" stroke-linecap="round"/></svg>
                  </button>
                  <button type="button" class="mini primary hidden" id="fwAllowOpenBtn"></button>
                  <button type="button" class="mini danger-soft hidden" id="fwRemoveOpenBtn"></button>
                </div>
              </div>

              <div id="fwInfoDrawer" class="sheet hidden">
                <p class="sheet-body" id="fwScopeNote"></p>
                <div class="mono-code hidden" id="fwInfoCmd"></div>
              </div>

              <div id="fwBlockNotice" class="fw-block-box hidden"></div>

              <div id="fwAllowConfirmPanel" class="sheet hidden">
                <div class="sheet-title" id="fwAllowConfirmTitle"></div>
                <p class="sheet-body" id="fwAllowConfirmBody"></p>
                <div class="mono-code" id="fwAllowCmdPreview"></div>
                <div class="btn-group">
                  <button type="button" class="mini primary" id="fwAllowConfirmBtn"></button>
                  <button type="button" class="mini ghost" id="fwAllowCancelBtn"></button>
                </div>
              </div>

              <div id="fwRemoveConfirmPanel" class="sheet hidden">
                <div class="sheet-title" id="fwRemoveConfirmTitle"></div>
                <p class="sheet-body" id="fwRemoveConfirmBody"></p>
                <div class="mono-code" id="fwRemoveCmdPreview"></div>
                <div class="btn-group">
                  <button type="button" class="mini danger-soft" id="fwRemoveConfirmBtn"></button>
                  <button type="button" class="mini ghost" id="fwRemoveCancelBtn"></button>
                </div>
              </div>

              <div id="fwElevationBox" class="sheet hidden">
                <div class="sheet-title" id="fwElevationTitle"></div>
                <p class="sheet-body" id="fwElevationHint"></p>
                <div class="mono-code" id="fwElevationCmd"></div>
                <div class="btn-group">
                  <button type="button" class="mini primary" id="fwCopyAdminCmdBtn"></button>
                </div>
              </div>

              <div id="fwToast" class="banner hidden"></div>
            </div>

            <!-- TAILSCALE ENVIRONMENT & 3-STEP 5G REMOTE GUIDE -->
            <div class="tile hidden" id="tsTile">
              <div class="tile-row">
                <div class="tile-left">
                  <span class="dot neutral" id="tsDot"></span>
                  <span class="tile-title" id="tsTitle">Tailscale</span>
                  <span class="tag neutral" id="tsStatusTag"></span>
                </div>
                <div class="btn-group">
                  <button type="button" class="mini hidden" id="tsCopyCmdBtn"></button>
                  <a class="mini primary hidden" id="tsDownloadLink" href="https://tailscale.com/download" target="_blank" rel="noopener noreferrer" style="text-decoration:none;display:inline-flex;align-items:center;"></a>
                </div>
              </div>
              <div class="sheet hidden" id="tsHintSheet" style="margin-top:4px;">
                <p class="sheet-body" id="tsHintBody"></p>
                <div class="mono-code hidden" id="tsInstallCmd"></div>
              </div>
              <details id="tsGuideDetails" class="ts-guide">
                <summary id="tsGuideSummary"></summary>
                <ol class="ts-guide-list">
                  <li id="tsGuideStep1"></li>
                  <li id="tsGuideStep2"></li>
                  <li id="tsGuideStep3"></li>
                </ol>
              </details>
            </div>
          </div>

          <!-- STEP 3: START ON LOGIN + LOCAL ENGINES -->
          <div class="step-group">
            <div class="step-heading">
              <span class="step-badge">3</span>
              <span id="step3Label" class="step-label"></span>
            </div>

            <!-- AUTOSTART ON LOGIN -->
            <section class="tile hidden" id="autostartTile" aria-labelledby="autostartTitle">
              <div class="tile-row">
                <div class="tile-left">
                  <span class="dot neutral" id="autostartDot"></span>
                  <span class="tile-title" id="autostartTitle"></span>
                  <span class="tag neutral" id="autostartStatusTag"></span>
                </div>
                <div class="btn-group">
                  <button type="button" class="mini" id="autostartToggleBtn"></button>
                </div>
              </div>
              <p class="field-hint" id="autostartHint"></p>
              <div id="autostartToast" class="banner hidden"></div>
            </section>

            <!-- LOCAL SERVICES & QUICK DIAGNOSTICS -->
            <div class="tile">
              <div class="tile-row">
                <span class="tile-title" id="healthTitle"></span>
                <button type="button" class="mini" id="runDiagBtn"></button>
              </div>
              <div class="adapter-grid" id="adapterList"></div>
              <div class="diag-list hidden" id="diagBox"></div>
            </div>

            <!-- OPTIONAL BROWSER BRIDGE (AUTO-VISIBLE WHEN INSTALLED) -->
            <section class="tile hidden" id="browserBridgeTile" aria-labelledby="studioTitle">
              <div class="tile-row">
                <div class="tile-left">
                  <span class="dot neutral" id="studioDot"></span>
                  <span class="tile-title" id="studioTitle"></span>
                </div>
                <div class="btn-group">
                  <button type="button" class="mini primary hidden" id="studioLaunchNowBtn"></button>
                  <button type="button" class="mini hidden" id="studioDynamicBtn"></button>
                  <button type="button" class="mini" id="studioToggleBtn"></button>
                </div>
              </div>
              <p class="sheet-body" id="studioStatus" aria-live="polite"></p>
              <div id="studioRestart" class="banner warn hidden"></div>
              <div id="studioToast" class="banner hidden" role="status" aria-live="polite"></div>
              <details id="studioCommands" class="advanced hidden">
                <summary id="studioCommandsTitle"></summary>
                <p class="field-hint" id="studioCommandHint"></p>
                <p class="field-hint" id="studioOutputPath"></p>
                <div class="mono-code" id="studioBuildCommand"></div>
                <button type="button" class="mini" id="studioBuildCopy"></button>
                <div id="studioLauncher">
                  <div class="mono-code" id="studioLaunchCommand"></div>
                  <button type="button" class="mini" id="studioLaunchCopy"></button>
                </div>
              </details>
              <div id="studioError" class="banner hidden"></div>
            </section>
          </div>
        </div>
      </div>
    </section>

    <!-- PROGRESSIVE DISCLOSURE: ADVANCED TOOLS DRAWER -->
    <details id="advancedOpsDetails" class="surface-card advanced-ops">
      <summary class="advanced-ops-summary">
        <span class="advanced-ops-heading">
          <span id="advancedOpsTitle" class="card-title"></span>
        </span>
        <span id="advancedOpsMeta" class="tag neutral"></span>
      </summary>
      <div class="advanced-ops-body">
        <!-- APP KEY CAPSULE -->
        <div class="tile">
          <div class="tile-row">
            <div class="tile-left">
              <span class="tile-label" id="keyLabel">App Key</span>
              <div class="mono-pill" id="appKeyBox"></div>
            </div>
            <div class="btn-group">
              <button type="button" class="mini" id="toggleKeyBtn"></button>
              <button type="button" class="mini" id="copyKeyBtn"></button>
              <button type="button" class="mini danger-soft" id="rotateKeyBtn"></button>
              <span class="confirm-inline hidden" id="rotateConfirmBox">
                <button type="button" class="mini danger-soft" id="rotateConfirmBtn"></button>
                <button type="button" class="mini ghost" id="rotateCancelBtn"></button>
              </span>
            </div>
          </div>
          <div id="pairToast" class="banner ok hidden"></div>
        </div>

        <section class="tile hidden" id="peerTile" aria-labelledby="peerTitle" aria-live="polite">
          <div class="tile-row">
            <div class="tile-left">
              <span class="tile-title" id="peerTitle"></span>
              <span class="tag neutral" id="peerCount"></span>
            </div>
          </div>
          <p class="sheet-body" id="peerNames"></p>
          <p class="field-hint" id="peerHint"></p>
          <div id="peerTerminalActions"></div>
        </section>

        <section class="tile hidden" id="sshSetupTile" aria-labelledby="sshTitle">
          <div class="tile-row">
            <div class="tile-left">
              <span class="tile-title" id="sshTitle"></span>
              <span class="tag neutral" id="sshStatus"></span>
            </div>
            <div class="btn-group">
              <a class="setup-action mini primary hidden" id="sshWindowsSettings" href="ms-settings:optionalfeatures"></a>
              <button type="button" class="mini hidden" id="sshServicesCopy"></button>
            </div>
          </div>
          <p class="field-hint" id="sshSetupHint"></p>
        </section>
      </div>
    </details>

    <!-- BELOW THE FOLD: GATEWAY SETTINGS -->
    <section class="surface-card">
      <div class="card-head">
        <h2 class="card-title" id="cfgTitle"></h2>
        <span class="path-caption" id="configPathText"></span>
      </div>
      <form id="cfgForm">
        <div class="form-row-top">
          <div>
            <span class="field-label" id="bindLabel"></span>
            <div class="seg" role="group">
              <button type="button" id="bindLanBtn"></button>
              <button type="button" id="bindLocalBtn"></button>
            </div>
          </div>
          <div>
            <label class="field-label" for="portInput" id="portLabel"></label>
            <input id="portInput" type="number" min="1024" max="65535" step="1" required>
          </div>
        </div>
        <div class="fields-grid" id="generalFields"></div>
        <details class="advanced hidden" id="advancedSection">
          <summary id="advancedSummary"></summary>
          <div id="advancedFields"></div>
        </details>
        <div id="restartBanner" class="banner warn hidden" style="margin-top:12px;"></div>
        <div id="saveBanner" class="banner hidden" style="margin-top:12px;"></div>
        <div class="form-foot">
          <span class="field-hint" id="bindNote" style="margin:0;"></span>
          <button type="submit" class="primary" id="saveBtn"></button>
        </div>
      </form>
    </section>
  </main>
</div>

<div id="fwHistoryModal" class="modal-backdrop hidden" role="dialog" aria-modal="true" aria-labelledby="fwHistoryTitle">
  <div class="modal-card" id="fwHistoryCard">
    <div class="modal-head">
      <div class="modal-head-text">
        <h2 class="modal-title" id="fwHistoryTitle"></h2>
        <p class="modal-subtitle" id="fwHistorySubtitle"></p>
      </div>
      <button type="button" id="fwHistoryCloseBtn" class="mini ghost icon-only" aria-label="Close">
        <svg viewBox="0 0 16 16" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round"><path d="M4 4l8 8M12 4l-8 8"/></svg>
      </button>
    </div>
    <div id="fwHistoryBannerSlot" class="modal-banner-slot hidden">
      <div id="fwHistoryNotice" class="banner warn hidden"></div>
      <div id="fwHistoryRestoreTip" class="modal-tip hidden"></div>
    </div>
    <div class="modal-body" id="fwHistoryBody">
      <div id="fwHistoryLoading" class="modal-empty hidden"></div>
      <div id="fwHistoryError" class="banner err hidden"></div>
      <div id="fwHistoryEmpty" class="modal-empty hidden"></div>
      <div id="fwHistoryList" class="fw-history-list hidden"></div>
    </div>
    <div class="modal-foot hidden" id="fwHistoryFoot">
      <button type="button" class="mini" id="fwHistoryLoadMoreBtn"></button>
    </div>
  </div>
</div>

<script>
${renderSetupScript()}
</script>
</body>
</html>`;
}

function sendSecurityFramedResponse(req, res, contentType, payload) {
  res.writeHead(200, {
    "Content-Type": contentType,
    "Content-Length": payload.length,
    "Cache-Control": "no-store",
    "X-Content-Type-Options": "nosniff",
    "X-Frame-Options": "DENY",
    "Referrer-Policy": "no-referrer",
    "Content-Security-Policy": SETUP_CSP,
  });
  res.end(req.method === "HEAD" ? undefined : payload);
}

export function createSetupPageHandler() {
  const htmlBuffer = Buffer.from(renderSetupHtml(), "utf8");

  return function handleSetupPage(req, res, path) {
    if (path === "/setup" || path === "/setup/") {
      if (req.method !== "GET" && req.method !== "HEAD") {
        throw new HttpError(405, "METHOD_NOT_ALLOWED", "仅支持 GET 请求");
      }
      sendSecurityFramedResponse(req, res, "text/html; charset=utf-8", htmlBuffer);
      return true;
    }

    if (path.startsWith("/setup/assets/")) {
      if (req.method !== "GET" && req.method !== "HEAD") {
        throw new HttpError(405, "METHOD_NOT_ALLOWED", "仅支持 GET 请求");
      }
      const asset = STATIC_ASSETS.get(path);
      if (!asset?.buffer) {
        throw new HttpError(404, "NOT_FOUND", "静态资源不存在");
      }
      sendSecurityFramedResponse(req, res, asset.contentType, asset.buffer);
      return true;
    }

    throw new HttpError(404, "NOT_FOUND", "配置页面不存在");
  };
}
