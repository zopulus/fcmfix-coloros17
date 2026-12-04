package io.github.zopulus.ffc.xposed;

import android.content.Intent;

import java.lang.reflect.Method;

import io.github.zopulus.ffc.libxposed.XposedBridge;
import io.github.zopulus.ffc.libxposed.XposedHelpers;
import io.github.zopulus.ffc.util.FcmTrust;

public class AutoStartFix extends XposedModule {
    public AutoStartFix(ClassLoader classLoader){
        super(classLoader);
        HookInstaller.install("AutoStartFix", this::startHook);
    }

    protected void startHook() {
        Class<?> clazz = XposedHelpers.findClassIfExists("com.android.server.am.OplusAppStartupManager", classLoader);
        if (clazz == null) {
            throw new NoClassDefFoundError("com.android.server.am.OplusAppStartupManager");
        }
        int hooks = 0;
        for (Method method : clazz.getDeclaredMethods()) {
            if (!"shouldPreventSendReceiverReal".equals(method.getName())
                    || method.getParameterTypes().length != 4
                    || !isBooleanType(method.getReturnType())) {
                continue;
            }
            final java.lang.reflect.Field intentField =
                    XposedHelpers.findFieldIfExists(method.getParameterTypes()[0], "intent");
            XposedBridge.hookBefore(method, chain -> {
                if (!isBootComplete) return XposedBridge.PROCEED;
                Object holder = chain.getArg(0);
                if (holder == null) return XposedBridge.PROCEED;
                Object rawIntent = null;
                try {
                    rawIntent = intentField != null
                            ? intentField.get(holder)
                            : XposedHelpers.getObjectField(holder, "intent");
                } catch (Throwable ignored) {
                }
                if (rawIntent instanceof Intent intent
                        && FcmTrust.isAction(intent.getAction())
                        && trustedDelivery(intent, explicitTarget(intent), chain)) {
                    return Boolean.FALSE;
                }
                return XposedBridge.PROCEED;
            });
            hooks++;
        }
        if (hooks == 0) {
            throw new NoSuchMethodError("OplusAppStartupManager#shouldPreventSendReceiverReal");
        }
    }

}
