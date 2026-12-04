package io.github.zopulus.ffc.xposed;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.os.SystemClock;
import android.os.WorkSource;
import android.util.Pair;

import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;

import io.github.zopulus.ffc.util.FcmTrust;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;

public class OplusProxyFix extends XposedModule {

    private static final String OPLUS_APP_STARTUP_MANAGER =
            "com.android.server.am.OplusAppStartupManager";
    private static final String OPLUS_STARTUP_STRATEGY =
            OPLUS_APP_STARTUP_MANAGER + "$OplusStartupStrategy";
    private static final String OPLUS_HANS_DB_CONFIG =
            "com.android.server.hans.OplusHansDBConfig";
    private static final String OPLUS_APP_NET_CONTROL_SERVICE =
            "com.android.server.nwpower.OAppNetControlService";
    private static final String OPLUS_HANS_SCENE_MANAGER =
            "com.android.server.hans.scene.HansSceneManager";
    private static final String OPLUS_HANS_CGROUP =
            "com.android.server.hans.freeze.HansCGroup";
    private static final String OPLUS_BROADCAST_PROXY_ACTION =
            "com.android.server.am.BroadcastProxyAction";
    private static final String OPLUS_BG_SCENE_MANAGER =
            "com.android.server.hans.scene.OplusBgSceneManager";
    private static final String OPLUS_HANS_CONNECTIVITY_MANAGER =
            "com.android.server.hans.device.OplusHansConnectivityManager";
    private static final String OPLUS_MALICIOUS_RESTRICT_POLICY =
            "com.android.server.am.MaliciousRestrictPolicy";
    private static final String OPLUS_HANS_MANAGER =
            "com.android.server.am.OplusHansManager";
    private static final String OPLUS_LINK_START_MANAGER =
            "com.android.server.am.OplusLinkStartManager";

    private static final String TYPE_BIND_SERVICE_FROM_GCM = "bsgcm";
    private static final String START_PROCESS_FROM_GCM_BIND_SERVICE = "system[gcm]";
    private static final long FCM_DELIVERY_WINDOW_MS = 20_000L;

    /**
     * ColorOS can unfreeze an FCM target, deliver the broadcast and freeze it again about
     * three seconds later. OAppNetControlService then destroys the target UID's sockets,
     * so applications such as WeChat may not finish fetching the actual message. Keep only
     * the UID involved in the current FCM delivery unfrozen and online for the same kind of
     * short execution window Android grants to high-priority push work.
     */
    private static final io.github.zopulus.ffc.util.FcmDeliveryWindow sFcmDeliveryWindows =
            new io.github.zopulus.ffc.util.FcmDeliveryWindow();

    private static final String[] PROXY_BROADCAST_CLASSES = new String[]{
            "com.android.server.am.OplusProxyBroadcast",
            "com.android.server.am.OplusBroadcastProxy",
            "com.oplus.server.am.OplusProxyBroadcast"
    };

    private static final String[] PROXY_WAKELOCK_CLASSES = new String[]{
            "com.android.server.power.OplusProxyWakeLock",
            "com.android.server.power.oplus.OplusProxyWakeLock",
            "com.oplus.server.power.OplusProxyWakeLock"
    };

    private static volatile Object sOplusProxyWakeLock;
    private static volatile Method sUnfreezeMethod;
    private static volatile java.util.function.IntFunction<Object[]> sUnfreezeArgFactory;
    private static volatile boolean sUnfreezeIsStatic;

    public OplusProxyFix(ClassLoader classLoader) {
        super(classLoader);
        HookInstaller.install("OplusProxyWakeLock", this::startHookOplusProxyWakeLock);
        HookInstaller.install("OplusProxyBroadcast", this::startHookOplusProxyBroadcast);
        HookInstaller.install("setGmsRestricted", this::startHookSetGmsRestricted);
        HookInstaller.install("isGoogleRestricInfoOn", this::startHookIsGoogleRestricInfoOn);
        HookInstaller.install("isAppClassifyRestricted", this::startHookAppClassifyRestricted);
        HookInstaller.install("isAllowStartFromBindService", this::startHookGcmBindService);
        HookInstaller.install("isAllowStartFromStartService", this::startHookFcmStartService);
        HookInstaller.install("isSysRestrictionCpn", this::startHookHansGmsRestriction);
        HookInstaller.install("OAppNetControlService", this::startHookOAppNetControlService);
        HookInstaller.install("HansSceneManager FCM window", this::startHookHansFcmWindow);
        HookInstaller.install("HansCGroup FCM window", this::startHookHansCGroupFcmWindow);
        HookInstaller.install("CpnProxy broadcast", this::startHookCpnProxyBroadcast);
        HookInstaller.install("isGmsRestricted", this::startHookIsGmsRestricted);
        HookInstaller.install("weak-signal net whitelist", this::startHookWeakSignalNetWhiteList);
        HookInstaller.install("validStartProcessFromBroadcast", this::startHookValidStartFromBroadcast);
        HookInstaller.install("malicious broadcast check", this::startHookMaliciousBroadcast);
        HookInstaller.install("malicious service check", this::startHookMaliciousService);
        HookInstaller.install("link-start broadcast check", this::startHookLinkStartBroadcast);
        HookInstaller.install("Hans job FCM window", this::startHookHansJobWindow);
    }

