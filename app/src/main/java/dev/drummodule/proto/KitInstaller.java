package dev.drummodule.proto;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Enumeration;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Runs one catalogue kit's install recipe: download (resumable), verify,
 * unpack into the kits folder, and write a small manifest naming the playable
 * .sfz files. Plain Java (no Android classes) so it can be unit tested.
 *
 * Layout under kitsDir:
 *   .store/&lt;id&gt;.part     the download in progress (kept on cancel, resumed later)
 *   .store/&lt;id&gt;.unpack/  unpacking happens here, then it is renamed into place
 *   store-&lt;id&gt;/          the installed kit, with MANIFEST inside
 */
final class KitInstaller {
    static final String MANIFEST = ".kitstore";

    enum Stage { DOWNLOADING, VERIFYING, UNPACKING, DONE }

    interface Listener {
        /** done/total in bytes; total is 0 when unknown. */
        void onProgress(Stage stage, long done, long total);
    }

    /** The user stopped the install (not a network timeout). */
    static final class CancelledException extends IOException {
        CancelledException() {
            super("Cancelled");
        }
    }

    private final File kitsDir;
    private final AtomicBoolean cancelled = new AtomicBoolean();

    KitInstaller(File kitsDir) {
        this.kitsDir = kitsDir;
    }

    void cancel() {
        cancelled.set(true);
    }

    static File installDir(File kitsDir, KitCatalog.Kit kit) {
        return new File(kitsDir, kit.folder());
    }

    static boolean isInstalled(File kitsDir, KitCatalog.Kit kit) {
        return new File(installDir(kitsDir, kit), MANIFEST).isFile();
    }

    static File partFile(File kitsDir, KitCatalog.Kit kit) {
        return new File(new File(kitsDir, ".store"), kit.id + ".part");
    }

    /** Bytes still free where kits live, minus what this kit needs (negative = not enough). */
    static long spareBytes(File kitsDir, KitCatalog.Kit kit) {
        File part = partFile(kitsDir, kit);
        long have = part.isFile() ? part.length() : 0;
        long download = Math.max(kit.downloadBytes, kit.installBytes) - have;
        long margin = 200L << 20;
        return kitsDir.getUsableSpace() - download - kit.installBytes - margin;
    }

