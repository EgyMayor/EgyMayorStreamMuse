package com.egymayor.muse;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;

/** Minimal cache-only file provider. Replaces AndroidX Core
 *  FileProvider, the sole reason that library was bundled.
 *  Only files under cacheDir are exposed, read-only, and only
 *  to callers holding a URI grant. */
public final class CacheFileProvider extends ContentProvider {
    static Uri uriForFile(Context ctx, File file) throws IOException {
        File root = ctx.getCacheDir().getCanonicalFile();
        File f = file.getCanonicalFile();
        String rootPath = root.getPath() + File.separator;
        if (!f.getPath().startsWith(rootPath))
            throw new IOException("file outside cache");
        String rel = f.getPath().substring(rootPath.length())
                .replace(File.separatorChar, '/');
        return new Uri.Builder().scheme("content")
                .authority(ctx.getPackageName() + ".files")
                .appendPath("cache")
                .appendEncodedPath(Uri.encode(rel, "/"))
                .build();
    }

    private File fileFor(Uri uri) throws FileNotFoundException {
        try {
            java.util.List<String> seg = uri.getPathSegments();
            if (seg.size() < 2 || !"cache".equals(seg.get(0)))
                throw new FileNotFoundException(uri.toString());
            File root = getContext().getCacheDir().getCanonicalFile();
            StringBuilder rel = new StringBuilder();
            for (int i = 1; i < seg.size(); i++) {
                if (rel.length() > 0) rel.append('/');
                rel.append(seg.get(i));
            }
            File f = new File(root, rel.toString()).getCanonicalFile();
            if (!f.getPath().startsWith(root.getPath() + File.separator)
                    || !f.isFile())
                throw new FileNotFoundException(uri.toString());
            return f;
        } catch (IOException e) {
            throw new FileNotFoundException(uri.toString());
        }
    }

    @Override public boolean onCreate() { return true; }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode)
            throws FileNotFoundException {
        if (!"r".equals(mode))
            throw new FileNotFoundException("read only");
        return ParcelFileDescriptor.open(fileFor(uri),
                ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override public String getType(Uri uri) {
        String p = uri.getLastPathSegment();
        if (p != null && p.endsWith(".apk"))
            return "application/vnd.android.package-archive";
        if (p != null && p.endsWith(".txt")) return "text/plain";
        return "application/octet-stream";
    }

    @Override public Cursor query(Uri uri, String[] projection,
            String selection, String[] selectionArgs, String sortOrder) {
        try {
            File f = fileFor(uri);
            MatrixCursor c = new MatrixCursor(new String[]{
                    OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            c.addRow(new Object[]{f.getName(), f.length()});
            return c;
        } catch (FileNotFoundException e) {
            return null;
        }
    }

    @Override public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("read only");
    }
    @Override public int delete(Uri uri, String selection,
            String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
    @Override public int update(Uri uri, ContentValues values,
            String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("read only");
    }
}
