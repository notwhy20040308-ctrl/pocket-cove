package com.lumi.agentpocket

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import java.util.concurrent.atomic.AtomicBoolean

@Immutable
internal data class BackgroundLiveSyncController(
    val enabled: Boolean = true,
    val batteryUnrestricted: Boolean = false,
    val onToggle: (Boolean) -> Unit = {},
    val onRequestBatteryUnrestricted: () -> Unit = {}
)

internal val LocalBackgroundLiveSyncController = staticCompositionLocalOf { BackgroundLiveSyncController() }

/**
 * Pure JVM-testable state machine governing on-demand background sync lifetime.
 * Keeps the foreground service active only while PC has active turns or pending approvals/questions,
 * with a bounded idle grace window before auto-exiting.
 */
internal object LiveSyncPolicy {
    const val ACTIVE_POLL_INTERVAL_MS = 4_000L
    const val GRACE_POLL_INTERVAL_MS = 10_000L
    const val ERROR_POLL_INTERVAL_MS = 10_000L
    const val IDLE_GRACE_MS = 120_000L
    const val MAX_CONSECUTIVE_ERRORS = 12

    enum class Mode {
        ACTIVE,
        IDLE_GRACE
    }

    data class LoopState(
        val idleSinceMs: Long? = null,
        val consecutiveErrors: Int = 0,
        val lastActiveCount: Int = 0,
        val lastPendingCount: Int = 0
    )

    sealed class TickDecision {
        data class Continue(
            val nextState: LoopState,
            val nextDelayMs: Long,
            val mode: Mode,
            val activeCount: Int,
            val pendingCount: Int
        ) : TickDecision()

        data class Stop(val reason: String) : TickDecision()
    }

    fun shouldStartOnBackground(
        enabled: Boolean,
        notificationsAllowed: Boolean,
        hasActiveSession: Boolean,
        hasPendingInteractions: Boolean,
        hasRecentSubmission: Boolean,
        offlineDemo: Boolean
    ): Boolean {
        if (!enabled || !notificationsAllowed || offlineDemo) return false
        return hasActiveSession || hasPendingInteractions || hasRecentSubmission
    }

    fun evaluateTick(
        state: LoopState,
        activeCount: Int,
        pendingCount: Int,
        nowMs: Long,
        networkError: Boolean
    ): TickDecision {
        if (networkError) {
            val errs = state.consecutiveErrors + 1
            if (errs >= MAX_CONSECUTIVE_ERRORS) {
                return TickDecision.Stop("unreachable")
            }
            return TickDecision.Continue(
                nextState = state.copy(consecutiveErrors = errs),
                nextDelayMs = ERROR_POLL_INTERVAL_MS,
                mode = if (state.idleSinceMs != null) Mode.IDLE_GRACE else Mode.ACTIVE,
                activeCount = state.lastActiveCount,
                pendingCount = state.lastPendingCount
            )
        }
        val safeActive = activeCount.coerceAtLeast(0)
        val safePending = pendingCount.coerceAtLeast(0)
        if (safeActive > 0 || safePending > 0) {
            return TickDecision.Continue(
                nextState = LoopState(
                    idleSinceMs = null,
                    consecutiveErrors = 0,
                    lastActiveCount = safeActive,
                    lastPendingCount = safePending
                ),
                nextDelayMs = ACTIVE_POLL_INTERVAL_MS,
                mode = Mode.ACTIVE,
                activeCount = safeActive,
                pendingCount = safePending
            )
        }
        val idleStart = state.idleSinceMs ?: nowMs
        if (nowMs - idleStart >= IDLE_GRACE_MS) {
            return TickDecision.Stop("idle_grace_elapsed")
        }
        return TickDecision.Continue(
            nextState = LoopState(
                idleSinceMs = idleStart,
                consecutiveErrors = 0,
                lastActiveCount = 0,
                lastPendingCount = 0
            ),
            nextDelayMs = GRACE_POLL_INTERVAL_MS,
            mode = Mode.IDLE_GRACE,
            activeCount = 0,
            pendingCount = 0
        )
    }
}

internal object PocketLiveSync {
    private const val PREF_KEY = "background_live_sync_enabled"
    const val ACTION_START = "com.pocketcove.app.action.LIVE_SYNC_START"
    const val ACTION_STOP = "com.pocketcove.app.action.LIVE_SYNC_STOP"
    const val EXTRA_ACTIVE_COUNT = "extra_active_count"
    const val EXTRA_PENDING_COUNT = "extra_pending_count"

    fun enabled(store: PocketStore): Boolean = store.get(PREF_KEY, "1") != "0"

