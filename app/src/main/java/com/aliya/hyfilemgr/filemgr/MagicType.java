package com.aliya.hyfilemgr.filemgr;

import android.util.LruCache;

import java.io.File;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * 按文件内容（魔数）识别镜像 / 安装包变体 / 设计文件的真实类型。
 *
 * <p>扩展名只能算提示：boot.img、system.img、raw 分区镜像都叫 .img，
 * 但它们分别是 Android boot 头、ext4/f2fs 文件系统、GPT 磁盘；
 * 改名或没有扩展名时扩展名映射完全失效。</p>
 *
 * <p>读取量：文件头 64KB（ISO9660/UDF 的魔数在偏移 0x8001，必须读到 32KB 之后）
 * + 尾部 512 字节（DMG 的 koly、VHD 的 conectix 在尾部）。
 * 结果按 {@code path@mtime} 缓存，文件改动后自动失效。</p>
 */
public final class MagicType {

    public static final int CAT_UNKNOWN = 0;
    /** Android boot / recovery 镜像 */
    public static final int CAT_BOOT = 1;
    /** 磁盘 / 文件系统镜像 */
    public static final int CAT_DISK = 2;
    /** 光盘镜像 */
    public static final int CAT_OPTICAL = 3;
    /** 安装包变体（xapk/apks/aab） */
    public static final int CAT_BUNDLE = 4;
    /** 设计文件（psd/ai/sketch） */
    public static final int CAT_DESIGN = 5;

    public static final class Info {
        public final String label;
        public final int category;
        /** 属性页补充信息，可为 null */
        public final String detail;

        Info(String label, int category, String detail) {
            this.label = label;
            this.category = category;
            this.detail = detail;
        }
    }

    private static final LruCache<String, Info> CACHE = new LruCache<>(256);

    private MagicType() {}

    /** 只查缓存（主线程可用）；未识别返回 null */
    public static Info peek(String path, long mtime) {
        if (path == null) return null;
        return CACHE.get(path + "@" + mtime);
    }

    /** 识别并写缓存（请勿在主线程调用：会读文件） */
    public static Info probe(String path, long mtime) {
        if (path == null) return null;
        String key = path + "@" + mtime;
        Info cached = CACHE.get(key);
        if (cached != null) return cached;
        Info info = detect(new File(path));
        if (info != null) CACHE.put(key, info);
        return info;
    }

    /** 按扩展名给类别（魔数未识别时的兜底，主线程安全） */
    public static int categoryByExt(String ext) {
        if (ext == null) return CAT_UNKNOWN;
        switch (ext) {
            case "iso":
            case "dmg":
                return CAT_OPTICAL;
            case "img":
            case "bin":
            case "raw":
            case "sparse":
            case "vmdk":
            case "vhd":
            case "vhdx":
            case "qcow2":
            case "vdi":
            case "wim":
            case "esd":
                return CAT_DISK;
            case "xapk":
            case "apks":
            case "aab":
            case "apkm":
                return CAT_BUNDLE;
            case "psd":
            case "ai":
            case "sketch":
                return CAT_DESIGN;
            default:
                return CAT_UNKNOWN;
        }
    }

    // ── 识别 ──

