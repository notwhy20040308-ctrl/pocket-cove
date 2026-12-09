#!/usr/bin/env python3
"""Executable architecture, dependency-edge & decoupling gate for android-compose/."""
import argparse
import collections
import pathlib
import re
import subprocess
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT.parent))
from scripts.release_changelog import load_release_changelog

STRICT_MODULES = [
    ROOT / "core" / "protocol-kmp",
    ROOT / "benchmarks",
    ROOT / "core" / "ui-contract",
    ROOT / "core" / "ui-components",
    ROOT / "core" / "material-engine",
    ROOT / "skins" / "skin-glass",
    ROOT / "skins" / "skin-paper",
]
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

# Forbidden Gradle dependency edges per strict module (compiler-enforced architecture boundaries).
FORBIDDEN_GRADLE_DEPS: dict[str, tuple[str, ...]] = {
    "benchmarks": ("project(",),
    "core/protocol-kmp": ("project(", "androidx.compose", "libs.androidx.compose"),
    "core/ui-contract": (":app", ":core:ui-components", ":skins:", "kyant.backdrop", "kyant.capsule"),
    "core/ui-components": (":app", ":skins:", "kyant.backdrop", "kyant.capsule"),
    "skins/skin-paper": (":app", ":skins:skin-glass", "kyant.backdrop", "kyant.capsule"),
    "skins/skin-glass": (":app", ":skins:skin-paper"),
}

# Real skin leakage symbols forbidden inside skin-agnostic shared modules.
FORBIDDEN_SKIN_SYMBOLS = (
    "DreamColors",
    "JournalPaper",
    "LocalPaperJournal",
    "isPaper",
    "com.kyant.backdrop",
    "com.kyant.capsule",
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
    # Wave 2 — Diagnostics & AI Studio sheet (W2-D)
    "feature/diagnostics/PocketDiagnosticsScopePanels.kt",
    "feature/diagnostics/PocketDiagnosticsSections.kt",
    "feature/diagnostics/PocketDiagnosticsSheet.kt",
    "feature/aistudio/sheet/AiStudioEmptyConfigBody.kt",
    "feature/aistudio/sheet/AiStudioInstructionsSection.kt",
    "feature/aistudio/sheet/AiStudioModelSection.kt",
    "feature/aistudio/sheet/AiStudioSamplingSection.kt",
    "feature/aistudio/sheet/AiStudioSheetComponents.kt",
    "feature/aistudio/sheet/AiStudioToolsSection.kt",
    # Wave 3 — Settings, pending, AI Studio & UI host (W3-A)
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
    "feature/aistudio/AiStudioControlSheet.kt",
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
    "feature/progress/run/LumiRunProgress.kt",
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
        registered = {
            name for call in re.findall(r"\binclude\s*\(([^)]*)\)", settings_code)
            for name in re.findall(r'"(:[^"]+)"', call)
        }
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
                if mod.name in ("ui-contract", "ui-components"):
                    code = strip_comments_and_strings(text)
                    for forbidden in FORBIDDEN_SKIN_SYMBOLS:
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


def main() -> int:
    parser = argparse.ArgumentParser(description="Android UI decoupling, dependency-edge & test-sync gate.")
    parser.add_argument("--diff", metavar="BASE_REF", help="Check diff against BASE_REF for fake source-grep tests.")
    parser.add_argument("--zombies", action="store_true", help="List advisory test-only prod candidates.")
    args = parser.parse_args()

    errors = check_gradle_dependencies()
    try:
        load_release_changelog(CHANGELOG_ASSET)
    except ValueError as exc:
        errors.append(str(exc))
    mod_errors, advisories = check_strict_modules()
    errors.extend(mod_errors)
    errors.extend(check_fake_source_grep_tests())
    errors.extend(check_dynamic_platform_and_mobile_routes())
    errors.extend(check_app_ui_layer_isolation())
    errors.extend(check_strict_decoupled_files())
    errors.extend(check_floating_composer_overlays())
    blind_spots = collect_feature_ui_blind_spots()
    errors.extend(check_feature_ui_watermarks(blind_spots))
    errors.extend(report_app_debt(blind_spots))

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
