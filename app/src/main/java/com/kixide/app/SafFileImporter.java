package com.kixide.app;

import android.content.ContentResolver;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

/** Copies a user-selected SAF tree into app-private storage without relying on raw paths. */
final class SafFileImporter {
    private static final String[] CHILD_COLUMNS = {
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE
    };

    private SafFileImporter() {}

    static int copyTree(ContentResolver resolver, Uri treeUri, File destination,
                        int maxFiles, long maxBytes) throws IOException {
        if (!destination.exists() && !destination.mkdirs()) {
            throw new IOException("Cannot create destination: " + destination);
        }
        Counter counter = new Counter(maxFiles, maxBytes);
        String rootId = DocumentsContract.getTreeDocumentId(treeUri);
        copyChildren(resolver, treeUri, rootId, destination, counter, 0);
        return counter.files;
    }

    private static void copyChildren(ContentResolver resolver, Uri treeUri, String parentId,
                                     File destination, Counter counter, int depth) throws IOException {
        if (depth > 24) throw new IOException("Folder nesting is too deep.");
        Uri childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, parentId);
        Cursor cursor = resolver.query(childrenUri, CHILD_COLUMNS, null, null,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME + " ASC");
        if (cursor == null) throw new IOException("The selected document provider returned no folder listing.");
        try {
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = safeName(cursor.getString(1));
                String mime = cursor.getString(2);
                File out = new File(destination, name);
                ensureInside(destination, out);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    if (!out.exists() && !out.mkdirs()) throw new IOException("Cannot create folder: " + name);
                    copyChildren(resolver, treeUri, id, out, counter, depth + 1);
                } else {
                    counter.addFile();
                    Uri documentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                    try (InputStream in = resolver.openInputStream(documentUri)) {
                        if (in == null) throw new IOException("Cannot read: " + name);
                        try (OutputStream output = new FileOutputStream(out)) {
                            copyLimited(in, output, counter);
                        }
                    }
                }
            }
        } finally {
            cursor.close();
        }
    }

    private static void copyLimited(InputStream in, OutputStream out, Counter counter) throws IOException {
        byte[] buffer = new byte[16 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) {
            counter.addBytes(read);
            out.write(buffer, 0, read);
        }
        out.flush();
    }

    static String safeName(String name) {
        if (name == null || name.trim().length() == 0) return "unnamed";
        String value = name.replace('/', '_').replace('\\', '_').replace("..", "_").trim();
        if (".".equals(value)) return "unnamed";
        return value;
    }

    private static void ensureInside(File root, File candidate) throws IOException {
        String rootPath = root.getCanonicalPath() + File.separator;
        String candidatePath = candidate.getCanonicalPath();
        if (!candidatePath.startsWith(rootPath)) throw new IOException("Unsafe document name rejected.");
    }

    private static final class Counter {
        final int maxFiles;
        final long maxBytes;
        int files;
        long bytes;
        Counter(int maxFiles, long maxBytes) {
            this.maxFiles = maxFiles;
            this.maxBytes = maxBytes;
        }
        void addFile() throws IOException {
            files++;
            if (files > maxFiles) throw new IOException("Import contains too many files (limit " + maxFiles + ").");
        }
        void addBytes(int count) throws IOException {
            bytes += count;
            if (bytes > maxBytes) throw new IOException("Import is larger than the allowed limit.");
        }
    }
}
