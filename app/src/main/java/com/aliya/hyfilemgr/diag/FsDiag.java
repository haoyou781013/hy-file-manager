package com.aliya.hyfilemgr.diag;

import android.util.Log;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.Locale;

/**
 * 文件操作的异常分类与诊断。
 *
 * <p><b>为什么需要这个类</b>：项目里原本有 84 处 `catch (Throwable ignored) {}`，
 * 其中 72 处属于业务逻辑（不是资源关闭）。用户遇到问题时，界面没有任何反馈，
 * 日志也一片空白 —— 排查等于盲猜。</p>
 *
 * <p><b>设计原则：只加诊断，不改控制流。</b>
 * 这些 catch 原本就是"静默继续"，改成"记录后继续"不改变任何行为，
 * 因此不会引入回归。真正需要向用户报错的场景是另一件事（要改的是
 * 调用方对异常的语义判断），不在本次范围内。</p>
 *
 * <p><b>分类的意义</b>：不同异常原因需要不同的处理策略和提示文案。
 * 比如 {@link Kind#PERMISSION} 要引导用户授权，{@link Kind#NOT_FOUND}
 * 要提示文件已被移动或删除，{@link Kind#CANCELLED} 则完全不该报错。</p>
 */
public final class FsDiag {

    private static final String TAG = "HYFs";

    private FsDiag() {}

    /**
     * 异常分类。
     *
     * <p>由 {@link #classify(Throwable)} 根据异常类型与消息推导，调用方可据此
     * 决定是否提示用户、用什么文案。</p>
     */
    public enum Kind {
        /** 无权限（AccessDenied、EACCES、Android 的分区存储限制） */
        PERMISSION,
        /** 文件/目录不存在（可能被移动、删除，或路径失效） */
        NOT_FOUND,
        /** 已存在的冲突（重名、目录非空） */
        CONFLICT,
        /** 存储空间不足 */
        NO_SPACE,
        /** 网络错误（含超时、DNS、连接被拒） */
        NETWORK,
        /** 用户取消，属于正常流程，不应报错 */
        CANCELLED,
        /** I/O 错误（读写失败、设备移除） */
        IO,
        /** 数据损坏（压缩包损坏、解码失败） */
        CORRUPT,
        /** 其它未归类 */
        UNKNOWN
    }

    /**
     * 归类异常。
     *
     * <p>先按类型判断（精确），再按消息关键词兜底（覆盖被上层包装成
     * RuntimeException 的情况 —— Android 的文件系统异常经常被这样包装）。</p>
     */
    public static Kind classify(Throwable t) {
        if (t == null) return Kind.UNKNOWN;

        // ① 精确类型匹配
        if (t instanceof InterruptedIOException) {
            // SocketTimeoutException 也继承它，需先区分
            if (t instanceof SocketTimeoutException) return Kind.NETWORK;
            return Kind.CANCELLED;
        }
        if (t instanceof SecurityException) return Kind.PERMISSION;
        // java.nio.file 是 API 26+，这里按类名判断而不是 instanceof：
        // 本方法在每个 catch 里都会跑，minSdk 23 上直接引用该类型会在
        // 类解析阶段抛 NoClassDefFoundError，把「分类异常」变成「制造崩溃」。
        if (isNamed(t, "java.nio.file.AccessDeniedException")) return Kind.PERMISSION;
        if (t instanceof FileNotFoundException) {
            // FileNotFoundException 在 Android 上也用于权限不足（EACCES），
            // 需要看消息区分，否则会把权限问题误报成"文件不存在"
            String m = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("eacces") || m.contains("permission")) return Kind.PERMISSION;
            return Kind.NOT_FOUND;
        }
        if (isNamed(t, "java.nio.file.NoSuchFileException")) return Kind.NOT_FOUND;
        if (t instanceof UnknownHostException) return Kind.NETWORK;
        if (t instanceof ConnectException) return Kind.NETWORK;
        if (t instanceof IOException) {
            return classifyIo(t);
        }