    fun setEnabled(context: Context, store: PocketStore, enable: Boolean) {
        store.put(PREF_KEY, if (enable) "1" else "0")
        if (!enable) stop(context)
    }

    fun isBatteryOptimizationIgnored(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java) ?: return false
        return runCatching { pm.isIgnoringBatteryOptimizations(context.packageName) }.getOrDefault(false)
    }

    fun openBatteryOptimizationSettings(context: Context) {
        val pkgUri = Uri.parse("package:${context.packageName}")
        val candidates = listOf(
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).setData(pkgUri),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(pkgUri)
        )
        for (intent in candidates) {
            if (intent.resolveActivity(context.packageManager) != null) {
                runCatching {
                    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    return
                }
            }
        }
    }

    fun start(context: Context, activeCount: Int, pendingCount: Int) {
        val appCtx = context.applicationContext
        val intent = Intent(appCtx, PocketLiveSyncService::class.java)
            .setAction(ACTION_START)
            .putExtra(EXTRA_ACTIVE_COUNT, activeCount.coerceAtLeast(0))
            .putExtra(EXTRA_PENDING_COUNT, pendingCount.coerceAtLeast(0))
        runCatching {
            appCtx.startForegroundService(intent)
        }.onFailure { err ->
            AppLogManager.log("live_sync", "startForegroundService failed: ${err.javaClass.simpleName}: ${err.message}")
        }
    }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        runCatching {
            appCtx.stopService(Intent(appCtx, PocketLiveSyncService::class.java))
        }
    }
}

