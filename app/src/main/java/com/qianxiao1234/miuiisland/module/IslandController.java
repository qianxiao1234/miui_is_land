package com.qianxiao1234.miuiisland.module;

import android.app.Application;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.BatteryManager;
import android.graphics.Bitmap;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Log;
import android.view.View;
import android.widget.Toast;

import com.qianxiao1234.miuiisland.IslandView;
import com.qianxiao1234.miuiisland.SysProps;

import java.util.List;

/** Media-stage controller: mounts IslandView in SystemUI and drives it from media sessions. */
public final class IslandController {
    private static final String TAG = "AuraIslandLSP";
    private static final String MODULE_PKG = "com.qianxiao1234.miuiisland";
    private static final long POLL_MS = 1000;
    private static final long MEDIA_GONE_GRACE_MS = 1_500;

    // ===== 灵动岛显示时长声明（全局规则）=====
    // 弹出后按声明时长自动消失；未声明的内容统一用 DEFAULT。
    // 媒体特殊：声明「永不消失」（SHOW_NEVER），由媒体数据是否存在驱动，不设超时。
    private static final long SHOW_MS_DEFAULT = 5_000L;    // 未声明（如充电）
    private static final long SHOW_MS_SMS = 60_000L;       // 验证码声明 60 秒
    // 媒体：SHOW_NEVER —— 不设显示超时，仅在 findPlaying()==null（无媒体数据）
    // 持续 MEDIA_GONE_GRACE_MS 后收起；暂停期间保持上岛不消失。

    private static volatile boolean sStarted;
    private static volatile IslandController sInstance;

    private final Context host;
    private final Context module;
    private final Handler main;
    private final IslandView view;
    private final MediaSessionManager msm;

    private MediaController playing;
    private long pausedSinceMs;
    private long mediaGoneSinceMs;
    private int charging = -1;
    private boolean fastCharging;
    private boolean demoActive;
    private int batteryPct = -1;
    private long chargeShowUntilMs;
    private boolean chargeExpired;
    private boolean destroyed;
    private DebugRing debugRing;
    private LyricReceiver lyricReceiver;
    /** 监听设置页所有写入 Settings.Global 的项，变更即主动同步（不靠轮询）。 */
    private ContentObserver settingsObserver;
    /** 短信验证码：上次处理的 Global 时间戳，用于判断是否有新验证码。 */
    private long smsLastTs;
    /** 验证码上岛后保持到这个时刻（验证码有时效，过期让位给媒体/充电）。 */
    private long smsShowUntilMs;

    // ===== 多岛共存：媒体/验证码数据快照 + 主岛选择 =====
    private String mediaTitle, mediaArtist, mediaPkg;
    private Drawable mediaThumb;
    private boolean mediaPlaying;
    private long mediaPosition, mediaDuration;
    private boolean mediaActive;
    private String smsCode, smsSender, smsBody;
    private boolean smsActive;
    /** 用户点击小球指定的主岛类型：0 自动（新岛优先）/ 1 媒体 / 3 验证码。 */
    private int primaryOverride;

    private IslandController(Application app) {
        this.host = app;
        this.module = createModuleContext(app);
        this.main = new Handler(Looper.getMainLooper());
        this.msm = (MediaSessionManager) host.getSystemService(Context.MEDIA_SESSION_SERVICE);
        this.view = new IslandView(module, new MediaCallback());
        this.lyricReceiver = new LyricReceiver(main,
                (prev, cur, next) -> view.setLyrics(prev, cur, next));
        // 开机时不弹历史验证码：以当前 Global 时间戳为基线，只响应之后的新码。
        try {
            this.smsLastTs = Settings.Global.getLong(host.getContentResolver(),
                    SmsHook.KEY_TS, 0L);
        } catch (Throwable t) {
            this.smsLastTs = 0L;
        }
    }

