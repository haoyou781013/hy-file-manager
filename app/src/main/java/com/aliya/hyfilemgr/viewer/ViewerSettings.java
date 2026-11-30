package com.aliya.hyfilemgr.viewer;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * 图片查看器的设置项。
 *
 * <p><b>为什么单独成类</b>：此前画质只有一个布尔 {@code hdMode}，
 * 而它的两个档位（RGB_565 / ARGB_8888）采样规则几乎相同 ——
 * 「高清」名不副实，用户看不出区别。</p>
 *
 * <p>现在拆成两个独立的画质选择：</p>
 * <ul>
 *   <li><b>查看画质</b>：当前正在看的那张。默认原图，放大不糊。</li>
 *   <li><b>预加载画质</b>：左右相邻的图。默认高清，翻页秒切且省内存。</li>
 * </ul>
 *
 * <p>两者分开是因为内存压力完全不同：当前页只有 1 张，邻页有 2 张。
 * 全用原图的话，48MP 照片三张就要 576MB。</p>
 */
public final class ViewerSettings {

    private static final String PREFS = "hyvq_filemgr";

    // ── 键名（加 imgviewer_ 前缀，避免与其它设置冲突）──
    private static final String K_VIEW_QUALITY = "imgviewer_view_quality";
    private static final String K_PRELOAD_QUALITY = "imgviewer_preload_quality";
    private static final String K_PRELOAD_ENABLED = "imgviewer_preload_enabled";
    private static final String K_MEMORY_LIMIT_MB = "imgviewer_memory_limit_mb";
    private static final String K_LOG_LEVEL = "imgviewer_log_level";

    // ── 默认值 ──
    public static final Quality DEFAULT_VIEW_QUALITY = Quality.ORIGINAL;
    public static final Quality DEFAULT_PRELOAD_QUALITY = Quality.HIGH;
    public static final boolean DEFAULT_PRELOAD_ENABLED = true;
    public static final int DEFAULT_MEMORY_LIMIT_MB = 1024;
    public static final LogLevel DEFAULT_LOG_LEVEL = LogLevel.WARN;

    private ViewerSettings() {}

    /**
     * 画质档位。
     *
     * <p>四档的区分依据是「采样倍数 + 色深」，不是随意分级：</p>
     * <table>
     *   <tr><th>档位</th><th>采样</th><th>色深</th><th>48MP 单张</th><th>用途</th></tr>
     *   <tr><td>ORIGINAL</td><td>不采样</td><td>ARGB_8888</td><td>192 MB</td><td>查看大图细节</td></tr>
     *   <tr><td>HIGH</td><td>屏幕 2 倍</td><td>ARGB_8888</td><td>20 MB</td><td>默认，清晰且省内存</td></tr>
     *   <tr><td>STANDARD</td><td>屏幕 1 倍</td><td>ARGB_8888</td><td>5 MB</td><td>省内存，全屏查看够用</td></tr>
     *   <tr><td>LOW</td><td>屏幕 1 倍</td><td>RGB_565</td><td>2.5 MB</td><td>低端机 / 极省内存</td></tr>
     * </table>
     */
    public enum Quality {
        ORIGINAL("原图", "完整原图，放大不糊。48MP 照片约 192 MB"),
        HIGH("高清", "屏幕 2 倍分辨率，清晰且省内存。约 20 MB"),
        STANDARD("标准", "屏幕分辨率，全屏查看够用。约 5 MB"),
        LOW("低", "屏幕分辨率 + 16 位色。约 2.5 MB，低端机适用");

        public final String label;
        public final String desc;

        Quality(String label, String desc) {
            this.label = label;
            this.desc = desc;
        }

        /** 每像素字节数（用于内存估算） */
        public int bytesPerPixel() {
            return this == LOW ? 2 : 4;
        }
    }

    /**
     * 日志等级（对齐 Logcat 的五级）。
     *
     * <p>用于调试模式下记录解码耗时、内存占用、降级事件。
     * 默认 WARN：只记异常，不打扰正常使用。</p>
     */
    public enum LogLevel {
        OFF("关闭", 0),
        ERROR("错误", 1),
        WARN("警告", 2),
        INFO("信息", 3),
        DEBUG("调试", 4);

        public final String label;
        public final int priority;

        LogLevel(String label, int priority) {
            this.label = label;
            this.priority = priority;
        }

        public boolean allows(LogLevel event) {
            return this != OFF && event.priority <= this.priority;
        }
    }

