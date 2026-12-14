package dev.drummodule.proto;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * sfizz needs real file paths (an .sfz file refers to its samples by relative path),
 * but the Android folder picker only hands out content:// URIs. So we copy the picked
 * folder into the app's own storage once, and load from there.
 */
final class KitImporter {
    interface Progress {
        void onProgress(String message);
    }

    private final ContentResolver resolver;
    private final Progress progress;
    private long bytesCopied;
    private int filesCopied;

    KitImporter(ContentResolver resolver, Progress progress) {
        this.resolver = resolver;
        this.progress = progress;
    }

    /** Copies the whole tree into destRoot/&lt;folder name&gt;. Returns the destination folder. */
    File importTree(Uri treeUri, File destRoot) throws IOException {
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        String name = queryName(DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId));
        if (name == null || name.isEmpty()) name = "kit";
        File dest = new File(destRoot, sanitize(name));
        copyChildren(treeUri, rootId, dest);
        progress.onProgress("Imported " + filesCopied + " files (" + (bytesCopied >> 20) + " MB) into " + dest);
        return dest;
    }

    private void copyChildren(Uri treeUri, String parentId, File destDir) throws IOException {
        if (!destDir.isDirectory() && !destDir.mkdirs()) {
            throw new IOException("Could not create " + destDir);
        }
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        String[] cols = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        };
        try (Cursor c = resolver.query(children, cols, null, null, null)) {
            if (c == null) return;
            while (c.moveToNext()) {
                String id = c.getString(0);
                String name = sanitize(c.getString(1));
                String mime = c.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    copyChildren(treeUri, id, new File(destDir, name));
                } else {
                    copyFile(DocumentsContract.buildDocumentUriUsingTree(treeUri, id), new File(destDir, name));
                }
            }
        }
    }

    private void copyFile(Uri src, File dest) throws IOException {
        byte[] buf = new byte[1 << 16];
        try (InputStream in = resolver.openInputStream(src);
             OutputStream out = new FileOutputStream(dest)) {
            if (in == null) throw new IOException("Cannot open " + src);
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                bytesCopied += n;
            }
        }
        filesCopied++;
        if (filesCopied % 25 == 0) {
            progress.onProgress("Copying... " + filesCopied + " files, " + (bytesCopied >> 20) + " MB");
        }
    }

    private String queryName(Uri doc) {
        try (Cursor c = resolver.query(doc,
                new String[] {DocumentsContract.Document.COLUMN_DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) return c.getString(0);
        }
        return null;
    }

    private static String sanitize(String name) {
        return name.replace('/', '_').replace('\0', '_');
    }

    /**
     * Finds every loadable .sfz file under root (any depth). Store kits list
     * their kit files in manifest order; everything else is sorted by path.
     */
    static List<File> findSfzFiles(File root) {
        List<File> out = new ArrayList<>();
        File[] top = root.listFiles();
        if (top == null) return out;
        java.util.Arrays.sort(top, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
        for (File f : top) {
            List<File> part = new ArrayList<>();
            if (f.isDirectory()) walk(f, part, 1);
            else if (f.getName().toLowerCase().endsWith(".sfz")) part.add(f);
            if (f.isDirectory() && KitInstaller.readManifest(f) == null) {
                part.sort((a, b) -> a.getPath().compareToIgnoreCase(b.getPath()));
            }
            out.addAll(part);
        }
        return out;
    }

    /** The name to show for an .sfz: the store's label for store kits, else the file name. */
    static String displayName(File sfz) {
        for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
            java.util.Properties m = KitInstaller.readManifest(dir);
            if (m == null) continue;
            String rel = dir.toURI().relativize(sfz.toURI()).getPath();
            int count = parseInt(m.getProperty("count"));
            for (int i = 0; i < count; i++) {
                if (rel.equals(m.getProperty("entry." + i))) {
                    String label = m.getProperty("label." + i);
                    if (label != null) return label;
                }
            }
            break;
        }
        String name = sfz.getName();
        if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".sfz")) name = name.substring(0, name.length() - 4);
        return name;
    }

    /**
     * Which kit an .sfz comes from, for the line under its name: the store
     * kit's name, else the top folder it was imported into. Null if the file
     * sits straight in the kits folder (nothing more to say).
     */
    static String sourceName(File sfz, File kitsDir) {
        for (File dir = sfz.getParentFile(); dir != null; dir = dir.getParentFile()) {
            java.util.Properties m = KitInstaller.readManifest(dir);
            if (m != null && m.getProperty("name") != null) return m.getProperty("name");
            if (kitsDir != null && kitsDir.equals(dir.getParentFile())) return dir.getName();
            if (kitsDir != null && kitsDir.equals(dir)) break;
        }
        return null;
    }

    private static int parseInt(String s) {
        try {
            return s == null ? 0 : Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static void walk(File dir, List<File> out, int depth) {
        // A kit installed by the store lists its playable .sfz files in a
        // manifest; big kits also ship hundreds of helper .sfz files that
        // aren't meant to be loaded on their own, so don't list those.
        java.util.Properties manifest = KitInstaller.readManifest(dir);
        if (manifest != null) {
            int count = parseInt(manifest.getProperty("count"));
            for (int i = 0; i < count; i++) {
                String path = manifest.getProperty("entry." + i);
                if (path == null) continue;
                File f = new File(dir, path);
                if (f.isFile()) out.add(f);
            }
            return;
        }
        if (dir.getName().equals(".store")) return; // kit store downloads in progress
        File[] files = dir.listFiles();
        if (files == null || depth > 8) return;
        for (File f : files) {
            if (f.isDirectory()) {
                walk(f, out, depth + 1);
            } else if (f.getName().toLowerCase().endsWith(".sfz")) {
                out.add(f);
            }
        }
    }
}
