package com.local.myledger;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.net.Uri;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.database.Cursor;
import com.getcapacitor.JSObject;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;

final class BackupWriter {
    private BackupWriter() {}

    static String filename(boolean csv) {
        return (csv ? "账单流水_" : "清爽记账_加密备份_") + System.currentTimeMillis() + (csv ? ".csv" : ".json");
    }

    @androidx.annotation.RequiresApi(29)
    static JSObject download(ContentResolver resolver, byte[] bytes) throws Exception {
        ContentValues row = new ContentValues();
        row.put(MediaStore.MediaColumns.DISPLAY_NAME, filename(false));
        row.put(MediaStore.MediaColumns.MIME_TYPE, "application/json");
        row.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/");
        row.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row);
        if (uri == null) throw new IOException("create");
        boolean published = false;
        try {
            writeVerified(resolver, uri, bytes);
            row.clear();
            row.put(MediaStore.MediaColumns.IS_PENDING, 0);
            if (resolver.update(uri, row, null, null) != 1) throw new IOException("publish");
            verify(resolver, uri, bytes);
            JSObject result = report(resolver, uri, bytes.length, true);
            published = true;
            return result;
        } finally {
            // Only remove this invocation's new entry. Never delete a user-selected document.
            if (!published) resolver.delete(uri, null, null);
        }
    }

    static void writeVerified(ContentResolver resolver, Uri uri, byte[] bytes) throws Exception {
        if (bytes.length == 0) throw new IOException("empty");
        try (OutputStream stream = resolver.openOutputStream(uri, "w")) {
            if (stream == null) throw new IOException("open");
            stream.write(bytes);
            stream.flush();
        }
        verify(resolver, uri, bytes);
    }

    private static void verify(ContentResolver resolver, Uri uri, byte[] bytes) throws Exception {
        try (InputStream stream = resolver.openInputStream(uri)) {
            if (stream == null) throw new IOException("read");
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int count = 0;
            byte[] buffer = new byte[16384];
            for (int n; (n = stream.read(buffer)) != -1;) {
                count += n;
                if (count > bytes.length) throw new IOException("length");
                digest.update(buffer, 0, n);
            }
            byte[] actual = digest.digest();
            if (count != bytes.length || !MessageDigest.isEqual(actual, digest.digest(bytes)))
                throw new IOException("verify");
        }
    }

    static JSObject report(ContentResolver resolver, Uri uri, int bytes, boolean downloads) {
        String name = "所选文件";
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && !cursor.isNull(0)) name = cursor.getString(0);
        } catch (RuntimeException ignored) { /* Some providers only support opening the document. */ }
        JSObject result = new JSObject();
        result.put("bytes", bytes);
        result.put("location", (downloads ? "Download/" : "") + name);
        return result;
    }
}
