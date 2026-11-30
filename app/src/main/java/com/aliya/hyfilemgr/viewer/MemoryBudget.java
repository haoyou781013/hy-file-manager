package com.aliya.hyfilemgr.viewer;

/**
 * 图片解码的内存预算与降级决策。
 *
 * <p><b>为什么需要单独的类</b>：原实现只有一个 16MP/张 的硬闸，
 * 但翻页快时多张图叠加仍可能 OOM —— 硬闸管单张，管不了总量。</p>
 *
 * <p>这里把「估算 → 判断 → 降级」抽成纯函数，好处是可以直接写单测，
 * 不用装机翻几百张图去撞 OOM。</p>
 */
public final class MemoryBudget {

    /** 降级链：越靠前越省内存。用于逐级尝试。 */
    private static final ViewerSettings.Quality[] DOWNGRADE_CHAIN = {
            ViewerSettings.Quality.ORIGINAL,
            ViewerSettings.Quality.HIGH,
            ViewerSettings.Quality.STANDARD,
            ViewerSettings.Quality.LOW
    };

    private MemoryBudget() {}

    /**
     * 估算解码后的像素数。
     *
     * @param srcW      原图宽
     * @param srcH      原图高
     * @param sampleSize 采样率（1 = 不采样）
     */
    public static long estimatePixels(int srcW, int srcH, int sampleSize) {
        if (srcW <= 0 || srcH <= 0) return 0;
        int s = Math.max(1, sampleSize);
        return (long) (srcW / s) * (srcH / s);
    }

    /** 估算解码后的字节数 */
    public static long estimateBytes(int srcW, int srcH, int sampleSize,
                                     ViewerSettings.Quality q) {
        return estimatePixels(srcW, srcH, sampleSize) * q.bytesPerPixel();
    }

    /**
     * 按画质档位算采样率。
     *
     * @param q      画质
     * @param srcW   原图宽
     * @param srcH   原图高
     * @param screenW 屏幕宽
     * @param screenH 屏幕高
     */
    public static int sampleSizeFor(ViewerSettings.Quality q, int srcW, int srcH,
                                    int screenW, int screenH) {
        if (q == ViewerSettings.Quality.ORIGINAL) return 1;   // 原图不采样

        // HIGH = 屏幕 2 倍；STANDARD / LOW = 屏幕 1 倍
        int factor = q == ViewerSettings.Quality.HIGH ? 2 : 1;
        long maxW = (long) screenW * factor;
        long maxH = (long) screenH * factor;

        int sample = 1;
        // 用 || 而不是 &&：超宽图（如全景）在 && 下 sample 恒为 1，会全尺寸解码
        while ((srcW / sample > maxW || srcH / sample > maxH) && sample < 32) {
            sample *= 2;
        }
        return Math.max(1, sample);
    }

    /**
     * 在内存预算内选定实际可用的画质。
     *
     * <p>从期望档位开始，逐级往下降，直到估算内存落在预算内。
     * 若最低档仍超预算，返回最低档（至少能显示，不崩）。</p>
     *
     * @param wanted     用户期望的画质
     * @param srcW       原图宽
     * @param srcH       原图高
     * @param screenW    屏幕宽
     * @param screenH    屏幕高
     * @param usedBytes  当前已用内存
     * @param limitBytes 内存上限
     * @return 实际应使用的画质（可能低于 wanted）
     */
    public static ViewerSettings.Quality resolveQuality(
            ViewerSettings.Quality wanted,
            int srcW, int srcH, int screenW, int screenH,
            long usedBytes, long limitBytes) {

        if (limitBytes <= 0) return wanted;   // 未设上限，不干预

        int startIdx = 0;
        for (int i = 0; i < DOWNGRADE_CHAIN.length; i++) {
            if (DOWNGRADE_CHAIN[i] == wanted) {
                startIdx = i;
                break;
            }
        }

        // 从 wanted 开始往下降
        for (int i = startIdx; i < DOWNGRADE_CHAIN.length; i++) {
            ViewerSettings.Quality q = DOWNGRADE_CHAIN[i];
            int sample = sampleSizeFor(q, srcW, srcH, screenW, screenH);
            long need = estimateBytes(srcW, srcH, sample, q);
            if (usedBytes + need <= limitBytes) {
                return q;
            }
        }
        // 全部超预算：返回最低档，至少能显示
        return ViewerSettings.Quality.LOW;
    }

    /**
     * 当前已用堆内存（字节）。
     *
     * <p>用 {@code totalMemory - freeMemory} 而不是 {@code totalMemory}：
     * 后者是堆上限，前者才是实际占用。</p>
     */
    public static long usedHeapBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    /** 剩余可用堆（字节），用于日志与调试显示 */
    public static long availableHeapBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.maxMemory() - usedHeapBytes();
    }
}
