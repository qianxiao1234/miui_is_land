package com.qianxiao1234.miuiisland.module;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.provider.Settings;
import android.util.Log;
import android.widget.Toast;

import com.qianxiao1234.miuiisland.IslandCameraConfig;
import com.qianxiao1234.miuiisland.SysProps;

import org.json.JSONObject;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;

import io.github.libxposed.api.XposedModuleInterface;
import io.github.libxposed.api.XposedModule;

/**
 * Fully embedded MIUI Settings integration.
 *
 * Instead of launching a module-owned Activity, this hook:
 * 1. adds a "灵动岛" header to MIUI Settings home;
 * 2. routes that header to com.android.settings.SubSettings with a synthetic fragment name;
 * 3. rewrites the synthetic name to the stock MiuiSettingsPreferenceFragment;
 * 4. fills that stock preference fragment with real androidx.preference rows.
 *
 * Result: the page runs inside com.android.settings, uses MIUI's preference theme,
 * RecyclerView, action bar and back behaviour.
 */
public final class SettingsHook {
    private static final String TAG = "AuraIslandLSP";
    private static final String SETTINGS_PKG = "com.android.settings";
    private static final String HOST_FRAGMENT = "com.android.settings.MiuiSettingsPreferenceFragment";
    private static final String FAKE_MAIN = "com.qianxiao1234.miuiisland.settings.Main";
    private static final String FAKE_CALIBRATION = "com.qianxiao1234.miuiisland.settings.Calibration";
    private static final String FAKE_SIZE = "com.qianxiao1234.miuiisland.settings.Size";
    private static final String FAKE_DEBUG = "com.qianxiao1234.miuiisland.settings.Debug";
    private static final String D_DEBUG_MEDIA = "aura_island_debug_media";
    private static final String D_DEBUG_CHARGE = "aura_island_debug_charge";
    private static final String D_DEBUG_SMS = "aura_island_debug_sms";
    private static final String D_DEBUG_RING = "aura_island_debug_ring";
    private static final String KEY_PAGE = "aura_island_page";
    private static final String GEO_SETTING = "aura_island_geometry";
    private static final String W_DEFAULT = "aura_island_width_default";
    private static final String W_MAX = "aura_island_width_max";
    private static final String PREFS = "aura_island_settings";

    private static volatile ClassLoader targetCl = null;

    public static void install(XposedModule module, XposedModuleInterface.PackageReadyParam param) {
        install(module, param.getClassLoader());
    }

    public static void install(XposedModule module, ClassLoader cl) {
        try {
            targetCl = cl;
            hookFragmentSwitch(module, cl);
            hookNotificationCenterCreate(module, cl);
            hookPreferenceCreation(module, cl);
            hookFragmentDestroy(module, cl);
            Log.i(TAG, "Settings hooks installed (embedded preference mode)");
        } catch (Throwable t) {
            Log.e(TAG, "SettingsHook install failed", t);
        }
    }

    /** 在「通知与控制中心」页 onCreate 返回后追加入口：此时 XML 已加载、screen 已就绪。 */
    private static void hookNotificationCenterCreate(XposedModule module, ClassLoader cl) throws Exception {
        Class<?> cls = Class.forName("com.android.settings.NotificationControlCenterSettings",
                false, cl);
        Method onCreate = cls.getDeclaredMethod("onCreate", Bundle.class);
        onCreate.setAccessible(true);
        module.hook(onCreate).intercept(chain -> {
            Object result = chain.proceed();
            try {
                appendEntryToNotificationCenter(chain.getThisObject());
            } catch (Throwable t) {
                Log.w(TAG, "append entry failed", t);
            }
            return result;
        });
    }

    private static void hookFragmentSwitch(XposedModule module, ClassLoader cl) throws Exception {
        Class<?> settingsActivity = Class.forName("com.android.settings.SettingsActivity", false, cl);
        Method switchToFragment = settingsActivity.getDeclaredMethod("switchToFragment",
                String.class, Bundle.class, boolean.class, int.class, CharSequence.class);
        switchToFragment.setAccessible(true);

        module.hook(switchToFragment).intercept(chain -> {
            List<Object> list = chain.getArgs();
            Object[] args = list.toArray();
            try {
                if (args[0] instanceof String) {
                    String dest = (String) args[0];
                    if (FAKE_MAIN.equals(dest) || FAKE_CALIBRATION.equals(dest)
                            || FAKE_SIZE.equals(dest) || FAKE_DEBUG.equals(dest)) {
                        Bundle bundle = args[1] instanceof Bundle
                                ? (Bundle) args[1] : new Bundle();
                        bundle.putString(KEY_PAGE, FAKE_MAIN.equals(dest) ? "main"
                                : FAKE_CALIBRATION.equals(dest) ? "calib"
                                : FAKE_SIZE.equals(dest) ? "size" : "debug");
                        args[0] = HOST_FRAGMENT;
                        args[1] = bundle;
                    }
                }
            } catch (Throwable t) {
                Log.w(TAG, "rewrite fragment failed", t);
            }
            return chain.proceed(args);
        });
    }

