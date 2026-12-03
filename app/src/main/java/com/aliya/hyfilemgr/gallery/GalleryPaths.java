package com.aliya.hyfilemgr.gallery;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;
import android.text.TextUtils;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 相册扫描路径的数据层。
 *
 * <p><b>为什么抽出来</b>：这块逻辑原本在 FileManagerModule（18,000 行）里，
 * 与画质设置、UI 构建混在一起。路径管理是纯数据操作（增删改排序），
 * 不需要 Context 之外的任何东西，抽出来既能单独测试，也让设置页变薄。</p>
 *
 * <p><b>存储格式</b>：用换行分隔的字符串存进 SharedPreferences。
 * 不用 JSON 的原因 —— 路径里可能有引号、反斜杠，JSON 转义反而麻烦；
 * 换行分隔的约束是「路径不能含换行」，这在 Android 上天然成立。</p>
 */
public class GalleryPaths {

    private static final String PREFS = "hyvq_filemgr";
    private static final String KEY_PATHS = "gallery_scan_paths";
    private static final String KEY_DEPTH = "gallery_scan_depth";

    /** 默认扫描深度：只扫根目录一层（不含子目录） */
    public static final int DEFAULT_DEPTH = 1;
    /** 最大深度。再深在手机上扫描会明显变慢，且容易撞到权限边界 */
    public static final int MAX_DEPTH = 3;

    private GalleryPaths() {}

    // ══════════════════════════════════════════════════════
    //  默认路径
    // ══════════════════════════════════════════════════════

    /**
     * 系统默认的相册常见位置。
     *
     * <p>只返回**当前实际存在**的目录 —— 有些设备没有 Pictures/Screenshots，
     * 列出来只会让用户困惑「为什么点了没图」。</p>
     */
    public static List<String> systemDefaults() {
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        String[] candidates = {
                root + "/DCIM/Camera",
                root + "/DCIM",
                root + "/Pictures",
                root + "/Pictures/Screenshots",
                root + "/Download",
                root + "/WeiXin",          // 微信保存的图
                root + "/Tencent/MicroMsg/WeiXin",
                root + "/Screenshots"
        };
        List<String> out = new ArrayList<>();
        for (String p : candidates) {
            if (new File(p).isDirectory()) out.add(p);
        }
        return out;
    }

    /**
     * 快捷添加入口：给用户展示的候选路径。
     *
     * <p>与 {@link #systemDefaults()} 的区别：这里返回**全部候选**（含不存在的），
     * 由调用方标注存在性。用户可能想提前加一个暂时没图的目录
     * （比如刚清空过 DCIM），不该因为「现在不存在」就藏起来不给加。</p>
     */
    public static List<String[]> quickCandidates(Context ctx) {
        String root = Environment.getExternalStorageDirectory().getAbsolutePath();
        List<String[]> out = new ArrayList<>();
        out.add(new String[]{"相机", root + "/DCIM/Camera"});
        out.add(new String[]{"DCIM", root + "/DCIM"});
        out.add(new String[]{"图片", root + "/Pictures"});
        out.add(new String[]{"截图", root + "/Pictures/Screenshots"});
        out.add(new String[]{"下载", root + "/Download"});
        out.add(new String[]{"微信", root + "/WeiXin"});
        out.add(new String[]{"屏幕录制", root + "/Screenrecorder"});
        out.add(new String[]{"全部存储", root});
        return out;
    }

    // ══════════════════════════════════════════════════════
    //  读写
    // ══════════════════════════════════════════════════════

    /**
     * 读扫描路径。
     *
     * <p><b>与旧实现的区别</b>：旧版在「读到空字符串」时会自动填入系统默认值
     * 并落盘。问题是用户主动删光所有路径后，下次读又冒出默认值 —— 删不掉。
     * 现在区分两种「空」：</p>
     * <ul>
     *   <li>键不存在（首次启动）→ 填默认值</li>
     *   <li>键存在但为空（用户删光了）→ 尊重用户，返回空列表</li>
     * </ul>
     */
    public static List<String> load(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        if (!sp.contains(KEY_PATHS)) {
            List<String> defaults = systemDefaults();
            // 只在确实扫到目录时才落盘。
            //
            // systemDefaults() 在所有候选目录都不存在时返回空（新装、
            // 受限存储、或首次启动时外存还没挂载）。无条件 save 会把 ""
            // 写死，下次启动就走「用户删光了」分支返回空 —— 首次启动的
            // 失败兜底被永久固化成用户决策，相册功能静默失效。
            if (!defaults.isEmpty()) save(ctx, defaults);
            return defaults;
        }
        List<String> out = new ArrayList<>();
        String raw = sp.getString(KEY_PATHS, "");
        if (raw != null && !raw.isEmpty()) {
            for (String p : raw.split("\n")) {
                String t = p.trim();
                if (!t.isEmpty()) out.add(t);
            }
        }
        return out;
    }

