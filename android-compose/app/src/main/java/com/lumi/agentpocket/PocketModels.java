package com.lumi.agentpocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.Pattern;

/**
 * Canonical strongly-typed domain models & normalizers following docs/DATA-SCHEMA.md (v0.3).
 * Centralizes title priority, text cleansing, 6-state receipt mapping, and L1/L2/L3 map synthesis.
 */
public final class PocketModels {
    // Pure ARGB constants matching Theme.BUBBLE_HUES so map synthesis stays JVM-unit-testable without android.graphics.Color.
    private static final int[] CHAPTER_HUES = new int[]{
            0xFF2ABAAA, // Mint Teal
            0xFF7A68E0, // Lavender Iris
            0xFFEE6C8A, // Rose Coral
            0xFF4A9AEC, // Sky Azure
            0xFFEE9E3E, // Sunlit Amber
            0xFFA86AD6  // Orchid Violet
    };
    public static final class SessionItem {
        String id;
        String agent;
        String nativeId;
        String displayTitle;
        String preview;
        String searchSnippet = "";
        String searchMatchedIn = "";
        String status;
        boolean writable;
        boolean archived = false;
        String archivedAt = "";
        String updatedAt;
        long timestampMs;
        int turnCount;
        String projectId;
        String projectName;
        String projectSource;
        String projectReason;
        String projectRevision;
        int projectColor;
        String apmStage;
        String apmTaskTitle;
        String nodeId;
        String instanceId;
        String accountRef;
        String currentTurnId;
        String modelId;
        String runHeadline = "";
        String turnStartedAt = "";
        String sessionKind = "primary";
        String parentSessionId = "";
        String subagentNickname = "";
        String subagentRole = "";
        int subagentCount = 0;
        int activeSubagentCount = 0;
        boolean hasExplicitActiveSubagentCount = false;
        boolean backgroundActive = false;
        int backgroundTaskCount = 0;
        boolean hasGoalField = false;
        JSONObject goalJson;
        String goalText = "";
        boolean canClearGoal = false;
        boolean hasPastGoalsField = false;
        JSONArray pastGoalsJson;
        final LinkedHashSet<String> capabilities = new LinkedHashSet<>();
        JSONObject raw;

        boolean hasAuthoritativeSubagentCounts() {
            return hasExplicitActiveSubagentCount;
        }

        SessionItem withStatus(String nextStatus) {
            return withStatusAndCapabilities(nextStatus, null);
        }

        SessionItem withStatusAndCapabilities(String nextStatus, Collection<String> nextCapabilities) {
            return withStatusUpdate(nextStatus, nextCapabilities, null, null, null);
        }

        SessionItem withStatusUpdate(
                String nextStatus,
                Collection<String> nextCapabilities,
                Boolean nextBackgroundActive,
                Integer nextActiveSubagentCount,
                Integer nextSubagentCount
        ) {
            return withStatusUpdate(
                    nextStatus,
                    nextCapabilities,
                    nextBackgroundActive,
                    nextActiveSubagentCount,
                    nextSubagentCount,
                    null
            );
        }

        SessionItem withStatusUpdate(
                String nextStatus,
                Collection<String> nextCapabilities,
                Boolean nextBackgroundActive,
                Integer nextActiveSubagentCount,
                Integer nextSubagentCount,
                Integer nextBackgroundTaskCount
        ) {
            boolean targetBg = nextBackgroundActive != null
                    ? nextBackgroundActive
                    : (nextBackgroundTaskCount != null ? nextBackgroundTaskCount > 0 : this.backgroundActive);
            int targetBgCount = !targetBg
                    ? 0
                    : (nextBackgroundTaskCount != null ? Math.max(0, nextBackgroundTaskCount) : this.backgroundTaskCount);
            int targetActiveSub = nextActiveSubagentCount != null ? Math.max(0, nextActiveSubagentCount) : this.activeSubagentCount;
            boolean targetExplicitActiveSub = nextActiveSubagentCount != null || this.hasExplicitActiveSubagentCount;
            int targetSub = nextSubagentCount != null
                    ? Math.max(targetActiveSub, Math.max(0, nextSubagentCount))
                    : Math.max(this.subagentCount, targetActiveSub);
            boolean statusSame = Objects.equals(this.status, nextStatus);
            boolean capsSame = nextCapabilities == null
                    || (this.capabilities.size() == nextCapabilities.size() && this.capabilities.containsAll(nextCapabilities));
            boolean bgSame = this.backgroundActive == targetBg && this.backgroundTaskCount == targetBgCount;
            boolean subSame = this.subagentCount == targetSub
                    && this.activeSubagentCount == targetActiveSub
                    && this.hasExplicitActiveSubagentCount == targetExplicitActiveSub;
            if (statusSame && capsSame && bgSame && subSame) return this;
            SessionItem copy = new SessionItem();
            copy.id = this.id;
            copy.agent = this.agent;
            copy.nativeId = this.nativeId;
            copy.displayTitle = this.displayTitle;
            copy.preview = this.preview;
            copy.searchSnippet = this.searchSnippet;
            copy.searchMatchedIn = this.searchMatchedIn;
            copy.status = nextStatus;
            copy.writable = this.writable;
            copy.archived = this.archived;
            copy.archivedAt = this.archivedAt;
            copy.updatedAt = this.updatedAt;
            copy.timestampMs = this.timestampMs;
            copy.turnCount = this.turnCount;
            copy.projectId = this.projectId;
            copy.projectSource = projectSource;
            copy.projectReason = projectReason;
            copy.projectRevision = projectRevision;
            copy.projectName = this.projectName;
            copy.projectColor = this.projectColor;
            copy.apmStage = this.apmStage;
            copy.apmTaskTitle = this.apmTaskTitle;
            copy.nodeId = this.nodeId;
            copy.instanceId = this.instanceId;
            copy.accountRef = this.accountRef;
            copy.currentTurnId = "idle".equals(nextStatus) ? "" : this.currentTurnId;
            copy.modelId = this.modelId;
            copy.runHeadline = ("idle".equals(nextStatus) && !targetBg) ? "" : this.runHeadline;
            copy.turnStartedAt = ("idle".equals(nextStatus) && !targetBg) ? "" : this.turnStartedAt;
            copy.sessionKind = this.sessionKind;
            copy.parentSessionId = this.parentSessionId;
            copy.subagentNickname = this.subagentNickname;
            copy.subagentRole = this.subagentRole;
            copy.subagentCount = targetSub;
            copy.activeSubagentCount = targetActiveSub;
            copy.hasExplicitActiveSubagentCount = targetExplicitActiveSub;
            copy.backgroundActive = targetBg;
            copy.backgroundTaskCount = targetBgCount;
            copy.hasGoalField = this.hasGoalField;
            copy.goalJson = this.goalJson;
            copy.goalText = this.goalText;
            copy.canClearGoal = this.canClearGoal;
            copy.hasPastGoalsField = this.hasPastGoalsField;
            copy.pastGoalsJson = this.pastGoalsJson;
            if (nextCapabilities != null) {
                copy.capabilities.addAll(nextCapabilities);
            } else {
                copy.capabilities.addAll(this.capabilities);
            }
            copy.raw = this.raw;
            return copy;
        }
    }

