package com.tony.opengbox.peer;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Intent;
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
        result.putInt("pid", android.os.Process.myPid());
        if (android.os.Build.VERSION.SDK_INT >= 28) result.putString("process", android.app.Application.getProcessName());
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
    public static final class Worker extends Peer {
        @Override public Bundle call(String method, String arg, Bundle extras) {
            if ("signal".equals(method)) {
                Uri root = Uri.parse("content://" + getContext().getPackageName() + ".worker/items");
                Uri child = root.buildUpon().appendPath("a b").appendQueryParameter("n", "1").build();
                getContext().getContentResolver().notifyChange(child, null, 0);
                getContext().getContentResolver().notifyChange(root, null, 0);
                return Bundle.EMPTY;
            }
            return super.call(method, arg, extras);
        }

        @Override public Cursor query(Uri u, String[] p, String s, String[] a, String o) {
            if (!"/items".equals(u.getPath())) throw new IllegalArgumentException();
            android.database.MatrixCursor rows = new android.database.MatrixCursor(new String[]{"item", "pid"});
            rows.addRow(new Object[]{"blue", android.os.Process.myPid()});
            rows.addRow(new Object[]{"green", android.os.Process.myPid()});
            return rows;
        }
    }

    private static void report(android.content.Context context, String name, android.os.ResultReceiver reply,
                               String marker) {
        Bundle data = new Bundle();
        data.putString("owner", context.getPackageName());
        data.putString("path", context.getFilesDir().getAbsolutePath());
        data.putString("name", name);
        data.putString("marker", marker);
        data.putInt("pid", android.os.Process.myPid());
        reply.send(1, data);
    }

    public static class Page extends android.app.Activity {
        @Override protected void onCreate(Bundle state) {
            super.onCreate(state);
            Intent call = getIntent();
            report(getApplicationContext(), getClass().getSimpleName(), call.getParcelableExtra("reply"),
                call.getStringExtra("marker"));
            finish();
        }
    }
    public static class Receiver extends android.content.BroadcastReceiver {
        @Override public void onReceive(android.content.Context context, Intent call) {
            report(context, getClass().getSimpleName(), call.getParcelableExtra("reply"), call.getStringExtra("marker"));
        }
    }
    public static final class WorkerEndpoint extends android.app.Service {
        private android.os.ResultReceiver reply;
        private String marker;

        private void emit(String step, int id) {
            Bundle data = new Bundle();
            data.putString("step", step);
            data.putString("marker", marker);
            data.putInt("id", id);
            data.putInt("pid", android.os.Process.myPid());
            data.putInt("identity", System.identityHashCode(this));
            data.putString("path", getFilesDir().getAbsolutePath());
            data.putBoolean("main", android.os.Looper.myLooper() == getMainLooper());
            if (android.os.Build.VERSION.SDK_INT >= 28) {
                data.putString("process", android.app.Application.getProcessName());
            }
            reply.send(11, data);
        }

        @Override public int onStartCommand(Intent request, int flags, int startId) {
            reply = request.getParcelableExtra("reply");
            marker = request.getStringExtra("marker");
            emit("start", startId);
            return START_NOT_STICKY;
        }
        @Override public android.os.IBinder onBind(Intent request) {
            emit("bind", 0);
            return new android.os.Binder();
        }
        @Override public boolean onUnbind(Intent request) {
            emit("unbind", 0);
            return false;
        }
        @Override public void onDestroy() {
            emit("destroy", 0);
            super.onDestroy();
        }
    }

    public static class Endpoint extends android.app.Service {
        @Override public android.os.IBinder onBind(Intent call) {
            return new android.os.Messenger(new android.os.Handler(getMainLooper(), message -> {
                Bundle data = message.getData();
                report(getApplicationContext(), getClass().getSimpleName(), data.getParcelable("reply"),
                    data.getString("marker"));
                return true;
            })).getBinder();
        }
    }

    public static final class PrivatePage extends Page {}
    public static final class ProtectedPage extends Page {}
    public static final class DisabledPage extends Page {}
    public static final class PrivateReceiver extends Receiver {}
    public static final class ProtectedReceiver extends Receiver {}
    public static final class DisabledReceiver extends Receiver {}
    public static final class PrivateEndpoint extends Endpoint {}
    public static final class ProtectedEndpoint extends Endpoint {}
    public static final class DisabledEndpoint extends Endpoint {}
}
