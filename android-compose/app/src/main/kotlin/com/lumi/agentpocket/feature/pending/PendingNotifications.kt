package com.lumi.agentpocket

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

internal class PendingNotifications(private val context: Context, private val store: PocketStore) {
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val channel = "pending_interaction_v1"
    private var scope = ""
    private var observed = emptySet<String>()

    fun reconcile(state: PendingInteractionsState) {
        if (!state.ready) return
        val cards = state.data.cards
        val prefix = "pending:${state.scopeId}:"
        val freshScope = scope != state.scopeId
        if (!freshScope && observed == cards.keys) return
        val existing = manager.activeNotifications.mapNotNull { it.tag }.filter { it.startsWith(prefix) }.toSet()
        for (tag in existing) if (tag.removePrefix(prefix) !in cards) manager.cancel(tag, 0)
        if (TaskNotifications.enabled(store) && TaskNotifications.allowed(context)) {
            val title = PocketBrand.formatWithAppName(context, R.string.chat_pending_notification_title)
            manager.createNotificationChannel(NotificationChannel(channel, title, NotificationManager.IMPORTANCE_HIGH))
            val seen = if (freshScope) store.get(prefix + "seen", "").split(',').toSet() else observed
            for ((id, card) in cards) {
                val tag = prefix + id
                if (id in seen || tag in existing) continue
                val intent = Intent(context, MainActivity::class.java)
                    .setAction("com.lumi.agentpocket.TASK_COMPLETED")
                    .setData(Uri.parse("agent-pocket://notification/$tag"))
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("pairedHostId", store.hostId)
                    .putExtra(TaskNotifications.SESSION_EXTRA, card.sessionId)
                val open = PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
                val noticeBuilder = Notification.Builder(context, channel)
                    .setSmallIcon(R.drawable.ic_stat_agentpocket)
                    .setColor(TaskNotifications.BRAND_NOTIFICATION_COLOR)
                    .setContentTitle(title)
                    .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                TaskNotifications.brandLargeIcon(context)?.let { noticeBuilder.setLargeIcon(it) }
                val notice = noticeBuilder.build()
                manager.notify(tag, 0, notice)
            }
        }
        observed = cards.keys.toSet()
        scope = state.scopeId
        store.put(prefix + "seen", observed.joinToString(","))
    }
}
