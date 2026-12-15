package io.github.zopulus.ffc.xposed;

import android.annotation.SuppressLint;
import java.lang.reflect.Method;
import io.github.zopulus.ffc.util.ConfigSnapshot;
import io.github.zopulus.ffc.util.ConfigCodec;
import io.github.zopulus.ffc.util.HookConfig;
import org.json.JSONObject;
import io.github.zopulus.ffc.util.ConfigSchema;
import io.github.zopulus.ffc.util.DiagnosticLogger;
import android.os.SystemClock;
import io.github.zopulus.ffc.util.FcmTrust;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.os.UserManager;
import android.util.Log;

import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;

import java.util.Set;

public abstract class XposedModule {
    private static volatile String selfPackageName = "UNKNOWN";
    /**
     * 模块应用自身的包名。改动包名时请同步修改这里与 app/build.gradle 的 applicationId。
     */
    public static final String SELF_PACKAGE_NAME = "io.github.zopulus.ffc";

    protected final ClassLoader classLoader;
    static final String TAG = "FcmFix";
    private static volatile ConfigSnapshot config;
    private static final HookConfig hookConfig = new HookConfig();
    private static boolean reloadRequested;

    @SuppressLint("StaticFieldLeak")
    protected static volatile Context context = null;
    private static final java.util.concurrent.CopyOnWriteArrayList<XposedModule> instances = new java.util.concurrent.CopyOnWriteArrayList<>();
    private static boolean updateReceiverRegistered;
    public static volatile boolean isBootComplete = false;
    private static Thread loadConfigThread = null;
    private static volatile boolean bootInitThreadStarted = false;
    private static volatile boolean bootInitInvoked = false;

    protected XposedModule(final ClassLoader classLoader) {
        this.classLoader = classLoader;
        instances.add(this);
    }

    public static void setSelfPackageName(String packageName) {
        selfPackageName = packageName;
    }

    private static volatile boolean contextHookInstalled = false;

    public static synchronized void ensureContextHook(final ClassLoader classLoader) {
        if (context != null || contextHookInstalled) {
            return;
        }
        contextHookInstalled = true;
        try {
            java.lang.reflect.Method method = XposedHelpers.findMethodExact(
                    XposedHelpers.findClass("android.content.ContextWrapper", classLoader),
                    "attachBaseContext", Context.class);
            final io.github.libxposed.api.XposedInterface.HookHandle[] handleRef =
                    new io.github.libxposed.api.XposedInterface.HookHandle[1];
            handleRef[0] = XposedBridge.intercept(method, chain -> {
                Object result = chain.proceed();
                if (context == null && chain.getThisObject() instanceof Context candidate) {
                    Context appContext = candidate.getApplicationContext();
                    initSystemServerContext(appContext != null ? appContext : candidate);
                }
                io.github.libxposed.api.XposedInterface.HookHandle handle = handleRef[0];
                if (context != null && handle != null) {
                    handleRef[0] = null;
                    try {
                        handle.unhook();
                    } catch (Throwable ignored) {
                    }
                }
                return result;
            });
        } catch (Throwable e) {
            printLog("hook ContextWrapper.attachBaseContext 失败: " + e.getMessage());
        }
    }

    /**
     * system_server 专用：主动获取系统上下文。
     * <p>
     * 现代 Xposed API 的 onSystemServerStarting 在 SystemServer.startBootstrapServices 时回调，
     * 此时系统 Application 的 attachBaseContext 早已执行完毕，initContext 里的 hook
     * 在 system_server 中可能永远不会触发，导致 isBootComplete/config 永远无法初始化。
     * 因此这里直接通过 ActivityThread 反射拿到系统上下文。
     */
    public static void initSystemServerContext(Context systemContext) {
        if (context != null || systemContext == null) {
            return;
        }
        context = systemContext;
        startBootInitThread();
    }

