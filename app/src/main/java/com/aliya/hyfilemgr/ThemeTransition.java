package com.aliya.hyfilemgr;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.LinearInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 主题切换的「Flutter 式」渐变过渡（对应 Flutter 的 AnimatedTheme / ThemeData.lerp）：
 * 主题变化需要 recreate 时先截下旧画面；新 Activity 首帧在其上叠一张全屏旧画面，
 * 200ms linear 淡出（Flutter AnimatedTheme 默认 200ms linear）→ 整屏颜色从旧主题平滑过渡到新主题。
 * 系统「减少动画」开启时直接切换（与 Flutter 的 reduce motion 处理一致）。
 */
public final class ThemeTransition {
    /** Flutter AnimatedTheme 默认时长 / 曲线（linear） */
    private static final long DURATION = 200L;

    private static Bitmap pending;

    private ThemeTransition() {}

    /** 主题切换前调用（recreate 之前）：把旧画面截下来。 */
    public static void capture(Activity act) {
        pending = null;
        if (act == null) return;
        try {
            if (!ValueAnimator.areAnimatorsEnabled()) return;
            View decor = act.getWindow().getDecorView();
            int w = decor.getWidth(), h = decor.getHeight();
            if (w <= 0 || h <= 0) return;
            Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            decor.draw(new Canvas(bmp));
            pending = bmp;
        } catch (Throwable t) {
            pending = null;
        }
    }

    /** 新 Activity onCreate 末尾调用：叠旧画面并淡出。 */
    public static void play(Activity act) {
        final Bitmap bmp = pending;
        pending = null;
        if (bmp == null || act == null) return;
        try {
            ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            final ImageView iv = new ImageView(act);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setAlpha(1f);
            decor.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            ValueAnimator a = ValueAnimator.ofFloat(1f, 0f);
            a.setDuration(DURATION);
            a.setInterpolator(new LinearInterpolator());
            a.addUpdateListener(an -> iv.setAlpha((float) an.getAnimatedValue()));
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator an) {
                    try { decor.removeView(iv); } catch (Throwable ignore) {}
                    try { bmp.recycle(); } catch (Throwable ignore) {}
                }
            });
            a.start();
        } catch (Throwable t) {
            pending = null;
        }
    }
}
