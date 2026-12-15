package io.github.zopulus.ffc.util;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** Provider and activity share this lock; readers never restore a backup during a write. */
public final class ConfigFile {
    private static String cachedValidatedRaw;
    private static long cachedLastModified = -1L;
    private static long cachedLength = -1L;

    private ConfigFile() {}
    public static synchronized String readRaw(Context context) throws Exception {
        AtomicFile atomic = file(context);
        if (isCacheCoherent(atomic.getBaseFile())) return cachedValidatedRaw;
        invalidateCache();
        return new String(atomic.readFully(), StandardCharsets.UTF_8);
    }
    public static synchronized String readValidatedRaw(Context context) throws Exception {
        AtomicFile atomic = file(context);
        File base = atomic.getBaseFile();
        if (isCacheCoherent(base)) return cachedValidatedRaw;
        invalidateCache();
        String raw = new String(atomic.readFully(), StandardCharsets.UTF_8);
        ConfigCodec.fromJson(new JSONObject(raw));
        rememberValidatedCache(base, raw);
        return raw;
    }
    public static synchronized JSONObject read(Context context) throws Exception {
        return new JSONObject(readRaw(context));
    }
    /** Bootstrap only a missing file; preserve existing data and AtomicFile backups. */
    public static synchronized boolean initializeIfMissing(Context context, JSONObject defaults) throws Exception {
        File base = file(context).getBaseFile();
        if (base.exists() || new File(base.getPath() + ".bak").exists()) return false;
        write(context, defaults);
        return true;
    }
    public static synchronized void write(Context context, JSONObject json) throws Exception {
        String raw = json.toString();
        AtomicFile file = file(context);
        FileOutputStream output = null;
        try {
            output = file.startWrite();
            output.write(raw.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(output);
            try {
                ConfigCodec.fromJson(json);
                rememberValidatedCache(file.getBaseFile(), raw);
            } catch (Exception invalid) {
                invalidateCache();
            }
        } catch (Exception error) {
            invalidateCache();
            if (output != null) file.failWrite(output);
            throw error;
        }
    }
    private static boolean isCacheCoherent(File base) {
        if (cachedValidatedRaw == null || cachedLastModified <= 0L || cachedLength < 0L) return false;
        File backup = new File(base.getPath() + ".bak");
        return !backup.exists()
                && base.length() == cachedLength
                && base.lastModified() == cachedLastModified;
    }
    private static void rememberValidatedCache(File base, String raw) {
        long modified = base.lastModified();
        long length = base.length();
        if (modified > 0L && length >= 0L) {
            cachedValidatedRaw = raw;
            cachedLastModified = modified;
            cachedLength = length;
        } else {
            invalidateCache();
        }
    }
    private static void invalidateCache() {
        cachedValidatedRaw = null;
        cachedLastModified = -1L;
        cachedLength = -1L;
    }
    private static AtomicFile file(Context context) {
        return new AtomicFile(new File(context.getFilesDir(), "config.json"));
    }
}
