package com.aliya.hyfilemgr.priv;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.util.Log;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Root 通道：常驻 su shell + 单命令回退。
 *
 * <p><b>架构参考 libsu</b>（Magisk 作者维护，Material Files 等在用）：</p>
 * <ul>
 *   <li>开一条交互式 {@code su} 常驻，命令通过 stdin 送入，用
 *       {@code echo <标记>$?} 判断终点——省掉每条命令一次的进程启动</li>
 *   <li>常驻壳超时就杀掉并放弃，下一条命令退回「一条命令一个进程」</li>
 *   <li>启动顺序：逐个候选路径试 {@code su}，失败再试 {@code su --mount-master}</li>
 * </ul>
 *
 * <p><b>为什么不只用 {@code su -c}</b>：{@code -c} 每次都要新建进程，
 * 实测单次约 19ms；批量操作（列目录、逐项 stat）会放大成秒级。
 * 常驻壳为空闲零开销，代价是要自己处理标记、超时与进程回收。</p>
 *
 * <p><b>路径选择为什么靠 exec 而不是 canExecute</b>：实机验证（2026-12，
 * KernelSU）发现 {@code new File("/system/bin/su").canExecute()} 在应用进程
 * 里返回 false（SELinux 不允许 access 检查），但真正 exec 却可以。</p>
 */
public final class RootPrivilege implements Privilege {

    private static final String TAG = "HyPriv";

    /** 可用性缓存：null = 尚未探测。避免每次渲染设置页都起一个 su 进程 */
    private static volatile Boolean cached;
    /** 探测进行中，避免并发重复起进程 */
    private static volatile boolean probing;
    /** 可用的 su 路径（启动成功后缓存，单命令回退也会用） */
    private static volatile String suPath;
    /** 识别到的 root 管理器名字（SukiSU / KernelSU / APatch / Magisk） */
    private static volatile String managerName;

    /**
     * su 常见位置。
     *
     * <p>前几项是主流管理器，后几项是历史路径；最后一项交给 PATH 兜底
     * （启动时会补 PATH 环境变量，见 {@link RootShell#start}）。</p>
     */
    private static final String[] SU_CANDIDATES = {
            "/system/bin/su",          // Magisk / KernelSU / SukiSU 的兼容入口
            "/debug_ramdisk/su",       // Magisk（现代版本）
            "/data/adb/ksu/bin/su",    // KernelSU 系
            "/data/adb/ap/bin/su",     // APatch
            "/data/adb/magisk/su",     // Magisk（部分版本）
            "/sbin/su",                // 旧 Magisk
            "/system/xbin/su",         // 老 SuperSU
            "/su/bin/su",
            "su",
    };

    /** 首次探测要等用户点授权弹窗，给足时间 */
    private static final int PROBE_TIMEOUT_MS = 15000;
    /** 单条命令默认超时 */
    private static final int DEFAULT_EXEC_TIMEOUT_MS = 5000;

    /** 等待回调（若探测已在跑，新请求挂在这里，完成后一并回调） */
    private static volatile Runnable pendingDone;

    /** 常驻壳（懒启动；null 表示还没建或已废弃） */
    private static volatile RootShell shell;

    /** 是否已经有结论（false 表示还在探测或尚未探测） */
    public static boolean isKnown() {
        return cached != null;
    }

    /** 识别到的管理器名；未探测或识别不出时返回空串 */
    public static String manager() {
        String m = managerName;
        return m == null ? "" : m;
    }

    /**
     * 当前状态，供界面区分「未授权」与「根本没有 root」。
     *
     * @return granted / denied / none / unknown
     */
    public static String state() {
        Boolean c = cached;
        if (c == null) return "unknown";
        if (c) return ST_GRANTED;
        String st = readState();
        return st.isEmpty() ? ST_DENIED : st;
    }

    // ── 授权状态持久化 ──
    //
    // MT 的行为：启动时自动申请一次 root；用户拒绝后就不再弹，
    // 直到用户主动到权限页点「重新检测」。这里按同一套做法：
    // 拒绝 / 设备没有 su 都记为终态，下次启动直接跳过，不反复弹框。

    private static final String PREFS = "hyvq_filemgr";
    private static final String KEY_STATE = "priv_root_state";

    private static final String ST_GRANTED = "granted";
    private static final String ST_DENIED = "denied";
    private static final String ST_NONE = "none";

    /** 应用 context（持久化状态与包名探测用），由 {@link #init} 注入 */
    // 只存 Application context，不会泄漏 Activity
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static Context appCtx;

    /** 应用启动时调用一次：注入 context 并按上次状态决定要不要自动申请 */
    public static void init(Context ctx) {
        appCtx = ctx.getApplicationContext();
        warmUp();
    }

