package io.github.zopulus.ffc.libxposed;

import android.content.SharedPreferences;

import java.lang.reflect.Constructor;
import java.lang.reflect.Executable;
import java.lang.reflect.Member;
import java.lang.reflect.Method;

import io.github.libxposed.api.XposedInterface;

public final class XposedBridge {

    /** Sentinel returned by {@link BeforeInterceptor} to continue into the original method. */
    public static final Object PROCEED = new Object();
    private static XposedInterface xposedInterface;

    public interface BeforeInterceptor {
        Object before(XposedInterface.Chain chain) throws Throwable;
    }

    public interface Interceptor {
        Object intercept(XposedInterface.Chain chain) throws Throwable;
    }

    private XposedBridge() {
    }

    public static void init(XposedInterface xposed) {
        xposedInterface = xposed;
    }

    public static void log(String text) {
        XposedInterface xposed = xposedInterface;
        if (xposed != null) {
            xposed.log(android.util.Log.INFO, "fcmfix", text);
        } else {
            android.util.Log.i("fcmfix", text);
        }
    }

    public static SharedPreferences getRemotePreferences(String group) {
        ensureInit();
        return xposedInterface.getRemotePreferences(group);
    }

    /** Zero-allocation fast path for read-only, constant-return, or field-mutating before hooks. */
    public static XposedInterface.HookHandle hookBefore(Member member, BeforeInterceptor interceptor) {
        ensureInit();
        if (!(member instanceof Method) && !(member instanceof Constructor<?>)) {
            throw new IllegalArgumentException("Only Method/Constructor can be hooked");
        }
        return xposedInterface.hook((Executable) member).intercept(chain -> {
            Object outcome = PROCEED;
            try {
                outcome = interceptor.before(chain);
            } catch (Throwable error) {
                log("Hook failed: " + member + ": " + error);
            }
            return outcome == PROCEED ? chain.proceed() : outcome;
        });
    }

    /** Direct native API 102 chain interception with zero wrapper allocation. */
    public static XposedInterface.HookHandle intercept(Member member, Interceptor interceptor) {
        ensureInit();
        if (!(member instanceof Method) && !(member instanceof Constructor<?>)) {
            throw new IllegalArgumentException("Only Method/Constructor can be hooked");
        }
        return xposedInterface.hook((Executable) member).intercept(interceptor::intercept);
    }

    /**
     * Force a caller back to non-inlined execution so hooks on its short callees fire.
     * Returns false instead of throwing; a failed deoptimization only loses that layer.
     */
    public static boolean deoptimize(Member member) {
        ensureInit();
        if (!(member instanceof Executable)) return false;
        try {
            return xposedInterface.deoptimize((Executable) member);
        } catch (Throwable e) {
            log("deoptimize failed: " + member + ": " + e);
            return false;
        }
    }

    private static void ensureInit() {
        if (xposedInterface == null) {
            throw new IllegalStateException("XposedBridge not initialized");
        }
    }
}
