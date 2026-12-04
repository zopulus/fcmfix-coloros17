package io.github.zopulus.ffc.xposed;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Process;
import android.os.SystemClock;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.zopulus.ffc.stats.GmsBroadcastDiagnostics;
import io.github.zopulus.ffc.stats.PushEvent;

/** Bounded, best-effort telemetry from system_server. Provider I/O runs on a dedicated thread. */
final class PushEventReporter {
    private static final int MAX_PENDING = 256;
    private static final int MAX_REPORTED_CACHE = 512;
    private static final int FLUSH_DELAY_MS = 1000;
    private static final long BACKGROUND_DIAGNOSTICS_INTERVAL_MS = 15 * 60_000L;
    private static final long OBSERVATION_CHECKPOINT_MS = 30 * 60_000L;
    private static final long DIAGNOSTICS_SETTLE_MS = 3500L;
    private static final long UI_DIAGNOSTICS_COOLDOWN_MS = 2000L;
    private static final long UI_SETTLE_MS = 250L;

    private static final ArrayDeque<Event> pending = new ArrayDeque<>();
    private static final LinkedHashMap<String, Long> reportedDiagnostics =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Long> eldest) {
                    return size() > MAX_REPORTED_CACHE;
                }
            };
    private static final String bootKey = UUID.randomUUID().toString();
    private static final ScheduledThreadPoolExecutor worker = new ScheduledThreadPoolExecutor(1, task -> {
        Thread thread = new Thread(() -> {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
            task.run();
        }, "fcmfix-push-statistics");
        thread.setDaemon(true);
        return thread;
    });

    static {
        worker.setRemoveOnCancelPolicy(true);
        worker.setKeepAliveTime(30L, TimeUnit.SECONDS);
        worker.allowCoreThreadTimeOut(true);
    }

    private static boolean scheduled;
    private static boolean pendingUiRefresh;
    private static volatile Context systemContext;
    private static ScheduledFuture<?> diagnosticsFuture;
    private static long diagnosticsDueElapsed = Long.MAX_VALUE;
    private static long lastDiagnostics = -BACKGROUND_DIAGNOSTICS_INTERVAL_MS;
    private static long lastPersistedObservationAt;
    private static Boolean lastObservedConnection;

    private PushEventReporter() {}

    /** Only called for the trusted, outer broadcast entry point. */
    static void broadcast(Context context, String target, Intent intent,
                          long time, boolean failed, Object result) {
        if (context == null) return;
        try {
            String type = intent.getStringExtra("message_type");
            if (type != null && !"gcm".equals(type)) return;
            String id = intent.getStringExtra("google.message_id");
            if (id == null || id.isEmpty()) id = intent.getStringExtra("message_id");
            if (id != null && (id.isEmpty() || id.length() > 256)) id = null;
            // A framework success code only describes the broadcast request.
            int outcome = failed ? -1 : result instanceof Integer code ? (code == 0 ? 1 : -1) : 0;
            enqueue(context, new Event(time, PushEvent.BROADCAST, target, id, outcome, -1, false));
        } catch (RuntimeException ignored) {
            // Malformed optional extras must never change delivery.
        }
    }

    private static synchronized void enqueue(Context context, Event event) {
        if (systemContext == null && context != null) systemContext = context;
        if (systemContext == null) return;
        if (pending.size() == MAX_PENDING) pending.removeFirst();
        pending.addLast(event);
        if (!scheduled) {
            scheduled = true;
            worker.schedule(PushEventReporter::flush, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS);
        }
        if (!event.diagnostics) requestDiagnostics(systemContext, true);
    }

    static void requestDiagnostics(Context context, boolean immediateEvent) {
        scheduleDiagnostics(context,
                immediateEvent ? DIAGNOSTICS_SETTLE_MS : BACKGROUND_DIAGNOSTICS_INTERVAL_MS,
                DIAGNOSTICS_SETTLE_MS);
    }

    static void requestUiRefresh(Context context, boolean resetCache) {
        synchronized (PushEventReporter.class) {
            if (resetCache) clearDiagnosticCache();
            pendingUiRefresh = true;
            scheduleDiagnostics(context, UI_DIAGNOSTICS_COOLDOWN_MS, UI_SETTLE_MS);
        }
    }

    static void requestUiRefresh(Context context) {
        requestUiRefresh(context, false);
    }

    private static synchronized void scheduleDiagnostics(Context context, long minIntervalMs, long settleMs) {
        if (context == null) return;
        if (systemContext == null) systemContext = context;
        long nowElapsed = SystemClock.elapsedRealtime();
        long untilAllowed = minIntervalMs - (nowElapsed - lastDiagnostics);
        long delay = Math.max(settleMs, untilAllowed);
        long targetElapsed = nowElapsed + delay;
        if (diagnosticsFuture != null) {
            if (targetElapsed >= diagnosticsDueElapsed - 200L) return;
            diagnosticsFuture.cancel(false);
        }
        diagnosticsDueElapsed = targetElapsed;
        diagnosticsFuture = worker.schedule(PushEventReporter::readDiagnostics, delay, TimeUnit.MILLISECONDS);
    }

    private static void readDiagnostics() {
        final boolean uiRefresh;
        synchronized (PushEventReporter.class) {
            diagnosticsFuture = null;
            diagnosticsDueElapsed = Long.MAX_VALUE;
            lastDiagnostics = SystemClock.elapsedRealtime();
            uiRefresh = pendingUiRefresh;
            pendingUiRefresh = false;
        }
        String dump = GmsBroadcastDump.read();
        int complete = dump.lastIndexOf('\n');
        if (complete < 0) {
            if (uiRefresh) sendLinkStatusOnly(0L, 0);
            return;
        }
        long now = System.currentTimeMillis();
        long bootAt = now - SystemClock.elapsedRealtime();
        long since = Math.max(bootAt - 2000L, now - PushEvent.HISTORY_MS);
        GmsBroadcastDiagnostics.Snapshot parsed =
                GmsBroadcastDiagnostics.parse(dump, complete, since, now, ZoneId.systemDefault());

        ArrayList<Event> batch = new ArrayList<>();
        for (GmsBroadcastDiagnostics.Delivery delivery : parsed.deliveries()) {
            int outcome = delivery.successful() ? 1 : -1;
            long signature = ((long) (outcome + 2) << 32) | (delivery.broadcastMillis() & 0xFFFFFFFFL);
            String cacheKey = "d:" + delivery.app() + "\n" + delivery.messageId();
            if (shouldReportDiagnostic(cacheKey, signature)) {
                batch.add(new Event(delivery.time(), PushEvent.BROADCAST, delivery.app(),
                        delivery.messageId(), outcome, delivery.broadcastMillis(), true));
            }
        }
        if (parsed.connectedAtObservation() != null || !parsed.transitions().isEmpty()) {
            Long prevBoot = peekReportedDiagnostic("b:connection-boundary");
            if (prevBoot == null || Math.abs(prevBoot - bootAt) > 2000L) {
                markReportedDiagnostic("b:connection-boundary", bootAt);
                batch.add(new Event(bootAt, PushEvent.CONNECTION_BOUNDARY, null, "connection-boundary", 0, -1, true));
            }
        }
        for (GmsBroadcastDiagnostics.Connection transition : parsed.transitions()) {
            int kind = transition.connected() ? PushEvent.CONNECTION_ESTABLISHED : PushEvent.CONNECTION_CLOSED;
            String key = "connection-" + kind + "-" + transition.time();
            if (shouldReportDiagnostic("c:" + key, transition.time())) {
                batch.add(new Event(transition.time(), kind, null, key, 0, -1, true));
            }
        }
        Boolean connected = parsed.connectedAtObservation();
        int connState = 0;
        if (connected != null) {
            connState = connected ? 1 : -1;
            boolean checkpointDue;
            synchronized (PushEventReporter.class) {
                boolean stateChanged = !connected.equals(lastObservedConnection);
                if (stateChanged) {
                    batch.add(new Event(now, PushEvent.CONNECTION_OBSERVED, null, "connection-state-" + now, connState, -1, true));
                    lastObservedConnection = connected;
                }
                checkpointDue = stateChanged || !batch.isEmpty()
                        || lastPersistedObservationAt == 0L
                        || Math.abs(now - lastPersistedObservationAt) >= OBSERVATION_CHECKPOINT_MS;
                if (checkpointDue) lastPersistedObservationAt = now;
            }
            if (checkpointDue) {
                batch.add(new Event(now, PushEvent.CONNECTION_OBSERVED, null, "connection-observation", connState, -1, true));
            }
        }
        enqueueDiagnosticsBatch(batch, uiRefresh, now, connState);
    }

    private static void enqueueDiagnosticsBatch(ArrayList<Event> items, boolean uiRefresh,
                                                long observedAt, int connState) {
        if (systemContext == null) return;
        if (items.isEmpty()) {
            if (uiRefresh) sendLinkStatusOnly(observedAt, connState);
            return;
        }
        synchronized (PushEventReporter.class) {
            for (Event event : items) {
                if (pending.size() == MAX_PENDING) pending.removeFirst();
                pending.addLast(event);
            }
        }
        flushBatch(observedAt, connState);
    }

    private static synchronized Long peekReportedDiagnostic(String key) {
        return reportedDiagnostics.get(key);
    }

    private static synchronized void markReportedDiagnostic(String key, long signature) {
        reportedDiagnostics.put(key, signature);
    }

    private static synchronized boolean shouldReportDiagnostic(String key, long signature) {
        Long previous = reportedDiagnostics.get(key);
        if (previous != null && previous == signature) return false;
        reportedDiagnostics.put(key, signature);
        return true;
    }

    private static synchronized void clearDiagnosticCache() {
        reportedDiagnostics.clear();
        lastObservedConnection = null;
        lastPersistedObservationAt = 0L;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    private static void flush() {
        flushBatch(0L, 0);
    }

    private static void flushBatch(long observedAt, int connState) {
        ArrayList<Event> events = new ArrayList<>(PushEvent.BATCH_SIZE);
        synchronized (PushEventReporter.class) {
            while (events.size() < PushEvent.BATCH_SIZE && !pending.isEmpty()) events.add(pending.removeFirst());
            scheduled = !pending.isEmpty();
            if (scheduled) worker.execute(PushEventReporter::flush);
        }
        if (events.isEmpty()) return;
        MessageDigest digest = newSha256();
        ArrayList<Bundle> batch = new ArrayList<>(events.size());
        for (Event event : events) batch.add(event.toBundle(digest));
        Bundle extras = new Bundle();
        extras.putParcelableArrayList("events", batch);
        WifiHeartbeatFix.attachLinkStatus(systemContext, extras);
        if (observedAt > 0L && connState != 0) {
            extras.putLong("observedAt", observedAt);
            extras.putInt("connectionState", connState);
        }
        send(extras, true);
    }

    private static void sendLinkStatusOnly(long observedAt, int connState) {
        if (systemContext == null) return;
        Bundle extras = new Bundle();
        WifiHeartbeatFix.attachLinkStatus(systemContext, extras);
        if (observedAt > 0L && connState != 0) {
            extras.putLong("observedAt", observedAt);
            extras.putInt("connectionState", connState);
        }
        send(extras, false);
    }

    private static void send(Bundle extras, boolean retry) {
        try {
            Bundle result = systemContext.getContentResolver().call(PushEvent.URI, PushEvent.RECORD, null, extras);
            if (result != null) return;
        } catch (RuntimeException ignored) {
            // Provider may be unavailable before unlock or while being updated.
        }
        if (retry) {
            worker.schedule(() -> send(extras, false), 3, TimeUnit.SECONDS);
        } else {
            // Allow future diagnostics passes to backfill SQLite if delivery failed across retry.
            clearDiagnosticCache();
        }
    }

    private record Event(long time, int kind, String app, String messageId, int outcome,
                         long broadcastMillis, boolean diagnostics) {
        Bundle toBundle(MessageDigest digest) {
            Bundle event = new Bundle();
            event.putString("id", eventId(digest));
            event.putLong("time", time);
            event.putInt("kind", kind);
            event.putString("app", app);
            event.putInt("result", outcome);
            event.putLong("broadcast_ms", broadcastMillis);
            event.putBoolean("diagnostics", diagnostics);
            return event;
        }

        private String eventId(MessageDigest digest) {
            if (messageId == null || digest == null) return UUID.randomUUID().toString();
            digest.reset();
            String scopedId = bootKey + "\n" + app + "\n" + messageId;
            return HexFormat.of().formatHex(digest.digest(scopedId.getBytes(StandardCharsets.UTF_8)));
        }
    }
}