    private static String readState() {
        if (appCtx == null) return "";
        try {
            return appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .getString(KEY_STATE, "");
        } catch (Throwable t) {
            return "";
        }
    }

    private static void writeState(String state) {
        if (appCtx == null) return;
        try {
            appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_STATE, state).apply();
        } catch (Throwable ignored) {
        }
    }

    /**
     * 启动时预热。
     *
     * <ul>
     *   <li>首次启动：后台跑一次 {@code su} —— 系统会弹授权框，这就是「启动时自动申请一次」</li>
     *   <li>已授权：静默确认（管理器记着授权，不会再弹）</li>
     *   <li>曾拒绝 / 无 su：直接跳过，本次启动不再打扰</li>
     * </ul>
     */
    public static void warmUp() {
        if (cached != null) return;
        String st = readState();
        if (ST_DENIED.equals(st) || ST_NONE.equals(st)) {
            cached = false;   // 尊重上次拒绝，只在用户主动点「重新检测」时才再问
            return;
        }
        probeAsync(null);
    }

    /**
     * 后台探测并在完成后回调（回调在探测线程上，调用方自行切换线程）。
     *
     * <p><b>不能同步探测</b>：首次授权时 {@code su} 会弹窗等用户点确认，
     * 同步调用会把渲染设置页的主线程卡住直到用户响应 —— 直接 ANR。</p>
     */
    public static void probeAsync(final Runnable onDone) {
        // 已在探测：把回调挂上去即可，由在跑的那个负责触发
        if (onDone != null) pendingDone = onDone;
        if (probing) return;
        probing = true;
        new Thread(() -> {
            boolean ok = false;
            String state = ST_DENIED;
            try {
                Result r = execStatic("id", PROBE_TIMEOUT_MS);
                ok = r.ok() && r.out.contains("uid=0");
                if (!ok && r.err.contains("No such file")) state = ST_NONE;
                if (ok) managerName = detectManager(suPath);
            } catch (Throwable t) {
                Log.w(TAG, "root probe failed", t);
            } finally {
                cached = ok;
                writeState(ok ? ST_GRANTED : state);
                probing = false;
            }
            Runnable cb = pendingDone;
            pendingDone = null;
            if (cb != null) {
                try { cb.run(); } catch (Throwable ignored) { }
            }
        }, "HyPrivProbe").start();
    }

    /** 清掉缓存并重新探测（用户主动点「重新检测」时用，允许再弹一次授权框） */
    public static void reprobe(final Runnable onDone) {
        cached = null;
        writeState("");   // 清掉旧的拒绝记录，否则 warmUp 会直接跳过
        destroyShell();
        probeAsync(onDone);
    }

    private static boolean isAvailableStatic() {
        Boolean c = cached;
        if (c != null) return c;
        // 未知期间按不可用处理，同时踢一次后台探测；不阻塞调用线程
        warmUp();
        return false;
    }

    @Override public String id() { return "root"; }

    @Override public String label() {
        String m = manager();
        return m.isEmpty() ? "Root" : "Root · " + m;
    }

    @Override public boolean isAvailable() { return isAvailableStatic(); }

    @Override public Result exec(String command, int timeoutMs) {
        return execStatic(command, timeoutMs);
    }

    // ── 执行 ──

    private static Result execStatic(String command, int timeoutMs) {
        if (timeoutMs <= 0) timeoutMs = DEFAULT_EXEC_TIMEOUT_MS;
        RootShell s = shell;
        if (s == null) {
            s = new RootShell();
            if (s.start(Math.max(timeoutMs, PROBE_TIMEOUT_MS))) {
                shell = s;
            } else {
                s.destroy();
                s = null;
            }
        }
        if (s != null) {
            Result r = s.exec(command, timeoutMs);
            if (r != null) return r;
            // 超时/管道断开：废弃这条壳，退回单命令
            destroyShell();
        }
        return execOneShot(command, timeoutMs);
    }

    /**
     * 以 root 执行一条命令，供其它模块（目录列举等）使用。
     *
     * @return 执行结果；无可用通道时返回 null
     */
    public static Privilege.Result run(String command, int timeoutMs) {
        try {
            return execStatic(command, timeoutMs);
        } catch (Throwable t) {
            Log.w(TAG, "root run failed", t);
            return null;
        }
    }

    /** 丢弃常驻壳（超时、重新探测、进程死亡时调用） */
    private static void destroyShell() {
        RootShell s = shell;
        shell = null;
        if (s != null) s.destroy();
    }

    /** 一条命令一个进程的回退路径（{@code su -c}） */
    private static Result execOneShot(String command, int timeoutMs) {
        Process p = null;
        try {
            // 必须用绝对路径：App 进程的 PATH 不包含 /system/bin，
            // 直接 ProcessBuilder("su") 会报 error=2 No such file or directory。
            p = startSuOneShot(command);

            // 两条流必须并发读：只读一条时，另一条写满缓冲区会让子进程阻塞在 write
            final Process proc = p;
            final StringBuilder out = new StringBuilder();
            final StringBuilder err = new StringBuilder();
            Thread to = reader(proc.getInputStream(), out);
            Thread te = reader(proc.getErrorStream(), err);

            // Process.waitFor(timeout) 是 API 26+，minSdk 23 只能轮询 exitValue
            int code = Integer.MIN_VALUE;
            boolean timedOut = false;
            final long deadline = System.currentTimeMillis() + Math.max(1000, timeoutMs);
            while (true) {
                try {
                    code = proc.exitValue();
                    break;
                } catch (IllegalThreadStateException notYet) {
                    if (System.currentTimeMillis() > deadline) {
                        timedOut = true;
                        kill(proc);
                        break;
                    }
                    Thread.sleep(50);
                }
            }
            // 给读线程一点时间把剩余输出收完
            to.join(500);
            te.join(500);

            if (timedOut) return new Result(-1, out.toString(), err.toString(), true);
            return new Result(code, out.toString(), err.toString(), false);
        } catch (Throwable t) {
            Log.w(TAG, "su exec failed: " + command, t);
            String msg = t.getClass().getSimpleName()
                    + (t.getMessage() == null ? "" : "：" + t.getMessage());
            return new Result(-1, "", msg, false);
        } finally {
            if (p != null) {
                try { p.getOutputStream().close(); } catch (Throwable ignored) { }
                kill(p);
            }
        }
    }

    /**
     * 启动 {@code su -c} 进程，逐个候选路径尝试。
     *
     * <p>不能先 File.canExecute()：见类注释里的 SELinux 说明。</p>
     */
    private static Process startSuOneShot(String command) throws IOException {
        String cachedPath = suPath;
        if (cachedPath != null) {
            return new ProcessBuilder(cachedPath, "-c", command)
                    .redirectErrorStream(false).start();
        }
        IOException last = null;
        StringBuilder diag = new StringBuilder();
        for (String c : SU_CANDIDATES) {
            try {
                Process p = new ProcessBuilder(c, "-c", command).start();
                suPath = c;
                return p;
            } catch (IOException e) {
                last = e;
                boolean exists = false;
                try { exists = new java.io.File(c).exists(); } catch (Throwable ignored) { }
                diag.append(c).append("[exists=").append(exists).append(", ")
                        .append(e.getMessage()).append("] ");
            }
        }
        if (last != null) {
            throw new IOException("无可用 su：" + diag);
        }
        throw new IOException("无可用 su");
    }

    private static Thread reader(final java.io.InputStream in, final StringBuilder sink) {
        Thread t = new Thread(() -> {
            try (BufferedReader r = new BufferedReader(
                    new InputStreamReader(in, StandardCharsets.UTF_8))) {
                char[] buf = new char[4096];
                int n;
                while ((n = r.read(buf)) > 0) sink.append(buf, 0, n);
            } catch (Throwable ignored) {
                // 流被 destroy 打断属正常
            }
        }, "HyPrivRead");
        t.setDaemon(true);
        t.start();
        return t;
    }

    /** 尽量把 su 及其子进程一起收掉 */
    private static void kill(Process p) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                p.destroyForcibly();
            } else {
                p.destroy();
            }
        } catch (Throwable ignored) {
        }
    }

    // ── 管理器识别 ──

    private static String detectManager(String usedSuPath) {
        String p = usedSuPath == null ? "" : usedSuPath;
        if (p.contains("/data/adb/ap/")) return "APatch";
        if (p.contains("/data/adb/ksu/")) {
            if (hasPackage("com.sukisu.nova") || hasPackage("com.sukisu.ultra")) {
                return "SukiSU";
            }
            if (hasPackage("com.rifsxd.ksunext")) return "KernelSU Next";
            return "KernelSU";
        }
        if (p.contains("debug_ramdisk") || p.contains("/sbin/")
                || p.contains("/data/adb/magisk/")) {
            return "Magisk";
        }
        // 路径是 /system/bin/su 这类通用入口：按已安装的管理器应用判断
        if (hasPackage("com.sukisu.nova") || hasPackage("com.sukisu.ultra")) return "SukiSU";
        if (hasPackage("me.bmax.apatch")) return "APatch";
        if (hasPackage("me.weishu.kernelsu") || hasPackage("com.rifsxd.ksunext")) {
            return "KernelSU";
        }
        if (hasPackage("com.topjohnwu.magisk")) return "Magisk";
        return "Root";
    }

    private static boolean hasPackage(String pkg) {
        Context ctx = appCtx;
        if (ctx == null) return false;
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.getPackageManager().getPackageInfo(
                        pkg, PackageManager.PackageInfoFlags.of(0));
            } else {
                ctx.getPackageManager().getPackageInfo(pkg, 0);
            }
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    // ── 常驻 shell ──

    /**
     * 一条常驻的交互式 {@code su}。
     *
     * <p>协议：把命令写进 stdin，再写 {@code echo <标记>$?}；
     * 读线程把所有行塞进队列，{@link #exec} 从队列里取到标记行为止。
     * 超时或管道断开就整条废弃，由上层回退单命令模式。</p>
     *
     * <p><b>为什么先把 stderr 合并进 stdout</b>：交互式 shell 是双流的，
     * 只读 stdout 时，stderr 写满缓冲区会让子进程卡死（与单命令模式同一个坑）。
     * 启动时发一次 {@code exec 2>&1} 即可统一。</p>
     */
    private static final class RootShell {

        private Process proc;
        private Writer stdin;
        private final LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
        private volatile boolean alive;
        private Thread pump;
        private int seq;

        /** 启动并握手；成功返回 true */
        boolean start(int timeoutMs) {
            for (String candidate : SU_CANDIDATES) {
                if (tryCandidate(candidate, timeoutMs)) return true;
            }
            // 通用入口失败时再试 Magisk 的挂载命名空间模式
            if (tryCandidate(SU_CANDIDATES[0], timeoutMs, "--mount-master")) return true;
            return false;
        }

        private boolean tryCandidate(String path, int timeoutMs, String... extraArgs) {
            try {
                java.util.List<String> cmd = new java.util.ArrayList<>();
                cmd.add(path);
                for (String a : extraArgs) cmd.add(a);
                ProcessBuilder pb = new ProcessBuilder(cmd);
                // App 进程的 PATH 不含 /system/bin，补上以便裸 "su" 也能解析
                String envPath = pb.environment().get("PATH");
                pb.environment().put("PATH",
                        "/system/bin:/system/xbin:/sbin:/vendor/bin:"
                                + (envPath == null ? "" : envPath));
                proc = pb.start();
                stdin = new OutputStreamWriter(proc.getOutputStream(), StandardCharsets.UTF_8);
                alive = true;
                lines.clear();
                startPump();
                // 合并 stderr，并做一次身份握手
                Result r = roundTrip("exec 2>&1; id", timeoutMs);
                if (r != null && r.out.contains("uid=0")) {
                    suPath = path;
                    return true;
                }
            } catch (Throwable t) {
                Log.w(TAG, "shell start failed: " + path, t);
            }
            destroy();
            return false;
        }

        private void startPump() {
            pump = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(
                        new InputStreamReader(proc.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        lines.offer(line);
                    }
                } catch (Throwable ignored) {
                    // 进程被杀时读流抛异常属正常
                } finally {
                    alive = false;
                }
            }, "HyPrivPump");
            pump.setDaemon(true);
            pump.start();
        }

        /** 执行一条命令；超时/掉线返回 null（由上层回退） */
        synchronized Result exec(String command, int timeoutMs) {
            if (!alive) return null;
            return roundTrip(command, timeoutMs);
        }

        private Result roundTrip(String command, int timeoutMs) {
            final String marker = "__HYE" + (++seq) + "__";
            try {
                stdin.write(command);
                stdin.write("\necho " + marker + "$?\n");
                stdin.flush();
            } catch (Throwable t) {
                alive = false;
                return null;
            }

            final StringBuilder out = new StringBuilder();
            final long deadline = System.currentTimeMillis() + Math.max(500, timeoutMs);
            while (true) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) return null;   // 超时：上层会废弃这条壳
                String line;
                try {
                    line = lines.poll(remain, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
                if (line == null) return null;
                int idx = line.indexOf(marker);
                if (idx >= 0) {
                    int code = -1;
                    try {
                        code = Integer.parseInt(line.substring(idx + marker.length()).trim());
                    } catch (Throwable ignored) {
                    }
                    return new Result(code, out.toString(), "", false);
                }
                out.append(line).append('\n');
            }
        }

        void destroy() {
            alive = false;
            try { stdin.close(); } catch (Throwable ignored) { }
            if (proc != null) kill(proc);
            proc = null;
            stdin = null;
        }
    }
}
