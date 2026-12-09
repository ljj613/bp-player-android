package com.yamada.embypocket;

import android.content.*;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import java.io.*;

/**
 * Minimal content provider that hands out read-only file:// replacements for
 * ACTION_VIEW intents (Android 7+ forbids raw file paths). Registered in the
 * manifest under {@link #AUTHORITY}; paths are validated against the app's own
 * download directory so no arbitrary file in the sandbox can be exposed.
 */
public class MiniFileProvider extends ContentProvider {

    public static final String AUTHORITY = "com.Ducheshi.BaiPiao.fileprovider";

    /** Roots that may be shared. Populated by the app before use. */
    private static final java.util.List<File> ROOTS = new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void allow(File dir) {
        if (dir == null) return;
        try {
            ROOTS.add(dir.getCanonicalFile());
        } catch (IOException ignored) {}
    }

    public static Uri uriFor(File f) {
        return new Uri.Builder().scheme("content").authority(AUTHORITY).appendPath(f.getName()).build();
    }

    /** Resolve a uri path segment back to a real file inside an allowed root. */
    private static File resolve(Uri uri) {
        String name = uri.getLastPathSegment();
        if (name == null) return null;
        for (File root : ROOTS) {
            File f = new File(root, name);
            try {
                String canon = f.getCanonicalPath();
                if (canon.startsWith(root.getCanonicalPath() + File.separator) || canon.equals(root.getCanonicalPath())) {
                    if (f.exists()) return f;
                }
            } catch (IOException ignored) {}
        }
        return null;
    }

    @Override
    public boolean onCreate() {
        Context c = getContext();
        if (c != null) {
            allow(c.getExternalFilesDir(null));
            allow(c.getFilesDir());
            allow(c.getCacheDir());
        }
        return true;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File f = resolve(uri);
        if (f == null) throw new FileNotFoundException(String.valueOf(uri));
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public AssetFileDescriptor openAssetFile(Uri uri, String mode) throws FileNotFoundException {
        ParcelFileDescriptor p = openFile(uri, mode);
        return p == null ? null : new AssetFileDescriptor(p, 0, AssetFileDescriptor.UNKNOWN_LENGTH);
    }

    @Override
    public String getType(Uri uri) {
        File f = resolve(uri);
        if (f == null) return "application/octet-stream";
        return MainActivity.guessMime(f.getName());
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] args, String sortOrder) {
        File f = resolve(uri);
        if (f == null) return null;
        String[] cols = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor c = new MatrixCursor(cols, 1);
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) row[i] = f.getName();
            else if (OpenableColumns.SIZE.equals(cols[i])) row[i] = f.length();
            else row[i] = null;
        }
        c.addRow(row);
        return c;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) { return null; }

    @Override
    public int delete(Uri uri, String selection, String[] args) { return 0; }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] args) { return 0; }
}
