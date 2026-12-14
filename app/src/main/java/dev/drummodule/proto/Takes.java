package dev.drummodule.proto;

import android.content.Context;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * Recorded takes on disk. Each take is a folder under the app's external files
 * ("Android/data/<package>/files/takes") holding drums.wav, click.wav and
 * track.wav (the last two only if they made a sound), events.bin (every hit
 * and CC, for MIDI export and re-rendering) and take.json (name, kit, tempo).
 * take.json is written when recording starts and again when it stops, so a
 * take cut short by a crash still lists, with its length read from the WAV.
 */
final class Takes {
    static final String[] STEM_FILES = { "drums.wav", "click.wav", "track.wav" };
    static final String[] STEM_NAMES = { "Drums", "Click", "Play-along" };
    static final String META = "take.json", EVENTS = "events.bin";

    static final class Take {
        final File dir;
        String name;
        long created;
        String kitPath, kitName;
        double bpm;
        int sampleRate;
        long frames;
        String renderedFrom; // name of the take this was re-rendered from, or null

        Take(File dir) {
            this.dir = dir;
        }

        File stem(int i) {
            return new File(dir, STEM_FILES[i]);
        }

        boolean has(int i) {
            return stem(i).isFile();
        }

        boolean hasEvents() {
            return new File(dir, EVENTS).length() > 0;
        }

        String[] stemPaths() {
            String[] p = new String[STEM_FILES.length];
            for (int i = 0; i < p.length; i++) p[i] = has(i) ? stem(i).getAbsolutePath() : null;
            return p;
        }

        double seconds() {
            return sampleRate > 0 ? frames / (double) sampleRate : 0;
        }

        long bytes() {
            long n = 0;
            File[] fs = dir.listFiles();
            if (fs != null) for (File f : fs) n += f.length();
            return n;
        }

