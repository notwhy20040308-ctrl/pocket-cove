#!/usr/bin/env python3
"""Executable architecture, dependency-edge & decoupling gate for android-compose/."""
import argparse
import collections
import json
import pathlib
import re
import subprocess
import sys

TOOLS_DIR = pathlib.Path(__file__).resolve().parent
RATCHETS_FILE = TOOLS_DIR / "structure_ratchets.json"
ROOT = TOOLS_DIR.parent
sys.path.insert(0, str(ROOT.parent))
from scripts.release_changelog import load_release_changelog

CORE_STRICT_MODULE_RELS: tuple[tuple[str, ...], ...] = (
    ("core", "protocol-kmp"),
    ("benchmarks",),
    ("core", "ui-contract"),
    ("core", "ui-components"),
    ("core", "material-engine"),
)

# Fixed forbidden Gradle dependency edges for core/benchmark modules (compiler-enforced boundaries).
BASE_FORBIDDEN_GRADLE_DEPS: dict[str, tuple[str, ...]] = {
    "benchmarks": ("project(",),
    "core/protocol-kmp": ("project(", "androidx.compose", "libs.androidx.compose"),
    "core/ui-contract": (":app", ":core:ui-components", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule"),
    "core/ui-components": (":app", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule"),
}


def discover_skin_module_rels(root: pathlib.Path) -> tuple[tuple[str, str], ...]:
    skins_dir = root / "skins"
    if not skins_dir.is_dir():
        return ()
    rels: list[tuple[str, str]] = []
    for child in sorted(skins_dir.iterdir(), key=lambda p: p.name):
        if child.is_dir() and child.name.startswith("skin-") and (child / "build.gradle.kts").is_file():
            rels.append(("skins", child.name))
    return tuple(rels)


def discover_extension_module_rels(root: pathlib.Path) -> tuple[tuple[str, str], ...]:
    ext_dir = root / "extensions"
    if not ext_dir.is_dir():
        return ()
    rels: list[tuple[str, str]] = []
    for child in sorted(ext_dir.iterdir(), key=lambda p: p.name):
        if child.is_dir() and child.name.startswith("ext-") and (child / "build.gradle.kts").is_file():
            rels.append(("extensions", child.name))
    return tuple(rels)


def build_strict_modules(root: pathlib.Path) -> list[pathlib.Path]:
    return [
        root.joinpath(*parts)
        for parts in (*CORE_STRICT_MODULE_RELS, *discover_skin_module_rels(root), *discover_extension_module_rels(root))
    ]


def build_forbidden_gradle_deps(root: pathlib.Path) -> dict[str, tuple[str, ...]]:
    deps: dict[str, tuple[str, ...]] = dict(BASE_FORBIDDEN_GRADLE_DEPS)
    for _, skin_name in discover_skin_module_rels(root):
        mod_rel = f"skins/{skin_name}"
        if skin_name == "skin-glass":
            deps[mod_rel] = (":app", ":skins:", ":extensions:")
        else:
            deps[mod_rel] = (":app", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule")
    for _, ext_name in discover_extension_module_rels(root):
        deps[f"extensions/{ext_name}"] = (":app", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule")
    return deps


STRICT_MODULES = build_strict_modules(ROOT)
FORBIDDEN_GRADLE_DEPS = build_forbidden_gradle_deps(ROOT)
CHANGELOG_ASSET = ROOT / "app/src/main/assets/release-changelog.json"


def set_root(new_root: pathlib.Path) -> None:
    global ROOT, STRICT_MODULES, FORBIDDEN_GRADLE_DEPS, CHANGELOG_ASSET
    ROOT = new_root.resolve()
    STRICT_MODULES = build_strict_modules(ROOT)
    FORBIDDEN_GRADLE_DEPS = build_forbidden_gradle_deps(ROOT)
    CHANGELOG_ASSET = ROOT / "app/src/main/assets/release-changelog.json"
RETIRED_MODULES = (
    "core/block-host",
)
MAX_FILES_PER_DIR = 15
ADVISORY_LARGE_FILE_LOC = 800
PKG_RE = re.compile(r"^package\s+([A-Za-z0-9_.]+)", re.M)

# Strip comments & string literals before symbol checks so docs/comments never false-positive.
COMMENT_OR_STRING_RE = re.compile(
    r'"""[\s\S]*?"""|"(?:\\.|[^"\\])*"|//[^\n]*|/\*[\s\S]*?\*/',
    re.M,
)

# Real skin leakage symbols forbidden inside skin-agnostic shared modules.
FORBIDDEN_SKIN_SYMBOLS = (
    "DreamColors",
    "JournalPaper",
    "LocalPaperJournal",
    "isPaper",
    "com.kyant.backdrop",
    "com.kyant.capsule",
)

# Additional skin/legacy-sheet symbols forbidden inside optional `:extensions:ext-*` feature modules.
EXTENSION_FORBIDDEN_SYMBOLS = (
    "GlassMaterialSource",
    "PaperMaterialSource",
    "floatingChrome",
    "AdaptiveThemeBottomSheet",
    "StableGlassBottomSheet",
    "journalCard",
    "journalStamp",
    "JournalBottomSheet",
)

# Material/backdrop implementation symbols strictly forbidden inside :app `feature/` and `ui/` layers.
# All backdrop capture & optical glass rendering must live exclusively inside skin providers (`core/theme/skin/` & `core/designsystem/glass/`).
FORBIDDEN_APP_UI_MATERIAL_SYMBOLS = (
    "com.kyant.backdrop",
    "captureDownsampledBackdrop",
    "rememberDownsampledBackdropState",
    "rememberLayerBackdrop",
    "layerBackdrop",
    "LocalContentBackdrop",
    "LocalDownsampledBackdrop",
    "LocalBgBackdrop",
    "LocalGlassRendererV2",
    "GlassRendererV2",
    "GlassGlThreadEngine",
    "ViewportSurfaceObserver",
    "LocalViewportSurfaceObserver",
    "liquidGlassTier",
    "liquidGlassCardLite",
    "dayGlassSurface",
    "isPaper",
)

# P-2NW / P-2O8 decoupling blind-spot patterns tracked across `:app` `feature/` and `ui/` layers.
FEATURE_PAPER_BRANCH_RE = re.compile(
    r"\b(?:theme|tokens|skin|spec)\.paper\b|\bif\s*\([^)\n]*\bpaper\b"
)
FEATURE_GLASS_MATERIAL_SOURCE_RE = re.compile(r"\bGlassMaterialSource\b")
FEATURE_STABLE_GLASS_SHEET_RE = re.compile(r"\bStableGlassBottomSheet\b")
FEATURE_KYANT_CAPSULE_RE = re.compile(r"com\.kyant\.capsule")
FEATURE_JOURNAL_SURFACE_RE = re.compile(
    r"\b(?:journalCard|journalStamp|JournalBottomSheet)\b"
)
FEATURE_WHEN_PAPER_RE = re.compile(r"\bwhen\s*\([^)\n]*\bpaper\b")
FEATURE_DIRECT_SKIN_RESOLVE_RE = re.compile(
    r"\b(?:resolvePaperSkinTokens|resolveGlassSkinTokens|PaperSurfaceProvider|GlassSurfaceProvider|isPaperSurface)\b"
)
FEATURE_SURFACE_ROLE_RE = re.compile(r"\bsurfaceRole\s*\(")

# High-water-mark ratchets for `:app` `feature/` + `ui/` decoupling blind spots (P-2NW).
# Set at pre-wave ceilings so concurrent workers never false-fail while preventing regressions;
# coordinator tightens all watermarks cleanly on wave fan-in (e.g. MAX_FEATURE_GLASS_MATERIAL_SOURCE -> 0).
MAX_FEATURE_PAPER_BRANCH = 0
MAX_FEATURE_GLASS_MATERIAL_SOURCE = 0
MAX_FEATURE_STABLE_GLASS_SHEET = 0
MAX_FEATURE_KYANT_CAPSULE = 0
MAX_FEATURE_JOURNAL_SURFACE = 0
MAX_FEATURE_WHEN_PAPER = 0
MAX_FEATURE_DIRECT_SKIN_RESOLVE = 0
MAX_APP_IS_PAPER = 0
MAX_APP_DREAM_COLORS = 0
MAX_APP_JOURNAL_PAPER = 0

# Banned skin-leakage patterns enforced at literal ZERO for every zero-leak locked file (P-2O8 / P-2PL).
STRICT_DECOUPLED_BANNED_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("DreamColors", re.compile(r"\bDreamColors\b")),
    ("JournalPaper", re.compile(r"\bJournalPaper\b")),
    ("LocalPaperJournal", re.compile(r"\bLocalPaperJournal\b")),
    ("isPaper", re.compile(r"\bisPaper\b")),
    ("GlassMaterialSource", FEATURE_GLASS_MATERIAL_SOURCE_RE),
    ("theme.paper / if (...paper)", FEATURE_PAPER_BRANCH_RE),
    ("when (...paper)", FEATURE_WHEN_PAPER_RE),
    ("direct skin resolve/prov", FEATURE_DIRECT_SKIN_RESOLVE_RE),
    ("journalCard/journalStamp/JournalBottomSheet", FEATURE_JOURNAL_SURFACE_RE),
    ("StableGlassBottomSheet", FEATURE_STABLE_GLASS_SHEET_RE),
    ("com.kyant.capsule", FEATURE_KYANT_CAPSULE_RE),
)

# Zero-leak locked files (paths relative to app/src/main/kotlin/com/lumi/agentpocket/).
# CI FAILS immediately if any file in this list ever re-introduces a banned skin-leak token.
# Coordinator appends newly zero-leak files from each wave on fan-in.
STRICT_DECOUPLED_FILES: tuple[str, ...] = (
    # Wave 1 — Foundation controls & overlays (W1)
    "core/designsystem/components/AdaptiveDropdownMenu.kt",
    "core/designsystem/components/AdaptiveSurfaceCards.kt",
    "core/designsystem/markdown/ChatMarkdownView.kt",
    "feature/chat/slash/SlashCommandPalette.kt",
    "feature/chat/chrome/ComposerMicroTooltip.kt",
    "feature/settings/screen/Dialogs.kt",
    "feature/directory/actions/CreateSessionDialog.kt",
    # Wave 1 — Dual-widget mergers & shell/composer surfaces (W2)
    "ui/shell/PadInspectorDock.kt",
    "ui/shell/AdaptiveWorkbenchShell.kt",
    "feature/pending/PendingInteractionSurfaces.kt",
    "feature/chat/chrome/SendModeChrome.kt",
    "feature/chat/unified/UnifiedChatComposer.kt",
    "feature/chat/screen/ChatInChatSearchBar.kt",
    # Wave 1 — Pad home, command bar & reader/architecture surfaces (W3)
    "ui/shell/PadWorkbenchShell.kt",
    "ui/shell/PadHomeDashboard.kt",
    "ui/shell/home/PadHomeCommandBar.kt",
    "ui/shell/home/PadHomeOverviewCards.kt",
    "feature/reader/architecture/ArchitectureViewerSheet.kt",
    "feature/reader/FileAndDiffReaderSheet.kt",
    "feature/reader/ReaderSheetTokens.kt",
    "feature/reader/ReaderHeaderControls.kt",
    # Wave 1 — Chat stream cards, tags & attachments (W4)
    "feature/chat/stream/CollapsedCommentaryLabel.kt",
    "feature/chat/stream/ModelThoughtsCard.kt",
    "feature/chat/stream/StickyThoughtsOverlay.kt",
    "feature/chat/stream/CollapsibleUserMessage.kt",
    "feature/chat/tags/TaggedBlockCards.kt",
    "feature/chat/tags/QuestionAnswerHistoryCard.kt",
    "feature/chat/attachments/AttachmentPreview.kt",
    # Wave 2 — Home directory cards & bubble screens (W2-A)
    "feature/directory/cards/HomeAccountQuotaPanel.kt",
    "feature/directory/cards/HomeDirectoryPack.kt",
    "feature/directory/cards/HomeDirectoryWidgets.kt",
    "feature/directory/cards/HomePlatformQuotaCards.kt",
    "feature/directory/cards/WorkbenchDirectoryCards.kt",
    "feature/journal/directory/JournalPlatformLedger.kt",
    "feature/bubble/LiquidBubbleCards.kt",
    "feature/bubble/LiquidBubbleScreen.kt",
    # Wave 2 — Chat queues, tags, overflow & streaming body (W2-B)
    "feature/chat/queue/QueuedOperationsFullSheet.kt",
    "feature/chat/queue/QueuedOperationsLogic.kt",
    "feature/chat/queue/SessionScheduledTasksCard.kt",
    "feature/chat/tags/QuestionAnswerHistoryModels.kt",
    "feature/chat/tags/SessionReferenceBody.kt",
    "feature/chat/tags/XmlTagRuleRow.kt",
    "feature/chat/tags/XmlTagRulesSheet.kt",
    "feature/chat/chrome/ChatOverflowMenu.kt",
    "feature/chat/stream/StreamingMessageBody.kt",
    # Wave 2 — Chat screen & secondary host (W2-C)
    "feature/chat/screen/AgentPresenceIndicator.kt",
    "feature/chat/screen/ImmersiveChromeTuck.kt",
    "feature/chat/screen/NativeChatScreen.kt",
    "feature/chat/screen/NativeChatSheets.kt",
    "feature/chat/screen/SessionInfoSheet.kt",
    "feature/chat/screen/TurnSheetChrome.kt",
    "feature/chat/screen/WorkbenchDraftEditorSheet.kt",
    "ui/host/SecondaryChatHost.kt",
    # Wave 2 — Diagnostics (W2-D)
    "feature/diagnostics/PocketDiagnosticsScopePanels.kt",
    "feature/diagnostics/PocketDiagnosticsSections.kt",
    "feature/diagnostics/PocketDiagnosticsSheet.kt",
    # Wave 3 — Settings, pending & UI host (W3-A)
    "feature/settings/connection/DeviceHubSheet.kt",
    "feature/settings/permissions/AntigravityPermissionsSheet.kt",
    "feature/settings/permissions/CodexSessionPermissionsSheet.kt",
    "feature/settings/screen/SettingsAppearance.kt",
    "feature/settings/screen/SettingsSheetNavigation.kt",
    "feature/settings/screen/SettingsSheetWindow.kt",
    "feature/settings/screen/ThemeSkinGallery.kt",
    "feature/pending/PendingApprovalCard.kt",
    "feature/pending/PendingInteractionCardModels.kt",
    "feature/pending/PendingQuestionGroupCard.kt",
    "ui/host/PocketAppChrome.kt",
    "ui/host/PocketAppDialogs.kt",
    "ui/host/PocketAppOverlays.kt",
    # Wave 3 — Telemetry complete (W3-B)
    "feature/telemetry/rounds/CurrentWindowRoundBreakdown.kt",
    "feature/telemetry/rounds/RoundContext2DBar.kt",
    "feature/telemetry/rounds/SessionRoundUsageAgents.kt",
    "feature/telemetry/rounds/SessionRoundUsageBreakdown.kt",
    "feature/telemetry/rounds/SessionRoundUsageCards.kt",
    "feature/telemetry/rounds/SessionRoundUsageTab.kt",
    "feature/telemetry/rounds/SessionRoundUsageWindowCards.kt",
    "feature/telemetry/sheet/UsageHeatmapModels.kt",
    "feature/telemetry/tabs/SessionTelemetryCallRow.kt",
    "feature/telemetry/tabs/SessionTelemetryCallsTab.kt",
    "feature/telemetry/tabs/SessionTelemetryOverviewTab.kt",
    "feature/telemetry/tabs/SessionTelemetrySharedWidgets.kt",
    "feature/telemetry/tabs/SessionTelemetryTokenUsageCard.kt",
    "feature/telemetry/tabs/TelemetryCallsControls.kt",
    # Wave 3 — Chat, directory & browser remainder (W3-C)
    "feature/browser/BrowserPreviewCard.kt",
    "feature/chat/chrome/ChatTopBarPolicy.kt",
    "feature/chat/chrome/ComposerPermissionPill.kt",
    "feature/chat/send/SessionMessageSubmission.kt",
    "feature/chat/stream/MessageSideTuck.kt",
    "feature/chat/stream/StreamRowPresentation.kt",
    "feature/chat/unified/ComposerGlassPrimitives.kt",
    "feature/chat/unified/UnifiedMessageBubble.kt",
    "feature/directory/actions/CodexCreateSessionPolicyModels.kt",
    "feature/directory/actions/ListFastScroller.kt",
    "feature/directory/actions/ProjectSessionMenu.kt",
    "feature/directory/actions/SessionPinMenu.kt",
    "feature/directory/models/SessionDisplayStatus.kt",
    "feature/directory/state/HomeSessionsTabsModel.kt",
    "feature/directory/state/WorkbenchDirectoryRefresh.kt",
    "feature/directory/state/WorkbenchSessionDirectory.kt",
    # Wave 3 — Reader, recap, turn actions, media & UI shell (W3-D + PreviewMarkdown)
    "feature/reader/ReaderDiffViewport.kt",
    "feature/reader/ReaderDocumentViewports.kt",
    "feature/reader/ReaderStatusContent.kt",
    "feature/reader/architecture/JumpOutlineAction.kt",
    "feature/reader/architecture/OutlineContents.kt",
    "feature/recap/UsageRecapBreakdownSection.kt",
    "feature/recap/UsageRecapHeatmapCard.kt",
    "feature/recap/UsageRecapHeroCards.kt",
    "feature/recap/UsageRecapSessionList.kt",
    "feature/recap/UsageRecapTab.kt",
    "feature/recap/UsageRecapUiModels.kt",
    "feature/turnactions/NativeTurnInspector.kt",
    "feature/media/RichMediaUi.kt",
    "feature/directory/unified/UnifiedHomeHeader.kt",
    "ui/HandoffDraftAccessory.kt",
    "ui/PocketPreferences.kt",
    "ui/shell/WorkbenchAuxiliaryDock.kt",
    "core/designsystem/markdown/PreviewMarkdownFormatter.kt",
    # Wave 4 — Groups & Ideas complete (W4-A)
    "feature/groups/GroupManagementSheets.kt",
    "feature/groups/GroupsHome.kt",
    "feature/groups/MastheadIdentityWithHost.kt",
    "feature/groups/SessionDeck.kt",
    "feature/groups/SessionDeckChrome.kt",
    "feature/groups/SessionDeckFolioSection.kt",
    "feature/groups/SessionDeckSections.kt",
    "feature/groups/SessionDeckSessionRow.kt",
    "feature/ideas/HubDrawerControls.kt",
    "feature/ideas/IdeaDrawerContent.kt",
    "feature/ideas/ProjectIdeasHost.kt",
    "feature/ideas/QuickIdeaCaptureBody.kt",
    "feature/ideas/QuickIdeaCaptureCard.kt",
    "feature/ideas/QuickIdeaCaptureModels.kt",
    # Wave 4 — Hub complete (W4-B)
    "feature/hub/components/HubComposerPrimitives.kt",
    "feature/hub/components/HubCoordinatorPickerSheet.kt",
    "feature/hub/components/HubDetailCards.kt",
    "feature/hub/components/HubIssueEditorSheets.kt",
    "feature/hub/screen/ProjectHubHeaderAndTabs.kt",
    "feature/hub/screen/ProjectHubSheet.kt",
    "feature/hub/sections/HubBatchesSection.kt",
    "feature/hub/sections/HubIdeaPool.kt",
    "feature/hub/sections/HubIdeasSection.kt",
    "feature/hub/sections/HubIssuesSection.kt",
    "feature/hub/sections/HubMissionMembers.kt",
    "feature/hub/sections/HubMissionsSection.kt",
    "feature/hub/sections/HubOverviewSection.kt",
    # Wave 4 — Progress goal, run & timeline complete (W4-C)
    "feature/progress/goal/GoalInspectorActiveSections.kt",
    "feature/progress/goal/GoalInspectorIdleSections.kt",
    "feature/progress/goal/GoalInspectorModels.kt",
    "feature/progress/goal/GoalInspectorSheet.kt",
    "feature/progress/goal/GoalTaskStatusCard.kt",
    "feature/progress/goal/GoalTopStatusBadge.kt",
    "feature/progress/run/RunChangesCapsule.kt",
    "feature/progress/run/RunProgressActivityPreview.kt",
    "feature/progress/run/RunProgressDetailSheet.kt",
    "feature/progress/run/RunProgressModels.kt",
    "feature/progress/run/WorkbenchRunProgress.kt",
    "feature/progress/timeline/ProgressToolTimeline.kt",
    "feature/progress/timeline/ProgressToolTimelineDetail.kt",
    "feature/progress/timeline/ProgressToolTimelineModels.kt",
    "feature/progress/timeline/ProgressToolTimelineRows.kt",
    # Wave 4 — Subagent, Archipelago Map & Theme Studio complete (W4-D)
    "feature/progress/subagent/SubagentInspectorCards.kt",
    "feature/progress/subagent/SubagentInspectorDetail.kt",
    "feature/progress/subagent/SubagentInspectorModels.kt",
    "feature/progress/subagent/SubagentInspectorSheet.kt",
    "feature/progress/subagent/SubagentRatioText.kt",
    "feature/map/ArchipelagoCanvas.kt",
    "feature/map/chat/ArchipelagoStreamAttachments.kt",
    "feature/map/chat/ArchipelagoStreamBodyChrome.kt",
    "feature/map/chat/ArchipelagoStreamEmptyOverlay.kt",
    "feature/map/chat/ArchipelagoStreamWidgets.kt",
    # Deleted feature/themestudio/* retired in Phase 2 v3 consolidation.
    # Step 3 — Draggable Pad Split + Code Pane & Multi-Port Home Bento Lego
    "ui/shell/pad/PadSplitDragHandle.kt",
    "ui/shell/pad/PadSplitWorkspace.kt",
    "ui/shell/home/HomeBentoBuiltInWidgets.kt",
    # Phase 2 — Airtight theme hard-gate zero-leak core entry
    "core/update/AppUpdateUi.kt",
)

SKIN_DEFINITION_DIRS: tuple[str, ...] = (
    "core/theme/skin/",
    "core/theme/engine/",
    "core/designsystem/glass/",
    "core/designsystem/paper/",
)

# Zero-tolerance controls across all non-skin :app files.
ZERO_CEILING_MATERIAL3_CONTROLS: tuple[str, ...] = (
    "Switch",
    "Slider",
    "AlertDialog",
)

# Zero-tolerance controls across :app `feature/` files.
FEATURE_ZERO_CEILING_MATERIAL3_CONTROLS: tuple[str, ...] = (
    "DropdownMenu",
)

RAW_MATERIAL3_PATTERNS: tuple[tuple[str, re.Pattern[str], str], ...] = (
    ("Switch", re.compile(r"(?<!\.)\bSwitch\s*\("), "Use PocketSwitch from :core:ui-components"),
    ("Slider", re.compile(r"(?<!\.)\bSlider\s*\("), "Use PocketSlider from :core:ui-components"),
    ("AlertDialog", re.compile(r"(?<!\.)\bAlertDialog\s*\("), "Use LocalizedAlertDialog or PocketSurface(role = UiSurfaceRole.MODAL)"),
    ("DropdownMenu", re.compile(r"(?<!\.)\bDropdownMenu\s*\("), "Use PocketDropdownMenu from :core:ui-components or AdaptiveDropdownMenu"),
    ("OutlinedTextField", re.compile(r"(?<!\.)\bOutlinedTextField\s*\("), "Use PocketTextField from :core:ui-components"),
    ("Surface", re.compile(r"(?<!\.)\bSurface\s*\("), "Use PocketSurface(role = UiSurfaceRole.*) from :core:ui-components"),
    ("Button", re.compile(r"(?<!\.)\bButton\s*\("), "Use PocketButton(tone = PocketButtonTone.PRIMARY) from :core:ui-components"),
    ("OutlinedButton", re.compile(r"(?<!\.)\bOutlinedButton\s*\("), "Use PocketButton(tone = PocketButtonTone.SECONDARY) from :core:ui-components"),
    ("FilledTonalButton", re.compile(r"(?<!\.)\bFilledTonalButton\s*\("), "Use PocketButton(tone = PocketButtonTone.SECONDARY) from :core:ui-components"),
    ("TextButton", re.compile(r"(?<!\.)\bTextButton\s*\("), "Use PocketButton(tone = PocketButtonTone.GHOST) from :core:ui-components"),
    ("HorizontalDivider", re.compile(r"(?<!\.)\bHorizontalDivider\s*\("), "Use LocalUiSurfaceProvider.current.ChromeDivider(LocalUiSkinTokens.current)"),
    ("LinearProgressIndicator", re.compile(r"(?<!\.)\bLinearProgressIndicator\s*\("), "Use PocketNeutralProgressBar from :core:ui-components"),
    ("MaterialTheme.colorScheme", re.compile(r"\bMaterialTheme\.colorScheme\b"), "Use LocalUiSkinTokens.current.colors.*"),
    ("MaterialTheme.typography", re.compile(r"\bMaterialTheme\.typography\b"), "Use LocalUiSkinTokens.current.typography.*"),
)

FEATURE_UI_HEX_COLOR_RE = re.compile(r"\bColor\s*\(\s*0x[0-9A-Fa-f_]+")
CORE_SKIN_LEAK_RE = re.compile(
    r"\b(?:if|when)\s*\([^)\n]*\bpaper\b|\b(?:theme|tokens|skin|spec)\.paper\b|\bPaperMaterialSource\b|\bGlassMaterialSource\b"
)
CORE_ZERO_LEAK_PREFIXES: tuple[str, ...] = (
    "core/update/",
)
FLOATING_CHROME_RE = re.compile(r"\bfloatingChrome\b")
RETIRED_LEGACY_SKIN_BRIDGE_FILES: tuple[str, ...] = (
    "core/theme/skin/PocketSurfaceProvider.kt",
    "core/theme/skin/PocketSkinTokens.kt",
    "core/theme/skin/PocketSkinRegistry.kt",
    "core/theme/skin/PocketToUiBridge.kt",
    "core/theme/sheet/AdaptiveSheetTokens.kt",
)
RETIRED_LEGACY_SKIN_BRIDGE_SYMBOLS: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("LocalPocketSurfaceProvider", re.compile(r"\bLocalPocketSurfaceProvider\b")),
    ("LocalPocketSkinTokens", re.compile(r"\bLocalPocketSkinTokens\b")),
    ("PocketSurfaceProvider", re.compile(r"\bPocketSurfaceProvider\b")),
    ("PocketSkinTokens", re.compile(r"\bPocketSkinTokens\b")),
    ("PocketSkinRegistry", re.compile(r"\bPocketSkinRegistry\b")),
    ("PocketToUiBridge", re.compile(r"\bPocketToUiBridge\b")),
    ("AdaptiveSheetTokens", re.compile(r"\bAdaptiveSheetTokens\b")),
)


def strip_comments_and_strings(text: str) -> str:
    return COMMENT_OR_STRING_RE.sub(" ", text)


COMMENT_ONLY_RE = re.compile(r"//[^\n]*|/\*[\s\S]*?\*/", re.M)
FILE_READ_CALL_RE = re.compile(
    r"\b(?:readText|readLines|readBytes)\s*\(|\bFiles\.(?:readString|readAllLines|readAllBytes)\s*\("
)
STACK_TRACE_ELEM_RE = re.compile(r"\bStackTraceElement\s*\([^)]*\)")
PROD_SOURCE_REF_RE = re.compile(
    r"""(?:src[/\\]main[/\\]|src[/\\]main["']|\.(?:kt|java)["']|android-compose[/\\][^"'\n]*src[/\\]main)"""
)


def is_fake_source_grep_test(text: str) -> bool:
    """Flag unit tests that read `src/main` or `.kt`/`.java` source files for string-grep assertions.

    Legitimate tests reading JSON/.aptheme fixtures, `File.createTempFile` / temp dirs, or constructing
    synthetic `StackTraceElement(..., "Foo.kt", line)` frames are NOT flagged.
    """
    code = COMMENT_ONLY_RE.sub(" ", text)
    if "readCode(" in code:
        return True
    if not FILE_READ_CALL_RE.search(code):
        return False
    scrubbed = STACK_TRACE_ELEM_RE.sub(" ", code)
    return bool(PROD_SOURCE_REF_RE.search(scrubbed))


def check_fake_source_grep_tests() -> list[str]:
    """Permanent repo-wide hard gate: ban source-grep fake tests across all **/src/test/** files."""
    errors: list[str] = []
    for path in sorted(ROOT.rglob("*")):
        if not path.is_file() or path.suffix not in (".kt", ".java"):
            continue
        rel_posix = path.relative_to(ROOT).as_posix()
        if "/build/" in f"/{rel_posix}" or "/src/test/" not in f"/{rel_posix}":
            continue
        text = path.read_text(encoding="utf-8", errors="ignore")
        if is_fake_source_grep_test(text):
            errors.append(
                f"Fake source-grep test forbidden in {rel_posix}: "
                "unit tests must assert real behavior/contracts instead of reading src/main source files "
                "(move static architecture guards to android-compose/tools/check_structure.py; see testing-discipline skill)."
            )
    return errors


def check_gradle_dependencies() -> list[str]:
    errors: list[str] = []
    settings_file = ROOT / "settings.gradle.kts"
    if settings_file.is_file():
        settings_code = re.sub(r"//[^\n]*|/\*[\s\S]*?\*/", " ", settings_file.read_text(encoding="utf-8", errors="ignore"))
        for retired in RETIRED_MODULES:
            gradle_path = ":" + retired.replace("/", ":")
            if gradle_path in settings_code:
                errors.append(f"Retired Gradle module '{gradle_path}' must not be re-included in settings.gradle.kts")
            if (ROOT / retired).exists():
                errors.append(f"Retired Gradle module directory '{retired}' must not exist")
        registered: set[str] = set()
        has_dynamic_skin_include = False
        has_dynamic_extension_include = False
        for call in re.findall(r"\binclude\s*\(([^)]*)\)", settings_code):
            for name in re.findall(r'"(:[^"]+)"', call):
                if name.startswith(":skins:$"):
                    has_dynamic_skin_include = True
                elif name.startswith(":extensions:$"):
                    has_dynamic_extension_include = True
                else:
                    registered.add(name)
        if has_dynamic_skin_include:
            for _, skin_name in discover_skin_module_rels(ROOT):
                registered.add(f":skins:{skin_name}")
        if has_dynamic_extension_include:
            for _, ext_name in discover_extension_module_rels(ROOT):
                registered.add(f":extensions:{ext_name}")
        required = {":app", *(":" + mod.relative_to(ROOT).as_posix().replace("/", ":") for mod in STRICT_MODULES)}
        required.update(":" + mod.replace("/", ":") for mod in FORBIDDEN_GRADLE_DEPS)
        for name in sorted(required - registered):
            errors.append(f"Missing Gradle module registration: {name} in settings.gradle.kts")
        for name in sorted(registered - required):
            errors.append(f"Register Gradle module boundary for {name} in check_structure.py")
    else:
        errors.append("Missing Gradle settings.gradle.kts")
    for mod_rel, forbidden_tokens in FORBIDDEN_GRADLE_DEPS.items():
        gradle_file = ROOT / mod_rel / "build.gradle.kts"
        if not gradle_file.exists():
            errors.append(f"Missing Gradle build script: {mod_rel}/build.gradle.kts")
            continue
        raw = gradle_file.read_text(encoding="utf-8", errors="ignore")
        # Strip comments only (keep string literals like project(":skins:skin-glass"))
        no_comments = re.sub(r"//[^\n]*|/\*[\s\S]*?\*/", " ", raw)
        for dep in forbidden_tokens:
            if dep in no_comments:
                errors.append(
                    f"Forbidden Gradle dependency '{dep}' in {mod_rel}/build.gradle.kts"
                )
    return errors


def check_strict_modules() -> tuple[list[str], list[str]]:
    errors: list[str] = []
    advisories: list[str] = []
    for mod in STRICT_MODULES:
        if not mod.exists():
            errors.append(f"Missing required Gradle module: {mod.relative_to(ROOT)}")
            continue
        for src_kind in ("main", "test", "commonMain", "commonTest", "jvmMain", "jvmTest", "androidMain"):
            kotlin_root = mod / "src" / src_kind / "kotlin"
            if not kotlin_root.exists():
                continue
            by_dir: dict[pathlib.Path, list[pathlib.Path]] = collections.defaultdict(list)
            for kt in kotlin_root.rglob("*.kt"):
                by_dir[kt.parent].append(kt)
                rel_dir = kt.parent.relative_to(kotlin_root)
                expected_pkg = ".".join(rel_dir.parts)
                text = kt.read_text(encoding="utf-8", errors="ignore")
                m = PKG_RE.search(text)
                actual_pkg = m.group(1) if m else "<none>"
                if actual_pkg != expected_pkg:
                    errors.append(
                        f"Package mismatch in {kt.relative_to(ROOT)}: "
                        f"expected '{expected_pkg}', got '{actual_pkg}'"
                    )
                line_count = len(text.splitlines())
                if line_count > ADVISORY_LARGE_FILE_LOC:
                    advisories.append(
                        f"Large cohesive file note ({line_count} LOC): {kt.relative_to(ROOT)}"
                    )
                if mod.name == "protocol-kmp" and src_kind == "commonMain":
                    imports = re.finditer(r"^[ \t]*import[ \t]+(?:android|java\.net|org\.json)\.", strip_comments_and_strings(text), re.M)
                    for match in imports:
                        errors.append(
                            f"Platform import '{match.group().strip()}' forbidden in commonMain: {kt.relative_to(ROOT)}"
                        )
                if mod.name in ("ui-contract", "ui-components") or mod.parent.name == "extensions":
                    code = strip_comments_and_strings(text)
                    forbidden_list = (
                        FORBIDDEN_SKIN_SYMBOLS + EXTENSION_FORBIDDEN_SYMBOLS
                        if mod.parent.name == "extensions"
                        else FORBIDDEN_SKIN_SYMBOLS
                    )
                    for forbidden in forbidden_list:
                        if re.search(rf"\b{re.escape(forbidden)}\b", code):
                            errors.append(
                                f"Skin/optical symbol leakage '{forbidden}' forbidden in {kt.relative_to(ROOT)}"
                            )
            for d, files in by_dir.items():
                if len(files) > MAX_FILES_PER_DIR:
                    errors.append(
                        f"Folder exceeds {MAX_FILES_PER_DIR} files ({len(files)}): "
                        f"{d.relative_to(ROOT)}"
                    )
    return errors, advisories


def check_app_ui_layer_isolation() -> list[str]:
    """Enforce zero backdrop-capture / legacy glass-draw / isPaper leakage in :app `feature/` and `ui/` layers."""
    errors: list[str] = []
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    for layer_name in ("feature", "ui"):
        layer_dir = app_pkg_root / layer_name
        if not layer_dir.exists():
            continue
        for kt in sorted(layer_dir.rglob("*.kt")):
            code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
            for forbidden in FORBIDDEN_APP_UI_MATERIAL_SYMBOLS:
                pattern = re.escape(forbidden) if "." in forbidden else rf"\b{re.escape(forbidden)}\b"
                if re.search(pattern, code):
                    errors.append(
                        f"UI/Feature layer material/backdrop leakage '{forbidden}' forbidden in {kt.relative_to(ROOT)}"
                    )
    return errors


def collect_zero_leak_locked_files() -> list[pathlib.Path]:
    """All explicit STRICT_DECOUPLED_FILES plus ALL feature/ and ui/ files (100% auto-locked)."""
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    seen: set[pathlib.Path] = set()
    ordered: list[pathlib.Path] = []
    for rel in STRICT_DECOUPLED_FILES:
        kt = app_pkg_root / rel
        if kt not in seen:
            seen.add(kt)
            ordered.append(kt)
    for layer_name in ("feature", "ui"):
        layer_dir = app_pkg_root / layer_name
        if not layer_dir.exists():
            continue
        for kt in sorted(layer_dir.rglob("*.kt")):
            if kt not in seen:
                seen.add(kt)
                ordered.append(kt)
    return ordered


def check_strict_decoupled_files() -> list[str]:
    """Fail CI if any locked file (100% of feature/+ui/ + explicit core entries) re-introduces a skin leak."""
    errors: list[str] = []
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    for rel in STRICT_DECOUPLED_FILES:
        kt = app_pkg_root / rel
        if not kt.is_file():
            errors.append(f"STRICT_DECOUPLED_FILES entry not found: {rel}")
    for kt in collect_zero_leak_locked_files():
        if not kt.is_file():
            continue
        code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
        for label, pattern in STRICT_DECOUPLED_BANNED_PATTERNS:
            if pattern.search(code):
                errors.append(
                    f"Zero-leak regression '{label}' in locked file {kt.relative_to(ROOT)}"
                )
    return errors


def collect_feature_ui_blind_spots() -> dict[str, int]:
    """Count :app `feature/` + `ui/` files hitting P-2NW decoupling blind-spot patterns."""
    counts = {
        "paper_branch": 0,
        "glass_material_source": 0,
        "stable_glass_sheet": 0,
        "kyant_capsule": 0,
        "journal_surface": 0,
        "when_paper": 0,
        "direct_skin_resolve": 0,
        "surface_role_adoption": 0,
    }
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    for layer_name in ("feature", "ui"):
        layer_dir = app_pkg_root / layer_name
        if not layer_dir.exists():
            continue
        for kt in sorted(layer_dir.rglob("*.kt")):
            code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
            if FEATURE_PAPER_BRANCH_RE.search(code):
                counts["paper_branch"] += 1
            if FEATURE_GLASS_MATERIAL_SOURCE_RE.search(code):
                counts["glass_material_source"] += 1
            if FEATURE_STABLE_GLASS_SHEET_RE.search(code):
                counts["stable_glass_sheet"] += 1
            if FEATURE_KYANT_CAPSULE_RE.search(code):
                counts["kyant_capsule"] += 1
            if FEATURE_JOURNAL_SURFACE_RE.search(code):
                counts["journal_surface"] += 1
            if FEATURE_WHEN_PAPER_RE.search(code):
                counts["when_paper"] += 1
            if FEATURE_DIRECT_SKIN_RESOLVE_RE.search(code):
                counts["direct_skin_resolve"] += 1
            if FEATURE_SURFACE_ROLE_RE.search(code):
                counts["surface_role_adoption"] += 1
    return counts


def _extract_kotlin_function_body(code: str, fn_name: str) -> str | None:
    """Extract the brace-balanced body of `fun <fn_name>(...) { ... }` from comment-stripped Kotlin."""
    m = re.search(rf"\bfun\s+{re.escape(fn_name)}\s*\(", code)
    if not m:
        return None
    # Skip balanced parameter list `(...)` before searching for opening `{`.
    idx = m.end() - 1
    paren_depth = 0
    while idx < len(code):
        ch = code[idx]
        if ch == "(":
            paren_depth += 1
        elif ch == ")":
            paren_depth -= 1
            if paren_depth == 0:
                idx += 1
                break
        idx += 1
    brace_start = code.find("{", idx)
    if brace_start < 0:
        return None
    depth = 0
    for i in range(brace_start, len(code)):
        ch = code[i]
        if ch == "{":
            depth += 1
        elif ch == "}":
            depth -= 1
            if depth == 0:
                return code[brace_start : i + 1]
    return None


def check_floating_composer_overlays() -> list[str]:
    """Guard floating overlays above the chat composer against zero-blur cardSurface or raw .background leaks."""
    errors: list[str] = []
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    guarded_overlays: tuple[tuple[str, str, bool], ...] = (
        ("feature/chat/slash/SlashCommandPalette.kt", "SlashActionStrip", True),
        ("feature/chat/slash/SlashCommandPalette.kt", "GoalModeStatusStrip", False),
        ("ui/HandoffDraftAccessory.kt", "HandoffDraftAccessory", True),
    )
    for rel_path, fn_name, forbid_raw_background in guarded_overlays:
        kt = app_pkg_root / rel_path
        if not kt.is_file():
            errors.append(f"Floating overlay guard target missing: {rel_path}")
            continue
        code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
        body = _extract_kotlin_function_body(code, fn_name)
        if body is None:
            errors.append(f"Floating overlay guard could not locate fun {fn_name} in {rel_path}")
            continue
        if not re.search(r"\bfloatingOverlaySurface\s*\(", body):
            errors.append(
                f"Floating composer overlay {fn_name} in {rel_path} must use floatingOverlaySurface(...) for live blur"
            )
        if re.search(r"\bcardSurface\s*\(", body):
            errors.append(
                f"Floating composer overlay {fn_name} in {rel_path} must not regress to zero-blur cardSurface(...)"
            )
        if forbid_raw_background and re.search(r"\.\s*background\s*\(", body):
            errors.append(
                f"Floating composer overlay {fn_name} in {rel_path} must not use raw .background(...) container fill"
            )
    return errors


def check_feature_ui_watermarks(counts: dict[str, int]) -> list[str]:
    """Enforce high-water-mark ceilings on feature/+ui/ decoupling blind spots so nothing can regress."""
    checks = (
        ("feature/+ui/ files using theme.paper / if (paper)", "paper_branch", MAX_FEATURE_PAPER_BRANCH),
        ("feature/+ui/ files using GlassMaterialSource", "glass_material_source", MAX_FEATURE_GLASS_MATERIAL_SOURCE),
        ("feature/+ui/ files using StableGlassBottomSheet", "stable_glass_sheet", MAX_FEATURE_STABLE_GLASS_SHEET),
        ("feature/+ui/ files using com.kyant.capsule", "kyant_capsule", MAX_FEATURE_KYANT_CAPSULE),
        ("feature/+ui/ files using journalCard/journalStamp/JournalBottomSheet", "journal_surface", MAX_FEATURE_JOURNAL_SURFACE),
        ("feature/+ui/ files using when (...paper)", "when_paper", MAX_FEATURE_WHEN_PAPER),
        (
            "feature/+ui/ files using resolvePaperSkinTokens/resolveGlassSkinTokens/SurfaceProvider/isPaperSurface",
            "direct_skin_resolve",
            MAX_FEATURE_DIRECT_SKIN_RESOLVE,
        ),
    )
    errors: list[str] = []
    for label, key, ceiling in checks:
        actual = counts[key]
        if actual > ceiling:
            errors.append(
                f"Decoupling watermark exceeded for {label}: {actual} > ceiling {ceiling}"
            )
    return errors


def report_app_debt(blind_spots: dict[str, int]) -> list[str]:
    errors: list[str] = []
    app_main = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    app_test = ROOT / "app" / "src" / "test" / "kotlin" / "com" / "lumi" / "agentpocket"
    if not app_main.exists():
        return errors
    main_files = list(app_main.rglob("*.kt"))
    dir_counts = collections.Counter(p.parent.relative_to(app_main).as_posix() for p in main_files)
    oversized_dirs = [(d, c) for d, c in dir_counts.most_common() if c > MAX_FILES_PER_DIR]
    flat_pkg = 0
    is_paper_files: list[str] = []
    dream_colors_files: list[str] = []
    journal_paper_files: list[str] = []
    adaptive_tokens = 0
    for p in main_files:
        txt = p.read_text(encoding="utf-8", errors="ignore")
        code = strip_comments_and_strings(txt)
        rel = p.relative_to(app_main).as_posix()
        m = PKG_RE.search(txt)
        if m and m.group(1) == "com.lumi.agentpocket":
            flat_pkg += 1
        if re.search(r"\bisPaper\b", code):
            is_paper_files.append(rel)
        if re.search(r"\bDreamColors\b", code):
            dream_colors_files.append(rel)
        if re.search(r"\bJournalPaper\b", code):
            journal_paper_files.append(rel)
        if re.search(r"\brememberAdaptiveSheetTokens\b", code):
            adaptive_tokens += 1
    is_paper = len(is_paper_files)
    dream_colors = len(dream_colors_files)
    journal_paper = len(journal_paper_files)
    if is_paper > MAX_APP_IS_PAPER:
        errors.append(
            f"Legacy isPaper ceiling exceeded in :app: {is_paper} > {MAX_APP_IS_PAPER} ({', '.join(sorted(is_paper_files)[:5])})"
        )
    if dream_colors > MAX_APP_DREAM_COLORS:
        errors.append(
            f"Legacy DreamColors ceiling exceeded in :app: {dream_colors} > {MAX_APP_DREAM_COLORS} ({', '.join(sorted(dream_colors_files)[:5])})"
        )
    if journal_paper > MAX_APP_JOURNAL_PAPER:
        errors.append(
            f"Legacy JournalPaper ceiling exceeded in :app: {journal_paper} > {MAX_APP_JOURNAL_PAPER} ({', '.join(sorted(journal_paper_files)[:5])})"
        )
    test_files = list(app_test.rglob("*.kt")) if app_test.exists() else []
    flat_tests = len([p for p in test_files if p.parent == app_test])
    grep_tests = sum(
        1 for p in test_files if is_fake_source_grep_test(p.read_text(encoding="utf-8", errors="ignore"))
    )

    print("=== Legacy :app Decoupling Tracker ===")
    print(f"  main .kt files           : {len(main_files)}")
    print(f"  flat root-package files  : {flat_pkg}")
    print(f"  dirs > {MAX_FILES_PER_DIR} files          : {len(oversized_dirs)} ({oversized_dirs[:5]})")
    print(f"  files using isPaper      : {is_paper} (ceiling <= {MAX_APP_IS_PAPER})")
    print(f"  files using DreamColors  : {dream_colors} (ceiling <= {MAX_APP_DREAM_COLORS})")
    print(f"  files using JournalPaper : {journal_paper} (ceiling <= {MAX_APP_JOURNAL_PAPER})")
    print(f"  files using AdaptiveSheet: {adaptive_tokens}")
    print(f"  flat root test files     : {flat_tests} / {len(test_files)}")
    print(f"  source-grep test files   : {grep_tests} / {len(test_files)}")
    print("  --- feature/+ui/ P-2NW Blind-Spot Ratchets ---")
    print(
        f"  feature/+ui/ theme.paper / if (paper)   : "
        f"{blind_spots['paper_branch']} (ceiling <= {MAX_FEATURE_PAPER_BRANCH})"
    )
    print(
        f"  feature/+ui/ GlassMaterialSource        : "
        f"{blind_spots['glass_material_source']} (ceiling <= {MAX_FEATURE_GLASS_MATERIAL_SOURCE})"
    )
    print(
        f"  feature/+ui/ StableGlassBottomSheet     : "
        f"{blind_spots['stable_glass_sheet']} (ceiling <= {MAX_FEATURE_STABLE_GLASS_SHEET})"
    )
    print(
        f"  feature/+ui/ com.kyant.capsule          : "
        f"{blind_spots['kyant_capsule']} (ceiling <= {MAX_FEATURE_KYANT_CAPSULE})"
    )
    print(
        f"  feature/+ui/ journalCard/Stamp/Sheet    : "
        f"{blind_spots['journal_surface']} (ceiling <= {MAX_FEATURE_JOURNAL_SURFACE})"
    )
    print(
        f"  feature/+ui/ when (...paper)            : "
        f"{blind_spots['when_paper']} (ceiling <= {MAX_FEATURE_WHEN_PAPER})"
    )
    print(
        f"  feature/+ui/ direct skin resolve/prov   : "
        f"{blind_spots['direct_skin_resolve']} (ceiling <= {MAX_FEATURE_DIRECT_SKIN_RESOLVE})"
    )
    print(
        f"  feature/+ui/ surfaceRole(...) adoption  : "
        f"{blind_spots['surface_role_adoption']} files (informational)"
    )
    locked_total = len(collect_zero_leak_locked_files())
    print(f"  Zero-leak locked files (auto + core)    : {locked_total} files (100% of feature/+ui/)")
    return errors


def find_test_only_zombie_files() -> list[tuple[str, int]]:
    """Advisory candidate list: production files referenced only by tests (verify runtime/resource refs before deleting)."""
    app_main = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    app_test = ROOT / "app" / "src" / "test" / "kotlin"
    if not app_main.exists():
        return []
    tok_re = re.compile(r"\b[A-Za-z_][A-Za-z0-9_]{3,}\b")
    decl_re = re.compile(
        r"^(?!private\b)(?:internal\s+|public\s+|sealed\s+|data\s+|enum\s+|abstract\s+)*"
        r"(?:fun|class|object|interface)\s+(?:[\w<>, ?]+\.)?([A-Za-z_][A-Za-z0-9_]{3,})"
    )
    prod_files = list(app_main.rglob("*.kt"))
    prod_tokens = {p: set(tok_re.findall(p.read_text(encoding="utf-8", errors="ignore"))) for p in prod_files}
    test_tokens: set[str] = set()
    if app_test.exists():
        for tp in app_test.rglob("*.kt"):
            test_tokens.update(tok_re.findall(tp.read_text(encoding="utf-8", errors="ignore")))

    zombies: list[tuple[str, int]] = []
    for p in prod_files:
        rel = p.relative_to(app_main).as_posix()
        if rel.endswith(("MainActivity.kt", "PocketLiveSyncService.kt", "AppUpdateCheckJob.kt")):
            continue
        lines = p.read_text(encoding="utf-8", errors="ignore").splitlines()
        syms = [m.group(1) for l in lines if (m := decl_re.match(l))]
        if not syms:
            continue
        has_prod_caller = any(
            op != p and any(s in toks for s in syms)
            for op, toks in prod_tokens.items()
        )
        if not has_prod_caller and any(s in test_tokens for s in syms):
            zombies.append((rel, len(lines)))
    return sorted(zombies, key=lambda item: -item[1])


def check_diff_sync(base_ref: str) -> list[str]:
    """Check changed/new tests against fake source-string grep."""
    errors: list[str] = []
    try:
        out = subprocess.check_output(
            ["git", "diff", "--name-status", base_ref, "--", "android-compose/"],
            cwd=ROOT.parent,
            text=True,
            encoding="utf-8",
            errors="ignore",
        )
    except Exception:
        return errors
    for line in out.splitlines():
        parts = line.split("\t")
        if len(parts) < 2:
            continue
        rel_path = parts[-1]
        full = ROOT.parent / rel_path
        if "/src/test/" in rel_path.replace("\\", "/") and full.is_file():
            txt = full.read_text(encoding="utf-8", errors="ignore")
            if is_fake_source_grep_test(txt):
                errors.append(f"Changed/new test uses forbidden Kotlin source-string grep: {rel_path}")
    return errors


def check_dynamic_platform_and_mobile_routes() -> list[str]:
    app = ROOT / "app" / "src" / "main"
    kotlin = app / "kotlin" / "com" / "lumi" / "agentpocket"
    closed_platform_collection = re.compile(
        r'\b(?:listOf|setOf|arrayOf)\s*\(\s*"(?:codex|antigravity|lumi|aistudio)"'
        r'(?:\s*,\s*"(?:codex|antigravity|lumi|aistudio)"){2,}\s*\)'
    )
    errors = []
    for folder in ("feature", "ui", "core/port"):
        for file in (kotlin / folder).rglob("*.kt"):
            if "Fixtures" in file.stem or "Demo" in file.stem:
                continue
            source = file.read_text(encoding="utf-8")
            for match in closed_platform_collection.finditer(source):
                line = source.count("\n", 0, match.start()) + 1
                errors.append(f"{file.relative_to(ROOT)}:{line}: derive platforms from /api/agents/platforms or session capabilities")

    transport = app / "java" / "com" / "lumi" / "agentpocket"
    for name in ("PocketRelay.java", "MobileTransport.java"):
        file = transport / name
        for line, source in enumerate(file.read_text(encoding="utf-8").splitlines(), 1):
            if re.search(r'"/api/(?!relay/pair")\w', source):
                errors.append(f"{file.relative_to(ROOT)}:{line}: use the gateway's mobile route registration")
    return errors


def load_structure_ratchets() -> dict:
    if not RATCHETS_FILE.is_file():
        raise FileNotFoundError(f"Missing ratchet baseline file: {RATCHETS_FILE}")
    return json.loads(RATCHETS_FILE.read_text(encoding="utf-8"))


def _is_skin_definition_path(rel_posix: str) -> bool:
    return any(rel_posix.startswith(prefix) for prefix in SKIN_DEFINITION_DIRS)


def _iter_app_kotlin_files() -> list[tuple[str, pathlib.Path, str]]:
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    if not app_pkg_root.exists():
        return []
    result: list[tuple[str, pathlib.Path, str]] = []
    for kt in sorted(app_pkg_root.rglob("*.kt")):
        rel = kt.relative_to(app_pkg_root).as_posix()
        code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
        result.append((rel, kt, code))
    return result


def check_raw_material3_ratchet(
    app_files: list[tuple[str, pathlib.Path, str]],
    ratchets: dict,
) -> tuple[list[str], dict[str, int]]:
    """Enforce zero-ceiling Material3 bans (Switch/Slider/AlertDialog/feature DropdownMenu) and per-file ratchets."""
    errors: list[str] = []
    totals: dict[str, int] = {}
    m3_ratchets: dict[str, dict[str, int]] = ratchets.get("raw_material3", {})

    for zero_name in ZERO_CEILING_MATERIAL3_CONTROLS:
        if m3_ratchets.get(zero_name):
            errors.append(
                f"Ratchet integrity violation: zero-ceiling control '{zero_name}' must not have legacy allowances in structure_ratchets.json"
            )
    for feat_zero_name in FEATURE_ZERO_CEILING_MATERIAL3_CONTROLS:
        for rel in m3_ratchets.get(feat_zero_name, {}):
            if rel.startswith("feature/"):
                errors.append(
                    f"Ratchet integrity violation: feature/ '{feat_zero_name}' must have ceiling 0 (found {rel} in structure_ratchets.json)"
                )

    for name, pattern, fix_hint in RAW_MATERIAL3_PATTERNS:
        allow_map = {} if name in ZERO_CEILING_MATERIAL3_CONTROLS else m3_ratchets.get(name, {})
        total_calls = 0
        for rel, _kt, code in app_files:
            if _is_skin_definition_path(rel):
                continue
            count = len(pattern.findall(code))
            if count == 0:
                continue
            total_calls += count
            if name in ZERO_CEILING_MATERIAL3_CONTROLS:
                errors.append(
                    f"Raw Material3 '{name}' forbidden (ceiling=0) in {rel} ({count} hit(s)). Fix: {fix_hint}."
                )
                continue
            if name in FEATURE_ZERO_CEILING_MATERIAL3_CONTROLS and rel.startswith("feature/"):
                errors.append(
                    f"Raw Material3 '{name}' forbidden in feature/ (ceiling=0) in {rel} ({count} hit(s)). Fix: {fix_hint}."
                )
                continue
            ceiling = allow_map.get(rel, 0)
            if count > ceiling:
                scope_note = "new file has 0 tolerance" if ceiling == 0 else f"legacy ratchet ceiling={ceiling}"
                errors.append(
                    f"Raw Material3 '{name}' ratchet exceeded in {rel}: {count} > {ceiling} ({scope_note}). Fix: {fix_hint}."
                )
        totals[name] = total_calls
    return errors, totals


def check_feature_ui_hex_color_ratchet(
    app_files: list[tuple[str, pathlib.Path, str]],
    ratchets: dict,
) -> tuple[list[str], int, int]:
    """Lock hardcoded Color(0x...) in feature/ and ui/ at exact per-file high-water marks (0 tolerance for new files)."""
    errors: list[str] = []
    allow_map: dict[str, int] = ratchets.get("feature_ui_hex_colors", {})
    files_with_hex = 0
    total_hex = 0
    for rel, _kt, code in app_files:
        if not rel.startswith(("feature/", "ui/")):
            continue
        count = len(FEATURE_UI_HEX_COLOR_RE.findall(code))
        if count == 0:
            continue
        files_with_hex += 1
        total_hex += count
        ceiling = allow_map.get(rel, 0)
        if count > ceiling:
            scope_note = "new file has 0 tolerance" if ceiling == 0 else f"legacy ratchet ceiling={ceiling}"
            errors.append(
                f"Hardcoded Color(0x...) ratchet exceeded in {rel}: {count} > {ceiling} ({scope_note}). "
                "Fix: Replace hardcoded hex colors with LocalUiSkinTokens.current.colors.*."
            )
    return errors, files_with_hex, total_hex


def check_core_skin_leak_ratchet(
    app_files: list[tuple[str, pathlib.Path, str]],
    ratchets: dict,
) -> tuple[list[str], int, int]:
    """Ratchet if(paper)/PaperMaterialSource/GlassMaterialSource in :app/core/ outside skin implementation dirs."""
    errors: list[str] = []
    allow_map: dict[str, int] = ratchets.get("core_skin_leaks", {})
    for rel in allow_map:
        if any(rel.startswith(prefix) for prefix in CORE_ZERO_LEAK_PREFIXES):
            errors.append(
                f"Ratchet integrity violation: '{rel}' is under a zero-leak core prefix and must stay at ceiling=0."
            )
    files_with_leaks = 0
    total_leaks = 0
    for rel, _kt, code in app_files:
        if not rel.startswith("core/") or _is_skin_definition_path(rel):
            continue
        count = len(CORE_SKIN_LEAK_RE.findall(code))
        if count == 0:
            continue
        files_with_leaks += 1
        total_leaks += count
        if any(rel.startswith(prefix) for prefix in CORE_ZERO_LEAK_PREFIXES):
            errors.append(
                f"Core skin leak (if(paper)/PaperMaterialSource/GlassMaterialSource) forbidden (ceiling=0) in {rel} ({count} hit(s)). "
                "Fix: Use LocalUiSkinTokens / LocalUiSurfaceProvider / PocketSurface / PocketButton."
            )
            continue
        ceiling = allow_map.get(rel, 0)
        if count > ceiling:
            scope_note = "new core file has 0 tolerance" if ceiling == 0 else f"legacy ratchet ceiling={ceiling}"
            errors.append(
                f"Core skin leak ratchet exceeded in {rel}: {count} > {ceiling} ({scope_note}). "
                "Fix: Use LocalUiSkinTokens / LocalUiSurfaceProvider / UiSurfaceRole instead of paper/glass branching."
            )
    return errors, files_with_leaks, total_leaks


def check_floating_chrome_proxy_ratchet(
    app_files: list[tuple[str, pathlib.Path, str]],
    ratchets: dict,
) -> tuple[list[str], int, int]:
    """Lock floatingChrome proxy-branching in feature/ and ui/ so isPaper bans cannot be bypassed by renaming."""
    errors: list[str] = []
    allow_map: dict[str, int] = ratchets.get("feature_ui_floating_chrome", {})
    files_with_fc = 0
    total_fc = 0
    for rel, _kt, code in app_files:
        if not rel.startswith(("feature/", "ui/")):
            continue
        count = len(FLOATING_CHROME_RE.findall(code))
        if count == 0:
            continue
        files_with_fc += 1
        total_fc += count
        ceiling = allow_map.get(rel, 0)
        if count > ceiling:
            scope_note = "new file has 0 tolerance" if ceiling == 0 else f"legacy ratchet ceiling={ceiling}"
            errors.append(
                f"floatingChrome proxy-branching ratchet exceeded in {rel}: {count} > {ceiling} ({scope_note}). "
                "Fix: Delegate skin differences to LocalUiSurfaceProvider / UiSurfaceRole / :core:ui-components instead of branching on floatingChrome."
            )
    return errors, files_with_fc, total_fc


def check_legacy_skin_bridge_retired(
    app_files: list[tuple[str, pathlib.Path, str]],
) -> tuple[list[str], int]:
    """Zero-existence hard ban: retired legacy skin bridge files & symbols must never reappear in app/src/main/."""
    errors: list[str] = []
    app_pkg_root = ROOT / "app" / "src" / "main" / "kotlin" / "com" / "lumi" / "agentpocket"
    for rel in RETIRED_LEGACY_SKIN_BRIDGE_FILES:
        kt = app_pkg_root / rel
        if kt.exists():
            errors.append(
                f"Retired legacy skin bridge file must not exist (ceiling=0): {rel}. "
                "Fix: Use LocalUiSurfaceProvider / LocalUiSkinTokens / UiSkinRegistry / :core:ui-components directly."
            )
    for rel, _kt, code in app_files:
        for symbol, pattern in RETIRED_LEGACY_SKIN_BRIDGE_SYMBOLS:
            if pattern.search(code):
                errors.append(
                    f"Retired legacy skin bridge symbol '{symbol}' forbidden in {rel} (ceiling=0). "
                    "Fix: Migrate directly to LocalUiSurfaceProvider / LocalUiSkinTokens / UiSkinRegistry / :core:ui-components."
                )
    return errors, len(errors)


def _extract_balanced_call_args(code: str, open_paren_idx: int) -> str | None:
    """Return substring inside `(...)` starting at `open_paren_idx`, or None if unbalanced."""
    if open_paren_idx < 0 or open_paren_idx >= len(code) or code[open_paren_idx] != "(":
        return None
    depth = 0
    for i in range(open_paren_idx, len(code)):
        ch = code[i]
        if ch == "(":
            depth += 1
        elif ch == ")":
            depth -= 1
            if depth == 0:
                return code[open_paren_idx + 1 : i]
    return None


SHEET_BACKDROP_CALL_RE = re.compile(r"\bsheetBackdropSurface\s*\(")
RAW_SURFACE_CALL_RE = re.compile(r"(?<!\.)\bSurface\s*\(")
OPAQUE_CANVAS_BG_MOD_RE = re.compile(r"\.\s*background\s*\(\s*[^)\n]*\bcanvasBg\b")
HAZE_STYLE_CALL_RE = re.compile(r"\b(?:PocketHazeDefaults\.resolveStyle|HazeStyle)\s*\(")
HAZE_BG_ARG_RE = re.compile(r"\bbackgroundColor\s*=\s*([^,\n]+)")
OPAQUE_WHITE_TOKEN_RE = re.compile(r"\bColor\.White\b(?!\s*\.\s*copy\s*\(\s*alpha\s*=\s*0(?:\.0+)?f?\s*\))")


def check_opaque_sheet_backdrop_gate(
    app_files: list[tuple[str, pathlib.Path, str]],
) -> list[str]:
    """Zero-ceiling hard gate: forbid wrapping sheetBackdropSurface inside opaque Surface(...) or .background(canvasBg)."""
    errors: list[str] = []
    for rel, _kt, code in app_files:
        if _is_skin_definition_path(rel):
            continue
        if not SHEET_BACKDROP_CALL_RE.search(code):
            continue
        for m in RAW_SURFACE_CALL_RE.finditer(code):
            args = _extract_balanced_call_args(code, m.end() - 1) or ""
            color_match = re.search(r"\bcolor\s*=\s*([^,\n]+)", args)
            color_expr = color_match.group(1).strip() if color_match else "<default opaque Surface>"
            if color_expr != "Color.Transparent":
                errors.append(
                    f"Opaque Sheet Backdrop violation (ceiling=0) in {rel}: "
                    f"sheetBackdropSurface(...) must not be wrapped by non-transparent Surface(color = {color_expr}). "
                    "Fix: remove the opaque Surface wrapper and apply sheetBackdropSurface(...) directly on Box/Column."
                )
        if OPAQUE_CANVAS_BG_MOD_RE.search(code):
            errors.append(
                f"Opaque Sheet Backdrop violation (ceiling=0) in {rel}: "
                "file using sheetBackdropSurface(...) must not paint .background(...canvasBg...) behind the sheet. "
                "Fix: delegate 100% of sheet background opacity to sheetBackdropSurface(...)."
            )
    return errors


def check_opaque_haze_background_gate() -> list[str]:
    """Zero-ceiling hard gate: forbid opaque Color.White as HazeStyle/PocketHazeDefaults.resolveStyle backgroundColor."""
    errors: list[str] = []
    for kt in sorted(ROOT.rglob("*.kt")):
        rel_posix = kt.relative_to(ROOT).as_posix()
        if "/build/" in f"/{rel_posix}" or "/src/test/" in f"/{rel_posix}" or "/src/androidTest/" in f"/{rel_posix}":
            continue
        code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
        if "resolveStyle" not in code and "HazeStyle" not in code:
            continue
        for m in HAZE_STYLE_CALL_RE.finditer(code):
            args = _extract_balanced_call_args(code, m.end() - 1)
            if not args:
                continue
            bg_match = HAZE_BG_ARG_RE.search(args)
            if bg_match:
                bg_expr = bg_match.group(1).strip()
                if OPAQUE_WHITE_TOKEN_RE.search(bg_expr):
                    errors.append(
                        f"Opaque HazeStyle white-backing violation (ceiling=0) in {rel_posix}: "
                        f"passing opaque Color.White as backgroundColor ({bg_expr}) paints a solid white wall behind Haze blur. "
                        "Fix: pass backgroundColor = Color.Transparent to PocketHazeDefaults.resolveStyle / HazeStyle."
                    )
    return errors


WINDOW_BLUR_ARG = r"`?hasWindowBlur(?:Behind)?`?"
WINDOW_BLUR_ASSIGNMENT_RE = re.compile(rf"(?<!\w){WINDOW_BLUR_ARG}\s*(?::\s*Boolean\s*)?=(?!=)")
WINDOW_BLUR_SURFACE_RE = re.compile(r"\b(?:sheetBackdropSurface|dialogBackdropSurface)\s*\(")
NAMED_KOTLIN_ARG_RE = re.compile(r"(?:\w+|`[^`]+`)\s*=(?!=)")
def _is_window_blur_bridge(rel_posix: str) -> bool:
    if rel_posix == "core/ui-contract/src/main/kotlin/com/lumi/agentpocket/ui/contract/surface/UiSurfaceProvider.kt":
        return True
    return rel_posix.startswith("skins/skin-") and rel_posix.endswith("SkinPlugin.kt")


OPTIONAL_SKIN_DIRECT_REF_RE = re.compile(
    r"\bcom\.lumi\.agentpocket\.skin\.(?!glass\b|paper\b)([A-Za-z0-9_]+)"
)
HARDCODED_OPTIONAL_SKIN_GRADLE_RE = re.compile(
    r'":skins:skin-(?!glass"|paper")([A-Za-z0-9_-]+)"'
)
EXTENSION_DIRECT_REF_RE = re.compile(
    r"\bcom\.lumi\.agentpocket\.ext\.([A-Za-z0-9_]+)"
)
HARDCODED_EXTENSION_GRADLE_RE = re.compile(
    r'":extensions:ext-([A-Za-z0-9_-]+)"'
)
FRIDGE_ISOLATION_RE = re.compile(r"fridge", re.IGNORECASE)
AISTUDIO_ISOLATION_RE = re.compile(
    r"aistudio|ai[_-]studio|pocketstudiosettings",
    re.IGNORECASE,
)
PACKAGE_LUMI_ALLOWLIST_RE = re.compile(r"com[./]lumi[./]agentpocket")
LUMI_EXPLICIT_SYMBOL_RE = re.compile(
    r"\b(?:LumiRunProgress|LumiProgressMeta|LumiPipelineStep|LumiUpcomingTimer|"
    r"LumiPlatformRenderer|onQuickLumi|jumpToLumiSession|drawLumiCatTile|"
    r"LumiCatLineIcon|LUMI_CAT_[A-Z0-9_]*)\b"
)
LUMI_PLATFORM_ISOLATION_RE = re.compile(
    r"(?<![A-Za-z0-9])lumi(?![a-z0-9])|"
    r"(?<![A-Z])Lumi(?![a-z0-9])|"
    r"(?<![A-Za-z0-9])LUMI(?![A-Za-z0-9])|"
    r"(?i:cyberlife)|露米"
)
POCKET_STORE_LEGACY_DDL_REL = "app/src/main/java/com/lumi/agentpocket/PocketStore.java"
POCKET_STORE_LEGACY_DDL_MARKER = "CREATE TABLE fridge_outbox("
BUILTIN_PRIVATE_LEAK_REGEXES: tuple[tuple[str, re.Pattern[str]], ...] = (
    ("." + "duck" + "dns.org", re.compile(r"\.duck" + r"dns\.org\b", re.IGNORECASE)),
    ("release-keystore", re.compile(r"release\.(?:p12|keystore|jks)\b", re.IGNORECASE)),
)
SIGNING_CONFIGS_BLOCK_RE = re.compile(r"\bsigningConfigs\s*\{")
BRAND_STRING_LITERAL_RE = re.compile(r"AgentPocket|Pocket Cove|掌湾")
XML_STRING_ENTRY_RE = re.compile(
    r'<string\b[^>]*\bname\s*=\s*"([^"]+)"[^>]*>([\s\S]*?)</string>'
)
XML_BRAND_GENERATED_TAG_RE = re.compile(
    r'<string\b[^>]*\bname\s*=\s*"(app_name|app_brand_short)"'
)
BRAND_LEGAL_EXEMPT_PREFIXES: tuple[str, ...] = (
    "about_license_",
    "about_trademark_",
)
BRAND_GENERATED_STRING_NAMES: frozenset[str] = frozenset({
    "app_name",
    "app_brand_short",
})
GRADLE_INTERNAL_PKG_RE = re.compile(r"""["']com\.lumi\.agentpocket["']""")
GRADLE_NAMESPACE_LINE_RE = re.compile(r'^\s*namespace\s*=\s*"com\.lumi\.agentpocket"\s*$')
GRADLE_HARDCODED_KEYSTORE_PATH_RE = re.compile(
    r"""["'][^"'\n]*(?:\.(?:p12|pfx|keystore|jks|password))["']""",
    re.IGNORECASE,
)


def load_private_leak_tokens() -> tuple[str, ...]:
    """Load optional repo-local private hygiene tokens from config/oss-sync-manifest.json when present."""
    manifest_path = ROOT.parent / "config" / "oss-sync-manifest.json"
    if not manifest_path.is_file():
        return ()
    try:
        raw = json.loads(manifest_path.read_text(encoding="utf-8"))
    except Exception:
        return ()
    tokens = raw.get("androidHygieneTokens")
    if not isinstance(tokens, list):
        return ()
    return tuple(str(item) for item in tokens if isinstance(item, str) and item)


def _strip_brace_blocks(text: str, block_header_re: re.Pattern[str]) -> str:
    """Replace matched brace-balanced blocks with spaces while preserving line numbers."""
    chars = list(text)
    for match in block_header_re.finditer(text):
        open_idx = match.end() - 1
        depth = 0
        for idx in range(open_idx, len(text)):
            ch = text[idx]
            if ch == "{":
                depth += 1
            elif ch == "}":
                depth -= 1
                if depth == 0:
                    for pos in range(match.start(), idx + 1):
                        if chars[pos] != "\n":
                            chars[pos] = " "
                    break
    return "".join(chars)


def check_skin_spi_isolation_gate() -> list[str]:
    """Zero-ceiling hard gate: `:app` (main/test/androidTest) & Gradle scripts must not hardcode optional skins."""
    errors: list[str] = []
    app_src = ROOT / "app" / "src"
    if app_src.is_dir():
        for kt in sorted(app_src.rglob("*.kt")):
            rel = kt.relative_to(ROOT)
            if {"build", ".gradle", ".kotlin", ".git"}.intersection(rel.parts):
                continue
            code = strip_comments_and_strings(kt.read_text(encoding="utf-8", errors="ignore"))
            matches = sorted({m.group(1) for m in OPTIONAL_SKIN_DIRECT_REF_RE.finditer(code)})
            for skin_pkg in matches:
                errors.append(
                    f"Skin-SPI isolation violation (ceiling=0) in {rel.as_posix()}: "
                    f"direct reference to 'com.lumi.agentpocket.skin.{skin_pkg}' forbidden in :app. "
                    "Fix: access optional skins exclusively via UiSkinRegistry / UiSkinPluginProvider SPI."
                )
    for gradle_rel in ("settings.gradle.kts", "app/build.gradle.kts"):
        gradle_path = ROOT / gradle_rel
        if not gradle_path.is_file():
            continue
        no_comments = COMMENT_ONLY_RE.sub(" ", gradle_path.read_text(encoding="utf-8", errors="ignore"))
        for match in HARDCODED_OPTIONAL_SKIN_GRADLE_RE.finditer(no_comments):
            errors.append(
                f"Skin-SPI isolation violation (ceiling=0) in {gradle_rel}: "
                f"hardcoded optional skin module ':skins:skin-{match.group(1)}' forbidden. "
                "Fix: auto-discover skins/skin-* modules dynamically."
            )
    return errors


def check_extension_spi_and_fridge_isolation_gate() -> list[str]:
    """Zero-ceiling hard gate: `:app`/`:core`/`:skins` must stay 100% isolated from optional extensions & fridge."""
    errors: list[str] = []
    # 1. Forbid direct compile-time imports/references to `com.lumi.agentpocket.ext.*` outside `extensions/`.
    for scan_rel in ("app/src", "core", "skins"):
        scan_dir = ROOT / scan_rel
        if not scan_dir.is_dir():
            continue
        for path in sorted(scan_dir.rglob("*")):
            if not path.is_file() or path.suffix not in (".kt", ".java"):
                continue
            rel = path.relative_to(ROOT)
            if {"build", ".gradle", ".kotlin", ".git", ".cxx"}.intersection(rel.parts):
                continue
            code = strip_comments_and_strings(path.read_text(encoding="utf-8", errors="ignore"))
            matches = sorted({m.group(1) for m in EXTENSION_DIRECT_REF_RE.finditer(code)})
            for ext_pkg in matches:
                errors.append(
                    f"Extension-SPI isolation violation (ceiling=0) in {rel.as_posix()}: "
                    f"direct reference to 'com.lumi.agentpocket.ext.{ext_pkg}' forbidden outside extensions/. "
                    "Fix: access optional extensions exclusively via PocketFeatureExtension / PocketExtensionHost SPI."
                )

    # 2. Forbid hardcoded `:extensions:ext-*` module names in Gradle scripts.
    for gradle_rel in ("settings.gradle.kts", "app/build.gradle.kts"):
        gradle_path = ROOT / gradle_rel
        if not gradle_path.is_file():
            continue
        no_comments = COMMENT_ONLY_RE.sub(" ", gradle_path.read_text(encoding="utf-8", errors="ignore"))
        for match in HARDCODED_EXTENSION_GRADLE_RE.finditer(no_comments):
            errors.append(
                f"Extension-SPI isolation violation (ceiling=0) in {gradle_rel}: "
                f"hardcoded optional extension module ':extensions:ext-{match.group(1)}' forbidden. "
                "Fix: auto-discover extensions/ext-* modules dynamically."
            )

    # 3. Zero-ceiling private extension domain isolation across app/src/main/**, core/**, and skins/**.
    #    - fridge (allowlist ONLY schema-v2 DDL line in PocketStore.java)
    #    - aistudio / ai-studio / aiStudio / AiStudio / PocketStudioSettings
    #    - LumiRunProgress / LumiProgressMeta / LumiPipelineStep / LumiUpcomingTimer /
    #      LumiPlatformRenderer / onQuickLumi / hardcoded "lumi" platform / cyberlife / 露米
    #      (preserving com.lumi.agentpocket package & unrelated Luminance/luminance/lumen identifiers)
    for scan_rel in ("app/src/main", "core", "skins"):
        scan_dir = ROOT / scan_rel
        if not scan_dir.is_dir():
            continue
        for path in sorted(scan_dir.rglob("*")):
            if not path.is_file() or path.suffix not in (".kt", ".java", ".xml"):
                continue
            rel = path.relative_to(ROOT)
            if {"build", ".gradle", ".kotlin", ".git", ".cxx"}.intersection(rel.parts):
                continue
            rel_posix = rel.as_posix()
            text = path.read_text(encoding="utf-8", errors="ignore")
            for line_no, line in enumerate(text.splitlines(), 1):
                if FRIDGE_ISOLATION_RE.search(line):
                    if not (rel_posix == POCKET_STORE_LEGACY_DDL_REL and POCKET_STORE_LEGACY_DDL_MARKER in line):
                        errors.append(
                            f"Fridge isolation violation (ceiling=0) in {rel_posix}:{line_no}: "
                            "forbidden 'fridge' reference outside :extensions:ext-fridge. "
                            "Fix: route extension capabilities exclusively through PocketFeatureExtension SPI."
                        )
                ai_match = AISTUDIO_ISOLATION_RE.search(line)
                if ai_match:
                    errors.append(
                        f"AI Studio isolation violation (ceiling=0) in {rel_posix}:{line_no}: "
                        f"forbidden '{ai_match.group(0)}' reference outside :extensions:ext-aistudio. "
                        "Fix: route remote turn & model controls exclusively through ChatPlatformExtension SPI."
                    )
                scrubbed_pkg = PACKAGE_LUMI_ALLOWLIST_RE.sub("", line)
                lumi_sym = LUMI_EXPLICIT_SYMBOL_RE.search(scrubbed_pkg)
                lumi_plat = LUMI_PLATFORM_ISOLATION_RE.search(scrubbed_pkg) if not lumi_sym else None
                lumi_hit = lumi_sym or lumi_plat
                if lumi_hit:
                    errors.append(
                        f"Lumi isolation violation (ceiling=0) in {rel_posix}:{line_no}: "
                        f"forbidden '{lumi_hit.group(0)}' reference outside :extensions:ext-lumi. "
                        "Fix: route platform & run-progress hooks exclusively through ChatPlatformExtension / RunProgressExtension SPI."
                    )
    return errors


def check_brand_hardcoding_gate() -> list[str]:
    """Zero-ceiling hard gate: ban hardcoded brand names in XML resources and internal ID/keystore paths in app/build.gradle.kts."""
    errors: list[str] = []
    res_dir = ROOT / "app" / "src" / "main" / "res"
    if res_dir.is_dir():
        for xml_path in sorted(res_dir.glob("values*/*.xml")):
            if not xml_path.is_file():
                continue
            rel_posix = xml_path.relative_to(ROOT).as_posix()
            text = xml_path.read_text(encoding="utf-8", errors="ignore")
            seen_generated_lines: set[tuple[int, str]] = set()
            for match in XML_BRAND_GENERATED_TAG_RE.finditer(text):
                line_no = text.count("\n", 0, match.start()) + 1
                name = match.group(1)
                seen_generated_lines.add((line_no, name))
                errors.append(
                    f"Brand hardcoding violation (ceiling=0) in {rel_posix}:{line_no}: "
                    f'static <string name="{name}"> forbidden (generated from config/brand*.json by Gradle).'
                )
            for match in XML_STRING_ENTRY_RE.finditer(text):
                name = match.group(1)
                body = match.group(2)
                if name in BRAND_GENERATED_STRING_NAMES:
                    continue
                if name.startswith(BRAND_LEGAL_EXEMPT_PREFIXES):
                    continue
                brand_hit = BRAND_STRING_LITERAL_RE.search(body)
                if brand_hit:
                    line_no = text.count("\n", 0, match.start()) + 1
                    errors.append(
                        f"Brand hardcoding violation (ceiling=0) in {rel_posix}:{line_no}: "
                        f"hardcoded brand literal '{brand_hit.group(0)}' in <string name=\"{name}\"> "
                        "(parameterize with %1$s via PocketBrand or reference @string/app_name)."
                    )

    app_gradle = ROOT / "app" / "build.gradle.kts"
    if app_gradle.is_file():
        raw = app_gradle.read_text(encoding="utf-8", errors="ignore")
        no_comments = COMMENT_ONLY_RE.sub(lambda m: re.sub(r"[^\n]", " ", m.group(0)), raw)
        for line_no, line in enumerate(no_comments.splitlines(), 1):
            if GRADLE_INTERNAL_PKG_RE.search(line) and not GRADLE_NAMESPACE_LINE_RE.match(line):
                errors.append(
                    f"Brand hardcoding violation (ceiling=0) in app/build.gradle.kts:{line_no}: "
                    "hardcoded internal package ID forbidden outside namespace (load applicationId from config/brand*.json)."
                )
            if GRADLE_HARDCODED_KEYSTORE_PATH_RE.search(line):
                errors.append(
                    f"Brand hardcoding violation (ceiling=0) in app/build.gradle.kts:{line_no}: "
                    "hardcoded keystore file/path forbidden (load signing config from config/brand*.json or env vars)."
                )
    return errors


def check_private_leak_hygiene_gate() -> list[str]:
    """Zero-ceiling hard gate: ban private paths, personal hosts/domains, keystores, and repo-local private tokens."""
    errors: list[str] = []
    lower_tokens = [(tok, tok.lower()) for tok in load_private_leak_tokens()]
    for path in sorted(ROOT.rglob("*")):
        if not path.is_file():
            continue
        if not (path.suffix == ".kt" or path.name.endswith(".gradle.kts")):
            continue
        rel = path.relative_to(ROOT)
        if {"build", ".gradle", ".kotlin", ".git", ".cxx"}.intersection(rel.parts):
            continue
        rel_posix = rel.as_posix()
        if rel_posix.startswith("skins/") and not rel_posix.startswith(("skins/skin-glass/", "skins/skin-paper/")):
            continue
        text = path.read_text(encoding="utf-8", errors="ignore")
        if rel_posix == "app/build.gradle.kts":
            text = _strip_brace_blocks(text, SIGNING_CONFIGS_BLOCK_RE)
        for line_no, line in enumerate(text.splitlines(), 1):
            lower_line = line.lower()
            for label, regex in BUILTIN_PRIVATE_LEAK_REGEXES:
                if regex.search(line):
                    errors.append(
                        f"Private leak hygiene violation (ceiling=0) in {rel_posix}:{line_no}: "
                        f"forbidden private token '{label}'. Fix: replace with repo-relative or neutral fixture."
                    )
            for tok, tok_lower in lower_tokens:
                if tok_lower in lower_line:
                    errors.append(
                        f"Private leak hygiene violation (ceiling=0) in {rel_posix}:{line_no}: "
                        f"forbidden private token '{tok}'. Fix: replace with repo-relative or neutral fixture."
                    )
    return errors


def _top_level_args(args: str) -> list[tuple[int, str]]:
    depth = start = 0
    parts: list[tuple[int, str]] = []
    for pos, char in enumerate(args):
        if char in "([{":
            depth += 1
        elif char in ")]}":
            depth -= 1
        elif char == "," and depth == 0:
            parts.append((start, args[start:pos].strip()))
            start = pos + 1
    if args[start:].strip():
        parts.append((start, args[start:].strip()))
    return parts


def check_window_blur_claims() -> list[str]:
    """Legacy Boolean parameters may only disable blur or forward across the frozen skin adapters."""
    errors: list[str] = []
    for kt in sorted(ROOT.rglob("*.kt")):
        rel = kt.relative_to(ROOT)
        if {"build", ".gradle", ".kotlin", ".git"}.intersection(rel.parts):
            continue
        source = kt.read_text(encoding="utf-8")
        if "hasWindowBlur" not in source and not WINDOW_BLUR_SURFACE_RE.search(source):
            continue
        code = COMMENT_OR_STRING_RE.sub(lambda m: re.sub(r"[^\n]", " ", m[0]), source)
        violations: set[int] = set()
        for m in WINDOW_BLUR_ASSIGNMENT_RE.finditer(code):
            tail = code[m.end():]
            if re.match(r"\s*false\s*(?:[,)]|\Z)", tail):
                continue
            if _is_window_blur_bridge(rel.as_posix()) and re.match(
                r"\s*hasWindowBlur(?:\s*&&\s*delegate\.supportsLiveBackdrop)?\s*[,)]", tail
            ):
                continue
            violations.add(code.count("\n", 0, m.start()) + 1)
        for m in WINDOW_BLUR_SURFACE_RE.finditer(code):
            args = _extract_balanced_call_args(code, m.end() - 1)
            if args is None:
                continue
            parts = _top_level_args(args)
            if len(parts) < 3:
                continue
            pos, value = parts[2]
            if value == "false" or NAMED_KOTLIN_ARG_RE.match(value) or re.match(rf"{WINDOW_BLUR_ARG}\s*:", value):
                continue
            line_pos = m.end() + pos + len(args[pos:]) - len(args[pos:].lstrip())
            violations.add(code.count("\n", 0, line_pos) + 1)
        for line in sorted(violations):
            errors.append(
                f"{rel.as_posix()}:{line}: Unverified window blur (ceiling=0). "
                "Use the default unblurred surface or AppliedGlassWindowBlur at the window host."
            )
    return errors


def check_overlay_modules(overlay_root: pathlib.Path) -> tuple[list[str], list[str]]:
    """Validate optional external private overlay skins and extensions with the same decoupling rules."""
    errors: list[str] = []
    advisories: list[str] = []
    compose_overlay = overlay_root / "android-compose"
    if not compose_overlay.is_dir():
        return errors, advisories
    overlay_mods: list[tuple[pathlib.Path, str, tuple[str, ...]]] = []
    for _, skin_name in discover_skin_module_rels(compose_overlay):
        deps = (":app", ":skins:", ":extensions:") if skin_name == "skin-glass" else (
            ":app", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule"
        )
        overlay_mods.append((compose_overlay / "skins" / skin_name, f"overlay/skins/{skin_name}", deps))
    for _, ext_name in discover_extension_module_rels(compose_overlay):
        overlay_mods.append((
            compose_overlay / "extensions" / ext_name,
            f"overlay/extensions/{ext_name}",
            (":app", ":skins:", ":extensions:", "kyant.backdrop", "kyant.capsule"),
        ))
    for mod, label, forbidden_tokens in overlay_mods:
        gradle_file = mod / "build.gradle.kts"
        raw = gradle_file.read_text(encoding="utf-8", errors="ignore")
        no_comments = re.sub(r"//[^\n]*|/\*[\s\S]*?\*/", " ", raw)
        for dep in forbidden_tokens:
            if dep in no_comments:
                errors.append(f"Forbidden Gradle dependency '{dep}' in {label}/build.gradle.kts")
        for src_kind in ("main", "test"):
            kotlin_root = mod / "src" / src_kind / "kotlin"
            if not kotlin_root.exists():
                continue
            by_dir: dict[pathlib.Path, list[pathlib.Path]] = collections.defaultdict(list)
            for kt in kotlin_root.rglob("*.kt"):
                by_dir[kt.parent].append(kt)
                rel_dir = kt.parent.relative_to(kotlin_root)
                expected_pkg = ".".join(rel_dir.parts)
                text = kt.read_text(encoding="utf-8", errors="ignore")
                m = PKG_RE.search(text)
                actual_pkg = m.group(1) if m else "<none>"
                rel_label = f"{label}/{kt.relative_to(mod).as_posix()}"
                if actual_pkg != expected_pkg:
                    errors.append(f"Package mismatch in {rel_label}: expected '{expected_pkg}', got '{actual_pkg}'")
                if mod.parent.name == "extensions":
                    code = strip_comments_and_strings(text)
                    for forbidden in FORBIDDEN_SKIN_SYMBOLS + EXTENSION_FORBIDDEN_SYMBOLS:
                        if re.search(rf"\b{re.escape(forbidden)}\b", code):
                            errors.append(f"Skin/optical symbol leakage '{forbidden}' forbidden in {rel_label}")
            for d, files in by_dir.items():
                if len(files) > MAX_FILES_PER_DIR:
                    errors.append(f"Folder exceeds {MAX_FILES_PER_DIR} files ({len(files)}): {label}/{d.relative_to(mod).as_posix()}")
    return errors, advisories


def main() -> int:
    parser = argparse.ArgumentParser(description="Android UI decoupling, dependency-edge & test-sync gate.")
    parser.add_argument("--root", type=pathlib.Path, help="Override android-compose root directory (used by negative tests).")
    parser.add_argument("--overlay-dir", type=pathlib.Path, help="Optional private overlay root containing android-compose/{skins,extensions}.")
    parser.add_argument("--diff", metavar="BASE_REF", help="Check diff against BASE_REF for fake source-grep tests.")
    parser.add_argument("--zombies", action="store_true", help="List advisory test-only prod candidates.")
    args = parser.parse_args()
    if args.root is not None:
        set_root(args.root)

    errors = check_gradle_dependencies()
    try:
        load_release_changelog(CHANGELOG_ASSET)
    except ValueError as exc:
        errors.append(str(exc))
    mod_errors, advisories = check_strict_modules()
    errors.extend(mod_errors)
    if args.overlay_dir is not None:
        ov_errors, ov_advisories = check_overlay_modules(args.overlay_dir.resolve())
        errors.extend(ov_errors)
        advisories.extend(ov_advisories)
    errors.extend(check_fake_source_grep_tests())
    errors.extend(check_dynamic_platform_and_mobile_routes())
    errors.extend(check_app_ui_layer_isolation())
    errors.extend(check_strict_decoupled_files())
    errors.extend(check_floating_composer_overlays())
    blind_spots = collect_feature_ui_blind_spots()
    errors.extend(check_feature_ui_watermarks(blind_spots))
    errors.extend(report_app_debt(blind_spots))

    ratchets = load_structure_ratchets()
    app_files = _iter_app_kotlin_files()
    m3_errors, m3_totals = check_raw_material3_ratchet(app_files, ratchets)
    hex_errors, hex_files, hex_total = check_feature_ui_hex_color_ratchet(app_files, ratchets)
    core_errors, core_files, core_total = check_core_skin_leak_ratchet(app_files, ratchets)
    fc_errors, fc_files, fc_total = check_floating_chrome_proxy_ratchet(app_files, ratchets)
    legacy_bridge_errors, legacy_bridge_hits = check_legacy_skin_bridge_retired(app_files)
    sheet_backdrop_errors = check_opaque_sheet_backdrop_gate(app_files)
    haze_bg_errors = check_opaque_haze_background_gate()
    window_blur_errors = check_window_blur_claims()
    skin_spi_errors = check_skin_spi_isolation_gate()
    ext_isolation_errors = check_extension_spi_and_fridge_isolation_gate()
    private_leak_errors = check_private_leak_hygiene_gate()
    brand_hardcoding_errors = check_brand_hardcoding_gate()
    errors.extend(m3_errors)
    errors.extend(hex_errors)
    errors.extend(core_errors)
    errors.extend(fc_errors)
    errors.extend(legacy_bridge_errors)
    errors.extend(sheet_backdrop_errors)
    errors.extend(haze_bg_errors)
    errors.extend(window_blur_errors)
    errors.extend(skin_spi_errors)
    errors.extend(ext_isolation_errors)
    errors.extend(private_leak_errors)
    errors.extend(brand_hardcoding_errors)

    print("  --- Phase 2 Airtight Theme Hard-Gate Ratchets ---")
    print(f"  Opaque Sheet Backdrop violations                : {len(sheet_backdrop_errors)} (ceiling = 0)")
    print(f"  Opaque HazeStyle white-backing violations       : {len(haze_bg_errors)} (ceiling = 0)")
    print(f"  Unverified window blur violations              : {len(window_blur_errors)} (ceiling = 0)")
    print(f"  Skin-SPI isolation violations                   : {len(skin_spi_errors)} (ceiling = 0)")
    print(f"  Extension-SPI & domain isolation violations     : {len(ext_isolation_errors)} (ceiling = 0)")
    print(f"  Private leak hygiene violations                 : {len(private_leak_errors)} (ceiling = 0)")
    print(f"  Brand hardcoding violations                     : {len(brand_hardcoding_errors)} (ceiling = 0)")
    print(
        f"  Raw M3 zero-ceiling (Switch/Slider/AlertDialog) : "
        f"{m3_totals['Switch']}/{m3_totals['Slider']}/{m3_totals['AlertDialog']} (ceiling = 0/0/0)"
    )
    print(f"  Raw M3 DropdownMenu (:app non-skin total)       : {m3_totals['DropdownMenu']} (feature/ ceiling = 0)")
    print(f"  feature/+ui/ hardcoded Color(0x...)             : {hex_files} files / {hex_total} hits (ratchet locked)")
    print(f"  :app/core/ non-skin paper/glass leaks           : {core_files} files / {core_total} hits (core/update/ = 0)")
    print(f"  feature/+ui/ floatingChrome proxy refs          : {fc_files} files / {fc_total} hits (ratchet locked)")
    print(
        f"  Retired legacy skin bridge violations           : "
        f"{legacy_bridge_hits} (ceiling = 0)"
    )

    if advisories:
        print(f"\n=== Advisory File Size Notes ({len(advisories)}, non-blocking) ===")
        for note in advisories:
            print(f"  [INFO] {note}")

    if args.zombies:
        zombies = find_test_only_zombie_files()
        print(f"\n=== Advisory Test-Only Prod Candidates ({len(zombies)}) ===")
        for rel, loc in zombies[:25]:
            print(f"  {loc:4d} LOC  {rel}")

    if args.diff:
        errors.extend(check_diff_sync(args.diff))

    if errors:
        print("\n=== ARCHITECTURE / DECOUPLING VIOLATIONS ===")
        for e in errors:
            print(f"  [FAIL] {e}")
        return 1
    print("\n[OK] All Gradle dependency edges, strict UI modules, and decoupling checks passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