    /** 一次读取全部设置（避免多次读 prefs） */
    public static final class Snapshot {
        public final Quality viewQuality;
        public final Quality preloadQuality;
        public final boolean preloadEnabled;
        public final int memoryLimitMb;
        public final LogLevel logLevel;

        Snapshot(Quality v, Quality p, boolean e, int m, LogLevel l) {
            this.viewQuality = v;
            this.preloadQuality = p;
            this.preloadEnabled = e;
            this.memoryLimitMb = m;
            this.logLevel = l;
        }

        public long memoryLimitBytes() {
            return memoryLimitMb * 1024L * 1024L;
        }
    }

    /** 读取设置；任何异常都退回默认值（设置读失败不该让查看器打不开图片） */
    public static Snapshot load(Context ctx) {
        if (ctx == null) return defaults();
        try {
            SharedPreferences sp = prefs(ctx);
            return new Snapshot(
                    qualityOf(sp.getString(K_VIEW_QUALITY, null), DEFAULT_VIEW_QUALITY),
                    qualityOf(sp.getString(K_PRELOAD_QUALITY, null), DEFAULT_PRELOAD_QUALITY),
                    sp.getBoolean(K_PRELOAD_ENABLED, DEFAULT_PRELOAD_ENABLED),
                    sp.getInt(K_MEMORY_LIMIT_MB, DEFAULT_MEMORY_LIMIT_MB),
                    logLevelOf(sp.getString(K_LOG_LEVEL, null))
            );
        } catch (Throwable t) {
            return defaults();
        }
    }

    public static Snapshot defaults() {
        return new Snapshot(DEFAULT_VIEW_QUALITY, DEFAULT_PRELOAD_QUALITY,
                DEFAULT_PRELOAD_ENABLED, DEFAULT_MEMORY_LIMIT_MB, DEFAULT_LOG_LEVEL);
    }

    // ── 写入 ──

    public static void saveViewQuality(Context c, Quality q) {
        put(c, K_VIEW_QUALITY, e -> e.putString(K_VIEW_QUALITY, q.name()));
    }

    public static void savePreloadQuality(Context c, Quality q) {
        put(c, K_PRELOAD_QUALITY, e -> e.putString(K_PRELOAD_QUALITY, q.name()));
    }

    public static void savePreloadEnabled(Context c, boolean on) {
        put(c, K_PRELOAD_ENABLED, e -> e.putBoolean(K_PRELOAD_ENABLED, on));
    }

    public static void saveMemoryLimitMb(Context c, int mb) {
        put(c, K_MEMORY_LIMIT_MB, e -> e.putInt(K_MEMORY_LIMIT_MB, mb));
    }

    public static void saveLogLevel(Context c, LogLevel l) {
        put(c, K_LOG_LEVEL, e -> e.putString(K_LOG_LEVEL, l.name()));
    }

    /** 恢复默认（不含相册扫描路径） */
    public static void resetAll(Context c) {
        if (c == null) return;
        try {
            prefs(c).edit()
                    .remove(K_VIEW_QUALITY)
                    .remove(K_PRELOAD_QUALITY)
                    .remove(K_PRELOAD_ENABLED)
                    .remove(K_MEMORY_LIMIT_MB)
                    .remove(K_LOG_LEVEL)
                    .apply();
        } catch (Throwable ignored) {
        }
    }

    // ── 内部 ──

    /** 按名称还原枚举；未知值退回默认（改名后老设置不会崩） */
    private static Quality qualityOf(String name, Quality fallback) {
        if (name == null) return fallback;
        for (Quality q : Quality.values()) {
            if (q.name().equals(name)) return q;
        }
        return fallback;
    }

    private static LogLevel logLevelOf(String name) {
        if (name == null) return DEFAULT_LOG_LEVEL;
        for (LogLevel l : LogLevel.values()) {
            if (l.name().equals(name)) return l;
        }
        return DEFAULT_LOG_LEVEL;
    }

    private interface EditorAction {
        SharedPreferences.Editor apply(SharedPreferences.Editor e);
    }

    private static void put(Context c, String key, EditorAction action) {
        if (c == null) return;
        try {
            SharedPreferences.Editor e = prefs(c).edit();
            action.apply(e).apply();
        } catch (Throwable t) {
            android.util.Log.e("HYViewer", "保存设置 " + key + " 失败", t);
        }
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
