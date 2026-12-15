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

    // Worker-only queue. Keep stable IDs until the provider acknowledges the transaction.
    private static final ArrayDeque<Bundle> outbox = new ArrayDeque<>();
    private static long retryAfter;
    private static long retryDelay;
    private static long observationTime;
    private static int observationState;
    private static boolean scheduled;
    private static boolean pendingUiRefresh;
    private static volatile Context systemContext;
    private static ScheduledFuture<?> diagnosticsFuture;
    private static ScheduledFuture<?> reconnectFollowUp;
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
        if (systemContext == null) systemContext = context;
        if (pending.size() == MAX_PENDING) pending.removeFirst();
        pending.addLast(event);
        if (!scheduled) {
            scheduled = true;
            worker.schedule(PushEventReporter::flush, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS);
        }
        requestDiagnostics(systemContext, true);
    }

    static void requestDiagnostics(Context context, boolean immediateEvent) {
        scheduleDiagnostics(context,
                immediateEvent ? DIAGNOSTICS_SETTLE_MS : BACKGROUND_DIAGNOSTICS_INTERVAL_MS,
                DIAGNOSTICS_SETTLE_MS);
    }

    static void onManagerRefresh(Context context, boolean resetCache) {
        worker.execute(() -> {
            if (resetCache) {
                reportedDiagnostics.clear();
                lastObservedConnection = null;
                lastPersistedObservationAt = 0L;
                observationTime = 0L;
            }
            retryAfter = 0;
            retryDelay = 0;
            if (!outbox.isEmpty()) drain(false);
        });
        requestUiRefresh(context);
    }

    static synchronized void requestUiRefresh(Context context) {
        pendingUiRefresh = true;
        scheduleDiagnostics(context, UI_DIAGNOSTICS_COOLDOWN_MS, UI_SETTLE_MS);
    }

    static synchronized void refreshAfterReconnect(Context context) {
        requestUiRefresh(context);
        // Queue the follow-up only after the first sample has had time to run.
        if (reconnectFollowUp != null) reconnectFollowUp.cancel(false);
        reconnectFollowUp = worker.schedule(() -> requestUiRefresh(context),
                DIAGNOSTICS_SETTLE_MS, TimeUnit.MILLISECONDS);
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
            if (uiRefresh) drain(true);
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
            Long prevBoot = reportedDiagnostics.get("b:connection-boundary");
            if (prevBoot == null || Math.abs(prevBoot - bootAt) > 2000L) {
                reportedDiagnostics.put("b:connection-boundary", bootAt);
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
        if (connected != null) {
            observationTime = now;
            observationState = connected ? 1 : -1;
            if (!connected.equals(lastObservedConnection)) {
                batch.add(new Event(now, PushEvent.CONNECTION_OBSERVED, null,
                        "connection-state-" + now, observationState, -1, true));
                lastObservedConnection = connected;
            }
            if (!batch.isEmpty() || lastPersistedObservationAt == 0L
                    || Math.abs(now - lastPersistedObservationAt) >= OBSERVATION_CHECKPOINT_MS) {
                lastPersistedObservationAt = now;
                batch.add(new Event(now, PushEvent.CONNECTION_OBSERVED, null,
                        "connection-observation", observationState, -1, true));
            }
        }
        if (!batch.isEmpty()) sendEvents(batch);
        else if (uiRefresh || !outbox.isEmpty()) drain(uiRefresh);
    }

    private static boolean shouldReportDiagnostic(String key, long signature) {
        Long previous = reportedDiagnostics.get(key);
        if (previous != null && previous == signature) return false;
        reportedDiagnostics.put(key, signature);
        return true;
    }

    private static MessageDigest newSha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException unavailable) {
            return null;
        }
    }

    private static void flush() {
        ArrayList<Event> events;
        synchronized (PushEventReporter.class) {
            events = new ArrayList<>(pending);
            pending.clear();
            scheduled = false;
        }
        sendEvents(events);
    }

    private static void sendEvents(ArrayList<Event> events) {
        MessageDigest digest = newSha256();
        for (Event event : events) {
            if (outbox.size() == MAX_REPORTED_CACHE) outbox.removeFirst();
            outbox.addLast(event.toBundle(digest));
        }
        drain(false);
    }

    private static void drain(boolean refresh) {
        if (SystemClock.elapsedRealtime() < retryAfter || (outbox.isEmpty() && !refresh)) return;
        Bundle status = new Bundle();
        WifiHeartbeatFix.attachLinkStatus(systemContext, status);
        if (observationTime > 0L) {
            status.putLong("observedAt", observationTime);
            status.putInt("connectionState", observationState);
        }
        do {
            int count = Math.min(outbox.size(), PushEvent.BATCH_SIZE);
            Bundle extras = new Bundle(status);
            if (count > 0) {
                ArrayList<Bundle> batch = new ArrayList<>(count);
                for (Bundle event : outbox) {
                    batch.add(event);
                    if (batch.size() == count) break;
                }
                extras.putParcelableArrayList("events", batch);
            }
            if (!send(extras)) {
                // One short retry per outage. Subsequent attempts piggyback on new events or UI.
                boolean firstFailure = retryDelay == 0L;
                retryDelay = firstFailure ? 3000L
                        : Math.min(BACKGROUND_DIAGNOSTICS_INTERVAL_MS, Math.max(60_000L, retryDelay * 2));
                retryAfter = SystemClock.elapsedRealtime() + retryDelay;
                if (firstFailure && count > 0) {
                    worker.schedule(() -> drain(false), retryDelay, TimeUnit.MILLISECONDS);
                }
                return;
            }
            for (int i = 0; i < count; i++) outbox.removeFirst();
            retryAfter = retryDelay = observationTime = 0;
        } while (!outbox.isEmpty());
    }

    private static boolean send(Bundle extras) {
        try {
            return systemContext.getContentResolver().call(PushEvent.URI, PushEvent.RECORD, null, extras) != null;
        } catch (RuntimeException unavailable) {
            return false;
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
