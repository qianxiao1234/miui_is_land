package com.qianxiao1234.miuiisland;

import android.animation.AnimatorListenerAdapter;
import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.FrameLayout.LayoutParams;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 灵动岛胶囊视图（v11）：
 * - 窗口 TYPE_MAGNIFICATION_OVERLAY(2039)：天然可信叠层，高于状态栏（挖孔正中
 *   为系统 ScreenDecor 死区，点左右两段可点）。
 * - 收起态 140×46dp @ y=12：[专辑缩略图 44dp][摄像头空档 52dp][等化器 44dp]
 *   （充电时为 [标题 44dp][空档][电量 44dp]，不可展开，5 秒后服务收回）。
 * - 展开态 328×152dp @ y=108：仿控制中心媒体卡片——左侧方形封面 + 右侧
 *   [应用名 / 歌名 / 歌手 / 进度条 / 上一首·播放暂停·下一首]。
 * - 触摸：父容器消费 DOWN 保证 UP 回流，UP 按坐标统一分发（hitChild 命中
 *   按钮=等效点击；背板=只重置计时；收起态点按=展开；展开态上滑=收回）。
 */
public class IslandView {
    /** 澎湃 3 岛体为纯黑不透明，贴在挖孔区不透底。 */
    private static final int BG = Color.rgb(0, 0, 0);
    private static final int EXPANDED_BG = Color.rgb(8, 8, 10);
    /** 展开卡片全局圆角（dp）：卡片背板与歌曲封面共用同一值，改这里即可全局生效。 */
    private static final int EXPANDED_CORNER_DP = 26;
    private static final float SWIPE_UP_THRESHOLD_DP = 35f;
    /** 小白条下拉：启动拖拽的最小距离 / 松手提交到打开 App 的距离（dp）。 */
    private static final float HANDLE_DRAG_START_DP = 10f;
    private static final float HANDLE_DRAG_COMMIT_DP = 56f;
    /** 小白条触摸热区高度（dp）：小白条本身仅 3dp，需扩展热区便于抓握。 */
    private static final float HANDLE_HOT_ZONE_DP = 26f;
    /** 展开卡片统一自动收起时间（ms）：未单独声明的岛类型共用此默认值。 */
    private static final long EXPANDED_COLLAPSE_MS = 10_000L;
    /** 展开卡片 + 传输按钮开关（用户要求重新打开；如需再关闭改回 false）。 */
    private static final boolean FEATURE_EXPAND = true;

    /** 媒体传输控制回调（服务实现）。 */
    public interface TransportCallback {
        void onPlayPause();

        void onPrev();

        void onNext();

        /** 拖动进度条松手后跳转播放位置，fraction 为 0~1 的进度比例。 */
        void onSeekTo(float fraction);

        boolean isPlaying();

        boolean onOpenApp(View source, boolean smallWindow);

        void onCopySmsCode();

        void onFillSmsCode();

        /** 点击次岛小球：请求把该类型（1媒体/3验证码）切换为主岛。 */
        void onOrbTapped(int type);
    }

    /** 三柱等化器动画（小尺寸）。 */
    private static final class EqView extends View {
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private float mStepF;
        private boolean mPlaying;
        /** 帧间隔(ms)：默认 66≈15fps；debug.aura.island.tick 可覆盖（调参用）。 */
        private final int mTickMs = readIntProp("debug.aura.island.tick", 66, 16, 200);
        private long mLastT;
        private long mPhaseMs;

        EqView(Context c) {
            super(c);
            mPaint.setColor(0xFFDDDDDD);
        }

        /** 定时器驱动：完全不经过 Choreographer（避免 90Hz 空转）。 */
        private final Runnable mTick = new Runnable() {
            @Override
            public void run() {
                if (!mPlaying) {
                    return;
                }
                final long now = android.os.SystemClock.uptimeMillis();
                if (mLastT == 0) {
                    mLastT = now;
                }
                mPhaseMs = (mPhaseMs + (now - mLastT)) % 800;
                mLastT = now;
                final float t = mPhaseMs / 800f;
                mStepF = t < 0.5f ? t * 2f : (1f - t) * 2f;
                invalidate();
                postDelayed(this, mTickMs);
            }
        };

        void setPlaying(boolean playing) {
            if (mPlaying == playing) {
                return;
            }
            mPlaying = playing;
            if (playing) {
                mLastT = 0;
                post(mTick);
            } else {
                removeCallbacks(mTick);
            }
            invalidate();
        }

        private static int readIntProp(String key, int def, int min, int max) {
            int v = def;
            try {
                final String s = SysProps.get(key, "");
                if (!s.isEmpty()) {
                    v = Integer.parseInt(s.trim());
                }
            } catch (Throwable ignored) {
            }
            return Math.max(min, Math.min(max, v));
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final int w = getWidth();
            final int h = getHeight();
            // 柱体尺寸按容器（= 胶囊高度 - 2×边距）等比绘制，
            // 与左侧主图标同为方形占位，保证左右视觉大小一致。
            final float d = getResources().getDisplayMetrics().density;
            final float bw = Math.min(5f * d, w / 7f);
            final float gap = bw * 0.6f;
            final float total = bw * 3 + gap * 2;
            final float maxH = h * 0.95f;
            final float xBase = (w - total) / 2f;
            for (int i = 0; i < 3; i++) {
                float f = 0.15f + i * 0.05f;
                if (mPlaying) {
                    // 三柱各取 mStepF(0..1 连续往返) 的错相正弦：平滑无跳变
                    final float ph = mStepF * (float) Math.PI;
                    final float hv = 0.5f + 0.5f * (float) Math.sin(ph + i * 1.9f);
                    f = 0.2f + 0.5f * hv;
                }
                final float bh = Math.max(bw, maxH * f);
                final float x0 = xBase + i * (bw + gap);
                mRect.set(x0, (h - bh) / 2f, x0 + bw, (h + bh) / 2f);
                canvas.drawRoundRect(mRect, bw / 2f, bw / 2f, mPaint);
            }
        }

        void stopAnim() {
            mPlaying = false;
            removeCallbacks(mTick);
        }
    }

    /** 细进度条（仿小米妙播：细轨 + 圆点滑块），支持拖动跳转。 */
    private static final class SeekView extends View {
        interface SeekListener {
            /** 拖动中的位置比例 0~1（仅预览，不真正 seek）。 */
            void onDrag(float fraction);
            /** 松手提交的位置比例 0~1。 */
            void onCommit(float fraction);
        }

        private final Paint mTrack = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mFill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint mKnob = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF mRect = new RectF();
        private final float mTrackH;
        private final float mKnobR;
        private float mFrac;
        private boolean mDragging;
        private SeekListener mListener;

        SeekView(Context c) {
            super(c);
            final float d = c.getResources().getDisplayMetrics().density;
            mTrackH = Math.max(1.5f, 2f * d);
            mKnobR = Math.max(2.5f, 4f * d);
            mTrack.setColor(0x40FFFFFF);
            mFill.setColor(0xFFF2F2F2);
            mKnob.setColor(0xFFFFFFFF);
            setClickable(true); // 让父容器把事件分发进来
        }

        void setListener(SeekListener l) { mListener = l; }

        boolean isDragging() { return mDragging; }

        void setFrac(float f) {
            mFrac = Math.max(0f, Math.min(1f, f));
            invalidate();
        }

        private float fracFromX(float x) {
            final int w = getWidth();
            return w <= 0 ? 0f : Math.max(0f, Math.min(1f, x / w));
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            final int action = e.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                mDragging = true;
                // 拖动期间禁止父容器拦事件（上滑跳 App / 下滑收起）。
                final android.view.ViewParent p = getParent();
                if (p != null) p.requestDisallowInterceptTouchEvent(true);
                final float f = fracFromX(e.getX());
                setFrac(f);
                if (mListener != null) mListener.onDrag(f);
                return true;
            }
            if (!mDragging) return false;
            final float f = fracFromX(e.getX());
            if (action == MotionEvent.ACTION_MOVE) {
                setFrac(f);
                if (mListener != null) mListener.onDrag(f);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                mDragging = false;
                setFrac(f);
                if (mListener != null && action == MotionEvent.ACTION_UP) {
                    mListener.onCommit(f);
                }
                return true;
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas canvas) {
            final int w = getWidth();
            final int h = getHeight();
            final float cy = h / 2f;
            mRect.set(0, cy - mTrackH / 2f, w, cy + mTrackH / 2f);
            canvas.drawRoundRect(mRect, mTrackH / 2f, mTrackH / 2f, mTrack);
            final float x = Math.max(mKnobR, Math.min(w - mKnobR, w * mFrac));
            if (mFrac > 0f) {
                mRect.set(0, cy - mTrackH / 2f, x, cy + mTrackH / 2f);
                canvas.drawRoundRect(mRect, mTrackH / 2f, mTrackH / 2f, mFill);
            }
            canvas.drawCircle(x, cy, mKnobR, mKnob);
        }
    }

    private final Context mContext;
    private final WindowManager mWm;
    private WindowManager.LayoutParams mWindowParams;
    /** 歌词展开时窗口额外高度（px），用于超出基础 surface 容纳歌词区。 */
    private int mWindowExtraH;
    private final Handler mHandler = new Handler(Looper.getMainLooper());
    private FrameLayout mRoot;
    /** 软件渲染层开关是否已生效（调试用）。 */
    private boolean mSwApplied;
    /** 收起动画进行中：动画结束回调据此决定是否真的移除（媒体恢复时要撤销关闭）。 */
    private boolean mClosing;
    /** 动画时长倍数（录制/调参用）：debug.aura.island.slow，默认 1。 */
    private final int mSlow = readPropInt("debug.aura.island.slow", 1, 1, 30);
    private LinearLayout mCard;
    // ===== 多岛共存：次岛小球（媒体球贴左/验证码球贴右）=====
    /** 媒体次岛小球：圆形歌曲封面。 */
    private ImageView mMediaOrb;
    /** 验证码次岛小球：绿色「验」字。 */
    private TextView mSmsOrb;
    /** 当前次岛类型：0 无 / 1 媒体 / 3 验证码。 */
    private int mOrbType;
    private GradientDrawable mBg;
    private LinearLayout mHeader;
    private LinearLayout mBody;
    private LinearLayout mSmsBody;
    private TextView mSmsSource;
    private TextView mSmsCodeText;
    /** 当前验证码值（收起态右行显示，展开态大字显示共用）。 */
    private String mSmsCodeValue;
    /** 展开态短信验证码卡片里显示完整短信正文。 */
    private TextView mSmsFullText;
    private View mHandle;
    /** 展开态小白条下拉跟手动画（MIUI 小窗式）。 */
    private ValueAnimator mHandleAnim;
    private boolean mHandleDragging;
    // ===== 澎湃 3 下拉进播放器：跟手缩放 + 速度提交 =====
    private android.view.VelocityTracker mHyperVt;
    private boolean mHyperDrag;
    private float mHyperDownRawY, mHyperProgress, mHyperMaxPull;
    private float mHandleDownY;
    /** 手指按下的物理屏幕 Y（卡片 scale 后 event.getY 是内容坐标，会被压缩，必须用 rawY）。 */
    private float mHandleDownRawY;
    /** 当前下拉物理距离（commit/snapback 从此续接）。 */
    private float mHandleCurD;
    /** 下拉开始时的窗口基准（x/y/w/h + 卡片 leftMargin），一次性扩窗避免逐帧抽搐。 */
    private int mHandleWinX, mHandleWinY, mHandleWinW, mHandleWinH;
    private int mHandleCardLeft;
    private boolean mHandleWinBase;
    /** 下拉扩窗预留的最大 scale（覆盖提交动画放大），窗口一次性扩到该尺寸。 */
    private static final float HANDLE_MAX_SCALE = 3.3f;
    /** 下拉基准：卡片宽高、顶边屏幕 Y、到屏幕底的最大行程、目标横向 scale。 */
    private int mHandleCardW, mHandleCardH;
    private float mHandleCardTopScreenY, mHandleMaxPull, mHandleTargetScaleX;
    /** 触发点：手指到屏幕 3/5 高度的物理距离；越过即松手自动铺满并跳转。 */
    private float mHandleTriggerPull;
    /** 拖拽期间白条独立挂到 mRoot（避开卡片 scale/clip），记录原卡片内布局以便还原。 */
    private int mHandleOrigLeft, mHandleOrigTop, mHandleOrigW, mHandleOrigH;
    /** 白条 detach 前在卡片内的实际 Y（getTop，含前面子 View 高度），用于屏幕定位。 */
    private int mHandleScreenTop;
    private boolean mHandleDetached;
    /**
     * 下拉放大专用外框：独立于卡片 View，用真实 layout 尺寸增大（圆角固定不拉伸），
     * 卡片内容只淡出、不缩放。挂在独立的全屏覆盖窗口（不与主岛窗口共享 surface），
     * 避免扩窗时 x 与卡片 leftMargin 反向补偿的跨进程时序差导致「消失+平移」。
     */
    private View mDropFrame;
    private GradientDrawable mDropFrameBg;
    private FrameLayout mDropRoot;
    private WindowManager.LayoutParams mDropWindowParams;
    private boolean mDropWindowShown;
    private int mDropBaseLeft, mDropBaseTop, mDropBaseW, mDropBaseH;
    private CameraMorphView mMorphView;
    private LinearLayout mLeftRow;
    private TextView mTitle;
    private TextView mSub;
    private View mSpacer;
    private LinearLayout mRightRow;
    private TextView mRightText;
    private LinearLayout mTransport;
    private ImageView mBtnPrev;
    private ImageView mBtnPlay;
    private ImageView mBtnNext;
    private ImageView mThumbIcon;
    private EqView mEq;
    private ImageView mArt;
    private TextView mAppName;
    private TextView mTitleBig;
    private TextView mArtist;
    private SeekView mSeek;
    /** 当前媒体时长（ms），进度条拖动预览时间用。 */
    private long mDurationMs;
    /** 收起态宽度过渡动画：动画中每帧用 mAnimWidth 覆盖自然宽度重排布局。 */
    private ValueAnimator mWidthAnim;
    private int mAnimWidth;          // 0 = 无覆盖
    private int mAnimSplitWidth;     // 歌词拆分基准宽度（动画中固定为目标宽度，防文字闪跳）
    private boolean mWidthAnimating;
    private TextView mTimeCurrent;
    private TextView mTimeTotal;
    // 展开态三行歌词区（SuperLyric）
    private LinearLayout mLyricsBox;
    private TextView mLyricPrev;
    private TextView mLyricCur;
    private TextView mLyricNext;
    /** 滚动用的离屏暂存行（动画结束后回收为下一帧的 prev）。 */
    private TextView mLyricIncoming;
    private boolean mHasLyrics;
    /** 当前正在进行的歌词滚动动画，换行动画途中再次换行先取消它。 */
    private ValueAnimator mLyricAnim;
    /** 上一帧当前行文本，用于只在「换行」时触发滚动过渡，避免逐字回调抖动。 */
    private String mLastLyricCurrent;
    /** 当前歌词行（收起态胶囊显示用；展开态用 mLyricPrev/Cur/Next 三行）。 */
    private String mCollapsedLyric;
    /** 设置页开关：收起态是否用歌词替换歌名/歌手；展开态三行歌词不受影响。 */
    private boolean mCollapsedLyricEnabled = true;
    private boolean mShown;
    private boolean mExpanded;
    private boolean mAnimating;
    private boolean mCollapseAfterAnimation;
    /**
     * 收起态左右滑「暂时收起」：卡片透明但保留原触摸区，再滑恢复。
     * 按岛屿类型分别记录（index = mMode：1媒体/2充电/3验证码），互不干扰：
     * 一个岛被隐藏，不影响新岛弹出；新岛消失后，旧岛仍保持它自己的隐藏/显示态。
     */
    private final boolean[] mDismissedByMode = new boolean[4];
    /** 暂时收起动画进行中：此期间重排不强行覆盖 alpha/scaleX，交给动画插值。 */
    private boolean mDismissAnimating;

    private boolean isDismissed() {
        return mMode >= 1 && mMode < mDismissedByMode.length && mDismissedByMode[mMode];
    }
    private boolean mPlaying;
    private boolean mLaunching;
    /** 调试示例模式：展开后不自动收回、内容用占位文字。 */
    private boolean mDemoMode;
    private String mPkg;
    private int mMode; // 0 none, 1 media, 2 charging, 3 SMS verification code
    private ValueAnimator mAnim;
    private ValueAnimator mAnimY;
    /** 收起态左右滑「暂时收起/恢复」的宽度收窄动画。 */
    private ValueAnimator mDismissAnim;
    /** 隐藏动画：mBg 外包一层可动态左右内缩的 Drawable，让胶囊从两边收窄且保持圆角。 */
    private ShrinkDrawable mDismissBg;
    /** 当前收窄内缩像素（0=完整）；供 outline provider 做渲染层裁切。 */
    private int mDismissInset;
    private TransportCallback mTransportCb;
    /** 上次展示指纹，相同则跳过一切视图操作。 */
    private String mLastFingerprint;
    private int mLastProgressPct = -1;
    /** Collapsed media width chosen for the current song (0 = use geometry default). */
    private int mCollapsedWidthOverride = 0;