    public static void save(Context ctx, List<String> paths) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        if (paths == null || paths.isEmpty()) {
            // 存空串而非 remove：让「用户删光了」与「从未设置过」可区分
            e.putString(KEY_PATHS, "");
        } else {
            e.putString(KEY_PATHS, TextUtils.join("\n", paths));
        }
        e.apply();
    }

    /**
     * 添加路径。
     *
     * @return 添加后的完整列表；路径非法或已存在时返回原列表（不重复添加）
     */
    public static List<String> add(Context ctx, String path) {
        List<String> cur = load(ctx);
        String normalized = normalize(path);
        if (normalized == null || cur.contains(normalized)) return cur;
        cur.add(normalized);
        save(ctx, cur);
        return cur;
    }

    /** 删除路径；返回删除后的列表 */
    public static List<String> remove(Context ctx, String path) {
        List<String> cur = load(ctx);
        cur.remove(path);
        save(ctx, cur);
        return cur;
    }

    /** 恢复系统默认（覆盖当前列表） */
    public static List<String> resetToDefaults(Context ctx) {
        List<String> defaults = systemDefaults();
        save(ctx, defaults);
        return defaults;
    }

    /**
     * 规范化路径。
     *
     * <p>去掉尾部斜杠、折叠重复斜杠；拒绝空串与相对路径。</p>
     *
     * @return 规范化后的绝对路径；非法返回 null
     */
    public static String normalize(String path) {
        if (path == null) return null;
        String p = path.trim();
        if (p.isEmpty() || !p.startsWith("/")) return null;
        // 存储层用换行分隔多路径，含换行的路径会被拆成两条并静默养脏数据。
        // 文件系统路径本来就不可能含换行，这里拦的是从剪贴板/外部传进来的字符串。
        if (p.indexOf('\n') >= 0 || p.indexOf('\r') >= 0) return null;
        // 折叠重复斜杠（"//a///b" → "/a/b"）
        p = p.replaceAll("/{2,}", "/");
        // 去尾部斜杠，但保留根 "/"
        while (p.length() > 1 && p.endsWith("/")) {
            p = p.substring(0, p.length() - 1);
        }
        return p;
    }

    /** 路径是否可用（存在且是目录）。用于在列表里标注状态，不阻止添加。 */
    public static boolean isAvailable(String path) {
        try {
            return new File(path).isDirectory();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 显示名：优先取最后一段，根目录显示「内部存储」。
     *
     * <p><b>根路径作为参数传入而不是内部取</b>：{@code Environment.getExternalStorageDirectory()}
     * 在纯 JVM 单测里没被 mock，直接调用会抛 "not mocked"。
     * 传入后这个方法可以脱离 Android 测试，覆盖更充分。</p>
     *
     * @param root 外部存储根路径；传 null 表示不特殊处理根目录
     */
    public static String displayName(String root, String path) {
        if (path == null) return "";
        if (root != null && !root.isEmpty()) {
            if (path.equals(root)) return "内部存储";
            if (path.startsWith(root + "/")) {
                return path.substring(root.length() + 1);
            }
        }
        String name = new File(path).getName();
        return name.isEmpty() ? path : name;
    }

    /** 便利重载：内部取外部存储根路径。需要 Context。 */
    public static String displayName(Context ctx, String path) {
        String root;
        try {
            root = Environment.getExternalStorageDirectory().getAbsolutePath();
        } catch (Throwable t) {
            root = null;
        }
        return displayName(root, path);
    }

    // ══════════════════════════════════════════════════════
    //  扫描深度
    // ══════════════════════════════════════════════════════

    /** 读扫描深度（1 = 只扫根目录下的图片，2 = 含一层子目录…） */
    public static int loadDepth(Context ctx) {
        int d = prefs(ctx).getInt(KEY_DEPTH, DEFAULT_DEPTH);
        return Math.max(1, Math.min(MAX_DEPTH, d));
    }

    public static void saveDepth(Context ctx, int depth) {
        int d = Math.max(1, Math.min(MAX_DEPTH, depth));
        prefs(ctx).edit().putInt(KEY_DEPTH, d).apply();
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
