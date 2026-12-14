package dev.drummodule.proto;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Every store download in the app (kits and reverb spaces), shared by the
 * store screens so that they can come and go while downloads carry on.
 *
 * Downloads run side by side. On Android 14 and later each one is a
 * user-initiated data transfer job (KitDownloadJob): Android keeps it running
 * with the app in the background, shows its progress in a notification, and if
 * it has to pause it (no network, say) it starts it again later, resuming from
 * the .part file. Older Android versions run it on a thread in the app, which
 * the app's foreground service keeps alive.
 *
 * The screens read the state here when they are shown and listen for changes,
 * so progress picks up where it is after the app returns to the front.
 */
final class KitDownloads {
    /** Which catalogue a download comes from. */
    enum Shelf { KITS, SPACES }

    enum State { WAITING, RUNNING, DONE, FAILED, CANCELLED }

    static final class Task {
        final KitCatalog.Kit kit;
        final File dir;
        final Shelf shelf;
        volatile State state = State.WAITING;
        volatile KitInstaller.Stage stage = KitInstaller.Stage.DOWNLOADING;
        volatile long done, total;
        volatile String error;
        /** Why a waiting download isn't moving, or null. */
        volatile String waiting;
        volatile boolean userCancelled;
        volatile boolean viaJob;
        volatile KitInstaller installer;
        long lastUiPost, lastNotify;

        Task(KitCatalog.Kit kit, File dir, Shelf shelf) {
            this.kit = kit;
            this.dir = dir;
            this.shelf = shelf;
        }

        boolean active() {
            return state == State.WAITING || state == State.RUNNING;
        }

        String key() {
            return KitDownloads.key(dir, kit);
        }

        /** "Downloading 42%" and so on, for the store card and the notification. */
        String stageText() {
            if (state == State.WAITING) return waiting != null ? waiting : "Starting…";
            float f = total > 0 ? (float) done / total : 0f;
            switch (stage) {
                case DOWNLOADING:
                    return total > 0 ? String.format(Locale.ROOT, "Downloading %d%%", Math.round(f * 100))
                            : "Downloading " + KitStorePanel.mb(done);
                case VERIFYING:
                    return String.format(Locale.ROOT, "Checking %d%%", Math.round(f * 100));
                case UNPACKING:
                    return String.format(Locale.ROOT, "Installing %d%%", Math.round(f * 100));
                default:
                    return "Done";
            }
        }

        /** 0..1 for the meter. */
        float fraction() {
            if (state == State.WAITING) return total > 0 ? (float) done / total : 0f;
            if (stage == KitInstaller.Stage.DONE) return 1f;
            if (total <= 0) return 0.05f;
            return Math.min(1f, (float) done / total);
        }
    }

    interface Listener {
        /** Called on the main thread whenever a task's progress or state changes. */
        void changed(Task t);
    }

    static final String CHANNEL_ID = "downloads";

    private static final Map<String, Task> tasks = new ConcurrentHashMap<>();
    private static final List<Listener> listeners = new CopyOnWriteArrayList<>();
    private static final Handler ui = new Handler(Looper.getMainLooper());
    private static final ExecutorService pool = Executors.newCachedThreadPool();

    private KitDownloads() {}

    static String key(File dir, KitCatalog.Kit kit) {
        return dir.getAbsolutePath() + "|" + kit.id;
    }

    static void addListener(Listener l) {
        listeners.add(l);
    }

    static void removeListener(Listener l) {
        listeners.remove(l);
    }

    /** The latest task for this kit (running, or how the last one ended), or null. */
    static Task get(File dir, KitCatalog.Kit kit) {
        return dir == null ? null : tasks.get(key(dir, kit));
    }

    static boolean isActive(File dir, KitCatalog.Kit kit) {
        Task t = get(dir, kit);
        return t != null && t.active();
    }

    /** Forgets how a finished download ended (so its card stops showing the error). */
    static void clear(File dir, KitCatalog.Kit kit) {
        Task t = get(dir, kit);
        if (t != null && !t.active()) tasks.remove(t.key());
    }

    /** Space the running downloads still need, so two big kits don't both start on a nearly full phone. */
    static long reservedBytes(File dir, KitCatalog.Kit except) {
        long sum = 0;
        for (Task t : tasks.values()) {
            if (!t.active() || t.kit == except || !t.dir.equals(dir)) continue;
            File part = KitInstaller.partFile(t.dir, t.kit);
            long have = part.isFile() ? part.length() : 0;
            sum += Math.max(0, Math.max(t.kit.downloadBytes, t.kit.installBytes) - have) + t.kit.installBytes;
        }
        return sum;
    }

    /** Starts (or resumes) a download. Must be called while the app is in front. */
    static Task start(Context ctx, KitCatalog.Kit kit, File dir, Shelf shelf) {
        Task old = get(dir, kit);
        if (old != null && old.active()) return old;
        Task t = new Task(kit, dir, shelf);
        File part = KitInstaller.partFile(dir, kit);
        t.done = part.isFile() ? part.length() : 0;
        t.total = kit.downloadBytes;
        tasks.put(t.key(), t);
        changed(t, true);
        Context app = ctx.getApplicationContext();
        if (Build.VERSION.SDK_INT >= 34 && KitDownloadJob.schedule(app, t)) {
            t.viaJob = true;
        } else {
            pool.execute(() -> {
                run(app, t);
                postFinalNotification(app, t);
            });
        }
        return t;
    }