    /**
     * Apps such as Gmail react to an FCM tickle by scheduling a sync/WorkManager job, which Hans
     * blocks for background apps. Only the UID inside its FCM delivery window is exempted.
     * Generalized from a Gmail-only fork change by @Tlipoca1337.
     */
    private void startHookHansJobWindow() {
        Class<?> hansClass = XposedHelpers.findClassIfExists(OPLUS_HANS_MANAGER, classLoader);
        if (hansClass == null) throw new NoClassDefFoundError(OPLUS_HANS_MANAGER);

        int hooks = 0;
        for (Method method : hansClass.getDeclaredMethods()) {
            if (!"checkJobIfRestricted".equals(method.getName()) || !isBooleanType(method.getReturnType())
                    || !signature(method, "int", "java.lang.String", "android.app.job.JobInfo")) {
                continue;
            }
            XposedBridge.hookBefore(method, chain -> {
                if (!isConfigurationReady()) return XposedBridge.PROCEED;
                int uid = (Integer) chain.getArg(0);
                String target = getFcmDeliveryPackage(uid);
                if (target == null) return XposedBridge.PROCEED;
                String requested = (String) chain.getArg(1);
                android.app.job.JobInfo job = (android.app.job.JobInfo) chain.getArg(2);
                String jobPackage = job == null || job.getService() == null ? null
                        : job.getService().getPackageName();
                if (FcmTrust.allowsJob(target, requested, jobPackage,
                        isDeliveryTargetAllowed(target), true)
                        && getTargetUidFromPackageName(target) == uid) {
                    unfreeze(target, uid);
                    printLog("Oplus FCM job-restriction bypass: pkg=" + target + ", uid=" + uid, true);
                    return Boolean.FALSE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus Hans job FCM-window hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("OplusHansManager#checkJobIfRestricted");
    }

    private interface TargetResolver {
        String resolve(io.github.libxposed.api.XposedInterface.Chain chain);
    }

    /**
     * Cold-start gates on the queued broadcast path. Each receives the BroadcastRecord, so
     * trustedDelivery verifies the real GMS sender, the exact RECEIVE action and the
     * allowlisted explicit target before the gate is told not to block.
     */
    private int hookTrustedBroadcastGate(String className, String methodName, Object allowResult,
                                         TargetResolver resolver) {
        Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
        if (clazz == null) throw new NoClassDefFoundError(className);
        int hooks = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            if (!methodName.equals(method.getName()) || !isBooleanType(method.getReturnType())) continue;
            if ("validStartProcessFromBroadcast".equals(methodName) && !signature(method,
                    "com.android.server.am.BroadcastQueue", "com.android.server.am.BroadcastRecord",
                    "java.lang.String", "int")) continue;
            if ("shouldPreventBroadcastByMaliciousCheck".equals(methodName) && !signature(method,
                    "com.android.server.am.BroadcastFilter", "android.content.pm.ResolveInfo",
                    "com.android.server.am.BroadcastRecord")) continue;
            if ("handleProcessBroadcastStartLocked".equals(methodName) && !signature(method,
                    "com.android.server.am.BroadcastRecord", "android.content.pm.ResolveInfo")) continue;
            final int recordIndex = switch (methodName) {
                case "validStartProcessFromBroadcast" -> 1;
                case "shouldPreventBroadcastByMaliciousCheck" -> 2;
                default -> 0;
            };
            Class<?> recordClass = method.getParameterTypes()[recordIndex];
            final java.lang.reflect.Field recordIntentField =
                    XposedHelpers.findFieldIfExists(recordClass, "intent");
            final java.lang.reflect.Field recordCallingUidField =
                    XposedHelpers.findFieldIfExists(recordClass, "callingUid");
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                Object record = chain.getArg(recordIndex);
                if (record == null) return XposedBridge.PROCEED;
                Intent intent;
                try {
                    Object raw = recordIntentField != null
                            ? recordIntentField.get(record)
                            : XposedHelpers.getObjectField(record, "intent");
                    intent = raw instanceof Intent ? (Intent) raw : null;
                } catch (Throwable e) {
                    return XposedBridge.PROCEED;
                }
                if (intent == null || !FcmTrust.RECEIVE.equals(intent.getAction())) {
                    return XposedBridge.PROCEED;
                }
                String target;
                try {
                    target = resolver.resolve(chain);
                } catch (Throwable e) {
                    return XposedBridge.PROCEED;
                }
                if (target == null || !target.equals(explicitTarget(intent)) || !targetIsAllow(target)) {
                    return XposedBridge.PROCEED;
                }
                try {
                    int callingUid = recordCallingUidField != null
                            ? recordCallingUidField.getInt(record)
                            : (Integer) XposedHelpers.getObjectField(record, "callingUid");
                    if (isGmsUid(callingUid)) {
                        printLog("Oplus " + methodName + " bypass: pkg=" + target, true);
                        return allowResult;
                    }
                } catch (Throwable ignored) {
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus broadcast gate hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError(className + "#" + methodName);
        return hooks;
    }

    private static volatile java.lang.reflect.Field sBroadcastFilterPkgField;

    private static String receiverPackage(io.github.libxposed.api.XposedInterface.Chain chain) {
        java.util.List<Object> args = chain.getArgs();
        for (int i = 0, n = args.size(); i < n; i++) {
            Object arg = args.get(i);
            if (arg instanceof android.content.pm.ResolveInfo info) {
                if (info.activityInfo != null) return info.activityInfo.packageName;
            }
            if (arg != null && "com.android.server.am.BroadcastFilter".equals(arg.getClass().getName())) {
                try {
                    java.lang.reflect.Field field = sBroadcastFilterPkgField;
                    if (field == null) {
                        field = XposedHelpers.findFieldIfExists(arg.getClass(), "packageName");
                        if (field == null) return null;
                        sBroadcastFilterPkgField = field;
                    }
                    return field.get(arg) instanceof String pkg ? pkg : null;
                } catch (Throwable ignored) {
                    return null;
                }
            }
        }
        return null;
    }

    /**
     * ColorOS skips a cold start from broadcast when the target is in the persistent restrict
     * list, or in the background-startup restrict list while it has no process. That is the
     * exact case FCMFix exists for: GMS waking a stopped, user-allowlisted app.
     */
    private void startHookValidStartFromBroadcast() {
        hookTrustedBroadcastGate(OPLUS_APP_STARTUP_MANAGER, "validStartProcessFromBroadcast", Boolean.FALSE,
                chain -> (String) chain.getArg(2));
    }

    /** Cloud "malicious app" lists can block a whole package's receivers, FCM included. */
    private void startHookMaliciousBroadcast() {
        hookTrustedBroadcastGate(OPLUS_MALICIOUS_RESTRICT_POLICY, "shouldPreventBroadcastByMaliciousCheck",
                Boolean.FALSE, OplusProxyFix::receiverPackage);
    }

    /** Link-start limits count GMS as the launcher when it wakes many apps with FCM. */
    private void startHookLinkStartBroadcast() {
        hookTrustedBroadcastGate(OPLUS_LINK_START_MANAGER, "handleProcessBroadcastStartLocked",
                Boolean.FALSE, OplusProxyFix::receiverPackage);
    }

    /**
     * The same malicious list gates service start/bind/restart. Only bindings from a real
     * ProcessRecord are considered: GMS binding the target for FCM/GCM, or the target binding
     * its own FirebaseMessagingService inside its FCM delivery window (current Firebase SDKs).
     */
    private void startHookMaliciousService() {
        Class<?> policyClass = XposedHelpers.findClassIfExists(OPLUS_MALICIOUS_RESTRICT_POLICY, classLoader);
        if (policyClass == null) throw new NoClassDefFoundError(OPLUS_MALICIOUS_RESTRICT_POLICY);

        int hooks = 0;
        for (Method method : policyClass.getDeclaredMethods()) {
            if (!"shouldPreventServiceByMaliciousCheck".equals(method.getName())
                    || !isBooleanType(method.getReturnType()) || !signature(method,
                    "java.lang.String", "com.android.server.am.ProcessRecord",
                    "com.android.server.am.ServiceRecord", "android.content.Intent", "java.lang.String")) {
                continue;
            }
            Class<?>[] params = method.getParameterTypes();
            final java.lang.reflect.Field processUidField = XposedHelpers.findFieldIfExists(params[1], "uid");
            final java.lang.reflect.Field processInfoField = XposedHelpers.findFieldIfExists(params[1], "info");
            final java.lang.reflect.Field serviceAppInfoField = XposedHelpers.findFieldIfExists(params[2], "appInfo");
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete || !isConfigurationReady()) return XposedBridge.PROCEED;
                if (!(chain.getArg(3) instanceof Intent intent)) return XposedBridge.PROCEED;
                String action = intent.getAction();
                if (!FcmTrust.isServiceAction(action)) return XposedBridge.PROCEED;
                Object callerApp = chain.getArg(1);
                Object serviceRecord = chain.getArg(2);
                String type = (String) chain.getArg(4);
                if (callerApp == null || serviceRecord == null) return XposedBridge.PROCEED;
                try {
                    Object info = serviceAppInfoField != null
                            ? serviceAppInfoField.get(serviceRecord)
                            : XposedHelpers.getObjectField(serviceRecord, "appInfo");
                    if (!(info instanceof ApplicationInfo appInfo)) return XposedBridge.PROCEED;
                    String target = appInfo.packageName;
                    if (!targetIsAllow(target) || !target.equals(explicitTarget(intent))) {
                        return XposedBridge.PROCEED;
                    }
                    int callerUid = processUidField != null
                            ? processUidField.getInt(callerApp)
                            : (Integer) XposedHelpers.getObjectField(callerApp, "uid");
                    Object callerInfo = processInfoField != null
                            ? processInfoField.get(callerApp)
                            : XposedHelpers.getObjectField(callerApp, "info");
                    if (!(callerInfo instanceof ApplicationInfo callerAppInfo)) {
                        return XposedBridge.PROCEED;
                    }
                    String callerPackage = callerAppInfo.packageName;
                    boolean gms = "com.google.android.gms".equals(callerPackage) && isGmsUid(callerUid);
                    boolean selfInWindow = target.equals(callerPackage) && callerUid == appInfo.uid
                            && isInFcmDeliveryWindow(callerUid, target);
                    boolean gcmBind = "bind".equals(type) && gms;
                    if (FcmTrust.allowsService(action, gms, selfInWindow, gcmBind)) {
                        if (gms) beginFcmDeliveryWindow(target);
                        printLog("Oplus malicious service bypass: pkg=" + target
                                + ", action=" + action, true);
                        return Boolean.FALSE;
                    }
                } catch (Throwable e) {
                    logOnce("Unsupported malicious service attribution: " + e);
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus malicious service hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("shouldPreventServiceByMaliciousCheck");
    }

    /**
     * The setter keeps the normal update flow; several consumers also read the state directly:
     * OplusProxyWakeLock drops GMS/GSF partial wakelocks while it is true, and Hans/OGuard
     * treat GMS as restricted. Pin the getter so no other writer can re-enable those paths.
     */
    private void startHookIsGmsRestricted() {
        int hooks = hookAllMethods(OPLUS_BG_SCENE_MANAGER, "isGmsRestricted", Boolean.FALSE);
        if (hooks == 0) throw new NoSuchMethodError("isGmsRestricted");
    }

    /**
     * With the screen off in a weak-signal scene, Hans firewalls Doze-whitelisted apps that
     * include its GMS list (chain 9) and blocks their alarms, which drops the FCM connection.
     * Report only the Google core packages as whitelisted for that scene.
     */
    private void startHookWeakSignalNetWhiteList() {
        Class<?> managerClass = XposedHelpers.findClassIfExists(OPLUS_HANS_CONNECTIVITY_MANAGER, classLoader);
        if (managerClass == null) throw new NoClassDefFoundError(OPLUS_HANS_CONNECTIVITY_MANAGER);

        int hooks = 0;
        for (Method method : managerClass.getDeclaredMethods()) {
            Class<?>[] types = method.getParameterTypes();
            if (!"isWeakSignalNetWhiteList".equals(method.getName()) || !isBooleanType(method.getReturnType())
                    || types.length != 1 || types[0] != String.class) {
                continue;
            }
            XposedBridge.hookBefore(method, chain ->
                    chain.getArg(0) instanceof String pkg && isGoogleCorePackage(pkg)
                            ? Boolean.TRUE : XposedBridge.PROCEED);
            hooks++;
            printLog("Oplus weak-signal whitelist hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("isWeakSignalNetWhiteList(String)");
    }

    private static boolean signature(Method method, String... expected) {
        Class<?>[] types = method.getParameterTypes();
        if (types.length != expected.length) return false;
        for (int i = 0; i < types.length; i++) if (!types[i].getName().equals(expected[i])) return false;
        return true;
    }

    /** Keep updateGmsRestrict's module notifications while preventing a restricted state. */
    private void startHookSetGmsRestricted() {
        Method setter = XposedHelpers.findMethodExact(
                XposedHelpers.findClass(OPLUS_BG_SCENE_MANAGER, classLoader),
                "setGmsRestricted", boolean.class);
        final Object[] forcedArgs = new Object[]{Boolean.FALSE};
        XposedBridge.intercept(setter, chain -> chain.proceed(forcedArgs));
        printLog("Oplus GMS restriction setter hook active");
    }

    private void startHookOplusProxyBroadcast() {
        int hookCount = 0;
        for (String className : PROXY_BROADCAST_CLASSES) {
            Class<?> proxyClass = XposedHelpers.findClassIfExists(className, classLoader);
            if (proxyClass == null) {
                continue;
            }

            for (Method method : proxyClass.getDeclaredMethods()) {
                if (!"shouldProxy".equals(method.getName())) {
                    continue;
                }
                Object noProxyResult = getNoProxyResult(method.getReturnType());
                if (noProxyResult == UnsupportedResult.VALUE) {
                    printLog("unsupported shouldProxy candidate: " + describeMethod(method));
                    continue;
                }

                final Object finalNoProxyResult = noProxyResult;
                final IntentExtractor intentExtractor = resolveIntentExtractor(method);
                XposedBridge.hookBefore(method, chain -> {
                    if (!isBootComplete) return XposedBridge.PROCEED;
                    Intent intent = intentExtractor.extract(chain);
                    if (intent == null || !FcmTrust.isAction(intent.getAction())) {
                        return XposedBridge.PROCEED;
                    }

                    String target = explicitTarget(intent);
                    if (trustedDelivery(intent, target, chain)) {
                        printLog("Oplus shouldProxy bypass: pkg=" + target
                                + ", action=" + intent.getAction(), true);
                        return finalNoProxyResult;
                    }
                    return XposedBridge.PROCEED;
                });
                hookCount++;
                printLog("Oplus shouldProxy hook active: " + describeMethod(method));
            }
        }
        if (hookCount == 0) {
            throw new NoSuchMethodError("No compatible Oplus shouldProxy method");
        }
    }

    /**
     * ColorOS 17 Osense scene proxy (game / app start / camera) can hold broadcasts for cold
     * targets. Its action list is loaded from cloud-updatable config, so exempt only a
     * BroadcastRecord-attributed GMS RECEIVE to an allowlisted target.
     */
    private void startHookCpnProxyBroadcast() {
        Class<?> actionClass = XposedHelpers.findClassIfExists(OPLUS_BROADCAST_PROXY_ACTION, classLoader);
        if (actionClass == null) throw new NoClassDefFoundError(OPLUS_BROADCAST_PROXY_ACTION);

        int hooks = 0;
        for (Method method : actionClass.getDeclaredMethods()) {
            if (!"enqueueProxyBroadcastLocked".equals(method.getName())
                    || !isBooleanType(method.getReturnType())) {
                continue;
            }
            final IntentExtractor intentExtractor = resolveIntentExtractor(method);
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                Intent intent = intentExtractor.extract(chain);
                if (intent == null || !FcmTrust.isAction(intent.getAction())) return XposedBridge.PROCEED;
                String target = explicitTarget(intent);
                if (trustedDelivery(intent, target, chain)) {
                    printLog("Oplus CpnProxy broadcast bypass: pkg=" + target, true);
                    return Boolean.FALSE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus CpnProxy broadcast hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("BroadcastProxyAction#enqueueProxyBroadcastLocked");
    }

    private void startHookOplusProxyWakeLock() {
        Class<?> wakeLockClass = null;
        for (String className : PROXY_WAKELOCK_CLASSES) {
            wakeLockClass = XposedHelpers.findClassIfExists(className, classLoader);
            if (wakeLockClass != null) {
                break;
            }
        }
        if (wakeLockClass == null) {
            throw new NoClassDefFoundError("OplusProxyWakeLock");
        }

        Method selected = findBestUnfreezeMethod(wakeLockClass);
        if (selected == null) {
            throw new NoSuchMethodError(wakeLockClass.getName() + "#unfreezeIfNeed");
        }
        selected.setAccessible(true);
        java.util.function.IntFunction<Object[]> argFactory =
                buildUnfreezeArgFactory(selected.getParameterTypes());
        if (argFactory == null) {
            throw new NoSuchMethodError("Unsupported " + describeMethod(selected));
        }
        sUnfreezeArgFactory = argFactory;
        sUnfreezeIsStatic = Modifier.isStatic(selected.getModifiers());
        sUnfreezeMethod = selected;
        printLog("Oplus unfreeze method selected: " + describeMethod(selected));

        if (sUnfreezeIsStatic) {
            return;
        }

        int constructorHooks = 0;
        for (Constructor<?> constructor : wakeLockClass.getDeclaredConstructors()) {
            constructor.setAccessible(true);
            XposedBridge.intercept(constructor, chain -> {
                Object result = chain.proceed();
                sOplusProxyWakeLock = chain.getThisObject();
                printLog("OplusProxyWakeLock instance captured");
                return result;
            });
            constructorHooks++;
        }
        if (constructorHooks == 0) {
            throw new NoSuchMethodError(wakeLockClass.getName() + "#<init>");
        }
    }

    private Method findBestUnfreezeMethod(Class<?> clazz) {
        Method best = null;
        int bestScore = -1;
        for (Method method : clazz.getDeclaredMethods()) {
            if (!"unfreezeIfNeed".equals(method.getName())) {
                continue;
            }
            int score = 0;
            for (Class<?> type : method.getParameterTypes()) {
                if (type == int.class || type == Integer.class) score += 4;
                if (WorkSource.class.isAssignableFrom(type)) score += 3;
                if (type == String.class) score += 1;
            }
            if (score > bestScore) {
                best = method;
                bestScore = score;
            }
        }
        return best;
    }

    public static void unfreeze(String target) {
        if (sUnfreezeMethod == null) return;
        unfreeze(target, getTargetUidFromPackageName(target));
    }

    /** UID was freshly resolved by this delivery; callers must not reuse it across events. */
    public static void unfreeze(String target, int uid) {
        Method method = sUnfreezeMethod;
        java.util.function.IntFunction<Object[]> argFactory = sUnfreezeArgFactory;
        if (method == null || argFactory == null || uid < 0) {
            return;
        }
        Object receiver = sUnfreezeIsStatic ? null : sOplusProxyWakeLock;
        if (!sUnfreezeIsStatic && receiver == null) {
            return;
        }

        Object[] args = argFactory.apply(uid);
        try {
            method.invoke(receiver, args);
            printLog("unfreeze " + target + ", uid=" + uid, true);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            printLog("Oplus unfreeze invocation failed: " + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage());
        } catch (Throwable e) {
            printLog("Oplus unfreeze invocation failed: " + e.getClass().getSimpleName()
                    + ": " + e.getMessage());
        }
    }

    public static int beginFcmDeliveryWindow(String target) {
        int uid = getTargetUidFromPackageName(target);
        if (uid < 0) return -1;

        sFcmDeliveryWindows.begin(uid, target, SystemClock.elapsedRealtime());
        printLog("Oplus FCM delivery window: pkg=" + target + ", uid=" + uid
                + ", duration=" + FCM_DELIVERY_WINDOW_MS + "ms", true);
        return uid;
    }

    static boolean isInFcmDeliveryWindow(int uid, String target) {
        return sFcmDeliveryWindows.contains(uid, target, SystemClock.elapsedRealtime())
                && isDeliveryTargetAllowed(target);
    }

    private static String getFcmDeliveryPackage(int uid) {
        return sFcmDeliveryWindows.packageName(uid, SystemClock.elapsedRealtime());
    }

    private static String allowedFcmDeliveryPackage(int uid, long now) {
        String pkg = sFcmDeliveryWindows.packageName(uid, now);
        return isDeliveryTargetAllowed(pkg) ? pkg : null;
    }

    /** Prevent ColorOS background-network control from closing the target socket mid-push. */
    private void startHookOAppNetControlService() {
        Class<?> serviceClass = XposedHelpers.findClassIfExists(
                OPLUS_APP_NET_CONTROL_SERVICE, classLoader);
        if (serviceClass == null) throw new NoClassDefFoundError(OPLUS_APP_NET_CONTROL_SERVICE);

        int hooks = 0;
        for (Method method : serviceClass.getDeclaredMethods()) {
            if (!"hansUpdateFirewallList".equals(method.getName())) continue;
            Class<?>[] types = method.getParameterTypes();
            if (types.length == 0 || !Pair.class.isAssignableFrom(types[0])) continue;

            final int paramCount = types.length;
            XposedBridge.intercept(method, chain -> {
                long now = SystemClock.elapsedRealtime();
                if (!sFcmDeliveryWindows.hasActiveWindow(now)) return chain.proceed();
                Object first = chain.getArg(0);
                if (!(first instanceof Pair<?, ?> update)
                        || !(update.first instanceof Integer uid)
                        || !(update.second instanceof Boolean networkRestore)
                        || networkRestore) {
                    return chain.proceed();
                }
                String pkg = allowedFcmDeliveryPackage(uid, now);
                if (pkg == null) return chain.proceed();
                // true is the restore/remove-from-firewall branch in ColorOS 16+.
                printLog("Oplus FCM socket-close bypass: pkg=" + pkg + ", uid=" + uid, true);
                if (paramCount == 1) {
                    return chain.proceed(new Object[]{Pair.create(uid, true)});
                }
                Object[] rewritten = chain.getArgs().toArray(new Object[paramCount]);
                rewritten[0] = Pair.create(uid, true);
                return chain.proceed(rewritten);
            });
            hooks++;
            printLog("Oplus app network-control hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("hansUpdateFirewallList");
    }

    /** Keep Hans from refreezing the just-woken target while it handles the push. */
    private void startHookHansFcmWindow() {
        Class<?> sceneClass = XposedHelpers.findClassIfExists(OPLUS_HANS_SCENE_MANAGER, classLoader);
        if (sceneClass == null) throw new NoClassDefFoundError(OPLUS_HANS_SCENE_MANAGER);

        int hooks = 0;
        for (Method method : sceneClass.getDeclaredMethods()) {
            String name = method.getName();
            if (!"freeze".equals(name)
                    && !"freezeDirectlyForSceneCombo".equals(name)
                    && !"freezeAndTransState".equals(name)
                    && !"freezeViaSM".equals(name)) {
                continue;
            }
            if (method.getParameterTypes().length == 0) continue;
            boolean stateMachineOnly = "freezeViaSM".equals(name)
                    && method.getReturnType() == void.class;
            Object important = stateMachineOnly
                    ? null : findEnumConstant(method.getReturnType(), "IMPORTANT");
            if (!stateMachineOnly && important == null) continue;

            final Object noFreezeResult = important;
            final String methodName = method.getName();
            XposedBridge.hookBefore(method, chain -> {
                long now = SystemClock.elapsedRealtime();
                if (!sFcmDeliveryWindows.hasActiveWindow(now)) return XposedBridge.PROCEED;
                Object targetObj = chain.getArg(0);
                if (targetObj == null) return XposedBridge.PROCEED;
                int uid = getHansPackageUid(targetObj);
                if (uid >= 0) {
                    String pkg = allowedFcmDeliveryPackage(uid, now);
                    if (pkg != null) {
                        printLog("Oplus FCM Hans-freeze bypass: pkg=" + pkg + ", uid=" + uid
                                + ", method=" + methodName, true);
                        return noFreezeResult;
                    }
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus Hans FCM-window hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("HansSceneManager freeze methods");
    }

    /**
     * The lock-screen Fast Freezer can bypass HansSceneManager's regular freeze methods on
     * cgroup v2 devices. Intercept both the package freeze and the direct UID fast-freeze
     * entry so an in-flight push cannot be suspended through that path either.
     */
    private void startHookHansCGroupFcmWindow() {
        Class<?> cgroupClass = XposedHelpers.findClassIfExists(OPLUS_HANS_CGROUP, classLoader);
        if (cgroupClass == null) throw new NoClassDefFoundError(OPLUS_HANS_CGROUP);

        int hooks = 0;
        for (Method method : cgroupClass.getDeclaredMethods()) {
            if ("hansFreezeLocked".equals(method.getName())
                    && isBooleanType(method.getReturnType())
                    && method.getParameterTypes().length > 0
                    && !method.getParameterTypes()[0].isPrimitive()) {
                XposedBridge.hookBefore(method, chain -> {
                    long now = SystemClock.elapsedRealtime();
                    if (!sFcmDeliveryWindows.hasActiveWindow(now)) return XposedBridge.PROCEED;
                    Object targetObj = chain.getArg(0);
                    if (targetObj == null) return XposedBridge.PROCEED;
                    int uid = getHansPackageUid(targetObj);
                    if (uid >= 0) {
                        String pkg = allowedFcmDeliveryPackage(uid, now);
                        if (pkg != null) {
                            printLog("Oplus FCM cgroup-freeze bypass: pkg=" + pkg + ", uid=" + uid, true);
                            return Boolean.FALSE;
                        }
                    }
                    return XposedBridge.PROCEED;
                });
                hooks++;
                printLog("Oplus Hans cgroup hook active: " + describeMethod(method));
            } else if (isFastFreezeEnter(method)) {
                XposedBridge.hookBefore(method, chain -> {
                    int uid = (Integer) chain.getArg(0);
                    String pkg = allowedFcmDeliveryPackage(uid, SystemClock.elapsedRealtime());
                    if (pkg != null) {
                        printLog("Oplus FCM fast-freeze bypass: pkg=" + pkg + ", uid=" + uid, true);
                        return null;
                    }
                    return XposedBridge.PROCEED;
                });
                hooks++;
                printLog("Oplus Hans fast-freezer hook active: " + describeMethod(method));
            }
        }
        if (hooks == 0) throw new NoSuchMethodError("HansCGroup freeze methods");
    }

    private static boolean isFastFreezeEnter(Method method) {
        if (method.getReturnType() != void.class) return false;
        String name = method.getName();
        Class<?>[] types = method.getParameterTypes();
        if ("fastFreezeEnter".equals(name)) {
            return types.length == 2 && types[0] == int.class && types[1] == String.class;
        }
        return "FastFreezeEnter".equals(name) && types.length == 1 && types[0] == int.class;
    }

    private static final Object[] EMPTY_ARGS = new Object[0];
    private volatile Method sHansGetUidMethod;

    private int getHansPackageUid(Object hansPackage) {
        try {
            Method method = sHansGetUidMethod;
            if (method == null || !method.getDeclaringClass().isInstance(hansPackage)) {
                method = XposedHelpers.findMethodExact(hansPackage.getClass(), "getUid");
                sHansGetUidMethod = method;
            }
            Object uid = method.invoke(hansPackage, EMPTY_ARGS);
            return uid instanceof Integer ? (Integer) uid : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static java.util.function.IntFunction<Object[]> buildUnfreezeArgFactory(Class<?>[] types) {
        Object[] template = new Object[types.length];
        int uidSlot = -1;
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            if (type == int.class || type == Integer.class) {
                if (uidSlot < 0) {
                    uidSlot = i;
                } else {
                    template[i] = 0;
                }
            } else if (WorkSource.class.isAssignableFrom(type)) {
                template[i] = new WorkSource();
            } else if (type == String.class || CharSequence.class.isAssignableFrom(type)) {
                template[i] = "FCMFix";
            } else if (type == boolean.class || type == Boolean.class) {
                template[i] = Boolean.FALSE;
            } else if (type == long.class || type == Long.class) {
                template[i] = 0L;
            } else if (type == float.class || type == Float.class) {
                template[i] = 0F;
            } else if (type == double.class || type == Double.class) {
                template[i] = 0D;
            } else if (!type.isPrimitive()) {
                template[i] = null;
            } else {
                return null;
            }
        }
        if (uidSlot < 0) return null;
        if (types.length == 1) return uid -> new Object[]{uid};
        final int targetSlot = uidSlot;
        return uid -> {
            Object[] args = template.clone();
            args[targetSlot] = uid;
            return args;
        };
    }

    private void startHookIsGoogleRestricInfoOn() {
        int hooks = hookAllMethods(OPLUS_STARTUP_STRATEGY,
                "isGoogleRestricInfoOn", Boolean.FALSE);
        if (hooks == 0) throw new NoSuchMethodError("isGoogleRestricInfoOn");
    }

    /**
     * ColorOS CN keeps per-component classify restriction lists that are skipped on the
     * international build. This check runs before the normal broadcast/service allow-list
     * decision, so only bypass it for an actual FCM intent addressed to an enabled target.
     */
    private void startHookAppClassifyRestricted() {
        Class<?> strategyClass = XposedHelpers.findClassIfExists(OPLUS_STARTUP_STRATEGY, classLoader);
        if (strategyClass == null) throw new NoClassDefFoundError(OPLUS_STARTUP_STRATEGY);

        int hooks = 0;
        for (Method method : strategyClass.getDeclaredMethods()) {
            if (!"isAppClassifyRestricted".equals(method.getName())
                    || !isBooleanType(method.getReturnType())) {
                continue;
            }
            // ColorOS 17 adds isAppClassifyRestricted(int,String,String,Long), a per-user
            // lookup with no Intent. It is not a delivery decision; skip it silently.
            if (!java.util.Arrays.asList(method.getParameterTypes()).contains(Intent.class)) continue;
            if (attributionIndex(method) < 0) {
                logOnce("Unsupported Oplus delivery signature: " + describeMethod(method));
                continue;
            }
            final IntentExtractor intentExtractor = resolveIntentExtractor(method);
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                Intent intent = intentExtractor.extract(chain);
                if (intent == null || !FcmTrust.isAction(intent.getAction())) return XposedBridge.PROCEED;

                String target = explicitTarget(intent);
                if (trustedDelivery(intent, target, chain)) {
                    printLog("Oplus classify restriction bypass: pkg=" + target
                            + ", action=" + intent.getAction(), true);
                    return Boolean.FALSE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus classify hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("isAppClassifyRestricted");
    }

    /**
     * On ColorOS 16 the GMS-to-app delivery path is tagged as type "bsgcm" and still
     * passes through isAllowAutoStartByList even when google_restric_info is disabled.
     */
    private void startHookGcmBindService() {
        Class<?> managerClass = XposedHelpers.findClassIfExists(OPLUS_APP_STARTUP_MANAGER, classLoader);
        if (managerClass == null) throw new NoClassDefFoundError(OPLUS_APP_STARTUP_MANAGER);

        int hooks = 0;
        for (Method method : managerClass.getDeclaredMethods()) {
            if (!"isAllowStartFromBindService".equals(method.getName())
                    || !isBooleanType(method.getReturnType())) {
                continue;
            }
            if (attributionIndex(method) < 0) {
                logOnce("Unsupported Oplus delivery signature: " + describeMethod(method));
                continue;
            }
            final IntentExtractor intentExtractor = resolveIntentExtractor(method);
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                java.util.List<Object> args = chain.getArgs();
                if (!hasStringArgument(args, TYPE_BIND_SERVICE_FROM_GCM)
                        && !hasStringArgument(args, START_PROCESS_FROM_GCM_BIND_SERVICE)) {
                    return XposedBridge.PROCEED;
                }
                Intent intent = intentExtractor.extract(chain);
                String target = explicitTarget(intent);
                if (trustedDelivery(intent, target, chain)) {
                    printLog("Oplus GCM bind-service bypass: pkg=" + target, true);
                    return Boolean.TRUE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus GCM bind hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("isAllowStartFromBindService");
    }

    /** Older Firebase delivery variants use startService instead of the GCM bind path. */
    private void startHookFcmStartService() {
        Class<?> managerClass = XposedHelpers.findClassIfExists(OPLUS_APP_STARTUP_MANAGER, classLoader);
        if (managerClass == null) throw new NoClassDefFoundError(OPLUS_APP_STARTUP_MANAGER);

        int hooks = 0;
        for (Method method : managerClass.getDeclaredMethods()) {
            if (!"isAllowStartFromStartService".equals(method.getName())
                    || !isBooleanType(method.getReturnType())) {
                continue;
            }
            if (attributionIndex(method) < 0) {
                logOnce("Unsupported Oplus delivery signature: " + describeMethod(method));
                continue;
            }
            final IntentExtractor intentExtractor = resolveIntentExtractor(method);
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                Intent intent = intentExtractor.extract(chain);
                if (intent == null || !FcmTrust.isAction(intent.getAction())) return XposedBridge.PROCEED;

                String target = explicitTarget(intent);
                if (trustedDelivery(intent, target, chain)) {
                    printLog("Oplus FCM start-service bypass: pkg=" + target
                            + ", action=" + intent.getAction(), true);
                    return Boolean.TRUE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus FCM start hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("isAllowStartFromStartService");
    }

    /**
     * The CN ELSA policy gives GMS/GSF/Play a broad Hans prevent mask. Returning the
     * framework's NOT_PROXY result here is the runtime equivalent of clearing that mask,
     * without changing the XML or weakening restrictions for unrelated packages.
     */
    private void startHookHansGmsRestriction() {
        Class<?> configClass = XposedHelpers.findClassIfExists(OPLUS_HANS_DB_CONFIG, classLoader);
        if (configClass == null) throw new NoClassDefFoundError(OPLUS_HANS_DB_CONFIG);

        int hooks = 0;
        for (Method method : configClass.getDeclaredMethods()) {
            if (!"isSysRestrictionCpn".equals(method.getName())) continue;
            Object notProxy = findEnumConstant(method.getReturnType(), "NOT_PROXY");
            if (notProxy == null) continue;

            final Object finalNotProxy = notProxy;
            XposedBridge.hookBefore(method, chain -> {
                if (chain.getArg(0) instanceof String packageName && isGoogleCorePackage(packageName)) {
                    printLog("Oplus Hans GMS restriction bypass: pkg=" + packageName, true);
                    return finalNotProxy;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
            printLog("Oplus Hans restriction hook active: " + describeMethod(method));
        }
        if (hooks == 0) throw new NoSuchMethodError("isSysRestrictionCpn");
    }

    private int hookAllMethods(String className, String methodName, Object result) {
        Class<?> clazz = XposedHelpers.findClassIfExists(className, classLoader);
        if (clazz == null) return 0;
        int hooks = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            if (!methodName.equals(method.getName())) continue;
            if (result == null && method.getReturnType() != void.class) {
                continue;
            }
            if (result == Boolean.FALSE && method.getReturnType() != boolean.class
                    && method.getReturnType() != Boolean.class) {
                continue;
            }
            XposedBridge.hookBefore(method, chain -> result);
            hooks++;
            printLog("Oplus restriction hook active: " + describeMethod(method));
        }
        return hooks;
    }

    private static boolean hasStringArgument(java.util.List<Object> args, String expected) {
        for (int i = 0, n = args.size(); i < n; i++) {
            if (expected.equals(args.get(i))) return true;
        }
        return false;
    }

    private boolean isGoogleCorePackage(String packageName) {
        return "com.google.android.gms".equals(packageName)
                || "com.google.android.gsf".equals(packageName)
                || "com.android.vending".equals(packageName);
    }

    private Object findEnumConstant(Class<?> type, String wantedName) {
        if (!type.isEnum()) return null;
        Object[] constants = type.getEnumConstants();
        if (constants == null) return null;
        for (Object constant : constants) {
            if (wantedName.equals(((Enum<?>) constant).name())) return constant;
        }
        return null;
    }

    private interface IntentExtractor {
        Intent extract(io.github.libxposed.api.XposedInterface.Chain chain);
    }

    private static IntentExtractor resolveIntentExtractor(Method method) {
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (Intent.class.isAssignableFrom(types[i])) {
                final int index = i;
                return chain -> chain.getArg(index) instanceof Intent intent ? intent : null;
            }
        }
        for (int i = 0; i < types.length; i++) {
            if (types[i].isPrimitive() || types[i] == String.class) continue;
            java.lang.reflect.Field field = XposedHelpers.findFieldIfExists(types[i], "intent");
            if (field != null && Intent.class.isAssignableFrom(field.getType())) {
                final int index = i;
                final java.lang.reflect.Field intentField = field;
                return chain -> {
                    Object holder = chain.getArg(index);
                    if (holder == null) return null;
                    try {
                        Object nested = intentField.get(holder);
                        return nested instanceof Intent intent ? intent : null;
                    } catch (Throwable ignored) {
                        return null;
                    }
                };
            }
        }
        return chain -> null;
    }

    private Object getNoProxyResult(Class<?> returnType) {
        if (returnType == boolean.class || returnType == Boolean.class) {
            return Boolean.FALSE;
        }
        if (returnType.isEnum()) {
            Object[] constants = returnType.getEnumConstants();
            if (constants != null) {
                String[] preferred = new String[]{"NOT_INCLUDE", "NOT_PROXY", "ALLOW", "PASS"};
                for (String name : preferred) {
                    for (Object constant : constants) {
                        if (name.equals(((Enum<?>) constant).name())) {
                            return constant;
                        }
                    }
                }
            }
        }
        return UnsupportedResult.VALUE;
    }

    private enum UnsupportedResult { VALUE }
}
