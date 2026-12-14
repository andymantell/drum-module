package dev.drummodule.proto;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * The store's install recipes against a local HTTP server: download (with
 * resume and redirects), checksum, zip and tar.bz2 unpacking, top-folder
 * stripping, the manifest, and the Installed list honouring it.
 *
 * Set KITSTORE_REAL_DIR to a folder holding real catalogue archives (named as
 * in their URLs) to also run each matching catalogue entry end to end.
 */
public class KitInstallerTest {
    @Rule public TemporaryFolder tmp = new TemporaryFolder();

    private final Map<String, byte[]> files = new ConcurrentHashMap<>();
    private final Map<String, File> realFiles = new ConcurrentHashMap<>();
    private final AtomicInteger rangeRequests = new AtomicInteger();
    private volatile int truncateAt = -1; // simulate a dropped connection once

    private java.net.ServerSocket socket;
    private Thread serverThread;

    /** A minimal HTTP/1.0 server (the JDK's HttpServer isn't on the Android test classpath). */
    @Before
    public void start() throws IOException {
        KitInstaller.retryDelaysMs = new long[] { 10, 10 };
        socket = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        serverThread = new Thread(() -> {
            while (!socket.isClosed()) {
                try (java.net.Socket s = socket.accept()) {
                    serve(s);
                } catch (IOException ignored) {
                }
            }
        });
        serverThread.setDaemon(true);
        serverThread.start();
    }

