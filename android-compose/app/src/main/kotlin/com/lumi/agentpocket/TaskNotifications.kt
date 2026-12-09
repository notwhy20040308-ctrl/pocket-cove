package com.lumi.agentpocket

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.drawable.Icon
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock

/**
 * Pure state-transition detector for automatic AI task-completion notifications across Codex, Antigravity & Lumi.
 * Extracted as pure logic so it is 100% JVM unit-testable.
 */
internal object TaskNotificationTracker {
    val ACTIVE_STATES = setOf("running", "streaming", "waiting")
    private const val STALE_TRACK_MS = 6L * 60L * 60L * 1000L

    data class SessionSnapshot(
        val id: String,
        val agent: String,
        val title: String,
        val status: String,
        val preview: String = "",
        val updatedMs: Long = 0L
    )

    data class CompletedAlert(
        val sessionId: String,
        val agent: String,
        val title: String,
        val detail: String,
        val isError: Boolean
    )

    data class TransitionResult(
        val updatedTrackedJson: String,
        val completed: List<CompletedAlert>
    )

    fun recordUserSent(trackedJson: String, sessionId: String, agent: String, title: String, nowMs: Long): String {
        val obj = parseObj(trackedJson)
        obj.put(
            sessionId,
            JSONObject()
                .put("agent", agent)
                .put("title", title)
                .put("trackedAtMs", nowMs)
                .put("userSent", true)
        )
        return obj.toString()
    }

    fun evaluateTransitions(
        trackedJson: String,
        sessions: List<SessionSnapshot>,
        nowMs: Long
    ): TransitionResult {
        val prev = parseObj(trackedJson)
        val next = JSONObject()
        val byId = sessions.associateBy { it.id }
        val completed = ArrayList<CompletedAlert>()

        // 1. Check previously tracked active/user-sent sessions for completion
        val keys = prev.keys()
        while (keys.hasNext()) {
            val sid = keys.next()
            val entry = prev.optJSONObject(sid) ?: continue
            val trackedAt = entry.optLong("trackedAtMs", 0L)
            if (trackedAt > 0L && nowMs - trackedAt > STALE_TRACK_MS) continue
            val userSent = entry.optBoolean("userSent", false)
            val cur = byId[sid]
            if (cur == null) {
                next.put(sid, entry)
                continue
            }
            val curActive = cur.status.lowercase() in ACTIVE_STATES
            if (curActive) {
                // Still running: refresh metadata and clear userSent wait-grace
                next.put(
                    sid,
                    JSONObject()
                        .put("agent", cur.agent)
                        .put("title", cur.title.ifBlank { entry.optString("title", sid) })
                        .put("trackedAtMs", nowMs)
                        .put("userSent", false)
                )
            } else {
                // If userSent was just recorded < 4s ago before gateway reflected "running", keep tracking briefly
                if (userSent && nowMs - trackedAt < 4_000L && cur.updatedMs <= trackedAt) {
                    next.put(sid, entry)
                } else {
                    val isErr = cur.status.equals("error", ignoreCase = true)
                    val title = cur.title.ifBlank { entry.optString("title", sid) }
                    val detail = cur.preview.trim()
                    completed.add(
                        CompletedAlert(
                            sessionId = sid,
                            agent = cur.agent.ifBlank { entry.optString("agent", "") },
                            title = title,
                            detail = detail,
                            isError = isErr
                        )
                    )
                }
            }
        }

        // 2. Track any newly observed active sessions
        for (s in sessions) {
            if (s.status.lowercase() in ACTIVE_STATES && !next.has(s.id)) {
                next.put(
                    s.id,
                    JSONObject()
                        .put("agent", s.agent)
                        .put("title", s.title)
                        .put("trackedAtMs", nowMs)
                        .put("userSent", false)
                )
            }
        }

        return TransitionResult(updatedTrackedJson = next.toString(), completed = completed)
    }

    private fun parseObj(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return JSONObject()
        return try {
            JSONObject(trimmed)
        } catch (_: Exception) {
            JSONObject()
        }
    }
}

