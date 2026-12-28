package com.aliya.hyfilemgr.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.List;

/**
 * {@link UpdateFeed#parse} 的测试。
 *
 * <p>清单是手工维护的，补发旧版时很容易把条目插到中间或末尾。
 * 以前出现过「发了新版但清单顺序写反，客户端一直认为已是最新」的问题，
 * 所以选择逻辑只认 {@code versionCode}，与数组顺序无关 —— 这里把它钉死。</p>
 */
public class UpdateFeedTest {

    private static String manifest(String... entries) {
        StringBuilder sb = new StringBuilder("{\"updatedAt\":\"2026-12-03\",\"versions\":[");
        for (int i = 0; i < entries.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(entries[i]);
        }
        return sb.append("]}").toString();
    }

    private static String entry(String ver, int code) {
        return "{\"ver\":\"" + ver + "\",\"versionCode\":" + code
                + ",\"publishedAt\":\"2026-12-03\",\"body\":\"notes-" + ver + "\""
                + ",\"apkUrl\":\"https://example.com/" + ver + ".apk\"}";
    }

    @Test
    public void picksHighestVersionCode_notArrayOrder() {
        // 新版排在中间：若按「取第一个」或「取最后一个」都会拿错
        String json = manifest(
                entry("1.0.5", 10),
                entry("1.0.8", 14),
                entry("1.0.6", 12));
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(json);
        assertNotNull(it);
        assertEquals("1.0.8", it.ver);
        assertEquals(14, it.code);
    }

    @Test
    public void picksHighestVersionCode_whenNewestIsLast() {
        String json = manifest(entry("1.0.7", 13), entry("1.0.8", 14));
        assertEquals("1.0.8", UpdateFeed.parse(json).ver);
    }

    @Test
    public void keepsFieldsOfSelectedEntry() {
        String json = manifest(entry("1.0.7", 13), entry("1.0.8", 14));
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(json);
        assertEquals("2026-12-03", it.date);
        assertEquals("notes-1.0.8", it.body);
        assertEquals("https://example.com/1.0.8.apk", it.apkUrl);
    }

    @Test
    public void missingFieldsFallBackToDefaults() {
        // 清单缺字段时不能让整个更新检查失效
        String json = manifest("{\"ver\":\"1.0.9\",\"versionCode\":15}");
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(json);
        assertNotNull(it);
        assertEquals("1.0.9", it.ver);
        assertEquals("", it.apkUrl);
        assertEquals("", it.body);
    }

    @Test
    public void returnsNull_onEmptyOrInvalidInput() {
        assertNull(UpdateFeed.parse(null));
        assertNull(UpdateFeed.parse(""));
        assertNull(UpdateFeed.parse("not json"));
        assertNull(UpdateFeed.parse("{}"));
        assertNull(UpdateFeed.parse("{\"versions\":[]}"));
    }

    @Test
    public void skipsNonObjectEntries() {
        String json = "{\"versions\":[null,1,\"x\"," + entry("1.0.8", 14) + "]}";
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(json);
        assertNotNull(it);
        assertEquals(14, it.code);
    }
    // ── 分 ABI 的包选择（第三项改动） ──

    private static final String ENTRY_WITH_ABIS =
            "{\"ver\":\"1.0.11\",\"versionCode\":17,"
            + "\"apkUrl\":\"https://example.com/HYFileManager-1.0.11.apk\","
            + "\"sha256\":\"fullsha\",\"size\":7070122,"
            + "\"apks\":{"
            + "\"arm64-v8a\":{\"url\":\"https://example.com/a64.apk\","
            + "\"sha256\":\"a64sha\",\"size\":5110950},"
            + "\"armeabi-v7a\":\"https://example.com/a7.apk\"}}";