    public static void init(Application app) {
        if (sStarted) {
            return;
        }
        sStarted = true;
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                // Hot reload leaves stale windows from earlier generations; purge them
                // before mounting this generation's view.
                IslandView.purgeStaleWindows(
                        (android.view.WindowManager) app.getSystemService(
                                android.view.WindowManager.class));
                IslandController controller = new IslandController(app);
                sInstance = controller;
                controller.start();
            } catch (Throwable t) {
                Log.e(TAG, "controller init failed", t);
            }
        });
    }

    /** Called by the old generation during API 102 hot reload. Returns the host Application. */
    public static Application prepareForHotReload() {
        sStarted = false;
        IslandController controller = sInstance;
        sInstance = null;
        if (controller == null) return null;
        Application app = controller.host instanceof Application a ? a : null;
        controller.destroy();
        return app;
    }

    private void destroy() {
        destroyed = true;
        main.removeCallbacks(poll);
        try {
            host.unregisterReceiver(batteryReceiver);
        } catch (Throwable ignored) {
        }
        if (debugRing != null) {
            debugRing.hide();
            debugRing = null;
        }
        final LyricReceiver lr = lyricReceiver;
        if (lr != null) {
            new Thread(lr::unregister, "aura-lyric-unregister").start();
        }
        if (settingsObserver != null) {
            try {
                host.getContentResolver().unregisterContentObserver(settingsObserver);
            } catch (Throwable ignored) {
            }
            settingsObserver = null;
        }
        view.hide();
        Log.i(TAG, "controller retired for hot reload");
    }

    private static Context createModuleContext(Context host) {
        try {
            return host.createPackageContext(MODULE_PKG, 0);
        } catch (Throwable t) {
            Log.e(TAG, "createPackageContext failed", t);
            return host;
        }
    }

    private void start() {
        Log.i(TAG, "controller started, msm=" + (msm != null));
        try {
            host.registerReceiver(batteryReceiver,
                    new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            updateBattery(null);
        } catch (Throwable t) {
            Log.w(TAG, "battery receiver failed", t);
        }
        registerSettingsObserver();
        refresh();
        main.postDelayed(poll, POLL_MS);
        // SuperLyric 是 Binder API（@WorkerThread），放后台线程注册；回调会 post 回主线程。
        new Thread(() -> {
            try {
                lyricReceiver.register();
            } catch (Throwable t) {
                Log.w(TAG, "lyric register failed", t);
            }
        }, "aura-lyric-register").start();
    }

    /**
     * 设置页写 Settings.Global 时 SettingsProvider 会向该 key 的 URI 发变化通知。
     * 这里把所有设置项都订阅，回调里按 key 分派到对应动作，主动生效、不靠轮询：
     * 总开关/充电/媒体/短信/调试示例/中心圈 → refresh()；
     * 尺寸 → 宽度动画；自动折叠 → 重排定时器；几何 → 重建几何并重排；歌词 → View 开关。
     * 注：媒体会话与电池状态没有 Global URI，仍由 1 秒 poll 驱动 refresh()。
     */
    private void registerSettingsObserver() {
        settingsObserver = new ContentObserver(main) {
            @Override public void onChange(boolean selfChange, Uri uri) {
                final String key = uri == null ? null : uri.getLastPathSegment();
                try {
                    if (key == null) {
                        // 部分 ROM 回调父 URI（不带 key）：全量同步所有设置项。
                        view.rebuildGeometry();
                        view.onSizeSettingChanged();
                        view.onAutoCollapseSettingChanged();
                        view.setCollapsedLyricEnabled(getSwitch(
                                com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_LYRIC_COLLAPSED) != 0);
                        applyDebugControls();
                        refresh();
                        return;
                    }
                    if (com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING.equals(key)) {
                        // 校准数值变更：重建几何 + 立即刷新校准圈位置。
                        view.rebuildGeometry();
                        applyDebugControls();
                    } else if (com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_CALIB_RING.equals(key)) {
                        // 打开/离开校准页：立即显示/隐藏圈。
                        applyDebugControls();
                    } else if (com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_WIDTH_DEFAULT.equals(key)
                            || com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_WIDTH_MAX.equals(key)) {
                        view.onSizeSettingChanged();
                    } else if (com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_NO_AUTO_COLLAPSE.equals(key)) {
                        view.onAutoCollapseSettingChanged();
                    } else if (com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_LYRIC_COLLAPSED.equals(key)) {
                        view.setCollapsedLyricEnabled(getSwitch(key) != 0);
                    } else {
                        // 总开关/充电/媒体/短信/调试示例/中心圈：走同一条统一刷新路径
                        applyDebugControls();
                        refresh();
                    }
                } catch (Throwable t) {
                    Log.w(TAG, "settings change dispatch failed: " + key, t);
                }
            }
        };
        try {
            final android.content.ContentResolver cr = host.getContentResolver();
            // 开关类
            for (String k : new String[]{"aura_island_on", "aura_island_charge",
                    "aura_island_media", "aura_island_sms", "aura_island_debug_ring",
                    "aura_island_debug_media", "aura_island_debug_charge", "aura_island_debug_sms"}) {
                cr.registerContentObserver(Settings.Global.getUriFor(k), false, settingsObserver);
            }
            // 尺寸/几何/折叠/歌词
            for (String k : new String[]{
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING,
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_CALIB_RING,
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_WIDTH_DEFAULT,
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_WIDTH_MAX,
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_NO_AUTO_COLLAPSE,
                    com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_LYRIC_COLLAPSED}) {
                cr.registerContentObserver(Settings.Global.getUriFor(k), false, settingsObserver);
            }
            Log.i(TAG, "settings observer registered (all Setting.Global keys)");
        } catch (Throwable t) {
            Log.w(TAG, "settings observer register failed", t);
        }
        view.setCollapsedLyricEnabled(getSwitch(
                com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_LYRIC_COLLAPSED) != 0);
    }

    private final BroadcastReceiver batteryReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            updateBattery(intent);
            refresh();
        }
    };

    private void updateBattery(Intent intent) {
        try {
            Intent i = intent != null ? intent
                    : host.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (i == null) return;
            int status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            final int newCharging = (status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL) ? 1 : 0;
            // 只在「未充电 → 充电」的边沿（真正插电）安排一次充电岛展示。
            // 之后 refresh 轮询看到「还在充电」不再重新弹出——媒体退出/返回桌面
            // 回落充电分支时也不该再弹。
            if (newCharging == 1 && charging != 1) {
                chargeExpired = false;
                chargeShowUntilMs = android.os.SystemClock.elapsedRealtime()
                        + SHOW_MS_DEFAULT;
            }
            charging = newCharging;
            batteryPct = Math.round(i.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100f
                    / Math.max(1, i.getIntExtra(BatteryManager.EXTRA_SCALE, 100)));
            fastCharging = readMiuiFastCharge();
        } catch (Throwable t) {
            Log.w(TAG, "battery read failed", t);
        }
    }

    /** 直接读 MIUI 自己判断好的快充状态（状态栏双闪电同源）。 */
    private boolean readMiuiFastCharge() {
        // 状态栏双闪电同源：KeyguardUpdateMonitor.mBatteryStatus.chargeSpeed >= 1
        // （MiuiBatteryStatus.isQuickCharge() 的实现）。优先读它，旧 isFastCharge() 兜底。
        try {
            ClassLoader cl = host.getClassLoader();
            Class<?> dep = Class.forName("com.android.systemui.Dependency", true, cl);
            Class<?> kgum = Class.forName("com.android.keyguard.KeyguardUpdateMonitor", false, cl);
            Object monitor = dep.getMethod("get", Class.class).invoke(null, kgum);
            if (monitor != null) {
                java.lang.reflect.Field f = findField(kgum, "mBatteryStatus");
                if (f != null) {
                    f.setAccessible(true);
                    Object status = f.get(monitor);
                    if (status != null) {
                        java.lang.reflect.Field sf = findField(status.getClass(), "chargeSpeed");
                        if (sf != null) {
                            sf.setAccessible(true);
                            int speed = sf.getInt(status);
                            boolean fast = speed >= 1;
                            Log.i(TAG, "MIUI chargeSpeed = " + speed + ", fast = " + fast);
                            return fast;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "read chargeSpeed failed, fallback", t);
        }
        // 兜底：旧 MiuiChargeController.isFastCharge()
        try {
            ClassLoader cl = host.getClassLoader();
            Class<?> dep = Class.forName("com.android.systemui.Dependency", true, cl);
            Class<?> ctrl = Class.forName("com.android.keyguard.charge.MiuiChargeController",
                    false, cl);
            Object inst = dep.getMethod("get", Class.class).invoke(null, ctrl);
            if (inst == null) return false;
            boolean fast = Boolean.TRUE.equals(ctrl.getMethod("isFastCharge").invoke(inst));
            Log.i(TAG, "MIUI fast charge (fallback) = " + fast);
            return fast;
        } catch (Throwable t) {
            Log.w(TAG, "read MIUI fast charge failed", t);
            return false;
        }
    }

    private static java.lang.reflect.Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (destroyed) return;
            try {
                applyDebugControls();
                refresh();
            } catch (Throwable t) {
                Log.w(TAG, "poll refresh failed", t);
            }
            if (!destroyed) main.postDelayed(this, POLL_MS);
        }
    };

    /**
     * 实时调试控制（1s 生效，无需重启）：
     * debug.aura.island.ring = 1|0          彩色圈开关
     * debug.aura.island.ring.x / .y / .r    圈中心像素坐标与半径（默认系统 cutout）
     * debug.aura.island.offset.x / .y       胶囊实时偏移（dp）
     */
    private void applyDebugControls() {
        final float dx = SysProps.getInt("debug.aura.island.offset.x", 0);
        final float dy = SysProps.getInt("debug.aura.island.offset.y", 0);
        view.setDebugOffset(dx, dy);

        // 圈开关三路：校准页写的 Global（主动通知）、调试页 Global 开关、SysProps 兼容。
        final boolean ringByCalibration = Settings.Global.getInt(
                host.getContentResolver(),
                com.qianxiao1234.miuiisland.IslandCameraConfig.SETTING_CALIB_RING, 0) != 0;
        final boolean ringBySetting = Settings.Global.getInt(
                host.getContentResolver(), "aura_island_debug_ring", 0) != 0;
        final boolean ringByProp = SysProps.getInt("debug.aura.island.ring", 0) != 0;
        if (ringByCalibration || ringByProp || ringBySetting) {
            // 圈位置优先取校准页写入的几何 JSON（hole_x/y/r）；无校准值时
            // 回退 EnergyRing 解析的真孔位，再让 SysProps 覆盖（兼容旧调试入口）。
            final org.json.JSONObject geo = com.qianxiao1234.miuiisland.IslandCameraConfig.read(host);
            final com.qianxiao1234.miuiisland.CameraCalibration.Hole hole =
                    com.qianxiao1234.miuiisland.CameraCalibration.resolve(
                            SysProps.get("debug.aura.island.hole.config", ""),
                            host.getResources().getDisplayMetrics().widthPixels,
                            host.getResources().getDisplayMetrics().heightPixels);
            final int rx = geo.has("hole_x") ? geo.optInt("hole_x")
                    : SysProps.getInt("debug.aura.island.ring.x", Math.round(hole.cx));
            final int ry = geo.has("hole_y") ? geo.optInt("hole_y")
                    : SysProps.getInt("debug.aura.island.ring.y", Math.round(hole.cy));
            final int rr = geo.has("hole_r") ? geo.optInt("hole_r")
                    : SysProps.getInt("debug.aura.island.ring.r", Math.round(hole.diameter / 2f));
            if (debugRing == null) debugRing = new DebugRing(host);
            debugRing.update(rx, ry, rr);
        } else if (debugRing != null) {
            debugRing.hide();
            debugRing = null;
        }
    }

    private int getSwitch(String key) {
        try {
            return Settings.Global.getInt(host.getContentResolver(), key, 1);
        } catch (Throwable ignored) {
            return 1;
        }
    }

    /**
     * 调试模式：设置属性 debug.aura.island.demo 为 media|charge|sms|off，
     * 强制固定显示对应形态，绕过真实媒体/电池状态；1 秒内生效。
     * 辅助属性：demo.pct / demo.title / demo.artist / demo.code / demo.sender。
     */
    private boolean applyDemo() {
        // 调试开关来自设置页（Settings.Global），示例一律用占位文字，不含真实内容。
        final boolean dm = Settings.Global.getInt(host.getContentResolver(),
                "aura_island_debug_media", 0) != 0;
        final boolean dc = Settings.Global.getInt(host.getContentResolver(),
                "aura_island_debug_charge", 0) != 0;
        final boolean ds = Settings.Global.getInt(host.getContentResolver(),
                "aura_island_debug_sms", 0) != 0;
        // 兼容旧的属性调试入口（保留 setprop 能力）。
        final String legacy = SysProps.get("debug.aura.island.demo", "");
        final boolean lm = "media".equalsIgnoreCase(legacy);
        final boolean lc = "charge".equalsIgnoreCase(legacy);
        final boolean ls = "sms".equalsIgnoreCase(legacy);
        if (!dm && !dc && !ds && !lm && !lc && !ls) {
            if (demoActive) {
                // Demo just switched off: remove the sample immediately instead of
                // waiting for the normal refresh path (which may linger on grace timers).
                view.setDemoMode(false);
                view.hide();
                demoActive = false;
                Log.i(TAG, "demo off, sample hidden");
            }
            return false;
        }
        try {
            view.setDemoMode(true);
            demoActive = true;
            if (dc || lc) {
                // 充电示例也跟随 MIUI 判断的真实快充状态，便于核对「充电中/快充中」。
                view.showCharging(88, readMiuiFastCharge());
            } else if (ds || ls) {
                view.showSmsCode(SmsHook.DEMO_CODE, "示例来源");
            } else {
                final GradientDrawable ph = new GradientDrawable();
                ph.setColor(0xFF2A2A30);
                view.showMedia("歌曲名", "歌手", ph, "debug", true);
                view.updateProgress(30_000, 180_000);
            }
            return true;
        } catch (Throwable t) {
            Log.w(TAG, "demo failed", t);
            return false;
        }
    }

    /**
     * 采集验证码数据到快照（不直接操作 view）。有效期 60 秒；新验证码会把主岛切到自己。
     * 返回验证码当前是否 active。
     */
    private boolean refreshSmsData() {
        if (getSwitch("aura_island_sms") == 0) {
            if (smsShowUntilMs != 0) smsShowUntilMs = 0;
            smsActive = false;
            return false;
        }
        final android.content.ContentResolver cr = host.getContentResolver();
        long ts;
        String code;
        String sender;
        String body;
        try {
            ts = Settings.Global.getLong(cr, SmsHook.KEY_TS, 0L);
            code = Settings.Global.getString(cr, SmsHook.KEY_CODE);
            sender = Settings.Global.getString(cr, SmsHook.KEY_SENDER);
            body = Settings.Global.getString(cr, SmsHook.KEY_BODY);
        } catch (Throwable t) {
            smsActive = false;
            return false;
        }
        final long nowWall = System.currentTimeMillis();
        if (ts > smsLastTs && ts > 0L && code != null && !code.isEmpty()) {
            smsLastTs = ts;
            if (nowWall - ts < 120_000L) {
                smsShowUntilMs = nowWall + SHOW_MS_SMS;
                // 新验证码出现：默认让它成为主岛（除非用户之前点小球指定了别的）。
                primaryOverride = 3;
                Log.i(TAG, "sms: show code len=" + code.length());
            }
        }
        if (smsShowUntilMs > 0L && nowWall < smsShowUntilMs) {
            smsCode = code == null ? SmsHook.DEMO_CODE : code;
            smsSender = sender == null ? "短信" : sender;
            smsBody = body;
            smsActive = true;
            return true;
        }
        if (smsShowUntilMs != 0L) {
            // 验证码到期：清掉主岛覆盖，让媒体恢复为主岛。
            smsShowUntilMs = 0;
            if (primaryOverride == 3) primaryOverride = 0;
        }
        smsActive = false;
        return false;
    }

    /**
     * 统一应用多岛显示：根据媒体/验证码 active 状态和用户主岛选择，
     * 决定谁居中（主岛）谁缩成小球（次岛）。
     */
    private void applyIslands() {
        final boolean media = mediaActive;
        final boolean sms = smsActive;
        if (!media && !sms) {
            view.hideAnimated();
            resetIslandFlags();
            return;
        }
        // 决定主岛：用户指定优先；否则验证码（新出现）优先；都没有则媒体。
        int primary;
        if (primaryOverride == 1 && media) primary = 1;
        else if (primaryOverride == 3 && sms) primary = 3;
        else if (sms) primary = 3;
        else primary = 1;

        if (primary == 3 && sms) {
            // 验证码为主岛，媒体缩成左侧小球
            view.showSmsCode(smsCode, smsSender, smsBody);
            view.setSecondaryIsland(media ? 1 : 0, media ? mediaThumb : null);
        } else if (primary == 1 && media) {
            // 媒体为主岛，验证码缩成右侧小球
            view.showMedia(mediaTitle, mediaArtist, mediaThumb, mediaPkg, mediaPlaying);
            view.updateProgress(mediaPosition, mediaDuration);
            view.setSecondaryIsland(sms ? 3 : 0, null);
        } else if (sms) {
            view.showSmsCode(smsCode, smsSender, smsBody);
            view.setSecondaryIsland(0, null);
        } else {
            view.hideAnimated();
        }
    }

    private void resetIslandFlags() {
        primaryOverride = 0;
        mediaActive = false;
        smsActive = false;
    }

    private void refresh() {
        if (getSwitch("aura_island_on") == 0) {
            view.hide();
            return;
        }
        if (applyDemo()) return;
        // 1) 采集验证码数据（不直接上屏）
        refreshSmsData();
        try {
            if (host.getResources().getConfiguration().orientation
                    == android.content.res.Configuration.ORIENTATION_LANDSCAPE) {
                view.hide();
                resetIslandFlags();
                return;
            }

            final long now = android.os.SystemClock.elapsedRealtime();
            final MediaController candidate = findPlaying();
            playing = candidate;

            // 打开播放器后 App 进前台：此刻不该显示任何岛（媒体自己有界面），
            // 也不能回落到充电分支让早已过期的充电岛复活。用当前或上次媒体包名判断。
            final String fgCheckPkg = candidate != null ? candidate.getPackageName() : mediaPkg;
            if (fgCheckPkg != null && isMediaAppForeground(fgCheckPkg)) {
                view.hideAnimated();
                mediaGoneSinceMs = 0;
                return;
            }

            // 2) 采集媒体数据到快照
            mediaActive = false;
            if (candidate == null) {
                if (mediaGoneSinceMs == 0) {
                    mediaGoneSinceMs = now;
                    // 媒体暂无，但验证码可能 active —— 仍要走一次应用
                    if (!smsActive) return;
                } else if (now - mediaGoneSinceMs < MEDIA_GONE_GRACE_MS) {
                    if (!smsActive) return;
                }
            } else {
                mediaGoneSinceMs = 0;
            }

            if (candidate != null && isSessionAlive(candidate)
                    && getSwitch("aura_island_media") != 0
                    && !isMediaAppForeground(candidate.getPackageName())) {
                final PlaybackState state = candidate.getPlaybackState();
                final boolean isPlaying = state != null
                        && state.getState() == PlaybackState.STATE_PLAYING;
                pausedSinceMs = 0;
                final MediaMetadata md = candidate.getMetadata();
                final String title = md == null ? "" : str(md.getDescription().getTitle());
                final String sub = md == null ? "" : str(md.getDescription().getSubtitle());
                Drawable thumb = null;
                try {
                    Bitmap bmp = null;
                    if (md != null) {
                        bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                        if (bmp == null) bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    }
                    if (bmp != null) thumb = new BitmapDrawable(module.getResources(), bmp);
                } catch (Throwable ignored) {
                }
                if (thumb == null) thumb = loadNotificationArt(candidate.getPackageName());
                long duration = 0;
                try {
                    if (md != null) duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
                } catch (Throwable ignored) {
                }
                mediaTitle = title;
                mediaArtist = sub;
                mediaThumb = thumb;
                mediaPkg = candidate.getPackageName();
                mediaPlaying = isPlaying;
                mediaPosition = state == null ? 0 : state.getPosition();
                mediaDuration = duration;
                mediaActive = true;
                // 媒体占用期间不动充电岛的展示状态：
                // 若在这里把 chargeShowUntilMs 清零，关音乐后充电分支会误判为
                // 「刚插电首次显示」，让早已到期的充电岛再弹 5 秒。
            }

            // 3) 统一决策：媒体/验证码谁主谁次
            if (mediaActive || smsActive) {
                applyIslands();
            } else if (charging == 1 && getSwitch("aura_island_charge") != 0) {
                // 充电岛=「开始充电」事件提示：只在插电边沿安排的窗口内展示一次，
                // 到时收起。refresh 轮询绝不重新造窗口——否则媒体退出/回桌面会误弹。
                if (!chargeExpired && chargeShowUntilMs > 0) {
                    if (now <= chargeShowUntilMs) {
                        view.showCharging(batteryPct, fastCharging);
                    } else {
                        chargeExpired = true;
                        chargeShowUntilMs = 0;
                        view.hideAnimated();
                    }
                } else {
                    view.hideAnimated();
                }
            } else {
                pausedSinceMs = 0;
                view.hideAnimated();
            }
        } catch (Throwable t) {
            Log.w(TAG, "refresh failed", t);
        }
    }

    private MediaController findPlaying() {
        if (msm == null) return null;
        try {
            List<MediaController> list = msm.getActiveSessions((ComponentName) null);
            MediaController buffering = null;
            MediaController paused = null;
            for (MediaController c : list) {
                PlaybackState s = c.getPlaybackState();
                if (s == null) continue;
                if (s.getState() == PlaybackState.STATE_PLAYING) return c;
                if (s.getState() == PlaybackState.STATE_BUFFERING && buffering == null) {
                    buffering = c;
                } else if (s.getState() == PlaybackState.STATE_PAUSED && paused == null) {
                    paused = c;
                }
            }
            return buffering != null ? buffering : paused;
        } catch (Throwable t) {
            Log.w(TAG, "findPlaying failed", t);
            return null;
        }
    }

    private static boolean isSessionAlive(MediaController c) {
        try {
            PlaybackState s = c.getPlaybackState();
            return s != null && s.getState() != PlaybackState.STATE_ERROR
                    && s.getState() != PlaybackState.STATE_STOPPED;
        } catch (Throwable t) {
            return false;
        }
    }

    /** Cover art from notification largeIcon / EXTRA_PICTURE (SystemUI can read them). */
    private Drawable loadNotificationArt(String pkg) {
        try {
            NotificationManager nm =
                    (NotificationManager) host.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return null;
            for (StatusBarNotification sbn : nm.getActiveNotifications()) {
                if (!pkg.equals(sbn.getPackageName())) continue;
                Notification n = sbn.getNotification();
                if (n == null) continue;
                Icon icon = n.getLargeIcon();
                if (icon != null) {
                    Drawable d = icon.loadDrawable(host);
                    if (d != null) return d;
                }
                Object pic = n.extras == null ? null : n.extras.get(Notification.EXTRA_PICTURE);
                if (pic instanceof Bitmap) {
                    return new BitmapDrawable(module.getResources(), (Bitmap) pic);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "notification art failed", t);
        }
        return null;
    }

    /** Best-effort foreground check via ActivityTaskManager; degrades to false. */
    private static boolean isMediaAppForeground(String pkg) {
        try {
            Class<?> atm = Class.forName("android.app.ActivityTaskManager");
            Object service = atm.getMethod("getService").invoke(null);
            Object task = service.getClass().getMethod("getFocusedRootTaskInfo").invoke(service);
            if (task == null) return false;
            Object top = task.getClass().getField("topActivity").get(task);
            if (top == null) return false;
            String topPkg = (String) top.getClass().getMethod("getPackageName").invoke(top);
            return pkg.equals(topPkg);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String str(CharSequence c) {
        return c == null ? "" : c.toString();
    }

    private final class MediaCallback implements IslandView.TransportCallback {
        @Override public void onPlayPause() {
            MediaController c = playing;
            if (c == null) return;
            try {
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) {
                    c.getTransportControls().pause();
                } else {
                    c.getTransportControls().play();
                }
            } catch (Throwable ignored) {
            }
        }

        @Override public void onPrev() {
            MediaController c = playing;
            if (c != null) c.getTransportControls().skipToPrevious();
        }

        @Override public void onNext() {
            MediaController c = playing;
            if (c != null) c.getTransportControls().skipToNext();
        }

        @Override public void onSeekTo(float fraction) {
            MediaController c = playing;
            if (c == null) return;
            long duration = 0;
            try {
                MediaMetadata md = c.getMetadata();
                if (md != null) duration = md.getLong(MediaMetadata.METADATA_KEY_DURATION);
            } catch (Throwable ignored) {
            }
            if (duration <= 0) return;
            final long pos = Math.round(duration * Math.max(0f, Math.min(1f, fraction)));
            c.getTransportControls().seekTo(pos);
        }

        @Override public boolean isPlaying() {
            MediaController c = playing;
            if (c == null) return false;
            PlaybackState s = c.getPlaybackState();
            return s != null && s.getState() == PlaybackState.STATE_PLAYING;
        }

        @Override public boolean onOpenApp(View source, boolean smallWindow) {
            MediaController c = playing;
            if (c == null) return false;
            String pkg = c.getPackageName();
            try {
                PendingIntent pi = c.getSessionActivity();
                if (pi != null && pi.isActivity()) {
                    pi.send(host, 0, null, null, null, null, null);
                    return true;
                }
                Intent intent = host.getPackageManager().getLaunchIntentForPackage(pkg);
                if (intent != null) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    host.startActivity(intent);
                    return true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "open app failed: " + pkg, t);
            }
            return false;
        }

        @Override public void onCopySmsCode() {
            copyCurrentCode("已复制验证码");
        }

        @Override public void onFillSmsCode() {
            // 自动填充需要无障碍服务；这里退化为复制到剪贴板，用户可直接粘贴。
            copyCurrentCode("已复制验证码，请粘贴");
        }

        @Override public void onOrbTapped(int type) {
            // 点击次岛小球 → 把该岛切换为主岛，立即重排。
            primaryOverride = type;
            main.post(() -> refresh());
        }

        private void copyCurrentCode(String toast) {
            try {
                String code = Settings.Global.getString(
                        host.getContentResolver(), SmsHook.KEY_CODE);
                if (code == null || code.isEmpty()) code = SmsHook.DEMO_CODE;
                ClipboardManager cm = (ClipboardManager) host.getSystemService(
                        Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("验证码", code));
                    Toast.makeText(host, toast, Toast.LENGTH_SHORT).show();
                }
            } catch (Throwable t) {
                Log.w(TAG, "copy sms code failed", t);
            }
        }
    }
}
