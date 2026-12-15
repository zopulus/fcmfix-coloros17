package io.github.zopulus.ffc.xposed;

import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.SystemClock;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;

import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;
import io.github.zopulus.ffc.util.ConfigSchema;
import io.github.zopulus.ffc.util.ConfigSnapshot;
import io.github.zopulus.ffc.util.WifiHeartbeatPolicy;

/**
 * Tightens GMS's {@code GCM_HB_ALARM} delivery window on Wi-Fi sessions that exhibit repeated
 * silent NAT/proxy connection aging, without requiring GMS scope or SSID/location permissions.
 */
public class WifiHeartbeatFix extends XposedModule {
    public static final int TRANSPORT_UNKNOWN = -1;
    public static final int TRANSPORT_NONE = 0;
    public static final int TRANSPORT_WIFI = 1;
    public static final int TRANSPORT_CELLULAR = 2;
    public static final int TRANSPORT_OTHER = 3;

    private static final String POWER_MANAGER_SERVICE = "com.android.server.power.PowerManagerService";
    private static final String ALARM_MANAGER_SERVICE = "com.android.server.alarm.AlarmManagerService";
    private static final String ALARM_CLASS = "com.android.server.alarm.Alarm";

    private static volatile WifiHeartbeatFix instance;

    private final WifiHeartbeatPolicy policy = new WifiHeartbeatPolicy();
    private final LinkedHashSet<Long> activeWifiHandles = new LinkedHashSet<>();
    private long primaryWifiHandle = 0L;
    private volatile boolean networkCallbackRegistered = false;

    public WifiHeartbeatFix(ClassLoader classLoader) {
        super(classLoader);
        instance = this;
        HookInstaller.install("wifi-heartbeat wakelock monitor", this::startWakeLockHook);
        HookInstaller.install("wifi-heartbeat alarm clamp", this::startAlarmHook);
    }

    static void attachLinkStatus(Context sysContext, android.os.Bundle out) {
        WifiHeartbeatFix active = instance;
        boolean enabled = active != null
                ? active.policy.isEnabled()
                : ConfigSchema.defaultValue(ConfigSchema.KEY_ADAPTIVE_WIFI_HEARTBEAT);
        int tier = active != null ? active.policy.currentTier() : WifiHeartbeatPolicy.TIER_NONE;
        int transport = resolveTransport(sysContext, active);
        out.putBoolean("heartbeatEnabled", enabled);
        out.putInt("heartbeatTier", tier);
        out.putInt("transport", transport);
    }

    // Runs under the host system UID; the APK manifest does not govern this call.
    @android.annotation.SuppressLint("MissingPermission")
    private static int resolveTransport(Context sysContext, WifiHeartbeatFix active) {
        if (active != null && active.currentWifiHandle() != 0L) {
            return TRANSPORT_WIFI;
        }
        if (sysContext == null || sysContext.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return TRANSPORT_UNKNOWN;
        try {
            ConnectivityManager cm = sysContext.getSystemService(ConnectivityManager.class);
            if (cm == null) return TRANSPORT_UNKNOWN;
            Network network = cm.getActiveNetwork();
            if (network == null) return TRANSPORT_NONE;
            NetworkCapabilities caps = cm.getNetworkCapabilities(network);
            if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                return TRANSPORT_NONE;
            }
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return TRANSPORT_WIFI;
            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return TRANSPORT_CELLULAR;
            return TRANSPORT_OTHER;
        } catch (Throwable ignored) {
            return TRANSPORT_UNKNOWN;
        }
    }

    private long currentWifiHandle() {
        synchronized (activeWifiHandles) {
            return primaryWifiHandle;
        }
    }

    @Override
    protected void onCanReadConfig() {
        syncEnabledState();
        ensureNetworkCallbackRegistered();
    }

    @Override
    protected void onConfigLoaded(ConfigSnapshot previous, ConfigSnapshot current) {
        syncEnabledState();
        ensureNetworkCallbackRegistered();
    }

