package com.aliya.hyfilemgr.update;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 版本清单的获取、解析与下载地址推导。
 *
 * <p>从 {@code FileManagerModule} 抽出的第二块。原先这套逻辑和「更新页 UI」
 * 混在一起，但两者关注点不同：这里是「从哪个源拿版本、怎么挑最新、从哪下」，
 * 那边是「怎么把结果画出来」。</p>
 *
 * <p>关键取舍：{@link #parse(String)} 做成不碰网络的纯函数，这样「多个源
 * 各有一份清单、版本号参差不齐时选哪个」这种容易出错的判断可以在 JVM 上测，
 * 不必装机点「检查更新」。</p>
 */
public final class UpdateFeed {

    /** 仓库主页。供模块拼接「关于」页链接，避免两处各写一份 */
    public static final String REPO_GITHUB =
            "https://github.com/haoyou781013/hy-file-manager";

    /**
     * 清单地址，按顺序尝试，任一成功即停。
     *
     * <p>顺序有讲究：Gitee 平时最快；jsDelivr 与 gh-proxy 是镜像，作为
     * Gitee 抽风时的兜底；raw.githubusercontent 在部分网络下直连不通，放最后。</p>
     */
    private static final String[] MANIFEST_URLS = {
            "https://gitee.com/haoyou781/hy-file-manager/raw/master/versions.json",
            "https://cdn.jsdelivr.net/gh/haoyou781013/hy-file-manager@main/versions.json",
            "https://gh-proxy.com/https://raw.githubusercontent.com"
                    + "/haoyou781013/hy-file-manager/main/versions.json",
            "https://raw.githubusercontent.com/haoyou781013/hy-file-manager/main/versions.json",
    };

    private static final String TAG = "HyUpdate";

    private UpdateFeed() {}

    /** 清单里的一个版本条目 */
    public static final class UpdateInfo {
        public String ver;
        public int code;
        public String date;
        public String body;
        public String apkUrl;
    }

    /**
     * 依次尝试各清单源；返回第一个「解析出有效版本」的结果。
     *
     * @param userAgent 请求头里的标识，通常是 {@code HYFileManager/<版本名>}
     * @return 最新版本；全部失败返回 null
     */
    public static UpdateInfo fetch(String userAgent) {
        for (String url : MANIFEST_URLS) {
            InputStream in = null;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(15000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", userAgent);
                conn.setInstanceFollowRedirects(true);
                if (conn.getResponseCode() != 200) continue;
                in = conn.getInputStream();
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
                String json = new String(bos.toByteArray(), StandardCharsets.UTF_8);
                UpdateInfo best = parse(json);
                if (best == null) {
                    android.util.Log.w(TAG, "清单解析失败 " + url);
                    continue;
                }
                if (best.code > 0) return best;
            } catch (Throwable t) {
                android.util.Log.w(TAG, "拉取失败 " + url, t);
            } finally {
                if (in != null) try { in.close(); } catch (Throwable ignored) { }
                if (conn != null) try { conn.disconnect(); } catch (Throwable ignored) { }
            }
        }
        return null;
    }

    /**
     * 解析清单文本，挑 {@code versionCode} 最大的一项。
     *
     * <p><b>为什么按 versionCode 而不是数组顺序</b>：清单是手工维护的，
     * 补发旧版时可能被插到中间甚至末尾。以前有过「发了新版但清单顺序写反，
     * 客户端一直认为已是最新」的问题，所以这里只认 versionCode。</p>
     *
     * <p>纯函数：不联网、不读文件、不碰 Android API，可直接单测。</p>
     *
     * @return 最新版本；JSON 非法、无 versions 数组或数组为空时返回 null
     */
    static UpdateInfo parse(String json) {
        if (json == null || json.isEmpty()) return null;
        try {
            JSONArray arr = new JSONObject(json).optJSONArray("versions");
            if (arr == null || arr.length() == 0) return null;
            UpdateInfo best = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                UpdateInfo it = new UpdateInfo();
                it.ver = o.optString("ver", "");
                it.code = o.optInt("versionCode", 0);
                it.date = o.optString("publishedAt", "");
                it.body = o.optString("body", "");
                it.apkUrl = o.optString("apkUrl", "");
                if (best == null || it.code > best.code) best = it;
            }
            return best;
        } catch (Throwable t) {
            // 保持纯函数：这里不写日志（android.util.Log 在 JVM 单测里会抛
            // "not mocked"）。解析失败由调用方 fetch 负责记录。
            return null;
        }
    }

    /**
     * 组装下载源顺序：清单里的 apkUrl（Gitee，实测最快）→ gh-proxy 代理 → GitHub 原始。
     *
     * <p>apkUrl 指向 Gitee；后两个是 GitHub Release 的同一份文件，用于
     * Gitee 不可达时兜底。</p>
     */
    public static List<String> buildDownloadSources(UpdateInfo info) {
        List<String> list = new ArrayList<>();
        String ghName = "HYFileManager-" + info.ver + ".apk";
        if (info.apkUrl != null && !info.apkUrl.isEmpty() && info.apkUrl.startsWith("http")) {
            list.add(info.apkUrl);
        }
        String ghUrl = REPO_GITHUB + "/releases/download/v" + info.ver + "/" + ghName;
        list.add("https://gh-proxy.com/" + ghUrl);
        list.add(ghUrl);
        return list;
    }
}
