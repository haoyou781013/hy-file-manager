package com.aliya.hyfilemgr.priv;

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
