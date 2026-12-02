package com.lumi.agentpocket;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.*;

/** Server project groups and an offline projection from structured session metadata. */
public final class TimelineModel {
    public static final class ProjectGroup {
        String id;
        String name;
        String subtitle;
        int activeCount;
        int sessionCount;
        int milestoneCount;
        String updatedAt;
        boolean fromServer;
        JSONObject byPlatform;
        boolean partial;
        final ArrayList<JSONObject> entries = new ArrayList<>();
        final LinkedHashSet<String> agents = new LinkedHashSet<>();
    }

    static String groupId(JSONObject timeline, JSONObject group) {
        if (group.isNull("id")) return "";
        String id = group.optString("id");
        if ("general".equals(id) && !group.has("projectId") && !timeline.has("projectRevision")) return "";
        return id;
    }

    static ArrayList<ProjectGroup> fromServer(JSONObject timelineJson) {
        ArrayList<ProjectGroup> out = new ArrayList<>();
        if (timelineJson == null) return out;
        JSONArray projects = timelineJson.optJSONArray("projects");
        if (projects == null) return out;
        for (int i = 0; i < projects.length(); i++) {
            JSONObject p = projects.optJSONObject(i);
            if (p == null) continue;
            ProjectGroup g = new ProjectGroup();
            g.id = groupId(timelineJson, p);
            g.byPlatform = p.optJSONObject("byPlatform");
            g.partial = timelineJson.optBoolean("partial");
            g.name = g.id.isEmpty() ? "日常闲聊 / 未归类" : p.optString("name", g.id);
            g.subtitle = p.optString("subtitle", "");
            g.activeCount = p.optInt("activeSessionCount", p.optInt("activeCount", 0));
            g.sessionCount = p.optInt("sessionCount", 0);
            g.milestoneCount = p.optInt("milestoneCount", 0);
            g.updatedAt = p.optString("updatedAt", "");
            g.fromServer = true;
            JSONArray entries = p.optJSONArray("entries");
            if (entries != null) {
                for (int j = 0; j < entries.length(); j++) {
                    JSONObject e = entries.optJSONObject(j);
                    if (e == null) continue;
                    g.entries.add(e);
                    String ag = e.optString("agent", "");
                    if (!ag.isEmpty()) g.agents.add(ag);
                }
            }
            if (!p.has("sessionCount") && !p.has("milestoneCount")) {
                for (JSONObject e : g.entries) {
                    if ("apm_milestone".equals(e.optString("kind"))) g.milestoneCount++;
                    else g.sessionCount++;
                }
            }
            out.add(g);
        }
        return out;
    }

    static ArrayList<ProjectGroup> buildFallback(JSONArray sessions) {
        LinkedHashMap<String, ProjectGroup> map = new LinkedHashMap<>();
        if (sessions == null) return new ArrayList<>();

        for (int i = 0; i < sessions.length(); i++) {
            JSONObject s = sessions.optJSONObject(i);
            if (s == null) continue;
            String[] meta = PocketModels.inferProjectMeta(s);
            String pid = meta[0];
            ProjectGroup g = map.get(pid);
            if (g == null) {
                g = new ProjectGroup();
                g.id = pid;
                g.name = meta[1];
                g.subtitle = "";
                g.updatedAt = s.optString("updatedAt", "");
                g.fromServer = false;
                map.put(pid, g);
            }
            String status = s.optString("status", "idle");
            if ("running".equals(status) || "waiting".equals(status)) g.activeCount++;
            g.sessionCount++;
            String agent = s.optString("agent", "codex");
            g.agents.add(agent);
            if (s.optString("updatedAt", "").compareTo(g.updatedAt) > 0) {
                g.updatedAt = s.optString("updatedAt", "");
            }

            try {
                JSONObject entry = new JSONObject();
                entry.put("id", "s-" + s.optString("id"));
                entry.put("kind", "session");
                entry.put("agent", agent);
                entry.put("sessionId", s.optString("id"));
                entry.put("title", s.optString("title", ""));
                entry.put("summary", s.optString("preview", ""));
                entry.put("status", status);
                entry.put("time", s.optString("updatedAt", ""));
                JSONObject apm = s.optJSONObject("apm");
                if (apm != null) {
                    entry.put("apmStage", apm.optString("stage", ""));
                    entry.put("apmTitle", apm.optString("taskTitle", ""));
                }
                entry.put("_session", s);
                g.entries.add(entry);
            } catch (Exception ignored) {
            }
        }

        ArrayList<ProjectGroup> result = new ArrayList<>(map.values());
        Collections.sort(result, (a, b) -> {
            if (a.activeCount != b.activeCount) return Integer.compare(b.activeCount, a.activeCount);
            return b.updatedAt.compareTo(a.updatedAt);
        });
        return result;
    }

}
