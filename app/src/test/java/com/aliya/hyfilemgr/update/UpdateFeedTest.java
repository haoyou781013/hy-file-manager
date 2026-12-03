package com.aliya.hyfilemgr.update;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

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
}
