package com.qianxiao1234.miuiisland;

/** Reflective SystemProperties access; works in system-signed processes. */
public final class SysProps {
    private static final Class<?> CLZ;

    static {
        try {
            CLZ = Class.forName("android.os.SystemProperties");
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    private SysProps() {
    }

    public static String get(String key, String def) {
        try {
            return (String) CLZ.getMethod("get", String.class, String.class)
                    .invoke(null, key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static int getInt(String key, int def) {
        try {
            return (Integer) CLZ.getMethod("getInt", String.class, int.class)
                    .invoke(null, key, def);
        } catch (Throwable ignored) {
            return def;
        }
    }

    public static void set(String key, String value) {
        try {
            CLZ.getMethod("set", String.class, String.class).invoke(null, key, value);
        } catch (Throwable ignored) {
        }
    }
}