class PocketLiveSyncService : Service() {
    private val running = AtomicBoolean(false)
    @Volatile
    private var workerThread: Thread? = null
    @Volatile
    private var lastRenderedStatusKey: String = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == PocketLiveSync.ACTION_STOP) {
            AppLogManager.log("live_sync", "stopped_by_user_action")
            shutdownService()
            return START_NOT_STICKY
        }
        val initActive = intent?.getIntExtra(PocketLiveSync.EXTRA_ACTIVE_COUNT, 1) ?: 1
        val initPending = intent?.getIntExtra(PocketLiveSync.EXTRA_PENDING_COUNT, 0) ?: 0
        val promoted = promoteToForeground(initActive, initPending, LiveSyncPolicy.Mode.ACTIVE)
        if (!promoted) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (running.compareAndSet(false, true)) {
            startSyncLoop(initActive, initPending)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        AppLogManager.log("live_sync", "system_timeout fgsType=$fgsType — falling back to JobScheduler")
        runCatching {
            PocketStore(applicationContext).use { store ->
                TaskNotifications.reconcileJob(applicationContext, store)
            }
        }
        shutdownService()
    }

    override fun onDestroy() {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
        super.onDestroy()
    }

    private fun shutdownService() {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val existing = manager.getNotificationChannel(STATUS_CHANNEL_ID)
        if (existing != null) return
        val channel = NotificationChannel(
            STATUS_CHANNEL_ID,
            localizedString(R.string.live_sync_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = localizedString(R.string.live_sync_channel_desc)
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ): Notification {
        ensureChannel()
        val openIntent = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val openPi = PendingIntent.getActivity(
            this,
            REQ_OPEN,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopIntent = Intent(this, PocketLiveSyncService::class.java)
            .setAction(PocketLiveSync.ACTION_STOP)
        val stopPi = PendingIntent.getService(
            this,
            REQ_STOP,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val title = when {
            mode == LiveSyncPolicy.Mode.IDLE_GRACE -> localizedString(R.string.live_sync_notif_title_idle)
            pendingCount > 0 && activeCount > 0 -> localizedString(R.string.live_sync_notif_title_both, activeCount, pendingCount)
            pendingCount > 0 -> localizedString(R.string.live_sync_notif_title_pending, pendingCount)
            activeCount > 0 -> localizedString(R.string.live_sync_notif_title_active, activeCount)
            else -> localizedString(R.string.live_sync_notif_title_generic)
        }
        val text = localizedString(
            if (mode == LiveSyncPolicy.Mode.IDLE_GRACE) R.string.live_sync_notif_text_idle
            else R.string.live_sync_notif_text_active
        )
        val stopAction = Notification.Action.Builder(
            null,
            localizedString(R.string.live_sync_notif_action_stop),
            stopPi
        ).build()

        val builder = Notification.Builder(this, STATUS_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setContentIntent(openPi)
            .addAction(stopAction)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_DEFERRED)
        }
        return builder.build()
    }

    private fun promoteToForeground(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ): Boolean {
        return runCatching {
            val notif = buildNotification(activeCount, pendingCount, mode)
            lastRenderedStatusKey = "$mode:$activeCount:$pendingCount"
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(STATUS_NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } else {
                startForeground(STATUS_NOTIF_ID, notif)
            }
            true
        }.onFailure { err ->
            AppLogManager.log("live_sync", "startForeground failed: ${err.javaClass.simpleName}: ${err.message}")
        }.getOrDefault(false)
    }

    private fun updateNotificationIfChanged(
        activeCount: Int,
        pendingCount: Int,
        mode: LiveSyncPolicy.Mode
    ) {
        val key = "$mode:$activeCount:$pendingCount"
        if (key == lastRenderedStatusKey) return
        lastRenderedStatusKey = key
        runCatching {
            val manager = getSystemService(NotificationManager::class.java) ?: return
            manager.notify(STATUS_NOTIF_ID, buildNotification(activeCount, pendingCount, mode))
        }
    }

    private fun startSyncLoop(initActive: Int, initPending: Int) {
        val thread = Thread(
            {
                var loopState = LiveSyncPolicy.LoopState(
                    lastActiveCount = initActive,
                    lastPendingCount = initPending
                )
                var pendingEndpoint: PendingEndpoint? = null
                val pm = getSystemService(PowerManager::class.java)
                val wakeLock = runCatching {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PocketCove:LiveSyncTick")?.apply {
                        setReferenceCounted(false)
                    }
                }.getOrNull()

                AppLogManager.log("live_sync", "loop_started initActive=$initActive initPending=$initPending")
                try {
                    PocketStore(applicationContext).use { store ->
                        val pendingNotif = PendingNotifications(applicationContext, store)
                        while (running.get() && !Thread.currentThread().isInterrupted) {
                            if (TaskNotifications.appInForeground || !PocketLiveSync.enabled(store)) {
                                break
                            }
                            runCatching { wakeLock?.acquire(15_000L) }
                            val tickDecision = try {
                                val sessionSummary = TaskNotifications.pollForLiveSync(
                                    context = applicationContext,
                                    store = store,
                                    lastKnownActiveCount = loopState.lastActiveCount,
                                    stillActive = { running.get() && !TaskNotifications.appInForeground }
                                )
                                var pendingCount = loopState.lastPendingCount
                                var pendingError = false
                                if (running.get() && !TaskNotifications.appInForeground) {
                                    runCatching {
                                        val ep = pendingEndpoint ?: PhonePendingTransport(applicationContext, store).connect().also {
                                            pendingEndpoint = it
                                        }
                                        val page = ep.page(null)
                                        val cards = page.rows.associateBy { it.interactionId }
                                        pendingCount = cards.size
                                        pendingNotif.reconcile(
                                            PendingInteractionsState(
                                                scopeId = ep.scopeId,
                                                data = PendingProjection(
                                                    feedId = page.feed,
                                                    seq = page.seq,
                                                    cards = cards
                                                ),
                                                access = ep.access,
                                                ready = true
                                            )
                                        )
                                    }.onFailure {
                                        pendingEndpoint = null
                                        pendingError = true
                                    }
                                }
                                val netErr = sessionSummary.networkError && pendingError
                                LiveSyncPolicy.evaluateTick(
                                    state = loopState,
                                    activeCount = sessionSummary.activeSessions,
                                    pendingCount = pendingCount,
                                    nowMs = System.currentTimeMillis(),
                                    networkError = netErr
                                )
                            } finally {
                                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                            }

                            when (tickDecision) {
                                is LiveSyncPolicy.TickDecision.Stop -> {
                                    AppLogManager.log("live_sync", "loop_stop reason=${tickDecision.reason}")
                                    TaskNotifications.reconcileJob(applicationContext, store)
                                    break
                                }
                                is LiveSyncPolicy.TickDecision.Continue -> {
                                    loopState = tickDecision.nextState
                                    updateNotificationIfChanged(
                                        tickDecision.activeCount,
                                        tickDecision.pendingCount,
                                        tickDecision.mode
                                    )
                                    try {
                                        Thread.sleep(tickDecision.nextDelayMs)
                                    } catch (_: InterruptedException) {
                                        break
                                    }
                                }
                            }
                        }
                    }
                } catch (err: Exception) {
                    AppLogManager.log("live_sync", "loop_error: ${err.javaClass.simpleName}: ${err.message}")
                } finally {
                    runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
                    shutdownService()
                }
            },
            "PocketLiveSyncWorker"
        )
        thread.isDaemon = true
        workerThread = thread
        thread.start()
    }

    private companion object {
        const val STATUS_CHANNEL_ID = "live_sync_status_v1"
        const val STATUS_NOTIF_ID = 4208
        const val REQ_OPEN = 42081
        const val REQ_STOP = 42082
    }
}
