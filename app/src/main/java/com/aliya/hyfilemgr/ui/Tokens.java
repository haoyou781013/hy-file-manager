package com.aliya.hyfilemgr.ui;

/**
 * 设计 token：间距、圆角、字号、动画时长。
 *
 * <p>此前这些值散落在 18k 行的模块里（同一类圆角出现过 10/12/14/16 四种），
 * 改一处风格要翻半个文件。新代码应从这里取值；旧代码按增量逐步迁移，
 * 不做一次性批量替换（改动面太大、回归风险高）。</p>
 */
public final class Tokens {

    private Tokens() {}

    // ── 间距（dp）──
    public static final int SPACE_XS = 4;
    public static final int SPACE_S = 8;
    public static final int SPACE_M = 12;
    public static final int SPACE_L = 16;
    public static final int SPACE_XL = 24;

    // ── 圆角（dp）──
    public static final int RADIUS_S = 10;
    public static final int RADIUS_M = 14;
    public static final int RADIUS_L = 16;
    public static final int RADIUS_XL = 24;

    // ── 字号（sp）──
    public static final int TEXT_CAPTION = 11;
    public static final int TEXT_SUB = 12;
    public static final int TEXT_BODY = 13;
    public static final int TEXT_TITLE = 15;
    public static final int TEXT_HEAD = 20;

    // ── 动画时长（ms，未折算系统缩放；用 Motion.scaled 折算）──
    /** 快速反馈：淡出、按压回弹 */
    public static final int MOTION_QUICK = 90;
    /** 标准过渡：列表增删、位移 */
    public static final int MOTION_STANDARD = 110;
    /** 强调过渡：页面切换、面板展开 */
    public static final int MOTION_EMPHASIS = 200;
    /** 内容变化（较小，避免闪烁） */
    public static final int MOTION_CONTENT = 80;
}
