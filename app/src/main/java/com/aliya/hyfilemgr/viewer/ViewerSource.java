package com.aliya.hyfilemgr.viewer;

import android.content.Context;
import android.net.Uri;

import com.aliya.hyfilemgr.archive.ZipCache;

import java.io.File;
import java.util.Locale;

/**
 * 查看器里一张图的来源描述。
 *
 * <p>文件管理器看到的「一张图」有五种来路，而相册类应用通常只有一种：</p>
 * <ul>
 *   <li>真实文件路径（普通浏览）</li>
 *   <li>SAF 的 {@code content://}（授权目录）</li>
 *   <li>压缩包内条目 {@code zip://<包路径>/<条目>}（需要先解到缓存）</li>
 * </ul>
 *
 * <p>把它们收成一个类型，页面层就只需要问「能不能删」「怎么给解码器」，
 * 不用到处判断字符串前缀。参考 Fossify Gallery 的 Medium 模型。</p>
 */
public final class ViewerSource {

    /** 与 FileManagerModule.PREFIX_ZIP 保持一致 */
    public static final String ZIP_PREFIX = "zip://";

    public enum Kind { FILE, URI, ZIP }

    /** 原始字符串，用于结果回传（删除/设背景都要原样交回主界面） */
    public final String raw;
    public final Kind kind;
    public final String displayName;

    private ViewerSource(String raw, Kind kind, String displayName) {
        this.raw = raw;
        this.kind = kind;
        this.displayName = displayName;
    }

    public static ViewerSource of(String raw) {
        String s = raw == null ? "" : raw;
        Kind kind;
        if (s.startsWith(ZIP_PREFIX)) {
            kind = Kind.ZIP;
        } else if (s.startsWith("content://")) {
            kind = Kind.URI;
        } else {
            kind = Kind.FILE;
        }
        return new ViewerSource(s, kind, nameOf(s, kind));
    }

    /** 只有真实文件才能删除 / 设为背景；zip 条目与 SAF uri 不行 */
    public boolean isEditable() {
        return kind == Kind.FILE;
    }

    public boolean isGif() {
        return displayName.toLowerCase(Locale.ROOT).endsWith(".gif");
    }

    /**
     * 交给解码器的地址。
     *
     * <p>ZIP 会先解到缓存目录（失败返回 null）；URI 原样返回 ——
     * SSIV 与 BitmapFactory 都能通过 ContentResolver 打开 content://，
     * 不必先复制一份。</p>
     */
    public String resolvable(Context ctx) {
        if (kind != Kind.ZIP) return raw;
        String[] parts = ZipCache.splitVirtual(raw);
        if (parts == null) return null;
        return ZipCache.extractPath(ctx, ZipCache.DIR_VIEW, parts[0], parts[1]);
    }

    /** 能表示成 Uri 的地址（ZIP 解出后是 file://）；失败返回 null */
    public Uri asUri(Context ctx) {
        String path = resolvable(ctx);
        if (path == null) return null;
        if (path.startsWith("content://")) return Uri.parse(path);
        return Uri.fromFile(new File(path));
    }

    // ── 显示名 ──

    private static String nameOf(String raw, Kind kind) {
        if (raw.isEmpty()) return "图片";
        if (kind == Kind.ZIP) {
            String[] parts = ZipCache.splitVirtual(raw);
            if (parts != null && parts[1] != null) {
                String entry = parts[1];
                int slash = entry.lastIndexOf('/');
                return slash >= 0 ? entry.substring(slash + 1) : entry;
            }
            // 拆分失败时退回原串末段
            int slash = raw.lastIndexOf('/');
            return slash >= 0 ? raw.substring(slash + 1) : raw;
        }
        if (kind == Kind.URI) return "图片";
        return new File(raw).getName();
    }
}