        /** "Drums + click + play-along". */
        String parts() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < STEM_FILES.length; i++) {
                if (!has(i)) continue;
                if (b.length() > 0) b.append(" + ");
                b.append(b.length() == 0 ? STEM_NAMES[i] : STEM_NAMES[i].toLowerCase(Locale.ROOT));
            }
            return b.length() == 0 ? "No audio" : b.toString();
        }

        /** A file-name-safe version of the name. */
        String fileBase() {
            String s = name.replaceAll("[^A-Za-z0-9 ._-]+", "").trim().replace(' ', '-');
            return s.isEmpty() ? "take" : s;
        }

        void save() throws IOException {
            try {
                JSONObject o = new JSONObject();
                o.put("name", name).put("created", created).put("bpm", bpm).put("sampleRate", sampleRate)
                        .put("frames", frames);
                if (kitPath != null) o.put("kitPath", kitPath);
                if (kitName != null) o.put("kitName", kitName);
                if (renderedFrom != null) o.put("renderedFrom", renderedFrom);
                writeText(new File(dir, META), o.toString(2));
            } catch (JSONException e) {
                throw new IOException(e);
            }
        }
    }

    private Takes() {}

    static File root(Context c) {
        File base = c.getExternalFilesDir(null);
        if (base == null) base = c.getFilesDir();
        File r = new File(base, "takes");
        //noinspection ResultOfMethodCallIgnored
        r.mkdirs();
        return r;
    }

    /** A new, empty take folder named by the current time. */
    static Take create(Context c, String kitPath, String kitName, double bpm) throws IOException {
        long now = System.currentTimeMillis();
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(new Date(now));
        File dir = new File(root(c), stamp);
        for (int i = 2; dir.exists(); i++) dir = new File(root(c), stamp + "-" + i);
        if (!dir.mkdirs()) throw new IOException("Couldn't create " + dir);
        Take t = new Take(dir);
        t.created = now;
        t.name = "Take " + new SimpleDateFormat("d MMM HH:mm", Locale.getDefault()).format(new Date(now));
        t.kitPath = kitPath;
        t.kitName = kitName;
        t.bpm = bpm;
        t.save();
        return t;
    }

    /** All takes, newest first. */
    static List<Take> list(Context c) {
        List<Take> out = new ArrayList<>();
        File[] dirs = root(c).listFiles(File::isDirectory);
        if (dirs == null) return out;
        for (File d : dirs) {
            Take t = load(d);
            if (t != null) out.add(t);
        }
        out.sort((a, b) -> Long.compare(b.created, a.created));
        return out;
    }

    static Take load(File dir) {
        Take t = new Take(dir);
        t.name = dir.getName();
        t.created = dir.lastModified();
        try {
            JSONObject o = new JSONObject(readText(new File(dir, META)));
            t.name = o.optString("name", t.name);
            t.created = o.optLong("created", t.created);
            t.kitPath = o.has("kitPath") ? o.optString("kitPath") : null;
            t.kitName = o.has("kitName") ? o.optString("kitName") : null;
            t.renderedFrom = o.has("renderedFrom") ? o.optString("renderedFrom") : null;
            t.bpm = o.optDouble("bpm", 120);
            t.sampleRate = o.optInt("sampleRate", 0);
            t.frames = o.optLong("frames", 0);
        } catch (IOException | JSONException e) {
            // No or broken take.json: still list it if there's audio.
        }
        if (t.frames <= 0 || t.sampleRate <= 0) readLengthFromWav(t);
        boolean any = false;
        for (int i = 0; i < STEM_FILES.length; i++) any |= t.has(i);
        return any ? t : null;
    }

    /** Fills sampleRate and frames from the stems' WAV headers and sizes. */
    static void readLengthFromWav(Take t) {
        for (int i = 0; i < STEM_FILES.length; i++) {
            File f = t.stem(i);
            if (!f.isFile()) continue;
            try (InputStream in = new FileInputStream(f)) {
                byte[] h = new byte[44];
                if (in.read(h) != 44) continue;
                int channels = (h[22] & 0xFF) | (h[23] & 0xFF) << 8;
                int rate = (h[24] & 0xFF) | (h[25] & 0xFF) << 8 | (h[26] & 0xFF) << 16 | (h[27] & 0xFF) << 24;
                int bits = (h[34] & 0xFF) | (h[35] & 0xFF) << 8;
                int frameBytes = channels * bits / 8;
                if (rate <= 0 || frameBytes <= 0) continue;
                t.sampleRate = rate;
                t.frames = Math.max(t.frames, (f.length() - 44) / frameBytes);
            } catch (IOException ignored) {
                // Try the next stem.
            }
        }
    }

    static boolean delete(Take t) {
        File[] fs = t.dir.listFiles();
        if (fs != null) for (File f : fs) //noinspection ResultOfMethodCallIgnored
            f.delete();
        return t.dir.delete();
    }

    /** Folder for files handed to other apps (served by TakeShareProvider). */
    static File shareDir(Context c) {
        File d = new File(c.getCacheDir(), TakeShareProvider.DIR);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        File[] old = d.listFiles();
        // Keep the cache small: older shares are no longer needed by now.
        if (old != null) for (File f : old)
            if (System.currentTimeMillis() - f.lastModified() > 24L * 3600 * 1000) //noinspection ResultOfMethodCallIgnored
                f.delete();
        return d;
    }

    /**
     * Maps the take's kit notes back to General MIDI drum notes (via the kit's
     * own note map, the inverse of KitInstaller.noteMapFor), for MIDI export.
     */
    static byte[] kitToGm(String kitPath) {
        int[] gmToKit = KitInstaller.noteMapFor(kitPath != null ? new File(kitPath) : null);
        int[] inv = new int[128];
        Arrays.fill(inv, -1);
        // Main pieces first, so a kit note shared by several GM notes reads as the obvious one.
        int[] priority = { 36, 38, 42, 46, 44, 49, 51, 48, 45, 43, 41, 47, 50, 57, 52, 55, 53, 59, 37, 40, 39, 35 };
        for (int g : priority) {
            int k = gmToKit[g];
            if (k >= 0 && k < 128 && inv[k] < 0) inv[k] = g;
        }
        for (int g = 0; g < 128; g++) {
            int k = gmToKit[g];
            if (k >= 0 && k < 128 && inv[k] < 0) inv[k] = g;
        }
        byte[] out = new byte[128];
        for (int k = 0; k < 128; k++) out[k] = (byte) (inv[k] >= 0 ? inv[k] : k);
        return out;
    }

    /** Recorded kit notes of the take's kit -> notes of another kit (through GM). */
    static byte[] kitToKit(String fromKit, String toKit) {
        byte[] toGm = kitToGm(fromKit);
        int[] gmToNew = KitInstaller.noteMapFor(toKit != null ? new File(toKit) : null);
        byte[] out = new byte[128];
        for (int k = 0; k < 128; k++) {
            int gm = toGm[k] & 0xFF;
            int n = gm < 128 ? gmToNew[gm] : gm;
            out[k] = (byte) (n >= 0 && n < 128 ? n : 0xFF);
        }
        return out;
    }

    static String time(double seconds) {
        long s = Math.max(0, Math.round(Math.floor(seconds)));
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, (s / 60) % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    static String size(long bytes) {
        if (bytes >= 1024L * 1024 * 1024) return String.format(Locale.ROOT, "%.1f GB", bytes / (1024.0 * 1024 * 1024));
        if (bytes >= 1024L * 1024) return String.format(Locale.ROOT, "%.0f MB", bytes / (1024.0 * 1024));
        return String.format(Locale.ROOT, "%d KB", Math.max(1, bytes / 1024));
    }

    static String readText(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            byte[] b = new byte[(int) Math.min(f.length(), 1 << 20)];
            int n = 0;
            while (n < b.length) {
                int r = in.read(b, n, b.length - n);
                if (r < 0) break;
                n += r;
            }
            return new String(b, 0, n, StandardCharsets.UTF_8);
        }
    }

    static void writeText(File f, String s) throws IOException {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }
}
