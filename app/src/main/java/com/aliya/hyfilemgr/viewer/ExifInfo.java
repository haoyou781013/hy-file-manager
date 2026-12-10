package com.aliya.hyfilemgr.viewer;

import android.content.Context;
import android.graphics.BitmapFactory;
import android.net.Uri;

import androidx.exifinterface.media.ExifInterface;

import java.io.File;
import java.io.InputStream;
import java.util.Locale;

/**
 * 从图片里读出可读的元信息，供查看器的信息层显示。
 *
 * <p>参考 Aves 的信息层：分辨率、大小、拍摄参数、拍摄时间、定位。
 * 读取失败的部分整行省略，不留「未知」占位 —— 相册里大量图片
 * 是截图或下载图，本来就没有相机参数。</p>
 */
public final class ExifInfo {

    private ExifInfo() {}

    public static String describe(Context ctx, ViewerSource src) {
        if (src == null) return "";
        StringBuilder sb = new StringBuilder();

        String path = src.resolvable(ctx);
        if (path == null) return "无法读取";

        // ── 像素尺寸（只读头，不整张解码） ──
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        try {
            if (src.kind == ViewerSource.Kind.URI) {
                try (InputStream in = ctx.getContentResolver().openInputStream(Uri.parse(path))) {
                    BitmapFactory.decodeStream(in, null, bounds);
                }
            } else {
                BitmapFactory.decodeFile(path, bounds);
            }
        } catch (Throwable ignored) {
        }
        if (bounds.outWidth > 0) {
            sb.append("尺寸  ").append(bounds.outWidth).append(" × ").append(bounds.outHeight);
            if (bounds.outMimeType != null) sb.append("  (").append(bounds.outMimeType).append(')');
            sb.append('\n');
        }

        // ── 文件大小 ──
        if (src.kind != ViewerSource.Kind.URI) {
            File f = new File(path);
            if (f.exists()) {
                sb.append("大小  ").append(readableSize(f.length())).append('\n');
            }
        }

        // ── EXIF ──
        ExifInterface exif = null;
        try {
            if (src.kind == ViewerSource.Kind.URI) {
                // InputStream 必须显式关闭：ExifInterface(InputStream) 不会替你关，
                // 每次打开信息层都漏一个 fd
                try (java.io.InputStream is =
                             ctx.getContentResolver().openInputStream(Uri.parse(path))) {
                    if (is != null) exif = new ExifInterface(is);
                }
            } else {
                exif = new ExifInterface(path);
            }
        } catch (Throwable ignored) {
        }

        if (exif != null) {
            String make = join(exif.getAttribute(ExifInterface.TAG_MAKE),
                    exif.getAttribute(ExifInterface.TAG_MODEL));
            if (!make.isEmpty()) sb.append("相机  ").append(make).append('\n');

            String date = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL);
            if (date == null) date = exif.getAttribute(ExifInterface.TAG_DATETIME);
            if (date != null && !date.isEmpty()) sb.append("拍摄  ").append(date).append('\n');

            String exposure = buildExposure(exif);
            if (!exposure.isEmpty()) sb.append("曝光  ").append(exposure).append('\n');

            String lens = exif.getAttribute(ExifInterface.TAG_LENS_MODEL);
            if (lens != null && !lens.isEmpty()) sb.append("镜头  ").append(lens).append('\n');

            float[] latLng = new float[2];
            if (exif.getLatLong(latLng)) {
                sb.append("位置  ")
                        .append(String.format(Locale.US, "%.5f, %.5f", latLng[0], latLng[1]))
                        .append('\n');
            }

            int orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            if (orientation != ExifInterface.ORIENTATION_NORMAL
                    && orientation != ExifInterface.ORIENTATION_UNDEFINED) {
                sb.append("方向  ").append(orientationName(orientation)).append('\n');
            }
        }

        // ── 来源 ──
        sb.append("来源  ").append(kindName(src.kind));
        if (src.kind == ViewerSource.Kind.URI) {
            sb.append('\n').append(src.raw);
        } else {
            sb.append('\n').append(path);
        }
        return sb.toString().trim();
    }

    private static String buildExposure(ExifInterface exif) {
        StringBuilder sb = new StringBuilder();
        String fNumber = exif.getAttribute(ExifInterface.TAG_F_NUMBER);
        if (fNumber != null) sb.append("f/").append(fNumber);
        String exposureTime = exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME);
        if (exposureTime != null) {
            try {
                double t = Double.parseDouble(exposureTime);
                if (sb.length() > 0) sb.append(" · ");
                sb.append(t >= 1 ? String.format(Locale.US, "%.1fs", t)
                        : "1/" + Math.round(1 / t) + "s");
            } catch (Throwable ignored) {
            }
        }
        String iso = exif.getAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY);
        if (iso != null) {
            if (sb.length() > 0) sb.append(" · ");
            sb.append("ISO ").append(iso);
        }
        String focal = exif.getAttribute(ExifInterface.TAG_FOCAL_LENGTH);
        if (focal != null) {
            if (sb.length() > 0) sb.append(" · ");
            try {
                // EXIF 里是 "35/10" 这样的分数
                String[] p = focal.split("/");
                double mm = p.length == 2 ? Double.parseDouble(p[0]) / Double.parseDouble(p[1])
                        : Double.parseDouble(focal);
                sb.append(String.format(Locale.US, "%.0fmm", mm));
            } catch (Throwable ignored) {
                sb.append(focal);
            }
        }
        return sb.toString();
    }

    private static String join(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        if (a.isEmpty()) return b.trim();
        if (b.isEmpty()) return a.trim();
        // 很多机器 model 已经包含品牌名，避免「Xiaomi Xiaomi 14」
        if (b.toLowerCase(Locale.ROOT).contains(a.toLowerCase(Locale.ROOT))) return b.trim();
        return a.trim() + " " + b.trim();
    }

    private static String kindName(ViewerSource.Kind kind) {
        switch (kind) {
            case URI: return "SAF 授权目录";
            case ZIP: return "压缩包内";
            default: return "本地文件";
        }
    }

    private static String orientationName(int orientation) {
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90: return "旋转 90°";
            case ExifInterface.ORIENTATION_ROTATE_180: return "旋转 180°";
            case ExifInterface.ORIENTATION_ROTATE_270: return "旋转 270°";
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: return "水平翻转";
            case ExifInterface.ORIENTATION_FLIP_VERTICAL: return "垂直翻转";
            case ExifInterface.ORIENTATION_TRANSPOSE: return "转置";
            case ExifInterface.ORIENTATION_TRANSVERSE: return "反转置";
            default: return "正常";
        }
    }

    private static String readableSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        double kb = bytes / 1024.0;
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb);
        double mb = kb / 1024.0;
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb);
        return String.format(Locale.US, "%.2f GB", mb / 1024.0);
    }
}
