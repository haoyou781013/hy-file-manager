package com.aliya.hyfilemgr.ui;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link InsetPad} 的单元测试。
 *
 * <p>背景：{@code setDecorFitsSystemWindows(false)} 后系统不再替内容避让系统栏，
 * 底部导航栏高度必须自己加到 body 内边距上——加漏了就是「屏幕下方有固定
 * 导航栏时遮挡设置项」。</p>
 */
public class InsetPadTest {

    @Test
    public void add_addsInsetsOnTopOfBase() {
        // 基础 8/4/8/4 + 状态栏 141 + 导航栏 96
        assertArrayEquals(new int[]{8, 4 + 141, 8, 4 + 96},
                InsetPad.add(8, 4, 8, 4, 141, 96, 0, 0));
    }

    @Test
    public void add_landscapeSideNavBars() {
        // 横屏：导航栏在侧边（left 或 right）
        assertArrayEquals(new int[]{8 + 96, 4 + 60, 8, 4},
                InsetPad.add(8, 4, 8, 4, 60, 0, 96, 0));
        assertArrayEquals(new int[]{8, 4 + 60, 8 + 96, 4},
                InsetPad.add(8, 4, 8, 4, 60, 0, 0, 96));
    }

    @Test
    public void add_zeroInsetsKeepBase() {
        assertArrayEquals(new int[]{8, 4, 8, 4},
                InsetPad.add(8, 4, 8, 4, 0, 0, 0, 0));
    }

    @Test
    public void add_negativeInsetsClampedToZero() {
        // 个别 ROM 会给负 inset，不能把内边距减成负数
        assertArrayEquals(new int[]{8, 4, 8, 4},
                InsetPad.add(8, 4, 8, 4, -10, -5, -3, -1));
    }

    @Test
    public void addToAll_usesSameBaseForAllSides() {
        assertArrayEquals(new int[]{14 + 0, 14 + 47, 14 + 0, 14 + 96},
                InsetPad.addToAll(14, 47, 96, 0, 0));
    }

    @Test
    public void differs_detectsChangeAndSame() {
        int[] want = new int[]{8, 145, 8, 100};
        assertFalse(InsetPad.differs(8, 145, 8, 100, want));
        assertTrue(InsetPad.differs(8, 145, 8, 4, want));   // 底部没加导航栏
        assertTrue(InsetPad.differs(8, 28, 8, 100, want));  // 顶部只用了资源值 24dp
        assertTrue(InsetPad.differs(0, 145, 8, 100, want));
        assertTrue(InsetPad.differs(8, 145, 0, 100, want));
    }
}
