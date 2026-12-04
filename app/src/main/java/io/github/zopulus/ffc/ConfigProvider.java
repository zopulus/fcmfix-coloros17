package io.github.zopulus.ffc;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;
import io.github.zopulus.ffc.stats.PushEvent;
import io.github.zopulus.ffc.stats.PushEventStore;
import io.github.zopulus.ffc.util.ConfigFile;
import io.github.zopulus.ffc.util.ConfigSchema;
import io.github.zopulus.ffc.util.ConfigCodec;
import io.github.zopulus.ffc.util.ConfigSnapshot;
import io.github.zopulus.ffc.util.IceboxUtils;
import io.github.zopulus.ffc.util.ProviderConfig;

/** Only the module, system server and the scoped Battery process can read configuration. */
public class ConfigProvider extends ContentProvider {
    private volatile int cachedBatteryUid = -1;

    @Override public boolean onCreate() {
        ModuleService.INSTANCE.bindXposedService(getContext());
        return true;
    }
    private boolean isBattery(int uid) {
        if (uid < 1000) return false;
        int cached = cachedBatteryUid;
        if (cached >= 1000) return cached == uid;
        try {
            int resolved = getContext().getPackageManager().getPackageUid("com.oplus.battery", 0);
            if (resolved >= 1000) cachedBatteryUid = resolved;
            return resolved == uid;
        } catch (Exception ignored) { return false; }
    }
    private void requireReader() {
        int uid = Binder.getCallingUid();
        if (uid != Process.myUid() && uid != Process.SYSTEM_UID && !isBattery(uid))
            throw new SecurityException("Configuration reader is not authorized");
    }
    @Override public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        requireReader();
        MatrixCursor data = new MatrixCursor(new String[]{"key", "value"});
        if (!"/config".equals(uri.getPath())) return data;
        try {
            String raw = ConfigFile.readRaw(getContext());
            ConfigCodec.fromJson(new org.json.JSONObject(raw));
            if (ConfigSchema.HOOK_SNAPSHOT.equals(selection)) {
                // The unmodified file carries the baseline needed to replay offline edits.
                data.addRow(new Object[]{ConfigSchema.HOOK_SNAPSHOT, raw});
            }
        } catch (Exception error) { android.util.Log.w("fcmfix", "Config file unavailable", error); }
        return data;
    }
    @Override public Bundle call(String method, String arg, Bundle extras) {
        if (PushEvent.RECORD.equals(method)) {
            if (Binder.getCallingUid() != Process.SYSTEM_UID) throw new SecurityException("Invalid statistics reporter");
            long identity = Binder.clearCallingIdentity();
            try {
                if (extras != null) {
                    PushEventStore store = PushEventStore.get(getContext());
                    store.updateLinkStatus(extras);
                    store.write(extras.getParcelableArrayList("events", Bundle.class));
                }
                return Bundle.EMPTY;
            } finally {
                Binder.restoreCallingIdentity(identity);
            }
        }
        if (ConfigSchema.METHOD_REPORT_HOOK_HEALTH.equals(method)) {
            requireReader();
            ModuleService.reportHookHealth(arg, extras == null ? null : extras.getStringArrayList("failedHooks"));
            return Bundle.EMPTY;
        }
        if ("newAppInstalled".equals(method)) {
            return io.github.zopulus.ffc.util.NewAppInstallStore.handle(getContext(), arg, extras);
        }
        requireReader();
        if ("activateFrozenApp".equals(method)) {
            if (Binder.getCallingUid() != Process.SYSTEM_UID || arg == null) throw new SecurityException("Invalid activation request");
            Bundle result = new Bundle();
            long deadline = extras == null ? 0 : extras.getLong("deadline", 0);
            long now = android.os.SystemClock.elapsedRealtime();
            if (now < 0 || deadline <= now || deadline - now > 1500) return result;
            long identity = Binder.clearCallingIdentity();
            try {
                result.putBoolean("enabled", IceboxUtils.activeAppBeforeDeadline(getContext(), arg, deadline, () -> {
                    ConfigSnapshot config = ConfigCodec.fromJson(ProviderConfig.latest(getContext(), extras, true));
                    return config.permitsIceBox(arg, extras.getLong("minimumRevision", 0));
                }));
            } catch (Exception error) { android.util.Log.w("fcmfix", "Frozen app activation failed", error); }
            finally { Binder.restoreCallingIdentity(identity); }
            return result;
        }
        return super.call(method, arg, extras);
    }
    @Override public String getType(Uri uri) { return null; }
    @Override public Uri insert(Uri uri, ContentValues values) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri uri, String selection, String[] args) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri uri, ContentValues values, String selection, String[] args) { throw new UnsupportedOperationException(); }
}