    @Test
    public void parseReadsShaSizeAndApks() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        assertNotNull(it);
        assertEquals("fullsha", it.sha256);
        assertEquals(7070122L, it.size);
        assertEquals(2, it.apks.size());
        // 两种写法都要认：对象（带 sha/size）与纯字符串
        UpdateFeed.ApkEntry a64 = it.apks.get("arm64-v8a");
        assertNotNull(a64);
        assertEquals("https://example.com/a64.apk", a64.url);
        assertEquals("a64sha", a64.sha256);
        assertEquals(5110950L, a64.size);
        UpdateFeed.ApkEntry a7 = it.apks.get("armeabi-v7a");
        assertNotNull(a7);
        assertEquals("https://example.com/a7.apk", a7.url);
        assertEquals("", a7.sha256);
        assertEquals(0L, a7.size);
    }

    @Test
    public void defaultChosenIsUniversal() {
        // 没调 selectForAbi 时，chosen* = 全量包（旧清单行为不变）
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        assertEquals("universal", it.chosenAbi);
        assertEquals("https://example.com/HYFileManager-1.0.11.apk", it.chosenUrl);
        assertEquals("fullsha", it.chosenSha256);
        assertEquals(7070122L, it.chosenSize);
    }

    @Test
    public void selectForAbi_picksMatchingArm64() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        UpdateFeed.selectForAbi(it, "arm64-v8a");
        assertEquals("arm64-v8a", it.chosenAbi);
        assertEquals("https://example.com/a64.apk", it.chosenUrl);
        assertEquals("a64sha", it.chosenSha256);
        assertEquals(5110950L, it.chosenSize);
    }

    @Test
    public void pickAbi_prefersFirstSupportedAbiPresent() {
        // arm64 机子会报 [arm64-v8a, armeabi-v7a, armeabi]：先命中 arm64
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        assertEquals("arm64-v8a",
                UpdateFeed.pickAbi(it, new String[]{"arm64-v8a", "armeabi-v7a", "armeabi"}));
        // 老机子只报 [armeabi-v7a, armeabi]：命中 a7（而不是直接退全量包）
        assertEquals("armeabi-v7a",
                UpdateFeed.pickAbi(it, new String[]{"armeabi-v7a", "armeabi"}));
    }

    @Test
    public void pickAbi_fallsBackToUniversal() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        // x86_64 不在清单里 → universal（不会错拿 arm64 的包）
        assertEquals("universal",
                UpdateFeed.pickAbi(it, new String[]{"x86_64", "x86"}));
        assertEquals("universal", UpdateFeed.pickAbi(it, null));
    }

    @Test
    public void selectForAbi_fallsBackToUniversalEntryThenApkUrl() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        UpdateFeed.selectForAbi(it, "x86");
        // 无匹配且无 universal 项 → 退回清单的 apkUrl（全量包）
        assertEquals("universal", it.chosenAbi);
        assertEquals("https://example.com/HYFileManager-1.0.11.apk", it.chosenUrl);
        assertEquals("fullsha", it.chosenSha256);
    }

    @Test
    public void selectForAbi_ignoresNonHttpApks() {
        String e = "{\"ver\":\"1.0.11\",\"versionCode\":17,"
                + "\"apkUrl\":\"https://example.com/full.apk\","
                + "\"apks\":{\"arm64-v8a\":\"file:///sdcard/fake.apk\"}}";
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(e));
        assertEquals(0, it.apks.size());
        UpdateFeed.selectForAbi(it, "arm64-v8a");
        assertEquals("https://example.com/full.apk", it.chosenUrl);
        assertEquals("universal", it.chosenAbi);
    }

    @Test
    public void oldManifestWithoutApksStillWorks() {
        // 未升级的旧清单（无 apks/sha256/size）：选包必须无痛退回全量包
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(entry("1.0.8", 14)));
        UpdateFeed.selectForAbi(it, UpdateFeed.pickAbi(it, new String[]{"arm64-v8a"}));
        assertEquals("universal", it.chosenAbi);
        assertEquals("https://example.com/1.0.8.apk", it.chosenUrl);
        assertEquals("", it.chosenSha256);
        assertEquals(0L, it.chosenSize);
    }

    // ── 下载源 / Release 附件名 ──

    @Test
    public void releaseAssetName_universalVsAbi() {
        assertEquals("HYFileManager-1.0.11.apk",
                UpdateFeed.releaseAssetName("1.0.11", "universal"));
        assertEquals("HYFileManager-1.0.11.apk",
                UpdateFeed.releaseAssetName("1.0.11", null));
        assertEquals("HYFileManager-1.0.11-arm64-v8a.apk",
                UpdateFeed.releaseAssetName("1.0.11", "arm64-v8a"));
    }

    @Test
    public void buildDownloadSources_usesChosenUrlAndAbiAssetName() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(ENTRY_WITH_ABIS));
        UpdateFeed.selectForAbi(it, "arm64-v8a");
        List<String> src = UpdateFeed.buildDownloadSources(it);
        assertEquals(3, src.size());
        // 首选 = 选中的分包（Gitee / 清单里那张地址）
        assertEquals("https://example.com/a64.apk", src.get(0));
        // 兜底源按 ABI 拼 Release 附件名
        assertTrue(src.get(1).endsWith("/releases/download/v1.0.11/HYFileManager-1.0.11-arm64-v8a.apk"));
        assertTrue(src.get(2).endsWith("/releases/download/v1.0.11/HYFileManager-1.0.11-arm64-v8a.apk"));
    }

    @Test
    public void buildDownloadSources_universalUsesPlainAssetName() {
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(entry("1.0.8", 14)));
        List<String> src = UpdateFeed.buildDownloadSources(it);
        assertEquals(3, src.size());
        assertEquals("https://example.com/1.0.8.apk", src.get(0));
        assertTrue(src.get(1).contains("HYFileManager-1.0.8.apk"));
        assertFalse(src.get(1).contains("1.0.8-arm64"));
    }

    @Test
    public void buildDownloadSources_skipsNonHttpChosenUrl() {
        // 清单给的是本地路径/空：不能当 HTTP 源加进去（否则每次先白试一个失败的源）
        String e = "{\"ver\":\"1.0.11\",\"versionCode\":17,"
                + "\"apkUrl\":\"\"}";
        UpdateFeed.UpdateInfo it = UpdateFeed.parse(manifest(e));
        List<String> src = UpdateFeed.buildDownloadSources(it);
        assertEquals(2, src.size());
    }
}