    /** Stops a download; what it has fetched so far is kept for Resume. */
    static void cancel(Context ctx, Task t) {
        t.userCancelled = true;
        KitInstaller inst = t.installer;
        if (inst != null) inst.cancel();
        if (t.viaJob && Build.VERSION.SDK_INT >= 34) KitDownloadJob.cancel(ctx.getApplicationContext(), t);
        if (inst == null && t.active()) {
            // Not running right now (waiting for the job to start): end it here.
            t.state = State.CANCELLED;
            changed(t, true);
            notificationManager(ctx).cancel(notificationId(t));
        }
    }

    /**
     * Finds the task a job was scheduled for. After Android restarted the app
     * to run the job, there is none in memory, so it is made again.
     */
    static Task forJob(String kitId, String dirPath, String shelfName) {
        if (kitId == null || dirPath == null || shelfName == null) return null;
        Shelf shelf;
        try {
            shelf = Shelf.valueOf(shelfName);
        } catch (IllegalArgumentException e) {
            return null;
        }
        KitCatalog.Kit kit = shelf == Shelf.SPACES ? IrCatalog.packById(kitId) : KitCatalog.byId(kitId);
        if (kit == null) return null;
        File dir = new File(dirPath);
        Task t = tasks.get(key(dir, kit));
        if (t != null && (t.active() || t.state == State.CANCELLED)) return t;
        t = new Task(kit, dir, shelf);
        t.viaJob = true;
        tasks.put(t.key(), t);
        return t;
    }

    /**
     * Runs the install on the calling thread, updating the task and its
     * notification as it goes. Returns when it finishes, fails or is stopped.
     */
    static void run(Context ctx, Task t) {
        KitInstaller inst = new KitInstaller(t.dir);
        synchronized (t) {
            if (t.userCancelled) {
                t.state = State.CANCELLED;
                changed(t, true);
                return;
            }
            t.waiting = null; // pause() sets it again if Android stops the job
            t.error = null;
            t.state = State.RUNNING;
            t.installer = inst;
        }
        changed(t, true);
        notifyProgress(ctx, t, true);
        try {
            inst.install(t.kit, (stage, done, total) -> {
                boolean newStage = stage != t.stage;
                t.stage = stage;
                t.done = done;
                t.total = total;
                changed(t, newStage);
                notifyProgress(ctx, t, newStage);
            });
            t.state = State.DONE;
        } catch (KitInstaller.CancelledException e) {
            if (t.userCancelled) {
                t.state = State.CANCELLED;
            } else {
                // Android paused the job (lost network, say); it runs again later.
                t.state = State.WAITING;
                if (t.waiting == null) t.waiting = "Paused · resumes by itself";
            }
        } catch (Exception e) {
            t.state = State.FAILED;
            t.error = e.getMessage() != null ? e.getMessage() : e.toString();
        } finally {
            t.installer = null;
        }
        changed(t, true);
    }

    /** Android stopped the job: stop the installer without counting it as the user's cancel. */
    static void pause(Task t, String why) {
        t.waiting = why;
        KitInstaller inst = t.installer;
        if (inst != null) inst.cancel();
    }

    // ------------------------------------------------------------------ listeners

    private static void changed(Task t, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && now - t.lastUiPost < 100) return;
        t.lastUiPost = now;
        ui.post(() -> {
            for (Listener l : listeners) l.changed(t);
        });
    }

    /** Snapshot of all tasks, for tests and diagnostics. */
    static List<Task> all() {
        return new ArrayList<>(tasks.values());
    }

    // ------------------------------------------------------------------ notifications

    static NotificationManager notificationManager(Context ctx) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL_ID, "Downloads",
                NotificationManager.IMPORTANCE_LOW));
        return nm;
    }

    static int notificationId(Task t) {
        // DrumService uses 1. Stable per kit so a job and its updates share one.
        return 1000 + ((t.shelf.ordinal() * 31 + t.kit.id.hashCode()) & 0xFFFFF);
    }

    static Notification progressNotification(Context ctx, Task t) {
        Notification.Builder b = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(t.kit.name)
                .setContentText(t.stageText())
                .setContentIntent(openApp(ctx))
                .setOnlyAlertOnce(true)
                .setOngoing(true);
        boolean known = t.state == State.RUNNING && t.total > 0;
        b.setProgress(1000, known ? Math.round(t.fraction() * 1000) : 0, !known);
        return b.build();
    }

    private static void notifyProgress(Context ctx, Task t, boolean force) {
        long now = SystemClock.uptimeMillis();
        if (!force && now - t.lastNotify < 1000) return;
        t.lastNotify = now;
        try {
            notificationManager(ctx).notify(notificationId(t), progressNotification(ctx, t));
        } catch (RuntimeException ignored) {
            // Notifications turned off: the download carries on regardless.
        }
    }

    /** Replaces the progress notification with how it ended (or removes it). */
    static void postFinalNotification(Context ctx, Task t) {
        NotificationManager nm = notificationManager(ctx);
        int id = notificationId(t);
        if (t.state == State.CANCELLED || t.state == State.WAITING) {
            if (t.state == State.CANCELLED) nm.cancel(id);
            return;
        }
        String noun = t.shelf == Shelf.SPACES ? "spaces" : "kit";
        Notification n = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(t.state == State.DONE ? android.R.drawable.stat_sys_download_done
                        : android.R.drawable.stat_notify_error)
                .setContentTitle(t.kit.name)
                .setContentText(t.state == State.DONE ? "Installed. Open the app to use the " + noun + "."
                        : "Download failed: " + t.error)
                .setContentIntent(openApp(ctx))
                .setAutoCancel(true)
                .build();
        try {
            nm.notify(id, n);
        } catch (RuntimeException ignored) {
        }
    }

    private static PendingIntent openApp(Context ctx) {
        return PendingIntent.getActivity(ctx, 0,
                new Intent(ctx, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE);
    }
}
