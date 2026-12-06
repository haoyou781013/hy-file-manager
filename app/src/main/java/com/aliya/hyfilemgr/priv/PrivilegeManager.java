package com.aliya.hyfilemgr.priv;

import java.util.ArrayList;
import java.util.List;

/**
 * 提权通道的注册与选择。
 *
 * <p>优先级：Root &gt; 外部 Shizuku &gt; 内部 ADB。<br>
 * 依据是<b>权限完整度</b>而不是速度 —— Root 是 UID 0，能读任何路径；
 * Shizuku 若以 root 启动同样是 0，但若以 adb 启动只有 UID 2000；
 * 内部 ADB 恒为 2000，受限于 adb 的权限清单。</p>
 *
 * <p>同一时刻只保留一条「当前通道」，避免一个读 root、一个读 adb 造成
 * 结果不一致（比如同一个目录两边看到的条目不同）。</p>
 */
public final class PrivilegeManager {

    private PrivilegeManager() {}

    /** 按优先级返回所有已注册通道；未启用的实现返回 null 时会被跳过 */
    public static List<Privilege> all() {
        List<Privilege> list = new ArrayList<>(3);
        list.add(new RootPrivilege());
        // 后续接入：
        //   list.add(new ShizukuPrivilege());
        //   list.add(new AdbPrivilege());
        return list;
    }

    /**
     * 当前应使用的通道；一条都不可用返回 null。
     *
     * <p>会在主线程被调用（设置页渲染），因此各实现的 {@code isAvailable}
     * 必须自带缓存。</p>
     */
    public static Privilege active() {
        for (Privilege p : all()) {
            if (p != null && p.isAvailable()) return p;
        }
        return null;
    }

    /** 当前通道名，用于界面显示；无可用通道返回「无」 */
    public static String activeLabel() {
        Privilege p = active();
        return p == null ? "无" : p.label();
    }
}
