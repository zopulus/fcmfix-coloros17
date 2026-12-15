package io.github.zopulus.ffc.util;

import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.ComponentInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.PackageInfo;

import io.github.zopulus.ffc.xposed.XposedModule;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Recognize FCM delivery components and explicitly declared analytics receivers. */
public final class FcmApps {
    public static final String ACTION_C2DM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE";
    public static final String ACTION_FIREBASE_MESSAGING = "com.google.firebase.MESSAGING_EVENT";

    private static final int QUERY_FLAGS = PackageManager.MATCH_DISABLED_COMPONENTS
            | PackageManager.MATCH_DISABLED_UNTIL_USED_COMPONENTS
            | PackageManager.MATCH_UNINSTALLED_PACKAGES;

    private static final String MEASUREMENT_RECEIVER = "com.google.android.gms.measurement.AppMeasurementReceiver";

    private FcmApps() {}

    private static boolean isEligiblePackage(String packageName, int appFlags) {
        return (appFlags & ApplicationInfo.FLAG_INSTALLED) != 0
                && packageName != null
                && !packageName.isEmpty()
                && !"android".equals(packageName)
                && !XposedModule.SELF_PACKAGE_NAME.equals(packageName);
    }

    @SuppressWarnings("deprecation")
    public static Map<String, ApplicationInfo> queryInstalledFcmApps(PackageManager pm) {
        LinkedHashMap<String, ApplicationInfo> apps = new LinkedHashMap<>();
        collectReceivers(pm, new Intent(ACTION_C2DM_RECEIVE), apps);
        collectServices(pm, new Intent(ACTION_FIREBASE_MESSAGING), apps);
        for (PackageInfo pkg : pm.getInstalledPackages(QUERY_FLAGS | PackageManager.GET_RECEIVERS)) {
            if (pkg.receivers == null || apps.containsKey(pkg.packageName)) continue;
            for (android.content.pm.ActivityInfo receiver : pkg.receivers) {
                if (MEASUREMENT_RECEIVER.equals(receiver.name)) {
                    addComponentApp(receiver, apps);
                    break;
                }
            }
        }
        return apps;
    }

    @SuppressWarnings("deprecation")
    public static ApplicationInfo findInstalledFcmApp(PackageManager pm, String packageName) {
        if (packageName == null || packageName.isEmpty()
                || "android".equals(packageName)
                || XposedModule.SELF_PACKAGE_NAME.equals(packageName)) {
            return null;
        }
        LinkedHashMap<String, ApplicationInfo> apps = new LinkedHashMap<>();
        collectReceivers(pm, new Intent(ACTION_C2DM_RECEIVE).setPackage(packageName), apps);
        ApplicationInfo found = apps.get(packageName);
        if (found != null) return found;
        collectServices(pm, new Intent(ACTION_FIREBASE_MESSAGING).setPackage(packageName), apps);
        if (!apps.containsKey(packageName)) {
            try {
                addComponentApp(pm.getReceiverInfo(new ComponentName(packageName, MEASUREMENT_RECEIVER), QUERY_FLAGS), apps);
            } catch (PackageManager.NameNotFoundException ignored) {
                // Package or component is absent.
            }
        }
        return apps.get(packageName);
    }

    @SuppressWarnings("deprecation")
    private static void collectReceivers(PackageManager pm, Intent intent,
                                         Map<String, ApplicationInfo> out) {
        List<ResolveInfo> resolved = pm.queryBroadcastReceivers(intent, QUERY_FLAGS);
        if (resolved == null) return;
        for (ResolveInfo info : resolved) {
            addComponentApp(info == null ? null : info.activityInfo, out);
        }
    }

    @SuppressWarnings("deprecation")
    private static void collectServices(PackageManager pm, Intent intent,
                                        Map<String, ApplicationInfo> out) {
        List<ResolveInfo> resolved = pm.queryIntentServices(intent, QUERY_FLAGS);
        if (resolved == null) return;
        for (ResolveInfo info : resolved) {
            addComponentApp(info == null ? null : info.serviceInfo, out);
        }
    }

    private static void addComponentApp(ComponentInfo component, Map<String, ApplicationInfo> out) {
        if (component == null || component.applicationInfo == null) return;
        ApplicationInfo app = component.applicationInfo;
        if (isEligiblePackage(app.packageName, app.flags)) {
            out.putIfAbsent(app.packageName, app);
        }
    }
}