    private static Info detect(File f) {
        if (f == null || !f.isFile()) return null;
        byte[] head = read(f, 0, 64 * 1024);
        if (head == null || head.length < 16) return null;
        byte[] tail = read(f, Math.max(0, f.length() - 512), 512);

        // ① Android boot / recovery（"ANDROID!" 在偏移 0）
        //
        // ⚠ 偏移 8 是 kernel_size，不是 header 版本（设备实测：patched.img
        // 该字段为 0xCE9A8E ≈ 12.9MB）。header_version 在 v3/v4 才显式存在
        // （偏移 40），v0-v2 没有该字段 —— 不做版本判断，避免报错信息。
        if (starts(head, 0, "ANDROID!")) {
            long kernelSize = head.length >= 12 ? le32(head, 8) : 0;
            String detail = kernelSize > 0
                    ? String.format(java.util.Locale.US, "内核 %.1f MB",
                            kernelSize / 1048576.0)
                    : null;
            return new Info("Android boot 镜像", CAT_BOOT, detail);
        }
        // ② Android sparse
        if (head.length >= 4 && le32(head, 0) == 0x3AFF26EDL) {
            return new Info("Android sparse 镜像", CAT_DISK, null);
        }
        // ③ ext2/3/4（超级块偏移 0x438 的 0xEF53）
        if (head.length > 0x43A && le16(head, 0x438) == 0xEF53) {
            return new Info("ext 文件系统镜像", CAT_DISK, "magic 0xEF53");
        }
        // ④ f2fs（偏移 0x400）
        if (head.length > 0x404 && le32(head, 0x400) == 0xF2F52010L) {
            return new Info("f2fs 文件系统镜像", CAT_DISK, null);
        }
        // ⑤ GPT / MBR 磁盘
        if (head.length > 0x208 && starts(head, 0x200, "EFI PART")) {
            return new Info("GPT 磁盘镜像", CAT_DISK, null);
        }
        if (head.length > 0x1FE && (head[0x1FE] & 0xFF) == 0x55 && (head[0x1FF] & 0xFF) == 0xAA) {
            return new Info("MBR 磁盘镜像", CAT_DISK, null);
        }
        // ⑥ 光盘：ISO9660 / UDF（魔数都在 0x8001）
        if (head.length > 0x8006) {
            if (starts(head, 0x8001, "CD001")) {
                return new Info("ISO9660 光盘镜像", CAT_OPTICAL, null);
            }
            if (starts(head, 0x8001, "BEA01") || starts(head, 0x8001, "NSR02")
                    || starts(head, 0x8001, "NSR03") || starts(head, 0x8001, "TEA01")) {
                return new Info("UDF 光盘镜像", CAT_OPTICAL, null);
            }
        }
        // ⑦ squashfs
        if (starts(head, 0, "hsqs") || starts(head, 0, "sqsh")) {
            return new Info("squashfs 镜像", CAT_DISK, null);
        }
        // ⑧ 虚拟磁盘
        if (starts(head, 0, "KDMV")) return new Info("VMDK 虚拟磁盘", CAT_DISK, null);
        if (starts(head, 0, "vhdxfile")) return new Info("VHDX 虚拟磁盘", CAT_DISK, null);
        if (head.length >= 4 && (head[0] & 0xFF) == 'Q' && (head[1] & 0xFF) == 'F'
                && (head[2] & 0xFF) == 'I' && (head[3] & 0xFF) == 0xFB) {
            return new Info("qcow2 虚拟磁盘", CAT_DISK, null);
        }
        if (tail != null && starts(tail, 0, "conectix")) {
            return new Info("VHD 虚拟磁盘", CAT_DISK, null);
        }
        if (tail != null && starts(tail, 0, "koly")) {
            return new Info("DMG 磁盘镜像", CAT_OPTICAL, null);
        }
        // ⑨ WIM
        if (starts(head, 0, "MSWIM")) return new Info("WIM 镜像", CAT_DISK, null);
        // ⑩ Photoshop
        if (starts(head, 0, "8BPS")) return new Info("Photoshop 文档", CAT_DESIGN, null);
        // ⑪ PDF 系（AI）
        if (starts(head, 0, "%PDF")) {
            if (contains(head, Math.min(head.length, 4096), "Adobe Illustrator")) {
                return new Info("Illustrator 文档", CAT_DESIGN, null);
            }
            return new Info("PDF 文档", CAT_DESIGN, null);
        }
        // ⑫ zip 家族：xapk / apks / aab / sketch（靠包内特征文件区分）
        if (head.length > 4 && (head[0] & 0xFF) == 'P' && (head[1] & 0xFF) == 'K') {
            Info zipInfo = detectZipFamily(f);
            if (zipInfo != null) return zipInfo;
        }
        return null;
    }

    private static Info detectZipFamily(File f) {
        try (ZipFile zf = new ZipFile(f)) {
            boolean manifestJson = false, tocPb = false, bundleCfg = false, docJson = false;
            Enumeration<? extends ZipEntry> en = zf.entries();
            while (en.hasMoreElements()) {
                String n = en.nextElement().getName();
                if ("manifest.json".equalsIgnoreCase(n)) manifestJson = true;
                else if ("toc.pb".equalsIgnoreCase(n)) tocPb = true;
                else if ("base/manifest/AndroidManifest.xml".equalsIgnoreCase(n)
                        || "BundleConfig.pb".equalsIgnoreCase(n)) bundleCfg = true;
                else if ("document.json".equalsIgnoreCase(n)) docJson = true;
            }
            if (manifestJson && tocPb) return new Info("APKS 安装包", CAT_BUNDLE, null);
            if (tocPb) return new Info("APKS 安装包", CAT_BUNDLE, null);
            if (manifestJson) return new Info("XAPK 安装包", CAT_BUNDLE, null);
            if (bundleCfg) return new Info("AAB 安装包", CAT_BUNDLE, null);
            if (docJson) return new Info("Sketch 设计文件", CAT_DESIGN, null);
        } catch (Throwable ignored) {
        }
        return null;
    }

    // ── 工具 ──

    private static byte[] read(File f, long offset, int len) {
        try (RandomAccessFile raf = new RandomAccessFile(f, "r")) {
            long size = raf.length();
            if (offset < 0 || offset >= size) return null;
            int n = (int) Math.min(len, size - offset);
            byte[] buf = new byte[n];
            raf.seek(offset);
            raf.readFully(buf);
            return buf;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean starts(byte[] buf, int off, String ascii) {
        if (buf == null) return false;
        byte[] m = ascii.getBytes(StandardCharsets.US_ASCII);
        if (off < 0 || off + m.length > buf.length) return false;
        for (int i = 0; i < m.length; i++) {
            if (buf[off + i] != m[i]) return false;
        }
        return true;
    }

    private static boolean contains(byte[] buf, int limit, String ascii) {
        byte[] m = ascii.getBytes(StandardCharsets.US_ASCII);
        int max = Math.min(limit, buf.length) - m.length;
        for (int i = 0; i <= max; i++) {
            boolean hit = true;
            for (int k = 0; k < m.length; k++) {
                if (buf[i + k] != m[k]) { hit = false; break; }
            }
            if (hit) return true;
        }
        return false;
    }

    private static int le16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long le32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
                | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }
}
