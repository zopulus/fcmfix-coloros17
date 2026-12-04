package io.github.zopulus.ffc.stats;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.os.Bundle;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

public final class PushEventStore extends SQLiteOpenHelper {
    private static final int MAX_ROWS = 4096;
    private static final long CLOCK_SKEW_TOLERANCE_MS = 5000L;
    private static final long PRUNE_INTERVAL_MS = 5 * 60_000L;
    private static final String TABLE = "events";
    private static final String PREFS_NAME = "push_statistics";
    private static final String KEY_CLEARED_AT = "cleared_at";
    private static final String TRACKED_KINDS = "(kind = " + PushEvent.BROADCAST
            + " OR kind BETWEEN " + PushEvent.CONNECTION_ESTABLISHED + " AND " + PushEvent.CONNECTION_BOUNDARY + ")";
    private static PushEventStore instance;
    private final SharedPreferences metaPrefs;
    private final CopyOnWriteArrayList<Runnable> observers = new CopyOnWriteArrayList<>();
    private final AtomicLong writeSequence = new AtomicLong(1L);
    private volatile long lastPruneAt;
    private volatile long clearedAt;
    private volatile LinkStatus linkStatus = new LinkStatus(-1, true, 0, 0L, 0);

    public record LinkStatus(int transport, boolean heartbeatEnabled, int heartbeatTier,
                             long observedAt, int connectionState) {}

    public static synchronized PushEventStore get(Context context) {
        if (instance == null) instance = new PushEventStore(context.getApplicationContext());
        return instance;
    }

    private PushEventStore(Context context) {
        super(context, new File(context.getNoBackupFilesDir(), "push-statistics.db").getPath(), null, 3);
        setWriteAheadLoggingEnabled(true);
        metaPrefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
        clearedAt = metaPrefs.getLong(KEY_CLEARED_AT, 0L);
    }

