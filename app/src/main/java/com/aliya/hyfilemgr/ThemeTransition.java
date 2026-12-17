package com.aliya.hyfilemgr;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.ImageView;

/**
 * 主题切换过渡：Material **Shared Axis Z**（深度轴）——
 * 旧画面：alpha 1→0 + scale 1→0.92；新界面：alpha 0→1 + scale 1.08→1，
 * 250ms Material standard easing（PathInterpolator 0.4,0,0.2,1）；
 * 系统「减少动画」开启时直接切换。
 * 对应 Material 3 官方「Shared axis Z」页面/主题过渡规范。
 */
public final class ThemeTransition {
    private static final long DURATION = 250L;
    /** 深度缩放系数：Shared axis Z（Material 规范：退出 1→0.92，进入 1.08→1） */
    private static final float SCALE_DELTA = 0.08f;

    private static Bitmap pending;

    private ThemeTransition() {}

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

    public static void play(Activity act) {
        final Bitmap bmp = pending;
        pending = null;
        if (bmp == null || act == null) return;
        try {
            final ViewGroup decor = (ViewGroup) act.getWindow().getDecorView();
            final View content = act.findViewById(android.R.id.content);
            final ImageView iv = new ImageView(act);
            iv.setImageBitmap(bmp);
            iv.setScaleType(ImageView.ScaleType.FIT_XY);
            iv.setAlpha(1f);
            decor.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            if (content != null) {
                content.setScaleX(1f + SCALE_DELTA);
                content.setScaleY(1f + SCALE_DELTA);
                content.setAlpha(0f);
            }
            ValueAnimator a = ValueAnimator.ofFloat(0f, 1f);
            a.setDuration(DURATION);
            try {
                a.setInterpolator(new PathInterpolator(0.4f, 0f, 0.2f, 1f));
            } catch (Throwable ignore) {}
            a.addUpdateListener(an -> {
                float f = (float) an.getAnimatedValue();
                float inv = 1f - f;
                if (content != null) {
                    float s = 1f + SCALE_DELTA * inv;
                    content.setScaleX(s);
                    content.setScaleY(s);
                    content.setAlpha(f);
                }
                float so = 1f - SCALE_DELTA * f;
                iv.setScaleX(so);
                iv.setScaleY(so);
                iv.setAlpha(inv);
            });
            a.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator an) {
                    if (content != null) {
                        content.setScaleX(1f);
                        content.setScaleY(1f);
                        content.setAlpha(1f);
                    }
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