    private final float mDensity;
    private IslandCameraConfig mCameraConfig;
    private IslandGeometry mGeometry;

    private int dp(float value) { return Math.round(value * mDensity); }

    /** 轻触觉反馈；窗口未挂载时静默失败。 */
    private void haptic(int type) {
        try {
            if (mCard != null && mCard.isAttachedToWindow()) {
                mCard.performHapticFeedback(type, android.view.HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING);
            }
        } catch (Throwable ignored) { }
    }
    private float cameraPivotX() {
        return mGeometry.cameraX - mGeometry.window.left
                - ((LayoutParams) mCard.getLayoutParams()).leftMargin;
    }
    private float cameraPivotY() {
        return mGeometry.cameraY - mGeometry.window.top
                - ((LayoutParams) mCard.getLayoutParams()).topMargin;
    }

    /** Tag used to find and purge stale windows left by earlier hot-reload generations. */
    public static final String ROOT_TAG = "aura_island_root_v1";

    /** Remove all IslandView root windows from previous generations still attached to wm. */
    public static void purgeStaleWindows(android.view.WindowManager wm) {
        if (wm == null) return;
        try {
            Class<?> wmg = Class.forName("android.view.WindowManagerGlobal");
            Object global = wmg.getMethod("getInstance").invoke(null);
            java.lang.reflect.Field f = wmg.getDeclaredField("mViews");
            f.setAccessible(true);
            Object raw = f.get(global);
            if (!(raw instanceof java.util.List<?> list)) return;
            java.util.List<View> stale = new java.util.ArrayList<>();
            for (Object o : list) {
                if (!(o instanceof View v)) continue;
                // Class name is stable across hot-reload classloaders, unlike
                // static fields/tags from older generations that lack the tag.
                String cn = v.getClass().getName();
                if (cn.startsWith("com.qianxiao1234.miuiisland.IslandView$")
                        || ROOT_TAG.equals(v.getTag())) stale.add(v);
            }
            for (View v : stale) {
                try { wm.removeViewImmediate(v); } catch (Throwable ignored) { }
            }
            if (!stale.isEmpty()) {
                android.util.Log.i("AuraIsland", "purged " + stale.size() + " stale island windows");
            }
        } catch (Throwable t) {
            android.util.Log.w("AuraIsland", "purge stale windows failed", t);
        }
    }

    public IslandView(Context context, TransportCallback cb) {
        mContext = context;
        mTransportCb = cb;
        mWm = context.getSystemService(WindowManager.class);
        mDensity = context.getResources().getDisplayMetrics().density;
        mCameraConfig = new IslandCameraConfig(context);
        mGeometry = mCameraConfig.geometry;
        mCollapsedLyricEnabled = sysInt(IslandCameraConfig.SETTING_LYRIC_COLLAPSED, 1) != 0;
    }

    /**
     * 设置页「灵动岛歌词」开关（仅收起态）：关闭后收起态回退到左歌名/右歌手。
     * 展开态三行滚动歌词与歌词接收器都不受影响。
     */
    public void setCollapsedLyricEnabled(boolean on) {
        if (mCollapsedLyricEnabled == on) return;
        mCollapsedLyricEnabled = on;
        // 宽度变化统一走 animateCollapsedWidth（歌词换行、尺寸设置也走它），
        // 从当前宽度平滑插值到新目标宽度，避免开关切换时长度闪现。
        if (mShown && mMode == 1 && !mExpanded) {
            animateCollapsedWidth();
        }
    }

    /** 设置页改了默认/最长长度：重算收起态宽度（走全局宽度动画）。 */
    public void onSizeSettingChanged() {
        if (!mShown) return;
        if (!mExpanded && mMode == 1) {
            animateCollapsedWidth();
        } else if (!mExpanded) {
            applyCollapsedParams();
        }
        // 展开态宽度不受收起态尺寸设置影响，无需处理。
    }

    /** 设置页改了「展开后不自动折叠」：当前若已展开，立刻重排定时器。 */
    public void onAutoCollapseSettingChanged() {
        if (!mShown || !mExpanded) return;
        mHandler.removeCallbacks(mAutoCollapse);
        if (sysInt(IslandCameraConfig.SETTING_NO_AUTO_COLLAPSE, 0) == 0) {
            mHandler.postDelayed(mAutoCollapse, EXPANDED_COLLAPSE_MS);
        }
    }

    /**
     * 设置页改了挖孔校准 JSON：重建几何并立即重排当前窗口与卡片，
     * 不再依赖热重载/重启 SystemUI。
     */
    public void rebuildGeometry() {
        mCameraConfig = new IslandCameraConfig(mContext);
        mGeometry = mCameraConfig.geometry;
        if (!mShown || mCard == null) return;
        // 窗口位置与尺寸跟随新几何（含实时调试偏移）。
        if (mWindowParams != null) {
            final WindowManager.LayoutParams fresh = lp(mExpanded);
            mWindowParams.x = fresh.x;
            mWindowParams.y = fresh.y;
            mWindowParams.width = fresh.width;
            mWindowParams.height = fresh.height;
            try { mWm.updateViewLayout(mRoot, mWindowParams); } catch (Throwable ignored) { }
        }
        // 按当前形态重新应用布局：收起态重排卡片位置，展开态重排卡片尺寸。
        if (mExpanded) applyExpandedParams();
        else applyCollapsedParams();
    }

    /** 调试用实时偏移（dp），通过 setDebugOffset 更新，无需重建几何。 */
    private float mDebugOffsetXdP, mDebugOffsetYdP;
    private float mDebugOffsetXCache = Float.NaN, mDebugOffsetYCache = Float.NaN;

    /** 实时设置胶囊偏移（dp）。返回是否真的变化。 */
    public boolean setDebugOffset(float xDp, float yDp) {
        if (Float.isNaN(xDp) || Float.isNaN(yDp)) return false;
        if (xDp == mDebugOffsetXCache && yDp == mDebugOffsetYCache) return false;
        mDebugOffsetXdP = xDp; mDebugOffsetYdP = yDp;
        mDebugOffsetXCache = xDp; mDebugOffsetYCache = yDp;
        if (mShown && mWindowParams != null) {
            final float d = mContext.getResources().getDisplayMetrics().density;
            mWindowParams.x = mCameraConfig.screenLeft + mGeometry.window.left
                    + Math.round(xDp * d);
            mWindowParams.y = mCameraConfig.screenTop + mGeometry.window.top
                    + Math.round(yDp * d);
            try { mWm.updateViewLayout(mRoot, mWindowParams); } catch (Throwable ignored) { }
        }
        return true;
    }

    private WindowManager.LayoutParams lp(boolean expanded) {
        // 精确窗口尺寸（wrap 在 NO_LIMITS 下会被撑大导致全屏合成、CPU 居高不下）
        // A single bounded surface includes the capsule, camera and expanded card.
        // Reuse it across transitions instead of creating a new ViewRoot each phase.
        final int winW = mGeometry.window.width;
        final int winH = mGeometry.window.height + mWindowExtraH;
        final WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                winW, winH,
                2039, // TYPE_MAGNIFICATION_OVERLAY：天然可信叠层，高于状态栏
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                        | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        final float d = mContext.getResources().getDisplayMetrics().density;
        lp.x = mCameraConfig.screenLeft + mGeometry.window.left
                + Math.round(mDebugOffsetXdP * d);
        lp.y = mCameraConfig.screenTop + mGeometry.window.top
                + Math.round(mDebugOffsetYdP * d);
        return lp;
    }

    private TextView makeText(float sizeSp, boolean bold, int color) {
        final TextView t = new TextView(mContext);
        t.setTextColor(color);
        t.setTextSize(sizeSp);
        t.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        t.setSingleLine(true);
        return t;
    }

