package com.aliya.hyfilemgr.update;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;

/**
 * 更新包下载的纯逻辑：范围计算、进度判断、SHA-256 校验。
 *
 * <p><b>为什么抽出来</b>：这三件事都是纯计算（不碰网络、不碰 Android API），
 * 抽出来就能在 JVM 上单测 —— 「断点续传的分段边界」「已有半截文件比服务器
 * 全量还大时怎么办」「清单里的 sha256 与文件不符时要拒绝」这些边界情况
 * 用手工试错太难覆盖。</p>
 *
 * <p><b>为什么有断点续传</b>：更新包 5~7 MB，手机网络在弱网/切网时很容易断。
 * 旧实现每次失败都从 0 重下（而且失败前已下载的字节白白扔掉）。
 * 现在把已下载部分留在 cacheDir 的 {@code update_<ver>.apk.part}，
 * 下次用 {@code Range: bytes=<已有>-} 续传；服务器不支持 Range（返 200）
 * 时退回整包覆盖 —— 不会把半截文件当完整包。</p>
 */
public final class UpdateDownload {

    private UpdateDownload() {}

    /** 下载结果的状态 */
    public enum Status {
        /** 完整下载（无论是一次性还是续传拼完） */
        OK,
        /** 服务器忽略 Range，需要重下全量 */
        NEED_FULL,
        /** 服务端返回了范围外/越界的响应 */
        BAD_RANGE,
        /** 失败（网络/IO） */
        FAILED
    }

    /** 服务器对 Range 请求的响应类型 */
    public static final class RangePlan {
        public final boolean resume;        // true = 追加到已有文件
        public final long startByte;        // 追加起点（resume=false 时为 0）
        public final String reason;         // 给人看的理由（日志/排查）

        public RangePlan(boolean resume, long startByte, String reason) {
            this.resume = resume;
            this.startByte = startByte;
            this.reason = reason;
        }
    }

    /**
     * 根据「本地已下载字节数」和「HTTP 响应码 / Content-Range」决定怎么处理响应。
     *
     * <p><b>为什么不能只看状态码</b>：有的 CDN/代理对 Range 请求返回 200，
     * 但内容其实是从头开始的整包；此时如果直接 append 就会把文件拼坏。
     * 所以必须看 {@code Content-Range} 的起止，确认起止与期望一致（且返回的是 206）。</p>
     *
     * @param already  本地已有字节数（0 = 没下过）
     * @param httpCode HTTP 状态码
     * @param contentRange Content-Range 响应头（可为 null）
     */
    public static RangePlan plan(long already, int httpCode, String contentRange) {
        if (already <= 0) {
            // 没旧文件：任何 2xx 都当作从 0 开始的整包
            return new RangePlan(false, 0, "fresh (http=" + httpCode + ")");
        }
        if (httpCode == 206) {
            long[] r = parseContentRange(contentRange);
            if (r != null && r[0] == already) {
                return new RangePlan(true, already, "resume at " + already);
            }
            // 206 但起止对不上（服务器换了文件/代理乱给）→ 不能追加
            return new RangePlan(false, 0, "206 but content-range mismatch: " + contentRange);
        }
        if (httpCode == 200) {
            // 服务器忽略 Range，从头给了整包 → 覆盖写
            return new RangePlan(false, 0, "server ignored Range (200)");
        }
        if (httpCode == 416) {
            // 请求范围越界（本地文件可能比远端大，或文件已变）：从头来
            return new RangePlan(false, 0, "416 range not satisfiable");
        }
        return new RangePlan(false, 0, "http " + httpCode);
    }

    /**
     * 解析 {@code Content-Range: bytes 100-199/200} → {start, end, total}。
     * 解析不了返回 null。
     */
    public static long[] parseContentRange(String header) {
        if (header == null) return null;
        String h = header.trim();
        if (!h.startsWith("bytes ")) return null;
        h = h.substring(6);
        int slash = h.indexOf('/');
        if (slash <= 0) return null;
        String range = h.substring(0, slash);
        String totalStr = h.substring(slash + 1);
        int dash = range.indexOf('-');
        if (dash <= 0) return null;
        try {
            long start = Long.parseLong(range.substring(0, dash).trim());
            long end = Long.parseLong(range.substring(dash + 1).trim());
            long total = -1;   // '*' = 未知
            if (!"*".equals(totalStr.trim())) {
                total = Long.parseLong(totalStr.trim());
            }
            return new long[]{start, end, total};
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 续传时判断「已有文件是否已经完整」（例如上次下载完成了但没来得及改名）。
     *
     * @param already   已下载字节数
     * @param total     总字节数（0 = 未知）
     * @param expectedSha 清单里的 sha256（空 = 不校验）
     */
    public static boolean alreadyComplete(File partFile, long already, long total, String expectedSha) {
        if (partFile == null || !partFile.isFile() || partFile.length() <= 0) return false;
        if (total > 0 && partFile.length() != total) return false;
        if (expectedSha != null && !expectedSha.isEmpty()) {
            String got = sha256Hex(partFile);
            return got != null && got.equalsIgnoreCase(expectedSha.trim());
        }
        return total > 0;   // 无 sha 时只能靠总大小判断
    }

    /** 计算文件的 SHA-256（小写 hex）；失败返回 null */
    public static String sha256Hex(File f) {
        if (f == null || !f.isFile()) return null;
        InputStream in = null;
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            in = new FileInputStream(f);
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                sb.append(Character.forDigit((b >> 4) & 0xF, 16));
                sb.append(Character.forDigit(b & 0xF, 16));
            }
            return sb.toString();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (IOException ignored) { }
        }
    }

    /** 校验文件是否与清单 sha256 一致（空 sha = 通过） */
    public static boolean sha256Matches(File f, String expected) {
        if (expected == null || expected.isEmpty()) return true;
        String got = sha256Hex(f);
        return got != null && got.equalsIgnoreCase(expected.trim());
    }

    /** 给 {ver} 准备下载过程中的临时文件名（.part 阶段用；完成后改名为 .apk） */
    public static String partName(String ver) {
        return "update_" + ver + ".apk.part";
    }

    /** 最终 APK 文件名（与旧实现一致，clearUpdateApks/updateApkSize 都靠这个前缀） */
    public static String finalName(String ver) {
        return "update_" + ver + ".apk";
    }
}
