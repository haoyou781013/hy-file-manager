package com.aliya.hyfilemgr.ui;

import android.content.Context;
import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

/**
 * 动画时长按系统「动画缩放」折算，并统一判断「用户是否关闭了动画」。
 *
 * <p>平台没有 {@code isReduceMotionEnabled()}（那是 Compose 的 API），
 * 只有三个 Global 缩放值：窗口 / 过渡 / 时长。任一组为 0 即视为
 * 用户要求无动画（无障碍「移除动画」会把这些置 0）。</p>
 */
public final class Motion {

    private Motion() {}

    /** 系统动画缩放；0 表示用户关闭动画 */
    public static float scale(Context ctx) {
        float s = 1f;
        try {
            s = android.provider.Settings.Global.getFloat(ctx.getContentResolver(),
                    android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f);
        } catch (Throwable ignored) {
        }
        try {
            float win = android.provider.Settings.Global.getFloat(ctx.getContentResolver(),
                    android.provider.Settings.Global.WINDOW_ANIMATION_SCALE, 1f);
            float trans = android.provider.Settings.Global.getFloat(ctx.getContentResolver(),
                    android.provider.Settings.Global.TRANSITION_ANIMATION_SCALE, 1f);
            if (win <= 0f && trans <= 0f) s = 0f;
        } catch (Throwable ignored) {
        }
        return s;
    }

    /** 按已缓存的缩放值折算时长；0 缩放直接返回 0（调用方应视作无动画） */
    public static long scaled(long ms, float scale) {
        if (scale <= 0f) return 0L;
        return (long) (ms * scale);
    }

    // ══════════════════ Material 3 motion tokens ══════════════════
    //
    // 取值对齐 androidx.compose.material3.tokens.MotionTokens（AndroidX 源码）：
    //   DurationShort1..4   = 50 / 100 / 150 / 200
    //   DurationMedium1..4  = 250 / 300 / 350 / 400
    //   DurationLong1..4    = 450 / 500 / 550 / 600
    //   EasingEmphasized            = CubicBezier(0.2, 0, 0, 1)
    //   EasingEmphasizedDecelerate  = CubicBezier(0.05, 0.7, 0.1, 1)
    //   EasingEmphasizedAccelerate  = CubicBezier(0.3, 0, 0.8, 0.15)
    //   EasingLegacy(standard)      = CubicBezier(0.4, 0, 0.2, 1)
    //
    // 旧代码散写 "FastOutSlowInInterpolator"（= Legacy standard）与五花八门的
    // 固定时长，彼此不同步 → 观感“硬”。新代码统一从这里取值。

    /** 短促反馈（按压回弹、淡出快收尾） */
    public static final int DURATION_SHORT_1 = 50;
    public static final int DURATION_SHORT_2 = 100;
    public static final int DURATION_SHORT_3 = 150;
    public static final int DURATION_SHORT_4 = 200;

    /** 常规过渡（页面切换、栏进出场） */
    public static final int DURATION_MEDIUM_1 = 250;
    public static final int DURATION_MEDIUM_2 = 300;
    public static final int DURATION_MEDIUM_3 = 350;
    public static final int DURATION_MEDIUM_4 = 400;

    // ── 曲线（惰性建，PathInterpolator 构造不便宜）──

    private static Interpolator emphasized;
    private static Interpolator emphasizedDecelerate;
    private static Interpolator emphasizedAccelerate;
    private static Interpolator legacyStandard;

    /** M3 主角曲线：通用、两边都收得住（0.2, 0, 0, 1） */
    public static Interpolator emphasized() {
        if (emphasized == null) emphasized = new PathInterpolator(0.2f, 0f, 0f, 1f);
        return emphasized;
    }

    /** 入场专用：起步快、收尾缓（0.05, 0.7, 0.1, 1） */
    public static Interpolator emphasizedDecelerate() {
        if (emphasizedDecelerate == null)
            emphasizedDecelerate = new PathInterpolator(0.05f, 0.7f, 0.1f, 1f);
        return emphasizedDecelerate;
    }

    /** 退场专用：慢慢起步、快速离场（0.3, 0, 0.8, 0.15） */
    public static Interpolator emphasizedAccelerate() {
        if (emphasizedAccelerate == null)
            emphasizedAccelerate = new PathInterpolator(0.3f, 0f, 0.8f, 0.15f);
        return emphasizedAccelerate;
    }

    /** 旧版标准曲线（0.4, 0, 0.2, 1）= FastOutSlowInInterpolator */
    public static Interpolator legacyStandard() {
        if (legacyStandard == null) legacyStandard = new PathInterpolator(0.4f, 0f, 0.2f, 1f);
        return legacyStandard;
    }
}
