package com.tony.opengbox;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;

/** Runs in the separate test APK. Only the signed debug host can request
 * the two fixed synthetic images. No path or grant target is caller supplied. */
public class ShareGrantFixture extends ContentProvider {
    private static final String HOST = "com.tony.opengbox";
    private static final String SOURCE = "content://com.tony.opengbox.test.images/";
    private static final int READ = Intent.FLAG_GRANT_READ_URI_PERMISSION;
    @Override public boolean onCreate() { return true; }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        PackageManager pm = getContext().getPackageManager();
        if (!HOST.equals(getCallingPackage()) ||
                pm.checkSignatures(Binder.getCallingUid(), Process.myUid()) != PackageManager.SIGNATURE_MATCH) {
            throw new SecurityException();
        }
        if (!"prepare".equals(method) && !"release".equals(method)) throw new IllegalArgumentException();
        for (int i=1; i<=2; i++) {
            Uri uri = Uri.parse(SOURCE + i);
            File file = new File(getContext().getCacheDir(), "fixture-" + i + ".png");
            if ("release".equals(method)) {
                getContext().revokeUriPermission(HOST, uri, READ);
                if (file.exists() && !file.delete()) throw new IllegalStateException();
            } else {
                Bitmap bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888);
                bitmap.eraseColor(i == 1 ? Color.BLUE : Color.GREEN);
                try (FileOutputStream stream = new FileOutputStream(file)) {
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw new IOException();
                } catch (IOException error) {
                    throw new IllegalStateException(error);
                } finally { bitmap.recycle(); }
                getContext().grantUriPermission(HOST, uri, READ);
            }
        }
        Bundle result = new Bundle();
        result.putInt("uid", Process.myUid());
        return result;
    }
    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { throw new UnsupportedOperationException(); }
    @Override public String getType(Uri u) { return null; }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }

    public static final class Images extends ShareGrantFixture {
        @Override public Bundle call(String method, String arg, Bundle extras) { throw new UnsupportedOperationException(); }
        @Override public String getType(Uri u) { return "image/png"; }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            if ("r".equals(mode)) for (int i=1; i<=2; i++) {
                if (uri.equals(Uri.parse(SOURCE + i))) {
                    File file = new File(getContext().getCacheDir(), "fixture-" + i + ".png");
                    return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                }
            }
            throw new FileNotFoundException();
        }
    }
}
