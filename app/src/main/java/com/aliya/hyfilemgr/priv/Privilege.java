package com.aliya.hyfilemgr.priv;

/**
 * 一条提权通道：Root / Shizuku / 内部 ADB。
 *
 * <p><b>为什么要有这层抽象</b>：三种通道的权限来源完全不同（UID 0、Shizuku
 * 的 shell/root 服务、本机 adbd 的 UID 2000），但上层要的东西是一样的 ——
 * 「以更高权限执行一条 shell 命令」。把它们收在一个接口后面，文件操作层
 * 就只认 {@link #exec}，不关心当前是哪条通道。</p>
 *
 * <p><b>为什么用 shell 命令而不是直接 File API</b>：提权拿到的只是「另一个
 * 进程的权限」。App 自己的 {@code new File("/data/data/xxx")} 仍然是本应用的
 * UID，照样 Permission denied。要读写这些路径，必须让提权进程去做（cat / ls /
 * cp），再把结果读回来。</p>
 */
public interface Privilege {

    /** 稳定标识："root" / "shizuku" / "adb" */
    String id();

    /** 界面上显示的名字 */
    String label();

    /**
     * 当前是否可用。
     *
     * <p>调用方可能在主线程问这个（比如渲染设置页），实现应当缓存结果 ——
     * 每次探测都可能起进程 / 走 binder，不能在 UI 线程反复做。</p>
     */
    boolean isAvailable();

    /**
     * 以提权身份执行一条 shell 命令。
     *
     * <p><b>必须在后台线程调用。</b></p>
     *
     * @param command   完整命令行（由 {@code sh -c} 语义执行）
     * @param timeoutMs 超时；超时会杀掉子进程并返回失败
     */
    Result exec(String command, int timeoutMs);

    /** 命令执行结果 */
    final class Result {
        public final int exitCode;
        public final String out;
        public final String err;
        /** 超时被杀 */
        public final boolean timedOut;

        public Result(int exitCode, String out, String err, boolean timedOut) {
            this.exitCode = exitCode;
            this.out = out == null ? "" : out;
            this.err = err == null ? "" : err;
            this.timedOut = timedOut;
        }

        public boolean ok() {
            return !timedOut && exitCode == 0;
        }

        /** 失败原因，给用户看的简短描述 */
        public String why() {
            if (timedOut) return "命令超时";
            if (exitCode != 0) {
                String e = err.trim();
                return e.isEmpty() ? ("exit " + exitCode) : e;
            }
            return "";
        }
    }
}