        // ② 按消息兜底（许多 Android 异常是 RuntimeException 包着的）
        String msg = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
        if (msg.contains("enospc") || msg.contains("no space")) return Kind.NO_SPACE;
        if (msg.contains("eacces") || msg.contains("eperm")
                || msg.contains("permission denied")) return Kind.PERMISSION;
        if (msg.contains("enoent") || msg.contains("no such file")) return Kind.NOT_FOUND;
        if (msg.contains("eexist") || msg.contains("already exists")) return Kind.CONFLICT;
        if (msg.contains("cancelled") || msg.contains("canceled")) return Kind.CANCELLED;
        return Kind.UNKNOWN;
    }

    /**
     * 按类名判断异常类型，不直接引用类型本身。
     *
     * <p>用于判定只在高版本存在的异常类（如 {@code java.nio.file.*}，API 26+）。
     * 直接写 {@code instanceof} 会让字节码里带上类型常量，低版本设备执行到
     * 该指令时类解析失败，抛 NoClassDefFoundError。</p>
     */
    private static boolean isNamed(Throwable t, String className) {
        for (Class<?> c = t.getClass(); c != null; c = c.getSuperclass()) {
            if (className.equals(c.getName())) return true;
        }
        return false;
    }

    /** IOException 细分：网络异常也继承 IOException，需按消息判断 */
    private static Kind classifyIo(Throwable t) {
        String msg = String.valueOf(t.getMessage()).toLowerCase(Locale.ROOT);
        if (msg.contains("enospc") || msg.contains("no space left")) return Kind.NO_SPACE;
        if (msg.contains("eacces") || msg.contains("permission denied")) return Kind.PERMISSION;
        if (msg.contains("enoent") || msg.contains("no such file")) return Kind.NOT_FOUND;
        if (msg.contains("eexist")) return Kind.CONFLICT;
        if (msg.contains("eio") || msg.contains("i/o error")) return Kind.IO;
        if (msg.contains("ebusy")) return Kind.CONFLICT;
        if (msg.contains("network") || msg.contains("connection")
                || msg.contains("timeout") || msg.contains("unreachable")) {
            return Kind.NETWORK;
        }
        return Kind.IO;
    }

    /**
     * 记录一次被吞掉的异常。
     *
     * <p>用它替换 `catch (Throwable ignored) {}`。控制流不变 —— 依然继续执行，
     * 只是留下可诊断的痕迹。</p>
     *
     * <p><b>日志级别按分类区分</b>：CANCELLED 用 DEBUG（这是正常流程，
     * 打印成 WARN 会淹没真正的问题），其余用 WARN。</p>
     *
     * @param scene 场景描述，写清"在做什么时失败的"，如 "读取目录缩略图"
     * @param t     原始异常
     */
    public static void swallow(String scene, Throwable t) {
        Kind kind = classify(t);
        String line = scene + " 失败[" + kind.name() + "]: " + shortMsg(t);
        if (kind == Kind.CANCELLED) {
            logQuiet(line);
        } else {
            logWithStack(line, t);
        }
    }

    /**
     * 记录但不带堆栈（用于高频路径，避免日志爆炸）。
     *
     * <p>例如列表滚动时的缩略图解码，每秒可能失败几十次，
     * 每条都打堆栈会拖慢主线程。</p>
     */
    public static void swallowQuiet(String scene, Throwable t) {
        Kind kind = classify(t);
        if (kind == Kind.CANCELLED) return;   // 取消是最常见的高频情况，直接跳过
        logQuiet(scene + " 失败[" + kind.name() + "]: " + shortMsg(t));
    }

    // ── 日志容错 ──
    //
    // 直接调 android.util.Log 在纯 JVM 单元测试里会抛 "Stub!" 异常
    // （除非配 unitTests.returnDefaultValues，但那是全局开关，会掩盖其它问题）。
    // 诊断代码自己抛异常，等于把"静默继续"变成"崩溃"，绝不可接受。
    // 所以在这里兜一层：日志失败就静默放弃，不影响主流程。

    private static void logQuiet(String line) {
        try {
            Log.d(TAG, line);
        } catch (Throwable ignored) {
            // 日志系统不可用（单元测试 / 极端环境），放弃记录
        }
    }

    private static void logWithStack(String line, Throwable t) {
        try {
            Log.w(TAG, line, t);
        } catch (Throwable ignored) {
            try {
                Log.w(TAG, line);
            } catch (Throwable ignored2) {
                // 完全不可用
            }
        }
    }

    /** 取一行错误摘要（避免异常消息过长刷屏） */
    private static String shortMsg(Throwable t) {
        if (t == null) return "null";
        String m = t.getMessage();
        if (m == null || m.isEmpty()) return t.getClass().getSimpleName();
        String one = m.replace('\n', ' ').trim();
        return one.length() > 180 ? one.substring(0, 180) + "…" : one;
    }

    /**
     * 给用户看的提示文案。
     *
     * <p>调用方在需要向用户报错时使用；返回 null 表示这种情况不该打扰用户
     * （如用户主动取消）。</p>
     *
     * @param action 动作名，如 "复制"、"删除"，用于拼成"复制失败：没有权限"
     */
    public static String userMessage(String action, Throwable t) {
        Kind kind = classify(t);
        switch (kind) {
            case CANCELLED:
                return null;
            case PERMISSION:
                return action + "失败：没有访问权限";
            case NOT_FOUND:
                return action + "失败：文件不存在（可能已被移动或删除）";
            case CONFLICT:
                return action + "失败：目标已存在或无法覆盖";
            case NO_SPACE:
                return action + "失败：存储空间不足";
            case NETWORK:
                return action + "失败：网络连接异常";
            case CORRUPT:
                return action + "失败：文件已损坏";
            case IO:
                return action + "失败：读写错误";
            default:
                return action + "失败";
        }
    }
}
