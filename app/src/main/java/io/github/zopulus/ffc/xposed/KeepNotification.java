package io.github.zopulus.ffc.xposed;

import android.service.notification.NotificationListenerService;

import java.lang.reflect.Method;
import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;
import io.github.zopulus.ffc.util.ConfigSchema;

public class KeepNotification extends XposedModule {

    public KeepNotification(ClassLoader classLoader) {
        super(classLoader);
        HookInstaller.install("NotificationManagerService.cancelAllNotificationsInt", this::startHook);
    }

    protected void startHook() throws NoSuchMethodError, XposedHelpers.ClassNotFoundError {
        Class<?> clazz = XposedHelpers.findClass("com.android.server.notification.NotificationManagerService", classLoader);
        int hooks = 0;
        for (Method targetMethod : clazz.getDeclaredMethods()) {
            if (!"cancelAllNotificationsInt".equals(targetMethod.getName())) continue;
            Class<?>[] types = targetMethod.getParameterTypes();
            if (targetMethod.getReturnType() != void.class || types.length != 8
                    || types[0] != int.class || types[1] != int.class
                    || types[2] != String.class || types[3] != String.class
                    || types[4] != int.class || types[5] != int.class
                    || types[6] != int.class || types[7] != int.class) {
                logOnce("Unsupported notification signature: " + targetMethod);
                continue;
            }
            final int finalReasonIdx = 7;
            final int finalPkgIdx = 2;
            hooks++;
            XposedBridge.hookBefore(targetMethod, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                if (!(chain.getArg(finalReasonIdx) instanceof Integer reason)
                        || !(chain.getArg(finalPkgIdx) instanceof String pkg)) {
                    return XposedBridge.PROCEED;
                }
                if (reason != NotificationListenerService.REASON_PACKAGE_CHANGED
                        && reason != 10020 && reason != 10021) {
                    return XposedBridge.PROCEED;
                }
                if (getBooleanConfig(ConfigSchema.KEY_DISABLE_AUTO_CLEAN_NOTIFICATION, false)
                        && targetIsAllow(pkg)) {
                    return null;
                }
                return XposedBridge.PROCEED;
            });
        }
        if (hooks == 0) throw new NoSuchMethodError();
    }
}
