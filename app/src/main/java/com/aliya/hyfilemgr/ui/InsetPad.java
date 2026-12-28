package com.aliya.hyfilemgr.ui;

/**
 * 系统栏（状态栏 / 导航栏）inset 与基础内边距的叠加计算。
 *
 * <p><b>为什么单独抽出来</b>：{@code MainActivity} 调了
 * {@code setDecorFitsSystemWindows(false)}（内容延伸到状态栏、导航栏后面），
 * 系统不再替内容让位，必须自己把 {@code systemBars} 的四个边的 inset 加到
 * 页面容器上。此前只加了顶部状态栏高度，底部 / 左右一点没加 —— 屏幕下方
 * 有固定导航栏（三键或手势条）时，设置页底部最后几项会被系统导航栏盖住。
 * 这段是纯整数运算，抽成静态函数便于单测（不依赖 Android 框架）。</p>
 *
 * <p>规则：最终内边距 = 基础内边距 + inset，负的 inset 按 0 处理
 * （个别 ROM 会给出负数）。</p>
 */
public final class InsetPad {

    private InsetPad() {}

    /**
     * @param baseL 基础左内边距（px）
     * @param baseT 基础上内边距（px）
     * @param baseR 基础右内边距（px）
     * @param baseB 基础下内边距（px）
     * @param top    系统栏顶部 inset（px，状态栏）
     * @param bottom 系统栏底部 inset（px，导航栏 / 手势条）
     * @param left   系统栏左侧 inset（px，横屏时的侧边导航栏）
     * @param right  系统栏右侧 inset（px，横屏时的侧边导航栏）
     * @return 长度 4 的数组：{left, top, right, bottom}
     */
    public static int[] add(int baseL, int baseT, int baseR, int baseB,
                            int top, int bottom, int left, int right) {
        return new int[]{
                baseL + nonNeg(left),
                baseT + nonNeg(top),
                baseR + nonNeg(right),
                baseB + nonNeg(bottom),
        };
    }

    /** 四边同一基础值的便捷版 */
    public static int[] addToAll(int base, int top, int bottom, int left, int right) {
        return add(base, base, base, base, top, bottom, left, right);
    }

    /**
     * 该组内边距是否与目标不同（幂等判断：insets 多次分派时不重复
     * {@code setPadding}，避免反复 requestLayout）。
     */
    public static boolean differs(int curL, int curT, int curR, int curB, int[] want) {
        return curL != want[0] || curT != want[1] || curR != want[2] || curB != want[3];
    }

    private static int nonNeg(int v) {
        return v > 0 ? v : 0;
    }
}
