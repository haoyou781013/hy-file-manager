package com.aliya.hyfilemgr.sidebar;

import android.content.Context;
import android.content.UriPermission;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.DocumentsContract;

import com.aliya.hyfilemgr.diag.FsDiag;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

/**
 * 枚举应用已获得的 SAF 持久授权，并尽量映射回真实路径。
 *
 * <p>从 {@code FileManagerModule.listGrantedMounts} 搬出。原来的返回值是
 * {@code String[]}，靠 {@code m[0]}/{@code m[2]}/{@code m[3]} 这样的下标取字段 ——
 * 现在换成 {@link Grant}，字段名自己会说话。</p>
 *
 * <p><b>为什么映射路径这件事这么绕</b>：SAF 的 docId 是「卷标识:卷内路径」，
 * 但不同的 provider 给出的编码程度不一致。系统文件管理器的 docId 是解码后明文，
 * Termux 这类则保留 {@code %2F}。查 DISPLAY_NAME 时必须用**编码态**的 treeId
 * 拼 uri，否则 provider 匹配不上（Termux 显示名一直回退 "home" 的根因）。</p>
 */
public final class SafMounts {

    /** 一条已授权目录 */
    public static final class Grant {
        public String name;
        /** 显示用路径；无法映射成真实路径时是 uri 字符串 */
        public String displayPath;
        /** 真实路径可读 → 可直接切窗格进入 */
        public boolean enterable;
        /** 原始 content:// uri。删除授权、交给系统文件管理器都必须用它 */
        public String uri;
    }

    /** 扫描结果：条目 + 首个异常（诊断用，null 表示无异常） */
    public static final class Scan {
        public final List<Grant> grants = new ArrayList<>();
        public String error;
    }

    private SafMounts() {}

    public static Scan list(Context ctx) {
        Scan scan = new Scan();
        try {
            List<UriPermission> perms = ctx.getContentResolver().getPersistedUriPermissions();
            if (perms == null) return scan;
            for (UriPermission up : perms) {
                try {
                    // 单项异常不中断整体：一个坏 uri 不该让整个授权列表消失
                    Grant g = toGrant(ctx, up);
                    if (g != null) scan.grants.add(g);
                } catch (Throwable t) {
                    if (scan.error == null) scan.error = String.valueOf(t);
                }
            }
        } catch (Throwable t) {
            scan.error = String.valueOf(t);
        }
        return scan;
    }

    /** 单个授权 → Grant；不适用的授权（无读权限、无 uri、无 docId）返回 null */
    private static Grant toGrant(Context ctx, UriPermission up) {
        if (up == null || !up.isReadPermission()) return null;
        Uri uri = up.getUri();
        if (uri == null) return null;

        String docId = null;
        // isTreeUri / getTreeDocumentId 需 API 24；低版本一律按普通 document uri 处理
        if (Build.VERSION.SDK_INT >= 24 && DocumentsContract.isTreeUri(uri)) {
            docId = DocumentsContract.getTreeDocumentId(uri);
        } else if (DocumentsContract.isDocumentUri(ctx, uri)) {
            docId = DocumentsContract.getDocumentId(uri);
        }
        if (docId == null) return null;

        String base = Environment.getExternalStorageDirectory().getAbsolutePath();
        String path = null;
        if (docId.startsWith("primary")) {
            // primary:xxx → /storage/emulated/0/xxx
            String seg = docId.substring("primary".length());
            while (seg.startsWith(":")) seg = seg.substring(1);
            path = seg.isEmpty() ? base : base + "/" + decodeDocPath(seg);
        }

        String name = queryDisplayName(ctx, uri);
        if (name == null || name.isEmpty()) {
            // 回退：解 docId 取末段
            String decoded = decodeDocPath(docId);
            int slash = decoded.lastIndexOf('/');
            name = slash >= 0 ? decoded.substring(slash + 1) : decoded;
            if (name == null || name.isEmpty()) name = docId;
        }
        if (path != null && path.equals(base)) {
            name = "存储根目录"; // primary 根
        }

        String displayPath = path;
        boolean enterable = path != null;
        if (displayPath == null) {
            String dec = decodeDocPath(docId);
            if (dec != null && !dec.isEmpty()) {
                int ci = dec.indexOf(':');
                if (ci > 0) {
                    // 卷号:路径（如 BA73-022B:DCIM）→ /storage/卷号/路径
                    String vol = dec.substring(0, ci);
                    String seg = dec.substring(ci + 1);
                    displayPath = "/storage/" + vol + (seg.isEmpty() ? "" : "/" + seg);
                } else {
                    // 已是绝对路径（如 /data/data/com.termux/files/home）
                    displayPath = dec;
                }
            }
            if (displayPath == null) displayPath = uri.toString();
            // MT 行为：真实路径可读就直接进入
            try {
                File f = new File(displayPath);
                enterable = f.isDirectory() && f.canRead();
            } catch (Throwable t) {
                enterable = false;
            }
        }

        Grant g = new Grant();
        g.name = name;
        g.displayPath = displayPath;
        g.enterable = enterable;
        g.uri = uri.toString();
        return g;
    }

    /** 查 provider 的 DISPLAY_NAME；失败返回 null（调用方回退到 docId 末段） */
    private static String queryDisplayName(Context ctx, Uri uri) {
        try {
            Uri docUri;
            if (Build.VERSION.SDK_INT >= 24 && DocumentsContract.isTreeUri(uri)) {
                // 必须用编码态 treeId 拼：buildDocumentUriUsingTree 会二次编码
                // （%2F → %252F），而 getTreeDocumentId 返回的是已解码明文，
                // 直接拼会让 uri 分段错乱。
                String auth = uri.getAuthority();
                String us = uri.toString();
                int ti = us.indexOf("/tree/");
                String encTree = ti >= 0 ? us.substring(ti + "/tree/".length()) : null;
                docUri = encTree != null && !encTree.isEmpty()
                        ? Uri.parse("content://" + auth + "/tree/" + encTree
                                + "/document/" + encTree)
                        : uri;
            } else {
                docUri = uri;
            }
            Cursor c = ctx.getContentResolver().query(docUri,
                    new String[]{DocumentsContract.Document.COLUMN_DISPLAY_NAME},
                    null, null, null);
            if (c == null) return null;
            try {
                if (c.moveToFirst()) {
                    String dn = c.getString(0);
                    if (dn != null && !dn.isEmpty()) return dn;
                }
            } finally {
                c.close();
            }
        } catch (Throwable t) {
            FsDiag.swallowQuiet("SafMounts.queryDisplayName", t);
        }
        return null;
    }

    /**
     * docId 里的路径片段解码。
     *
     * <p>保持与原实现一致（{@code Uri.decode}）。注意这里存在二次解码问题：
     * 系统 provider 返回的 docId 通常已是明文，对含字面 {@code %} 的目录名
     * 会解错。属已知遗留，单独修，不在本次搬家中改行为。</p>
     */
    private static String decodeDocPath(String s) {
        try {
            return Uri.decode(s);
        } catch (Throwable t) {
            return s;
        }
    }
}
