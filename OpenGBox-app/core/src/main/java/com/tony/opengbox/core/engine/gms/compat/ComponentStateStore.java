package com.tony.opengbox.core.engine.gms.compat;

import java.io.*;
import java.util.Properties;

/** Fresh disk reads and a shared file lock keep guest processes in agreement. */
public final class ComponentStateStore {
    private static final Object PROCESS_LOCK = new Object();
    private final File directory;

    public ComponentStateStore(File directory) { this.directory = directory; }

    int get(String key) { return access(key, null, null); }
    void set(String key, int value) { access(key, value, null); }
    public void removePackage(String packageName) { access("", null, packageName + "/"); }

    private int access(String key, Integer value, String removePrefix) {
        synchronized (PROCESS_LOCK) {
            if (!directory.isDirectory() && !directory.mkdirs()) {
                throw new IllegalStateException("Cannot create component state directory");
            }
            File data = new File(directory, "states.xml");
            android.util.AtomicFile atomic = new android.util.AtomicFile(data);
            try (RandomAccessFile guard = new RandomAccessFile(new File(directory, "lock"), "rw");
                 java.nio.channels.FileLock ignored = guard.getChannel().lock()) {
                Properties states = new Properties();
                try (InputStream in = atomic.openRead()) { states.loadFromXML(in); }
                catch (FileNotFoundException absent) { /* First use. */ }
                if (value != null || removePrefix != null) {
                    if (removePrefix != null) {
                        states.keySet().removeIf(candidate -> candidate.toString().startsWith(removePrefix));
                    } else if (value == 0) states.remove(key);
                    else states.setProperty(key, value.toString());
                    FileOutputStream out = atomic.startWrite();
                    try {
                        states.storeToXML(out, "Virtual component enabled states");
                        atomic.finishWrite(out);
                    } catch (IOException failure) {
                        atomic.failWrite(out);
                        throw failure;
                    }
                }
                return Integer.parseInt(states.getProperty(key, "0"));
            } catch (IOException failure) {
                throw new IllegalStateException("Cannot access component state", failure);
            }
        }
    }
}
