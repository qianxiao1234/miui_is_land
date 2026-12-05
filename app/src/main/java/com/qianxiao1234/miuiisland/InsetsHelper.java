package com.qianxiao1234.miuiisland;

import android.graphics.Region;
import android.view.ViewTreeObserver;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;

/**
 * Bridges the hidden ViewTreeObserver internal-insets API used by the original
 * AOSP view. Works in system-signed processes (e.g. SystemUI) without needing
 * platform APIs at compile time.
 */
public final class InsetsHelper {
    // Android 13: TOUCHABLE_INSETS_FRAME=0, CONTENT=1, VISIBLE=2, REGION=3.
    // Using 2 here made the whole 902x500 overlay window touchable and swallowed
    // status-bar touches; only the capsule's own Region should receive input.
    private static final int TOUCHABLE_INSETS_REGION = 3;

    private static final Class<?> LISTENER_CLASS;
    private static final Class<?> INFO_CLASS;
    private static final Method ADD_LISTENER;
    private static final Method REMOVE_LISTENER;
    private static final Method SET_TOUCHABLE_INSETS;
    private static final Field TOUCHABLE_REGION;

    static {
        try {
            LISTENER_CLASS = Class.forName(
                    "android.view.ViewTreeObserver$OnComputeInternalInsetsListener");
            INFO_CLASS = Class.forName("android.view.ViewTreeObserver$InternalInsetsInfo");
            ADD_LISTENER = ViewTreeObserver.class.getMethod(
                    "addOnComputeInternalInsetsListener", LISTENER_CLASS);
            REMOVE_LISTENER = ViewTreeObserver.class.getMethod(
                    "removeOnComputeInternalInsetsListener", LISTENER_CLASS);
            SET_TOUCHABLE_INSETS = INFO_CLASS.getMethod("setTouchableInsets", int.class);
            TOUCHABLE_REGION = INFO_CLASS.getField("touchableRegion");
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private InsetsHelper() {
    }

    public interface Callback {
        void configure(Region region);
    }

    public static Object create(Callback callback) {
        return Proxy.newProxyInstance(LISTENER_CLASS.getClassLoader(),
                new Class<?>[]{LISTENER_CLASS},
                (proxy, method, args) -> {
                    if ("onComputeInternalInsets".equals(method.getName())
                            && args != null && args.length > 0) {
                        Object info = args[0];
                        SET_TOUCHABLE_INSETS.invoke(info, TOUCHABLE_INSETS_REGION);
                        callback.configure((Region) TOUCHABLE_REGION.get(info));
                    }
                    return null;
                });
    }

    public static void add(ViewTreeObserver observer, Object listener) {
        try {
            ADD_LISTENER.invoke(observer, listener);
        } catch (Throwable ignored) {
        }
    }

    public static void remove(ViewTreeObserver observer, Object listener) {
        try {
            REMOVE_LISTENER.invoke(observer, listener);
        } catch (Throwable ignored) {
        }
    }
}