    private void syncEnabledState() {
        boolean enabled = getBooleanConfig(ConfigSchema.KEY_ADAPTIVE_WIFI_HEARTBEAT,
                ConfigSchema.defaultValue(ConfigSchema.KEY_ADAPTIVE_WIFI_HEARTBEAT));
        boolean changed = policy.isEnabled() != enabled;
        policy.setEnabled(enabled, SystemClock.elapsedRealtime());
        if (changed && isBootComplete) PushEventReporter.requestUiRefresh(context);
    }

    // Runs under the host system UID; the APK manifest does not govern this call.
    @android.annotation.SuppressLint("MissingPermission")
    private void ensureNetworkCallbackRegistered() {
        if (networkCallbackRegistered) return;
        Context sysContext = context;
        if (sysContext == null || sysContext.checkSelfPermission(android.Manifest.permission.ACCESS_NETWORK_STATE)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
        synchronized (this) {
            if (networkCallbackRegistered) return;
            try {
                ConnectivityManager cm = sysContext.getSystemService(ConnectivityManager.class);
                if (cm == null) return;
                // Track underlying physical Wi-Fi networks (NET_CAPABILITY_NOT_VPN is included by
                // default in Builder), remaining stable across TUN/TProxy restarts.
                NetworkRequest request = new NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                cm.registerNetworkCallback(request, new ConnectivityManager.NetworkCallback() {
                    @Override
                    public void onAvailable(Network network) {
                        updateWifiNetworks(network.getNetworkHandle(), true);
                    }

                    @Override
                    public void onLost(Network network) {
                        updateWifiNetworks(network.getNetworkHandle(), false);
                    }
                });
                networkCallbackRegistered = true;
                printLog("Adaptive Wi-Fi FCM heartbeat network monitor active");
            } catch (Throwable error) {
                // ConnectivityService may still be starting during early boot; retry on next event.
                logOnce("Wi-Fi network callback deferred: " + error.getMessage());
            }
        }
    }

    private void updateWifiNetworks(long handle, boolean available) {
        if (handle == 0L) return;
        long selected;
        synchronized (activeWifiHandles) {
            if (available) {
                activeWifiHandles.add(handle);
                if (primaryWifiHandle == 0L) {
                    primaryWifiHandle = handle;
                }
            } else {
                activeWifiHandles.remove(handle);
                if (primaryWifiHandle == handle) {
                    primaryWifiHandle = activeWifiHandles.isEmpty()
                            ? 0L : activeWifiHandles.iterator().next();
                }
            }
            selected = primaryWifiHandle;
        }
        policy.onWifiChanged(selected, SystemClock.elapsedRealtime());
        if (isBootComplete) PushEventReporter.requestDiagnostics(context, true);
    }

    private void startWakeLockHook() throws ReflectiveOperationException {
        Class<?> pmsClass = XposedHelpers.findClass(POWER_MANAGER_SERVICE, classLoader);
        int hooked = 0;
        for (Method method : pmsClass.getDeclaredMethods()) {
            if (!"acquireWakeLockInternal".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            final int tagIdx = findNthParameter(types, String.class, 0);
            final int pkgIdx = findNthParameter(types, String.class, 1);
            if (tagIdx < 0 || pkgIdx < 0) continue;

            XposedBridge.hookBefore(method, chain -> {
                Object rawTag = chain.getArg(tagIdx);
                if (!(rawTag instanceof String tag) || tag.length() < 8 || tag.charAt(0) != 'G') {
                    return XposedBridge.PROCEED;
                }
                if (!WifiHeartbeatPolicy.GMS_PACKAGE.equals(chain.getArg(pkgIdx))) {
                    return XposedBridge.PROCEED;
                }

                if (!networkCallbackRegistered) ensureNetworkCallbackRegistered();
                int newTier = policy.onGmsWakeLockAcquired(tag, SystemClock.elapsedRealtime());
                if (newTier != WifiHeartbeatPolicy.TIER_NONE) {
                    printLog("Wi-Fi silent connection aging confirmed; tightened FCM heartbeat to tier "
                            + newTier);
                    if (isBootComplete) PushEventReporter.requestUiRefresh(context);
                }
                return XposedBridge.PROCEED;
            });
            hooked++;
            printLog("Wi-Fi heartbeat wakelock hook active: " + describeMethod(method));
        }
        if (hooked == 0) {
            throw new NoSuchMethodError(POWER_MANAGER_SERVICE + "#acquireWakeLockInternal");
        }
    }

    private void startAlarmHook() throws ReflectiveOperationException {
        Class<?> amsClass = XposedHelpers.findClass(ALARM_MANAGER_SERVICE, classLoader);
        Class<?> alarmClass = XposedHelpers.findClass(ALARM_CLASS, classLoader);

        final Field packageNameField = alarmClass.getDeclaredField("packageName");
        final Field listenerTagField = alarmClass.getDeclaredField("listenerTag");
        final Field origWhenField = alarmClass.getDeclaredField("origWhen");
        final Field windowLengthField = alarmClass.getDeclaredField("windowLength");
        final Field whenElapsedField = alarmClass.getDeclaredField("mWhenElapsed");
        final Field maxWhenElapsedField = alarmClass.getDeclaredField("mMaxWhenElapsed");
        final Field policyWhenField = alarmClass.getDeclaredField("mPolicyWhenElapsed");
        final Field requesterIdxField = alarmClass.getDeclaredField("REQUESTER_POLICY_INDEX");
        for (Field f : new Field[]{
                packageNameField, listenerTagField, origWhenField, windowLengthField,
                whenElapsedField, maxWhenElapsedField, policyWhenField, requesterIdxField
        }) {
            f.setAccessible(true);
        }
        final int requesterIndex = requesterIdxField.getInt(null);

        Method setImplLocked = XposedHelpers.findMethodExact(amsClass, "setImplLocked", alarmClass);
        XposedBridge.hookBefore(setImplLocked, chain -> {
            Object alarm = chain.getArg(0);
            if (alarm == null) return XposedBridge.PROCEED;
            try {
                Object tag = listenerTagField.get(alarm);
                boolean heartbeat = WifiHeartbeatPolicy.TAG_HB_ALARM.equals(tag);
                if (!heartbeat && !WifiHeartbeatPolicy.TAG_CONN_ALARM.equals(tag)) {
                    return XposedBridge.PROCEED;
                }
                if (!WifiHeartbeatPolicy.GMS_PACKAGE.equals(packageNameField.get(alarm))) {
                    return XposedBridge.PROCEED;
                }
                if (isBootComplete) PushEventReporter.requestDiagnostics(context, !heartbeat);
                if (!heartbeat) return XposedBridge.PROCEED;
                if (!networkCallbackRegistered) ensureNetworkCallbackRegistered();
                long now = SystemClock.elapsedRealtime();
                long requestedWhen = whenElapsedField.getLong(alarm);
                long currentWindow = windowLengthField.getLong(alarm);
                WifiHeartbeatPolicy.AlarmAdjustment adj =
                        policy.onHeartbeatAlarmScheduled(now, requestedWhen, currentWindow);
                if (adj == null) return XposedBridge.PROCEED;

                origWhenField.setLong(alarm, adj.whenElapsed);
                Object policyWhenObj = policyWhenField.get(alarm);
                if (policyWhenObj instanceof long[] policyWhen) {
                    if (requesterIndex >= 0 && requesterIndex < policyWhen.length) {
                        policyWhen[requesterIndex] = adj.whenElapsed;
                    }
                }
                windowLengthField.setLong(alarm, adj.windowLength);
                whenElapsedField.setLong(alarm, adj.whenElapsed);
                maxWhenElapsedField.setLong(alarm, adj.maxWhenElapsed);
                printLog("Clamped Wi-Fi GCM_HB_ALARM to +" + ((adj.whenElapsed - now) / 1000L)
                        + "s (window " + (adj.windowLength / 1000L) + "s)", true);
            } catch (Throwable error) {
                logOnce("Wi-Fi heartbeat alarm clamp failed: " + error);
            }
            return XposedBridge.PROCEED;
        });
        printLog("Wi-Fi heartbeat alarm hook active: " + describeMethod(setImplLocked));
    }

    private static int findNthParameter(Class<?>[] types, Class<?> target, int ordinal) {
        int seen = 0;
        for (int i = 0; i < types.length; i++) {
            if (types[i] == target) {
                if (seen == ordinal) return i;
                seen++;
            }
        }
        return -1;
    }
}
