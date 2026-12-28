package com.aliya.hyfilemgr.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * {@link UpdateDownload} 的测试：Range 分段边界、Content-Range 解析、sha256 校验。
 *
 * <p>这些边界手工试错太难覆盖：断点续传一旦拼错字节，得到的 APK 装不上
 * （或更糟：装上的是坏包）；清单 sha256 不符时必须拒绝而不是「差不多就行」。</p>
 */
public class UpdateDownloadTest {

    // ── plan() ──

    @Test
    public void freshDownload_noRange() {
        // 本地没有 part：无论服务端回 200 还是 206，都从头写
        UpdateDownload.RangePlan p = UpdateDownload.plan(0, 200, null);
        assertFalse(p.resume);
        assertEquals(0, p.startByte);
        p = UpdateDownload.plan(0, 206, "bytes 0-99/100");
        assertFalse(p.resume);
    }

    @Test
    public void resumeWhen206StartsAtAlready() {
        UpdateDownload.RangePlan p =
                UpdateDownload.plan(1024, 206, "bytes 1024-2047/4096");
        assertTrue(p.resume);
        assertEquals(1024, p.startByte);
    }

    @Test
    public void noResumeWhen206StartMismatch() {
        // 代理给了奇怪的范围：起点对不上，绝不能追加（会把文件拼坏）
        UpdateDownload.RangePlan p =
                UpdateDownload.plan(1024, 206, "bytes 0-2047/4096");
        assertFalse(p.resume);
        assertEquals(0, p.startByte);
    }

    @Test
    public void noResumeWhen206HasNoContentRange() {
        UpdateDownload.RangePlan p = UpdateDownload.plan(1024, 206, null);
        assertFalse(p.resume);
    }

    @Test
    public void serverIgnoredRange200_restartFromZero() {
        UpdateDownload.RangePlan p = UpdateDownload.plan(1024, 200, null);
        assertFalse(p.resume);
        assertEquals(0, p.startByte);
    }

    @Test
    public void rangeNotSatisfiable416_restartFromZero() {
        // 本地 part 比远端新包还大（或文件已变）：从头来
        UpdateDownload.RangePlan p = UpdateDownload.plan(999999, 416, "bytes */1234");
        assertFalse(p.resume);
        assertEquals(0, p.startByte);
    }

    // ── parseContentRange() ──

    @Test
    public void parseContentRange_ok() {
        long[] r = UpdateDownload.parseContentRange("bytes 100-199/1000");
        assertNotNull(r);
        assertEquals(100, r[0]);
        assertEquals(199, r[1]);
        assertEquals(1000, r[2]);
    }

    @Test
    public void parseContentRange_unknownTotalIsMinusOne() {
        long[] r = UpdateDownload.parseContentRange("bytes 0-99/*");
        assertNotNull(r);
        assertEquals(-1, r[2]);
    }

    @Test
    public void parseContentRange_rejectsGarbage() {
        assertNull(UpdateDownload.parseContentRange(null));
        assertNull(UpdateDownload.parseContentRange(""));
        assertNull(UpdateDownload.parseContentRange("bytes */1000"));
        assertNull(UpdateDownload.parseContentRange("bytes abc-def/1000"));
        assertNull(UpdateDownload.parseContentRange("100-199/1000"));
    }

    // ── sha256 / 完整性 ──

    private static String hex(byte[] d) {
        StringBuilder sb = new StringBuilder();
        for (byte b : d) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static File writeTmp(String content) throws Exception {
        File f = File.createTempFile("updtest", ".bin");
        f.deleteOnExit();
        try (FileOutputStream o = new FileOutputStream(f)) {
            o.write(content.getBytes(StandardCharsets.UTF_8));
        }
        return f;
    }

    @Test
    public void sha256Hex_matchesJdkDigest() throws Exception {
        String text = "hello hy file manager";
        File f = writeTmp(text);
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        String want = hex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        assertEquals(want, UpdateDownload.sha256Hex(f));
    }

    @Test
    public void sha256Matches_isCaseInsensitive() throws Exception {
        String text = "abc";
        File f = writeTmp(text);
        String want = UpdateDownload.sha256Hex(f);
        assertTrue(UpdateDownload.sha256Matches(f, want.toUpperCase()));
        assertTrue(UpdateDownload.sha256Matches(f, "  " + want + "  "));
    }

    @Test
    public void sha256Matches_emptyExpectationPasses() throws Exception {
        File f = writeTmp("x");
        assertTrue(UpdateDownload.sha256Matches(f, ""));
        assertTrue(UpdateDownload.sha256Matches(f, null));
    }

    @Test
    public void sha256Matches_rejectsWrongDigest() throws Exception {
        File f = writeTmp("x");
        assertFalse(UpdateDownload.sha256Matches(f, "0000000000000000"));
    }

    @Test
    public void alreadyComplete_trueWhenSizeAndShaMatch() throws Exception {
        File f = writeTmp("complete payload");
        assertTrue(UpdateDownload.alreadyComplete(
                f, f.length(), f.length(), UpdateDownload.sha256Hex(f)));
    }

    @Test
    public void alreadyComplete_falseWhenSizeDiffers() throws Exception {
        File f = writeTmp("complete payload");
        assertFalse(UpdateDownload.alreadyComplete(f, f.length(), f.length() + 1, null));
    }

    @Test
    public void alreadyComplete_falseWhenShaDiffers() throws Exception {
        // 大小一样但内容不对（之前拼坏了）→ 不能当完整包
        File f = writeTmp("complete payload");
        assertFalse(UpdateDownload.alreadyComplete(f, f.length(), f.length(),
                "deadbeef"));
    }

    @Test
    public void alreadyComplete_falseWhenNoSizeAndNoSha() throws Exception {
        // 既没有清单 size 也没有 sha：无法确认完整 → 必须继续下载
        File f = writeTmp("partial");
        assertFalse(UpdateDownload.alreadyComplete(f, f.length(), 0L, ""));
    }

    @Test
    public void alreadyComplete_falseWhenFileMissing() {
        File missing = new File("/nonexistent/hy-update-test.part");
        assertFalse(UpdateDownload.alreadyComplete(missing, 100, 100, null));
    }

    // ── 命名 ──

    @Test
    public void namesKeepApkPrefixAndPartSuffix() {
        assertEquals("update_1.0.11.apk.part", UpdateDownload.partName("1.0.11"));
        assertEquals("update_1.0.11.apk", UpdateDownload.finalName("1.0.11"));
    }
}
