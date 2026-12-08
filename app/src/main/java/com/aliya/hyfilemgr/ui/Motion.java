package com.aliya.hyfilemgr.ui;

import android.content.Context;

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
}
