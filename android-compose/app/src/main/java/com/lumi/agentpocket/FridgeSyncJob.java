package com.lumi.agentpocket;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

public final class FridgeSyncJob extends JobService {
    static void schedule(Context c) {
        JobScheduler jobs = (JobScheduler) c.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (jobs == null) return;
        jobs.schedule(new JobInfo.Builder(8899, new ComponentName(c, FridgeSyncJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setBackoffCriteria(30000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                .setPersisted(true)
                .build());
    }

    @Override
    public boolean onStartJob(JobParameters p) {
        new Thread(() -> {
            boolean retry = false;
            try {
                FridgeSyncClient.syncFridge(this);
            } catch (Exception e) {
                retry = true;
            }
            jobFinished(p, retry);
        }, "pocket-fridge-sync").start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters p) {
        return true;
    }
}