internal object TaskNotifications {
    const val SESSION_EXTRA = "agent_pocket_notification_session"
    private const val ENABLED_AT = "task_notifications_enabled_at"
    private const val LAST_FEED = "task_notifications_last_feed"
    private const val TRACKED_SESSIONS = "task_notify_tracked_sessions_json"
    private const val CHANNEL = "task_completion_v2"
    private const val JOB = 4203
    private val polling = ReentrantLock()
    private val trackerLock = Any()

    @Volatile
    var appInForeground: Boolean = true

    fun enabled(store: PocketStore): Boolean = enabledAt(store) > 0

    private fun enabledAt(store: PocketStore): Long = store.get(ENABLED_AT, "0").toLongOrNull() ?: 0

    fun allowed(context: Context): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        return (Build.VERSION.SDK_INT < 33 ||
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL,
            context.localizedString(R.string.task_notify_channel_name),
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = context.localizedString(R.string.task_notify_channel_desc)
            enableVibration(true)
        }
        manager.createNotificationChannel(channel)
    }

    fun setEnabled(context: Context, store: PocketStore, enable: Boolean) {
        if (enabled(store) != enable) store.put(ENABLED_AT, if (enable) System.currentTimeMillis().toString() else "0")
        if (enable) ensureChannel(context)
        reconcileJob(context, store)
    }

    fun reconcileJob(context: Context, store: PocketStore) {
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (!enabled(store)) {
            scheduler.cancel(JOB)
        } else {
            ensureChannel(context)
            if (scheduler.getPendingJob(JOB) == null) {
                scheduler.schedule(
                    JobInfo.Builder(JOB, ComponentName(context, TaskNotificationJob::class.java))
                        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                        .setPeriodic(15 * 60 * 1000L)
                        .setPersisted(true)
                        .build()
                )
            }
        }
    }

    fun trackUserSent(store: PocketStore, sessionId: String, agent: String, title: String) {
        synchronized(trackerLock) {
            val prev = store.get(TRACKED_SESSIONS, "")
            val updated = TaskNotificationTracker.recordUserSent(prev, sessionId, agent, title, System.currentTimeMillis())
            store.put(TRACKED_SESSIONS, updated)
        }
    }

    fun hasTrackedActiveOrRecent(store: PocketStore, nowMs: Long = System.currentTimeMillis()): Boolean {
        synchronized(trackerLock) {
            val raw = store.get(TRACKED_SESSIONS, "").trim()
            if (raw.isEmpty()) return false
            return runCatching {
                val obj = JSONObject(raw)
                val keys = obj.keys()
                while (keys.hasNext()) {
                    val entry = obj.optJSONObject(keys.next()) ?: continue
                    val trackedAt = entry.optLong("trackedAtMs", 0L)
                    if (trackedAt <= 0L || nowMs - trackedAt <= 6L * 60L * 60L * 1000L) {
                        return@runCatching true
                    }
                }
                false
            }.getOrDefault(false)
        }
    }

    /**
     * Observes latest session list and automatically fires completion notifications when any previously
     * running/submitted session transitions to idle/error (excluding the currently viewed foreground chat).
     */
    fun observeSessions(
        context: Context,
        store: PocketStore,
        sessions: List<PocketModels.SessionItem>,
        activeForegroundSessionId: String?,
        onInAppComplete: ((TaskNotificationTracker.CompletedAlert) -> Unit)? = null
    ) {
        if (sessions.isEmpty()) return
        val snapshots = sessions.map {
            TaskNotificationTracker.SessionSnapshot(
                id = it.id,
                agent = it.agent,
                title = it.displayTitle,
                status = it.status,
                preview = it.preview.orEmpty(),
                updatedMs = it.timestampMs
            )
        }
        val result = synchronized(trackerLock) {
            val prev = store.get(TRACKED_SESSIONS, "")
            val evaluated = TaskNotificationTracker.evaluateTransitions(prev, snapshots, System.currentTimeMillis())
            if (evaluated.updatedTrackedJson != prev) {
                store.put(TRACKED_SESSIONS, evaluated.updatedTrackedJson)
            }
            evaluated
        }
        if (result.completed.isEmpty()) return
        val canPushSystem = enabled(store) && allowed(context)
        for (alert in result.completed) {
            val viewingThisChat = appInForeground && alert.sessionId == activeForegroundSessionId
            if (viewingThisChat) continue
            if (canPushSystem) {
                showSessionAlert(context, store.hostId, alert)
            }
            if (appInForeground) {
                onInAppComplete?.invoke(alert)
            }
        }
    }

    /**
     * Called directly from SSE when the active chat finishes a turn while the app is backgrounded.
     */
    fun notifySessionFinishedInBackground(
        context: Context,
        store: PocketStore,
        session: PocketModels.SessionItem,
        preview: String,
        isError: Boolean
    ) {
        if (appInForeground) return
        if (!enabled(store) || !allowed(context)) return
        // Clear from tracked map so subsequent directory poll doesn't duplicate
        synchronized(trackerLock) {
            val prev = store.get(TRACKED_SESSIONS, "")
            val evaluated = TaskNotificationTracker.evaluateTransitions(
                prev,
                listOf(
                    TaskNotificationTracker.SessionSnapshot(
                        id = session.id,
                        agent = session.agent,
                        title = session.displayTitle,
                        status = if (isError) "error" else "idle",
                        preview = preview,
                        updatedMs = System.currentTimeMillis()
                    )
                ),
                System.currentTimeMillis()
            )
            store.put(TRACKED_SESSIONS, evaluated.updatedTrackedJson)
        }
        showSessionAlert(
            context, store.hostId,
            TaskNotificationTracker.CompletedAlert(
                sessionId = session.id,
                agent = session.agent,
                title = session.displayTitle,
                detail = preview.trim().ifBlank {
                    context.localizedString(
                        if (isError) R.string.task_notify_bg_error else R.string.task_notify_bg_done
                    )
                },
                isError = isError
            )
        )
    }

    fun sendTestNotification(context: Context): Boolean {
        if (!allowed(context)) return false
        ensureChannel(context)
        val entry = JSONObject()
            .put("cursor", System.currentTimeMillis())
            .put("title", context.localizedString(R.string.task_notify_test_title))
            .put("detail", context.localizedString(R.string.task_notify_test_detail))
            .put("sessionId", "")
        show(context, PairedHostRegistry.activeId(context), "test", entry)
        return true
    }

    internal data class LiveSyncPollSummary(
        val activeSessions: Int,
        val networkError: Boolean,
        val sessionsUpdated: Boolean = false,
        val rttMs: Long = -1L,
    )

    fun pollForLiveSync(
        context: Context,
        store: PocketStore,
        lastKnownActiveCount: Int,
        stillActive: () -> Boolean = { true },
        pollFeed: Boolean = true,
    ): LiveSyncPollSummary {
        if (!polling.tryLock()) {
            return LiveSyncPollSummary(activeSessions = lastKnownActiveCount, networkError = false)
        }
        try {
            if (pollFeed) {
                val enabledAt = enabledAt(store)
                if (enabledAt > 0 && allowed(context) && stillActive()) {
                    pollGatewayFeed(context, store, enabledAt, stillActive)
                }
            }
            if (!stillActive()) {
                return LiveSyncPollSummary(activeSessions = lastKnownActiveCount, networkError = false)
            }
            val cachedEtag = store.get("etag_live_sync_sessions", "")
            val t0 = android.os.SystemClock.elapsedRealtime()
            val resp = PocketHttp.requestWithEtag(
                context,
                store,
                "/api/agents/sessions?agent=all&limit=40",
                cachedEtag
            )
            val rttMs = (android.os.SystemClock.elapsedRealtime() - t0).coerceAtLeast(1L)
            if (resp.notModified) {
                return LiveSyncPollSummary(
                    activeSessions = lastKnownActiveCount,
                    networkError = false,
                    sessionsUpdated = false,
                    rttMs = rttMs,
                )
            }
            val body = resp.body
                ?: return LiveSyncPollSummary(activeSessions = lastKnownActiveCount, networkError = true)
            if (resp.etag.isNotEmpty()) store.put("etag_live_sync_sessions", resp.etag)
            val arr = body.optJSONArray("sessions") ?: JSONArray()
            if (arr.length() > 0) {
                // Persist fresh top-40 headers non-destructively so instant host switches
                // immediately render up-to-date directory rows without waiting for network.
                store.upsertSessions(arr)
            }
            val parsed = ArrayList<PocketModels.SessionItem>(arr.length())
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { parsed.add(PocketModels.parseSession(it, store)) }
            }
            observeSessions(context, store, parsed, activeForegroundSessionId = null)
            val activeNow = parsed.count { it.status.lowercase() in TaskNotificationTracker.ACTIVE_STATES }
            return LiveSyncPollSummary(
                activeSessions = activeNow,
                networkError = false,
                sessionsUpdated = arr.length() > 0,
                rttMs = rttMs,
            )
        } catch (_: Exception) {
            return LiveSyncPollSummary(activeSessions = lastKnownActiveCount, networkError = true)
        } finally {
            polling.unlock()
        }
    }

    fun poll(context: Context, store: PocketStore, stillActive: () -> Boolean = { true }) {
        val enabledAt = enabledAt(store)
        if (enabledAt <= 0 || !allowed(context) || !polling.tryLock()) return
        try {
            // 1. Poll explicit gateway notifications feed
            pollGatewayFeed(context, store, enabledAt, stillActive)
            // 2. Also check session status transitions (uses ETag 304 when unchanged!) so background polls catch finished AI turns
            if (stillActive()) {
                val cachedEtag = store.get("etag_sessions", "")
                val resp = PocketHttp.requestWithEtag(context, store, "/api/agents/sessions?agent=all&limit=40", cachedEtag)
                if (!resp.notModified && resp.body != null) {
                    if (resp.etag.isNotEmpty()) store.put("etag_sessions", resp.etag)
                    val arr = resp.body.optJSONArray("sessions") ?: JSONArray()
                    val parsed = ArrayList<PocketModels.SessionItem>(arr.length())
                    for (i in 0 until arr.length()) {
                        arr.optJSONObject(i)?.let { parsed.add(PocketModels.parseSession(it, store)) }
                    }
                    observeSessions(context, store, parsed, activeForegroundSessionId = null)
                }
            }
        } catch (_: Exception) {
            // The next scheduled read continues cleanly.
        } finally {
            polling.unlock()
        }
    }

    private fun pollGatewayFeed(context: Context, store: PocketStore, enabledAt: Long, stillActive: () -> Boolean) {
        try {
            fun cursorFor(feed: String): Long = store.get("task_notification_cursor:$feed", "0").toLongOrNull() ?: 0
            fun load(after: Long) = PocketHttp.request(context, store, "GET", "/api/timeline?view=notifications&after=$after", null)
            val known = store.get(LAST_FEED, "")
            var cursor = cursorFor(known)
            var page = load(cursor)
            val feed = page.optString("feedId")
            if (!feed.matches(Regex("[0-9a-f-]{36}"))) return
            if (feed != known) {
                val saved = cursorFor(feed)
                if (saved != cursor) page = load(saved)
                cursor = saved
                store.put(LAST_FEED, feed)
            }
            repeat(8) {
                if (page.optString("feedId") != feed || !stillActive()) return
                val entries = page.optJSONArray("notifications") ?: return
                for (i in 0 until entries.length()) {
                    val entry = entries.optJSONObject(i) ?: return
                    val next = entry.optLong("cursor")
                    if (next <= cursor || enabledAt(store) != enabledAt || !allowed(context) || !stillActive()) return
                    if (entry.optLong("createdAtMs") >= enabledAt) show(context, store.hostId, feed, entry)
                    cursor = next
                    store.put("task_notification_cursor:$feed", cursor.toString())
                }
                if (entries.length() < 40) return
                page = load(cursor)
            }
        } catch (_: Exception) {
        }
    }

    internal const val BRAND_NOTIFICATION_COLOR: Int = 0xFF188668.toInt()

    internal fun brandLargeIcon(context: Context): Icon? = runCatching {
        BitmapFactory.decodeResource(context.resources, R.mipmap.ic_launcher)?.let { Icon.createWithBitmap(it) }
            ?: Icon.createWithResource(context, R.mipmap.ic_launcher)
    }.getOrNull()

    internal fun formatNotificationDetail(raw: String): String = raw
        .replace(Regex("\\[([^\\]]+)]\\([^)]+\\)"), "$1")
        .replace(Regex("`+"), "")
        .replace("**", "")
        .replace("__", "")
        .replace(Regex("(?m)^#{1,6}\\s+"), "")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun agentDisplayLabel(agent: String): String = when (agent.trim().lowercase()) {
        "antigravity" -> "Antigravity"
        "aistudio" -> "AI Studio"
        "lumi" -> "露米"
        "apm" -> "APM"
        "codex" -> "Codex"
        else -> agent.trim().ifEmpty { "Agent" }
    }

    private fun showSessionAlert(context: Context, hostId: String, alert: TaskNotificationTracker.CompletedAlert) {
        ensureChannel(context)
        val agentName = agentDisplayLabel(alert.agent).ifBlank { context.localizedString(R.string.app_name) }
        val heading = context.localizedString(
            if (alert.isError) R.string.task_notify_heading_error else R.string.task_notify_heading_done,
            agentName,
            alert.title
        )
        val detail = formatNotificationDetail(alert.detail).ifBlank {
            context.localizedString(
                if (alert.isError) R.string.task_notify_detail_error else R.string.task_notify_detail_done
            )
        }
        val entry = JSONObject()
            .put("cursor", System.currentTimeMillis())
            .put("title", heading)
            .put("detail", detail)
            .put("sessionId", alert.sessionId)
            .put("agentName", agentName)
        show(context, hostId, "session:${alert.sessionId}", entry)
    }

    private fun show(context: Context, hostId: String, feed: String, entry: JSONObject) {
        ensureChannel(context)
        val tag = "$hostId:$feed:${entry.optLong("cursor")}"
        val session = entry.optString("sessionId")
        val agentSubText = entry.optString("agentName").trim()
        val intent = Intent(context, MainActivity::class.java)
            .setAction("com.lumi.agentpocket.TASK_COMPLETED")
            .setData(Uri.parse("agent-pocket://notification/$tag"))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            .putExtra("pairedHostId", hostId)
            .putExtra(SESSION_EXTRA, session)
        val reqCode = (tag.hashCode() and 0x7fffffff)
        val open = PendingIntent.getActivity(context, reqCode, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val largeIcon = brandLargeIcon(context)
        val publicBuilder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_agentpocket)
            .setColor(BRAND_NOTIFICATION_COLOR)
            .setContentTitle(context.localizedString(R.string.task_notify_public_title))
        if (largeIcon != null) publicBuilder.setLargeIcon(largeIcon)
        val publicVersion = publicBuilder.build()
        val cleanDetail = formatNotificationDetail(entry.optString("detail"))
        val noticeBuilder = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_agentpocket)
            .setColor(BRAND_NOTIFICATION_COLOR)
            .setContentTitle(entry.getString("title"))
            .setContentText(cleanDetail)
            .setStyle(Notification.BigTextStyle().bigText(cleanDetail))
            .setCategory(Notification.CATEGORY_MESSAGE)
            .setPublicVersion(publicVersion)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .setContentIntent(open)
        if (largeIcon != null) noticeBuilder.setLargeIcon(largeIcon)
        if (agentSubText.isNotEmpty()) noticeBuilder.setSubText(agentSubText)
        val notice = noticeBuilder.build()
        context.getSystemService(NotificationManager::class.java).notify(tag, 0, notice)
    }
}

class TaskNotificationJob : JobService() {
    @Volatile private var current: JobParameters? = null

    override fun onStartJob(params: JobParameters): Boolean {
        current = params
        executor.execute {
            try {
                PocketStore(applicationContext).use { store ->
                    TaskNotifications.poll(applicationContext, store) { current === params }
                }
            } finally {
                if (current === params) {
                    current = null
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        if (current === params) current = null
        return false
    }

    private companion object {
        val executor = Executors.newSingleThreadExecutor()
    }
}