    private TextView makeLyricsLine(float sizeSp, int color, boolean bold) {
        TextView t = makeText(sizeSp, bold, color);
        t.setGravity(Gravity.CENTER);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(12), dp(1), dp(12), dp(1));
        return t;
    }

    /**
     * 更新展开态歌词（SuperLyric 回调，运行在主线程）。
     * 当前行为 null/空时视为无歌词，自动回退原布局。
     * 换行时做连续滚动：上一行滑出、当前行上移、下一行滑入，内容始终可见，
     * 不再「整块消失再重绘」。
     */
    public void setLyrics(String prev, String current, String next) {
        if (mLyricsBox == null) return;
        final boolean has = current != null && !current.isEmpty();
        final boolean changed = has != mHasLyrics;
        // 只在换行的那一刻滚动，逐字刷新/重复回调不重播动画。
        final boolean lineChanged = has && !sameText(current, mLastLyricCurrent);
        mHasLyrics = has;
        mCollapsedLyric = has ? current : null;
        // 歌词只在「媒体态」显示：充电/验证码展开时媒体可能仍在后台播放、
        // SuperLyric 回调照常到达，绝不能让歌词区混进它们的卡片。
        final boolean lyricVisible = has && mMode == 1 && mExpanded;
        mLyricsBox.setVisibility(lyricVisible ? View.VISIBLE : View.GONE);

        if (!lineChanged) {
            // 同一行内刷新：直接改文本，不动动画。
            mLyricPrev.setText(prev == null ? "" : prev);
            mLyricCur.setText(current == null ? "" : current);
            mLyricNext.setText(next == null ? "" : next);
        } else if (lyricVisible && mShown) {
            animateLyricScroll(prev, current, next);
        } else {
            // 未展开/非媒体态：无动画直接落位，避免后台白跑动画。
            mLyricPrev.setText(prev == null ? "" : prev);
            mLyricCur.setText(current == null ? "" : current);
            mLyricNext.setText(next == null ? "" : next);
        }
        mLastLyricCurrent = current;
        if (changed && lyricVisible && mShown) {
            // 歌词有无改变卡片高度，需重新应用展开布局。
            applyExpandedParams();
        } else if (mMode == 1 && !mExpanded && mShown && !mAnimating
                && mCollapsedLyricEnabled && (lineChanged || changed)) {
            // 收起态：歌词换行时把这一行拆到孔位左右两侧，宽度平滑过渡。
            // 「灵动岛歌词」开关关闭时收起态不显示歌词，不必跑宽度动画。
            animateCollapsedWidth();
        }
    }

    private static boolean sameText(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    /**
     * 歌词连续滚动：三行整体上移「一行」的高度。
     * - 上一个 View 承载旧 prev，上滑淡出后回收为 next；
     * - cur 的视觉位置由 prev 顶上，next 由 cur 顶上；
     * - incoming（离屏）承载新 next，从下方滑入。
     * 全程 4 个 View 都保持 alpha>0（除淡出/淡入两端），没有整块消失。
     */
    private void animateLyricScroll(String prev, String current, String next) {
        if (mLyricAnim != null) {
            mLyricAnim.cancel();
            mLyricAnim = null;
        }
        final String sPrev = prev == null ? "" : prev;
        final String sCur = current == null ? "" : current;
        final String sNext = next == null ? "" : next;

        // 当前屏幕三行 = 旧内容；把新内容预置到「上一行/当前行/下一行」三个角色 View。
        // 视觉滚动 = 让旧内容上移一行，新内容从下方补进，动画末态正好等于新内容。
        final LinearLayout box = mLyricsBox;
        final float rowPx = dp(25);

        // 快照旧三行文字，动画用 4 个 View 做位置轮转。
        final String oldPrev = mLyricPrev.getText().toString();
        final String oldCur = mLyricCur.getText().toString();
        final String oldNext = mLyricNext.getText().toString();

        mLyricPrev.setText(oldPrev);
        mLyricCur.setText(oldCur);
        mLyricNext.setText(oldNext);
        mLyricIncoming.setText(sNext);
        mLyricIncoming.setVisibility(View.VISIBLE);

        // 初始：4 行自上而下 = 旧prev / 旧cur / 旧next / 新next，全部在 y=0 基准。
        // 末态：整体 translationY = -rowPx，于是 旧cur 顶到 prev 位、旧next 顶到 cur 位、
        //       新next 顶到 next 位；旧prev 滑出被裁掉。动画结束后把文字固化为新快照。
        final TextView[] rows = {mLyricPrev, mLyricCur, mLyricNext, mLyricIncoming};
        for (TextView t : rows) {
            t.setTranslationY(0f);
            t.setAlpha(1f);
        }
        mLyricIncoming.setAlpha(0f);

        final ArgbEvaluator evaluator = new ArgbEvaluator();
        final int dim = 0xFF8A8A90;
        final int bright = Color.WHITE;
        mLyricAnim = ValueAnimator.ofFloat(0f, 1f);
        mLyricAnim.setDuration(300);
        mLyricAnim.setInterpolator(new DecelerateInterpolator());
        mLyricAnim.addUpdateListener(a -> {
            final float p = (float) a.getAnimatedValue();
            final float ty = -rowPx * p;
            // 上一行上滑淡出；其余三行随整块上移。
            mLyricPrev.setTranslationY(ty);
            mLyricCur.setTranslationY(ty);
            mLyricNext.setTranslationY(ty);
            mLyricIncoming.setTranslationY(ty);
            mLyricPrev.setAlpha(1f - p);
            mLyricIncoming.setAlpha(p);
            // 旧 cur 上移到 prev 位 → 逐渐变暗；旧 next 上移到 cur 位 → 逐渐变亮加粗。
            mLyricCur.setTextColor((Integer) evaluator.evaluate(p, bright, dim));
            mLyricNext.setTextColor((Integer) evaluator.evaluate(p, dim, bright));
            mLyricCur.setTextSize(18f - 5f * p);
            mLyricNext.setTextSize(13f + 5f * p);
        });
        mLyricAnim.addListener(new AnimatorListenerAdapter() {
            private boolean cancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                cancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animation != mLyricAnim) return;
                mLyricAnim = null;
                if (cancelled) return;
                // 固化为新三行，复位全部变换，incoming 收回离屏。
                mLyricPrev.setText(sPrev);
                mLyricCur.setText(sCur);
                mLyricNext.setText(sNext);
                mLyricIncoming.setVisibility(View.GONE);
                for (TextView t : rows) {
                    t.setTranslationY(0f);
                    t.setAlpha(1f);
                }
                mLyricPrev.setTextColor(dim);
                mLyricCur.setTextColor(bright);
                mLyricNext.setTextColor(dim);
                mLyricPrev.setTextSize(13f);
                mLyricCur.setTextSize(18f);
                mLyricNext.setTextSize(13f);
                box.invalidate();
            }
        });
        mLyricAnim.start();
    }

    /** Flat transport glyphs without the beveled framework drawable edges. */
    private static final class TransportIcon extends android.graphics.drawable.Drawable {
        private final int mIcon;
        private final Paint mPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path mPath = new android.graphics.Path();

        TransportIcon(int icon) {
            mIcon = icon;
            mPaint.setColor(Color.WHITE);
        }

        @Override
        public void draw(Canvas canvas) {
            final android.graphics.Rect bounds = getBounds();
            if (bounds.isEmpty()) {
                return;
            }
            final int save = canvas.save();
            canvas.translate(bounds.left, bounds.top);
            canvas.scale(bounds.width() / 48f, bounds.height() / 48f);
            if (mIcon == android.R.drawable.ic_media_pause) {
                canvas.drawRoundRect(16f, 12f, 21f, 36f, 1f, 1f, mPaint);
                canvas.drawRoundRect(27f, 12f, 32f, 36f, 1f, 1f, mPaint);
            } else {
                mPath.reset();
                if (mIcon == android.R.drawable.ic_media_previous) {
                    canvas.drawRoundRect(13f, 12f, 17f, 36f, 1f, 1f, mPaint);
                    mPath.moveTo(17f, 24f);
                    mPath.lineTo(34f, 12f);
                    mPath.lineTo(34f, 36f);
                } else if (mIcon == android.R.drawable.ic_media_next) {
                    canvas.drawRoundRect(31f, 12f, 35f, 36f, 1f, 1f, mPaint);
                    mPath.moveTo(31f, 24f);
                    mPath.lineTo(14f, 12f);
                    mPath.lineTo(14f, 36f);
                } else {
                    mPath.moveTo(19f, 12f);
                    mPath.lineTo(36f, 24f);
                    mPath.lineTo(19f, 36f);
                }
                mPath.close();
                canvas.drawPath(mPath, mPaint);
            }
            canvas.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
            mPaint.setAlpha(alpha);
            invalidateSelf();
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter colorFilter) {
            mPaint.setColorFilter(colorFilter);
            invalidateSelf();
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() { return 48; }

        @Override
        public int getIntrinsicHeight() { return 48; }
    }

    private ImageView makeBtn(int drawable, View.OnClickListener onClick) {
        final ImageView b = new ImageView(mContext);
        b.setImageDrawable(new TransportIcon(drawable));
        b.setColorFilter(Color.WHITE);
        b.setPadding(dp(2), dp(2), dp(2), dp(2));
        // 终极方案：子 View 最深处自消费 UP 并直接执行——不依赖 click 分发链
        b.setOnTouchListener((v, ev) -> {
            if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                android.util.Log.d("AuraIsland", "button UP fired: " + v);
                // 任何按钮交互都重置自动收起计时（否则用户操作时卡片会自己收起）
                scheduleAutoCollapse();
                onClick.onClick(v);
            }
            return true;
        });
        b.setClickable(true);
        return b;
    }

    private void build() {
        if (mRoot != null) {
            return;
        }
        mRoot = new FrameLayout(mContext) {
            private final Object mInsets = InsetsHelper.create(info -> {
                        info.setEmpty();
                        if (mShown && !mAnimating && !mClosing && mCard != null
                                && mCard.getVisibility() == View.VISIBLE) {
                            // Window geometry is fixed for smooth drawing. Input only covers
                            // the visible card, including its current transform.
                            final RectF bounds = new RectF(0, 0,
                                    mCard.getWidth(), mCard.getHeight());
                            // 「暂时收起」态 scaleX=0，若套用 matrix 会把触摸区压成 0，
                            // 导致无法再滑恢复；隐藏态用原始 layout bounds 保持全尺寸热区。
                            if (!isDismissed()) mCard.getMatrix().mapRect(bounds);
                            bounds.offset(mCard.getLeft(), mCard.getTop());
                            int l = (int) Math.floor(bounds.left);
                            int t = (int) Math.floor(bounds.top);
                            int r = (int) Math.ceil(bounds.right);
                            int b = (int) Math.ceil(bounds.bottom);
                            // 多岛共存：把可见的次岛小球纳入触摸区，否则小球点不到。
                            if (mMediaOrb != null && mMediaOrb.getVisibility() == View.VISIBLE
                                    && mOrbType == 1) {
                                l = Math.min(l, mMediaOrb.getLeft());
                                r = Math.max(r, mMediaOrb.getRight());
                            }
                            if (mSmsOrb != null && mSmsOrb.getVisibility() == View.VISIBLE
                                    && mOrbType == 3) {
                                l = Math.min(l, mSmsOrb.getLeft());
                                r = Math.max(r, mSmsOrb.getRight());
                            }
                            info.set(l, t, r, b);
                        }
                    });

            @Override
            protected void onAttachedToWindow() {
                super.onAttachedToWindow();
                // A detached ViewRoot destroys its observer. Register on every attach.
                InsetsHelper.add(getViewTreeObserver(), mInsets);
                requestLayout();
            }

            @Override
            protected void onDetachedFromWindow() {
                if (getViewTreeObserver().isAlive()) {
                    InsetsHelper.remove(getViewTreeObserver(), mInsets);
                }
                super.onDetachedFromWindow();
            }

            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_OUTSIDE) {
                    if (mShown && mExpanded && !mClosing) {
                        mHandler.removeCallbacks(mAutoCollapse);
                        if (mAnimating) {
                            mCollapseAfterAnimation = true;
                        } else {
                            collapseAnimated();
                        }
                    }
                    // WATCH_OUTSIDE_TOUCH observes DOWN; the target app keeps its gesture.
                    return false;
                }
                return super.dispatchTouchEvent(event);
            }
        };
        mCard = new LinearLayout(mContext) {
            private float mDownX, mDownY;
            private int mSwipe;     // 展开态：-1 上滑收起（下滑打开 App 已移除）
            private boolean mSideSwipe; // 收起态：横向滑动（暂时收起/恢复）

            @Override
            public boolean dispatchTouchEvent(MotionEvent event) {
                final int action = event.getActionMasked();
                // ===== 澎湃 3 下拉进播放器（新模型）：展开媒体卡时生效 =====
                if (action == MotionEvent.ACTION_DOWN) {
                    hyperDragBegin(event);
                } else if (action == MotionEvent.ACTION_MOVE && hyperDragMove(event)) {
                    cancelChildren(event);
                    return true;
                } else if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)
                        && mHyperDrag) {
                    hyperDragEnd(event, action == MotionEvent.ACTION_CANCEL);
                    return true;
                }
                if (action == MotionEvent.ACTION_DOWN) {
                    mDownX = event.getX();
                    mDownY = event.getY();
                    mHandleDownRawY = event.getRawY();
                    mSwipe = 0;
                    mSideSwipe = false;
                    // 小白条热区：记下候选起点，-1 表示不在热区。
                    mHandleDownY = inHandleHotZone(mDownX, mDownY) ? mDownY : -1f;
                } else if (action == MotionEvent.ACTION_MOVE && mSwipe == 0 && !mSideSwipe) {
                    final float dx = event.getX() - mDownX;
                    final float dy = event.getY() - mDownY;
                    final float rawDy = event.getRawY() - mHandleDownRawY;
                    // 小白条下拉：仅向下，进入跟手拖拽（MIUI 小窗式）。
                    // 判定与进度一律用 rawDy（物理位移）；卡片 scale 后 event.getY
                    // 是内容坐标会被反矩阵压缩，用它算会导致底边追不上手指。
                    if (false && mHandleDownY >= 0f && mExpanded && !mAnimating && !mLaunching
                            && rawDy > HANDLE_DRAG_START_DP * mDensity
                            && rawDy > Math.abs(dx) * 1.2f) {
                        if (!mHandleDragging) prepareHandleWindow();
                        mHandleDragging = true;
                        mHandler.removeCallbacks(mAutoCollapse);
                        cancelChildren(event);
                        applyHandleDrag(rawDy);
                        return true;
                    }
                    if (mExpanded && !mAnimating && !mLaunching
                            && (mSeek == null || !mSeek.isDragging())) {
                        // 展开态：仅上滑收起；下滑不再打开 App。
                        if (dy < -(SWIPE_UP_THRESHOLD_DP * mDensity)
                                && Math.abs(dy) > Math.abs(dx) * 1.2f) {
                            mSwipe = -1;
                            cancelChildren(event);
                        }
                    } else if (!mExpanded && !mAnimating && mMode != 0) {
                        // 收起态：左右滑 → 暂时收起 / 恢复（左右方向都生效）
                        if (Math.abs(dx) > (SWIPE_UP_THRESHOLD_DP * mDensity)
                                && Math.abs(dx) > Math.abs(dy) * 1.2f) {
                            mSideSwipe = true;
                        }
                    }
                }
                if (mHandleDragging) {
                    final float dy = event.getRawY() - mHandleDownRawY;
                    if (action == MotionEvent.ACTION_MOVE) {
                        applyHandleDrag(dy);
                    } else if (action == MotionEvent.ACTION_UP) {
                        mHandleDragging = false;
                        // 手指到达屏幕 3/5 触发点即提交；松手后动画自行铺满再跳转。
                        if (dy >= mHandleTriggerPull) animateHandleCommit(dy);
                        else animateHandleSnapBack();
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        mHandleDragging = false;
                        animateHandleSnapBack();
                    }
                    return true;
                }
                if (mSwipe != 0) {
                    if (action == MotionEvent.ACTION_UP) {
                        mSwipe = 0;
                        mHandler.removeCallbacks(mAutoCollapse);
                        collapseAnimated();
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        mSwipe = 0;
                    }
                    return true;
                }
                if (mSideSwipe) {
                    if (action == MotionEvent.ACTION_UP) {
                        mSideSwipe = false;
                        toggleSwipeDismiss();
                    } else if (action == MotionEvent.ACTION_CANCEL) {
                        mSideSwipe = false;
                    }
                    return true; // 消费，避免触发收起态的点击展开
                }
                return super.dispatchTouchEvent(event);
            }

            /** 取消子 View 的按下态，避免拖动被执行成点击。 */
            private void cancelChildren(MotionEvent event) {
                final MotionEvent cancel = MotionEvent.obtain(event);
                cancel.setAction(MotionEvent.ACTION_CANCEL);
                super.dispatchTouchEvent(cancel);
                cancel.recycle();
            }
        };
        mCard.setOrientation(LinearLayout.VERTICAL);
        mBg = new GradientDrawable();
        mBg.setColor(BG);
        mBg.setCornerRadius(dp(23));
        mDismissBg = new ShrinkDrawable(mBg);
        mCard.setBackground(mDismissBg);
        // 隐藏动画的渲染层裁切：动态 outline 是左右内缩的胶囊，clipToOutline
        // 会把左右行文字/图标等所有子 View 一起裁进这个轮廓——它们在收窄时
        // 位置不动，只是被从两边裁掉，真正实现「从两边向内消失」。
        // 这比 setClipBounds 可靠（后者在此悬浮窗 View 上不裁剪子 View）。
        mCard.setClipToOutline(true);
        mCard.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(android.view.View view, Outline outline) {
                final int w = view.getWidth(), h = view.getHeight();
                if (w <= 0 || h <= 0) return;
                final int inset = Math.min(mDismissInset, w / 2);
                final int left = inset, right = w - inset;
                if (right <= left) return; // 完全收窄：空 outline，全部裁掉
                // 收起态高度小 → 全圆角胶囊；展开态按大圆角。
                final float radius = mExpanded ? dp(EXPANDED_CORNER_DP) : h / 2f;
                outline.setRoundRect(left, 0, right, h, radius);
            }
        });

        // ===== 收起态头部：[缩略图][空档][等化器/电量] =====
        mHeader = new LinearLayout(mContext);
        mHeader.setOrientation(LinearLayout.HORIZONTAL);

        // 收起态通用骨架：[左图标][左行][孔位空档][右行][右图标]。
        // 左右行是通用容器，不绑定具体功能（媒体/充电/验证码共用），
        // 各功能只决定往行里放什么文字、左右图标放什么图形。
        mThumbIcon = new ImageView(mContext);   // 左图标
        mHeader.addView(mThumbIcon);

        mLeftRow = new LinearLayout(mContext);  // 左行
        mLeftRow.setOrientation(LinearLayout.VERTICAL);
        mLeftRow.setGravity(Gravity.CENTER_VERTICAL);
        mTitle = makeText(11f, true, Color.WHITE);
        mSub = makeText(10f, false, 0xFFB0B0B0);
        mSub.setVisibility(View.GONE);
        mLeftRow.addView(mTitle);
        mLeftRow.addView(mSub);
        mHeader.addView(mLeftRow);

        mSpacer = new View(mContext);           // 孔位空档
        mHeader.addView(mSpacer);

        mRightRow = new LinearLayout(mContext); // 右行
        mRightRow.setOrientation(LinearLayout.HORIZONTAL);
        mRightRow.setGravity(Gravity.CENTER);
        mRightText = makeText(12f, true, 0xFFEAEAEA);
        mRightRow.addView(mRightText);
        mHeader.addView(mRightRow);

        // 右图标：目前仅媒体态用律动，其他功能不显示。
        mEq = new EqView(mContext);
        mHeader.addView(mEq);
        mCard.addView(mHeader);

        // ===== 展开态媒体卡片主体：[封面][信息列] =====
        mBody = new LinearLayout(mContext);
        mBody.setOrientation(LinearLayout.HORIZONTAL);
        mBody.setGravity(Gravity.CENTER_VERTICAL);
        mBody.setVisibility(View.GONE);

        mArt = new ImageView(mContext);
        // 左对齐 + 顶部对齐：卡片内边距本身就是封面与卡片左/上边缘的间距。
        // 高度取 109dp，使封面底边与右侧播放控制按钮底边对齐（真机实测 104dp 时高 13px）。
        LinearLayout.LayoutParams artLp = new LinearLayout.LayoutParams(dp(109), dp(109));
        artLp.gravity = Gravity.TOP | Gravity.START;
        mArt.setLayoutParams(artLp);
        mBody.addView(mArt);

        LinearLayout col = new LinearLayout(mContext);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        colLp.leftMargin = dp(10);
        col.setLayoutParams(colLp);

        mTitleBig = makeText(15f, true, Color.WHITE);
        mTitleBig.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(mTitleBig);
        mArtist = makeText(12f, false, 0xFFB8B8B8);
        mArtist.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(mArtist);

        mSeek = new SeekView(mContext);
        LinearLayout.LayoutParams skLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14));
        skLp.topMargin = dp(8);
        skLp.rightMargin = dp(4);
        mSeek.setLayoutParams(skLp);
        mSeek.setListener(new SeekView.SeekListener() {
            @Override
            public void onDrag(float fraction) {
                // 拖动中只预览左侧时间，不打断播放；服务轮询的进度会被 isDragging 挡掉。
                if (mTimeCurrent != null) {
                    mTimeCurrent.setText(formatTime((long) (mDurationMs * fraction)));
                }
            }

            @Override
            public void onCommit(float fraction) {
                if (mTransportCb != null) mTransportCb.onSeekTo(fraction);
            }
        });
        col.addView(mSeek);

        // 仿小米妙播：进度条下方左右时间戳
        LinearLayout times = new LinearLayout(mContext);
        times.setOrientation(LinearLayout.HORIZONTAL);
        times.setGravity(Gravity.CENTER_VERTICAL);
        mTimeCurrent = makeText(10f, false, 0xFF9A9AA0);
        mTimeTotal = makeText(10f, false, 0xFF9A9AA0);
        mTimeTotal.setGravity(Gravity.END);
        times.addView(mTimeCurrent, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        times.addView(mTimeTotal, new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams timesLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        timesLp.topMargin = dp(2);
        timesLp.rightMargin = dp(4);
        times.setLayoutParams(timesLp);
        col.addView(times);

        mTransport = new LinearLayout(mContext);
        mTransport.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams tpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(40));
        tpLp.topMargin = dp(4);
        mTransport.setLayoutParams(tpLp);
        mBtnPrev = makeBtn(android.R.drawable.ic_media_previous,
                v -> {
                    if (mTransportCb != null) {
                        mTransportCb.onPrev();
                    }
                });
        mBtnPlay = makeBtn(android.R.drawable.ic_media_play, v -> {
            if (mTransportCb != null) {
                mTransportCb.onPlayPause();
            }
        });
        mBtnNext = makeBtn(android.R.drawable.ic_media_next,
                v -> {
                    if (mTransportCb != null) {
                        mTransportCb.onNext();
                    }
                });
        // Share the whole 180dp information-column width: 60x48dp per target.
        mBtnPrev.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        mBtnPlay.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        mBtnNext.setLayoutParams(new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        mTransport.addView(mBtnPrev);
        mTransport.addView(mBtnPlay);
        mTransport.addView(mBtnNext);
        col.addView(mTransport);

        mBody.addView(col);
        mCard.addView(mBody, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        mSmsBody = new LinearLayout(mContext);
        mSmsBody.setOrientation(LinearLayout.VERTICAL);
        mSmsBody.setGravity(Gravity.CENTER_VERTICAL);
        mSmsBody.setPadding(dp(8), dp(8), dp(8), dp(8));
        mSmsBody.setVisibility(View.GONE);
        mSmsSource = makeText(12f, false, 0xFFB8B8B8);
        mSmsSource.setEllipsize(TextUtils.TruncateAt.END);
        mSmsBody.addView(mSmsSource);
        mSmsCodeText = makeText(30f, true, Color.WHITE);
        mSmsCodeText.setTypeface(Typeface.create("monospace", Typeface.BOLD));
        mSmsBody.addView(mSmsCodeText);
        // 完整短信正文：多行显示，超长可上下滚动。
        mSmsFullText = makeText(13f, false, 0xFFD0D0D4);
        mSmsFullText.setSingleLine(false);
        mSmsFullText.setMaxLines(6);
        mSmsFullText.setVerticalScrollBarEnabled(true);
        mSmsFullText.setPadding(0, dp(8), 0, dp(8));
        mSmsBody.addView(mSmsFullText, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        // 复制验证码按钮（单个，占满宽）。
        TextView copy = makeText(14f, true, Color.WHITE);
        copy.setText(R.string.island_sms_copy);
        copy.setGravity(Gravity.CENTER);
        GradientDrawable copyBg = new GradientDrawable();
        copyBg.setColor(0xFF303035);
        copyBg.setCornerRadius(dp(16));
        copy.setBackground(copyBg);
        copy.setOnClickListener(v -> {
            if (!mAnimating && mMode == 3 && mTransportCb != null) {
                mTransportCb.onCopySmsCode();
            }
        });
        mSmsBody.addView(copy, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(44)));
        mCard.addView(mSmsBody, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // 展开态歌词区：三行（上一行/当前行/下一行），当前行高亮。
        mLyricsBox = new LinearLayout(mContext);
        mLyricsBox.setOrientation(LinearLayout.VERTICAL);
        mLyricsBox.setGravity(Gravity.CENTER_HORIZONTAL);
        mLyricsBox.setPadding(0, dp(2), 0, 0);
        mLyricPrev = makeLyricsLine(13f, 0xFF8A8A90, false);
        mLyricCur = makeLyricsLine(18f, Color.WHITE, true);
        mLyricNext = makeLyricsLine(13f, 0xFF8A8A90, false);
        // 离屏暂存行：滚动时承载「新下一行」，位于 next 下方，随整块上滑进入视区。
        mLyricIncoming = makeLyricsLine(13f, 0xFF8A8A90, false);
        mLyricIncoming.setVisibility(View.GONE);
        // 固定行高：动画里字号做插值，wrap_content 会导致行高抖动、滚动错位。
        final int rowH = dp(25);
        mLyricsBox.addView(mLyricPrev,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH));
        mLyricsBox.addView(mLyricCur,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH));
        mLyricsBox.addView(mLyricNext,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH));
        mLyricsBox.addView(mLyricIncoming,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, rowH));
        mLyricsBox.setVisibility(View.GONE);
        mCard.addView(mLyricsBox, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // A small grip at the bottom of the expanded music card.
        mHandle = new View(mContext);
        final GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(0xFF9C9CA2);
        handleBg.setCornerRadius(dp(2));
        mHandle.setBackground(handleBg);
        final LinearLayout.LayoutParams handleLp =
                new LinearLayout.LayoutParams(dp(38), dp(3));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.topMargin = dp(7);
        mHandle.setVisibility(View.GONE);
        mHandle.setOnClickListener(v -> {
            mHandler.removeCallbacks(mAutoCollapse);
            collapseAnimated();
        });
        mCard.addView(mHandle, handleLp);

        // 下拉放大外框：真实尺寸增大、圆角固定（卡片本身不 scale）。
        mDropFrame = new View(mContext);
        mDropFrameBg = new GradientDrawable();
        mDropFrameBg.setColor(EXPANDED_BG);
        mDropFrameBg.setCornerRadius(dp(EXPANDED_CORNER_DP));
        mDropFrame.setBackground(mDropFrameBg);
        mDropFrame.setVisibility(View.GONE);
        // 独立全屏覆盖层：下拉外框/白条挂这里，主岛 surface 全程不动。
        mDropRoot = new FrameLayout(mContext);
        mDropRoot.addView(mDropFrame, new FrameLayout.LayoutParams(1, 1));
        mRoot.addView(mCard);

        // ===== 多岛共存：次岛小球 =====
        // 媒体球（左）：圆形封面；验证码球（右）：绿色「验」字。初始隐藏。
        final int orbSize = Math.max(dp(20), mGeometry.collapsed(false).height);
        mMediaOrb = new ImageView(mContext);
        mMediaOrb.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mMediaOrb.setClickable(true);
        mMediaOrb.setOnClickListener(v -> {
            if (mTransportCb != null && !mAnimating) mTransportCb.onOrbTapped(1);
        });
        mRoot.addView(mMediaOrb, new LayoutParams(orbSize, orbSize));

        mSmsOrb = new TextView(mContext);
        mSmsOrb.setText("验");
        mSmsOrb.setTextSize(15f);
        mSmsOrb.setTypeface(Typeface.DEFAULT_BOLD);
        mSmsOrb.setTextColor(0xFF4CD964);
        final GradientDrawable orbBg = new GradientDrawable();
        orbBg.setShape(GradientDrawable.OVAL);
        orbBg.setColor(0xFF1C1C1F);
        mSmsOrb.setBackground(orbBg);
        mSmsOrb.setGravity(Gravity.CENTER);
        mSmsOrb.setClickable(true);
        mSmsOrb.setOnClickListener(v -> {
            if (mTransportCb != null && !mAnimating) mTransportCb.onOrbTapped(3);
        });
        mRoot.addView(mSmsOrb, new LayoutParams(orbSize, orbSize));
        mMediaOrb.setVisibility(View.GONE);
        mSmsOrb.setVisibility(View.GONE);

        // Cross-generation marker: hot-reload creates a new classloader each time,
        // so old generations are invisible to static state. The marker lets the
        // controller find and remove every stale window via WindowManagerGlobal.
        mRoot.setTag(ROOT_TAG);

        // Child buttons keep their click actions; vertical card gestures are
        // tracked above so dragging from a child also cancels its click safely.
        mCard.setOnClickListener(v -> {
            android.util.Log.d("AuraIsland", "card click exp=" + mExpanded + " mode=" + mMode);
            if (mAnimating) {
                return;
            }
            // 展开态：点卡片空白区域收起（澎湃 3 行为），封面仍然只负责跳 App。
            if (mExpanded) {
                collapseAnimated();
                return;
            }
            if (mMode == 1 || mMode == 3) {
                onTapped();
            }
        });
        // 展开态：只有点击封面图才打开音乐 App，和收起态点击行为互不干扰。
        mArt.setOnClickListener(v -> {
            if (!mAnimating && mExpanded && mMode == 1) openMediaApp();
        });
        applyCollapsedParams();
    }

    /**
     * 收起态自适应宽度：按左右行文字「实测像素宽度」增长，以摄像头为中心对称扩展，
     * 封顶到设置页配置的最长长度。骨架左右行等宽，取较宽一侧为准。
     */
    private int collapsedAdaptiveWidth(int defaultWidthPx, boolean media, boolean charging) {
        final boolean sms = mMode == 3;
        // 全局尺寸设置：媒体与充电都使用同一组「默认长度 / 最长长度」。
        final int defDp = sysInt(IslandCameraConfig.SETTING_WIDTH_DEFAULT,
                IslandCameraConfig.DEFAULT_WIDTH_DP);
        final int maxDp = sysInt(IslandCameraConfig.SETTING_WIDTH_MAX,
                IslandCameraConfig.MAX_WIDTH_DP);
        int base = Math.round(defDp * mDensity);
        int cap = Math.round(Math.max(defDp, maxDp) * mDensity);
        if (base < 1) base = defaultWidthPx;

        // 与展示一致的字号（12sp），保证测量和渲染用同一 Paint。
        mTitle.setTextSize(12f);
        mRightText.setTextSize(12f);

        // 骨架固定开销：4×margin + 2×iconSize + gapW（与 applyCollapsedParams 一致）。
        final int margin = dp(3);
        final int iconSize = Math.max(dp(14), mGeometry.media.height - 2 * margin);
        final int gapW = Math.round(mGeometry.holeWidth);

        final float leftPx;
        final float rightPx;
        if (media && mCollapsedLyricEnabled && mCollapsedLyric != null
                && !mCollapsedLyric.isEmpty()) {
            // 歌词模式：一行歌词拆到孔位左右两侧，以较宽一侧决定行宽。
            final int[] split = splitLyricByWidth(mCollapsedLyric, cap, mTitle.getPaint(),
                    iconSize, gapW, margin);
            final String leftLine = lyricPart(mCollapsedLyric, split[0], split[1]);
            final String rightLine = lyricPart(mCollapsedLyric, split[2], split[3]);
            leftPx = mTitle.getPaint().measureText(leftLine);
            rightPx = mRightText.getPaint().measureText(rightLine);
        } else if (sms) {
            // 验证码：左行「验证码」，右行具体值（取较宽者决定行宽）。
            final String label = mContext.getString(R.string.island_sms_code);
            leftPx = mTitle.getPaint().measureText(label);
            rightPx = mRightText.getPaint().measureText(
                    mSmsCodeValue == null ? "" : mSmsCodeValue);
        } else {
            CharSequence left = null;
            CharSequence right = mRightText.getText();
            if (media) {
                left = mTitleBig != null ? mTitleBig.getText() : null;
                // 关掉收起态歌词后右行固定按歌手测量，避免残留歌词后半段导致宽度偏大。
                if (!mCollapsedLyricEnabled && mArtist != null) right = mArtist.getText();
            } else if (charging) {
                left = mTitle.getText(); // showCharging 里已设好「充电中/快充中」
            }
            leftPx = left == null ? 0f : mTitle.getPaint().measureText(left.toString());
            rightPx = right == null ? 0f : mRightText.getPaint().measureText(right.toString());
        }
        // 左右行等宽对称：取较宽者，并留一点淡出余量。
        final float rowNeed = Math.max(leftPx, rightPx) + dp(8);
        // 媒体左右都有图标（封面/律动）要留位；充电/验证码不显示图标，不给图标留位置。
        final int iconCost = media ? 2 * iconSize : 0;
        final int needed = Math.round(4 * margin + iconCost + gapW + 2 * rowNeed);
        return Math.max(base, Math.min(cap, needed));
    }

    /**
     * 收起态宽度平滑过渡：从当前胶囊宽度插值到「当前歌词所需的自然宽度」。
     * 每帧用 mAnimWidth 覆盖宽度重排（含孔位居中），歌词内容按目标宽度固定拆分，
     * 因此容器宽度变化是连续的，文字不会跟着跳。
     */
    private void animateCollapsedWidth() {
        if (mWidthAnim != null) {
            mWidthAnim.cancel();
            mWidthAnim = null;
        }
        // 目标宽度 = 用当前歌词算出的自然宽度（不触发动画的原始算法）。
        final IslandGeometry.Box pose = mGeometry.collapsed(false);
        final int toWidth = collapsedAdaptiveWidth(pose.width, true, false);
        final int fromWidth = mCollapsedWidthOverride > 0
                ? mCollapsedWidthOverride : Math.max(dp(8), toWidth);
        if (fromWidth == toWidth) {
            mAnimWidth = 0;
            mAnimSplitWidth = 0;
            mWidthAnimating = false;
            applyCollapsedParams();
            return;
        }
        mAnimSplitWidth = toWidth;
        mWidthAnimating = true;
        mWidthAnim = ValueAnimator.ofInt(fromWidth, toWidth);
        mWidthAnim.setDuration(240);
        mWidthAnim.setInterpolator(new DecelerateInterpolator());
        mWidthAnim.addUpdateListener(a -> {
            mAnimWidth = (Integer) a.getAnimatedValue();
            applyCollapsedParams();
        });
        mWidthAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animation != mWidthAnim) return;
                mWidthAnim = null;
                mAnimWidth = 0;
                mAnimSplitWidth = 0;
                mWidthAnimating = false;
                applyCollapsedParams(); // 用自然宽度收尾，消除插值残差
            }
        });
        mWidthAnim.start();
    }

    /**
     * 把一行歌词拆成左右两段，返回 {leftStart,leftEnd,rightStart,rightEnd}（字符下标）。
     * 规则：左右字数尽量一样多；左行左对齐；若左行末尾放不下完整一个字（按实测像素），
     * 就把该字挪到右行。每段最多占「半区行宽」，超过则末尾用渐隐处理。
     */
    private int[] splitLyricByWidth(String text, int capPx, Paint paint,
            int iconSize, int gapW, int margin) {
        final int n = text.length();
        if (n == 0) return new int[]{0, 0, 0, 0};
        // 左右行各自的可用像素宽：半区扣除图标与边距。
        final float halfZone = capPx / 2f - gapW / 2f;
        final float rowW = Math.max(dp(8), halfZone - (iconSize + 2 * margin));
        // 目标：字数尽量均分（左行取前半，right 取后半）。
        int leftEnd = n / 2;
        // 左行末尾若放不下完整一个字，往前退，保证实测宽度 <= 行宽。
        while (leftEnd > 0 && paint.measureText(text.substring(0, leftEnd)) > rowW) {
            leftEnd--;
        }
        return new int[]{0, leftEnd, leftEnd, n};
    }

    private static String lyricPart(String text, int start, int end) {
        if (text == null || start >= end) return "";
        return text.substring(Math.max(0, start), Math.min(text.length(), end));
    }

    private int sysInt(String key, int def) {
        try {
            return Settings.Global.getInt(mContext.getContentResolver(), key, def);
        } catch (Throwable t) {
            return def;
        }
    }

    /** 统一安排自动折叠：调试模式下「展开后不自动折叠」打开时完全不排定时器。 */
    private void scheduleAutoCollapse() {
        mHandler.removeCallbacks(mAutoCollapse);
        if (mDemoMode) return;
        if (sysInt(IslandCameraConfig.SETTING_NO_AUTO_COLLAPSE, 0) != 0) return;
        // 所有岛类型共用统一收起时间；如未来某岛要单独声明，可按 mMode 分支覆盖。
        mHandler.postDelayed(mAutoCollapse, EXPANDED_COLLAPSE_MS);
    }

    private static void fadeOverflow(TextView text, boolean fade) {
        text.setSingleLine(true);
        text.setHorizontallyScrolling(true);
        if (fade) {
            text.setEllipsize(null);
            text.setHorizontalFadingEdgeEnabled(true);
            text.setFadingEdgeLength(Math.round(12f
                    * text.getResources().getDisplayMetrics().density));
        } else {
            text.setHorizontalFadingEdgeEnabled(false);
            text.setEllipsize(android.text.TextUtils.TruncateAt.END);
        }
    }

    /**
     * 收起态：[主图标|空档|副图标]。
     * 以挖孔中心为胶囊中心；左右图标同尺寸（= 胶囊高度 - 2×边距），
     * 左图标距上/下/左相等，右图标距上/下/右相等；空档正对挖孔。
     */
    private void applyCollapsedParams() {
        mCollapseAfterAnimation = false;
        mExpanded = false;
        applyWindowExtraHeight(0);
        resetCameraMorph();
        mHandle.setVisibility(View.GONE);
        mBg.setColor(BG);
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        final IslandGeometry.Box pose = mGeometry.collapsed(mMode == 2);
        final boolean media = mMode == 1;
        final boolean charging = mMode == 2;
        final boolean sms = mMode == 3;
        final boolean skeleton = media || charging || sms;
        // 走骨架的模式（媒体/充电/验证码）都按文字实测宽度自适应；动画帧用覆盖宽度。
        final int width = mAnimWidth > 0 ? mAnimWidth
                : (skeleton ? collapsedAdaptiveWidth(pose.width, media, charging) : pose.width);
        mCollapsedWidthOverride = skeleton ? width : 0;
        cl.width = width;
        cl.height = pose.height;
        mCard.setPadding(0, 0, 0, 0);
        mHeader.setLayoutParams(new LinearLayout.LayoutParams(cl.width,
                LinearLayout.LayoutParams.MATCH_PARENT));
        mHeader.setGravity(Gravity.CENTER_VERTICAL);
        mBody.setVisibility(View.GONE);
        mSmsBody.setVisibility(View.GONE);
        if (mLyricsBox != null) mLyricsBox.setVisibility(View.GONE);
        if (mMode != 3) {
            mSmsCodeText.setText("");
            mSmsSource.setText("");
        }
        mHeader.setVisibility(View.VISIBLE);

        // 统一图标几何：正方形、四向边距一致，左右图标同尺寸且各自贴边对齐。
        final int margin = dp(3);
        final int iconSize = Math.max(dp(14), cl.height - 2 * margin);
        final int box = margin + iconSize;       // 单侧图标区（含外边距）
        // 收起态歌词：把当前行按字数均分拆到孔位两侧（左行放不下整字则挪到右行）。
        // 「灵动岛歌词」开关只管收起态：关闭后走下面的歌名/歌手基础信息分支。
        final boolean collapsedLyric = media && mCollapsedLyricEnabled
                && mCollapsedLyric != null && !mCollapsedLyric.isEmpty();
        String lyricLeft = "", lyricRight = "";
        if (collapsedLyric) {
            // 动画中用目标宽度拆分，歌词内容全程固定，只有容器宽度在动。
            final int capPx = mAnimSplitWidth > 0 ? mAnimSplitWidth : cl.width;
            final int gpx = Math.round(mGeometry.holeWidth);
            final int[] split = splitLyricByWidth(mCollapsedLyric, capPx, mTitle.getPaint(),
                    iconSize, gpx, margin);
            lyricLeft = lyricPart(mCollapsedLyric, split[0], split[1]);
            lyricRight = lyricPart(mCollapsedLyric, split[2], split[3]);
        }
        // 通用骨架：[左行][孔位空档][右行]（媒体左右另有封面/律动图标）。
        // 媒体/充电/验证码都走骨架，空档对准孔位。
        final int gapW = skeleton ? Math.round(mGeometry.holeWidth)
                : Math.round(mGeometry.gapWidth);
        // 摄像头位于胶囊正中，左右半区各 = width/2 - gap/2。
        // 左右行对称：相对各自图标/空档的间距统一为 margin，故行宽相同。
        // 左图标固定 leftMargin=margin，右图标固定 rightMargin=margin。
        final int halfZone = cl.width / 2 - gapW / 2;
        // 媒体左/右都有图标（封面/律动），行宽扣图标位；充电/验证码不显示图标，行占满半区只留边距。
        final int rowW = skeleton
                ? Math.max(dp(8), halfZone - (media ? iconSize + 2 * margin : 2 * margin))
                : 0;
        final int leftW = skeleton ? (media ? margin + iconSize + margin : margin) + rowW
                : box + (sms ? 0 : dp(10));
        final int spacerW = skeleton ? Math.max(dp(4), gapW)
                : Math.max(dp(4), cl.width - leftW - (box + dp(6)));
        final int rightW = skeleton ? (media ? margin + rowW + iconSize + margin : margin + rowW)
                : box + dp(6);

        mSub.setVisibility(View.GONE);
        // 只有媒体显示左图标（封面）；充电/验证码都不显示图标。
        mThumbIcon.setVisibility(media ? View.VISIBLE : View.GONE);
        mTitle.setTranslationX(0);
        // 收起态全局字号统一放大（sp 跟随系统字体设置）。
        mTitle.setTextSize(12f);
        if (mMode == 2) {
            mTitle.setTextColor(Color.WHITE);
        } else if (sms) {
            // 验证码：左行绿色高亮「验证码」，右行显示具体值。
            mTitle.setText(R.string.island_sms_code);
            mTitle.setTextColor(0xFF4CD964);
        } else if (collapsedLyric) {
            // 歌词模式：左行显示歌词前半段（左对齐），右行显示后半段。
            mTitle.setText(lyricLeft);
            mTitle.setTextColor(0xFFEAEAEA);
        } else if (media && mTitleBig != null && mTitleBig.getText().length() > 0) {
            // 无歌词模式：左侧显示完整歌曲名（超长由 TextView 省略）
            mTitle.setText(mTitleBig.getText());
            mTitle.setTextColor(0xFFEAEAEA);
        }
        mThumbIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        mThumbIcon.setPadding(0, 0, 0, 0);
        mThumbIcon.setTranslationX(0);
        final LinearLayout.LayoutParams thumbLp =
                new LinearLayout.LayoutParams(iconSize, iconSize);
        thumbLp.leftMargin = margin;
        thumbLp.gravity = Gravity.CENTER_VERTICAL;
        mThumbIcon.setLayoutParams(thumbLp);

        // 对齐方式按内容各自指定，不设全局默认，避免改一种状态误伤另一种。
        // 媒体：[封面][歌名 START][空档][时间 START][律动]
        // 充电：[充电文案 END 贴孔位][空档][电量 START 贴孔位]（两侧无图标）
        // 验证码：[验证码 CENTER 左半区居中][空档][验证码值 START 贴孔位]（两侧无图标）
        final int leftGravity;
        final int rightGravity;
        if (sms) {
            leftGravity = Gravity.CENTER;   // 「验证码」三字在左半区居中
            rightGravity = Gravity.START;
        } else if (charging) {
            leftGravity = Gravity.END;
            rightGravity = Gravity.START;
        } else if (media) {
            leftGravity = Gravity.START;
            rightGravity = Gravity.START;
        } else {
            leftGravity = Gravity.START;
            rightGravity = Gravity.END;
        }

        // 左行（媒体/充电/验证码都显示；仅早期占位隐藏，此处一律可见）
        mLeftRow.setVisibility(View.VISIBLE);
        final LinearLayout.LayoutParams textLp =
                new LinearLayout.LayoutParams(skeleton ? rowW : leftW - margin,
                        LinearLayout.LayoutParams.MATCH_PARENT);
        textLp.leftMargin = margin;
        // 靠空档侧留 margin，使两行相对孔位对称。
        if (skeleton) textLp.rightMargin = margin;
        mLeftRow.setLayoutParams(textLp);
        mLeftRow.setGravity(leftGravity | Gravity.CENTER_VERTICAL);
        // wrap_content 的子 View 需自身 LayoutParams.gravity 才能真正生效。
        mTitle.setGravity(leftGravity);
        try {
            android.widget.LinearLayout.LayoutParams tlp =
                    (android.widget.LinearLayout.LayoutParams) mTitle.getLayoutParams();
            tlp.gravity = leftGravity;
            mTitle.setLayoutParams(tlp);
        } catch (Throwable ignored) {
        }

        mSpacer.setVisibility(View.VISIBLE);
        mSpacer.setLayoutParams(new LinearLayout.LayoutParams(spacerW,
                LinearLayout.LayoutParams.MATCH_PARENT));

        // 右行：与孔位空档间距 = margin（与左行距左图标一致）；从空档右缘起排布。
        mRightRow.setVisibility(View.VISIBLE);
        mRightRow.setGravity(rightGravity | Gravity.CENTER_VERTICAL);
        final LinearLayout.LayoutParams rightLp =
                new LinearLayout.LayoutParams(skeleton ? rowW : rightW - margin,
                        LinearLayout.LayoutParams.MATCH_PARENT);
        if (skeleton) {
            rightLp.leftMargin = margin;            // 与左行相对图标的间距一致
            // 充电/验证码无右图标：靠右边缘也留 margin（媒体态由律动图标撑开）。
            if (charging || sms) rightLp.rightMargin = margin;
        } else {
            rightLp.rightMargin = margin;           // 非骨架态右对齐贴边
        }
        mRightRow.setLayoutParams(rightLp);

        // 右图标：仅媒体态显示律动，固定右对齐、rightMargin=margin。
        mEq.setVisibility(media ? View.VISIBLE : View.GONE);
        final LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(iconSize, iconSize);
        eqLp.rightMargin = margin;
        eqLp.gravity = Gravity.CENTER_VERTICAL;
        mEq.setLayoutParams(eqLp);
        mEq.setPlaying(media && mPlaying);
        mRightText.setVisibility(View.VISIBLE);
        mRightText.setTextSize(12f);
        // 歌词模式：右行显示歌词后半段；验证码模式：右行显示具体验证码值。
        // 关掉收起态歌词后，右行显式恢复歌手（showMedia 短路时不能依赖旧值）。
        if (collapsedLyric) mRightText.setText(lyricRight);
        else if (sms) mRightText.setText(mSmsCodeValue == null ? "" : mSmsCodeValue);
        else if (media && mArtist != null) mRightText.setText(mArtist.getText());
        mRightText.setGravity(rightGravity);
        mRightText.setTranslationX(0);
        fadeOverflow(mTitle, media);
        fadeOverflow(mRightText, skeleton && !sms); // 验证码值要完整显示，不渐隐

        mBg.setCornerRadius(cl.height / 2f);
        mCard.setPivotX(cl.width / 2f);
        mCard.setPivotY(0f);
        mCard.setScaleX(1f);
        mCard.setScaleY(1f);
        // 上面把图标 translationX 清零了；隐藏岛需重新落定收窄视觉，否则刷新时复活。
        if (!mDismissAnimating && isDismissed()) {
            applyDismissVisual(1f, cl.width, cl.height);
        }
        mCard.requestLayout();
        relayout(false);
    }

    /** 展开态：仿控制中心媒体卡片（328×152dp）。 */
    private void applyExpandedParams() {
        mExpanded = true;
        mCollapsedWidthOverride = 0;
        // 清掉收起态可能残留的收窄轮廓，否则展开卡片会被 outline 裁窄。
        mDismissInset = 0;
        if (mCard != null) mCard.invalidateOutline();
        resetCameraMorph();
        mHandle.setVisibility(View.VISIBLE);
        mBg.setColor(EXPANDED_BG);
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        cl.width = mGeometry.expanded.width;
        // 有歌词时卡片向下自适应增高三行歌词区。
        final boolean showLyrics = mHasLyrics && mMode == 1;
        cl.height = mGeometry.expanded.height + (showLyrics ? dp(76) : 0);
        applyWindowExtraHeight(showLyrics ? dp(76) : 0);
        mCard.setPadding(dp(10), dp(10), dp(10), dp(10));
        mHeader.setVisibility(View.GONE);
        mBody.setVisibility(mMode == 1 ? View.VISIBLE : View.GONE);
        mSmsBody.setVisibility(mMode == 3 ? View.VISIBLE : View.GONE);
        // mBody 保持 weight=1：歌词区(固定76dp)与底部 handle(固定10dp)先占位，
        // 剩余给 mBody。若用固定高度会正好占满卡片，把 handle 挤出边界（小白条消失）。
        if (mBody.getLayoutParams() instanceof LinearLayout.LayoutParams) {
            LinearLayout.LayoutParams blp = (LinearLayout.LayoutParams) mBody.getLayoutParams();
            blp.height = 0;
            blp.weight = 1f;
            mBody.setLayoutParams(blp);
        }
        if (mLyricsBox != null) {
            mLyricsBox.setVisibility(showLyrics ? View.VISIBLE : View.GONE);
            if (mLyricsBox.getLayoutParams() instanceof LinearLayout.LayoutParams) {
                LinearLayout.LayoutParams llp =
                        (LinearLayout.LayoutParams) mLyricsBox.getLayoutParams();
                llp.height = dp(76);
                mLyricsBox.setLayoutParams(llp);
            }
        }
        mBg.setCornerRadius(dp(EXPANDED_CORNER_DP));
        mCard.setPivotX(cl.width / 2f);
        mCard.setPivotY(0f);
        mCard.setScaleX(1f);
        mCard.setScaleY(1f);
        mCard.requestLayout();
        relayout(true);
    }

    /**
     * 隐藏动画背景：把内部 mBg 画在「左右各内缩 inset」的居中矩形里。
     * mBg 自带圆角（收起态 = height/2），在窄矩形里仍是胶囊，
     * 于是卡片从两边收窄，内容不横向变形。
     */
    private static final class ShrinkDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.drawable.Drawable mInner;
        private int mInset;
        ShrinkDrawable(android.graphics.drawable.Drawable inner) { mInner = inner; }
        void setInset(int px) { mInset = Math.max(0, px); invalidateSelf(); }
        @Override public void draw(Canvas canvas) {
            android.graphics.Rect b = getBounds();
            mInner.setBounds(b.left + mInset, b.top, b.right - mInset, b.bottom);
            mInner.draw(canvas);
        }
        @Override public void setAlpha(int a) { mInner.setAlpha(a); }
        @Override public void setColorFilter(android.graphics.ColorFilter cf) { mInner.setColorFilter(cf); }
        @Override public int getOpacity() { return mInner.getOpacity(); }
    }

    /**
     * 圆角 Drawable 包装：按 bounds 短边比例裁圆角。
     * 用比例而非固定像素——ImageView 缩放时 drawable 的 bounds 是图片固有尺寸、
     * 再整体缩放绘制，固定像素半径换算到屏幕会随图片尺寸放大/缩小。
     */
    private static final class RoundDrawable extends android.graphics.drawable.Drawable {
        private final android.graphics.drawable.Drawable mInner;
        private final float mFraction;
        /** 绝对圆角半径（px）；>0 时优先用它，否则按 mFraction×短边。 */
        private final float mRadiusPx;
        private final android.graphics.Path mPath = new android.graphics.Path();
        private final android.graphics.RectF mRect = new android.graphics.RectF();

        RoundDrawable(android.graphics.drawable.Drawable inner, float fraction) {
            this(inner, fraction, -1f);
        }

        /** radiusPx>0 用绝对像素圆角（与卡片背板对齐），否则退化为比例圆角。 */
        RoundDrawable(android.graphics.drawable.Drawable inner, float fraction, float radiusPx) {
            mInner = inner;
            mFraction = fraction;
            mRadiusPx = radiusPx;
        }

        @Override
        public void draw(android.graphics.Canvas canvas) {
            final android.graphics.Rect b = getBounds();
            if (b.isEmpty()) {
                return;
            }
            mInner.setBounds(b);
            final int save = canvas.save();
            mRect.set(b);
            mPath.reset();
            final float r = mRadiusPx > 0f ? mRadiusPx
                    : Math.min(b.width(), b.height()) * mFraction;
            mPath.addRoundRect(mRect, r, r, android.graphics.Path.Direction.CW);
            canvas.clipPath(mPath);
            mInner.draw(canvas);
            canvas.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
            mInner.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
            mInner.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return android.graphics.PixelFormat.TRANSLUCENT;
        }

        @Override
        public int getIntrinsicWidth() {
            return mInner.getIntrinsicWidth();
        }

        @Override
        public int getIntrinsicHeight() {
            return mInner.getIntrinsicHeight();
        }
    }

    private long dur(long ms) {
        return ms * mSlow;
    }

    private static int readPropInt(String key, int def, int min, int max) {
        int v = def;
        try {
            final String s = SysProps.get(key, "");
            if (!s.isEmpty()) {
                v = Integer.parseInt(s.trim());
            }
        } catch (Throwable ignored) {
        }
        return Math.max(min, Math.min(max, v));
    }

    private void relayout(boolean expanded) {
        if (mCard == null) {
            return;
        }
        // 下拉扩窗期间重排会覆盖 leftMargin 补偿，导致卡片跳位/消失再平移。
        if (mHandleWinBase) return;
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        final IslandGeometry.Box pose = expanded ? mGeometry.expanded
                : mGeometry.collapsed(mMode == 2);
        final int width = !expanded && mCollapsedWidthOverride > 0
                ? mCollapsedWidthOverride : pose.width;
        // Dynamic media width grows symmetrically around the calibrated camera centre.
        cl.leftMargin = pose.left - mGeometry.window.left - (width - pose.width) / 2;
        cl.topMargin = pose.top - mGeometry.window.top;
        cl.gravity = Gravity.TOP | Gravity.LEFT;
        mCard.setLayoutParams(cl);
        positionOrbs(expanded, cl.leftMargin, cl.topMargin, width,
                ((LayoutParams) mCard.getLayoutParams()).height);
    }

    /**
     * 定位次岛小球：媒体球贴主岛左侧、验证码球贴主岛右侧，与主岛同一水平线。
     * 展开态主岛变成大卡片，小球让位隐藏。
     */
    private void positionOrbs(boolean expanded, int cardLeft, int cardTop,
            int cardW, int cardH) {
        if (mMediaOrb == null || mSmsOrb == null) return;
        if (expanded) {
            mMediaOrb.setVisibility(View.GONE);
            mSmsOrb.setVisibility(View.GONE);
            return;
        }
        final int size = mMediaOrb.getLayoutParams().width;
        final int gap = dp(6);
        final int maxLeft = Math.max(0, mGeometry.window.width - size);
        // 媒体球：贴主岛左缘外侧，钳制在窗口内
        if (mOrbType == 1) {
            mMediaOrb.setVisibility(View.VISIBLE);
            LayoutParams lp = (LayoutParams) mMediaOrb.getLayoutParams();
            lp.leftMargin = Math.max(0, Math.min(maxLeft, cardLeft - gap - size));
            lp.topMargin = cardTop + (cardH - size) / 2;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            mMediaOrb.setLayoutParams(lp);
        } else {
            mMediaOrb.setVisibility(View.GONE);
        }
        // 验证码球：贴主岛右缘外侧，钳制在窗口内
        if (mOrbType == 3) {
            mSmsOrb.setVisibility(View.VISIBLE);
            LayoutParams lp = (LayoutParams) mSmsOrb.getLayoutParams();
            lp.leftMargin = Math.max(0, Math.min(maxLeft, cardLeft + cardW + gap));
            lp.topMargin = cardTop + (cardH - size) / 2;
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            mSmsOrb.setLayoutParams(lp);
        } else {
            mSmsOrb.setVisibility(View.GONE);
        }
    }

    /**
     * 设置次岛（缩成小球贴在两侧）。type: 0 无 / 1 媒体(封面) / 3 验证码(绿「验」)。
     */
    public void setSecondaryIsland(int type, android.graphics.drawable.Drawable thumb) {
        if (mMediaOrb == null) return; // 尚未 build
        if (type == 1 && thumb != null) {
            mMediaOrb.setImageDrawable(new RoundDrawable(thumb, 0.5f));
        }
        if (mOrbType == type) return;
        mOrbType = type;
        // 收起态才重排定位小球；展开态由 positionOrbs 在卡片布局时自动隐藏小球。
        if (!mExpanded) relayout(false);
    }

    /** 当前主岛类型（供 controller 判断是否共存）。 */
    public int getPrimaryMode() { return mMode; }

    private void relayoutCurrentY() {
        if (!mShown || mWindowParams == null) {
            return;
        }
        try {
            mWm.updateViewLayout(mRoot, mWindowParams);
        } catch (Throwable ignored) {
        }
    }

    /** 同步歌词导致的窗口高度变化到已挂载的 surface。 */
    private void applyWindowExtraHeight(int extra) {
        if (mWindowExtraH == extra) return;
        mWindowExtraH = extra;
        // 下拉扩窗期间绝不改窗口高度：否则刷新/重排会把扩大的窗口缩回，
        // 表现为大卡片原地消失、从左边重新平移出来。
        if (mHandleWinBase) return;
        if (mShown && mWindowParams != null) {
            mWindowParams.height = mGeometry.window.height + extra;
            relayoutCurrentY();
        }
    }

    /** 缩放动画（顶部铰点）：生长带回弹，收回加速。 */
    private void animateScale(float fromScale, float toScale, long durMs, boolean grow,
            final Runnable onEnd) {
        // 取消进行中的 dismiss 动画以免两个 scaleX 动画打架，但「不清除隐藏态」：
        // 验证码走完后重新 attach 媒体岛时，媒体必须保持它原本的隐藏/显示状态。
        // 隐藏岛只认左右滑恢复（收起态 dispatchTouchEvent），点击不触发。
        if (mDismissAnim != null) {
            mDismissAnim.cancel();
            mDismissAnim = null;
        }
        mDismissAnimating = false;
        if (mAnim != null) {
            mAnim.cancel();
        }
        mAnimating = true;
        mRoot.requestLayout();
        // 入场缩放锚点统一锁到卡片自身顶边中心。绝不用 cameraPivotX/Y：
        // 那是屏幕坐标减 leftMargin，下拉扩窗会改 leftMargin，导致锚点落到卡片外，
        // scale 0.4/0.05→1 视觉上变成「从左右平移进入」。锁卡片中心=原地生长。
        if (mCard != null) {
            final LayoutParams ep = (LayoutParams) mCard.getLayoutParams();
            mCard.setPivotX(ep.width / 2f);
            mCard.setPivotY(0f);
        }
        mCard.setScaleX(fromScale);
        mCard.setScaleY(fromScale);
        mAnim = ValueAnimator.ofFloat(fromScale, toScale);
        mAnim.setDuration(dur(durMs));
        // The expanded card already fills its maximum bounds. Settle at scale=1
        // without overshooting into the surface edge; capsule spring is retained.
        mAnim.setInterpolator(grow && mExpanded
                ? new android.view.animation.PathInterpolator(0.16f, 0f, 0.2f, 1f)
                : grow ? new OvershootInterpolator(0.9f)
                        : new AccelerateInterpolator(1.2f));
        mAnim.addUpdateListener(anim -> {
            final float s = (float) anim.getAnimatedValue();
            mCard.setScaleX(s);
            mCard.setScaleY(s);
        });
        mAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                // cancel() also invokes onAnimationEnd. A cancelled close/expand must
                // not remove or reattach the window, or finish a newer animation.
                if (animation != mAnim) {
                    return;
                }
                mAnim = null;
                mAnimating = false;
                mRoot.requestLayout();
                if (!mCancelled && onEnd != null) {
                    onEnd.run();
                }
                if (!mCancelled && mCollapseAfterAnimation && mExpanded && !mClosing) {
                    mCollapseAfterAnimation = false;
                    mHandler.post(IslandView.this::collapseAnimated);
                }
            }
        });
        mAnim.start();
    }

    /** Bounds morph: the outline narrows before its height contracts. */
    private static final class CameraMorph extends IslandGeometry.Morph {
        CameraMorph(float sl,float sw,float sh,float st,float sr,float tl,float tw,float th,
                float tt,float p) { super(sl,sw,sh,st,sr,tl,tw,th,tt,p); }
    }

    /** One static content texture and a lightweight outline; no child relayout per frame. */
    private final class CameraMorphView extends View {
        final android.graphics.Bitmap snapshot;
        final float contentWidth, contentHeight;
        final int backgroundColor;
        final Paint background = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint content = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        final RectF outline = new RectF();
        final RectF contentRect = new RectF();
        final android.graphics.Path clip = new android.graphics.Path();
        CameraMorph bounds;
        float contentAlpha = 1f;

        CameraMorphView(android.graphics.Bitmap bitmap, float width, float height, int color) {
            super(IslandView.this.mContext);
            snapshot = bitmap;
            contentWidth = width;
            contentHeight = height;
            backgroundColor = color;
            background.setColor(color);
        }

        void setFrame(CameraMorph frame, float alpha) {
            bounds = frame;
            contentAlpha = alpha;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (bounds == null) {
                return;
            }
            final float centerX = bounds.left + bounds.width / 2f;
            outline.set(bounds.left, bounds.top,
                    bounds.left + bounds.width, bounds.top + bounds.height);
            background.setAlpha(Math.round(Color.alpha(backgroundColor) * bounds.alpha));
            canvas.drawRoundRect(outline, bounds.radius, bounds.radius, background);
            if (contentAlpha > 0f && bounds.alpha > 0f) {
                // Keep text/artwork at its captured geometry. The gathering outline
                // clips it from both sides while it fades, without reflow or ghost layers.
                final int save = canvas.save();
                clip.reset();
                clip.addRoundRect(outline, bounds.radius, bounds.radius,
                        android.graphics.Path.Direction.CW);
                canvas.clipPath(clip);
                contentRect.set(centerX - contentWidth / 2f, bounds.top,
                        centerX + contentWidth / 2f, bounds.top + contentHeight);
                content.setAlpha(Math.round(255f * contentAlpha * bounds.alpha));
                canvas.drawBitmap(snapshot, null, contentRect, content);
                canvas.restoreToCount(save);
            }
        }
    }

    private void resetCameraMorph() {
        if (mCard == null) {
            return; // Hidden before the first event, e.g. landscape startup.
        }
        if (mMorphView != null) {
            mRoot.removeView(mMorphView);
            mMorphView = null;
        }
        mCard.setVisibility(View.VISIBLE);
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        final IslandGeometry.Box pose = mExpanded ? mGeometry.expanded
                : mGeometry.collapsed(mMode == 2);
        cl.leftMargin = pose.left - mGeometry.window.left;
        cl.topMargin = pose.top - mGeometry.window.top;
        cl.gravity = Gravity.TOP | Gravity.LEFT;
        // 尊重「左右滑暂时收起」态：内容更新触发本方法时不能让隐藏的岛复活。
        // 动画进行中不强行覆盖，交给 toggleSwipeDismiss 的插值。
        if (!mDismissAnimating) {
            final boolean d = isDismissed();
            // 隐藏态不再用 alpha 淡出：clipBounds 已把内容裁到 0 宽、背景也收窄到 0。
            // 必须在切岛/恢复时把 alpha 复位，否则残留的 0 会让新岛不可见。
            mCard.setAlpha(1f);
            mCard.setTranslationY(0f); // 清掉小白条下拉跟手残留
            // 岛切换时（如隐藏的媒体→弹出的验证码）同步落定收窄视觉：
            // 隐藏岛保持裁窄态，新岛恢复完整；不再是 scaleX 压扁。
            if (!mExpanded) {
                applyDismissVisual(d ? 1f : 0f, Math.max(1, mCard.getWidth()),
                        Math.max(1, mCard.getHeight()));
            }
        }
        mHeader.setAlpha(1f);
        mBody.setAlpha(1f);
        mHandle.setAlpha(1f);
        // 复位小白条下拉跟手留下的内容反向缩放/淡化。
        applyHandleContent(1f, 1f, 1f);
    }

    /** Move and reshape the outline into the camera, rather than scale in place. */
    private void animateToCamera(long durMs, final Runnable onEnd) {
        if (mAnim != null) {
            mAnim.cancel();
        }
        if (mAnimY != null) {
            mAnimY.cancel();
        }
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        final CameraMorphView previous = mMorphView;
        final float startWidth = previous != null && previous.bounds != null
                ? previous.bounds.width : cl.width * mCard.getScaleX();
        final float startHeight = previous != null && previous.bounds != null
                ? previous.bounds.height : cl.height * mCard.getScaleY();
        final float startTop = previous != null && previous.bounds != null
                ? previous.bounds.top : cl.topMargin
                        + mCard.getPivotY() * (1f - mCard.getScaleY());
        final float startRadius = previous != null && previous.bounds != null
                ? previous.bounds.radius : mBg.getCornerRadius();
        final float startLeft = previous != null && previous.bounds != null
                ? previous.bounds.left : cl.leftMargin
                        + mCard.getPivotX() * (1f - mCard.getScaleX());
        final float targetWidth = mGeometry.holeWidth, targetHeight = mGeometry.holeHeight;
        final float targetLeft = mGeometry.cameraX - mGeometry.window.left - targetWidth / 2f;
        final float targetTop = mGeometry.cameraY - mGeometry.window.top - targetHeight / 2f;
        final float startContentAlpha = previous != null
                ? previous.contentAlpha : mHeader.getAlpha();
        final android.graphics.Bitmap snapshot;
        if (previous != null) {
            snapshot = previous.snapshot;
            mRoot.removeView(previous);
        } else {
            snapshot = android.graphics.Bitmap.createBitmap(
                    Math.max(1, Math.round(startWidth)),
                    Math.max(1, Math.round(startHeight)), android.graphics.Bitmap.Config.ARGB_8888);
            final Canvas capture = new Canvas(snapshot);
            capture.scale(startWidth / Math.max(1, mCard.getWidth()),
                    startHeight / Math.max(1, mCard.getHeight()));
            // Capture only content; the animated outline draws its own background.
            mCard.setBackground(null);
            mCard.setClipToOutline(false);
            try {
                mCard.draw(capture);
            } finally {
                mCard.setBackground(mDismissBg);
                mCard.setClipToOutline(true);
            }
        }
        mEq.setPlaying(false);
        mCard.setVisibility(View.INVISIBLE);
        mMorphView = new CameraMorphView(snapshot, startWidth, startHeight,
                previous != null ? previous.backgroundColor : mExpanded ? EXPANDED_BG : BG);
        mMorphView.setFrame(new CameraMorph(startLeft, startWidth, startHeight, startTop,
                startRadius, targetLeft, targetWidth, targetHeight, targetTop, 0f), startContentAlpha);
        mRoot.addView(mMorphView, new LayoutParams(
                LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        mCard.setScaleX(1f);
        mCard.setScaleY(1f);
        cl.width = Math.max(1, Math.round(startWidth));
        cl.height = Math.max(1, Math.round(startHeight));
        cl.leftMargin = Math.round(startLeft);
        cl.topMargin = Math.round(startTop);
        cl.gravity = Gravity.TOP | Gravity.LEFT;
        mCard.setLayoutParams(cl);

        // The existing fixed surface already contains both positions. Keep its
        // compositor buffer and ViewRoot for the full transition.

        mAnimating = true;
        mRoot.requestLayout();
        mAnim = ValueAnimator.ofFloat(0f, 1f);
        mAnim.setDuration(dur(durMs));
        mAnim.setInterpolator(new android.view.animation.PathInterpolator(
                0.22f, 0f, 0.25f, 1f));
        mAnim.addUpdateListener(anim -> {
            // 动画进行中 hide/removeInternal 可能已清掉 mMorphView（切岛/媒体停止），
            // 判空避免 NPE 导致 SystemUI 崩溃。
            if (mMorphView == null) return;
            final float p = (float) anim.getAnimatedValue();
            final CameraMorph bounds = new CameraMorph(startLeft, startWidth, startHeight,
                    startTop, startRadius, targetLeft, targetWidth, targetHeight, targetTop, p);
            final float contentAlpha = startContentAlpha * Math.max(0f, 1f - p * 2.5f);
            mMorphView.setFrame(bounds, contentAlpha);
        });
        mAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animation != mAnim) {
                    return;
                }
                mAnim = null;
                mAnimating = false;
                mRoot.requestLayout();
                if (!mCancelled && onEnd != null) {
                    onEnd.run();
                }
                if (!mCancelled && mCollapseAfterAnimation && mExpanded && !mClosing) {
                    mCollapseAfterAnimation = false;
                    mHandler.post(IslandView.this::collapseAnimated);
                }
            }
        });
        mAnim.start();
    }

    private void animateY(boolean expanded, int toY, long durMs) {
        if (mAnimY != null) {
            mAnimY.cancel();
        }
        if (mWindowParams == null) {
            return;
        }
        final WindowManager.LayoutParams wlp = mWindowParams;
        final int fromY = wlp.y;
        if (fromY == toY) {
            return;
        }
        mAnimY = ValueAnimator.ofInt(fromY, toY);
        mAnimY.setDuration(dur(durMs));
        mAnimY.addUpdateListener(a -> {
            wlp.y = (int) a.getAnimatedValue();
            relayoutCurrentY();
        });
        mAnimY.start();
    }

    // ================= 澎湃 3 下拉进播放器 =================

    /** 开始记录：决定最大位移（屏幕 45%），重置进度。 */
    private void hyperDragBegin(MotionEvent e) {
        if (mCard == null) return;
        final android.util.DisplayMetrics dm = mContext.getResources().getDisplayMetrics();
        mHyperMaxPull = Math.max(dp(80), dm.heightPixels * 0.45f);
        mHyperDownRawY = e.getRawY();
        mHyperProgress = 0f;
        if (mHyperVt == null) mHyperVt = android.view.VelocityTracker.obtain();
        else mHyperVt.clear();
        mHyperVt.addMovement(e);
    }

    /** 跟手更新；返回 true 表示已进入下拉手势并消费事件。 */
    private boolean hyperDragMove(MotionEvent e) {
        if (mHyperVt != null) mHyperVt.addMovement(e);
        if (mCard == null || !mExpanded || mAnimating || mLaunching || mMode != 1) return false;
        if (mSeek != null && mSeek.isDragging()) return false;
        final float dy = e.getRawY() - mHyperDownRawY;
        final float dx = Math.abs(e.getRawX() - (mCard.getLeft() + mCard.getWidth() / 2f));
        if (!mHyperDrag) {
            if (dy < dp(8)) return false;                // 起手容差
            if (dx > dp(120) && Math.abs(dy) < dp(24)) return false;  // 明显横向
            mHyperDrag = true;
            mHandler.removeCallbacks(mAutoCollapse);
        }
        hyperApply(Math.min(1f, dy / mHyperMaxPull), dy);
        return true;
    }

    /** 松手：超过 28% 或速度 > 500dp/s 提交，否则回弹。 */
    private void hyperDragEnd(MotionEvent e, boolean cancel) {
        if (mHyperVt != null) mHyperVt.addMovement(e);
        final float v = mHyperVt == null ? 0f : mHyperVt.getYVelocity();
        mHyperDrag = false;
        final boolean commit = !cancel && (mHyperProgress > 0.28f || v > dp(500));
        final float from = mHyperProgress;
        final float to = commit ? 1f : 0f;
        final long dur = commit ? 200 : 260;
        hyperAnimateTo(from, to, dur, commit);
    }

    /** 应用变换：卡片下移 + 等比缩小 + 内容渐隐（收起态几何不受影响）。 */
    private void hyperApply(float p, float dy) {
        mHyperProgress = Math.max(0f, Math.min(1f, p));
        if (mCard == null) return;
        final float move = dy < 0 ? 0f : dy * 0.75f;
        mCard.setTranslationY(move);
        final float scale = 1f - 0.28f * mHyperProgress;
        mCard.setScaleX(scale);
        mCard.setScaleY(scale);
        final float alpha = 1f - 0.85f * mHyperProgress;
        if (mBody != null) mBody.setAlpha(alpha);
        if (mHeader != null) mHeader.setAlpha(alpha);
    }

    private void hyperAnimateTo(float from, float to, long dur, boolean commit) {
        final android.animation.ValueAnimator a = android.animation.ValueAnimator.ofFloat(from, to);
        a.setDuration(dur);
        a.setInterpolator(commit ? new AccelerateInterpolator()
                                 : new OvershootInterpolator(0.9f));
        final float down = mHyperDownRawY;
        a.addUpdateListener(anim -> {
            final float p = (float) anim.getAnimatedValue();
            hyperApply(p, Math.round((mContext.getResources().getDisplayMetrics().heightPixels * 0f) + p * mHyperMaxPull));
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                if (mCard != null) {
                    mCard.setTranslationY(0f);
                    mCard.setScaleX(1f);
                    mCard.setScaleY(1f);
                }
                if (mBody != null) mBody.setAlpha(1f);
                if (mHeader != null) mHeader.setAlpha(1f);
                if (commit) {
                    openMediaApp();
                    hide();
                } else if (mShown && mExpanded) {
                    scheduleAutoCollapse();
                }
                if (mHyperVt != null) { mHyperVt.recycle(); mHyperVt = null; }
            }
        });
        a.start();
    }

    /** 触摸点是否落在展开卡片底部小白条的手势热区（坐标相对 mCard）。 */
    private boolean inHandleHotZone(float x, float y) {
        if (mHandle == null || mHandle.getVisibility() != View.VISIBLE) return false;
        final float padX = dp(44);
        final float padTop = dp(18);
        return x >= mHandle.getLeft() - padX && x <= mHandle.getRight() + padX
                && y >= mHandle.getTop() - padTop && y <= mCard.getHeight();
    }

    /**
     * 小白条下拉（MIUI 小窗式）：卡片 View 完全不 scale。用独立外框 mDropFrame 画
     * 真实增大的圆角矩形（圆角固定不拉伸）；内容只淡出、保持原尺寸；白条独立跟手。
     * 进度 p 由手指物理位移驱动，p=1 时外框左右到屏幕两侧、底边到屏幕底。
     */
    private void applyHandleDrag(float dy) {
        if (mCard == null || mDropFrame == null) return;
        final float d = Math.max(0f, dy);
        mHandleCurD = d;
        final float p = Math.min(1f, d / Math.max(1f, mHandleMaxPull));
        final android.util.DisplayMetrics dm = mContext.getResources().getDisplayMetrics();
        final int edge = dp(10);
        // 目标外框（覆盖层=屏幕坐标 0,0）：左右到屏幕两侧、底边到屏幕底。
        final int targetLeft = edge;
        final int targetW = dm.widthPixels - 2 * edge;
        final int targetBottom = dm.heightPixels - dp(4);
        final int left = Math.round(mDropBaseLeft + (targetLeft - mDropBaseLeft) * p);
        final int width = Math.round(mDropBaseW + (targetW - mDropBaseW) * p);
        final int height = Math.round(mDropBaseH + (targetBottom - mDropBaseTop - mDropBaseH) * p);
        final LayoutParams lp = (LayoutParams) mDropFrame.getLayoutParams();
        lp.leftMargin = left;
        lp.topMargin = mDropBaseTop;
        lp.width = Math.max(1, width);
        lp.height = Math.max(1, height);
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        mDropFrame.setLayoutParams(lp);
        if (mDropFrame.getVisibility() != View.VISIBLE) mDropFrame.setVisibility(View.VISIBLE);
        // 卡片背景透明，露出下层放大外框；内容只在原位淡出，不缩放。
        mCard.setBackground(null);
        // 内容随下拉逐渐淡化，拉到触发点约六成时完全消失（渐变，不是一下就没）。
        final float pFade = Math.min(1f,
                d / Math.max(1f, mHandleTriggerPull * 0.6f));  // 淡出进度：1=全淡
        // applyHandleContent 第三参是「可见度」：1=完全显示，0=全透明。故传 1-pFade。
        applyHandleContent(1f, 1f, 1f - pFade);
        if ((int) d % 200 < 6) {
            android.util.Log.d("AuraIsland", "handleDrag d=" + Math.round(d)
                    + " trigger=" + Math.round(mHandleTriggerPull)
                    + " maxPull=" + Math.round(mHandleMaxPull)
                    + " fade=" + String.format("%.2f", pFade));
        }
        applyHandleBarOffset(d);
    }

    /**
     * 拖拽开始时一次性扩窗：窗口是精确包住卡片的有界 surface，不扩容则放大的
     * 两侧/底部会被裁。一次性扩窗（而非逐帧）避免抽搐；同时把卡片 leftMargin
     * 右移相同量，保持卡片在屏幕上的锚点不动。
     * 目标：p=1 时左右扩到屏幕两侧、底边到屏幕底。
     */
    private void prepareHandleWindow() {
        if (mWindowParams == null || mCard == null || mHandleWinBase) return;
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        final int cw = Math.max(1, cl.width), ch = Math.max(1, cl.height);
        mHandleCardW = cw;
        mHandleCardH = ch;
        // 卡片顶边屏幕 Y = 主窗口原点 + 卡片在窗口内 topMargin（主窗口全程不动）。
        mHandleCardTopScreenY = mWindowParams.y + cl.topMargin;
        final int cardLeftScreen = mWindowParams.x + cl.leftMargin;
        final android.util.DisplayMetrics dm = mContext.getResources().getDisplayMetrics();
        final int screenW = dm.widthPixels, screenH = dm.heightPixels;
        final int edge = dp(10);
        mHandleTargetScaleX = Math.max(1f, (float) (screenW - 2 * edge) / cw);
        // 触发点 = 屏幕 3/5 高度处（绝对坐标，与卡片高度无关）。
        final int triggerScreenY = Math.round(screenH * 3f / 5f);
        mHandleTriggerPull = Math.max(dp(40), triggerScreenY - mHandleDownRawY);
        // 外框铺满终点 = 屏幕底（留 4dp）；至少不短于触发点，保证越过时已铺满。
        mHandleMaxPull = Math.max(mHandleTriggerPull,
                screenH - dp(4) - (mHandleCardTopScreenY + ch));
        // 外框基准 = 卡片在屏幕上的真实矩形（覆盖层是 0,0 全屏，屏幕坐标即覆盖层坐标）。
        mDropBaseLeft = cardLeftScreen;
        mDropBaseTop = (int) mHandleCardTopScreenY;
        mDropBaseW = cw;
        mDropBaseH = ch;
        // 主岛窗口 x/leftMargin 一律不动；只在下拉期间挂全屏覆盖层画外框+白条。
        mDropWindowParams = new WindowManager.LayoutParams(
                screenW, screenH,
                2038, // 比主岛(2039)低一级：外框在主岛下层，内容才能浮在上面渐淡
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        mDropWindowParams.gravity = Gravity.TOP | Gravity.LEFT;
        mDropWindowParams.x = 0;
        mDropWindowParams.y = 0;
        try {
            mWm.addView(mDropRoot, mDropWindowParams);
            mDropWindowShown = true;
        } catch (Throwable t) {
            android.util.Log.w("AuraIsland", "add drop overlay failed", t);
            mDropWindowShown = false;
        }
        mHandleWinBase = true;
        detachHandleToRoot();
    }

    /** 把白条从卡片移到窗口根：不受卡片 scale/outline 裁切，尺寸恒定、位置精确到手指。 */
    private void detachHandleToRoot() {
        if (mHandle == null || mHandleDetached) return;
        final LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) mHandle.getLayoutParams();
        mHandleOrigW = lp.width;
        mHandleOrigH = lp.height;
        mHandleOrigLeft = lp.leftMargin;
        mHandleOrigTop = lp.topMargin;
        mHandleScreenTop = mHandle.getTop(); // 实际布局 Y（含前面子 View 高度）
        mCard.removeView(mHandle);
        final FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(
                mHandleOrigW, mHandleOrigH);
        rlp.gravity = Gravity.TOP | Gravity.LEFT;
        mDropRoot.addView(mHandle, rlp);
        mHandleDetached = true;
    }

    /** 松手后把白条还给卡片，恢复原布局位置。 */
    private void attachHandleBack() {
        if (mHandle == null || !mHandleDetached) return;
        mDropRoot.removeView(mHandle);
        final LinearLayout.LayoutParams lp =
                new LinearLayout.LayoutParams(mHandleOrigW, mHandleOrigH);
        lp.leftMargin = mHandleOrigLeft;
        lp.topMargin = mHandleOrigTop;
        lp.gravity = Gravity.CENTER_HORIZONTAL;
        mCard.addView(mHandle, lp);
        mHandleDetached = false;
    }

    /** 松手后移除下拉覆盖层、恢复卡片背景；主岛窗口全程没动，无需恢复。 */
    private void restoreHandleWindow() {
        if (!mHandleWinBase) return;
        mHandleWinBase = false;
        attachHandleBack();
        if (mHandle != null) mHandle.setTranslationY(0f);
        if (mDropFrame != null) mDropFrame.setVisibility(View.GONE);
        if (mCard != null) mCard.setBackground(mDismissBg);
        if (mDropWindowShown) {
            try { mWm.removeView(mDropRoot); } catch (Throwable ignored) { }
            mDropWindowShown = false;
        }
        android.util.Log.d("AuraIsland", "restoreWindow(drop-overlay) exp=" + mExpanded);
    }

    /**
     * 白条跟手：白条已独立挂到 mRoot，直接用窗口坐标定位——不受卡片 scale/outline 裁切，
     * 尺寸恒定。X 固定在卡片水平中心，Y = 初始白条屏幕 Y + 下拉距离 d（手指到哪到哪）。
     */
    private void applyHandleBarOffset(float d) {
        if (mHandle == null || !mHandleDetached) return;
        // 覆盖层=屏幕坐标：白条中心精确对齐手指当前屏幕 Y（手指到哪白条到哪）。
        final int centerX = mDropBaseLeft + mDropBaseW / 2;
        final int topY = Math.round(mHandleDownRawY + d - mHandleOrigH / 2f);
        final FrameLayout.LayoutParams lp =
                (FrameLayout.LayoutParams) mHandle.getLayoutParams();
        lp.leftMargin = centerX - mHandleOrigW / 2;
        lp.topMargin = topY;
        lp.gravity = Gravity.TOP | Gravity.LEFT;
        mHandle.setLayoutParams(lp);
    }

    /**
     * 轮廓放大时，内容（含白条）反向缩放保持原尺寸；内容按 [alpha] 淡化，白条保持不透明。
     * X/Y 分别反向抵消，白条只按 invScaleY 抵消（保持细条、位置随底边）。
     */
    private void applyHandleContent(float invScaleX, float invScaleY, float alpha) {
        setContentScale(mHeader, invScaleX, invScaleY);
        setContentScale(mBody, invScaleX, invScaleY);
        if (mLyricsBox != null) setContentScale(mLyricsBox, invScaleX, invScaleY);
        if (mSmsBody != null) setContentScale(mSmsBody, invScaleX, invScaleY);
        // 白条拖拽期间独立挂到 mRoot，不受卡片缩放，无需反向缩放。
        if (mHeader != null) mHeader.setAlpha(alpha);
        if (mBody != null) mBody.setAlpha(alpha);
        if (mLyricsBox != null) mLyricsBox.setAlpha(alpha);
        if (mSmsBody != null) mSmsBody.setAlpha(alpha);
    }

    private static void setContentScale(View v, float sx, float sy) {
        if (v == null) return;
        v.setPivotX(v.getWidth() / 2f);
        v.setPivotY(0f);
        v.setScaleX(sx);
        v.setScaleY(sy);
    }

    /** 松手已达提交距离：外框铺满到屏宽/屏幕底、内容淡尽，再启动音乐 App。 */
    private void animateHandleCommit(float dy) {
        if (mCard == null) return;
        if (mHandleAnim != null) mHandleAnim.cancel();
        final float fromD = mHandleCurD;
        mHandleAnim = ValueAnimator.ofFloat(fromD, mHandleMaxPull);
        mHandleAnim.setDuration(220);
        mHandleAnim.setInterpolator(new DecelerateInterpolator());
        mHandleAnim.addUpdateListener(a -> applyHandleDrag((float) a.getAnimatedValue()));
        mHandleAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                // 外框使命完成：立即恢复外框/窗口/内容，避免 App 启动回调不来时
                // 留下全屏黑框。
                applyHandleContent(1f, 1f, 1f);
                restoreHandleWindow();
                openMediaApp();
                // 进入播放器时立刻隐藏岛：App 有自己的界面，不该留下展开卡片
                // 刷新滞留一秒；controller 也会在前台期间保持隐藏、不回落充电岛。
                hide();
            }
        });
        mHandleAnim.start();
    }

    /** 松手未达提交距离：外框与内容一起回弹到原位。 */
    private void animateHandleSnapBack() {
        if (mCard == null) return;
        if (mHandleAnim != null) mHandleAnim.cancel();
        final float fromD = mHandleCurD;
        mHandleAnim = ValueAnimator.ofFloat(fromD, 0f);
        mHandleAnim.setDuration(280);
        mHandleAnim.setInterpolator(new OvershootInterpolator(0.9f));
        mHandleAnim.addUpdateListener(a -> applyHandleDrag((float) a.getAnimatedValue()));
        mHandleAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                applyHandleContent(1f, 1f, 1f);
                if (mHandle != null) mHandle.setTranslationY(0f);
                restoreHandleWindow();
            }
        });
        mHandleAnim.start();
    }

    /** Expand the destination app from this card while its overlay fades away. */
    private final Runnable mLaunchFallback = this::onAppLaunchAnimationStart;

    private void openMediaApp() { openMediaApp(false); }

    private void openMediaApp(boolean smallWindow) {
        if (!mShown || !mExpanded || mAnimating || mLaunching || mMode != 1
                || mTransportCb == null) {
            return;
        }
        mLaunching = true;
        mHandler.removeCallbacks(mAutoCollapse);
        if (!mTransportCb.onOpenApp(mCard, smallWindow)) {
            mLaunching = false;
            applyHandleContent(1f, 1f, 1f);
            restoreHandleWindow();
            scheduleAutoCollapse();
            return;
        }
        // A foreground task may need no transition. Keep a bounded fallback.
        mHandler.postDelayed(mLaunchFallback, 1200);
    }

    public void onAppLaunchAnimationStart() {
        mHandler.removeCallbacks(mLaunchFallback);
        if (!mShown || !mExpanded || mClosing || !mLaunching) {
            mLaunching = false;
            return;
        }
        if (mAnim != null) {
            mAnim.cancel();
        }
        mAnimating = true;
        mRoot.requestLayout();
        mAnim = ValueAnimator.ofFloat(0f, 1f);
        mAnim.setDuration(dur(180));
        mAnim.setInterpolator(new android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f));
        mAnim.addUpdateListener(anim -> {
            final float progress = (float) anim.getAnimatedValue();
            mCard.setAlpha(1f - progress);
        });
        mAnim.addListener(new AnimatorListenerAdapter() {
            private boolean mCancelled;

            @Override
            public void onAnimationCancel(android.animation.Animator animation) {
                mCancelled = true;
            }

            @Override
            public void onAnimationEnd(android.animation.Animator animation) {
                if (animation != mAnim) {
                    return;
                }
                mAnim = null;
                mAnimating = false;
                mLaunching = false;
                mCard.setAlpha(1f);
                mCard.setScaleX(1f);
                mCard.setScaleY(1f);
                mCard.setTranslationY(0f); // 清掉小白条下拉跟手残留的位移
                applyHandleContent(1f, 1f, 1f); // 复位内容反向缩放/淡化
                restoreHandleWindow();     // 恢复下拉扩大的窗口
                if (!mCancelled && mShown && !mClosing) {
                    applyCollapsedParams();
                    attach(false);
                    animateScale(0.4f, 1f, 180, true, null);
                }
                mRoot.requestLayout();
            }
        });
        mAnim.start();
    }

    /** Wait for the old window's real exit, without collapsing the capsule on a fixed timeout. */
    public void onAppLaunchPreparationPending() {
        mHandler.removeCallbacks(mLaunchFallback);
    }

    public void onAppLaunchPrepared() {
        mHandler.removeCallbacks(mLaunchFallback);
        if (mLaunching) mHandler.postDelayed(mLaunchFallback, 1200);
    }

    public void onAppLaunchPreparationFailed() {
        mHandler.removeCallbacks(mLaunchFallback);
        mLaunching = false;
        if (mShown && mExpanded) scheduleAutoCollapse();
    }

    private void onTapped() {
        if (!FEATURE_EXPAND) {
            return; // 其他功能暂不开放
        }
        if (mAnimating || mMode == 2 || mExpanded) {
            return;
        }
        // 「暂时收起」态只认左右滑恢复；点击该区域不响应（用户明确要求）。
        if (isDismissed()) {
            return;
        }
        haptic(android.view.HapticFeedbackConstants.CLOCK_TICK);
        expandAnimated();
        scheduleAutoCollapse();
    }

    /** 两段式展开：胶囊先收进摄像头，展开卡片再从摄像头里长出来。 */
    private void expandAnimated() {
        if (mAnimating || mExpanded || mMode == 2) {
            return;
        }
        // The capsule outline gathers into the camera before the card appears.
        animateToCamera(240, () -> {
            // Switch content geometry while invisible, within the same surface.
            resetCameraMorph();
            applyExpandedParams();
            attach(false);
            final LayoutParams ecl = (LayoutParams) mCard.getLayoutParams();
            mCard.setPivotX(ecl.width / 2f);
            mCard.setPivotY(0f);          // 顶边中心：顶边不动、不在状态栏里、不被裁切
            mCard.setScaleX(0.12f);
            mCard.setScaleY(0.12f);
            animateScale(0.12f, 1f, 280, true, null);
        });
    }

    /** 两段式收起：展开卡片先收进摄像头，胶囊再从摄像头里长出来。 */
    private void collapseAnimated() {
        if (mAnimating) {
            return;
        }
        if (!mExpanded) {
            applyCollapsedParams();
            return;
        }
        haptic(android.view.HapticFeedbackConstants.KEYBOARD_TAP);
        // Move the card up into the actual camera position while reshaping it.
        animateToCamera(320, () -> {
            // Restore the capsule inside the same compositor surface.
            resetCameraMorph();
            applyCollapsedParams();
            attach(false);
            final LayoutParams ccl = (LayoutParams) mCard.getLayoutParams();
            mCard.setPivotX(ccl.width / 2f);
            mCard.setPivotX(cameraPivotX());
            mCard.setPivotY(cameraPivotY());
            mCard.setScaleX(0.05f);
            mCard.setScaleY(0.05f);
            animateScale(0.05f, 1f, 380, true, null);
        });
    }

    private final Runnable mAutoCollapse = this::autoCollapse;

    private void autoCollapse() {
        collapseAnimated();
    }

    /**
     * 收起态左右滑「暂时收起」：把卡片淡出到透明，但保持 View 挂载且 VISIBLE，
     * 这样 InsetsHelper 仍按原胶囊矩形给出触摸区，再滑一下即可恢复。
     * 不用 hide()/removeInternal()，否则 controller 下一轮轮询会重新 show 出来。
     */
    private void toggleSwipeDismiss() {
        if (mExpanded || mAnimating || mCard == null || mMode == 0) return;
        final int mode = mMode;
        final boolean dismissed = !mDismissedByMode[mode];
        mDismissedByMode[mode] = dismissed;
        mHandler.removeCallbacks(mAutoCollapse);
        android.util.Log.d("AuraIsland", "swipe dismiss mode=" + mode + " =" + dismissed);
        // 「两边向中心收窄」：内容不横向变形，只把卡片可见区域从左右两侧裁窄。
        // - 背景走 ShrinkDrawable：把胶囊画在左右内缩的居中矩形里（保持圆角）；
        // - 内容走 clipBounds：左右行文字原地不动，仅被裁掉越界部分，从两边向内消失；
        // - 左右图标 translationX 跟随各自边缘向内移动。
        final int fullW = Math.max(1, mCard.getWidth());
        final int fullH = Math.max(1, mCard.getHeight());
        final float from = dismissed ? 0f : 1f;   // 0=收窄, 1=完整
        final float to = dismissed ? 1f : 0f;     // progress (收窄程度)
        if (mDismissAnim != null) mDismissAnim.cancel();
        mDismissAnimating = true;
        mDismissAnim = ValueAnimator.ofFloat(from, to);
        mDismissAnim.setDuration(dismissed ? 240 : 300);
        mDismissAnim.setInterpolator(dismissed
                ? new AccelerateInterpolator(1.4f) : new DecelerateInterpolator(1.6f));
        mDismissAnim.addUpdateListener(a -> {
            final float p = (float) a.getAnimatedValue();   // 0=完整, 1=完全收窄
            applyDismissVisual(p, fullW, fullH);
        });
        mDismissAnim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationCancel(android.animation.Animator animation) {
                // cancel 也会走 onAnimationEnd，统一在结束里复位。
            }
            @Override public void onAnimationEnd(android.animation.Animator animation) {
                mDismissAnimating = false;
                if (mCard == null) return;
                // 用该岛当前的隐藏态复位（动画期间可能又切了岛）。
                final boolean d = isDismissed();
                applyDismissVisual(d ? 1f : 0f, fullW, fullH);
            }
        });
        mDismissAnim.start();
    }

    /**
     * 按收窄进度[p=0完整 / p=1完全收窄]落定视觉状态：背景内缩、内容裁剪、图标贴边。
     * 文字行不设平移，故不会被拉伸，只是被 clipBounds 从两侧裁掉。
     */
    private void applyDismissVisual(float p, int w, int h) {
        if (mCard == null) return;
        final int inset = Math.round(w / 2f * p);
        mDismissInset = inset;
        if (mDismissBg != null) mDismissBg.setInset(inset);
        // 重新计算 outline → clipToOutline 把左右行文字/图标裁进收窄后的胶囊。
        mCard.invalidateOutline();
        mCard.invalidate();
        // 图标贴着收缩后的边缘：初始 leftMargin=margin，故只需再内移
        // (inset - margin)，而不是 inset（那样会越过中心跑到对侧）。
        final int margin = dp(3);
        final float shift = Math.max(0f, inset - margin);
        if (mThumbIcon != null) mThumbIcon.setTranslationX(shift);
        if (mEq != null) mEq.setTranslationX(-shift);
    }

    /** 清掉「当前 mode」的暂时收起态（展开该岛时用），不动其它岛。 */
    private void clearSwipeDismiss() {
        if (mDismissAnim != null) {
            mDismissAnim.cancel();
            mDismissAnim = null;
        }
        mDismissAnimating = false;
        if (mMode >= 0 && mMode < mDismissedByMode.length) mDismissedByMode[mMode] = false;
        if (mCard != null) {
            applyDismissVisual(0f, Math.max(1, mCard.getWidth()), Math.max(1, mCard.getHeight()));
            mCard.setScaleX(1f);
            mCard.setAlpha(1f);
        }
    }

    /**
     * 窗口移除时只复位视图变换（View 会被下一轮复用），但保留各岛的隐藏态：
     * 验证码走完后重新 showMedia，媒体岛应回到它原本的隐藏/显示状态。
     */
    private void resetDismissView() {
        if (mDismissAnim != null) {
            mDismissAnim.cancel();
            mDismissAnim = null;
        }
        mDismissAnimating = false;
        if (mCard != null) {
            applyDismissVisual(0f, Math.max(1, mCard.getWidth()), Math.max(1, mCard.getHeight()));
            mCard.setScaleX(1f);
            mCard.setAlpha(1f);
        }
    }

    /** 调试示例模式开关：常驻显示，展开后不自动收回。 */
    public void setDemoMode(boolean on) {
        mDemoMode = on;
        if (on) {
            mHandler.removeCallbacks(mAutoCollapse);
        }
    }

    /** 显示媒体状态。 */
    /** Screen-space destination used by Launcher3's existing swipe-to-home animation. */
    public android.graphics.Rect getHomeTargetBounds() {
        final IslandGeometry.Box pose = mGeometry.media;
        return new android.graphics.Rect(mCameraConfig.screenLeft + pose.left,
                mCameraConfig.screenTop + pose.top, mCameraConfig.screenLeft + pose.right(),
                mCameraConfig.screenTop + pose.bottom());
    }

    public void showMedia(String title, String artist, android.graphics.drawable.Drawable thumb,
            String pkg, boolean playing) {
        // 指纹含“有无封面”与尺寸设置值：封面晚到、或用户改了默认/最长长度时都能重算宽度。
        final int defDp = sysInt(IslandCameraConfig.SETTING_WIDTH_DEFAULT,
                IslandCameraConfig.DEFAULT_WIDTH_DP);
        final int maxDp = sysInt(IslandCameraConfig.SETTING_WIDTH_MAX,
                IslandCameraConfig.MAX_WIDTH_DP);
        final String fp = "1|" + title + "|" + artist + "|" + playing + "|" + pkg
                + "|" + (thumb != null) + "|" + defDp + "|" + maxDp;
        if (mAnimating && !mClosing) {
            return; // Do not relayout a geometry transition during media callbacks.
        }
        if (fp.equals(mLastFingerprint) && mShown && !mExpanded && !mClosing) {
            return; // 内容未变：不触碰视图树（轮询零开销）
        }
        cancelClosing();
        mLastFingerprint = fp;
        build();
        final boolean wasHidden = !mShown;
        final boolean modeChanged = mMode != 1;
        mMode = 1;
        mPkg = pkg;
        mPlaying = playing;
        String app = pkg;
        try {
            final android.content.pm.ApplicationInfo ai =
                    mContext.getPackageManager().getApplicationInfo(pkg, 0);
            app = mContext.getPackageManager().getApplicationLabel(ai).toString();
        } catch (Throwable ignored) {
        }
        mTitleBig.setText(title == null || title.isEmpty()
                ? mContext.getString(R.string.island_playing) : title);
        final String artistText = artist == null || artist.isEmpty() ? app : artist;
        mArtist.setText(artistText);
        mRightText.setText(artistText);
        mEq.setPlaying(playing);
        mBtnPlay.setImageDrawable(new TransportIcon(playing
                ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play));
        if (thumb != null) {
            mThumbIcon.setColorFilter(null); // 清除无图兜底残留的滤镜，防封面被染白
            mArt.setColorFilter(null);
            // 收起态封面圆形；展开态用与卡片背板一致的全局圆角（绝对 px 对齐）。
            mThumbIcon.setImageDrawable(new RoundDrawable(thumb, 0.5f));
            mArt.setImageDrawable(new RoundDrawable(thumb, 0.2f, dp(EXPANDED_CORNER_DP)));
        } else {
            // 兜底：收起态圆形深色块，展开态圆角块 + 灰色音符
            final GradientDrawable round = new GradientDrawable();
            round.setColor(0xFF3A3A3E);
            round.setShape(GradientDrawable.OVAL);
            mThumbIcon.setImageDrawable(round);
            mThumbIcon.setForeground(null);
            final GradientDrawable ph = new GradientDrawable();
            ph.setColor(0xFF3A3A3E);
            ph.setCornerRadius(dp(EXPANDED_CORNER_DP));
            mArt.setImageDrawable(ph);
            mArt.setForeground(null);
        }
        if (!mExpanded || modeChanged) {
            applyCollapsedParams();
        }
        attach(wasHidden);
    }

    private android.graphics.drawable.Drawable mSmsMonochromeIcon;

    private android.graphics.drawable.Drawable smsMonochromeIcon() {
        if (mSmsMonochromeIcon != null) return mSmsMonochromeIcon;
        try {
            final android.content.res.Resources resources = mContext.getPackageManager()
                    .getResourcesForApplication("com.android.messaging");
            final int id = resources.getIdentifier("ic_launcher_monochrome", "drawable",
                    "com.android.messaging");
            if (id != 0) {
                final android.graphics.drawable.Drawable icon = resources.getDrawable(id, null)
                        .mutate();
                // Messaging's 108-unit launcher viewport has its monochrome artwork in
                // [32, 76]. Remove only the adaptive-icon padding, retaining the native paths.
                final int inset = -Math.round(icon.getIntrinsicWidth() * 32f / 108f);
                mSmsMonochromeIcon = new android.graphics.drawable.InsetDrawable(icon, inset);
            }
        } catch (android.content.pm.PackageManager.NameNotFoundException
                | android.content.res.Resources.NotFoundException ignored) { }
        if (mSmsMonochromeIcon == null) {
            mSmsMonochromeIcon = mContext.getDrawable(android.R.drawable.ic_dialog_email).mutate();
            mSmsMonochromeIcon.setTint(Color.WHITE);
        }
        return mSmsMonochromeIcon;
    }

    /** 充电左图标：自绘白色闪电（带固有尺寸，配合 CENTER_CROP 正常显示）。 */
    private android.graphics.drawable.Drawable chargingIcon() {
        final android.graphics.drawable.ShapeDrawable d =
                new android.graphics.drawable.ShapeDrawable() {
            private final android.graphics.Paint mBolt =
                    new android.graphics.Paint(Paint.ANTI_ALIAS_FLAG);
            {
                mBolt.setColor(Color.WHITE);
                setIntrinsicWidth(dp(24));
                setIntrinsicHeight(dp(24));
            }
            @Override public void draw(Canvas canvas) {
                android.graphics.Path p = new android.graphics.Path();
                float w = getBounds().width(), h = getBounds().height();
                p.moveTo(w * 0.58f, h * 0.04f);
                p.lineTo(w * 0.26f, h * 0.54f);
                p.lineTo(w * 0.50f, h * 0.54f);
                p.lineTo(w * 0.42f, h * 0.96f);
                p.lineTo(w * 0.76f, h * 0.42f);
                p.lineTo(w * 0.50f, h * 0.42f);
                p.close();
                canvas.drawPath(p, mBolt);
            }
        };
        return d;
    }

    public void showSmsCode(String code, String sender) {
        showSmsCode(code, sender, null);
    }

    public void showSmsCode(String code, String sender, String body) {
        if (mAnimating && !mClosing) return;
        final String fp = "3|" + code + "|" + sender + "|" + body;
        if (fp.equals(mLastFingerprint) && mShown && !mClosing) return;
        cancelClosing();
        build();
        boolean wasHidden = !mShown;
        boolean modeChanged = mMode != 3;
        mMode = 3;
        mPkg = null;
        mPlaying = false;
        mLastFingerprint = fp;
        mSmsCodeValue = code;
        mSmsCodeText.setText(code);
        if (mSmsFullText != null) {
            mSmsFullText.setText(body == null || body.isEmpty()
                    ? "（短信正文暂不可用）" : body);
        }
        mSmsSource.setText(TextUtils.isEmpty(sender)
                ? mContext.getString(R.string.island_sms_code)
                : mContext.getString(R.string.island_sms_from, sender));
        mTitle.setText(R.string.island_sms_code);
        mRightText.setText(code);
        mThumbIcon.setColorFilter(null);
        mThumbIcon.setForeground(null);
        mThumbIcon.setImageDrawable(smsMonochromeIcon());
        if (!mExpanded || modeChanged) applyCollapsedParams();
        attach(wasHidden);
    }

    private static String formatTime(long ms) {
        if (ms < 0) ms = 0;
        final long sec = ms / 1000L;
        return String.format(java.util.Locale.US, "%02d:%02d", sec / 60L, sec % 60L);
    }

    /** 更新播放进度（服务轮询调用）。 */
    public void updateProgress(long positionMs, long durationMs) {
        mDurationMs = durationMs;
        // 用户正在拖进度条：轮询位置是旧的，跳过以免把预览进度/时间刷回去。
        if (mSeek != null && mSeek.isDragging()) {
            if (mTimeTotal != null) mTimeTotal.setText(formatTime(durationMs));
            return;
        }
        if (mSeek != null) {
            mSeek.setFrac(durationMs > 0 ? positionMs / (float) durationMs : 0f);
        }
        if (mTimeCurrent != null) {
            mTimeCurrent.setText(formatTime(positionMs));
            mTimeTotal.setText(formatTime(durationMs));
        }
    }

    /** 显示充电状态（fast=MIUI 判断的快充，显示「快充中」）。 */
    public void showCharging(int pct, boolean fast) {
        // 指纹含宽度设置值：改全局尺寸时充电胶囊也能热重算。
        final int defDpFp = sysInt(IslandCameraConfig.SETTING_WIDTH_DEFAULT,
                IslandCameraConfig.DEFAULT_WIDTH_DP);
        final int maxDpFp = sysInt(IslandCameraConfig.SETTING_WIDTH_MAX,
                IslandCameraConfig.MAX_WIDTH_DP);
        final String fp = "2|" + pct + "|" + fast + "|" + defDpFp + "|" + maxDpFp;
        if (mAnimating && !mClosing) {
            return;
        }
        if (fp.equals(mLastFingerprint) && mShown && !mClosing) {
            return;
        }
        cancelClosing();
        mLastFingerprint = fp;
        build();
        final boolean wasHidden = !mShown;
        final boolean modeChanged = mMode != 2;
        mMode = 2;
        mPkg = null;
        mTitle.setText(fast ? "快充中" : mContext.getString(R.string.island_charging));
        mRightText.setText(pct >= 0 ? pct + "%" : "⚡");
        mThumbIcon.setColorFilter(null);
        mThumbIcon.setForeground(null);
        mThumbIcon.setImageDrawable(chargingIcon());
        if (!mExpanded || modeChanged) {
            applyCollapsedParams();
        }
        attach(wasHidden);
    }

    /** 无事件：立即隐藏。 */
    /** 取消正在进行的收起动画（媒体恢复/重新显示时调用，避免动画结束误删）。 */
    private void cancelClosing() {
        if (mClosing) {
            mClosing = false;
            if (mAnim != null) {
                mAnim.cancel();
            }
            // Restore content in the same surface when the shade reverses.
            resetCameraMorph();
            mExpanded = false;
        }
    }

    public void hide() {
        mHandler.removeCallbacks(mLaunchFallback);
        mLaunching = false;
        mCollapseAfterAnimation = false;
        mClosing = false;
        if (mAnim != null) {
            mAnim.cancel();
        }
        if (mAnimY != null) {
            mAnimY.cancel();
        }
        mHandler.removeCallbacks(mAutoCollapse);
        mMode = 0;
        if (mSmsCodeText != null) mSmsCodeText.setText("");
        if (mSmsSource != null) mSmsSource.setText("");
        mLastFingerprint = null;
        if (mEq != null) {
            mEq.setPlaying(false);
        }
        removeInternal();
        mExpanded = false;
    }

    /** 无事件：缩进摄像头后隐藏（动画）。 */
    public void hideAnimated() {
        mHandler.removeCallbacks(mLaunchFallback);
        mLaunching = false;
        // Shade start/finish broadcasts, battery callbacks and polling can all
        // request a close. Keep the first close running instead of cancelling it.
        if (!mShown || mClosing) {
            return;
        }
        mHandler.removeCallbacks(mAutoCollapse);
        if (mAnimY != null) {
            mAnimY.cancel();
        }
        mMode = 0;
        if (mEq != null) {
            mEq.setPlaying(false);
        }
        mClosing = true;
        animateToCamera(320, () -> {
            if (mClosing) {
                mClosing = false;
                removeInternal();
            }
        });
    }

    private void removeInternal() {
        resetDismissView(); // 只复位视图变换，保留各岛隐藏态（验证码走完后媒体应恢复原状态）
        // 窗口移除时清掉次岛小球，避免下次 attach 残留旧小球。
        mOrbType = 0;
        if (mMediaOrb != null) mMediaOrb.setVisibility(View.GONE);
        if (mSmsOrb != null) mSmsOrb.setVisibility(View.GONE);
        if (mShown) {
            try {
                mWm.removeViewImmediate(mRoot);
            } catch (Throwable ignored) {
            }
            mShown = false;
            mWindowParams = null;
        }
        mExpanded = false;
        mLastFingerprint = null;
        if (mSmsCodeText != null) mSmsCodeText.setText("");
        if (mSmsSource != null) mSmsSource.setText("");
        resetCameraMorph();
    }

    private void attach(boolean animate) {
        if (!mShown) {
            try {
                if (animate) {
                    snapToCameraScale();
                }
                mWindowParams = lp(mExpanded); // 展开态重新挂载时要用展开几何
                // 软件渲染层开关（调参用）：debug.aura.island.sw=1 时整窗 CPU 绘制，
                // 绕开 Vulkan 每帧提交/同步开销。
                if (!mSwApplied) {
                    mSwApplied = true;
                    try {
                        if ("1".equals(SysProps.get(
                                "debug.aura.island.sw", ""))) {
                            mRoot.setLayerType(View.LAYER_TYPE_SOFTWARE, null);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                mWm.addView(mRoot, mWindowParams);
                mShown = true;
            } catch (Throwable t) {
                android.util.Log.w("AuraIsland", "addView failed", t);
            }
        }
        // 服务轮询每秒都会走到 attach：展开态不能被重置回收起态（否则卡片一闪而过）
        if (!mExpanded) {
            applyCollapsedParams();
        }
        if (animate) {
            // 首次出现：从摄像头中心生长（铰点=屏 48px - 窗口 y 12px = 18dp）
            mCard.setPivotX(cameraPivotX());
            mCard.setPivotY(cameraPivotY());
            animateScale(0.4f, 1f, 380, true, null);
        }
    }

    private void snapToCameraScale() {
        final LayoutParams cl = (LayoutParams) mCard.getLayoutParams();
        cl.width = Math.max(1, Math.round(mGeometry.holeWidth));
        cl.height = Math.max(1, Math.round(mGeometry.holeHeight));
        mCard.setPivotX(cl.width / 2f);
        mCard.setPivotY(0f);
        mCard.setScaleX(1f);
        mCard.setScaleY(1f);
        mCard.requestLayout();
        relayout(false);
    }
}