    private static void hookPreferenceCreation(XposedModule module, ClassLoader cl) throws Exception {
        Class<?> base = Class.forName("com.android.settings.core.InstrumentedPreferenceFragment",
                false, cl);
        Method onCreatePreferences = base.getDeclaredMethod("onCreatePreferences",
                Bundle.class, String.class);
        onCreatePreferences.setAccessible(true);

        module.hook(onCreatePreferences).intercept(chain -> {
            Object result = chain.proceed();
            try {
                Object self = chain.getThisObject();
                buildIfOurs(self);
            } catch (Throwable t) {
                Log.w(TAG, "build embedded preferences failed", t);
            }
            return result;
        });
    }

    /** 离开校准页时关闭校准圈与十字。 */
    private static void hookFragmentDestroy(XposedModule module, ClassLoader cl) throws Exception {
        Class<?> host = Class.forName(HOST_FRAGMENT, false, cl);
        Method onDestroy = null;
        for (Class<?> c = host; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                onDestroy = c.getDeclaredMethod("onDestroy");
                break;
            } catch (NoSuchMethodException ignored) {
            }
        }
        if (onDestroy == null) return;
        onDestroy.setAccessible(true);
        module.hook(onDestroy).intercept(chain -> {
            try {
                Object self = chain.getThisObject();
                if (self != null && HOST_FRAGMENT.equals(self.getClass().getName())) {
                    Bundle args = (Bundle) call(self, "getArguments");
                    if (args != null && "calib".equals(args.getString(KEY_PAGE))) {
                        // Global 通知 SystemUI 立即关圈，SysProps 保留作兼容。
                        Context c = (Context) call(self, "getContext");
                        if (c != null) Settings.Global.putInt(c.getContentResolver(),
                                IslandCameraConfig.SETTING_CALIB_RING, 0);
                        SysProps.set("debug.aura.island.ring", "0");
                        Log.i(TAG, "calibration left, ring off");
                    }
                }
            } catch (Throwable ignored) {
            }
            return chain.proceed();
        });
    }

    private static void buildIfOurs(Object fragment) throws Exception {
        if (fragment == null || !HOST_FRAGMENT.equals(fragment.getClass().getName())) {
            return;
        }
        Bundle args = (Bundle) call(fragment, "getArguments");
        String page = args == null ? null : args.getString(KEY_PAGE);
        if (page == null || (!"main".equals(page) && !"calib".equals(page)
                && !"size".equals(page) && !"debug".equals(page))) {
            return;
        }
        Context ctx = (Context) call(fragment, "getContext");
        Object pm = call(fragment, "getPreferenceManager");
        Object screen = call(pm, "createPreferenceScreen", ctx);
        if ("main".equals(page)) {
            buildMain(ctx, screen);
        } else if ("calib".equals(page)) {
            buildCalibration(ctx, screen);
        } else if ("size".equals(page)) {
            buildSize(ctx, screen);
        } else {
            buildDebug(ctx, screen);
        }
        call(fragment, "setPreferenceScreen", screen);
        Log.i(TAG, "built embedded preference page: " + page);
    }

    /**
     * 把灵动岛入口追加到「通知与控制中心」页面最底部。
     * 该页面 onCreate 里 addPreferencesFromResource 已加载完 XML，
     * 这里在 onCreatePreferences 返回后 addPreference，天然排到最后。
     * 二级菜单项无需图标，不设置任何图标。
     */
    private static void appendEntryToNotificationCenter(Object fragment) {
        if (fragment == null
                || !"com.android.settings.NotificationControlCenterSettings".equals(
                        fragment.getClass().getName())) {
            return;
        }
        try {
            Context ctx = (Context) call(fragment, "getContext");
            Object screen = call(fragment, "getPreferenceScreen");
            if (ctx == null || screen == null) return;

            Object pref = newPref("androidx.preference.Preference", ctx);
            setString(pref, "setKey", "aura_island_entry");
            setString(pref, "setTitle", "灵动岛");
            setString(pref, "setSummary", "动态交互胶囊 · 媒体 · 充电 · 验证码");

            Bundle argsBundle = new Bundle();
            argsBundle.putString(KEY_PAGE, "main");
            Intent intent = new Intent();
            intent.setComponent(new ComponentName(SETTINGS_PKG, "com.android.settings.SubSettings"));
            intent.putExtra(":settings:show_fragment", FAKE_MAIN);
            intent.putExtra(":settings:show_fragment_title", "灵动岛");
            intent.putExtra(":settings:show_fragment_args", argsBundle);
            intent.putExtra(":settings:source_metrics", 0);
            // setIntent 在 MIUI 这个页面里点击没反应（PreferenceActivity 拦截），
            // 改用 OnPreferenceClickListener 手动启动。
            listenClick(pref, (proxy, method, args) -> {
                if ("onPreferenceClick".equals(method.getName())) {
                    try {
                        ctx.startActivity(intent);
                    } catch (Throwable t) {
                        Log.w(TAG, "open 灵动岛 settings failed", t);
                    }
                    return Boolean.TRUE;
                }
                return null;
            });

            add(screen, pref);
            Log.i(TAG, "appended 灵动岛 entry to NotificationControlCenterSettings");
        } catch (Throwable t) {
            Log.w(TAG, "append entry to notification center failed", t);
        }
    }

    private static void buildMain(Context ctx, Object screen) throws Exception {
        Object category = newPref("androidx.preference.PreferenceCategory", ctx);
        setString(category, "setTitle", "灵动岛");
        add(screen, category);

        addSwitch(ctx, category, "aura_island_on",
                "开启灵动岛", "在屏幕前置摄像头区域显示动态交互胶囊", true);
        addSwitch(ctx, category, "aura_island_charge",
                "充电提示", "接入电源或快充时在灵动岛展示电量与状态", true);
        addSwitch(ctx, category, "aura_island_media",
                "音乐与媒体播放", "在灵动岛显示正在播放的媒体封面与快捷控制", true);

        addLyricSwitch(ctx, category);
        addSwitch(ctx, category, "aura_island_sms",
                "短信验证码上岛", "提取新短信验证码并显示，支持一键复制", true);
        addInfo(ctx, category, "消息通知上岛",
                "将选定应用的新消息以灵动岛横幅胶囊弹出展示");
        addInfo(ctx, category, "选择灵动岛推送应用",
                "仅勾选的用户软件会通过灵动岛推送消息");

        Object size = newPref("androidx.preference.Preference", ctx);
        setString(size, "setTitle", "尺寸设置");
        setString(size, "setSummary", "设置收起态胶囊的默认长度与最长长度");
        setString(size, "setFragment", FAKE_SIZE);
        add(category, size);

        Object calibration = newPref("androidx.preference.Preference", ctx);
        setString(calibration, "setTitle", "挖孔位置与尺寸校准");
        setString(calibration, "setSummary", "校准前置摄像头挖孔的中心与尺寸，胶囊据此对齐");
        setString(calibration, "setFragment", FAKE_CALIBRATION);
        add(category, calibration);

        Object debug = newPref("androidx.preference.Preference", ctx);
        setString(debug, "setTitle", "调试模式");
        setString(debug, "setSummary", "开启各功能示例并常驻显示，便于查看样式");
        setString(debug, "setFragment", FAKE_DEBUG);
        add(category, debug);
    }

    /**
     * 灵动岛歌词开关：原生判断 SuperLyric 服务是否可用。
     * 未安装时副标题改为「未安装 SuperLyric 无法启用」，开关置灰不可操作。
     * 检测走 ServiceManager（轻量，无 Binder probe），每次进入设置页都重新判断。
     */
    private static void addLyricSwitch(Context ctx, Object parent) throws Exception {
        final String key = IslandCameraConfig.SETTING_LYRIC_COLLAPSED;
        final String summaryOn = "收起态用当前歌词替代歌名/歌手；关闭后只显示歌曲信息（展开态歌词不受影响）";
        final boolean available = superLyricAvailable(ctx);
        Object pref = newPref("androidx.preference.SwitchPreference", ctx);
        setString(pref, "setKey", key);
        setString(pref, "setTitle", "灵动岛歌词");
        setString(pref, "setSummary", available ? summaryOn : "未安装 SuperLyric 无法启用");
        call(pref, "setChecked", Settings.Global.getInt(ctx.getContentResolver(), key, 1) != 0);
        call(pref, "setEnabled", available);
        if (available) {
            listen(pref, (proxy, method, args) -> {
                if ("onPreferenceChange".equals(method.getName()) && args != null && args.length >= 2) {
                    Settings.Global.putInt(ctx.getContentResolver(), key,
                            Boolean.TRUE.equals(args[1]) ? 1 : 0);
                }
                return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
            });
        }
        add(parent, pref);
    }

    /**
     * SuperLyric 是否安装：查包名而非 Binder 服务。
     * LSPosed 注入式服务在模块卸载后仍可能残留在 ServiceManager（getService 返回非 null），
     * 而 PackageManager 直接反映安装状态，卸载即消失。
     */
    private static boolean superLyricAvailable(Context ctx) {
        try {
            ctx.getPackageManager().getPackageInfo("com.hchen.superlyric", 0);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void addSwitch(Context ctx, Object parent, String key,
                                  String title, String summary, boolean def) throws Exception {
        Object pref = newPref("androidx.preference.SwitchPreference", ctx);
        setString(pref, "setKey", key);
        setString(pref, "setTitle", title);
        setString(pref, "setSummary", summary);
        call(pref, "setChecked", Settings.Global.getInt(ctx.getContentResolver(), key, def ? 1 : 0) != 0);
        listen(pref, (proxy, method, args) -> {
            if ("onPreferenceChange".equals(method.getName()) && args != null && args.length >= 2) {
                Settings.Global.putInt(ctx.getContentResolver(), key,
                        Boolean.TRUE.equals(args[1]) ? 1 : 0);
            }
            return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
        });
        add(parent, pref);
    }

    private static void addInfo(Context ctx, Object parent, String title, String summary)
            throws Exception {
        Object pref = newPref("androidx.preference.Preference", ctx);
        setString(pref, "setTitle", title);
        setString(pref, "setSummary", summary + " · 开发中");
        call(pref, "setEnabled", false);
        add(parent, pref);
    }

    /** 调试模式：各功能示例开关（互斥），示例常驻显示。 */
    private static void buildDebug(Context ctx, Object screen) throws Exception {
        Object category = newPref("androidx.preference.PreferenceCategory", ctx);
        setString(category, "setTitle", "调试模式");
        add(screen, category);

        // 中心圈：复用校准用的红圈+绿十字，可独立开关，不与示例互斥。放在第一位。
        Object ring = newPref("androidx.preference.SwitchPreference", ctx);
        setString(ring, "setKey", D_DEBUG_RING);
        setString(ring, "setTitle", "中心圈");
        setString(ring, "setSummary", "显示挖孔中心的红圈与十字，便于核对对齐");
        call(ring, "setChecked",
                Settings.Global.getInt(ctx.getContentResolver(), D_DEBUG_RING, 0) != 0);
        listen(ring, (proxy, method, args) -> {
            if (!"onPreferenceChange".equals(method.getName())
                    || args == null || args.length < 2) {
                return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
            }
            boolean on = Boolean.TRUE.equals(args[1]);
            Settings.Global.putInt(ctx.getContentResolver(), D_DEBUG_RING, on ? 1 : 0);
            return Boolean.TRUE;
        });
        add(category, ring);

        // 展开卡片后不自动折叠：紧跟中心圈，便于长时间查看样式/歌词/进度。
        Object noCollapse = newPref("androidx.preference.SwitchPreference", ctx);
        final String noCollapseKey = IslandCameraConfig.SETTING_NO_AUTO_COLLAPSE;
        setString(noCollapse, "setKey", noCollapseKey);
        setString(noCollapse, "setTitle", "展开后不自动折叠");
        setString(noCollapse, "setSummary", "展开卡片后保持展开，方便调试样式与歌词");
        call(noCollapse, "setChecked",
                Settings.Global.getInt(ctx.getContentResolver(), noCollapseKey, 0) != 0);
        listen(noCollapse, (proxy, method, args) -> {
            if (!"onPreferenceChange".equals(method.getName())
                    || args == null || args.length < 2) {
                return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
            }
            boolean on = Boolean.TRUE.equals(args[1]);
            Settings.Global.putInt(ctx.getContentResolver(), noCollapseKey, on ? 1 : 0);
            return Boolean.TRUE;
        });
        add(category, noCollapse);

        final String[] keys = {D_DEBUG_MEDIA, D_DEBUG_CHARGE, D_DEBUG_SMS};
        final String[] titles = {"播放示例", "充电示例", "验证码示例"};
        final String[] summaries = {
                "显示播放器胶囊示例（歌曲名 / 歌手）",
                "显示充电胶囊示例",
                "显示验证码胶囊示例"};
        final Object[] prefs = new Object[keys.length];
        for (int i = 0; i < keys.length; i++) {
            final int idx = i;
            Object pref = newPref("androidx.preference.SwitchPreference", ctx);
            setString(pref, "setKey", keys[i]);
            setString(pref, "setTitle", titles[i]);
            setString(pref, "setSummary", summaries[i]);
            call(pref, "setChecked",
                    Settings.Global.getInt(ctx.getContentResolver(), keys[i], 0) != 0);
            listen(pref, (proxy, method, args) -> {
                if (!"onPreferenceChange".equals(method.getName())
                        || args == null || args.length < 2) {
                    return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
                }
                boolean on = Boolean.TRUE.equals(args[1]);
                try {
                    for (int j = 0; j < keys.length; j++) {
                        boolean value = (j == idx && on);
                        Settings.Global.putInt(ctx.getContentResolver(), keys[j], value ? 1 : 0);
                        if (j != idx) call(prefs[j], "setChecked", false);
                    }
                    Toast.makeText(ctx, on ? "已开启示例" : "已关闭", Toast.LENGTH_SHORT).show();
                } catch (Throwable t) {
                    Log.w(TAG, "debug switch failed", t);
                }
                return Boolean.TRUE;
            });
            prefs[i] = pref;
            add(category, pref);
        }
    }

    private static void buildSize(Context ctx, Object screen) throws Exception {
        Object category = newPref("androidx.preference.PreferenceCategory", ctx);
        setString(category, "setTitle", "尺寸设置");
        add(screen, category);

        final int defDp = Settings.Global.getInt(ctx.getContentResolver(), W_DEFAULT,
                IslandCameraConfig.DEFAULT_WIDTH_DP);
        final int maxDp = Settings.Global.getInt(ctx.getContentResolver(), W_MAX,
                IslandCameraConfig.MAX_WIDTH_DP);
        sizeNumber(ctx, category, "aura_size_default", "默认长度（dp）", defDp, W_DEFAULT,
                72, 400);
        sizeNumber(ctx, category, "aura_size_max", "最长长度（dp）", maxDp, W_MAX,
                72, 600);
    }

    /** 数值输入框：用户点确定时立刻保存并显示新值。 */
    private static void sizeNumber(Context ctx, Object parent, String key, String title,
                                   int value, String setting, int lo, int hi) throws Exception {
        Object pref = editText(ctx, parent, key, title, value);
        listen(pref, (proxy, method, args) -> {
            if (!"onPreferenceChange".equals(method.getName())
                    || args == null || args.length < 2) {
                return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
            }
            try {
                int n = Integer.parseInt(String.valueOf(args[1]));
                n = Math.max(lo, Math.min(hi, n));
                Settings.Global.putInt(ctx.getContentResolver(), setting, n);
                call(pref, "setText", String.valueOf(n));
                setString(pref, "setSummary", String.valueOf(n));
                Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(ctx, "请输入有效数字", Toast.LENGTH_SHORT).show();
                return Boolean.FALSE;
            }
            return Boolean.TRUE;
        });
    }

    /** 校准数值输入：确定即写入共享数组并整体保存，避免 getText() 读旧值。 */
    private static Object calibNumber(Context ctx, Object parent, String key, String title,
                                      final int[] holder, final int index) throws Exception {
        Object pref = editText(ctx, parent, key, title, holder[index]);
        listen(pref, (proxy, method, args) -> {
            if (!"onPreferenceChange".equals(method.getName())
                    || args == null || args.length < 2) {
                return "onPreferenceChange".equals(method.getName()) ? Boolean.TRUE : null;
            }
            try {
                int n = Integer.parseInt(String.valueOf(args[1]));
                holder[index] = n;
                setString(pref, "setSummary", String.valueOf(n));
                writeGeometry(ctx, holder[0], holder[1], holder[2]);
                Toast.makeText(ctx, "已保存", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(ctx, "请输入有效数字", Toast.LENGTH_SHORT).show();
                return Boolean.FALSE;
            }
            return Boolean.TRUE;
        });
        return pref;
    }

    private static void buildCalibration(Context ctx, Object screen) throws Exception {
        Object category = newPref("androidx.preference.PreferenceCategory", ctx);
        setString(category, "setTitle", "挖孔位置与尺寸校准");
        add(screen, category);

        final int[] values = readGeometry(ctx);
        // 打开校准页即显示校准圈与十字，并同步当前孔位/半径。
        // 开关写 Global 主动通知 SystemUI（不再等轮询）；圈位置从几何 JSON 读。
        Settings.Global.putInt(ctx.getContentResolver(),
                IslandCameraConfig.SETTING_CALIB_RING, 1);
        SysProps.set("debug.aura.island.ring.x", String.valueOf(values[0]));
        SysProps.set("debug.aura.island.ring.y", String.valueOf(values[1]));
        SysProps.set("debug.aura.island.ring.r", String.valueOf(values[2]));
        SysProps.set("debug.aura.island.ring", "1");
        final Object[] rows = new Object[3];
        rows[0] = calibNumber(ctx, category, "aura_calib_x", "挖孔中心 X（px）", values, 0);
        rows[1] = calibNumber(ctx, category, "aura_calib_y", "挖孔中心 Y（px）", values, 1);
        rows[2] = calibNumber(ctx, category, "aura_calib_r", "挖孔半径（px）", values, 2);

        Object reset = newPref("androidx.preference.Preference", ctx);
        setString(reset, "setTitle", "恢复默认");
        listenClick(reset, (proxy, method, args) -> {
            if (!"onPreferenceClick".equals(method.getName())) return null;
            try {
                int dx = IslandCameraConfig.DEFAULT_HOLE_X;
                int dy = IslandCameraConfig.DEFAULT_HOLE_Y;
                int dr = IslandCameraConfig.DEFAULT_HOLE_R;
                values[0] = dx; values[1] = dy; values[2] = dr;
                call(rows[0], "setText", String.valueOf(dx));
                call(rows[1], "setText", String.valueOf(dy));
                call(rows[2], "setText", String.valueOf(dr));
                setString(rows[0], "setSummary", String.valueOf(dx));
                setString(rows[1], "setSummary", String.valueOf(dy));
                setString(rows[2], "setSummary", String.valueOf(dr));
                writeGeometry(ctx, dx, dy, dr);
                Toast.makeText(ctx, "已恢复默认", Toast.LENGTH_SHORT).show();
            } catch (Throwable t) {
                Toast.makeText(ctx, "恢复失败", Toast.LENGTH_SHORT).show();
            }
            return Boolean.TRUE;
        });
        add(category, reset);
    }

    private static Object editText(Context ctx, Object parent, String key, String title, int value)
            throws Exception {
        Object pref = newPref("androidx.preference.EditTextPreference", ctx);
        setString(pref, "setKey", key);
        setString(pref, "setTitle", title);
        setString(pref, "setDialogTitle", title);   // 弹窗顶部显示该值标题，与系统设置一致
        setString(pref, "setSummary", String.valueOf(value));
        call(pref, "setText", String.valueOf(value));
        add(parent, pref);
        return pref;
    }

    private static int[] readGeometry(Context ctx) {
        int[] v = {IslandCameraConfig.DEFAULT_HOLE_X,
                IslandCameraConfig.DEFAULT_HOLE_Y,
                IslandCameraConfig.DEFAULT_HOLE_R};
        try {
            String json = Settings.Global.getString(ctx.getContentResolver(), GEO_SETTING);
            if (json != null) {
                JSONObject o = new JSONObject(json);
                v[0] = o.optInt("hole_x", v[0]);
                v[1] = o.optInt("hole_y", v[1]);
                v[2] = o.optInt("hole_r", v[2]);
            }
        } catch (Throwable ignored) {
        }
        return v;
    }

    private static void writeGeometry(Context ctx, int x, int y, int r) {
        try {
            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            sp.edit().putInt("hole_x", x).putInt("hole_y", y).putInt("hole_r", r).apply();
            String json = Settings.Global.getString(ctx.getContentResolver(), GEO_SETTING);
            JSONObject o = json == null ? new JSONObject() : new JSONObject(json);
            o.put("hole_x", x).put("hole_y", y).put("hole_r", r);
            Settings.Global.putString(ctx.getContentResolver(), GEO_SETTING, o.toString());
            SysProps.set("debug.aura.island.ring.x", String.valueOf(x));
            SysProps.set("debug.aura.island.ring.y", String.valueOf(y));
            SysProps.set("debug.aura.island.ring.r", String.valueOf(r));
        } catch (Throwable t) {
            Log.w(TAG, "writeGeometry failed", t);
        }
    }

    private static int resolveSettingsIcon(Context ctx) {
        try {
            int id = ctx.getResources().getIdentifier("ic_settings_display", "drawable", SETTINGS_PKG);
            return id != 0 ? id : android.R.drawable.ic_menu_manage;
        } catch (Throwable t) {
            return android.R.drawable.ic_menu_manage;
        }
    }

    private static Object newPref(String className, Context ctx) throws Exception {
        Class<?> c = load(className, ctx.getClassLoader());
        return c.getConstructor(Context.class).newInstance(ctx);
    }

    private static Class<?> load(String className, ClassLoader fallback) throws ClassNotFoundException {
        if (targetCl != null) {
            try {
                return Class.forName(className, true, targetCl);
            } catch (ClassNotFoundException ignored) {
            }
        }
        return Class.forName(className, true,
                fallback != null ? fallback : SettingsHook.class.getClassLoader());
    }

    private static void setString(Object target, String method, String value) throws Exception {
        call(target, method, (CharSequence) value);
    }

    private static void listen(Object pref, InvocationHandler handler) throws Exception {
        listen(pref, "androidx.preference.Preference$OnPreferenceChangeListener",
                "setOnPreferenceChangeListener", handler);
    }

    private static void listenClick(Object pref, InvocationHandler handler) throws Exception {
        listen(pref, "androidx.preference.Preference$OnPreferenceClickListener",
                "setOnPreferenceClickListener", handler);
    }

    private static void listen(Object pref, String listenerName, String setter,
                               InvocationHandler handler) throws Exception {
        Class<?> listener = load(listenerName, null);
        Object proxy = Proxy.newProxyInstance(listener.getClassLoader(),
                new Class<?>[]{listener}, handler);
        call(pref, setter, proxy);
    }

    private static void add(Object parent, Object child) throws Exception {
        for (Method m : parent.getClass().getMethods()) {
            if ("addPreference".equals(m.getName()) && m.getParameterCount() == 1
                    && m.getParameterTypes()[0].isAssignableFrom(child.getClass())) {
                m.setAccessible(true);
                m.invoke(parent, child);
                return;
            }
        }
        throw new NoSuchMethodException("addPreference for " + child.getClass());
    }

    private static Object call(Object target, String name, Object... args) throws Exception {
        Class<?>[] types = new Class<?>[args.length];
        for (int i = 0; i < args.length; i++) {
            types[i] = args[i] == null ? Object.class : args[i].getClass();
        }
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            for (Method m : c.getDeclaredMethods()) {
                if (!m.getName().equals(name) || m.getParameterCount() != args.length) {
                    continue;
                }
                Class<?>[] p = m.getParameterTypes();
                boolean ok = true;
                for (int i = 0; i < p.length; i++) {
                    Class<?> expected = p[i].isPrimitive() ? boxed(p[i]) : p[i];
                    if (types[i] != Object.class && !expected.isAssignableFrom(types[i])) {
                        ok = false;
                        break;
                    }
                }
                if (!ok) {
                    continue;
                }
                m.setAccessible(true);
                return m.invoke(target, args);
            }
        }
        throw new NoSuchMethodException(target.getClass().getName() + "." + name);
    }

    private static Class<?> boxed(Class<?> primitive) {
        if (primitive == boolean.class) return Boolean.class;
        if (primitive == int.class) return Integer.class;
        if (primitive == long.class) return Long.class;
        if (primitive == float.class) return Float.class;
        if (primitive == double.class) return Double.class;
        if (primitive == short.class) return Short.class;
        if (primitive == byte.class) return Byte.class;
        if (primitive == char.class) return Character.class;
        return primitive;
    }

    private static Object field(Object target, String name) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(target);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        for (Class<?> c = target.getClass(); c != null; c = c.getSuperclass()) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                f.set(target, value);
                return;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }
}
