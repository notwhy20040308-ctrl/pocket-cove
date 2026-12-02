package com.lumi.agentpocket

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * OS-scheduled background check for GET /api/app/updates/current.
 * Persists any newer verified release manifest into PocketStore so the app can surface it immediately on resume.
 */
class AppUpdateCheckJob : JobService() {
    private val stopped = AtomicBoolean(false)

    override fun onStartJob(params: JobParameters): Boolean {
        stopped.set(false)
        val ctx = applicationContext
        EXECUTOR.execute {
            try {
                if (stopped.get()) return@execute
                PocketStore(ctx).use { store ->
                    val channel = ReleaseChannel.load(store)
                    val (_, curVc, signer) = AppUpdater.currentAppInfo(ctx)
                    val res = PocketHttp.request(ctx, store, "GET", ReleaseChannel.updatesCurrentPath(channel), null)
                    if (stopped.get()) return@use
                    val manifest = AppUpdater.parseManifest(res)
                    val eval = AppUpdater.evaluateRelease(manifest, ctx.packageName, curVc, signer, expectedChannel = channel.wire)
                    val manifestKey = ReleaseChannel.storeKey("cached_app_update_manifest", channel)
                    if (eval.verdict == AppUpdater.CheckVerdict.UPDATE_AVAILABLE) {
                        val rel = eval.release!!
                        val devVerified = !channel.isDev || UpdateDelta.offer(ctx, res, rel, curVc) != null
                        if (devVerified && !stopped.get()) {
                            store.put(manifestKey, res.toString())
                        }
                    } else if (eval.verdict == AppUpdater.CheckVerdict.UP_TO_DATE && !stopped.get()) {
                        store.put(manifestKey, "")
                    }
                }
            } catch (_: Exception) {
            } finally {
                jobFinished(params, false)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        stopped.set(true)
        return false
    }

    companion object {
        private const val JOB_ID = 4202
        private const val PERIOD_MS = 6L * 60L * 60L * 1000L
        private val EXECUTOR = Executors.newSingleThreadExecutor()

        fun schedule(context: Context) {
            val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler ?: return
            val info = JobInfo.Builder(JOB_ID, ComponentName(context, AppUpdateCheckJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build()
            runCatching { scheduler.schedule(info) }
        }
    }
}
