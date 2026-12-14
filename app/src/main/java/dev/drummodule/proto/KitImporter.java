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

    /** Finds every .sfz file under root (any depth), sorted by path. */
    static List<File> findSfzFiles(File root) {
        List<File> out = new ArrayList<>();
        walk(root, out, 0);
        out.sort((a, b) -> a.getPath().compareToIgnoreCase(b.getPath()));
        return out;
    }

    private static void walk(File dir, List<File> out, int depth) {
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