    public static final class ToolStats {
        int readCount;
        int editCount;
        int cmdCount;
        int errorCount;
        final ArrayList<String> highlights = new ArrayList<>();

        int total() {
            return readCount + editCount + cmdCount + errorCount;
        }
    }

    public static final class ChapterIsland {
        String id;
        String title;
        int startTurn;
        int endTurn;
        int color;
    }

    public static final class RichMediaRef {
        private static final Pattern MEDIA_ID_PATTERN = Pattern.compile("[A-Za-z0-9_-]{16,128}");

        public final int start;
        public final int end;
        public final String kind; // "image" | "link" | "session"
        public final String label;
        public final String mediaId;
        public final String revision;
        public final String expiresAt;
        public final long expiresAtMs;
        public final Float aspectRatio;
        public final String href;
        public final String sessionId;
        public final boolean validRange;
        public final Set<String> variants;
        public final long sizeBytes;
        public final long durationMs;

        public RichMediaRef(
                int start,
                int end,
                String kind,
                String label,
                String mediaId,
                String revision,
                String expiresAt,
                long expiresAtMs,
                Float aspectRatio,
                String href,
                boolean validRange
        ) {
            this(start, end, kind, label, mediaId, revision, expiresAt, expiresAtMs, aspectRatio, href, validRange, "", Collections.emptySet(), 0, 0);
        }

        private RichMediaRef(
                int start,
                int end,
                String kind,
                String label,
                String mediaId,
                String revision,
                String expiresAt,
                long expiresAtMs,
                Float aspectRatio,
                String href,
                boolean validRange,
                String sessionId, Set<String> variants, long sizeBytes, long durationMs
        ) {
            this.sessionId = sessionId == null ? "" : sessionId;
            this.start = start;
            this.end = end;
            this.kind = kind == null ? "" : kind;
            this.label = label == null ? "" : label;
            this.mediaId = mediaId == null ? "" : mediaId;
            this.revision = revision == null ? "" : revision;
            this.expiresAt = expiresAt == null ? "" : expiresAt;
            this.expiresAtMs = expiresAtMs;
            this.aspectRatio = aspectRatio;
            this.href = href == null ? "" : href;
            this.validRange = validRange;
            this.variants = variants;
            this.sizeBytes = Math.max(0, sizeBytes);
            this.durationMs = Math.max(0, durationMs);
        }

        public static RichMediaRef sessionRef(int start, int end, String label, String sessionId) {
            return new RichMediaRef(start, end, "session", label, "", "", "", 0L, null, "", true, sessionId, Collections.emptySet(), 0, 0);
        }

        public static boolean isValidMediaId(String id) {
            return id != null && MEDIA_ID_PATTERN.matcher(id).matches();
        }

        public RichMediaRef relativeTo(int offset) {
            return new RichMediaRef(start - offset, end - offset, kind, label, mediaId, revision,
                    expiresAt, expiresAtMs, aspectRatio, href, validRange, sessionId, variants, sizeBytes, durationMs);
        }

        public boolean isImage() {
            return "image".equals(kind);
        }

        public boolean isPlayableClip() {
            return "video".equals(kind) && validRange && isValidMediaId(mediaId) && !revision.isEmpty() && variants.contains("clip");
        }

        public boolean isPlayableAudio() {
            return "audio".equals(kind) && validRange && isValidMediaId(mediaId) && !revision.isEmpty() && variants.contains("audio");
        }

        public boolean supportsLossless() {
            return isFetchableImage() && variants.contains("lossless");
        }

        public boolean isLink() {
            return "link".equals(kind);
        }

        public boolean isFetchableImage() {
            return "image".equals(kind)
                    && validRange
                    && isValidMediaId(mediaId)
                    && !revision.isEmpty();
        }

        public boolean isExpired(long nowMs) {
            return expiresAtMs > 0L && nowMs >= expiresAtMs;
        }

