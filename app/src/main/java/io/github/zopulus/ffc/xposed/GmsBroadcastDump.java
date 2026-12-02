package io.github.zopulus.ffc.xposed;

import android.app.ActivityManager;
import android.os.IBinder;
import android.os.IInterface;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import io.github.zopulus.ffc.libxposed.XposedHelpers;

/** Capture a bounded GcmService client dump off the broadcast and alarm threads. */
final class GmsBroadcastDump {
    private static final int TIMEOUT_MS = 4000;
    private static final int MAX_BYTES = 512 * 1024;
    private static final AtomicBoolean dumping = new AtomicBoolean();
    private static volatile IBinder activityBinder;
    private static final ThreadPoolExecutor writerPool = new ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "fcmfix-gms-diagnostics");
                thread.setDaemon(true);
                return thread;
            });

    static {
        writerPool.allowCoreThreadTimeOut(true);
    }

    private GmsBroadcastDump() {}

    private static IBinder resolveActivityBinder() {
        IBinder cached = activityBinder;
        if (cached != null && cached.isBinderAlive()) return cached;
        Object activity = XposedHelpers.callStaticMethod(ActivityManager.class, "getService");
        if (activity instanceof IInterface manager) {
            IBinder binder = manager.asBinder();
            activityBinder = binder;
            return binder;
        }
        return null;
    }

    static String read() {
        if (!dumping.compareAndSet(false, true)) return "";
        boolean writerSubmitted = false;
        try {
            IBinder binder = resolveActivityBinder();
            if (binder == null) return "";
            ParcelFileDescriptor[] pipe = ParcelFileDescriptor.createPipe();
            try (ParcelFileDescriptor.AutoCloseInputStream input =
                         new ParcelFileDescriptor.AutoCloseInputStream(pipe[0])) {
                try {
                    writerPool.execute(() -> write(binder, pipe[1]));
                    writerSubmitted = true;
                } finally {
                    if (!writerSubmitted) pipe[1].close();
                }

                StructPollfd ready = new StructPollfd();
                ready.fd = pipe[0].getFileDescriptor();
                ready.events = (short) OsConstants.POLLIN;
                StructPollfd[] polls = {ready};
                byte[] data = new byte[8192];
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                long deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS;
                while (out.size() < MAX_BYTES) {
                    long remaining = deadline - SystemClock.elapsedRealtime();
                    if (remaining <= 0 || Os.poll(polls, (int) remaining) == 0) break;
                    int count = input.read(data, 0, Math.min(data.length, MAX_BYTES - out.size()));
                    if (count < 0) break;
                    out.write(data, 0, count);
                }
                return out.toString(StandardCharsets.UTF_8);
            }
        } catch (Exception ignored) {
            return "";
        } finally {
            if (!writerSubmitted) dumping.set(false);
        }
    }

    private static void write(IBinder binder, ParcelFileDescriptor fd) {
        try (fd) {
            binder.dump(fd.getFileDescriptor(),
                    new String[]{"--user", "0", "service", "com.google.android.gms/.gcm.GcmService"});
        } catch (Exception ignored) {
            // The service can be unavailable or deny client dumps on some builds.
        } finally {
            dumping.set(false);
        }
    }
}