    /** Runs the whole recipe. Throws CancelledException when cancelled. */
    File install(KitCatalog.Kit kit, Listener l) throws IOException {
        File work = new File(kitsDir, ".store");
        if (!work.isDirectory() && !work.mkdirs()) throw new IOException("Could not create " + work);
        File part = partFile(kitsDir, kit);
        download(kit, part, l);
        verify(kit, part, l);

        File unpack = new File(work, kit.id + ".unpack");
        deleteTree(unpack);
        if (!unpack.mkdirs()) throw new IOException("Could not create " + unpack);
        if (kit.format == KitCatalog.Format.ZIP) unzip(part, unpack, kit.stripTopFolder, l);
        else untarBz2(part, unpack, kit.stripTopFolder, l);

        for (String[] c : kit.copies) {
            File from = target(unpack, c[0], null), to = target(unpack, c[1], null);
            if (from == null || to == null || !from.isFile()) continue; // reported as missing below
            java.nio.file.Files.copy(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }

        for (String[] e : kit.edits) applyEdit(unpack, e[0], e[1], e[2]);

        StringBuilder missing = new StringBuilder();
        for (KitCatalog.Entry e : kit.entries) {
            if (!new File(unpack, e.path).isFile()) missing.append(missing.length() > 0 ? ", " : "").append(e.path);
        }
        if (missing.length() > 0) {
            deleteTree(unpack);
            throw new IOException("The download doesn't contain the expected kit file(s): " + missing
                    + ". The source may have changed; the store entry needs updating.");
        }
        writeManifest(kit, unpack);

        File dest = installDir(kitsDir, kit);
        deleteTree(dest);
        if (!unpack.renameTo(dest)) throw new IOException("Could not move the kit into " + dest);
        if (!part.delete()) part.deleteOnExit();
        l.onProgress(Stage.DONE, 1, 1);
        return dest;
    }

    /** Removes an installed kit and any half-finished download of it. */
    static void uninstall(File kitsDir, KitCatalog.Kit kit) {
        deleteTree(installDir(kitsDir, kit));
        deleteTree(new File(new File(kitsDir, ".store"), kit.id + ".unpack"));
        //noinspection ResultOfMethodCallIgnored
        partFile(kitsDir, kit).delete();
    }

    // ------------------------------------------------------------------ download

    /**
     * Pauses between automatic retries of a dropped download. A phone that
     * loses signal, changes network, or comes back from the background often
     * leaves the connection dead; the download resumes from the .part file on
     * its own instead of stalling or asking for a tap. Tests shorten these.
     */
    static long[] retryDelaysMs = { 2000, 5000, 10000, 20000, 30000 };

    /** A network failure worth retrying (as opposed to HTTP 404 or a bad file). */
    static final class RetryableException extends IOException {
        RetryableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private void download(KitCatalog.Kit kit, File part, Listener l) throws IOException {
        for (int attempt = 0; ; attempt++) {
            try {
                downloadOnce(kit, part, l);
                return;
            } catch (RetryableException e) {
                // On-the-fly snapshot zips restart from zero, so retrying them
                // repeatedly would waste data; leave that to the user.
                if (kit.downloadBytes == 0 || attempt >= retryDelaysMs.length) throw e;
                long until = System.currentTimeMillis() + retryDelaysMs[attempt];
                while (System.currentTimeMillis() < until) {
                    if (cancelled.get()) throw new CancelledException();
                    try {
                        Thread.sleep(100);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        throw new CancelledException();
                    }
                }
            }
        }
    }

    private void downloadOnce(KitCatalog.Kit kit, File part, Listener l) throws IOException {
        if (cancelled.get()) throw new CancelledException();
        long have = part.isFile() ? part.length() : 0;
        if (kit.downloadBytes > 0 && have == kit.downloadBytes) return; // finished earlier
        if (kit.downloadBytes > 0 && have > kit.downloadBytes) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            have = 0;
        }
        // GitHub snapshot zips are generated on the fly and can't be resumed.
        if (kit.downloadBytes == 0 && have > 0) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            have = 0;
        }

        HttpURLConnection c;
        int code;
        try {
            c = open(kit.url, have);
            code = c.getResponseCode();
        } catch (IOException e) {
            if (cancelled.get()) throw new CancelledException();
            throw new RetryableException("Couldn't reach " + hostOf(kit.url) + " (" + e.getMessage()
                    + "). Tap again to resume.", e);
        }
        try {
            boolean append;
            if (code == HttpURLConnection.HTTP_PARTIAL && have > 0) {
                append = true;
            } else if (code == HttpURLConnection.HTTP_OK) {
                append = false;
                have = 0;
            } else if (code == 416 && kit.downloadBytes > 0 && have == kit.downloadBytes) {
                return;
            } else if (code >= 500 || code == 429) { // server busy: worth another go
                throw new RetryableException("Download failed: HTTP " + code + " from " + c.getURL().getHost(), null);
            } else {
                throw new IOException("Download failed: HTTP " + code + " from " + c.getURL().getHost());
            }
            long total = kit.downloadBytes;
            if (total == 0) {
                long len = c.getContentLengthLong();
                if (len > 0) total = len;
            }
            byte[] buf = new byte[1 << 16];
            long done = have, lastReport = 0;
            try (InputStream in = c.getInputStream(); OutputStream out = new FileOutputStream(part, append)) {
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancelled.get()) throw new CancelledException();
                    out.write(buf, 0, n);
                    done += n;
                    if (done - lastReport >= (256 << 10)) {
                        lastReport = done;
                        l.onProgress(Stage.DOWNLOADING, done, total);
                    }
                }
            } catch (CancelledException e) {
                throw e;
            } catch (IOException e) {
                if (cancelled.get()) throw new CancelledException();
                throw new RetryableException("Download interrupted at " + (done >> 20) + " MB ("
                        + e.getMessage() + "). Tap again to resume.", e);
            }
            l.onProgress(Stage.DOWNLOADING, done, total);
            if (kit.downloadBytes > 0 && done != kit.downloadBytes) {
                throw new RetryableException("Download stopped early (" + (done >> 20) + " of "
                        + (kit.downloadBytes >> 20) + " MB). Tap again to resume.", null);
            }
        } finally {
            c.disconnect();
        }
    }

    private static String hostOf(String url) {
        try {
            return new URL(url).getHost();
        } catch (IOException e) {
            return url;
        }
    }

    private static HttpURLConnection open(String url, long from) throws IOException {
        // Follow redirects by hand: GitHub releases and archive.org both redirect
        // to another host, and we want to keep the Range header on each hop.
        String u = url;
        for (int hop = 0; hop < 8; hop++) {
            HttpURLConnection c = (HttpURLConnection) new URL(u).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            // A dead connection (common after the app was in the background or
            // the phone changed network) is noticed within 30 s and retried.
            c.setReadTimeout(30000);
            c.setRequestProperty("User-Agent", "DrumModule-KitStore/1");
            c.setRequestProperty("Accept-Encoding", "identity");
            if (from > 0) c.setRequestProperty("Range", "bytes=" + from + "-");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400 && code != 304) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null) throw new IOException("Redirect without a location from " + u);
                u = new URL(new URL(u), loc).toString();
                continue;
            }
            return c;
        }
        throw new IOException("Too many redirects for " + url);
    }

    private void verify(KitCatalog.Kit kit, File part, Listener l) throws IOException {
        if (kit.sha256 == null) return;
        MessageDigest md;
        try {
            md = MessageDigest.getInstance("SHA-256");
        } catch (Exception e) {
            throw new IOException(e);
        }
        long total = part.length(), done = 0, lastReport = 0;
        byte[] buf = new byte[1 << 16];
        try (InputStream in = new FileInputStream(part)) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancelled.get()) throw new CancelledException();
                md.update(buf, 0, n);
                done += n;
                if (done - lastReport >= (4 << 20)) {
                    lastReport = done;
                    l.onProgress(Stage.VERIFYING, done, total);
                }
            }
        }
        String got = hex(md.digest());
        if (!got.equalsIgnoreCase(kit.sha256)) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
            throw new IOException("The download is corrupt or has changed upstream (checksum mismatch). "
                    + "It has been deleted; try again.");
        }
    }

    private static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format("%02x", x));
        return s.toString();
    }

    // ------------------------------------------------------------------ unpack

    void unzip(File zip, File dest, boolean stripTop, Listener l) throws IOException {
        ZipFile zf;
        try {
            zf = new ZipFile(zip, StandardCharsets.UTF_8);
        } catch (ZipException | IllegalArgumentException e) {
            // Older zips store names in the DOS code page; UTF-8 decoding then fails.
            zf = new ZipFile(zip, Charset.forName("IBM437"));
        }
        try {
            long total = 0, done = 0;
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                long s = en.nextElement().getSize();
                if (s > 0) total += s;
            }
            String top = stripTop ? commonTop(zf) : null;
            byte[] buf = new byte[1 << 16];
            long lastReport = 0;
            for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
                if (cancelled.get()) throw new CancelledException();
                ZipEntry e = en.nextElement();
                File out = target(dest, e.getName(), top);
                if (out == null) continue;
                if (e.isDirectory()) {
                    mkdirs(out);
                    continue;
                }
                mkdirs(out.getParentFile());
                try (InputStream in = zf.getInputStream(e); OutputStream o = new FileOutputStream(out)) {
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        o.write(buf, 0, n);
                        done += n;
                        if (done - lastReport >= (1 << 20)) {
                            lastReport = done;
                            l.onProgress(Stage.UNPACKING, done, total);
                        }
                    }
                }
            }
            l.onProgress(Stage.UNPACKING, total, total);
        } finally {
            zf.close();
        }
    }

    private static String commonTop(ZipFile zf) {
        String top = null;
        for (Enumeration<? extends ZipEntry> en = zf.entries(); en.hasMoreElements(); ) {
            String n = en.nextElement().getName().replace('\\', '/');
            int slash = n.indexOf('/');
            if (slash <= 0) return null; // a file at the root: nothing to strip
            String t = n.substring(0, slash);
            if (top == null) top = t;
            else if (!top.equals(t)) return null;
        }
        return top;
    }

    void untarBz2(File archive, File dest, boolean stripTop, Listener l) throws IOException {
        long total = archive.length();
        CountingInputStream counted = new CountingInputStream(new FileInputStream(archive));
        byte[] buf = new byte[1 << 16];
        long lastReport = 0;
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new BZip2CompressorInputStream(new BufferedInputStream(counted, 1 << 16), true))) {
            TarArchiveEntry e;
            while ((e = tar.getNextEntry()) != null) {
                if (cancelled.get()) throw new CancelledException();
                String name = e.getName();
                if (stripTop) {
                    int slash = name.indexOf('/');
                    if (slash < 0) continue;
                    name = name.substring(slash + 1);
                }
                File out = target(dest, name, null);
                if (out == null) continue;
                if (e.isDirectory()) {
                    mkdirs(out);
                    continue;
                }
                if (!e.isFile()) continue; // links, devices: not used by kits
                mkdirs(out.getParentFile());
                try (OutputStream o = new FileOutputStream(out)) {
                    int n;
                    while ((n = tar.read(buf)) > 0) {
                        o.write(buf, 0, n);
                        if (counted.count - lastReport >= (1 << 20)) {
                            lastReport = counted.count;
                            l.onProgress(Stage.UNPACKING, counted.count, total);
                        }
                    }
                }
            }
        }
        l.onProgress(Stage.UNPACKING, total, total);
    }

    /** Replaces exactly one occurrence of find in dir/file (bytes kept as-is otherwise). */
    static void applyEdit(File dir, String file, String find, String replace) throws IOException {
        File f = target(dir, file, null);
        if (f == null || !f.isFile()) throw new IOException("Kit file to adjust is missing: " + file
                + ". The source may have changed; the store entry needs updating.");
        String text = new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1);
        int at = text.indexOf(find);
        if (at < 0 || text.indexOf(find, at + 1) >= 0) {
            throw new IOException("Couldn't adjust " + file + " (\"" + find + "\" not found exactly once)."
                    + " The source may have changed; the store entry needs updating.");
        }
        text = text.substring(0, at) + replace + text.substring(at + find.length());
        java.nio.file.Files.write(f.toPath(), text.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Where an archive entry goes, or null to skip it. Refuses paths that escape dest. */
    static File target(File dest, String name, String stripTop) throws IOException {
        String n = name.replace('\\', '/');
        if (stripTop != null) {
            if (!n.startsWith(stripTop + "/")) return null;
            n = n.substring(stripTop.length() + 1);
        }
        while (n.startsWith("./")) n = n.substring(2);
        if (n.isEmpty() || n.equals(".")) return null;
        if (n.startsWith("__MACOSX/")) return null;
        File out = new File(dest, n);
        String root = dest.getCanonicalPath() + File.separator;
        if (!out.getCanonicalPath().startsWith(root)) throw new IOException("Unsafe path in archive: " + name);
        return out;
    }

    private static void mkdirs(File d) throws IOException {
        if (d != null && !d.isDirectory() && !d.mkdirs()) throw new IOException("Could not create " + d);
    }

    // ------------------------------------------------------------------ manifest

    /** Bump when a catalogue recipe changes in a way installed kits should pick up. */
    // 3: SM Drums briefly gained a crossfaded hi-hat key (66); the engine now blends
    // any kit's openings itself, so the recipe no longer adds it. Installs that
    // have it keep an unused key.
    static final int RECIPE_VERSION = 3;

    /**
     * Brings kits installed by an older build up to the current recipe without
     * downloading again: runs the copy and edit steps that are missing, then
     * rewrites the manifest (which also resets the list of kits shown).
     * Returns the names of kits that were updated.
     */
    static java.util.List<String> upgradeInstalled(File kitsDir) {
        java.util.List<String> done = new java.util.ArrayList<>();
        for (KitCatalog.Kit kit : KitCatalog.KITS) {
            File dir = installDir(kitsDir, kit);
            Properties m = readManifest(dir);
            if (m == null || Integer.toString(RECIPE_VERSION).equals(m.getProperty("recipe"))) continue;
            try {
                for (String[] c : kit.copies) {
                    File from = target(dir, c[0], null), to = target(dir, c[1], null);
                    if (from != null && to != null && from.isFile() && !to.isFile()) {
                        java.nio.file.Files.copy(from.toPath(), to.toPath());
                    }
                }
                for (String[] e : kit.edits) {
                    File f = target(dir, e[0], null);
                    String text = f != null && f.isFile()
                            ? new String(java.nio.file.Files.readAllBytes(f.toPath()), StandardCharsets.ISO_8859_1) : "";
                    if (!text.contains(e[2])) applyEdit(dir, e[0], e[1], e[2]);
                }
                writeManifest(kit, dir);
                done.add(kit.name);
            } catch (IOException ignored) {
                // Leave it as it was; it still plays with its old note layout.
            }
        }
        return done;
    }

    static void writeManifest(KitCatalog.Kit kit, File dir) throws IOException {
        Properties p = new Properties();
        p.setProperty("id", kit.id);
        p.setProperty("recipe", Integer.toString(RECIPE_VERSION));
        p.setProperty("name", kit.name);
        p.setProperty("licence", kit.licence);
        p.setProperty("author", kit.author);
        p.setProperty("source", kit.url);
        p.setProperty("count", Integer.toString(kit.entries.size()));
        for (int i = 0; i < kit.entries.size(); i++) {
            p.setProperty("entry." + i, kit.entries.get(i).path);
            p.setProperty("label." + i, kit.entries.get(i).label);
        }
        try (OutputStream o = new FileOutputStream(new File(dir, MANIFEST))) {
            p.store(o, "Installed by the Drum module kit store");
        }
    }

    /**
     * Takes one kit off a store download's list without deleting shared
     * samples. When no kits are left, the whole download is deleted.
     */
    static void hideEntry(File dir, File sfz) {
        Properties m = readManifest(dir);
        if (m == null) return;
        String rel = dir.toURI().relativize(sfz.toURI()).getPath();
        int count = parseCount(m.getProperty("count"));
        java.util.List<String[]> keep = new java.util.ArrayList<>();
        for (int i = 0; i < count; i++) {
            String e = m.getProperty("entry." + i);
            if (e != null && !e.equals(rel)) keep.add(new String[] { e, m.getProperty("label." + i, e) });
            m.remove("entry." + i);
            m.remove("label." + i);
        }
        if (keep.isEmpty()) {
            deleteTree(dir);
            return;
        }
        m.setProperty("count", Integer.toString(keep.size()));
        for (int i = 0; i < keep.size(); i++) {
            m.setProperty("entry." + i, keep.get(i)[0]);
            m.setProperty("label." + i, keep.get(i)[1]);
        }
        try (OutputStream o = new FileOutputStream(new File(dir, MANIFEST))) {
            m.store(o, "Installed by the Drum module kit store");
        } catch (IOException ignored) {
        }
    }

    /** How many of the catalogue's kits a store download currently lists (fewer after "Remove this one"). */
    static int listedCount(File kitsDir, KitCatalog.Kit kit) {
        Properties m = readManifest(installDir(kitsDir, kit));
        return m == null ? 0 : parseCount(m.getProperty("count"));
    }

    private static int parseCount(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * The kit-note translation for an .sfz: index = the app's internal pad note
     * (what every MIDI preset produces), value = the note to play in this kit.
     * Identity for imported kits and for store kits that already match.
     */
    static int[] noteMapFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                if (kit != null) return kit.noteMap();
                break;
            }
        }
        int[] id = new int[128];
        for (int i = 0; i < 128; i++) id[i] = i;
        return id;
    }

    /** Kit note of the store kit's half-open hi-hat (KitCatalog.Kit.halfOpenHat), or -1. */
    static int halfOpenHatFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                return kit != null ? kit.halfOpenHat : -1;
            }
        }
        return -1;
    }

    /** {cc, highIsOpen ? 1 : 0} of the store kit's second hi-hat openness CC (Kit.hatAltCc), or {-1, 1}. */
    static int[] hatAltCcFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                return kit != null ? new int[] { kit.hatAltCc, kit.hatAltHighIsOpen ? 1 : 0 } : new int[] { -1, 1 };
            }
        }
        return new int[] { -1, 1 };
    }

    /** Asset name of the kit's synthesised hi-hat model (assets/hats/<name>.hat), or null. */
    static String synthHatFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                return kit != null ? kit.synthHat : null;
            }
        }
        return null;
    }

    /** Asset name of the hybrid hi-hat model for this program of a store kit (assets/hats/<name>.hyb), or null. */
    static String hybridHatFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                if (kit == null || kit.hybridHat == null || kit.entries.isEmpty()) return null;
                // Only the kit's first program: the model was measured from its hi-hat.
                return new File(dir, kit.entries.get(0).path).equals(sfz) ? kit.hybridHat : null;
            }
        }
        return null;
    }

    /** "Hi-hat: N openings (...)" for a store kit, or "" for an imported kit. */
    static String hatLabelFor(File sfz) {
        if (sfz != null) {
            for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
                Properties m = readManifest(dir);
                if (m == null) continue;
                KitCatalog.Kit kit = KitCatalog.byId(m.getProperty("id", ""));
                return kit != null ? kit.hatLabel() : "";
            }
        }
        return "";
    }

    /** Reads a manifest; null when the folder isn't a store kit. */
    static Properties readManifest(File dir) {
        File f = new File(dir, MANIFEST);
        if (!f.isFile()) return null;
        Properties p = new Properties();
        try (InputStream in = new FileInputStream(f)) {
            p.load(in);
            return p;
        } catch (IOException e) {
            return null;
        }
    }

    static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.isDirectory() ? f.listFiles() : null;
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static final class CountingInputStream extends FilterInputStream {
        volatile long count;

        CountingInputStream(InputStream in) {
            super(in);
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) count++;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) count += n;
            return n;
        }

        @Override
        public long skip(long n) throws IOException {
            long s = super.skip(n);
            count += s;
            return s;
        }
    }
}
