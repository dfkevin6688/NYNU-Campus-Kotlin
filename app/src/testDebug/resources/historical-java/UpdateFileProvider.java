package cn.nynu.campusdemo;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

public final class UpdateFileProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }

    private File file(Uri uri) {
        String path = uri.getPath();
        if (path != null && path.matches("/verified-[0-9]{1,12}\\.apk")) {
            return new File(getContext().getCacheDir(), "update" + path);
        }
        if ("/verified.apk".equals(path)) return new File(getContext().getCacheDir(), "update/verified.apk");
        if ("/shot.jpg".equals(path)) return new File(getContext().getCacheDir(), "shot.jpg");
        throw new IllegalArgumentException();
    }

    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        File target = file(uri);
        if ("/shot.jpg".equals(uri.getPath())) {
            if (!"w".equals(mode) && !"r".equals(mode)) throw new FileNotFoundException();
            target.getParentFile().mkdirs();
            return ParcelFileDescriptor.open(target, "w".equals(mode)
                    ? ParcelFileDescriptor.MODE_CREATE | ParcelFileDescriptor.MODE_WRITE_ONLY | ParcelFileDescriptor.MODE_TRUNCATE
                    : ParcelFileDescriptor.MODE_READ_ONLY);
        }
        if (!"r".equals(mode)) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY);
    }
    @Override public String getType(Uri uri) {
        return "/shot.jpg".equals(uri.getPath()) ? "image/jpeg" : "application/vnd.android.package-archive";
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] args, String order) {
        File apk = file(uri);
        String[] columns = projection == null ? new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE} : projection;
        MatrixCursor cursor = new MatrixCursor(columns);
        MatrixCursor.RowBuilder row = cursor.newRow();
        for (String column : columns) {
            if (OpenableColumns.DISPLAY_NAME.equals(column)) row.add("verified.apk");
            else if (OpenableColumns.SIZE.equals(column)) row.add(apk.length());
            else row.add(null);
        }
        return cursor;
    }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
}

