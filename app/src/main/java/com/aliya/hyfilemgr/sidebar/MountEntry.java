package com.aliya.hyfilemgr.sidebar;

/**
 * 侧边栏「本地」分组里的一行：根目录 / 内部存储 / 回收站 / SAF 授权目录。
 *
 * <p>从 {@code FileManagerModule} 的内嵌类搬出：渲染（buildMountRow）、
 * 拖拽排序（enableDragSort）与数据来源（SafMounts）都要用它，
 * 不先成为独立类型，这几块就各自绑死在模块里。</p>
 */
public final class MountEntry {

    /** "root" / "storage" / "trash://" / SAF 的 content:// uri */
    public final String id;

    public final String title;

    /** 副标题：存储占用，或授权目录的可读路径 */
    public final String subtitle;

    public final int iconRes;

    /** 仅 SAF 授权项可左滑删除 */
    public final boolean deletable;

    /** 能映射到真实路径，可直接切窗格进入 */
    public final boolean enterable;

    /** 真实路径；不可进入时走 id（uri） */
    public final String target;

    public MountEntry(String id, String title, String subtitle, int iconRes,
                      boolean deletable, boolean enterable, String target) {
        this.id = id;
        this.title = title;
        this.subtitle = subtitle;
        this.iconRes = iconRes;
        this.deletable = deletable;
        this.enterable = enterable;
        this.target = target;
    }
}
