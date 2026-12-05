package com.qianxiao1234.miuiisland.module;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;

/** 调试用彩色圈：标出系统认定的挖孔中心，用于肉眼核对物理摄像头位置。 */
public final class DebugRing {
    private final Context ctx;
    private final WindowManager wm;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private View view;
    private WindowManager.LayoutParams lp;
    private int cx = -1, cy = -1, radius = -1;

    public DebugRing(Context ctx) {
        this.ctx = ctx;
        this.wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
    }

    public void update(final int x, final int y, final int r) {
        if (view != null && x == cx && y == cy && r == radius) return;
        cx = x; cy = y; radius = r;
        final int size = 2 * radius + 12;
        if (view == null) {
            view = new View(ctx) {
                @Override protected void onDraw(Canvas c) {
                    final float mx = getWidth() / 2f, my = getHeight() / 2f;
                    paint.setStyle(Paint.Style.STROKE);
                    paint.setStrokeWidth(4f);
                    paint.setColor(Color.RED);
                    c.drawCircle(mx, my, radius - 2, paint);
                    paint.setColor(Color.GREEN);
                    c.drawLine(mx - 14, my, mx + 14, my, paint);
                    c.drawLine(mx, my - 14, mx, my + 14, paint);
                }
            };
            lp = new WindowManager.LayoutParams(size, size, 2039,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                            | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                            | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    PixelFormat.TRANSLUCENT);
            lp.gravity = Gravity.TOP | Gravity.LEFT;
            lp.x = x - size / 2;
            lp.y = y - size / 2;
            try { wm.addView(view, lp); } catch (Throwable t) { view = null; }
        } else {
            lp.width = size; lp.height = size;
            lp.x = x - size / 2; lp.y = y - size / 2;
            try { wm.updateViewLayout(view, lp); } catch (Throwable ignored) { }
            view.invalidate();
        }
    }

    public void hide() {
        if (view == null) return;
        try { wm.removeView(view); } catch (Throwable ignored) { }
        view = null;
    }
}
