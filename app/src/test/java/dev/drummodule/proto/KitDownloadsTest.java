package dev.drummodule.proto;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobScheduler;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/** Store downloads that outlive the store screen, run side by side, and show again on return. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 35)
public class KitDownloadsTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    @After
    public void cleanUp() {
        for (KitDownloads.Task t : KitDownloads.all()) {
            t.userCancelled = true;
            KitDownloads.clear(t.dir, t.kit);
        }
    }

    @Test
    public void downloadsAreUserInitiatedJobsAndRunSideBySide() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        File kits = tmp.newFolder("kits");
        KitCatalog.Kit one = KitCatalog.KITS.get(0), two = KitCatalog.KITS.get(1);
        KitDownloads.Task t1 = KitDownloads.start(a, one, kits, KitDownloads.Shelf.KITS);
        KitDownloads.Task t2 = KitDownloads.start(a, two, kits, KitDownloads.Shelf.KITS);
        assertTrue(t1.viaJob && t2.viaJob);
        assertTrue(KitDownloads.isActive(kits, one) && KitDownloads.isActive(kits, two));

        List<JobInfo> jobs = a.getSystemService(JobScheduler.class).getAllPendingJobs();
        assertEquals(2, jobs.size());
        for (JobInfo j : jobs) {
            assertTrue(j.isUserInitiated());
            assertNotNull(j.getRequiredNetwork());
        }
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JobInfo j : jobs) ids.add(j.getExtras().getString("kit"));
        assertEquals(new java.util.HashSet<>(java.util.Arrays.asList(one.id, two.id)), ids);

        // Starting one that's already going doesn't add a second job.
        KitDownloads.start(a, one, kits, KitDownloads.Shelf.KITS);
        assertEquals(2, a.getSystemService(JobScheduler.class).getAllPendingJobs().size());

        KitDownloads.cancel(a, t1);
        assertEquals(KitDownloads.State.CANCELLED, t1.state);
        assertEquals(1, a.getSystemService(JobScheduler.class).getAllPendingJobs().size());
    }

    @Test
    public void storeScreenShowsADownloadThatKeptGoingWhileItWasAway() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        File kits = tmp.newFolder("kits");
        KitCatalog.Kit kit = KitCatalog.KITS.get(0);
        KitDownloads.Task t = KitDownloads.start(a, kit, kits, KitDownloads.Shelf.KITS);

        // Progress made while the app was in the background...
        t.state = KitDownloads.State.RUNNING;
        t.stage = KitInstaller.Stage.DOWNLOADING;
        t.total = 1000;
        t.done = 500;

        // ...shows on a store screen built afterwards (as after the app was recreated).
        KitStorePanel panel = new KitStorePanel(a, host(kits));
        View v = panel.view();
        ShadowLooper.idleMainLooper();
        assertTrue(texts(v).contains("Downloading 50%"));
        assertTrue(texts(v).contains("Cancel"));
        panel.shutdown();
    }

    @Test
    public void runInstallsAndTellsListeners() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        byte[] zip = zip("a.sfz", "<region> sample=a.wav", "a.wav", "RIFF");
        try (java.net.ServerSocket server = serve(zip)) {
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/k.zip";
            KitCatalog.Kit k = new KitCatalog.Kit("dl-test", "Test kit", "test", "me", "CC0", "https://x",
                    "https://x", "d", url, KitCatalog.Format.ZIP, false, zip.length, 1 << 20, null, "r",
                    new KitCatalog.Entry("a.sfz", "A"));
            File kits = tmp.newFolder("kits");
            List<KitDownloads.State> seen = new ArrayList<>();
            KitDownloads.Listener l = t -> seen.add(t.state);
            KitDownloads.addListener(l);
            KitDownloads.Task t = new KitDownloads.Task(k, kits, KitDownloads.Shelf.KITS);
            KitDownloads.run(a, t);
            ShadowLooper.idleMainLooper();
            KitDownloads.removeListener(l);
            assertEquals(KitDownloads.State.DONE, t.state);
            assertTrue(KitInstaller.isInstalled(kits, k));
            assertEquals(KitDownloads.State.DONE, seen.get(seen.size() - 1));
            assertTrue("progress updates reach the screen", seen.size() >= 2);
        }
    }

    @Test
    public void aPausedJobWaitsInsteadOfFailing() throws Exception {
        Activity a = Robolectric.buildActivity(Activity.class).setup().get();
        KitInstaller.retryDelaysMs = new long[] { 60_000 };
        try {
            KitCatalog.Kit k = new KitCatalog.Kit("dl-pause", "Test kit", "test", "me", "CC0", "https://x",
                    "https://x", "d", "http://127.0.0.1:1/k.zip", KitCatalog.Format.ZIP, false, 1000, 1 << 20,
                    null, "r", new KitCatalog.Entry("a.sfz", "A"));
            KitDownloads.Task t = new KitDownloads.Task(k, tmp.newFolder("kits"), KitDownloads.Shelf.KITS);
            Thread pauser = new Thread(() -> {
                while (t.installer == null) Thread.yield();
                KitDownloads.pause(t, "Waiting for a network");
            });
            pauser.start();
            KitDownloads.run(a, t);
            pauser.join();
            assertEquals(KitDownloads.State.WAITING, t.state);
            assertEquals("Waiting for a network", t.stageText());
            assertFalse(t.userCancelled);
        } finally {
            KitInstaller.retryDelaysMs = new long[] { 2000, 5000, 10000, 20000, 30000 };
        }
    }

    // ------------------------------------------------------------------ helpers

    private static KitStorePanel.Host host(File kits) {
        return new KitStorePanel.Host() {
            @Override public File kitsDir() { return kits; }
            @Override public String loadedKitPath() { return null; }
            @Override public void kitsChanged() {}
            @Override public void loadAndPlay(File sfz) {}
            @Override public void status(String message) {}
        };
    }

    private static List<String> texts(View v) {
        List<String> out = new ArrayList<>();
        if (v instanceof TextView && v.getVisibility() == View.VISIBLE && isShown(v)) {
            out.add(((TextView) v).getText().toString());
        }
        if (v instanceof ViewGroup && v.getVisibility() == View.VISIBLE) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) out.addAll(texts(g.getChildAt(i)));
        }
        return out;
    }

    private static boolean isShown(View v) {
        for (View p = v; p != null; p = p.getParent() instanceof View ? (View) p.getParent() : null) {
            if (p.getVisibility() != View.VISIBLE) return false;
        }
        return true;
    }

    /** Serves body to every request until closed. */
    private static java.net.ServerSocket serve(byte[] body) throws IOException {
        java.net.ServerSocket s = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread th = new Thread(() -> {
            while (!s.isClosed()) {
                try (java.net.Socket c = s.accept()) {
                    java.io.BufferedReader r = new java.io.BufferedReader(
                            new java.io.InputStreamReader(c.getInputStream(), StandardCharsets.ISO_8859_1));
                    String line;
                    while ((line = r.readLine()) != null && !line.isEmpty()) { /* headers */ }
                    OutputStream o = c.getOutputStream();
                    o.write(("HTTP/1.0 200 OK\r\nContent-Length: " + body.length + "\r\n\r\n")
                            .getBytes(StandardCharsets.ISO_8859_1));
                    o.write(body);
                    o.flush();
                } catch (IOException ignored) {
                }
            }
        });
        th.setDaemon(true);
        th.start();
        return s;
    }

    private static byte[] zip(String... nameThenContent) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            for (int i = 0; i < nameThenContent.length; i += 2) {
                z.putNextEntry(new ZipEntry(nameThenContent[i]));
                z.write(nameThenContent[i + 1].getBytes(StandardCharsets.ISO_8859_1));
                z.closeEntry();
            }
        }
        return bo.toByteArray();
    }
}
