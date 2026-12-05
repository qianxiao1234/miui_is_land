package com.qianxiao1234.miuiisland.module;

import android.app.Application;
import android.util.Log;

import java.lang.reflect.Method;

import io.github.libxposed.api.XposedModule;

/** LSPosed API 102 entry. Scope: com.android.systemui + com.android.settings. */
public final class AuraIslandModule extends XposedModule {
    static final String TAG = "AuraIslandLSP";

    private static final String SYSTEMUI = "com.android.systemui";
    private static final String SETTINGS = "com.android.settings";
    private static final String MMS = "com.android.mms";

    private volatile String process;
    private volatile ClassLoader targetClassLoader;
    private volatile Application hostApplication;

    @Override
    public void onModuleLoaded(ModuleLoadedParam param) {
        log(Log.INFO, TAG, "module loaded, process=" + param.getProcessName());
        process = param.getProcessName();
    }

    @Override
    public void onPackageReady(PackageReadyParam param) {
        String pkg = param.getPackageName();
        process = pkg;
        targetClassLoader = param.getClassLoader();
        hostApplication = currentApplication();
        installFor(this, pkg, targetClassLoader, hostApplication, false);
    }

    /**
     * API 102 hot reload: old generation.
     * Stop module-owned callbacks and hand only host/framework objects to the new generation.
     */
    @Override
    public boolean onHotReloading(HotReloadingParam param) {
        try {
            Application app = IslandController.prepareForHotReload();
            if (app == null) app = currentApplication();
            if (app == null) {
                log(Log.WARN, TAG, "hot reload rejected: no host Application");
                return false;
            }
            // Use the host package name, not the process alias reported by the framework
            // (MIUI SystemUI may report "android" here). ClassLoader, Application and
            // String are all created outside the module ClassLoader.
            String pkg = app.getPackageName();
            Object[] state = new Object[]{pkg, targetClassLoader, app};
            param.setSavedInstanceState(state);
            log(Log.INFO, TAG, "hot reload accepted, package=" + pkg);
            return true;
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hot reload prepare failed", t);
            return false;
        }
    }

    /**
     * API 102 hot reload: new generation. Package lifecycle callbacks are NOT replayed,
     * so hooks must be installed explicitly here. The default implementation unhooks all
     * old handles first, which avoids duplicate hook chains.
     */
    @Override
    public void onHotReloaded(HotReloadedParam param) {
        super.onHotReloaded(param);
        try {
            Object[] state = param.getSavedInstanceState() instanceof Object[] a ? a : null;
            String pkg = state != null && state[0] instanceof String s ? s : process;
            Application app = state != null && state[2] instanceof Application a
                    ? a : currentApplication();
            // Prefer the live host Application classloader. The saved classloader may be
            // detached from the new generation and cannot resolve package classes.
            ClassLoader cl = app != null ? app.getClassLoader() : null;
            if (cl == null && state != null && state[1] instanceof ClassLoader c) cl = c;
            if (cl == null) cl = targetClassLoader;
            if (pkg == null || cl == null) {
                log(Log.ERROR, TAG, "hot reload restore missing package/classloader");
                return;
            }
            process = pkg;
            targetClassLoader = cl;
            hostApplication = app;
            if (SYSTEMUI.equals(pkg) && app != null) {
                // Purge windows left by earlier generations (each generation has its own
                // static controller state, so hide() can only remove the current one).
                try {
                    com.qianxiao1234.miuiisland.IslandView.purgeStaleWindows(
                            (android.view.WindowManager) app.getSystemService(
                                    android.view.WindowManager.class));
                } catch (Throwable t) {
                    log(Log.WARN, TAG, "purge stale windows failed", t);
                }
            }
            installFor(this, pkg, cl, app, true);
            log(Log.INFO, TAG, "hot reload complete, package=" + pkg);
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hot reload restore failed", t);
        }
    }

    private void installFor(XposedModule module, String pkg, ClassLoader cl,
                            Application app, boolean initNow) {
        if (SETTINGS.equals(pkg)) {
            SettingsHook.install(module, cl);
            return;
        }
        if (MMS.equals(pkg)) {
            SmsHook.install(module, cl);
            return;
        }
        if (!SYSTEMUI.equals(pkg)) {
            return;
        }
        try {
            Class<?> application = Class.forName("android.app.Application", false, cl);
            Method onCreate = application.getDeclaredMethod("onCreate");
            module.hook(onCreate).intercept(chain -> {
                Object result = chain.proceed();
                Object self = chain.getThisObject();
                if (self instanceof Application a) {
                    IslandController.init(a);
                }
                return result;
            });
            log(Log.INFO, TAG, "Application.onCreate hooked in " + pkg);
            if (initNow && app != null) {
                IslandController.init(app);
            }
        } catch (Throwable t) {
            log(Log.ERROR, TAG, "hook Application.onCreate failed", t);
        }
    }

    private static Application currentApplication() {
        try {
            Class<?> thread = Class.forName("android.app.ActivityThread");
            return (Application) thread.getMethod("currentApplication").invoke(null);
        } catch (Throwable t) {
            return null;
        }
    }
}
