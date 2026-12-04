package io.github.zopulus.ffc.xposed;

import android.content.Intent;
import android.content.pm.PackageManager;
import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;
import java.lang.reflect.Method;

/** System boundaries for Google networking and sleep restoration. */
public final class OplusGoogleNetworkFix extends XposedModule {
    private static final String OPLUS_APP_NET_CONTROL_SERVICE = "com.android.server.nwpower.OAppNetControlService";
    private static final String GOOGLE_GMS_PACKAGE = "com.google.android.gms";
    private static final String OPLUS_NETWORK_MANAGEMENT_SERVICE =
            "com.android.server.net.OplusNetworkManagementService";
    private static final int FIREWALL_RULE_REJECT = 2;
    private static final String GOOGLE_RESTRICT_CHANGE = "oplus.intent.action.google_restrict_change";
    private static final String OSENSE_RES_MANAGER_SERVICE =
            ColorOs17Compat.OSENSE_SERVICE;

    public OplusGoogleNetworkFix(ClassLoader loader) {
        super(loader);
        HookInstaller.install("night network restore", this::startHookNightNetworkRestore);
        HookInstaller.install("Google network firewall", this::startHookGoogleNetworkFirewall);
        HookInstaller.install("deep-sleep GMS force-stop", this::startHookDeepSleepGmsForceStop);
    }

    /**
     * When the screen turns on after a battery deep-sleep "logical" network cut, Battery asks
     * Osense to clean GMS ("DeepSleepLogicDisNetRestore", strategy 2 = force-stop) so that it
     * reconnects. A force-stop also cancels every GMS alarm and leaves it stopped until a
     * client binds it. GMS now stays on the deep-sleep network whitelist and gets
     * GCM_RECONNECT after the restore, so skip only this force-stop. The Osense Binder
     * implementation is an anonymous class of OsenseResManagerService.
     */
    private void startHookDeepSleepGmsForceStop() {
        int hooks = 0;
        for (int i = 1; i <= ColorOs17Compat.OSENSE_ANONYMOUS_CLASS_LIMIT && hooks == 0; i++) {
            Class<?> clazz = XposedHelpers.findClassIfExists(OSENSE_RES_MANAGER_SERVICE + "$" + i, classLoader);
            if (clazz == null) continue;
            for (Method method : clazz.getDeclaredMethods()) {
                Class<?>[] types = method.getParameterTypes();
                if (!"requestSceneActionSync".equals(method.getName()) || types.length != 1
                        || types[0] != android.os.Bundle.class || !isBooleanType(method.getReturnType())) {
                    continue;
                }
                XposedBridge.hookBefore(method, chain -> {
                    if (!(chain.getArg(0) instanceof android.os.Bundle bundle)
                            || !GOOGLE_GMS_PACKAGE.equals(bundle.getString("pkgName"))
                            || bundle.getInt("strategy", -1) != 2
                            || !"DeepSleepLogicDisNetRestore".equals(bundle.getString("reason"))
                            || !"SCENE_COMMON_REQUEST".equals(bundle.getString("action"))
                            || !"CommonExternalClean".equals(bundle.getString("subAction"))
                            || !"clean".equals(bundle.getString("policy"))
                            || !"com.oplus.battery".equals(bundle.getString("caller_package"))) {
                        return XposedBridge.PROCEED;
                    }
                    printLog("Oplus deep-sleep GMS force-stop skipped", true);
                    return Boolean.FALSE;
                });
                hooks++;
                printLog("Oplus deep-sleep GMS force-stop hook active: " + describeMethod(method));
            }
        }
        if (hooks == 0) throw new NoSuchMethodError("OsenseResManagerService$*#requestSceneActionSync(Bundle)");
    }

    /**
     * Battery broadcasts google_restrict_change(restrict_enable=true) when its Google probe
     * fails. Invoked from BroadcastFix's single broadcastIntentWithFeature entry hook so
     * system_server does not install two separate Xposed hooks on every broadcast in Android.
     */
    static boolean clearGoogleRestrictBroadcastIfNeeded(Intent intent) {
        if (!GOOGLE_RESTRICT_CHANGE.equals(intent.getAction())) return false;
        if (intent.getBooleanExtra("restrict_enable", false)) {
            intent.putExtra("restrict_enable", false);
            printLog("Oplus Google restrict broadcast cleared in system_server", true);
        }
        return true;
    }