    private void serve(java.net.Socket s) throws IOException {
        java.io.BufferedReader r = new java.io.BufferedReader(
                new java.io.InputStreamReader(s.getInputStream(), StandardCharsets.ISO_8859_1));
        String req = r.readLine();
        if (req == null) return;
        String path = req.split(" ")[1];
        String range = null, line;
        while ((line = r.readLine()) != null && !line.isEmpty()) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith("range:")) range = line.substring(6).trim();
        }
        OutputStream o = s.getOutputStream();
        if (path.startsWith("/redirect/")) {
            head(o, "302 Found", "Location: /" + path.substring("/redirect/".length()));
            return;
        }
        File real = realFiles.get(path);
        if (real != null) {
            long from = range == null ? 0 : Long.parseLong(range.substring("bytes=".length(), range.indexOf('-')));
            head(o, from > 0 ? "206 Partial Content" : "200 OK", "Content-Length: " + (real.length() - from));
            try (java.io.InputStream in = new java.io.FileInputStream(real)) {
                in.skip(from);
                byte[] buf = new byte[1 << 16];
                int n;
                while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
            }
            o.flush();
            return;
        }
        boolean chunked = path.startsWith("/chunked/");
        byte[] body = files.get(chunked ? path.substring("/chunked".length()) : path);
        if (body == null) {
            head(o, "404 Not Found", "Content-Length: 0");
            return;
        }
        int from = 0;
        if (range != null && !chunked) {
            rangeRequests.incrementAndGet();
            from = Integer.parseInt(range.substring("bytes=".length(), range.indexOf('-')));
            head(o, "206 Partial Content", "Content-Range: bytes " + from + "-" + (body.length - 1) + "/" + body.length
                    + "\r\nContent-Length: " + (body.length - from));
        } else if (chunked) {
            head(o, "200 OK", "Connection: close"); // no length: body ends when the socket closes
        } else {
            head(o, "200 OK", "Content-Length: " + body.length);
        }
        int end = body.length;
        if (truncateAt > 0 && from == 0) {
            end = truncateAt;
            truncateAt = -1;
        }
        o.write(body, from, end - from);
        o.flush();
    }

    private static void head(OutputStream o, String status, String headers) throws IOException {
        o.write(("HTTP/1.0 " + status + "\r\n" + headers + "\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
    }

    @After
    public void stop() throws IOException {
        socket.close();
    }

    private String url(String path) {
        return "http://127.0.0.1:" + socket.getLocalPort() + path;
    }

    // ------------------------------------------------------------------ tests

    @Test
    public void zipWithTopFolderInstallsAndListsOnlyManifestEntries() throws Exception {
        byte[] zip = zip("Kit_1/", "Kit_1/Kit One.sfz", "<region> sample=s/a.wav",
                "Kit_1/s/a.wav", "RIFF....", "Kit_1/Programs/helper.sfz", "// helper");
        files.put("/kit1.zip", zip);
        KitCatalog.Kit k = kit("t1", url("/redirect/kit1.zip"), KitCatalog.Format.ZIP, true, zip.length, sha(zip),
                new KitCatalog.Entry("Kit One.sfz", "Kit one"));
        File kits = tmp.newFolder("kits");
        File dest = new KitInstaller(kits).install(k, (s, d, t) -> {});

        assertEquals(new File(kits, "store-t1"), dest);
        assertTrue(new File(dest, "s/a.wav").isFile());
        assertTrue(KitInstaller.isInstalled(kits, k));
        assertFalse("download removed", KitInstaller.partFile(kits, k).exists());
        List<File> listed = KitImporter.findSfzFiles(kits);
        assertEquals(1, listed.size()); // helper.sfz is hidden
        assertEquals("Kit one", KitImporter.displayName(listed.get(0)));
    }

    @Test
    public void resumesAfterADroppedConnection() throws Exception {
        byte[] zip = zip("a.sfz", "x", "big.wav", new String(new byte[300_000], StandardCharsets.ISO_8859_1));
        files.put("/kit2.zip", zip);
        KitCatalog.Kit k = kit("t2", url("/kit2.zip"), KitCatalog.Format.ZIP, false, zip.length, sha(zip),
                new KitCatalog.Entry("a.sfz", "A"));
        File kits = tmp.newFolder("kits");
        truncateAt = zip.length / 2;
        // The dropped connection is retried on its own, resuming with a Range request.
        new KitInstaller(kits).install(k, (s, d, t) -> {});
        assertEquals(1, rangeRequests.get());
        assertTrue(KitInstaller.isInstalled(kits, k));
    }

    @Test
    public void givesUpAfterRepeatedDropsAndKeepsThePartFile() throws Exception {
        byte[] zip = zip("a.sfz", "x", "big.wav", new String(new byte[300_000], StandardCharsets.ISO_8859_1));
        KitCatalog.Kit k = kit("t2b", url("/gone.zip"), KitCatalog.Format.ZIP, false, zip.length, sha(zip),
                new KitCatalog.Entry("a.sfz", "A"));
        File kits = tmp.newFolder("kits");
        // Half the file is already here, but the server is down (nothing listens).
        File part = KitInstaller.partFile(kits, k);
        part.getParentFile().mkdirs();
        java.nio.file.Files.write(part.toPath(), java.util.Arrays.copyOf(zip, zip.length / 2));
        KitCatalog.Kit down = kit("t2b", "http://127.0.0.1:1/gone.zip", KitCatalog.Format.ZIP, false,
                zip.length, sha(zip), new KitCatalog.Entry("a.sfz", "A"));
        try {
            new KitInstaller(kits).install(down, (s, d, t) -> {});
            fail("expected the download to fail");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("resume"));
        }
        assertEquals(zip.length / 2, part.length());
    }

    @Test
    public void cancelStopsARetryingDownload() throws Exception {
        KitInstaller.retryDelaysMs = new long[] { 60_000 };
        KitCatalog.Kit down = kit("t2c", "http://127.0.0.1:1/gone.zip", KitCatalog.Format.ZIP, false,
                1000, null, new KitCatalog.Entry("a.sfz", "A"));
        File kits = tmp.newFolder("kits");
        KitInstaller inst = new KitInstaller(kits);
        new Thread(() -> {
            try {
                Thread.sleep(300);
            } catch (InterruptedException ignored) {
            }
            inst.cancel();
        }).start();
        long t0 = System.currentTimeMillis();
        try {
            inst.install(down, (s, d, t) -> {});
            fail("expected cancel");
        } catch (KitInstaller.CancelledException expected) {
        }
        assertTrue(System.currentTimeMillis() - t0 < 10_000);
    }

    @Test
    public void badChecksumIsRejectedAndDeleted() throws Exception {
        byte[] zip = zip("a.sfz", "x");
        files.put("/kit3.zip", zip);
        KitCatalog.Kit k = kit("t3", url("/kit3.zip"), KitCatalog.Format.ZIP, false, zip.length,
                "00" + sha(zip).substring(2), new KitCatalog.Entry("a.sfz", "A"));
        File kits = tmp.newFolder("kits");
        try {
            new KitInstaller(kits).install(k, (s, d, t) -> {});
            fail("expected checksum failure");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("checksum"));
        }
        assertFalse(KitInstaller.partFile(kits, k).exists());
        assertFalse(KitInstaller.isInstalled(kits, k));
    }

    @Test
    public void unknownSizeSnapshotZip() throws Exception {
        byte[] zip = zip("Repo-abc123/", "Repo-abc123/Stereo/Kit.sfz", "x", "Repo-abc123/Data/k.flac", "fLaC");
        files.put("/snap.zip", zip);
        KitCatalog.Kit k = kit("t4", url("/chunked/snap.zip"), KitCatalog.Format.ZIP, true, 0, null,
                new KitCatalog.Entry("Stereo/Kit.sfz", "Kit"));
        File kits = tmp.newFolder("kits");
        File dest = new KitInstaller(kits).install(k, (s, d, t) -> {});
        assertTrue(new File(dest, "Data/k.flac").isFile());
    }

    @Test
    public void tarBz2WithFilesAtRoot() throws Exception {
        byte[] tbz = tarBz2("ALL.sfz", "<region> sample=OH\\kick_1.wav", "OH/kick_1.wav", "RIFF");
        files.put("/sal.tar.bz2", tbz);
        KitCatalog.Kit k = kit("t5", url("/sal.tar.bz2"), KitCatalog.Format.TAR_BZ2, false, tbz.length, sha(tbz),
                new KitCatalog.Entry("ALL.sfz", "All"));
        File kits = tmp.newFolder("kits");
        File dest = new KitInstaller(kits).install(k, (s, d, t) -> {});
        assertTrue(new File(dest, "OH/kick_1.wav").isFile());
        assertEquals("All", KitImporter.displayName(new File(dest, "ALL.sfz")));
    }

    @Test
    public void missingEntryFailsClearly() throws Exception {
        byte[] zip = zip("other.sfz", "x");
        files.put("/kit6.zip", zip);
        KitCatalog.Kit k = kit("t6", url("/kit6.zip"), KitCatalog.Format.ZIP, false, zip.length, sha(zip),
                new KitCatalog.Entry("expected.sfz", "E"));
        File kits = tmp.newFolder("kits");
        try {
            new KitInstaller(kits).install(k, (s, d, t) -> {});
            fail("expected failure");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("expected.sfz"));
        }
        assertFalse(new File(kits, "store-t6").exists());
    }

    @Test
    public void editsMoveNotesAndFailLoudlyWhenTheTextIsMissing() throws Exception {
        byte[] zip = zip("Programs/kit.sfz", "#include \"keymap/keymap.sfz\"",
                "Programs/keymap/keymap.sfz", "#define $t14key 47\r\n#define $t15key 45\r\n");
        files.put("/ed.zip", zip);
        KitCatalog.Kit k = kit("t7", url("/ed.zip"), KitCatalog.Format.ZIP, false, zip.length, sha(zip),
                new KitCatalog.Entry("Programs/kit.sfz", "K")).withEdits(new String[][] {
                    { "Programs/keymap/keymap.sfz", "#define $t14key 47", "#define $t14key 48" } });
        File kits = tmp.newFolder("kits");
        File dest = new KitInstaller(kits).install(k, (s, d, t) -> {});
        assertEquals("#define $t14key 48\r\n#define $t15key 45\r\n",
                new String(java.nio.file.Files.readAllBytes(new File(dest, "Programs/keymap/keymap.sfz").toPath()),
                        StandardCharsets.ISO_8859_1));

        KitCatalog.Kit bad = kit("t8", url("/ed.zip"), KitCatalog.Format.ZIP, false, zip.length, sha(zip),
                new KitCatalog.Entry("Programs/kit.sfz", "K")).withEdits(new String[][] {
                    { "Programs/keymap/keymap.sfz", "#define $t99key 1", "x" } });
        try {
            new KitInstaller(kits).install(bad, (s, d, t) -> {});
            fail("expected failure");
        } catch (IOException expected) {
            assertTrue(expected.getMessage(), expected.getMessage().contains("t99key"));
        }
        assertFalse(KitInstaller.isInstalled(kits, bad));
    }

    @Test
    public void upgradesAKitInstalledByAnOlderBuild() throws Exception {
        File kits = tmp.newFolder("kits");
        // Big Rusty from PR 9: the e-kit program copy is missing, manifest lists old files.
        KitCatalog.Kit br = KitCatalog.byId("big-rusty");
        File dir = KitInstaller.installDir(kits, br);
        new File(dir, "Programs/ekit").mkdirs();
        java.nio.file.Files.write(new File(dir, "Programs/ekit/01-full.sfz").toPath(), "x".getBytes());
        java.nio.file.Files.write(new File(dir, KitInstaller.MANIFEST).toPath(),
                "id=big-rusty\ncount=1\nentry.0=Programs/01-full.sfz\nlabel.0=Big Rusty full\n".getBytes());
        // Swirly from PR 9: keyboard hi-hat values.
        KitCatalog.Kit sw = KitCatalog.byId("swirly");
        File sdir = KitInstaller.installDir(kits, sw);
        File keymap = new File(sdir, "Programs/keymaps/keymap_hi_hat.sfz");
        keymap.getParentFile().mkdirs();
        String original = "#define $HTIGHTLO 0\r\n#define $HTCLOSELO 0\r\n#define $HTLOOSELO 27\r\n#define $HTQTRLO 52\r\n"
                + "#define $HTHALFLO 78\r\n#define $HTOPENLO 103\r\n\r\n#define $HTIGHTHI 127\r\n#define $HTCLOSEHI 26\r\n"
                + "#define $HTLOOSEHI 51\r\n#define $HTQTRHI 77\r\n#define $HTHALFHI 102\r\n#define $HTOPENHI 127\r\n\r\n"
                + "//#define $HTCLOSELO 103\r\n//#define $HTOPENLO 0\r\n//#define $HTCLOSEHI 127\r\n//#define $HTOPENHI 26\r\n";
        java.nio.file.Files.write(keymap.toPath(), original.getBytes(StandardCharsets.ISO_8859_1));
        java.nio.file.Files.write(new File(sdir, KitInstaller.MANIFEST).toPath(),
                "id=swirly\ncount=1\nentry.0=Programs/Full_kit.sfz\nlabel.0=Swirly\n".getBytes());

        java.util.List<String> done = KitInstaller.upgradeInstalled(kits);
        assertEquals(java.util.Arrays.asList("Big Rusty Drums", "Swirly Drums"), done);
        assertTrue(new File(dir, "Programs/01-full-ekit.sfz").isFile());
        assertEquals(1, KitInstaller.listedCount(kits, br));
        String hats = new String(java.nio.file.Files.readAllBytes(keymap.toPath()), StandardCharsets.ISO_8859_1);
        assertTrue(hats, hats.contains("\n#define $HTCLOSELO 103\r\n"));
        assertTrue(hats, hats.contains("\n#define $HTOPENLO 0\r\n"));
        assertTrue(hats, hats.contains("\n#define $HTCLOSEHI 127\r\n"));
        assertTrue(hats, hats.contains("\n#define $HTOPENHI 26\r\n"));
        assertTrue(hats, hats.contains("//#define $HTCLOSELO 103")); // comment untouched
        assertTrue(KitInstaller.upgradeInstalled(kits).isEmpty()); // idempotent
    }

    @Test
    public void storeKitsTranslatePadNotesAndImportsDoNot() throws Exception {
        File kits = tmp.newFolder("kits");
        KitCatalog.Kit pearl = KitCatalog.byId("avl-black-pearl");
        File dir = KitInstaller.installDir(kits, pearl);
        dir.mkdirs();
        KitInstaller.writeManifest(pearl, dir);
        int[] m = KitInstaller.noteMapFor(new File(dir, "Black_Pearl_2023_repack.sfz"));
        assertEquals(45, m[48]); // tom 1 -> the rack tom, not the hi-hat swish on 48
        assertEquals(41, m[43]);
        assertEquals(36, m[36]);
        assertEquals(42, m[42]);

        int[] none = KitInstaller.noteMapFor(new File(tmp.newFolder("imported"), "kit.sfz"));
        for (int i = 0; i < 128; i++) assertEquals(i, none[i]);

        for (KitCatalog.Kit k : KitCatalog.KITS) {
            for (int[] p : k.notes) {
                assertEquals(k.id, 2, p.length);
                assertTrue(k.id, p[0] >= 0 && p[0] < 128 && p[1] >= 0 && p[1] < 128);
            }
        }
    }

    @Test(expected = IOException.class)
    public void refusesPathsThatEscape() throws Exception {
        KitInstaller.target(tmp.newFolder("d"), "../../etc/evil", null);
    }

    @Test
    public void catalogueIsWellFormed() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (KitCatalog.Kit k : KitCatalog.KITS) {
            assertTrue("duplicate id " + k.id, ids.add(k.id));
            assertTrue(k.url, k.url.startsWith("https://"));
            assertTrue(k.homepage, k.homepage.startsWith("https://"));
            assertFalse(k.id + " has no entries", k.entries.isEmpty());
            assertTrue(k.id + " needs a size", k.downloadBytes > 0 || k.installBytes > 0);
            if (k.sha256 != null) assertEquals(64, k.sha256.length());
            if (k.sha256 != null) assertTrue("checksummed downloads need an exact size", k.downloadBytes > 0);
        }
    }

    /** Optional: real archives from the catalogue, served locally. */
    @Test
    public void realArchivesIfAvailable() throws Exception {
        String dir = System.getenv("KITSTORE_REAL_DIR");
        if (dir == null) return;
        for (KitCatalog.Kit real : KitCatalog.KITS) {
            String name = real.url.substring(real.url.lastIndexOf('/') + 1);
            File f = new File(dir, name);
            if (!f.isFile()) continue;
            realFiles.put("/real/" + name, f);
            KitCatalog.Kit k = new KitCatalog.Kit(real.id, real.name, real.source, real.author, real.licence,
                    real.licenceUrl, real.homepage, real.desc, url("/real/" + name), real.format,
                    real.stripTopFolder, real.downloadBytes, real.installBytes, real.sha256, real.recipe,
                    real.entries.toArray(new KitCatalog.Entry[0])).withCopies(real.copies).withEdits(real.edits)
                    .withNotes(real.notes);
            String keep = System.getenv("KITSTORE_KEEP_DIR"); // keep installs, e.g. to load them in sfizz
            File kits = keep != null ? new File(keep) : tmp.newFolder("real-" + real.id);
            kits.mkdirs();
            long t0 = System.currentTimeMillis();
            new KitInstaller(kits).install(k, (s, d, t) -> {});
            List<File> listed = new java.util.ArrayList<>();
            String prefix = KitInstaller.installDir(kits, k).getPath() + File.separator;
            for (File s : KitImporter.findSfzFiles(kits)) if (s.getPath().startsWith(prefix)) listed.add(s);
            assertEquals(real.id, real.entries.size(), listed.size());
            System.out.println("real archive OK: " + real.id + " in " + (System.currentTimeMillis() - t0) + " ms -> " + listed);
            if (keep == null) KitInstaller.deleteTree(kits);
        }
    }

    @Test
    public void irCatalogueIsWellFormed() {
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (KitCatalog.Kit k : KitCatalog.KITS) ids.add(k.id);
        for (KitCatalog.Kit k : IrCatalog.PACKS) {
            assertTrue("duplicate id " + k.id, ids.add(k.id));
            assertTrue(k.url, k.url.startsWith("https://"));
            assertTrue(k.homepage, k.homepage.startsWith("https://"));
            assertFalse(k.id + " has no entries", k.entries.isEmpty());
            assertEquals(64, k.sha256.length());
            assertTrue(k.downloadBytes > 0);
            for (KitCatalog.Entry e : k.entries) {
                assertTrue(e.path, e.path.endsWith(".wav"));
                IrCatalog.Ir ir = IrCatalog.byId(k.id + "/" + e.path);
                assertTrue(e.path, ir != null && ir.entry == e);
            }
        }
        assertEquals(null, IrCatalog.byId("nope/x.wav"));
        assertEquals(null, IrCatalog.byId(null));
    }

    /** Optional: the real IR pack archives, served locally (IRSTORE_REAL_DIR/<pack id>.zip). */
    @Test
    public void realIrArchivesIfAvailable() throws Exception {
        String dir = System.getenv("IRSTORE_REAL_DIR");
        if (dir == null) return;
        for (KitCatalog.Kit real : IrCatalog.PACKS) {
            File f = new File(dir, real.id + ".zip");
            if (!f.isFile()) continue;
            realFiles.put("/real/" + f.getName(), f);
            KitCatalog.Kit k = new KitCatalog.Kit(real.id, real.name, real.source, real.author, real.licence,
                    real.licenceUrl, real.homepage, real.desc, url("/real/" + f.getName()), real.format,
                    real.stripTopFolder, real.downloadBytes, real.installBytes, real.sha256, real.recipe,
                    real.entries.toArray(new KitCatalog.Entry[0]));
            File irs = tmp.newFolder("irs-" + real.id);
            new KitInstaller(irs).install(k, (s, d, t) -> {});
            for (KitCatalog.Entry e : k.entries) {
                File w = new File(KitInstaller.installDir(irs, k), e.path);
                assertTrue("missing " + e.path, w.isFile());
                byte[] head = new byte[12];
                try (java.io.InputStream in = new java.io.FileInputStream(w)) {
                    assertEquals(12, in.read(head));
                }
                assertEquals("RIFF", new String(head, 0, 4, "US-ASCII"));
                assertEquals("WAVE", new String(head, 8, 4, "US-ASCII"));
            }
            System.out.println("real IR pack OK: " + real.id + " (" + k.entries.size() + " IRs)");
        }
    }

    // ------------------------------------------------------------------ helpers

    private static KitCatalog.Kit kit(String id, String url, KitCatalog.Format f, boolean strip, long bytes,
            String sha, KitCatalog.Entry... entries) {
        return new KitCatalog.Kit(id, "Test " + id, "test", "me", "CC0", "https://x", "https://x", "d", url, f,
                strip, bytes, 1 << 20, sha, "r", entries);
    }

    private static byte[] zip(String... nameThenContent) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bo)) {
            for (int i = 0; i < nameThenContent.length; ) {
                String n = nameThenContent[i++];
                z.putNextEntry(new ZipEntry(n));
                if (!n.endsWith("/")) z.write(nameThenContent[i++].getBytes(StandardCharsets.ISO_8859_1));
                z.closeEntry();
            }
        }
        return bo.toByteArray();
    }

    private static byte[] tarBz2(String... nameThenContent) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        try (TarArchiveOutputStream t = new TarArchiveOutputStream(new BZip2CompressorOutputStream(bo))) {
            for (int i = 0; i < nameThenContent.length; i += 2) {
                byte[] b = nameThenContent[i + 1].getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry e = new TarArchiveEntry(nameThenContent[i]);
                e.setSize(b.length);
                t.putArchiveEntry(e);
                t.write(b);
                t.closeArchiveEntry();
            }
        }
        return bo.toByteArray();
    }

    private static String sha(byte[] b) throws Exception {
        StringBuilder s = new StringBuilder();
        for (byte x : MessageDigest.getInstance("SHA-256").digest(b)) s.append(String.format("%02x", x));
        return s.toString();
    }
}
