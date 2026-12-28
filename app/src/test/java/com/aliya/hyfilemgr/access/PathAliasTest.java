package com.aliya.hyfilemgr.access;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link PathAlias} 的行为锁定。
 *
 * <p><b>为什么需要这组测试</b>：Android/data|obb|media 的零宽字符别名
 * （在 Android 与 data 之间插 U+200B，绕过 FUSE 的路径字符串拦截）
 * 是一加 ColorOS / Android 16 官方固件上的已知未修复行为。
 * 但本机换了自编译内核（susfs 环境）后 FUSE 行为变了，
 * 真机上再也无法验证这条路 —— 于是用单测把「怎么拼、怎么还原」钉死，
 * 保证代码路径不被将来的重构悄悄改坏。</p>
 *
 * <p>纯函数，不碰 Android API，JVM 可直接跑。</p>
 */
public class PathAliasTest {

    private static final String ZW = "\u200b";

    // ── isGuarded ──

    @Test
    public void isGuarded_trueForThreeRestrictedDirs() {
        assertTrue(PathAlias.isGuarded("/storage/emulated/0/Android/data"));
        assertTrue(PathAlias.isGuarded("/storage/emulated/0/Android/obb"));
        assertTrue(PathAlias.isGuarded("/storage/emulated/0/Android/media"));
    }

    @Test
    public void isGuarded_trueForChildPaths() {
        assertTrue(PathAlias.isGuarded("/storage/emulated/0/Android/data/com.foo"));
        assertTrue(PathAlias.isGuarded("/sdcard/Android/obb/com.bar/files/a.bin"));
    }

    @Test
    public void isGuarded_falseForNormalPaths() {
        assertFalse(PathAlias.isGuarded(null));
        assertFalse(PathAlias.isGuarded(""));
        assertFalse(PathAlias.isGuarded("/storage/emulated/0/Android"));
        assertFalse(PathAlias.isGuarded("/storage/emulated/0/Download"));
        assertFalse(PathAlias.isGuarded("/data/app"));
        // 只是名字里含 "Android/" 但不是 Android 目录下的 data
        assertFalse(PathAlias.isGuarded("/storage/emulated/0/MyAndroid/data"));
    }

    // ── io：真实路径 → 别名路径 ──

    @Test
    public void io_insertsZeroWidthBeforeData() {
        assertEquals("/storage/emulated/0/Android/" + ZW + "data",
                PathAlias.io("/storage/emulated/0/Android/data"));
    }

    @Test
    public void io_keepsChildPathAfterData() {
        assertEquals("/storage/emulated/0/Android/" + ZW + "data/com.foo/files/x.bin",
                PathAlias.io("/storage/emulated/0/Android/data/com.foo/files/x.bin"));
    }

    @Test
    public void io_coversObbAndMedia() {
        assertEquals("/storage/emulated/0/Android/" + ZW + "obb",
                PathAlias.io("/storage/emulated/0/Android/obb"));
        assertEquals("/storage/emulated/0/Android/" + ZW + "media",
                PathAlias.io("/storage/emulated/0/Android/media"));
    }

    @Test
    public void io_leavesNormalPathUntouched() {
        String p = "/storage/emulated/0/Download/a.apk";
        assertEquals(p, PathAlias.io(p));
        assertEquals("/data/app", PathAlias.io("/data/app"));
        assertEquals(null, PathAlias.io(null));
        assertEquals("", PathAlias.io(""));
    }

    @Test
    public void io_isIdempotent() {
        // 重复调用不能叠出多个零宽字符
        String once = PathAlias.io("/storage/emulated/0/Android/data");
        String twice = PathAlias.io(once);
        assertEquals(once, twice);
        assertEquals(1, twice.length() - "/storage/emulated/0/Android/data".length());
    }

    @Test
    public void io_preservesEmulatedVolumeIndex() {
        // 多用户 / 不同卷（/storage/emulated/10）不能因前缀匹配写死卷号
        assertEquals("/storage/emulated/10/Android/" + ZW + "data",
                PathAlias.io("/storage/emulated/10/Android/data"));
    }

    // ── real：别名路径 → 真实路径 ──

    @Test
    public void real_stripsZeroWidth() {
        assertEquals("/storage/emulated/0/Android/data/com.foo",
                PathAlias.real("/storage/emulated/0/Android/" + ZW + "data/com.foo"));
    }

    @Test
    public void real_roundTripsWithIo() {
        String p = "/storage/emulated/0/Android/data/com.foo/files/a.bin";
        assertEquals(p, PathAlias.real(PathAlias.io(p)));
    }

    @Test
    public void real_passesThroughUnchangedPath() {
        assertEquals("/storage/emulated/0/Download", PathAlias.real("/storage/emulated/0/Download"));
        assertEquals(null, PathAlias.real(null));
    }

    // ── isAliased ──

    @Test
    public void isAliased_detectsZeroWidth() {
        assertTrue(PathAlias.isAliased("/storage/emulated/0/Android/" + ZW + "data"));
        assertFalse(PathAlias.isAliased("/storage/emulated/0/Android/data"));
        assertFalse(PathAlias.isAliased(null));
    }

    // ── 关键约定：零宽绝不泄漏到 UI 路径 ──

    @Test
    public void real_isWhatUiSees() {
        // 任何展示 / 持久化的路径都必须经过 real()，不带 U+200B
        String aliased = PathAlias.io("/storage/emulated/0/Android/data");
        String shown = PathAlias.real(aliased);
        assertFalse(PathAlias.isAliased(shown));
        assertEquals("/storage/emulated/0/Android/data", shown);
    }
}
