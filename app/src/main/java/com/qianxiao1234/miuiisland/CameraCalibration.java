/* SPDX-License-Identifier: Apache-2.0 */
package com.qianxiao1234.miuiisland;

import org.json.JSONObject;

/**
 * EnergyRing 电量指示环配置解析。
 *
 * 用户真机（红米 K40 / M2012K11AC）曾使用 EnergyRing 在物理摄像头周围画彩圈，
 * 其配置记录的位置比系统 DisplayCutout 更准：MIUI 报的 cutout 中心 (540,40)
 * 偏上约 15px，实际孔中心约 (540,55)。
 *
 * 坐标定义来自 EnergyRing 源码 cn.vove7.energy_ring.util.Config：
 *   posX = posxf / 2000 * screenWidth     // 悬浮窗左上角
 *   posY = posyf / 2000 * screenHeight
 *   size = sizef * screenWidth            // 环直径(px)
 *   环中心 = (posX + size/2, posY + size/2)
 *
 * 配置可通过系统属性 debug.aura.island.hole.config 实时替换(JSON 原文)，
 * 便于换机/微调而不必重新编译。
 */
public final class CameraCalibration {
    /** 用户 K40 真机 EnergyRing 配置（仅用于坐标的三项，其余字段忽略）。 */
    public static final String K40_JSON =
            "{\"posxf\":946,\"posyf\":21,\"sizef\":0.05462963}";

    public static final String PROP = "debug.aura.island.hole.config";

    /** 真机实测孔位（红米 K40，屏幕 1080x2400）：中心 (540,52)、彩圈半径 28px（用户最终微调）。 */
    public static final float MEASURED_X = 540f;
    public static final float MEASURED_Y = 52f;
    public static final float MEASURED_R = 28f;

    public static final class Hole {
        /** 孔(彩圈)中心，屏幕像素坐标。 */
        public final float cx, cy;
        /** 彩圈直径(px)，用作摄像头避让区高度参考。 */
        public final float diameter;
        Hole(float cx, float cy, float diameter) {
            this.cx = cx; this.cy = cy; this.diameter = diameter;
        }
        @Override public String toString() {
            return "Hole(" + Math.round(cx) + "," + Math.round(cy)
                    + ") d=" + Math.round(diameter);
        }
    }

    private CameraCalibration() {}

    /** 解析 EnergyRing 配置；失败时返回 null。 */
    public static Hole parse(String json, int sw, int sh) {
        if (json == null || json.length() == 0 || sw < 1 || sh < 1) return null;
        try {
            JSONObject o = new JSONObject(json);
            float posXf = (float) o.optDouble("posxf", Double.NaN);
            float posYf = (float) o.optDouble("posyf", Double.NaN);
            float sizef = (float) o.optDouble("sizef", Double.NaN);
            if (!Float.isFinite(posXf) || !Float.isFinite(posYf) || !Float.isFinite(sizef)) {
                return null;
            }
            float left = posXf / 2000f * sw;
            float top = posYf / 2000f * sh;
            float size = sizef * sw;
            if (size <= 0) return null;
            return new Hole(left + size / 2f, top + size / 2f, size);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 默认：用户 K40 配置。 */
    public static Hole k40(int sw, int sh) {
        Hole h = parse(K40_JSON, sw, sh);
        return h != null ? h : new Hole(sw / 2f, 24f, 48f);
    }

    /** 优先使用运行时属性指定的配置，否则用 K40 默认值。 */
    public static Hole resolve(String runtimeJson, int sw, int sh) {
        Hole h = parse(runtimeJson, sw, sh);
        return h != null ? h : k40(sw, sh);
    }
}
