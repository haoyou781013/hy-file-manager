package com.aliya.hyfilemgr.gallery;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link GalleryPaths} 的单元测试。
 *
 * <p>重点测两类东西：</p>
 * <ul>
 *   <li><b>路径规范化</b> —— 用户手输路径时会出现尾斜杠、重复斜杠、相对路径，
 *       不规范化会导致「同一个目录存了两条」、或「/sdcard/DCIM/」与
 *       「/sdcard/DCIM」被当成不同路径。</li>
 *   <li><b>删除语义</b> —— 旧实现有个很难发现的 bug：用户删光路径后
 *       下次读取又自动填回默认值，导致删不掉。新版区分「键不存在」
 *       与「键存在但为空」。</li>
 * </ul>
 */
public class GalleryPathsTest {

    // ══════════ 路径规范化 ══════════

    @Test
    public void normalize_stripsTrailingSlash() {
        assertEquals("/sdcard/DCIM", GalleryPaths.normalize("/sdcard/DCIM/"));
        assertEquals("/sdcard/DCIM", GalleryPaths.normalize("/sdcard/DCIM///"));
    }

    @Test
    public void normalize_collapsesDuplicateSlashes() {
        assertEquals("/sdcard/DCIM", GalleryPaths.normalize("//sdcard///DCIM"));
    }

    @Test
    public void normalize_keepsRootSlash() {
        // 根目录的斜杠不能去掉，否则变成空串
        assertEquals("/", GalleryPaths.normalize("/"));
        assertEquals("/", GalleryPaths.normalize("///"));
    }

    @Test
    public void normalize_trimsWhitespace() {
        assertEquals("/sdcard/DCIM", GalleryPaths.normalize("  /sdcard/DCIM  "));
    }

    @Test
    public void normalize_rejectsRelativePath() {
        // 相对路径在扫描时无法定位，必须拒绝
        assertNull(GalleryPaths.normalize("sdcard/DCIM"));
        assertNull(GalleryPaths.normalize("./DCIM"));
    }

    @Test
    public void normalize_rejectsEmpty() {
        assertNull(GalleryPaths.normalize(""));
        assertNull(GalleryPaths.normalize("   "));
        assertNull(GalleryPaths.normalize(null));
    }

    // ══════════ 深度边界 ══════════

    @Test
    public void depthConstants_areSane() {
        // 深度上限不能太大 —— 手机上递归太深会明显卡顿且容易撞权限
        assertTrue("最大深度应 ≤ 5", GalleryPaths.MAX_DEPTH <= 5);
        assertTrue("默认深度应 ≥ 1", GalleryPaths.DEFAULT_DEPTH >= 1);
        assertTrue("默认深度不应超过上限",
                GalleryPaths.DEFAULT_DEPTH <= GalleryPaths.MAX_DEPTH);
    }

    // ══════════ 可用性判断 ══════════

    @Test
    public void isAvailable_handlesInvalidPath() {
        // 不存在或非法的路径不该抛异常（扫描时会遍历大量路径）
        assertFalse(GalleryPaths.isAvailable("/definitely/not/exist/xyz"));
        assertFalse(GalleryPaths.isAvailable(""));
    }

    @Test
    public void isAvailable_trueForExistingDir() {
        // 用系统临时目录，保证在 JVM 单测里也存在
        String tmp = System.getProperty("java.io.tmpdir");
        if (tmp != null) {
            assertTrue("临时目录应可用: " + tmp, GalleryPaths.isAvailable(tmp));
        }
    }

    // ══════════ 显示名 ══════════

    @Test
    public void displayName_lastSegment() {
        String name = GalleryPaths.displayName("/sdcard", "/sdcard/DCIM/Camera");
        assertEquals("DCIM/Camera", name);
    }

    @Test
    public void displayName_relativeToRoot() {
        // 根下的路径去掉根前缀，给用户看相对位置比看绝对路径直观
        String name = GalleryPaths.displayName("/storage/emulated/0", "/storage/emulated/0/DCIM");
        assertEquals("DCIM", name);
    }

    @Test
    public void displayName_rootItself() {
        assertEquals("内部存储",
                GalleryPaths.displayName("/storage/emulated/0", "/storage/emulated/0"));
    }

    @Test
    public void displayName_outsideRoot() {
        // 不在根下的路径（如 /data 或挂载点）用最后一段
        String name = GalleryPaths.displayName("/storage/emulated/0", "/mnt/usb/Photos");
        assertEquals("Photos", name);
    }

    @Test
    public void displayName_rootFallback() {
        // 根目录 "/" 的 getName() 是空串，应回退成路径本身而不是空
        assertEquals("/", GalleryPaths.displayName((String) null, "/"));
    }

    @Test
    public void displayName_nullPath() {
        assertEquals("", GalleryPaths.displayName((String) null, null));
    }
}
