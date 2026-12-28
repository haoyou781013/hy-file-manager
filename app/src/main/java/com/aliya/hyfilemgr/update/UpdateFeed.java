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
        /** APK 的 SHA-256（清单可缺；有则下载后必须校验） */
        public String sha256;
        /** APK 字节数（清单可缺；0 = 未知） */
        public long size;
        /**
         * 按 ABI 拆分的包：abi → 包信息（清单可缺；空 = 只有全量包）。
         * 例：{"arm64-v8a":"https://.../HYFileManager-1.0.11-arm64-v8a.apk"}
         *   或 {"arm64-v8a":{"url":"...","sha256":"...","size":5110950}}
         */
        public java.util.Map<String, ApkEntry> apks;
        /** 当前设备选中的 ABI（"universal" = 全量包） */
        public String chosenAbi;
        /** 当前设备应使用的包地址（已按 ABI 选好；无匹配时回退 apkUrl） */
        public String chosenUrl;
        /** 当前设备应使用的包 sha256（chosenUrl 对应的那份） */
        public String chosenSha256;
        /** 当前设备应使用的包大小（0 = 未知） */
        public long chosenSize;
    }

    /** 清单 apks 里的一项（单个 ABI 的包） */
    public static final class ApkEntry {
        public final String url;
        public final String sha256;
        public final long size;

        public ApkEntry(String url, String sha256, long size) {
            this.url = url == null ? "" : url;
            this.sha256 = sha256 == null ? "" : sha256;
            this.size = size;
        }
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
                // 可选字段：老清单没有，缺失时保持空/0，不影响其余逻辑
                it.sha256 = o.optString("sha256", "");
                it.size = o.optLong("size", 0L);
                // 可选字段：按 ABI 的包（{"arm64-v8a": "url"} 或 {"arm64-v8a": {"url":...,"sha256":...,"size":...}}）
                it.apks = new java.util.HashMap<>();
                JSONObject apkObj = o.optJSONObject("apks");
                if (apkObj != null) {
                    java.util.Iterator<String> ks = apkObj.keys();
                    while (ks.hasNext()) {
                        String k = ks.next();
                        Object raw = apkObj.opt(k);
                        if (raw instanceof JSONObject) {
                            JSONObject ao = (JSONObject) raw;
                            String u = ao.optString("url", "");
                            if (u.startsWith("http")) {
                                it.apks.put(k, new ApkEntry(u,
                                        ao.optString("sha256", ""), ao.optLong("size", 0L)));
                            }
                        } else {
                            String v = apkObj.optString(k, "");
                            if (v != null && v.startsWith("http")) {
                                it.apks.put(k, new ApkEntry(v, "", 0L));
                            }
                        }
                    }
                }
                // 默认（未选 ABI）→ 用全量包
                it.chosenAbi = "universal";
                it.chosenUrl = it.apkUrl;
                it.chosenSha256 = it.sha256;
                it.chosenSize = it.size;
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
     * 从设备支持的 ABI 列表里挑一个清单有提供的（顺序即优先级）。
     *
     * <p>arm64 机子一般报 [arm64-v8a, armeabi-v7a, armeabi]（Build.SUPPORTED_ABIS），
     * 先试 arm64-v8a；清单只有 armeabi-v7a 时退而求其次用它 —— 否则老机子
     * 就下不到任一分包了。都没有就返 "universal"（走全量包）。</p>
     */
    public static String pickAbi(UpdateInfo info, String[] abis) {
        if (info == null || info.apks == null || info.apks.isEmpty()) return "universal";
        if (abis != null) {
            for (String a : abis) {
                if (a != null && info.apks.containsKey(a)) return a;
            }
        }
        return "universal";
    }

    /**
     * 按当前设备的 ABI 从 {@code apks} 里挑一份包，写回 {@link UpdateInfo#chosenUrl
     * chosenUrl / chosenSha256 / chosenSize / chosenAbi}。
     *
     * <p>没匹配到 ABI 时回退「universal」→ 再回退 apkUrl（老清单只有全量包）。
     * 纯函数（不碰 Android API），可直接单测。</p>
     *
     * @param abi 设备首选 ABI，例如 {@code Build.SUPPORTED_ABIS[0]}
     */
    public static void selectForAbi(UpdateInfo info, String abi) {
        if (info == null) return;
        info.chosenAbi = "universal";
        info.chosenUrl = info.apkUrl == null ? "" : info.apkUrl;
        info.chosenSha256 = info.sha256 == null ? "" : info.sha256;
        info.chosenSize = info.size;
        if (abi == null || abi.isEmpty() || info.apks == null || info.apks.isEmpty()) return;

        ApkEntry e = info.apks.get(abi);
        if (e != null) {
            info.chosenAbi = abi;
        } else {
            e = info.apks.get("universal");
            if (e == null) return;   // 没有匹配的 ABI，也没有 universal → 保留 apkUrl
        }
        info.chosenUrl = e.url;
        info.chosenSha256 = e.sha256;
        info.chosenSize = e.size;
    }

    /**
     * GitHub Release 附件名：全量包 {@code HYFileManager-<ver>.apk}，
     * 分包 {@code HYFileManager-<ver>-<abi>.apk}。
     */
    public static String releaseAssetName(String ver, String abi) {
        String base = "HYFileManager-" + ver;
        if (abi == null || abi.isEmpty() || "universal".equals(abi)) return base + ".apk";
        return base + "-" + abi + ".apk";
    }

    /**
     * 组装下载源顺序：清单里选中的包地址（Gitee，实测最快）→ gh-proxy 代理 → GitHub 原始。
     *
     * <p>用 {@link UpdateInfo#chosenUrl} 而不是 apkUrl：分 ABI 后要让 arm64 设备
     * 下 arm64 那份（少 1.96 MB）。后两个是 GitHub Release 的同一份文件，
     * 按 {@link #releaseAssetName} 拼名，用于 Gitee 不可达时兜底。</p>
     */
    public static List<String> buildDownloadSources(UpdateInfo info) {
        List<String> list = new ArrayList<>();
        String chosen = info.chosenUrl;
        if (chosen == null || chosen.isEmpty()) chosen = info.apkUrl;
        if (chosen != null && !chosen.isEmpty() && chosen.startsWith("http")) {
            list.add(chosen);
        }
        String ghName = releaseAssetName(info.ver, info.chosenAbi);
        String ghUrl = REPO_GITHUB + "/releases/download/v" + info.ver + "/" + ghName;
        list.add("https://gh-proxy.com/" + ghUrl);
        list.add(ghUrl);
        return list;
    }
}
