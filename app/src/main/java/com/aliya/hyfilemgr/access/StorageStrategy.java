package com.aliya.hyfilemgr.access;

import android.content.Context;
import android.os.Environment;
import android.os.storage.StorageManager;
import android.os.storage.StorageVolume;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * StorageManager 卷枚举策略——/storage（711 无 r）无权限时的虚拟数据源。
 *
 * <p><b>机制（真机实测 2026-08-16）</b>：/storage 真实权限 711（other 无 r），
 * listFiles() 失败；但 {@link StorageManager#getStorageVolumes()} 系统服务可无感
 * 返回所有存储卷：卷条目（如 BA73-022B，副文本=卷标签）与 emulated 目录。
 * MT 管理器把卷条目当"文件"（假权限串 -rw-rw----，点击弹打开方式）；本实现
 * 更友好：卷条目标记为 VIRTUAL_FILE（不可进入），emulated 虚拟补全 0 主用户卷。</p>
 */
public final class StorageStrategy {

    public static final String STORAGE_DIR = "/storage";

    private StorageStrategy() {}

    /** /storage 卷枚举 */
    public static AccessResult listVolumes(Context ctx) {
        List<FileEntry> out = new ArrayList<>();
        try {
            StorageManager sm = ctx.getSystemService(StorageManager.class);
            // getStorageVolumes() 需 API 24；StorageVolume#getDescription /
            // #isPrimary 也需要 24。低版本直接跳过这段，靠下面的兜底
            // 补上主卷 emulated —— 否则会抛 NoSuchMethodError 被 catch 吞掉，
            // 表现为「存储列表什么都没有」（静默丢功能，比崩溃更难查）。
            if (sm != null && android.os.Build.VERSION.SDK_INT >= 24) {
                for (StorageVolume vol : sm.getStorageVolumes()) {
                    File dir = android.os.Build.VERSION.SDK_INT >= 30
                            ? vol.getDirectory() : null;
                    String label = vol.getDescription(ctx);
                    if (dir == null) continue;
                    String p = dir.getAbsolutePath();
                    // /storage/emulated/0 归属 emulated 卷 → 补 emulated 虚拟目录；
                    // 其他独立卷（UUID 路径）→ 虚拟文件（不可进入，与 MT 一致）
                    if (p.startsWith(STORAGE_DIR + "/emulated/")) {
                        if (!contains(out, "emulated")) {
                            out.add(FileEntry.virtualDir(STORAGE_DIR + "/emulated",
                                    vol.isPrimary() ? "主存储" : label));
                        }
                    } else if (p.startsWith(STORAGE_DIR + "/")) {
                        String name = p.substring(STORAGE_DIR.length() + 1);
                        if (!contains(out, name)) {
                            out.add(FileEntry.virtualFile(STORAGE_DIR + "/" + name, label));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // API 24–29 没有 StorageVolume.getDirectory()：上面的循环会全部 continue，
        // 外置 SD 卡卷永远列不出来（死代码）。用 getExternalFilesDirs 反推卷根兜底：
        // /storage/XXXX-XXXX/Android/data/<pkg>/files → /storage/XXXX-XXXX
        if (android.os.Build.VERSION.SDK_INT < 30) {
            try {
                File[] dirs = ctx.getExternalFilesDirs(null);
                if (dirs != null) {
                    for (File f : dirs) {
                        if (f == null) continue;
                        String p = f.getAbsolutePath();
                        int i = p.indexOf("/Android/data/");
                        if (i <= 0) continue;
                        String root = p.substring(0, i);
                        if (!root.startsWith(STORAGE_DIR + "/")) continue;
                        String name = root.substring(STORAGE_DIR.length() + 1);
                        if (name.startsWith("emulated")) continue;
                        if (!contains(out, name)) {
                            out.add(FileEntry.virtualFile(root, "外置存储"));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 兜底：主卷 emulated 永远可见（几乎所有设备存在）
        if (!contains(out, "emulated")) {
            out.add(FileEntry.virtualDir(STORAGE_DIR + "/emulated", "主存储"));
        }
        return AccessResult.ok(out, "StorageManager");
    }

    /** /storage/emulated 虚拟补全：0 = 主用户卷（MANAGE 下真实可读） */
    public static AccessResult listEmulated(Context ctx) {
        List<FileEntry> out = new ArrayList<>();
        // 主用户卷 0（Android 多用户：0/999…；仅列出存在的主卷）
        File primary = Environment.getExternalStorageDirectory();
        if (primary != null && primary.getAbsolutePath().startsWith(STORAGE_DIR + "/emulated/")) {
            String name = primary.getAbsolutePath()
                    .substring(primary.getAbsolutePath().lastIndexOf('/') + 1);
            out.add(FileEntry.virtualDir(STORAGE_DIR + "/emulated/" + name, "主存储"));
        }
        return AccessResult.ok(out, "StorageManager");
    }

    private static boolean contains(List<FileEntry> list, String name) {
        for (FileEntry e : list) {
            if (e.name.equals(name)) return true;
        }
        return false;
    }
}