    /**
     * Battery's GoogleRestrictionController probes Google 5 s after BOOT_COMPLETED (i.e. right
     * after the first unlock) and, if the probe fails, sets the Google core UIDs to
     * POLICY_REJECT_ALL. OplusExSystemService's networking_control service turns that into
     * setFirewallUidRuleForNetworkType(type, uid, 2) here; GMS then sits disconnected with
     * ERR_CLOSE_BY_USER_UNLOCKED. The battery-scope hook rewrites the policy at its source,
     * but it depends on the battery scope and on the call not being inlined, so drop the
     * reject rule at this system_server boundary as well. Clears (rule 1) still pass.
     * This boundary cannot tell the battery from Traffic Monitor, so it only acts while
     * the Google toggles are hidden (IgnoreGmsUserSet); without that declaration, manual
     * Wi-Fi/mobile rules are left alone.
     */
    private void startHookGoogleNetworkFirewall() {
        Class<?> serviceClass = XposedHelpers.findClassIfExists(OPLUS_NETWORK_MANAGEMENT_SERVICE, classLoader);
        if (serviceClass == null) throw new NoClassDefFoundError(OPLUS_NETWORK_MANAGEMENT_SERVICE);

        int hooks = 0;
        for (Method method : serviceClass.getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (!"setFirewallUidRuleForNetworkType".equals(method.getName()) || types.length != 3
                    || types[0] != int.class || types[1] != int.class || types[2] != int.class) {
                continue;
            }
            XposedBridge.intercept(method, chain -> {
                Object[] rewritten = null;
                try {
                    if ((Integer) chain.getArg(2) == FIREWALL_RULE_REJECT) {
                        int uid = (Integer) chain.getArg(1);
                        if (OplusBatteryNetworkFix.batteryIgnoresGmsUserSet()
                                && ColorOs17Compat.isGoogleNetworkUid(context, uid)) {
                            Object type = chain.getArg(0);
                            // Replace a rejection with allow so an earlier kernel rule is cleared too.
                            rewritten = new Object[]{type, uid, 1};
                            printLog("Oplus Google network reject replaced with allow: uid=" + uid
                                    + ", type=" + type, true);
                        }
                    }
                } catch (Throwable error) {
                    logOnce("Google network firewall hook failed: " + error);
                }
                return rewritten != null ? chain.proceed(rewritten) : chain.proceed();
            });
            hooks++;
            printLog("Oplus Google network firewall hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("OplusNetworkManagementService#setFirewallUidRuleForNetworkType");
    }

    /**
     * Battery deep sleep cuts the network with OAppNetControlService.networkDisableWhiteList
     * (enable != 1 starts, enable == 1 restores). Let GMS follow ColorOS's native nighttime
     * network cut, then ask GMS to reconnect promptly once the network is restored in the morning.
     */
    private void startHookNightNetworkRestore() {
        Class<?> serviceClass = XposedHelpers.findClassIfExists(OPLUS_APP_NET_CONTROL_SERVICE, classLoader);
        if (serviceClass == null) throw new NoClassDefFoundError(OPLUS_APP_NET_CONTROL_SERVICE);

        int hooks = 0;
        for (Method method : serviceClass.getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (!"networkDisableWhiteList".equals(method.getName()) || types.length != 2
                    || !java.util.List.class.isAssignableFrom(types[0]) || types[1] != int.class) {
                continue;
            }
            XposedBridge.intercept(method, chain -> {
                Object result = chain.proceed();
                if (result instanceof Integer code && code == 0 && context != null) {
                    try {
                        // Give netd a moment to drop the whitelist chain before GMS reconnects.
                        android.os.Handler handler = reconnectHandler();
                        handler.removeCallbacks(RECONNECT);
                        if ((Integer) chain.getArg(1) == 1) handler.postDelayed(RECONNECT, 3000);
                    } catch (Throwable error) {
                        logOnce("Night network restore hook failed: " + error);
                    }
                }
                return result;
            });
            hooks++;
            printLog("Oplus night network restore hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("OAppNetControlService#networkDisableWhiteList");
    }

    /**
     * Same broadcast as FCM Diagnostics' RECONNECT; GMS reconnects if its MCS link is down.
     * Runs in system_server: lint reads the module manifest, so the host permission is
     * checked at runtime here instead of being requested by the module APK.
     */
    @android.annotation.SuppressLint("MissingPermission")
    static void triggerGmsReconnectOrHeartbeat() {
        try {
            if (context == null) return;
            if (context.checkSelfPermission("android.permission.INTERACT_ACROSS_USERS")
                    != PackageManager.PERMISSION_GRANTED) {
                return;
            }
            android.os.UserHandle user = android.os.Process.myUserHandle();
            for (String action : new String[]{
                    "com.google.android.intent.action.GCM_RECONNECT",
                    "com.google.android.gms.gcm.ACTION_HEARTBEAT_NOW"
            }) {
                Intent intent = new Intent(action).setPackage(GOOGLE_GMS_PACKAGE);
                context.sendBroadcastAsUser(intent, user);
            }
            printLog("Manual FCM reconnect/heartbeat requested", true);
        } catch (Throwable e) {
            printLog("Manual FCM reconnect/heartbeat failed: " + e);
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private static void requestGmsReconnect() {
        try {
            if (context == null) return;
            if (context.checkSelfPermission("android.permission.INTERACT_ACROSS_USERS")
                    != PackageManager.PERMISSION_GRANTED) {
                printLog("GCM_RECONNECT skipped: host cannot send a user-qualified broadcast");
                return;
            }
            Intent reconnect = new Intent("com.google.android.intent.action.GCM_RECONNECT");
            reconnect.setPackage(GOOGLE_GMS_PACKAGE);
            context.sendBroadcastAsUser(reconnect, android.os.Process.myUserHandle());
            printLog("Oplus night network restored: GCM_RECONNECT sent", true);
        } catch (Throwable e) {
            printLog("GCM_RECONNECT after night network restore failed: " + e);
        }
    }

    private static final Runnable RECONNECT = OplusGoogleNetworkFix::requestGmsReconnect;
    private static android.os.Handler sReconnectHandler;
    private static synchronized android.os.Handler reconnectHandler() {
        if (sReconnectHandler == null) sReconnectHandler = new android.os.Handler(android.os.Looper.getMainLooper());
        return sReconnectHandler;
    }
}
