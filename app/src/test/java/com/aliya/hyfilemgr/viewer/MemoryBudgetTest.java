package com.aliya.hyfilemgr.viewer;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link MemoryBudget} 的单元测试。
 *
 * <p><b>为什么这类逻辑必须测</b>：原实现只有一个「单张 16MP」的硬闸，
 * 翻页快时多张叠加仍会 OOM。现在改成总量预算 + 降级链，
 * 涉及四档画质 × 采样率 × 预算边界的组合 —— 靠装机翻图去撞，
 * 既慢又可能撞不到边界值。</p>
 */
public class MemoryBudgetTest {

    // 典型屏幕尺寸（OnePlus PLQ110：1272×2800）
    private static final int SW = 1272;
    private static final int SH = 2800;

    private static final long MB = 1024L * 1024L;

    // ══════════ 采样率计算 ══════════

    @Test
    public void original_neverSamples() {
        // 原图档位不采样，哪怕 100MP 巨图
        assertEquals(1, MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.ORIGINAL, 12000, 9000, SW, SH));
        assertEquals(1, MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.ORIGINAL, 100, 100, SW, SH));
    }

    @Test
    public void high_samplesToTwiceScreen() {
        // 48MP 照片（8000×6000）→ 屏幕 2 倍（2544×5600）
        // 8000/4 = 2000 ≤ 2544，6000/4 = 1500 ≤ 5600 → sample = 4
        int s = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.HIGH, 8000, 6000, SW, SH);
        assertEquals("48MP 在屏幕2倍下应采样 4 倍", 4, s);
    }

    @Test
    public void standard_samplesToScreen() {
        // 屏幕 1 倍（1272×2800）→ 需要更大采样率
        int standard = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.STANDARD, 8000, 6000, SW, SH);
        int high = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.HIGH, 8000, 6000, SW, SH);
        assertTrue("标准档采样率应 ≥ 高清档", standard >= high);
    }

    @Test
    public void low_usesSameSamplingAsStandard() {
        // LOW 与 STANDARD 采样规则相同，只有色深不同
        int low = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.LOW, 8000, 6000, SW, SH);
        int standard = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.STANDARD, 8000, 6000, SW, SH);
        assertEquals("低画质与标准档应同采样率（色深不同）", standard, low);
    }

    @Test
    public void panorama_doesNotStayAtSampleOne() {
        // 全景图（超宽）：旧实现用 && 会导致 sample 恒为 1，全尺寸解码
        // 30000×2000 → 宽度远超屏幕 2 倍，必须采样
        int s = MemoryBudget.sampleSizeFor(
                ViewerSettings.Quality.HIGH, 30000, 2000, SW, SH);
        assertTrue("超宽图必须被采样，否则会 OOM", s > 1);
    }

    // ══════════ 内存估算 ══════════

    @Test
    public void estimate_48MP_original_is192MB() {
        // 8000×6000 = 48,000,000 像素 × 4 字节 = 192,000,000 字节
        //
        // ⚠ 这里是十进制 MB（1MB = 1,000,000），不是 1024²。
        // 首次写测试时用了 192 * 1024 * 1024 导致差 9,326,592 字节。
        // 排查后确认：像素数 × 字节数就是精确的十进制值，
        // 而设置里的「1 GB」用的是 1024² —— 两者口径不同但都有明确含义，
        // 不需要强行统一（内存预算用 1024² 更符合 Android 习惯）。
        long bytes = MemoryBudget.estimateBytes(
                8000, 6000, 1, ViewerSettings.Quality.ORIGINAL);
        assertEquals("48MP 原图 = 192,000,000 字节", 192_000_000L, bytes);
    }

    @Test
    public void estimate_lowQuality_halvesBytes() {
        long argb = MemoryBudget.estimateBytes(
                8000, 6000, 4, ViewerSettings.Quality.HIGH);
        long rgb565 = MemoryBudget.estimateBytes(
                8000, 6000, 4, ViewerSettings.Quality.LOW);
        assertEquals("RGB_565 应正好是 ARGB_8888 的一半", argb / 2, rgb565);
    }

    @Test
    public void estimate_invalidSizeReturnsZero() {
        assertEquals(0, MemoryBudget.estimateBytes(0, 0, 1, ViewerSettings.Quality.HIGH));
        assertEquals(0, MemoryBudget.estimateBytes(-1, 100, 1, ViewerSettings.Quality.HIGH));
    }

    // ══════════ 降级决策 ══════════

    @Test
    public void resolve_keepsWantedWhenBudgetEnough() {
        // 预算充足（1GB），期望原图 → 应保持原图
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.ORIGINAL,
                8000, 6000, SW, SH,
                0, 1024 * MB);
        assertEquals(ViewerSettings.Quality.ORIGINAL, q);
    }

    @Test
    public void resolve_downgradesWhenBudgetTight() {
        // 预算只有 100MB，原图需 192MB → 必须降级
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.ORIGINAL,
                8000, 6000, SW, SH,
                0, 100 * MB);
        assertTrue("预算不足时应降级", q != ViewerSettings.Quality.ORIGINAL);
    }

    @Test
    public void resolve_downgradesWhenAlreadyUsed() {
        // 预算 1GB，但已用 900MB → 剩余 124MB，装不下 192MB 原图
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.ORIGINAL,
                8000, 6000, SW, SH,
                900 * MB, 1024 * MB);
        assertTrue("已用内存接近上限时应降级", q != ViewerSettings.Quality.ORIGINAL);
    }

    @Test
    public void resolve_fallsBackToLowWhenNothingFits() {
        // 预算极小（1MB），连 LOW 都装不下 → 返回 LOW 兜底（至少能显示）
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.ORIGINAL,
                8000, 6000, SW, SH,
                0, 1 * MB);
        assertEquals("全部超预算时应返回最低档兜底",
                ViewerSettings.Quality.LOW, q);
    }

    @Test
    public void resolve_noLimit_returnsWanted() {
        // limitBytes <= 0 表示未设上限，不干预
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.ORIGINAL,
                8000, 6000, SW, SH,
                Long.MAX_VALUE / 2, 0);
        assertEquals("未设上限时不应降级", ViewerSettings.Quality.ORIGINAL, q);
    }

    @Test
    public void resolve_neverUpgradesBeyondWanted() {
        // 期望 HIGH，预算充足 → 不应升到 ORIGINAL（尊重用户选择）
        ViewerSettings.Quality q = MemoryBudget.resolveQuality(
                ViewerSettings.Quality.HIGH,
                8000, 6000, SW, SH,
                0, 4096 * MB);
        assertEquals("不应擅自升档", ViewerSettings.Quality.HIGH, q);
    }

    // ══════════ 堆内存 ══════════

    @Test
    public void usedHeap_isNonNegative() {
        long used = MemoryBudget.usedHeapBytes();
        assertTrue("已用堆内存不应为负", used >= 0);
    }

    @Test
    public void availableHeap_isNonNegative() {
        assertTrue("可用堆不应为负", MemoryBudget.availableHeapBytes() >= 0);
    }
}
