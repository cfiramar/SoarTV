package io.soartv.remote;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.File;
import java.io.FileNotFoundException;

/**
 * Minimal zero-dependency read-only {@link ContentProvider} exposing the downloaded
 * {@code SoarTV-Remote.apk} update file from {@code cacheDir/updates/SoarTV-Remote.apk}
 * to Android's system Package Installer via {@code content://io.soartv.remote.apkprovider/update.apk}.
 */
public final class RemoteApkProvider extends ContentProvider {

    public static final String AUTHORITY = "io.soartv.remote.apkprovider";
    public static final Uri UPDATE_APK_URI = Uri.parse("content://" + AUTHORITY + "/update.apk");
    public static final String UPDATE_DIR = "updates";
    public static final String UPDATE_FILE = "SoarTV-Remote.apk";

    @Override
    public boolean onCreate() {
        return true;
    }

    private File resolveUpdateApkFile() throws FileNotFoundException {
        if (getContext() == null) {
            throw new FileNotFoundException("Missing provider context");
        }
        File file = new File(new File(getContext().getCacheDir(), UPDATE_DIR), UPDATE_FILE);
        if (!file.exists() || !file.isFile() || file.length() <= 0L) {
            throw new FileNotFoundException("Update APK not ready");
        }
        return file;
    }

    @Override
    public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        if (uri == null || !"/update.apk".equals(uri.getPath())) {
            throw new FileNotFoundException("Unsupported URI");
        }
        return ParcelFileDescriptor.open(resolveUpdateApkFile(), ParcelFileDescriptor.MODE_READ_ONLY);
    }

    @Override
    public String getType(Uri uri) {
        return "application/vnd.android.package-archive";
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String[] cols = projection != null && projection.length > 0
                ? projection
                : new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
        MatrixCursor cursor = new MatrixCursor(cols, 1);
        long size = 0L;
        try {
            size = resolveUpdateApkFile().length();
        } catch (FileNotFoundException ignored) {
        }
        Object[] row = new Object[cols.length];
        for (int i = 0; i < cols.length; i++) {
            if (OpenableColumns.DISPLAY_NAME.equals(cols[i])) {
                row[i] = UPDATE_FILE;
            } else if (OpenableColumns.SIZE.equals(cols[i])) {
                row[i] = size;
            } else {
                row[i] = null;
            }
        }
        cursor.addRow(row);
        return cursor;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
