package com.aliya.hyfilemgr.priv;

import android.util.Log;

/**
 * 用 root 执行文件操作（应用自身无权限的路径：{@code /data}、{@code /system} 等）。
 *
 * <p><b>为什么不用 File API</b>：提权只改变「另一个进程」的权限，App 自己的
 * {@code new File("/data/xxx").delete()} 仍然以应用 UID 执行，照样 Permission denied。
 * 必须让 root 进程去做，再把结果读回来。</p>
 *
 * <p><b>安全约定</b>：</p>
 * <ul>
 *   <li>所有路径都经 {@link #q(String)} 单引号包裹，并带 {@code --} 结束选项解析，
 *       避免文件名以 {@code -} 开头时被当成参数</li>
 *   <li>拒绝操作 {@code /}、空路径与路径中带 NUL 的输入</li>
 *   <li>移动/复制/重命名前先确认目标不存在，杜绝静默覆盖</li>
 * </ul>
 */
public final class RootFs {

    private static final String TAG = "HyPrivFs";

    private static final int TIMEOUT_MS = 15000;

    /** 需要 root 才能进行写操作的路径前缀 */
    private static final String[] ROOT_ZONES = {
            "/data", "/system", "/system_ext", "/vendor", "/product", "/odm",
            "/root", "/sbin", "/cache", "/acct", "/config", "/dsp",
            "/proc", "/sys", "/dev", "/apex", "/mnt/media_rw", "/mnt/expand",
    };

    /**
     * 绝对禁止「破坏性操作」（删除/移动/改名/覆盖）的根路径。
     *
     * <p>这些是挂载点或整块数据区的根：对它们执行 {@code rm -rf} 会清空系统分区
     * 或整机 userdata（/data 含所有应用数据）。正常使用只需要操作它们下面的条目，
     * 不需要删除根本身。</p>
     */
    private static final String[] PROTECTED_PATHS = {
            "/data", "/system", "/system_ext", "/vendor", "/product", "/odm",
            "/root", "/sbin", "/cache", "/acct", "/config", "/dsp",
            "/proc", "/sys", "/dev", "/apex",
            "/mnt", "/mnt/media_rw", "/mnt/expand",
            "/storage", "/storage/emulated", "/storage/emulated/0",
            "/sdcard", "/data/media", "/data/user", "/data/user/0",
            "/data/local",
    };

    private RootFs() {}

    /** 是否是受保护的根本身（尾部斜杠归一化后精确匹配） */
    public static boolean isProtectedPath(String path) {
        if (path == null || path.isEmpty()) return false;
        String p = path;
        while (p.length() > 1 && p.endsWith("/")) p = p.substring(0, p.length() - 1);
        for (String prot : PROTECTED_PATHS) {
            if (p.equals(prot)) return true;
        }
        return false;
    }

    /** 当前是否可以用 root 做写操作 */
    public static boolean available() {
        return "granted".equals(RootPrivilege.state());
    }

    /** 该路径是否属于「应用肯定没有写权限」的区域 */
    public static boolean isRootZone(String path) {
        if (path == null || path.isEmpty()) return false;
        for (String z : ROOT_ZONES) {
            if (path.equals(z) || path.startsWith(z + "/")) return true;
        }
        return false;
    }

    public static boolean delete(String path) {
        if (!guard(path, "delete")) return false;
        if (isProtectedPath(path)) {
            Log.w(TAG, "delete: refusing protected root " + path);
            return false;
        }
        // 先确认存在：rm -rf 对不存在的路径也返回 0，会让上层以为删成功了
        if (!exists(path)) return false;
        return ok(run("rm -rf -- " + q(path)));
    }

    /** 新建目录（父目录不存在时一并创建） */
    public static boolean mkdir(String path) {
        if (!guard(path, "mkdir")) return false;
        if (exists(path)) return false;
        return ok(run("mkdir -p -- " + q(path)));
    }

    public static boolean createFile(String path) {
        if (!guard(path, "createFile")) return false;
        if (exists(path)) return false;
        return ok(run(": > " + q(path)));
    }

    public static boolean rename(String from, String to) {
        if (!guard(from, "rename") || !guard(to, "rename")) return false;
        if (isProtectedPath(from) || isProtectedPath(to)) {
            Log.w(TAG, "rename: refusing protected path " + from + " -> " + to);
            return false;
        }
        if (!exists(from) || exists(to)) return false;
        return ok(run("mv -- " + q(from) + " " + q(to)));
    }

    /** 移动（目标不存在才执行，跨分区由 mv 自己处理） */
    public static boolean move(String from, String to) {
        if (!guard(from, "move") || !guard(to, "move")) return false;
        if (isProtectedPath(from) || isProtectedPath(to)) {
            Log.w(TAG, "move: refusing protected path " + from + " -> " + to);
            return false;
        }
        if (!exists(from) || exists(to)) return false;
        return ok(run("mv -- " + q(from) + " " + q(to)));
    }

    /** 复制（-a 保留权限/时间/符号链接，不跟随链接内容） */
    public static boolean copy(String from, String to) {
        if (!guard(from, "copy") || !guard(to, "copy")) return false;
        // 源可以是受保护路径（读/备份），但不能把内容直接覆盖到受保护的根本身
        if (isProtectedPath(to)) {
            Log.w(TAG, "copy: refusing protected target " + to);
            return false;
        }
        if (!exists(from) || exists(to)) return false;
        return ok(run("cp -a -- " + q(from) + " " + q(to)));
    }

    /** 路径是否存在（含符号链接本身） */
    public static boolean exists(String path) {
        if (path == null || path.isEmpty()) return false;
        // 注意：toybox 的 test 不认 `--`（实测 "unexpected operator/operand"），
        // 这里不能加；路径已用单引号包裹，以 `-` 开头的名字也不会被当选项
        Privilege.Result r = run("test -e " + q(path) + " && echo 1 || echo 0");
        return r != null && r.out.contains("1");
    }

    // ── 内部 ──

    private static boolean guard(String path, String op) {
        if (path == null || path.isEmpty()) {
            Log.w(TAG, op + ": empty path");
            return false;
        }
        if ("/".equals(path)) {
            Log.w(TAG, op + ": refusing to operate on /");
            return false;
        }
        if (path.indexOf('\0') >= 0) {
            Log.w(TAG, op + ": NUL in path");
            return false;
        }
        if (!available()) {
            Log.w(TAG, op + ": root not granted");
            return false;
        }
        return true;
    }

    private static Privilege.Result run(String cmd) {
        return RootPrivilege.run(cmd, TIMEOUT_MS);
    }

    private static boolean ok(Privilege.Result r) {
        return r != null && r.ok();
    }

    /** 单引号包裹，内部单引号按 shell 规则转义 */
    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }
}
