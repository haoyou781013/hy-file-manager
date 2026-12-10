package com.aliya.hyfilemgr.filemgr;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 文件列表缩略图加载器。
 *
 * <p>支持三类：
 * <ul>
 *   <li>图片：BitmapFactory 采样解码（按目标尺寸 inSampleSize，避免 OOM）</li>
 *   <li>视频：MediaMetadataRetriever 取首帧</li>
 *   <li>APK：PackageManager 取应用图标（未安装也能从包内读）</li>
 * </ul>
 *
 * <p>三级缓存：LruCache 内存 → 磁盘（cacheDir/thumbs）→ 源文件。
 * 加载在固定线程池内进行，完成后回主线程 setImageBitmap。
 * 通过 ImageView 的 tag 校验防止复用错位（RecyclerView 滚动快速时必需）。</p>
 */
public final class ThumbLoader {

    /** 缩略图目标边长（px 基准，实际按 density 缩放由调用方决定） */
    private static final int TARGET_PX = 96;
    /** 磁盘缓存上限：按**字节**控制（旧实现按文件数，4000 个 ≈80MB 且与注释 200MB 不符） */
    private static final long DISK_MAX_BYTES = 200L * 1024 * 1024;

    /**
     * 进行中的解码任务。同一 cacheKey 被多个 ViewHolder 同时请求时
     * 只解码一次，其余请求登记成等待者，解码完成后统一回调 ——
     * 避免多线程重复解码同一文件（并发写同一 .jpg 还会产生半写文件，
     * 之后 readDisk 永久空白）。
     *
     * <p><b>为什么不用 CompletableFuture</b>：`CompletableFuture` 需要
     * API 24，而本项目 minSdk = 23。虽然 `desugar_jdk_libs 2.1.5` 的 jar 里
     * 带着它的实现，但 R8 的脱糖配置并未实际启用该类（实测
     * `desugar_lib_dex` 产物里只有 `j$/util/concurrent/ConcurrentHashMap`、
     * `ThreadLocalRandom`，没有 `CompletableFuture`），因此在 API 23
     * 上会 {@code NoClassDefFoundError}，整个缩略图功能崩掉。</p>
     *
     * <p>这里用「key → 等待者列表」自行实现同样的去重语义，
     * 只依赖 API 1 就有的 ConcurrentHashMap，没有版本风险。</p>
     */
    private static final java.util.concurrent.ConcurrentHashMap<String,
            java.util.List<Waiter>> IN_FLIGHT =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 等待某个 cacheKey 解码结果的回调 */
    private static final class Waiter {
        final ImageView iv;
        final String cacheKey;
        final OnFail onFail;
        Waiter(ImageView iv, String cacheKey, OnFail onFail) {
            this.iv = iv;
            this.cacheKey = cacheKey;
            this.onFail = onFail;
        }
    }

