package io.github.zopulus.ffc.xposed;

import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import io.github.zopulus.ffc.util.ConfigSchema;

/** Keep each independent protection install isolated, log failures by name, and track OTA hook health. */
public final class HookInstaller {
    private static final ConcurrentHashMap<String, String> failedHooks = new ConcurrentHashMap<>();
    private static volatile List<String> lastReported;
    private static final ThreadPoolExecutor reporter = new ThreadPoolExecutor(
            1, 1, 30L, TimeUnit.SECONDS, new LinkedBlockingQueue<>(), task -> {
                Thread thread = new Thread(() -> {
                    Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND);
                    task.run();
                }, "fcmfix-hook-health");
                thread.setDaemon(true);
                return thread;
            });

    static {
        reporter.allowCoreThreadTimeOut(true);
    }

    private HookInstaller() {}

    public interface Action { void run() throws Throwable; }

    public static void install(String name, Action action) {
        try {
            action.run();
            failedHooks.remove(name);
        } catch (Throwable error) {
            recordFailure(name, error);
            XposedModule.printLog("hook error " + name + ": " + error);
        }
    }

    public static void recordFailure(String name, Throwable error) {
        String type = error.getClass().getSimpleName();
        String msg = error.getMessage();
        failedHooks.put(name, msg == null || msg.isEmpty() ? type : type + ": " + msg);
    }

    public static void updateCheck(String name, boolean ok, String detail) {
        if (ok) {
            failedHooks.remove(name);
        } else {
            failedHooks.put(name, detail == null || detail.isEmpty() ? "verification failed" : detail);
        }
    }

    public static void reportAsync(Context context, String processName, boolean force) {
        if (context == null || processName == null) return;
        ArrayList<String> snapshot = new ArrayList<>(failedHooks.size());
        failedHooks.forEach((hook, reason) -> snapshot.add(hook + " (" + reason + ")"));
        Collections.sort(snapshot);
        if (!force && snapshot.equals(lastReported)) return;
        reporter.execute(() -> {
            try {
                Bundle extras = new Bundle();
                extras.putStringArrayList("failedHooks", snapshot);
                Bundle reply = context.getContentResolver().call(
                        Uri.parse("content://" + XposedModule.SELF_PACKAGE_NAME + ".provider"),
                        ConfigSchema.METHOD_REPORT_HOOK_HEALTH,
                        processName,
                        extras);
                if (reply != null) {
                    lastReported = List.copyOf(snapshot);
                }
            } catch (Throwable ignored) {
                // Provider may still be starting during early unlock.
            }
        });
    }
}
