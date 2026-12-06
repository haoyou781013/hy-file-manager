package com.aliya.hyfilemgr.priv;

import android.content.Context;
import android.util.Log;

import com.aliya.hyfilemgr.access.FileEntry;

import java.util.ArrayList;
import java.util.List;

/**
 * 用 root 列举目录（给应用自身读不到的路径用：{@code /}、{@code /data}、系统目录）。
 *
 * <p><b>为什么不让 app 直接 listFiles</b>：应用进程是普通 UID，SELinux 也不允许
 * 它读 {@code /data/app}、{@code /system/priv-app} 这些位置；Android 11+ 连
 * {@code Android/data} 都被 FUSE 按路径拦截。root 进程（UID 0）不受这些限制。</p>
 *
 * <p><b>为什么用 {@code find -exec stat} 而不是 {@code ls -l}</b>：{@code ls -l}
 * 的时间列格式随系统变（有的显示月份名、有的显示日期），名字带空格时切分也不稳。
 * {@code stat -c} 能直接拿到机器可读的类型、大小、秒级时间戳，一次 find 批量
 * 传给 stat，目录多大都只起两个进程。</p>
 *
 * <p>输出格式：{@code 类型|大小|mtime秒|绝对路径}，解析时按 {@code |} 取前三段，
 * 之后全部算路径 —— 文件名里含 {@code |} 也不会串位。</p>
 */
public final class RootDirLister {

    private static final String TAG = "HyPrivLs";

    private static final int TIMEOUT_MS = 8000;

    private RootDirLister() {}

    /**
     * 列举目录。
     *
     * @return 条目列表；root 不可用、命令失败或超时返回 {@code null}
     *         （调用方据此决定是否回退到原来的策略）
     */
    public static List<FileEntry> list(String path) {
        return list(null, path);
    }

    /**
     * 列举目录。
     *
     * <p>{@code /data/app} 特判：多做一级列举，把 {@code ~~hash==} 目录对应到
     * 里面的 {@code 包名-1} 目录，写进 {@link FileEntry#packageName}，
     * 界面据此叠应用图标（MT 的做法：真实名字 + 应用图标）。</p>
     */
    public static List<FileEntry> list(Context ctx, String path) {
        if ("/data/app".equals(path)) {
            List<FileEntry> app = listDataApp();
            if (app != null) return app;
            // 失败退回普通列举，至少能看到目录
        }
        if (path == null || path.isEmpty()) return null;
        // 用缓存的授权状态判断，不能在列举时再去起进程探测
        if (!"granted".equals(RootPrivilege.state())) return null;

        // 2>/dev/null：find 对个别子目录报的权限错误不能混进输出，
        // 常驻 shell 已把 stderr 并进 stdout，这里在命令级丢掉
        String cmd = "find " + quote(path)
                + " -mindepth 1 -maxdepth 1"
                + " -exec stat -c '%F|%s|%Y|%n' {} + 2>/dev/null";
        Privilege.Result r = RootPrivilege.run(cmd, TIMEOUT_MS);
        if (r == null || !r.ok()) {
            Log.w(TAG, "root list failed: " + path + " -> "
                    + (r == null ? "null" : r.err));
            return null;
        }

        List<FileEntry> out = new ArrayList<>();
        for (String line : r.out.split("\n")) {
            FileEntry e = parse(line);
            if (e != null) out.add(e);
        }
        return out;
    }

    /**
     * {@code /data/app} 的两级列举。
     *
     * <p>一次 find 覆盖两层：第一层是 {@code ~~hash==}，第二层是
     * {@code 包名-1}。用第二层的目录名还原包名（去掉末尾 {@code -数字}），
     * 记到第一层条目的 {@code packageName} 上。</p>
     */
    private static List<FileEntry> listDataApp() {
        String cmd = "find /data/app -mindepth 1 -maxdepth 2"
                + " -exec stat -c '%F|%s|%Y|%n' {} + 2>/dev/null";
        Privilege.Result r = RootPrivilege.run(cmd, TIMEOUT_MS);
        if (r == null || !r.ok()) return null;

        final String base = "/data/app/";
        java.util.LinkedHashMap<String, FileEntry> top = new java.util.LinkedHashMap<>();
        java.util.HashMap<String, String> hashToPkg = new java.util.HashMap<>();

        for (String line : r.out.split("\n")) {
            FileEntry e = parse(line);
            if (e == null) continue;
            if (!e.path.startsWith(base)) continue;
            String rel = e.path.substring(base.length());
            int slash = rel.indexOf('/');
            if (slash < 0) {
                top.put(e.path, e);
            } else {
                String hash = rel.substring(0, slash);
                String child = rel.substring(slash + 1);
                // 只要第二层的目录：vmdl*.tmp 下面是 base.apk（文件），跳过
                if (child.indexOf('/') >= 0 || !e.isDir()) continue;
                String pkg = stripVersion(child);
                if (pkg.indexOf('.') > 0 && pkg.indexOf(' ') < 0) {
                    hashToPkg.put(base + hash, pkg);
                }
            }
        }
        for (java.util.Map.Entry<String, FileEntry> en : top.entrySet()) {
            String pkg = hashToPkg.get(en.getKey());
            if (pkg != null) en.getValue().packageName = pkg;
        }
        return new ArrayList<>(top.values());
    }

    /**
     * 去掉包名目录末尾的随机后缀。
     *
     * <p>实测（Android 10）：{@code /data/app/~~hash==/} 下的目录形如
     * {@code com.tencent.mobileqq-oKMS5rSVLdqs0noNVdY_zQ==}，
     * 后缀不是版本号而是签名哈希片段，且 Java 包名本身不允许出现 {@code -}，
     * 所以按最后一个 {@code -} 切即可。</p>
     */
    private static String stripVersion(String dir) {
        int dash = dir.lastIndexOf('-');
        if (dash <= 0 || dash == dir.length() - 1) return dir;
        return dir.substring(0, dash);
    }

    /** 解析一行 {@code 类型|大小|秒|路径} */
    private static FileEntry parse(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (s.isEmpty()) return null;
        int p1 = s.indexOf('|');
        if (p1 <= 0) return null;
        int p2 = s.indexOf('|', p1 + 1);
        if (p2 <= 0) return null;
        int p3 = s.indexOf('|', p2 + 1);
        if (p3 <= 0) return null;

        String type = s.substring(0, p1);
        long size;
        long mtime;
        try {
            size = Long.parseLong(s.substring(p1 + 1, p2).trim());
            mtime = Long.parseLong(s.substring(p2 + 1, p3).trim()) * 1000L;
        } catch (Throwable t) {
            return null;
        }
        String path = s.substring(p3 + 1);
        if (path.isEmpty()) return null;

        if (type.contains("directory")) return FileEntry.dir(path, mtime);
        if (type.contains("link")) return FileEntry.link(path, null, mtime);
        return FileEntry.file(path, size, mtime);
    }

    /** 单引号包裹，内部单引号按 shell 规则转义 */
    private static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