        public String stableIdentity(String sessionId) {
            return (sessionId == null ? "" : sessionId) + "|" + mediaId + "|" + revision;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof RichMediaRef)) return false;
            RichMediaRef that = (RichMediaRef) o;
            return start == that.start
                    && end == that.end
                    && expiresAtMs == that.expiresAtMs
                    && validRange == that.validRange
                    && Objects.equals(kind, that.kind)
                    && Objects.equals(label, that.label)
                    && Objects.equals(mediaId, that.mediaId)
                    && Objects.equals(revision, that.revision)
                    && Objects.equals(expiresAt, that.expiresAt)
                    && Objects.equals(aspectRatio, that.aspectRatio)
                    && Objects.equals(href, that.href)
                    && Objects.equals(sessionId, that.sessionId) && variants.equals(that.variants)
                    && sizeBytes == that.sizeBytes && durationMs == that.durationMs;
        }

        @Override
        public int hashCode() {
            return Objects.hash(start, end, kind, label, mediaId, revision, expiresAt, expiresAtMs, aspectRatio, href, validRange, sessionId, variants, sizeBytes, durationMs);
        }
    }

    public static final class DocumentRef {
        public final int refIndex;
        public final String label;
        public final String ext;
        public final String rev;
        public final String docKind;

        public DocumentRef(int refIndex, String label, String ext, String rev) {
            this(refIndex, label, ext, rev, "");
        }

        public DocumentRef(int refIndex, String label, String ext, String rev, String docKind) {
            this.refIndex = refIndex;
            this.label = label == null ? "" : label;
            this.ext = ext == null ? "" : ext;
            this.rev = rev == null ? "" : rev;
            this.docKind = docKind == null ? "" : docKind;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof DocumentRef)) return false;
            DocumentRef that = (DocumentRef) o;
            return refIndex == that.refIndex
                    && Objects.equals(label, that.label)
                    && Objects.equals(ext, that.ext)
                    && Objects.equals(rev, that.rev)
                    && Objects.equals(docKind, that.docKind);
        }

        @Override
        public int hashCode() {
            return Objects.hash(refIndex, label, ext, rev, docKind);
        }
    }

    public static final class TurnNode {
        int turnIndex;
        String id;
        String turnId = "";
        // A platform adapter or host receipt may give a textless wire message its visible meaning.
        boolean requiresSemanticContent;
        String role; // "user" | "assistant" | "system"
        String kind = ""; // e.g. "question_answer"
        String shortLabel;
        String fullText;
        String createdAt;
        long timestampMs;
        String chapterId;
        String status;       // "sending" | "accepted" | "queued" | "applied" | "streaming" | "final" | "uncertain" | "rejected"
        String operationId;
        String reference;
        String reasonCode;
        boolean truncated;
        boolean hasAttachment;
        final ToolStats tools = new ToolStats();
        final ArrayList<JSONObject> attachments = new ArrayList<>();
        final ArrayList<RichMediaRef> richRefs = new ArrayList<>();
        final ArrayList<DocumentRef> documentRefs = new ArrayList<>();
        boolean hasServerDocumentRefs = false;
        JSONObject meta;
        JSONObject raw;

        public boolean hasRichImages() {
            for (RichMediaRef ref : richRefs) {
                if (ref != null && (ref.isFetchableImage() || ref.isPlayableClip())) return true;
            }
            return false;
        }
    }

    public static final class ConversationMapData {
        String sessionId;
        int totalTurns;
        boolean fromServerMap;
        final ArrayList<ChapterIsland> chapters = new ArrayList<>();
        final ArrayList<TurnNode> turns = new ArrayList<>();
    }

    public static final class ConnectionMeta {
        boolean online = true;
        String via = "direct_mtls";
        String observedAt = "";
        boolean stale = false;
    }

    static ConnectionMeta parseConnection(JSONObject root, String fallbackBase) {
        ConnectionMeta cm = new ConnectionMeta();
        JSONObject c = root != null ? root.optJSONObject("connection") : null;
        if (c != null) {
            cm.online = c.optBoolean("online", true);
            cm.via = c.optString("via", "direct_mtls");
            cm.observedAt = c.optString("observedAt", "");
            cm.stale = c.optBoolean("stale", "relay_cache".equals(cm.via));
        } else {
            cm.via = fallbackBase != null && fallbackBase.startsWith("https://") ? "direct_mtls" : "lan";
        }
        return cm;
    }

    static void parseSubagentCounts(JSONObject session, SessionItem item) {
        item.subagentCount = Math.max(0, session.optInt("subagentCount", 0));
        JSONObject extensions = session.optJSONObject("extensions");
        boolean hasTopActive = session.has("activeSubagentCount") && !session.isNull("activeSubagentCount");
        boolean hasExtActive = extensions != null
                && extensions.has("activeSubagentCount")
                && !extensions.isNull("activeSubagentCount");
        item.hasExplicitActiveSubagentCount = hasTopActive || hasExtActive;
        int rawActive = hasTopActive
                ? session.optInt("activeSubagentCount", 0)
                : (hasExtActive ? extensions.optInt("activeSubagentCount", 0) : 0);
        item.activeSubagentCount = Math.min(item.subagentCount, Math.max(0, rawActive));
    }

    static void parseSessionExtensions(JSONObject session, SessionItem item) {
        JSONObject extensions = session.optJSONObject("extensions");
        int bgCount = (extensions != null && extensions.has("backgroundTaskCount") && !extensions.isNull("backgroundTaskCount"))
                ? Math.max(0, extensions.optInt("backgroundTaskCount", 0))
                : Math.max(0, session.optInt("backgroundTaskCount", 0));
        boolean bgActive = (extensions != null && extensions.has("backgroundActive") && !extensions.isNull("backgroundActive"))
                ? extensions.optBoolean("backgroundActive", false)
                : session.optBoolean("backgroundActive", false);
        item.backgroundTaskCount = bgCount;
        item.backgroundActive = bgActive || bgCount > 0;
    }

    static void parseSessionGoal(JSONObject session, SessionItem item) {
        if (session == null || item == null) return;
        if (session.has("goal")) {
            item.hasGoalField = true;
            if (session.isNull("goal")) {
                item.goalJson = null;
                item.goalText = "";
            } else {
                JSONObject goalObj = session.optJSONObject("goal");
                if (goalObj != null) {
                    item.goalJson = goalObj;
                    item.goalText = "";
                } else {
                    String goalStr = session.optString("goal", "").trim();
                    item.goalJson = null;
                    item.goalText = goalStr;
                }
            }
        }
        if (session.has("canClearGoal") && !session.isNull("canClearGoal")) {
            item.canClearGoal = session.optBoolean("canClearGoal", false);
        }
        if (session.has("pastGoals")) {
            item.hasPastGoalsField = true;
            item.pastGoalsJson = session.isNull("pastGoals") ? null : session.optJSONArray("pastGoals");
        }
    }

    static LinkedHashSet<String> sessionCapabilities(JSONObject s) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        JSONArray caps = s.optJSONArray("capabilities");
        if (caps != null) {
            for (int i = 0; i < caps.length(); i++) {
                String c = caps.optString(i, "");
                if (!c.isEmpty()) result.add(c);
            }
        } else {
            result.add("read");
            if (s.optBoolean("writable", true)) result.add("send");
        }
        return result;
    }

    static void parseSessionSearchFields(JSONObject s, SessionItem item) {
        if (s == null || item == null) return;
        String rawSearchSnippet = s.isNull("searchSnippet") ? "" : s.optString("searchSnippet", "");
        item.searchSnippet = rawSearchSnippet.trim().isEmpty() ? "" : cleanPreviewSnippet(rawSearchSnippet, 140);
        item.searchMatchedIn = s.isNull("searchMatchedIn") ? "" : s.optString("searchMatchedIn", "").trim();
    }

    static SessionItem parseSession(JSONObject s, PocketStore store) {
        SessionItem item = new SessionItem();
        item.raw = s;
        item.id = s.optString("id", "");
        item.agent = s.optString("agent", "codex");
        item.nativeId = s.optString("nativeId", item.id);
        item.status = s.optString("status", "idle");
        item.writable = s.optBoolean("writable", true);
        item.archived = s.optBoolean("archived", false);
        item.archivedAt = s.isNull("archivedAt") ? "" : s.optString("archivedAt", "");
        item.updatedAt = s.optString("updatedAt", "");
        item.timestampMs = s.optLong("timestampMs", parseIsoMs(item.updatedAt));
        item.turnCount = s.optInt("turnCount", 0);
        String rawPreview = s.optString("preview", "");
        item.preview = cleanPreviewSnippet(rawPreview, 110);
        parseSessionSearchFields(s, item);
        item.nodeId = s.isNull("nodeId") ? "" : s.optString("nodeId", "");
        item.instanceId = s.isNull("instanceId") ? "" : s.optString("instanceId", "");
        item.accountRef = s.isNull("accountRef") ? "" : s.optString("accountRef", "");
        item.currentTurnId = s.isNull("currentTurnId") ? (s.isNull("activeTurnId") ? "" : s.optString("activeTurnId", "")) : s.optString("currentTurnId", "");
        item.modelId = s.isNull("modelId") ? "" : s.optString("modelId", "");
        item.runHeadline = s.isNull("runHeadline") ? "" : cleanPreviewSnippet(s.optString("runHeadline", ""), 60);
        item.turnStartedAt = s.isNull("turnStartedAt") ? "" : s.optString("turnStartedAt", "");
        item.sessionKind = s.isNull("sessionKind") ? "primary" : s.optString("sessionKind", "primary");
        item.parentSessionId = s.isNull("parentSessionId") ? "" : s.optString("parentSessionId", "");
        parseSubagentCounts(s, item);
        parseSessionExtensions(s, item);
        parseSessionGoal(s, item);
        JSONObject subMeta = s.optJSONObject("subagentMeta");
        if (subMeta != null) {
            item.subagentNickname = subMeta.isNull("nickname") ? "" : subMeta.optString("nickname", "");
            item.subagentRole = subMeta.isNull("role") ? "" : subMeta.optString("role", "");
        }

        item.capabilities.addAll(sessionCapabilities(s));

        JSONObject apm = s.optJSONObject("apm");
        if (apm != null) {
            item.apmStage = apm.optString("stage", "");
            item.apmTaskTitle = apm.optString("taskTitle", "");
        }

        // Title resolution priority: customAlias > displayTitle/platformTitle > apmTaskTitle > cleanedFirstPrompt
        String customAlias = store != null ? store.get("alias:" + item.id, "") : "";
        String srvDisplay = cleanTitleCandidate(s.optString("displayTitle", s.optString("title", "")));
        if (!customAlias.isEmpty()) {
            item.displayTitle = customAlias;
        } else if (!srvDisplay.isEmpty()) {
            item.displayTitle = srvDisplay;
        } else if (item.apmTaskTitle != null && !item.apmTaskTitle.isEmpty()) {
            item.displayTitle = item.apmTaskTitle;
        } else if (!item.subagentNickname.isEmpty()) {
            item.displayTitle = "子代理 · " + item.subagentNickname;
        } else {
            String fallback = cleanSnippet(rawPreview, 32);
            item.displayTitle = fallback.isEmpty() ? Theme.agentLabel(item.agent) + " 会话" : fallback;
        }

        JSONObject proj = s.optJSONObject("project");
        String[] project = inferProjectMeta(s);
        item.projectId = project[0];
        item.projectName = project[1];
        item.projectSource = projectField(s, "projectSource");
        item.projectReason = projectField(s, "projectReason");
        item.projectRevision = projectField(s, "projectRevision");
        item.projectColor = Theme.parseColorSafe(projectField(proj, "color"), Theme.stableHue(item.projectId));
        return item;
    }

    static ConversationMapData buildMapFromServer(String sessionId, JSONObject mapJson) {
        ConversationMapData out = new ConversationMapData();
        out.sessionId = sessionId;
        out.fromServerMap = true;
        out.totalTurns = mapJson.optInt("totalTurns", 0);
        JSONArray chArr = mapJson.optJSONArray("chapters");
        if (chArr != null) {
            for (int i = 0; i < chArr.length(); i++) {
                JSONObject c = chArr.optJSONObject(i);
                if (c == null) continue;
                ChapterIsland ci = new ChapterIsland();
                ci.id = c.optString("id", "ch-" + i);
                ci.title = c.optString("title", "章节 " + (i + 1));
                ci.startTurn = c.optInt("startTurn", 0);
                ci.endTurn = c.optInt("endTurn", 0);
                ci.color = Theme.parseColorSafe(c.optString("color", ""), CHAPTER_HUES[i % CHAPTER_HUES.length]);
                out.chapters.add(ci);
            }
        }
        JSONArray tArr = mapJson.optJSONArray("turns");
        if (tArr != null) {
            for (int i = 0; i < tArr.length(); i++) {
                JSONObject t = tArr.optJSONObject(i);
                if (t == null) continue;
                TurnNode n = new TurnNode();
                n.turnIndex = t.optInt("turnIndex", i);
                n.id = t.optString("id", "t-" + i);
                n.turnId = t.isNull("turnId") ? "" : t.optString("turnId", "").trim();
                n.role = t.optString("role", "assistant");
                n.kind = t.optString("kind", "");
                n.shortLabel = cleanSnippet(t.optString("shortLabel", ""), 28);
                String rawText = t.optString("text", "");
                n.fullText = cleanMessageText(rawText);
                n.richRefs.addAll(messageRichRefs(t, rawText, n.fullText));
                if (t.has("documentRefs") && !t.isNull("documentRefs")) {
                    n.hasServerDocumentRefs = true;
                    n.documentRefs.addAll(parseDocumentRefs(t.optJSONArray("documentRefs")));
                }
                n.timestampMs = t.optLong("timestampMs", parseIsoMs(t.optString("createdAt", "")));
                n.createdAt = t.optString("createdAt", "");
                n.chapterId = t.optString("chapterId", "");
                n.status = t.optString("status", "final");
                n.hasAttachment = t.optBoolean("hasAttachment", false);
                JSONArray tAtts = t.optJSONArray("attachments");
                if (tAtts != null && tAtts.length() > 0) {
                    n.hasAttachment = true;
                    for (int j = 0; j < tAtts.length(); j++) {
                        JSONObject a = tAtts.optJSONObject(j);
                        if (a != null) n.attachments.add(a);
                    }
                }
                JSONObject ts = t.optJSONObject("toolStats");
                if (ts != null) {
                    n.tools.readCount = ts.optInt("read", 0);
                    n.tools.editCount = ts.optInt("edit", 0);
                    n.tools.cmdCount = ts.optInt("cmd", 0);
                    n.tools.errorCount = ts.optInt("error", 0);
                }
                n.meta = t.optJSONObject("meta");
                n.raw = t;
                out.turns.add(n);
            }
        }
        if (out.totalTurns < out.turns.size()) out.totalTurns = out.turns.size();
        return out;
    }

    /**
     * Hydrates L1 server-map turn nodes with L2 message bodies & attachment descriptors
     * so historical images and files are always preserved when re-entering a session.
     */
    static void hydrateMapWithMessages(ConversationMapData map, List<JSONObject> messages) {
        if (map == null || messages == null || messages.isEmpty()) return;
        HashMap<String, JSONObject> byId = new HashMap<>();
        for (JSONObject m : messages) {
            if (m == null) continue;
            String id = m.optString("id", "");
            if (!id.isEmpty()) byId.put(id, m);
        }
        for (int i = 0; i < map.turns.size(); i++) {
            TurnNode n = map.turns.get(i);
            JSONObject m = byId.get(n.id);
            if (m == null && map.turns.size() == messages.size()) {
                m = messages.get(i);
            }
            if (m == null) continue;
            String mRawText = m.optString("text", "");
            String mCleanedText = cleanMessageText(mRawText);
            if (n.fullText == null || n.fullText.isEmpty() || m.has("richRefs")) {
                n.fullText = mCleanedText;
                n.richRefs.clear();
                n.richRefs.addAll(messageRichRefs(m, mRawText, n.fullText));
            }
            if (m.has("documentRefs") && !m.isNull("documentRefs")) {
                n.hasServerDocumentRefs = true;
                n.documentRefs.clear();
                n.documentRefs.addAll(parseDocumentRefs(m.optJSONArray("documentRefs")));
            }
            if (n.turnId == null || n.turnId.isEmpty()) {
                n.turnId = m.isNull("turnId") ? "" : m.optString("turnId", "").trim();
            }
            if (n.operationId == null || n.operationId.isEmpty()) {
                n.operationId = m.optString("operationId", "");
            }
            if (n.reference == null || n.reference.isEmpty()) {
                n.reference = m.isNull("reference") ? "" : m.optString("reference", "");
            }
            if (n.meta == null) {
                n.meta = m.optJSONObject("meta");
            }
            if (n.kind == null || n.kind.isEmpty()) {
                n.kind = m.optString("kind", "");
            }
            JSONArray atts = m.optJSONArray("attachments");
            if (atts != null && atts.length() > 0 && n.attachments.isEmpty()) {
                n.hasAttachment = true;
                for (int j = 0; j < atts.length(); j++) {
                    JSONObject a = atts.optJSONObject(j);
                    if (a != null) n.attachments.add(a);
                }
            }
        }
    }

    /**
     * Synthesizes a rich L1+L2 ConversationMapData directly from standard /messages array,
     * grouping turns into chronological chapter islands and detecting tool-like summary cues.
     */
    static ConversationMapData buildMapFromMessages(String sessionId, List<JSONObject> messages) {
        ConversationMapData out = new ConversationMapData();
        out.sessionId = sessionId;
        out.fromServerMap = false;

        int idx = 0;
        long prevTs = 0;
        int chapterSeq = 0;
        ChapterIsland currentCh = null;

        for (JSONObject m : messages) {
            String rawText = m.optString("text", "");
            String cleaned = cleanMessageText(rawText);
            ArrayList<RichMediaRef> parsedRichRefs = messageRichRefs(m, rawText, cleaned);
            boolean hasRichRefs = !parsedRichRefs.isEmpty();
            JSONArray atts = m.optJSONArray("attachments");
            boolean hasAtts = atts != null && atts.length() > 0;
            JSONObject meta = m.optJSONObject("meta");
            String kind = m.optString("kind", "");
            JSONObject qaMeta = meta != null ? meta.optJSONObject("questionAnswer") : null;
            boolean hasQuestionAnswer = "question_answer".equals(kind) || qaMeta != null;
            boolean hasThoughts = meta != null && (
                    !meta.optString("thoughts", "").trim().isEmpty()
                    || meta.optBoolean("thoughtsStreaming", false)
            );
            String status = m.optString("receiptState", m.optString("status", "final"));
            boolean requiresSemanticContent = cleaned.isEmpty() && !hasAtts && !hasThoughts && !hasRichRefs &&
                    !hasQuestionAnswer && !"error".equals(status) && !"rejected".equals(status);
            if (requiresSemanticContent && (meta == null || meta.length() == 0) &&
                    !m.has("phase") && !m.has("receiptState") && !m.has("status")) continue;

            TurnNode n = new TurnNode();
            n.requiresSemanticContent = requiresSemanticContent;
            n.turnIndex = idx;
            n.id = m.optString("id", "m-" + idx);
            n.turnId = m.isNull("turnId") ? "" : m.optString("turnId", "").trim();
            n.role = m.optString("role", "assistant");
            n.kind = kind;
            n.fullText = cleaned;
            n.richRefs.addAll(parsedRichRefs);
            if (m.has("documentRefs") && !m.isNull("documentRefs")) {
                n.hasServerDocumentRefs = true;
                n.documentRefs.addAll(parseDocumentRefs(m.optJSONArray("documentRefs")));
            }
            n.truncated = m.optBoolean("truncated", false);
            n.createdAt = m.optString("createdAt", "");
            n.timestampMs = m.optLong("timestampMs", parseIsoMs(n.createdAt));
            n.status = status;
            n.operationId = m.optString("operationId", "");
            n.reference = m.isNull("reference") ? "" : m.optString("reference", "");
            n.reasonCode = m.optString("reasonCode", "");
            n.hasAttachment = hasAtts;
            n.meta = meta;
            n.raw = m;
            if (hasAtts) {
                for (int j = 0; j < atts.length(); j++) {
                    JSONObject a = atts.optJSONObject(j);
                    if (a != null) n.attachments.add(a);
                }
            }
            if (cleaned.isEmpty() && hasQuestionAnswer) {
                n.shortLabel = (qaMeta != null && qaMeta.optBoolean("cancelled", false)) ? "已取消选择题" : "已回复选择题";
            } else {
                n.shortLabel = deriveShortLabel(cleaned, hasAtts);
            }

            // Parse server toolStats if present, or derive lightweight cues from structured text
            JSONObject ts = m.optJSONObject("toolStats");
            if (ts != null) {
                n.tools.readCount = ts.optInt("read", 0);
                n.tools.editCount = ts.optInt("edit", 0);
                n.tools.cmdCount = ts.optInt("cmd", 0);
                n.tools.errorCount = ts.optInt("error", 0);
            } else if (!"user".equals(n.role)) {
                inferToolHints(cleaned, n.tools);
            }

            // Start a new chapter island on >25min gap or every 8 turns
            boolean gapSplit = prevTs > 0 && n.timestampMs > 0 && (n.timestampMs - prevTs) > 25 * 60 * 1000L;
            if (currentCh == null || gapSplit || (idx - currentCh.startTurn) >= 8) {
                currentCh = new ChapterIsland();
                currentCh.id = "ch-" + chapterSeq;
                currentCh.startTurn = idx;
                currentCh.endTurn = idx;
                currentCh.color = CHAPTER_HUES[chapterSeq % CHAPTER_HUES.length];
                currentCh.title = deriveChapterTitle(n, chapterSeq + 1);
                out.chapters.add(currentCh);
                chapterSeq++;
            } else {
                currentCh.endTurn = idx;
            }
            n.chapterId = currentCh.id;
            if (n.timestampMs > 0) prevTs = n.timestampMs;

            out.turns.add(n);
            idx++;
        }
        out.totalTurns = out.turns.size();
        return out;
    }

    private static String optField(JSONObject obj, String key) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return "";
        String val = obj.optString(key, "");
        return val == null ? "" : val.trim();
    }

    private static boolean isValidUtf16Range(String text, int start, int end) {
        if (text == null) return false;
        int len = text.length();
        if (start < 0 || end <= start || end > len) return false;
        if (Character.isLowSurrogate(text.charAt(start))) return false;
        if (Character.isHighSurrogate(text.charAt(end - 1))) return false;
        return true;
    }

    public static ArrayList<DocumentRef> parseDocumentRefs(JSONArray arr) {
        ArrayList<DocumentRef> out = new ArrayList<>();
        if (arr == null || arr.length() == 0) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            int refIndex = obj.has("refIndex") && !obj.isNull("refIndex") ? obj.optInt("refIndex", i) : i;
            if (refIndex < 0) continue;
            String label = optField(obj, "label");
            String ext = optField(obj, "ext");
            String rev = optField(obj, "rev");
            if (rev.isEmpty()) rev = optField(obj, "revision");
            String docKind = optField(obj, "docKind");
            out.add(new DocumentRef(refIndex, label, ext, rev, docKind));
        }
        return out;
    }

    private static ArrayList<RichMediaRef> messageRichRefs(JSONObject message, String raw, String clean) {
        ArrayList<RichMediaRef> refs = parseRichRefs(message.optJSONArray("richRefs"), raw, clean);
        if (!"assistant".equals(message.optString("role")) || !"final".equals(message.optString("status", "final"))) {
            refs.removeIf(ref -> "session".equals(ref.kind));
        }
        return refs;
    }

    public static ArrayList<RichMediaRef> parseRichRefs(JSONArray arr, String text) {
        return parseRichRefs(arr, text, text);
    }

    public static ArrayList<RichMediaRef> parseRichRefs(JSONArray arr, String rawText, String cleanedText) {
        ArrayList<RichMediaRef> out = new ArrayList<>();
        if (arr == null || arr.length() == 0) return out;
        String targetText = cleanedText == null ? "" : cleanedText;
        int shift = 0;
        if (rawText != null && !rawText.equals(targetText) && !targetText.isEmpty()) {
            int found = rawText.indexOf(targetText);
            if (found > 0) shift = found;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject obj = arr.optJSONObject(i);
            if (obj == null) continue;
            String kind = optField(obj, "kind").toLowerCase(Locale.ROOT);
            boolean media = "image".equals(kind) || "video".equals(kind) || "audio".equals(kind);
            if (!media && !"link".equals(kind) && !"session".equals(kind)) continue;
            int rawStart = obj.has("start") && !obj.isNull("start") ? obj.optInt("start", -1) : -1;
            int rawEnd = obj.has("end") && !obj.isNull("end") ? obj.optInt("end", -1) : -1;
            int start = rawStart >= 0 ? rawStart - shift : -1;
            int end = rawEnd >= 0 ? rawEnd - shift : -1;
            boolean validRange = isValidUtf16Range(targetText, start, end);
            String label = optField(obj, "label");
            if (label.isEmpty() && validRange && !"session".equals(kind)) {
                label = targetText.substring(start, end).trim();
            }
            String mediaId = media ? optField(obj, "mediaId") : "";
            String revision = media ? optField(obj, "revision") : "";
            String expiresAt = media ? optField(obj, "expiresAt") : "";
            long expiresAtMs = expiresAt.isEmpty() ? 0L : parseIsoMs(expiresAt);
            Float aspectRatio = null;
            if (media && obj.has("aspectRatio") && !obj.isNull("aspectRatio")) {
                double ratio = obj.optDouble("aspectRatio", Double.NaN);
                if (!Double.isNaN(ratio) && !Double.isInfinite(ratio) && ratio > 0.0) {
                    aspectRatio = (float) ratio;
                }
            }
            String sessionId = "session".equals(kind) ? optField(obj, "sessionId") : "";
            if ("session".equals(kind) && (!validRange || label.isEmpty()
                    || !label.equals(targetText.substring(start, end))
                    || !sessionId.matches("[a-z][a-z0-9_-]*:[A-Za-z0-9_-][A-Za-z0-9_.-]{0,159}"))) continue;
            String href = "link".equals(kind) ? optField(obj, "href") : "";
            Set<String> variants = new LinkedHashSet<>();
            JSONArray formats = obj.optJSONArray("variants");
            if (media && formats != null) {
                for (int n = 0; n < Math.min(formats.length(), 16); n++) {
                    String format = formats.optString(n);
                    switch (format) {
                        case "thumb": case "full": case "lossless": case "poster": case "clip": case "audio":
                            variants.add(format);
                    }
                }
            }
            out.add(new RichMediaRef(
                    start,
                    end,
                    kind,
                    label,
                    mediaId,
                    revision,
                    expiresAt,
                    expiresAtMs,
                    aspectRatio,
                    href,
                    validRange,
                    sessionId, Collections.unmodifiableSet(variants), obj.optLong("sizeBytes"), obj.optLong("durationMs")
            ));
        }
        return out;
    }

    private static void inferToolHints(String text, ToolStats stats) {
        if (text == null || text.isEmpty()) return;
        String low = text.toLowerCase(Locale.ROOT);
        if (low.contains("```")) {
            stats.editCount += 1;
            stats.highlights.add("含代码片段或修改");
        }
        if (low.contains("error") || low.contains("exception") || low.contains("failed") || text.contains("报错") || text.contains("失败")) {
            stats.errorCount += 1;
            stats.highlights.add("含异常或故障排查");
        }
        if (low.contains(".java") || low.contains(".py") || low.contains(".mjs") || low.contains(".md")) {
            stats.readCount += 1;
            stats.highlights.add("涉及文件定位或修改");
        }
        if (low.contains("http 200") || low.contains("exit code") || text.contains("已验证") || text.contains("已运行")) {
            stats.cmdCount += 1;
            stats.highlights.add("含命令或接口验证");
        }
    }

    private static String deriveChapterTitle(TurnNode firstNode, int index) {
        if (firstNode.shortLabel != null && firstNode.shortLabel.length() >= 4) {
            return "阶段 " + index + " · " + truncate(firstNode.shortLabel, 14);
        }
        return "阶段 " + index;
    }

    private static String deriveShortLabel(String cleaned, boolean hasAtts) {
        if (cleaned == null || cleaned.isEmpty()) return hasAtts ? "发送了图片/附件" : "空消息";
        String firstLine = cleaned.split("\n")[0].replaceAll("^#+\\s*", "").replaceAll("\\*\\*", "").trim();
        if (firstLine.isEmpty()) firstLine = cleaned.replaceAll("\\s+", " ").trim();
        return truncate(firstLine, 26);
    }

    private static String projectField(JSONObject obj, String key) {
        return obj == null || obj.isNull(key) ? "" : obj.optString(key).trim();
    }

    static String[] inferProjectMeta(JSONObject session) {
        JSONObject project = session.optJSONObject("project");
        String nestedId = projectField(project, "id");
        String id = session.has("projectId") ? projectField(session, "projectId") : nestedId;
        if (id.isEmpty()) return new String[]{"", "日常闲聊 / 未归类"};
        String name = id.equals(nestedId) ? projectField(project, "name") : "";
        if (name.isEmpty()) name = projectField(session, "projectName");
        return new String[]{id, name.isEmpty() ? id : name};
    }

    static String cleanMessageText(String raw) {
        if (raw == null) return "";
        String t = raw.trim();
        if (t.isEmpty()) return "";
        if (t.startsWith("<external_codex_apps_open_page>")) return "";
        int metaIdx = t.indexOf("<ADDITIONAL_METADATA>");
        if (metaIdx >= 0) t = t.substring(0, metaIdx).trim();
        t = t.replace("<USER_REQUEST>", "").replace("</USER_REQUEST>", "").trim();
        if (t.startsWith("# AGENTS.md instructions")) {
            int end = t.indexOf("</INSTRUCTIONS>");
            if (end >= 0) t = t.substring(end + 15).trim();
        }
        return t;
    }

    static String cleanTitleCandidate(String raw) {
        String s = cleanSnippet(raw, 40);
        if (s.isEmpty() || s.startsWith("# Files mentioned") || s.startsWith("## Referenced chats") || s.equals("<USER_REQUEST>") || s.startsWith("C:\\Users\\")) {
            return "";
        }
        return s;
    }

    private static final Pattern PREVIEW_PREFIX =
        Pattern.compile("(?m)^[ \\t]*(?:(?:#{1,6}|>|[-*+])[ \\t]++)++");
    private static final Pattern PREVIEW_WHITESPACE = Pattern.compile("\\s+");

    static String flattenPreview(String raw) {
        return PREVIEW_WHITESPACE.matcher(PREVIEW_PREFIX.matcher(raw).replaceAll("")).replaceAll(" ").trim();
    }

    static String cleanPreviewSnippet(String raw, int maxLen) {
        return truncate(flattenPreview(cleanMessageText(raw)), maxLen);
    }

    static String cleanSnippet(String raw, int maxLen) {
        String s = cleanMessageText(raw).replaceAll("\\s+", " ").trim();
        return truncate(s, maxLen);
    }

    static String truncate(String s, int maxLen) {
        if (s == null) return "";
        return s.length() > maxLen ? s.substring(0, maxLen) + "…" : s;
    }

    static String nowIsoUtc() {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
        return sdf.format(new Date());
    }

    static long parseIsoMs(String iso) {
        if (iso == null) return 0L;
        String trimmed = iso.trim();
        if (trimmed.length() < 19) return 0L;
        try {
            return java.time.Instant.parse(trimmed).toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            return java.time.OffsetDateTime.parse(trimmed).toInstant().toEpochMilli();
        } catch (Exception ignored) {
        }
        try {
            String norm = trimmed.substring(0, 19);
            SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US);
            sdf.setTimeZone(TimeZone.getTimeZone("UTC"));
            Date d = sdf.parse(norm);
            return d != null ? d.getTime() : 0L;
        } catch (Exception e) {
            return 0L;
        }
    }

    static String shortTime(String iso) {
        return shortTime(iso, TimeZone.getDefault());
    }

    static String shortTime(String iso, TimeZone targetZone) {
        if (iso == null) return "";
        String trimmed = iso.trim();
        if (trimmed.isEmpty()) return "";
        long ms = parseIsoMs(trimmed);
        if (ms > 0L) {
            SimpleDateFormat sdf = new SimpleDateFormat("MM-dd HH:mm", Locale.US);
            sdf.setTimeZone(targetZone != null ? targetZone : TimeZone.getDefault());
            return sdf.format(new Date(ms));
        }
        if (trimmed.length() < 16) return "";
        return trimmed.substring(5, 16).replace("T", " ");
    }
}