    private static final LruCache<String, Bitmap> MEM =
            new LruCache<String, Bitmap>(8 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap b) {
                    return b == null ? 0 : b.getByteCount();
                }
            };

    private static final AtomicInteger COUNTER = new AtomicInteger();

    /** 缩略图生成算法版本；改变图标/裁剪方式时 +1 即可让旧缓存失效 */
    private static final int THUMB_VERSION = 5;

    /**
     * 图标专用池（APK / EXE / ICO）。
     *
     * <p>与图片/视频缩略图分开：视频首帧解码一个就要几十到几百毫秒，
     * 混在一起时进目录瞬间解析 APK 图标会被排在后面，表现为「图标没赶上，
     * 先看到类型图标，过一会儿才补上」。</p>
     */
    private static final ExecutorService ICON_POOL =
            Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "HyIcon");
                t.setDaemon(true);
                return t;
            });

    private static final ExecutorService POOL =
            Executors.newFixedThreadPool(3, r -> {
                Thread t = new Thread(r, "thumb-" + COUNTER.incrementAndGet());
                t.setPriority(Thread.MIN_PRIORITY);   // 不抢 UI 线程
                t.setDaemon(true);
                return t;
            });

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private ThumbLoader() { }

    /** 该条目是否有缩略图（按扩展名快速判定） */
    public static boolean supports(String name) {
        if (name == null) return false;
        String low = name.toLowerCase(Locale.ROOT);
        // ico 是图标容器（自研解码器）；exe/dll/mun/cpl 走 PE 资源提取
        return isImage(low) || isVideo(low) || low.endsWith(".apk")
                || low.endsWith(".ico")
                || com.aliya.hyfilemgr.icon.PeIconExtractor.supports(low);
    }

    public static boolean isImage(String low) {
        return low.endsWith(".jpg") || low.endsWith(".jpeg") || low.endsWith(".png")
                || low.endsWith(".webp") || low.endsWith(".bmp") || low.endsWith(".gif")
                || low.endsWith(".heic") || low.endsWith(".heif") || low.endsWith(".avif");
    }

    public static boolean isVideo(String low) {
        return low.endsWith(".mp4") || low.endsWith(".mkv") || low.endsWith(".webm")
                || low.endsWith(".avi") || low.endsWith(".mov") || low.endsWith(".3gp")
                || low.endsWith(".flv") || low.endsWith(".ts") || low.endsWith(".m4v");
    }

    /** 解码失败时的回调（由调用方回退为类型图标） */
    public interface OnFail {
        void onFail(ImageView iv);
    }

    public static void load(Context ctx, final ImageView iv, final String path,
                            final String name, final long mtime, final OnFail onFail) {
        if (iv == null || path == null) return;
        // 缓存键带版本号：图标绘制方式变更（如 APK 圆形遮罩）后，
        // 旧缓存不会继续命中，避免用户看到旧样式原地图标。
        // 路径归一：/sdcard 与 /storage/emulated/0 指向同一文件，
        // 不归一会为同一个文件生成两份缓存（浪费空间且两张图不同步）
        final String cacheKey = normalizePath(path) + "@" + mtime + "@" + THUMB_VERSION;
        iv.setTag(cacheKey);

        // ① 内存
        Bitmap b = MEM.get(cacheKey);
        if (b != null) {
            iv.setColorFilter(null);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setImageBitmap(b);
            return;
        }

        // 不要 setImageBitmap(null)：适配器已预先设过类型图标，
        // 清掉会让快速滚动时闪白一帧。
        iv.setColorFilter(null);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);

        final Context app = ctx.getApplicationContext();
        final String key = cacheKey;

        // in-flight 去重：同 key 只解码一次，其余请求登记为等待者。
        //
        // 历史：最早用 FutureTask + 两个池任务（一个跑、一个 get() 阻塞），
        // 实测吞吐 3061ms → 4585ms（下降 50%），因为 3 线程里约 2/3 在
        // FutureTask.get() 空转。后来改用 CompletableFuture，但它需要 API 24，
        // 而本项目 minSdk = 23，desugar 也没实际覆盖该类（见 IN_FLIGHT 注释）
        // → API 23 上会 NoClassDefFoundError。
        //
        // 现在用「等待者列表」实现同样的语义：只依赖 ConcurrentHashMap
        // 的原子操作，无版本门槛，吞吐与 CompletableFuture 版本一致
        // （池里始终只跑一个解码任务，不阻塞等待）。
        final Waiter waiter = new Waiter(iv, cacheKey, onFail);

        // putIfAbsent 原子占位：抢到就自己解码，没抢到就追加到等待者列表
        java.util.List<Waiter> myList = new java.util.ArrayList<>();
        myList.add(waiter);
        java.util.List<Waiter> existingList = IN_FLIGHT.putIfAbsent(key, myList);

        if (existingList != null) {
            // 已有任务在跑 → 只需登记，解码完成后会被一起通知
            synchronized (existingList) {
                existingList.add(waiter);
            }
            return;
        }

        // 抢到了 → 在池里解码，完成后通知所有等待者。
        // 图标类走独立池：不与视频首帧/大图解码抢线程，进目录时能先出图标。
        String lowName = name == null ? "" : name.toLowerCase(Locale.ROOT);
        boolean iconTask = lowName.endsWith(".apk") || lowName.endsWith(".ico")
                || com.aliya.hyfilemgr.icon.PeIconExtractor.supports(lowName);
        final ExecutorService pool = iconTask ? ICON_POOL : POOL;
        pool.execute(() -> {
            Bitmap decoded = null;
            try {
                decoded = readDisk(app, key);
                if (decoded == null) {
                    decoded = decode(app, path, name);
                    if (decoded != null) writeDisk(app, key, decoded);
                }
            } catch (Throwable ignored) {
            }
            // 摘除时机很重要：
            //
            // 若先 remove 再写磁盘/通知，则 remove 与下一个 putIfAbsent 之间
            // 存在窗口 —— 新请求会抢到占位并启动**第二个**解码任务，
            // 两个线程同时 writeDisk 同一个 .jpg → 半写文件 →
            // 之后 readDisk 永久返回损坏图。
            //
            // 这里 decode + writeDisk 都已完成（见上面的 try 块），
            // 所以 remove 之后不会有并发写。用双参 remove(key, myList)
            // 保证「只摘除自己那一份」——若占位已被别的任务替换，
            // 不会误删别人的等待列表而导致那些请求永远收不到回调。
            java.util.List<Waiter> waiters = IN_FLIGHT.remove(key, myList)
                    ? myList : null;
            final Bitmap fin = decoded;
            if (waiters != null) {
                java.util.List<Waiter> snapshot;
                synchronized (waiters) {
                    snapshot = new java.util.ArrayList<>(waiters);
                }
                for (Waiter w : snapshot) {
                    final Waiter wf = w;
                    MAIN.post(() -> deliver(wf, fin));
                }
            }
        });
    }

    /**
     * 把一个解码结果投递给等待者。
     *
     * <p>防错位：完成时 ImageView 可能已被 RecyclerView 复用给别的条目，
     * 或已脱离窗口 —— 这两种情况都必须丢弃，否则会出现
     * 「滚动时缩略图串到别的文件上」。</p>
     */
    private static void deliver(Waiter w, Bitmap fin) {
        if (w == null || w.iv == null) return;
        if (!w.iv.isAttachedToWindow()) return;
        if (!w.cacheKey.equals(w.iv.getTag())) return;
        if (fin == null) {
            if (w.onFail != null) w.onFail.onFail(w.iv);
            return;
        }
        w.iv.setColorFilter(null);
        w.iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        w.iv.setImageBitmap(fin);
    }

    // ── 解码 ──

    /** 兼容旧调用：不关心失败 */
    public static void load(Context ctx, ImageView iv, String path,
                            String name, long mtime) {
        load(ctx, iv, path, name, mtime, null);
    }

    private static Bitmap decode(Context ctx, String path, String name) {
        String low = name == null ? path.toLowerCase(Locale.ROOT)
                : name.toLowerCase(Locale.ROOT);
        try {
            // ⓪ ZIP 虚拟路径（zip://包/条目）：先解出单条目到缓存再当普通图片读。
            // 不解出的话 BitmapFactory 拿到 "zip://…" 字符串会直接失败，
            // 列表里所有压缩包内图片都只能显示通用图标。
            String realPath = path;
            if (path != null && path.startsWith("zip://")) {
                realPath = extractZipEntryForThumb(ctx, path);
                if (realPath == null) return null;
            }
            // ① ICO：Android BitmapFactory 不支持该格式，必须走自研解码器。
            // 放在 isImage 之前——.ico 同时也在 isImage 的扩展名列表里。
            if (low.endsWith(".ico")) {
                com.aliya.hyfilemgr.icon.IcoDecoder.Result r =
                        com.aliya.hyfilemgr.icon.IcoDecoder.decode(realPath, TARGET_PX * 2);
                return r == null ? null : fitIcon(r.bitmap, true);
            }
            // ② Windows PE（exe/dll/mun/cpl）：从 .rsrc 节提取图标
            if (com.aliya.hyfilemgr.icon.PeIconExtractor.supports(low)) {
                Bitmap bm = com.aliya.hyfilemgr.icon.PeIconExtractor.extractIcon(realPath, TARGET_PX * 2);
                return bm == null ? null : fitIcon(bm, true);
            }
            if (isImage(low)) return decodeImage(realPath);
            if (isVideo(low)) return decodeVideo(realPath);
            if (low.endsWith(".apk")) {
                Bitmap bm = decodeApk(realPath);
                if (bm == null) bm = decodeApkDirect(realPath);
                // APK 图标裁成圆形：与系统桌面/应用列表的观感一致
                return bm == null ? null : fitIcon(bm, true);
            }
        } catch (Throwable ignored) {
            // 解码失败静默（列表里保留类型图标即可，不弹错误打扰）
        }
        return null;
    }

    /**
     * 图标统一适配：缩到目标尺寸 → 裁掉透明边 → 再补回目标尺寸 → 可选裁圆。
     *
     * <p><b>为什么必须裁透明边</b>：APK 的 adaptive icon、部分 PE/ICO 图标
     * 四周自带一大圈透明 padding，直接画出来时内容只占约七成，
     * 和「图形基本铺满」的文件夹图标并排看就明显偏小。</p>
     */
    private static Bitmap fitIcon(Bitmap src, boolean round) {
        if (src == null) return null;
        Bitmap s = scaleTo(src, TARGET_PX);
        Bitmap t = trimTransparent(s);
        if (t != s) s = t;
        Bitmap r = scaleTo(s, TARGET_PX);   // 裁边后可能小于目标，补回去
        return round ? roundMask(r) : r;
    }

    /** 裁掉四周全透明像素；全透明或无裁剪时返回原图 */
    private static Bitmap trimTransparent(Bitmap src) {
        if (src == null || src.isRecycled()) return src;
        try {
            final int w = src.getWidth(), h = src.getHeight();
            int left = w, top = h, right = -1, bottom = -1;
            final int threshold = 16;   // alpha 阈值：低于它的算透明
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                src.getPixels(row, 0, w, 0, y, w, 1);
                for (int x = 0; x < w; x++) {
                    int a = (row[x] >>> 24);
                    if (a > threshold) {
                        if (x < left) left = x;
                        if (x > right) right = x;
                        if (y < top) top = y;
                        if (y > bottom) bottom = y;
                    }
                }
            }
            if (right < 0 || bottom < 0) return src;   // 全透明
            if (left == 0 && top == 0 && right == w - 1 && bottom == h - 1) return src;
            Bitmap out = Bitmap.createBitmap(src, left, top,
                    right - left + 1, bottom - top + 1);
            if (out != src) src.recycle();
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    /**
     * 把图标裁成圆角方形（不裁成圆形）。
     *
     * <p>圆形会把图标四角裁掉，视觉面积比文件夹图标小一圈；改用圆角方形：
     * 保留原图标造型，只把直角磨圆（半径取边长的 22%，接近系统图标的观感）。</p>
     */
    private static Bitmap roundMask(Bitmap src) {
        if (src == null) return null;
        try {
            final int size = Math.min(src.getWidth(), src.getHeight());
            if (size <= 0) return src;
            Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(out);
            android.graphics.Paint paint = new android.graphics.Paint(
                    android.graphics.Paint.ANTI_ALIAS_FLAG);
            paint.setShader(new android.graphics.BitmapShader(
                    src, android.graphics.Shader.TileMode.CLAMP,
                    android.graphics.Shader.TileMode.CLAMP));
            float dx = (src.getWidth() - size) / 2f;
            float dy = (src.getHeight() - size) / 2f;
            c.translate(-dx, -dy);
            android.graphics.RectF r = new android.graphics.RectF(
                    dx, dy, dx + size, dy + size);
            float radius = size * 0.22f;
            c.drawRoundRect(r, radius, radius, paint);
            return out;
        } catch (Throwable t) {
            return src;
        }
    }

    private static Bitmap decodeImage(String path) {
        // 先只读尺寸
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(path, o);
        if (o.outWidth <= 0 || o.outHeight <= 0) return null;
        o.inSampleSize = sampleSize(o.outWidth, o.outHeight, TARGET_PX);
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565;   // 省一半内存，缩略图足够
        return BitmapFactory.decodeFile(path, o);
    }

    /**
     * 视频首帧缩略图。
     *
     * <p><b>为什么不取 timeUs=0</b>：大量视频开头有 0.3～1 秒黑场（导演/编码器习惯），
     * 取 0 时刻就得到一张纯黑图（用户反馈的「部分视频缩略图纯黑」）。
     * 也不能只靠「取到非黑帧就换」的启发式（老视频可能中间也有黑场）。</p>
     *
     * <p>做法：按视频时长取 <b>10%</b> 位置（封顶 3 秒），避开片头黑场；
     * 取不到时长就回退到 1 秒处；仍失败才回退 0 时刻。
     * 同时遇到「像素全黑」的结果再往后找一次，兼顾黑场位置异常的视频。</p>
     */
    private static Bitmap decodeVideo(String path) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        try {
            r.setDataSource(path);
            long durMs = 0;
            try {
                String d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION);
                if (d != null) durMs = Long.parseLong(d);
            } catch (Throwable ignored) { }

            // 目标时刻：时长的 10%，封顶 3 秒；拿不到时长则用 1 秒
            long tMs = durMs > 0 ? Math.min(3000L, durMs / 10) : 1000L;
            Bitmap f = frameAt(r, tMs);
            // 全黑（片头黑场比预期长）→ 再往后找一次
            if (isAllBlack(f) && durMs > 0) {
                Bitmap f2 = frameAt(r, Math.min(10000L, durMs / 4));
                if (f2 != null && !isAllBlack(f2)) {
                    if (f != null && !f.isRecycled()) f.recycle();
                    f = f2;
                } else if (f2 != null) {
                    // f2 也是全黑 → 不采用，但**必须回收**。
                    // 旧实现这里直接丢掉 f2，而 getFrameAtTime 返回的位图在
                    // native 堆上，不 recycle 就要等 GC finalizer；批量加载一屏
                    // 黑场视频缩略图就会累积多张 1080p 位图（每张 ~4MB）。
                    if (!f2.isRecycled()) f2.recycle();
                }
            }
            // 最后兑底：0 时刻（至少比没有强）
            if (f == null) f = frameAt(r, 0);
            return f == null ? null : scaleTo(f, TARGET_PX);
        } catch (Throwable t) {
            return null;
        } finally {
            try {
                r.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /** 取指定时刻的帧（API 27+ 用 scaled 重载省内存） */
    private static Bitmap frameAt(MediaMetadataRetriever r, long timeMs) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= 27) {
                Bitmap b = r.getScaledFrameAtTime(timeMs * 1000L,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC, TARGET_PX, TARGET_PX);
                if (b != null) return b;
            }
            return r.getFrameAtTime(timeMs * 1000L,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 判断帧是否几乎全黑（片头黑场的典型表现）。
     *
     * <p>采样而非常遍历：缩略图只需判断大概，抽样 200 个点足够快；
     * 逐像素在 4K 帧上会是几十毫秒级开销，而缩略图加载是列表批量并发。</p>
     */
    private static boolean isAllBlack(Bitmap b) {
        if (b == null || b.isRecycled()) return true;
        try {
            int w = b.getWidth(), h = b.getHeight();
            if (w <= 0 || h <= 0) return true;
            int stepX = Math.max(1, w / 20), stepY = Math.max(1, h / 10);
            long sum = 0;
            int n = 0;
            for (int y = 0; y < h; y += stepY) {
                for (int x = 0; x < w; x += stepX) {
                    int p = b.getPixel(x, y);
                    int lum = ((p >> 16 & 0xFF) * 299 + (p >> 8 & 0xFF) * 587 + (p & 0xFF) * 114) / 1000;
                    sum += lum;
                    n++;
                }
            }
            return n > 0 && (sum / n) < 12;   // 平均亮度 < 12/255 视为黑
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 解出 APK 的应用图标。
     *
     * <p>要点：Android 9+ 必须在 {@code getPackageArchiveInfo} 传
     * {@link android.content.pm.PackageManager#GET_ACTIVITIES}（非 0），
     * 否则返回的 ApplicationInfo 不含资源路径，{@code loadIcon()} 拿不到图；
     * 同时对 ApplicationInfo 显式设置 sourceDir / publicSourceDir。</p>
     */
    private static Bitmap decodeApk(String path) {
        Context app = HOLDER;
        if (app == null) return null;
        android.content.pm.PackageManager pm = app.getPackageManager();
        android.content.pm.PackageInfo pi = null;
        // 先试带 GET_ACTIVITIES（Android 9+ 加载图标必需），退回 0
        try {
            pi = pm.getPackageArchiveInfo(path,
                    android.content.pm.PackageManager.GET_ACTIVITIES);
        } catch (Throwable ignored) {
        }
        if (pi == null) {
            try {
                pi = pm.getPackageArchiveInfo(path, 0);
            } catch (Throwable ignored) {
            }
        }
        if (pi == null || pi.applicationInfo == null) return null;
        android.content.pm.ApplicationInfo ai = pi.applicationInfo;
        // 未安装包：必须显式给路径，loadIcon 才能定位资源
        ai.sourceDir = path;
        ai.publicSourceDir = path;

        android.graphics.drawable.Drawable d = null;
        try {
            d = ai.loadIcon(pm);
        } catch (Throwable ignored) {
        }
        if (d == null) {
            try {
                d = pm.getApplicationIcon(ai);
            } catch (Throwable ignored) {
            }
        }
        if (d == null) return null;

        // 按目标尺寸渲染（考虑 intrinsic 可能为 0 或负数）
        int s = Math.max(TARGET_PX, Math.max(d.getIntrinsicWidth(), d.getIntrinsicHeight()));
        if (s <= 0) s = TARGET_PX;
        Bitmap b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888);
        android.graphics.Canvas c = new android.graphics.Canvas(b);
        d.setBounds(0, 0, s, s);
        d.draw(c);
        return scaleTo(b, TARGET_PX);
    }

    /**
     * 直接解析 APK 拿图标（不经 PackageManager）。
     *
     * <p>读取 AndroidManifest → android:icon 资源 id →
     * resources.arsc 查路径 → 从 zip 取 PNG/WebP 字节解码。
     * 当 {@link #decodeApk(String)} 失败（系统限制或包异常）时使用。</p>
     */
    private static Bitmap decodeApkDirect(String path) {
        try {
            com.aliya.hyfilemgr.apkicon.ApkIconParser.Result r =
                    com.aliya.hyfilemgr.apkicon.ApkIconParser.parse(path);
            if (r == null || r.data == null || r.data.length == 0) return null;
            android.graphics.BitmapFactory.Options o =
                    new android.graphics.BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeByteArray(r.data, 0, r.data.length, o);
            int sample = 1;
            int big = Math.max(o.outWidth, o.outHeight);
            while (big / (sample * 2) >= TARGET_PX) sample *= 2;
            o.inJustDecodeBounds = false;
            o.inSampleSize = sample;
            Bitmap bm = android.graphics.BitmapFactory.decodeByteArray(
                    r.data, 0, r.data.length, o);
            if (bm == null) return null;
            return scaleTo(bm, TARGET_PX);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 解开 zip:// 条目到缩略图缓存目录。
     *
     * <p>2026-11-13 起统一走 {@link com.aliya.hyfilemgr.archive.ZipCache}：
     * 它负责 SHA-256 命名（防 hashCode 碰撞）、per-archive 追踪与
     * 「退出压缩包即清理」（此前 zipthumb 从来没人删，白占空间）。</p>
     */
    private static String extractZipEntryForThumb(Context ctx, String virtPath) {
        String[] parts = com.aliya.hyfilemgr.archive.ZipCache.splitVirtual(virtPath);
        if (parts == null) return null;
        return com.aliya.hyfilemgr.archive.ZipCache.extractPath(
                ctx, com.aliya.hyfilemgr.archive.ZipCache.DIR_THUMB,
                parts[0], parts[1]);
    }

    private static Bitmap scaleTo(Bitmap src, int max) {
        if (src == null) return null;
        int w = src.getWidth(), h = src.getHeight();
        int big = Math.max(w, h);
        if (big <= max) return src;
        float f = (float) max / big;
        Bitmap out = Bitmap.createScaledBitmap(src,
                Math.max(1, Math.round(w * f)), Math.max(1, Math.round(h * f)), true);
        if (out != src) src.recycle();
        return out;
    }

    private static int sampleSize(int w, int h, int target) {
        int s = 1;
        while (w / s > target * 2 && h / s > target * 2) s *= 2;
        return s;
    }

    // ── 磁盘缓存 ──

    /**
     * 磁盘缓存文件名。
     *
     * <p><b>不能用 String.hashCode()</b>：它只有 32 位，按生日悖论
     * 约 7.7 万个 key 就有 50% 概率碰撞。碰撞后果是<b>显示别人的缩略图</b>
     * 或 writeDisk 覆盖另一个文件的缓存 —— 用户在大目录里会随机看到错图。</p>
     *
     * <p>改用 SHA-256 取前 128 位（32 个 hex 字符）。碰撞概率降到
     * 2^-128 量级，工程上视为不可能。</p>
     */
    private static File diskFile(Context ctx, String key) {
        File dir = new File(ctx.getCacheDir(), "thumbs");
        if (!dir.exists() && !dir.mkdirs()) return null;
        String fn = sha256Hex(key).substring(0, 32) + ".jpg";
        return new File(dir, fn);
    }

    /** SHA-256 十六进制（小写）。失败时回退到 hashCode，保证不崩。 */
    private static String sha256Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(d.length * 2);
            for (byte b : d) {
                int v = b & 0xFF;
                if (v < 16) sb.append('0');
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Throwable t) {
            // 理论上不会发生（Android 必有 SHA-256）；退路仍是 hashCode
            return Integer.toHexString(s.hashCode());
        }
    }

    private static Bitmap readDisk(Context ctx, String key) {
        File f = diskFile(ctx, key);
        if (f == null || !f.isFile() || f.length() == 0) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            Bitmap b = BitmapFactory.decodeStream(in);
            if (b != null) MEM.put(key, b);
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String normalizePath(String p) {
        if (p.startsWith("/sdcard/")) {
            return "/storage/emulated/0/" + p.substring(8);
        }
        if ("/sdcard".equals(p)) return "/storage/emulated/0";
        return p;
    }

    private static void writeDisk(Context ctx, String key, Bitmap b) {
        File f = diskFile(ctx, key);
        if (f == null) return;
        // 先写 .tmp 再 rename：直接写目标文件时，进程被杀会留下半截 PNG/JPEG，
        // 下次会被当成有效缓存读到损坏图片
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        boolean ok = false;
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            // 带透明通道的位图（APK/EXE/ICO 图标的圆角与裁边）必须用 PNG：
            // JPEG 无 alpha，透明角会被编码成黑色 —— 表现为「内存命中时是圆角、
            // 重启后从磁盘读出的却是黑角方块」。
            if (b.hasAlpha()) {
                b.compress(Bitmap.CompressFormat.PNG, 100, out);
            } else {
                b.compress(Bitmap.CompressFormat.JPEG, 85, out);
            }
            out.flush();
            out.getFD().sync();
            ok = true;
        } catch (Throwable ignored) {
        }
        if (ok && !tmp.renameTo(f)) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        } else if (!ok) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
        }
        // 累加估算值：trimDiskThrottled 靠它判超限。
        //
        // 旧实现只读不写——首次全扫后 acc 就固定在当时的量，「超限」永不成立，
        // trimDisk 再也不会跑，磁盘缓存会一直长到占满缓存分区。
        // 覆盖写同名文件时会多计一次，属高估，方向安全（宁早 trim）。
        long sz = f.length();
        if (sz > 0 && diskBytesAcc.get() >= 0) {
            diskBytesAcc.addAndGet(sz);
        }
        MEM.put(key, b);
        trimDiskThrottled(ctx);
    }

    // ── trimDisk 节流 ──
    //
    // 旧实现每次 writeDisk 都无条件调 trimDisk：全盘 listFiles() + 每文件 length()
    // + 超限时全量排序。缓存 5000 张时，每解一张就≈ 5000 次 stat；
    // 而 POOL 只有 3 线程，滚动一屏 16 张 = 16 次全目录扫描
    // —— 这就是「大目录滚动后段缩略图越出越慢」的成因。
    //
    // 改法：内存里累加字节数，只在「确实超了 + 距上次 trim 超过 30 秒」才真扫盘。
    // 累加值是估算（包含 GC 前的文件），宁可早 trim 不可晚 trim，不会误删新文件。
    /** 估算的磁盘占用（字节）；<0 表示未知，下次 trim 会全扫重建 */
    private static final java.util.concurrent.atomic.AtomicLong diskBytesAcc =
            new java.util.concurrent.atomic.AtomicLong(-1);
    /** 上次 trim 的时间戳（ms） */
    private static final java.util.concurrent.atomic.AtomicLong lastTrimAt =
            new java.util.concurrent.atomic.AtomicLong(0);
    /** trim 最小间隔：30 秒内不重复全盘扫描 */
    private static final long TRIM_MIN_INTERVAL_MS = 30_000L;

    private static void trimDiskThrottled(Context ctx) {
        long acc = diskBytesAcc.get();
        // 未知时先全扫一次（首启动），之后都靠累加值与定期重建
        if (acc >= 0) {
            long now = android.os.SystemClock.elapsedRealtime();
            boolean overLimit = acc > DISK_MAX_BYTES;
            boolean intervalOk = now - lastTrimAt.get() > TRIM_MIN_INTERVAL_MS;
            if (!overLimit || !intervalOk) return;
        }
        trimDisk(ctx);
    }

    /** 磁盘缓存超量时按最后修改时间清掉最旧的一批（按字节统计） */
    private static void trimDisk(Context ctx) {
        File dir = new File(ctx.getCacheDir(), "thumbs");
        File[] all = dir.listFiles();
        if (all == null || all.length == 0) {
            diskBytesAcc.set(0);
            lastTrimAt.set(android.os.SystemClock.elapsedRealtime());
            return;
        }
        // 先把 length 与 lastModified 各读一遍存进数组：旧实现用 comparator 直接调
        // lastModified()，N log N 次比较 = N log N 次 syscall。
        final long[] sizes = new long[all.length];
        final long[] mtimes = new long[all.length];
        long total = 0;
        for (int i = 0; i < all.length; i++) {
            sizes[i] = all[i].length();
            mtimes[i] = all[i].lastModified();
            total += sizes[i];
        }
        lastTrimAt.set(android.os.SystemClock.elapsedRealtime());
        if (total <= DISK_MAX_BYTES) {
            diskBytesAcc.set(total);   // 重建估算值，纠正累加误差
            return;
        }
        // 按下标排序（不重排 File[]，避免额外分配）
        Integer[] idx = new Integer[all.length];
        for (int i = 0; i < idx.length; i++) idx[i] = i;
        java.util.Arrays.sort(idx, (a, b) -> Long.compare(mtimes[a], mtimes[b]));
        long target = DISK_MAX_BYTES * 8 / 10;   // 一次清到 80%，避免频繁 trim
        for (Integer i : idx) {
            if (total <= target) break;
            if (all[i].delete()) total -= sizes[i];
        }
        diskBytesAcc.set(total);
    }

    // APK 解码需要 Context，用静态持有（Application 级，不会泄漏）
    // 只存 Application context，不会泄漏 Activity
    @android.annotation.SuppressLint("StaticFieldLeak")
    private static volatile Context HOLDER;

    /** 首次使用前调用一次（传 Application context） */
    public static void init(Context app) {
        HOLDER = app;
    }
}
