package dev.drummodule.proto;

import android.annotation.TargetApi;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.PersistableBundle;

import java.io.File;

/**
 * Runs one store download as a user-initiated data transfer job (Android 14+),
 * which is what Android provides for large downloads the user asked for: it
 * keeps going with the app in the background and has its own notification.
 * See KitDownloads for the shared state the store screens read.
 */
@TargetApi(34)
public final class KitDownloadJob extends JobService {
    private static final String EXTRA_KIT = "kit", EXTRA_DIR = "dir", EXTRA_SHELF = "shelf";

    /** Schedules the job; false if Android refused (the caller then runs it in the app). */
    static boolean schedule(Context ctx, KitDownloads.Task t) {
        try {
            JobScheduler js = ctx.getSystemService(JobScheduler.class);
            PersistableBundle extras = new PersistableBundle();
            extras.putString(EXTRA_KIT, t.kit.id);
            extras.putString(EXTRA_DIR, t.dir.getAbsolutePath());
            extras.putString(EXTRA_SHELF, t.shelf.name());
            File part = KitInstaller.partFile(t.dir, t.kit);
            long have = part.isFile() ? part.length() : 0;
            long bytes = Math.max(1, Math.max(t.kit.downloadBytes, t.kit.installBytes) - have);
            JobInfo job = new JobInfo.Builder(KitDownloads.notificationId(t),
                    new ComponentName(ctx, KitDownloadJob.class))
                    .setUserInitiated(true)
                    .setRequiredNetwork(new NetworkRequest.Builder()
                            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                            .build())
                    .setEstimatedNetworkBytes(bytes, 1024)
                    .setExtras(extras)
                    .build();
            return js.schedule(job) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException e) {
            return false;
        }
    }

    static void cancel(Context ctx, KitDownloads.Task t) {
        try {
            ctx.getSystemService(JobScheduler.class).cancel(KitDownloads.notificationId(t));
        } catch (RuntimeException ignored) {
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        PersistableBundle x = params.getExtras();
        KitDownloads.Task t = KitDownloads.forJob(x.getString(EXTRA_KIT), x.getString(EXTRA_DIR),
                x.getString(EXTRA_SHELF));
        if (t == null || t.userCancelled) return false;
        t.state = KitDownloads.State.WAITING;
        t.waiting = null;
        KitDownloads.notificationManager(this); // creates the channel (the app may have just started)
        setNotification(params, KitDownloads.notificationId(t),
                KitDownloads.progressNotification(this, t), JOB_END_NOTIFICATION_POLICY_DETACH);
        new Thread(() -> {
            KitDownloads.run(this, t);
            if (t.state == KitDownloads.State.WAITING) return; // onStopJob asked to run it again later
            KitDownloads.postFinalNotification(this, t);
            jobFinished(params, false);
        }, "kit-download-" + t.kit.id).start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        PersistableBundle x = params.getExtras();
        KitDownloads.Task t = KitDownloads.forJob(x.getString(EXTRA_KIT), x.getString(EXTRA_DIR),
                x.getString(EXTRA_SHELF));
        if (t == null) return false;
        if (t.userCancelled) return false;
        String why = params.getStopReason() == JobParameters.STOP_REASON_CONSTRAINT_CONNECTIVITY
                ? "Waiting for a network" : "Paused · resumes by itself";
        KitDownloads.pause(t, why);
        return true; // Android runs it again later; the download resumes from its .part file
    }
}
