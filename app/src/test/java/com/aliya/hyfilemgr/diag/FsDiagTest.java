package com.aliya.hyfilemgr.diag;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.io.FileNotFoundException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.file.AccessDeniedException;
import java.nio.file.NoSuchFileException;

/**
 * {@link FsDiag} 的单元测试。
 *
 * <p>重点是分类的边界情况 —— Android 的文件异常经常被包装，
 * 类型判断会失效，必须靠消息兜底。这些分支不测就容易误分类。</p>
 */
public class FsDiagTest {

    // ══════════ 精确类型匹配 ══════════

    @Test
    public void securityException_isPermission() {
        assertEquals(FsDiag.Kind.PERMISSION,
                FsDiag.classify(new SecurityException("denied")));
    }

    @Test
    public void accessDenied_isPermission() {
        assertEquals(FsDiag.Kind.PERMISSION,
                FsDiag.classify(new AccessDeniedException("/sdcard/x")));
    }

    @Test
    public void noSuchFile_isNotFound() {
        assertEquals(FsDiag.Kind.NOT_FOUND,
                FsDiag.classify(new NoSuchFileException("/sdcard/x")));
    }

    @Test
    public void unknownHost_isNetwork() {
        assertEquals(FsDiag.Kind.NETWORK,
                FsDiag.classify(new UnknownHostException("example.com")));
    }

    @Test
    public void connectException_isNetwork() {
        assertEquals(FsDiag.Kind.NETWORK,
                FsDiag.classify(new ConnectException("refused")));
    }

    @Test
    public void socketTimeout_isNetwork() {
        // SocketTimeoutException 继承 InterruptedIOException，
        // 若判断顺序错了会被误判成 CANCELLED
        assertEquals(FsDiag.Kind.NETWORK,
                FsDiag.classify(new SocketTimeoutException("timeout")));
    }

    @Test
    public void interruptedIo_isCancelled() {
        assertEquals(FsDiag.Kind.CANCELLED,
                FsDiag.classify(new InterruptedIOException("interrupted")));
    }

    // ══════════ FileNotFoundException 的歧义 ══════════

    @Test
    public void fileNotFound_eacces_isPermission() {
        // Android 上用 EACCES 抛 FileNotFoundException 是常见行为，
        // 直接归为 NOT_FOUND 会误导用户以为文件丢了
        assertEquals(FsDiag.Kind.PERMISSION,
                FsDiag.classify(new FileNotFoundException("/sdcard/x: EACCES (Permission denied)")));
    }

    @Test
    public void fileNotFound_plain_isNotFound() {
        assertEquals(FsDiag.Kind.NOT_FOUND,
                FsDiag.classify(new FileNotFoundException("/sdcard/x: ENOENT")));
    }

    // ══════════ IOException 按消息细分 ══════════

    @Test
    public void io_noSpace_isNoSpace() {
        assertEquals(FsDiag.Kind.NO_SPACE,
                FsDiag.classify(new IOException("write failed: ENOSPC (No space left on device)")));
    }

    @Test
    public void io_eacces_isPermission() {
        assertEquals(FsDiag.Kind.PERMISSION,
                FsDiag.classify(new IOException("open failed: EACCES")));
    }

    @Test
    public void io_enoent_isNotFound() {
        assertEquals(FsDiag.Kind.NOT_FOUND,
                FsDiag.classify(new IOException("stat failed: ENOENT")));
    }

    @Test
    public void io_eexist_isConflict() {
        assertEquals(FsDiag.Kind.CONFLICT,
                FsDiag.classify(new IOException("mkdir failed: EEXIST")));
    }

    @Test
    public void io_ebusy_isConflict() {
        assertEquals(FsDiag.Kind.CONFLICT,
                FsDiag.classify(new IOException("EBUSY")));
    }

    @Test
    public void io_generic_isIo() {
        assertEquals(FsDiag.Kind.IO,
                FsDiag.classify(new IOException("read failed")));
    }

    // ══════════ RuntimeException 包装的兜底 ══════════

    @Test
    public void runtimeWrapped_enospc_isNoSpace() {
        assertEquals(FsDiag.Kind.NO_SPACE,
                FsDiag.classify(new RuntimeException("java.io.IOException: ENOSPC")));
    }

    @Test
    public void runtimeWrapped_eacces_isPermission() {
        assertEquals(FsDiag.Kind.PERMISSION,
                FsDiag.classify(new RuntimeException("EPERM: operation not permitted")));
    }

    @Test
    public void runtimeWrapped_cancelled_isCancelled() {
        assertEquals(FsDiag.Kind.CANCELLED,
                FsDiag.classify(new RuntimeException("task cancelled by user")));
    }

    @Test
    public void null_isUnknown() {
        assertEquals(FsDiag.Kind.UNKNOWN, FsDiag.classify(null));
    }

    @Test
    public void plainException_isUnknown() {
        assertEquals(FsDiag.Kind.UNKNOWN, FsDiag.classify(new Exception("???")));
    }

    // ══════════ 用户提示文案 ══════════

    @Test
    public void userMessage_cancelled_isNull() {
        // 用户主动取消不该弹提示
        assertNull(FsDiag.userMessage("复制", new InterruptedIOException("cancelled")));
    }

    @Test
    public void userMessage_permission_mentionsPermission() {
        String msg = FsDiag.userMessage("删除", new SecurityException());
        assertEquals("删除失败：没有访问权限", msg);
    }

    @Test
    public void userMessage_noSpace_mentionsSpace() {
        String msg = FsDiag.userMessage("复制", new IOException("ENOSPC"));
        assertEquals("复制失败：存储空间不足", msg);
    }

    @Test
    public void userMessage_unknown_hasAction() {
        String msg = FsDiag.userMessage("重命名", new Exception("weird"));
        assertEquals("重命名失败", msg);
    }

    // ══════════ swallow 不抛异常 ══════════

    @Test
    public void swallow_doesNotThrow() {
        // 诊断方法本身绝不能抛异常，否则会把"静默继续"变成"崩溃"
        FsDiag.swallow("测试场景", new IOException("boom"));
        FsDiag.swallow("测试场景", null);
        FsDiag.swallowQuiet("高频场景", new IOException("boom"));
        FsDiag.swallowQuiet("高频场景", null);
    }
}
