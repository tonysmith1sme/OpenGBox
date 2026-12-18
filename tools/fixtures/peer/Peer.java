package com.tony.opengbox.peer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import java.io.File;
import java.io.IOException;

/** Test-only APK. No permissions, network, storage input or caller-supplied file names. */
public class Peer extends ContentProvider {
    private int starts;

    @Override public boolean onCreate() {
        starts++;
        try {
            new File(getContext().getFilesDir(), "started-" + getClass().getSimpleName()).createNewFile();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return true;
    }

    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (!"probe".equals(method)) throw new UnsupportedOperationException();
        Bundle result = new Bundle();
        result.putString("owner", getContext().getPackageName());
        result.putString("path", getContext().getFilesDir().getAbsolutePath());
        result.putInt("starts", starts);
        result.putInt("instance", System.identityHashCode(this));
        return result;
    }

    @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) { return null; }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u, String s, String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u, ContentValues v, String s, String[] a) { throw new UnsupportedOperationException(); }

    public static final class Public extends Peer {}
    public static final class Private extends Peer {}
    public static final class Disabled extends Peer {}
    public static final class Protected extends Peer {}
    public static final class Separate extends Peer {}
    public static final class PathBound extends Peer {}
    public static final class Worker extends Peer {}
}