    @Override public void onConfigure(SQLiteDatabase db) {
        super.onConfigure(db);
        try (Cursor ignored = db.rawQuery("PRAGMA journal_size_limit = 65536", null)) {
            // Cap persistent WAL file size at 64 KB instead of Android's 512 KB default.
        }
    }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE events (id TEXT PRIMARY KEY NOT NULL, time INTEGER NOT NULL, "
                + "kind INTEGER NOT NULL, app TEXT, result INTEGER NOT NULL, "
                + "broadcast_ms INTEGER NOT NULL DEFAULT -1, diagnostics INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE INDEX events_time ON events(time)");
    }

    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion >= 1 && oldVersion < 3) {
            Set<String> columns = existingColumns(db);
            if (columns.contains("id")) {
                if (!columns.contains("broadcast_ms")) {
                    db.execSQL("ALTER TABLE events ADD COLUMN broadcast_ms INTEGER NOT NULL DEFAULT -1");
                }
                if (!columns.contains("diagnostics")) {
                    db.execSQL("ALTER TABLE events ADD COLUMN diagnostics INTEGER NOT NULL DEFAULT 0");
                }
                return;
            }
        }
        recreate(db);
    }

    @Override public void onDowngrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        recreate(db);
    }

    private static Set<String> existingColumns(SQLiteDatabase db) {
        Set<String> names = new HashSet<>();
        try (Cursor cursor = db.rawQuery("PRAGMA table_info(" + TABLE + ")", null)) {
            int nameIndex = cursor.getColumnIndex("name");
            while (nameIndex >= 0 && cursor.moveToNext()) {
                names.add(cursor.getString(nameIndex));
            }
        }
        return names;
    }

    private void recreate(SQLiteDatabase db) {
        db.execSQL("DROP TABLE IF EXISTS " + TABLE);
        onCreate(db);
    }

    public void addObserver(Runnable observer) {
        observers.add(observer);
    }

    public void removeObserver(Runnable observer) {
        observers.remove(observer);
    }

    public long writeSequence() {
        return writeSequence.get();
    }

    public LinkStatus linkStatus() {
        return linkStatus;
    }

    public void updateLinkStatus(Bundle extras) {
        if (extras == null || !extras.containsKey("transport")) return;
        LinkStatus current = linkStatus;
        long observedAt = extras.containsKey("observedAt")
                ? extras.getLong("observedAt", 0L) : current.observedAt();
        int connectionState = extras.containsKey("connectionState")
                ? extras.getInt("connectionState", 0) : current.connectionState();
        LinkStatus next = new LinkStatus(
                extras.getInt("transport", -1),
                extras.getBoolean("heartbeatEnabled", true),
                extras.getInt("heartbeatTier", 0),
                observedAt,
                connectionState);
        if (!next.equals(current)) {
            linkStatus = next;
            observers.forEach(Runnable::run);
        }
    }

    public void clear() {
        long now = System.currentTimeMillis();
        clearedAt = now;
        metaPrefs.edit().putLong(KEY_CLEARED_AT, now).apply();
        LinkStatus current = linkStatus;
        linkStatus = new LinkStatus(current.transport(), current.heartbeatEnabled(), current.heartbeatTier(), 0L, 0);
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            db.delete(TABLE, null, null);
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        try (Cursor ignored = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) {
            // Reclaim WAL space immediately when user clears statistics.
        }
        writeSequence.incrementAndGet();
        observers.forEach(Runnable::run);
    }

    public void write(ArrayList<Bundle> batch) {
        if (batch == null || batch.isEmpty() || batch.size() > PushEvent.BATCH_SIZE) return;
        long now = System.currentTimeMillis();
        long minTime = clearedAt;
        if (minTime > now + CLOCK_SKEW_TOLERANCE_MS) {
            minTime = now;
            clearedAt = now;
            metaPrefs.edit().putLong(KEY_CLEARED_AT, now).apply();
        }
        SQLiteDatabase db = getWritableDatabase();
        boolean changed = false;
        db.beginTransaction();
        try {
            for (Bundle event : batch) changed |= insert(db, event, now, minTime);
            if (now - lastPruneAt >= PRUNE_INTERVAL_MS) {
                lastPruneAt = now;
                changed |= db.delete(TABLE, "time < ?", new String[]{Long.toString(now - PushEvent.HISTORY_MS)}) > 0;
                if (DatabaseUtils.queryNumEntries(db, TABLE) > MAX_ROWS) {
                    db.execSQL("DELETE FROM events WHERE rowid IN "
                            + "(SELECT rowid FROM events ORDER BY time DESC, rowid DESC LIMIT -1 OFFSET " + MAX_ROWS + ")");
                    changed = true;
                }
            }
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
        if (changed) {
            writeSequence.incrementAndGet();
            observers.forEach(Runnable::run);
        }
    }

    private static boolean insert(SQLiteDatabase db, Bundle event, long now, long minTime) {
        if (event == null) return false;
        String id = event.getString("id");
        long time = event.getLong("time");
        int kind = event.getInt("kind");
        String app = event.getString("app");
        int result = event.getInt("result");
        if (id == null || id.length() > 65
                || time < now - PushEvent.HISTORY_MS || time > now + CLOCK_SKEW_TOLERANCE_MS
                || (kind != PushEvent.CONNECTION_BOUNDARY && time < minTime)
                || (kind != PushEvent.BROADCAST &&
                    (kind < PushEvent.CONNECTION_ESTABLISHED || kind > PushEvent.CONNECTION_BOUNDARY))) return false;
        if (kind == PushEvent.BROADCAST && (app == null || app.isEmpty() || app.length() > 255)) return false;

        long clampedTime = Math.min(time, now);
        ContentValues values = new ContentValues(7);
        values.put("id", id);
        values.put("time", clampedTime);
        values.put("kind", kind);
        values.put("app", kind == PushEvent.BROADCAST ? app : null);
        values.put("result", result);
        boolean diagnostics = event.getBoolean("diagnostics");
        long broadcastMillis = diagnostics ? event.getLong("broadcast_ms", -1) : -1;
        values.put("broadcast_ms", broadcastMillis);
        values.put("diagnostics", diagnostics ? 1 : 0);
        if (db.insertWithOnConflict(TABLE, null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1) return true;
        if (kind == PushEvent.CONNECTION_OBSERVED) {
            return db.update(TABLE, values, "id = ? AND time < ?", new String[]{id, Long.toString(clampedTime)}) > 0;
        }
        if (kind == PushEvent.CONNECTION_BOUNDARY) {
            return db.update(TABLE, values, "id = ? AND ABS(time - ?) > 2000",
                    new String[]{id, Long.toString(clampedTime)}) > 0;
        }
        if (kind != PushEvent.BROADCAST || result == 0) return false;

        ContentValues outcome = new ContentValues(3);
        outcome.put("result", result);
        if (diagnostics) {
            outcome.put("diagnostics", 1);
            outcome.put("broadcast_ms", broadcastMillis);
            return db.update(TABLE, outcome, "id = ? AND (diagnostics = 0 OR result <> ? OR broadcast_ms <> ?)",
                    new String[]{id, Integer.toString(result), Long.toString(broadcastMillis)}) > 0;
        }

        // A framework result may refine a pending result until GMS provides the final outcome.
        String prior = result == 1 ? "result != 1" : "result = 0";
        return db.update(TABLE, outcome, "id = ? AND diagnostics = 0 AND " + prior, new String[]{id}) > 0;
    }

    public Cursor read(long now) {
        return getReadableDatabase().query(TABLE, new String[]{"time", "kind", "app",
                        "CASE WHEN diagnostics = 0 AND result = 1 THEN 0 ELSE result END", "broadcast_ms"},
                TRACKED_KINDS + " AND time >= ? AND time <= ?",
                new String[]{Long.toString(now - PushEvent.HISTORY_MS), Long.toString(now)},
                null, null, "time DESC, rowid DESC", Integer.toString(MAX_ROWS));
    }
}