    /**
     * 等待用户解锁后执行模块初始化。启动早期 AMS/UserManager 可能尚未注册，
     * 因此带重试；同时尽早注册 ACTION_USER_UNLOCKED 接收器作为兜底。
     */
    private static void startBootInitThread() {
        if (bootInitThreadStarted) {
            return;
        }
        bootInitThreadStarted = true;
        new Thread(() -> {
            boolean receiverRegistered = false;
            try {
                while (!bootInitInvoked) {
                    try {
                        UserManager userManager = context.getSystemService(UserManager.class);
                        if (userManager != null && userManager.isUserUnlocked()) {
                            callAllOnCanReadConfig();
                            // Registration may fail while services are starting. Keep polling
                            // until initialization actually succeeds, even after unlock.
                            if (bootInitInvoked) return;
                        }
                    } catch (Throwable ignored) {
                    }
                    if (!receiverRegistered) {
                        try {
                            IntentFilter userUnlockIntentFilter = new IntentFilter();
                            userUnlockIntentFilter.addAction(Intent.ACTION_USER_UNLOCKED);
                            context.registerReceiver(unlockBroadcastReceive, userUnlockIntentFilter);
                            receiverRegistered = true;
                        } catch (Throwable ignored) {
                        }
                    }
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException e) {
                        return;
                    }
                }
            } finally {
                if (receiverRegistered) {
                    try {
                        context.unregisterReceiver(unlockBroadcastReceive);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "fcmfix-boot-init").start();
    }

    private static synchronized void callAllOnCanReadConfig() {
        if (bootInitInvoked) {
            return;
        }
        if (!initReceiver()) return;
        bootInitInvoked = true;
        // 开机/解锁时立即加载一次配置，避免第一条 FCM 推送因配置未加载而被丢弃
        onUpdateConfig();
        HookInstaller.reportAsync(context, selfPackageName, true);
        for (XposedModule instance : instances) {
            try {
                instance.onCanReadConfig();
            } catch (Throwable e) {
                printLog(e.getMessage());
            }
        }
    }

    protected void onCanReadConfig() throws Throwable {
    }

    protected static ConfigSnapshot currentConfig() { return config; }

    protected static boolean isConfigurationReady() { return config != null; }
    protected void onConfigLoaded(ConfigSnapshot previous, ConfigSnapshot current) throws Throwable { }
    protected void onServiceConnected() { }
    private static void notifyConfigLoaded(ConfigSnapshot previous) {
        for (XposedModule instance : instances) {
            try { instance.onConfigLoaded(previous, config); }
            catch (Throwable error) { printLog("Config reconciliation failed: " + error); }
        }
    }

    protected static void printLog(String text) {
        printLog(text, false);
    }

    private static final DiagnosticLogger diagnosticLogger = new DiagnosticLogger(
            text -> XposedBridge.log("[fcmfix] " + text),
            error -> Log.w(TAG, "Diagnostic log failed; further logging warnings suppressed", error));

    protected static void printLog(String text, boolean diagnostic) {
        diagnosticLogger.log("[" + selfPackageName + "]" + text, diagnostic,
                SystemClock.elapsedRealtime());
    }

    protected void checkUserDeviceUnlockAndUpdateConfig() {
        if (context == null || !bootInitInvoked || loadConfigThread != null) {
            return;
        }
        try {
            UserManager userManager = context.getSystemService(UserManager.class);
            if (userManager != null && userManager.isUserUnlocked()) {
                onUpdateConfig();
            }
        } catch (Throwable e) {
            printLog("更新配置文件失败: " + e.getMessage());
        }
    }

    private static final BroadcastReceiver unlockBroadcastReceive = new BroadcastReceiver() {
        public void onReceive(Context _context, Intent intent) {
            String action = intent.getAction();
            if (Intent.ACTION_USER_UNLOCKED.equals(action)) {
                callAllOnCanReadConfig();
            }
        }
    };

    protected static boolean isDeliveryTargetAllowed(String packageName) {
        ConfigSnapshot snapshot = config;
        return snapshot != null && packageName != null && snapshot.allowList.contains(packageName);
    }

    protected boolean targetIsAllow(String packageName) {
        ConfigSnapshot snapshot = config;
        if (snapshot == null) checkUserDeviceUnlockAndUpdateConfig();
        return packageName != null && (SELF_PACKAGE_NAME.equals(packageName)
                || snapshot != null && snapshot.allowList.contains(packageName));
    }

    protected boolean getBooleanConfig(String key, boolean defaultValue) {
        ConfigSnapshot snapshot = config;
        if (snapshot == null) {
            checkUserDeviceUnlockAndUpdateConfig();
            return defaultValue;
        }
        return snapshot.options.getOrDefault(key, defaultValue);
    }

    protected static synchronized void onUpdateConfig() {
        reloadRequested = true;
        if (loadConfigThread != null) return;
        loadConfigThread = new Thread(() -> {
            while (true) {
                synchronized (XposedModule.class) {
                    if (!reloadRequested) {
                        loadConfigThread = null;
                        return;
                    }
                    reloadRequested = false;
                }
                ConfigSnapshot previous = config;
                try {
                    reloadLatestConfig();
                    isBootComplete = true;
                    notifyConfigLoaded(previous);
                } catch (Throwable e) {
                    printLog("Config reload failed: " + e.getMessage());
                }
            }
        }, "FCMFix-config");
        loadConfigThread.start();
    }

    private static void reloadLatestConfig() throws Throwable {
        ConfigSnapshot remote = null;
        JSONObject local = null;
        Throwable failure = null;
        try {
            SharedPreferences preferences = XposedBridge.getRemotePreferences("config");
            remote = preferences == null ? null : ConfigCodec.fromPreferences(preferences.getAll());
        } catch (Throwable error) { failure = error; }
        try { local = loadConfigFromContentProvider(); }
        catch (Throwable error) { failure = error; }
        if (local == null && remote == null && failure != null) throw failure;
        config = hookConfig.resolve(local, remote);
    }

    private static JSONObject loadConfigFromContentProvider() throws Exception {
        if (context == null) {
            throw new IllegalStateException("context 不可用");
        }
        Cursor cursor = null;
        try {
            cursor = context.getContentResolver().query(
                    Uri.parse("content://" + SELF_PACKAGE_NAME + ".provider/config"),
                    null, ConfigSchema.HOOK_SNAPSHOT, null, null);
            if (cursor == null || cursor.getCount() == 0) {
                throw new IllegalStateException("provider 无数据");
            }
            cursor.moveToFirst();
            int keyColumn = cursor.getColumnIndexOrThrow("key");
            int valueColumn = cursor.getColumnIndexOrThrow("value");
            if (!ConfigSchema.HOOK_SNAPSHOT.equals(cursor.getString(keyColumn))) {
                throw new IllegalStateException("provider 快照格式无效");
            }
            return new JSONObject(cursor.getString(valueColumn));
        } finally {
            if (cursor != null) {
                cursor.close();
            }
        }
    }

    private static synchronized boolean initReceiver() {
        if (context == null) return false;
        if (!updateReceiverRegistered) {
            try {
                IntentFilter filter = new IntentFilter(ConfigSchema.ACTION_UPDATE_CONFIG);
                if ("android".equals(selfPackageName)) {
                    filter.addAction(ConfigSchema.ACTION_REFRESH_STATISTICS);
                    filter.addAction(ConfigSchema.ACTION_RECONNECT_FCM);
                }
                BroadcastReceiver receiver = new BroadcastReceiver() {
                    public void onReceive(Context receiverContext, Intent intent) {
                        if (intent == null) return;
                        String action = intent.getAction();
                        if (ConfigSchema.ACTION_UPDATE_CONFIG.equals(action)) {
                            onUpdateConfig();
                            boolean serviceConnected = intent.getBooleanExtra(ConfigSchema.EXTRA_SERVICE_CONNECTED, false);
                            HookInstaller.reportAsync(context, selfPackageName, serviceConnected);
                            if (serviceConnected) {
                                for (XposedModule instance : instances) instance.onServiceConnected();
                            }
                        } else if (ConfigSchema.ACTION_REFRESH_STATISTICS.equals(action)
                                && "android".equals(selfPackageName)) {
                            HookInstaller.reportAsync(context, selfPackageName, false);
                            PushEventReporter.onManagerRefresh(context, intent.getBooleanExtra("resetCache", false));
                        } else if (ConfigSchema.ACTION_RECONNECT_FCM.equals(action)
                                && "android".equals(selfPackageName)) {
                            boolean sent = OplusGoogleNetworkFix.triggerGmsReconnectOrHeartbeat();
                            if (isOrderedBroadcast()) {
                                setResultCode(sent ? android.app.Activity.RESULT_OK : android.app.Activity.RESULT_CANCELED);
                            }
                            if (sent) PushEventReporter.refreshAfterReconnect(context);
                        }
                    }
                };
                context.registerReceiver(receiver, filter,
                        SELF_PACKAGE_NAME + ".permission.CONFIG", null, Context.RECEIVER_EXPORTED);
                updateReceiverRegistered = true;
            } catch (Throwable error) { printLog("Config receiver registration will retry: " + error); }
        }
        return updateReceiverRegistered;
    }

    private static final Set<String> warnings = java.util.concurrent.ConcurrentHashMap.newKeySet();
    protected static void logOnce(String message) {
        if (warnings.size() < 64 && warnings.add(message)) printLog(message);
    }

    protected static boolean isGmsUid(int uid) {
        if (!isCurrentUserAppUid(uid) || context == null) return false;
        int cachedUid = ColorOs17Compat.gmsUid(context);
        if (cachedUid >= 10_000) return uid == cachedUid;
        try {
            return FcmTrust.isGmsSender(uid, context.getPackageManager().getPackagesForUid(uid));
        } catch (RuntimeException error) {
            printLog("Cannot verify GMS UID: " + error.getMessage());
            return false;
        }
    }

    private static final int MY_USER_ID = android.os.Process.myUid() / 100_000;

    private static boolean isCurrentUserAppUid(int uid) {
        // Never attribute a work-profile sender to the personal-profile target.
        return uid >= 10_000 && (uid / 100_000) == MY_USER_ID;
    }

    private static final java.util.concurrent.ConcurrentHashMap<Method, Integer> ATTRIBUTION_INDICES =
            new java.util.concurrent.ConcurrentHashMap<>();

    protected static String explicitTarget(Intent intent) {
        if (intent == null) return null;
        return FcmTrust.target(intent.getPackage(), intent.getComponent() == null
                ? null : intent.getComponent().getPackageName());
    }

    protected static int attributionIndex(Method method) {
        return ATTRIBUTION_INDICES.computeIfAbsent(method, XposedModule::resolveAttributionCallerIndex);
    }

    private static int resolveAttributionCallerIndex(Method candidate) {
        if (candidate.getReturnType() != boolean.class) return -1;
        String owner = candidate.getDeclaringClass().getName();
        String name = candidate.getName();
        Class<?>[] types = candidate.getParameterTypes();
        if ("com.android.server.am.OplusAppStartupManager$OplusStartupStrategy".equals(owner)) {
            return "isAppClassifyRestricted".equals(name)
                    && types.length == 6
                    && types[0] == String.class && types[1] == String.class && types[2] == String.class
                    && types[3] == int.class && types[4] == int.class && types[5] == Intent.class
                    ? 3 : -1;
        }
        if (!"com.android.server.am.OplusAppStartupManager".equals(owner) || types.length != 6) {
            return -1;
        }
        if ("isAllowStartFromBindService".equals(name)
                && "com.android.server.am.ProcessRecord".equals(types[0].getName())
                && types[1] == String.class && types[2] == int.class
                && "com.android.server.am.ServiceRecord".equals(types[3].getName())
                && types[4] == Intent.class && types[5] == String.class) {
            return 2;
        }
        if ("isAllowStartFromStartService".equals(name)
                && "com.android.server.am.ProcessRecord".equals(types[0].getName())
                && types[1] == int.class && types[2] == int.class && types[3] == String.class
                && "com.android.server.am.ServiceRecord".equals(types[4].getName())
                && types[5] == Intent.class) {
            return 2;
        }
        return -1;
    }

    private static volatile java.lang.reflect.Field sBroadcastRecordIntentField;
    private static volatile java.lang.reflect.Field sBroadcastRecordCallingUidField;
    private static volatile java.lang.reflect.Field sServiceRecordAppInfoField;

    private static Object readServiceRecordAppInfo(Object serviceRecord) throws IllegalAccessException {
        if (serviceRecord == null) return null;
        java.lang.reflect.Field field = sServiceRecordAppInfoField;
        if (field == null) {
            field = XposedHelpers.findFieldIfExists(serviceRecord.getClass(), "appInfo");
            if (field == null) throw new NoSuchFieldError("ServiceRecord#appInfo");
            sServiceRecordAppInfoField = field;
        }
        return field.get(serviceRecord);
    }

    private static Intent readBroadcastRecordIntent(Object record) throws IllegalAccessException {
        java.lang.reflect.Field field = sBroadcastRecordIntentField;
        if (field == null) {
            field = XposedHelpers.findFieldIfExists(record.getClass(), "intent");
            if (field == null) throw new NoSuchFieldError("BroadcastRecord#intent");
            sBroadcastRecordIntentField = field;
        }
        Object raw = field.get(record);
        return raw instanceof Intent ? (Intent) raw : null;
    }

    private static int readBroadcastRecordCallingUid(Object record) throws IllegalAccessException {
        java.lang.reflect.Field field = sBroadcastRecordCallingUidField;
        if (field == null) {
            field = XposedHelpers.findFieldIfExists(record.getClass(), "callingUid");
            if (field == null) throw new NoSuchFieldError("BroadcastRecord#callingUid");
            sBroadcastRecordCallingUidField = field;
        }
        return field.getInt(record);
    }

    protected boolean trustedDelivery(Intent intent, String target,
                                      io.github.libxposed.api.XposedInterface.Chain chain) {
        // Require a coherent, explicit destination. Do not select an arbitrary allowlisted string argument.
        if (!isBootComplete || intent == null || target == null || !target.equals(explicitTarget(intent))
                || !targetIsAllow(target)) return false;
        try {
            java.util.List<Object> args = chain.getArgs();
            // A queued broadcast is attributed by BroadcastRecord, never by ambient Binder identity.
            for (int i = 0, n = args.size(); i < n; i++) {
                Object arg = args.get(i);
                if (arg == null || !"com.android.server.am.BroadcastRecord".equals(arg.getClass().getName())) continue;
                return readBroadcastRecordIntent(arg) == intent
                        && FcmTrust.RECEIVE.equals(intent.getAction())
                        && isGmsUid(readBroadcastRecordCallingUid(arg));
            }
            if (chain.getExecutable() instanceof Method method) {
                int index = attributionIndex(method);
                if (index >= 0) {
                    int callerUid = (Integer) args.get(index);
                    String methodName = method.getName();
                    int targetAppUid = -1;
                    // Validate the actual callee too, not only the Intent destination.
                    if ("isAppClassifyRestricted".equals(methodName)) {
                        if (!target.equals(args.get(1))) return false;
                    } else {
                        int serviceIndex = "isAllowStartFromBindService".equals(methodName) ? 3 : 4;
                        Object info = readServiceRecordAppInfo(args.get(serviceIndex));
                        if (!(info instanceof android.content.pm.ApplicationInfo appInfo)
                                || !target.equals(appInfo.packageName)) return false;
                        targetAppUid = appInfo.uid;
                    }
                    boolean gms = isGmsUid(callerUid);
                    boolean selfInWindow = false;
                    if (!gms && isCurrentUserAppUid(callerUid)
                            && OplusProxyFix.isInFcmDeliveryWindow(callerUid, target)) {
                        if (targetAppUid >= 10000) {
                            selfInWindow = callerUid == targetAppUid;
                        } else {
                            String[] packages = context.getPackageManager().getPackagesForUid(callerUid);
                            selfInWindow = packages != null && java.util.Arrays.asList(packages).contains(target);
                        }
                    }
                    boolean gcmBind = "isAllowStartFromBindService".equals(methodName)
                            && "bsgcm".equals(args.get(5));
                    boolean trusted = FcmTrust.allowsService(intent.getAction(), gms, selfInWindow, gcmBind);
                    if (trusted && gms) OplusProxyFix.beginFcmDeliveryWindow(target);
                    if (!trusted) logOnce("FCM rejected: untrusted service sender uid=" + callerUid
                            + ", target=" + target + ", method=" + methodName);
                    return trusted;
                }
            }
            // Only the synchronous broadcast path may inherit the verified entry context.
            return FcmTrust.matches(intent.getAction(), target);
        } catch (Throwable error) {
            logOnce("Unsupported delivery attribution: " + chain.getExecutable() + ": " + error);
            return false;
        }
    }

    protected static boolean isBooleanType(Class<?> type) {
        return type == boolean.class || type == Boolean.class;
    }

    protected static int getTargetUidFromPackageName(String packageName) {
        if (packageName == null || context == null) return -1;
        try {
            return context.getPackageManager().getPackageUid(packageName, 0);
        } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
            return -1;
        }
    }

    protected static String describeMethod(Method method) {
        StringBuilder result = new StringBuilder(method.getDeclaringClass().getName())
                .append('#').append(method.getName()).append('(');
        Class<?>[] types = method.getParameterTypes();
        for (int i = 0; i < types.length; i++) {
            if (i > 0) result.append(',');
            result.append(types[i].getSimpleName());
        }
        return result.append("): ").append(method.getReturnType().getSimpleName()).toString();
    }
}
