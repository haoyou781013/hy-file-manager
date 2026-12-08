package com.aliya.hyfilemgr;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.aliya.hyfilemgr.ui.UiKit;
import com.aliya.hyfilemgr.viewer.ExifInfo;
import com.aliya.hyfilemgr.viewer.MemoryBudget;
import com.aliya.hyfilemgr.viewer.ViewerSettings;
import com.aliya.hyfilemgr.viewer.ViewerSource;
import com.davemorrissey.labs.subscaleview.ImageSource;
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView;

import java.io.File;
import java.io.InputStream;
import java.util.Locale;

/**
 * 内置图片查看器。
 *
 * <p><b>结构（参考 Fossify Gallery 的 PhotoFragment）</b>：每页三层，按需叠加 ——</p>
 * <ol>
 *   <li><b>快速层</b>：采样后的位图，翻到就显示，负责「立刻有画面」</li>
 *   <li><b>深缩放层</b>：{@link SubsamplingScaleImageView}，页面可见 100ms 后才挂上，
 *       分块解码，超大图能放大到 1:1 而不 OOM</li>
 *   <li><b>动图层</b>：GIF 走 {@code GifDrawable}，不参与缩放</li>
 * </ol>
 *
 * <p><b>为什么分两层</b>：只有深缩放层时，翻页要等分块解码的首帧，观感是「卡一下才出图」；
 * 只有位图层时，48MP 原图受像素上限限制，放大就糊。两层叠加同时拿到「快」和「清」。</p>
 *
 * <p><b>手势归属</b>：水平拖动交给 ViewPager2 翻页；垂直拖动由本页接管 ——
 * 下滑关闭、上滑呼出信息层。放大后两者都不接管，拖动是看图片边缘。</p>
 */
public class ImageViewerActivity extends Activity {
    public static final String EXTRA_PATH = "image_path";
    public static final String EXTRA_URI = "image_uri";
    public static final String EXTRA_TITLE = "image_title";

    /** 结果动作：删除已确认。data = 要删的路径（本地路径才有删除按钮） */
    public static final String RESULT_ACTION_DELETE = "image_action_delete";
    /** 结果动作：设为背景已选择。data = 图片路径；extra = 是否文件列表页背景 */
    public static final String RESULT_ACTION_WALLPAPER = "image_action_wallpaper";
    public static final String EXTRA_FOR_FM = "image_for_fm";
    /** 同目录图片列表（String[]）与起始索引；不传则不启用左右切换 */
    public static final String EXTRA_LIST = "image_list";
    public static final String EXTRA_INDEX = "image_index";

    /** 切图淡入时长：仅在「新页首次显示」时用，翻页本身有 ViewPager 动效 */
    private static final long FADE_MS = 160;
    /** 背景色过渡时长（栏显隐时整页背景渐变） */
    private static final long BG_ANIM_MS = 220;
    /** 深缩放层延迟挂载：先让快速层出图 */
    private static final long DEEP_DELAY_MS = 100;

    private static final String TAG_IV = "HYViewer";

    /**
     * 解码线程池：固定 2 线程。
     *
     * <p>旧实现每页 new Thread 且不可取消：预加载 + ensureLoaded 会为同页起两次，
     * 快速翻页能叠十几张 16MP 图同时解码（单张最多 64MB），seq 只能在解码完成后
     * 回收 —— OOM 已经发生。固定 2 线程 + 入队前校验 seq 可把并发压住。</p>
     */
    private final java.util.concurrent.ExecutorService decodePool =
            java.util.concurrent.Executors.newFixedThreadPool(2, r -> {
                Thread t = new Thread(r, "HyImgDecode");
                t.setDaemon(true);
                return t;
            });

    private ViewPager2 pager;
    /** 翻页回调：onDestroy 要注销，否则 pager 与 Activity 互相持住 */
    private ViewPager2.OnPageChangeCallback pageCallback;
    private GalleryAdapter adapter;
    private View topBar, bottomBar, infoPanel;
    private TextView infoBody;
    private boolean barsVisible = true;
    private boolean infoVisible = false;

    /** 同目录图片列表与当前位置（EXTRA_LIST 未传时只含当前一张，不显示计数） */
    private ViewerSource[] gallery;
    private int galleryIndex;
    /** 当前展示的图（删除/设背景都以它为准） */
    private ViewerSource current;

    /** 查看器设置快照（画质档位 / 预加载 / 内存上限 / 日志等级） */
    private ViewerSettings.Snapshot settings = ViewerSettings.defaults();
    /** 长按临时切换的查看画质；null 表示跟随设置 */
    private ViewerSettings.Quality sessionViewQuality = null;
    /** onCreate 首次落位不播背景动画 */
    private boolean firstApply = true;
    /** 当前背景色（ArgbEvaluator 动画起点） */
    private int currentBg = 0xFF000000;

    @Override protected void attachBaseContext(android.content.Context base) {
        // 应用级 DPI 覆盖：与主界面/播放器一致，否则密度设置对本页无效
        super.attachBaseContext(com.aliya.hyfilemgr.util.DpiUtils.wrap(base));
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(com.aliya.hyfilemgr.R.layout.activity_image_viewer);

        pager = findViewById(com.aliya.hyfilemgr.R.id.iv_pager);
        topBar = findViewById(com.aliya.hyfilemgr.R.id.iv_top);
        bottomBar = findViewById(com.aliya.hyfilemgr.R.id.iv_bottom);
        infoPanel = findViewById(com.aliya.hyfilemgr.R.id.iv_info_panel);
        infoBody = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_info_body);

        String path = getIntent().getStringExtra(EXTRA_PATH);
        String uriStr = getIntent().getStringExtra(EXTRA_URI);
        String title = getIntent().getStringExtra(EXTRA_TITLE);
        boolean isUri = uriStr != null && !uriStr.isEmpty();

        settings = ViewerSettings.load(this);
        android.util.Log.i(TAG_IV, "设置加载: 查看=" + settings.viewQuality.label
                + " 预加载=" + settings.preloadQuality.label
                + " 上限=" + settings.memoryLimitMb + "MB"
                + " 日志=" + settings.logLevel.label);

        // 同目录图集：模块传来的当前窗格列表。未传或只有一张 → 只有一项，不显示计数
        String[] list = getIntent().getStringArrayExtra(EXTRA_LIST);
        int idx = getIntent().getIntExtra(EXTRA_INDEX, 0);
        if (!isUri && path != null && list != null && list.length > 1) {
            gallery = new ViewerSource[list.length];
            for (int i = 0; i < list.length; i++) gallery[i] = ViewerSource.of(list[i]);
            galleryIndex = Math.max(0, Math.min(idx, list.length - 1));
        } else {
            String single = isUri ? uriStr : path;
            if (single == null || single.isEmpty()) {
                // 没有任何可显示的路径（外部 "image_uri" 协议入口可能漏传）。
                // 若放行，后续 bind 都有 null 守卫，不会崩，但用户看到的是
                // 一个永久空白页、连失败原因都没有。
                android.widget.Toast.makeText(this, "没有可显示的图片路径",
                        android.widget.Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            gallery = new ViewerSource[]{ ViewerSource.of(single) };
            galleryIndex = 0;
        }
        current = gallery[galleryIndex];

        String name = current.displayName;
        updateTitleAndCounter(title == null || title.isEmpty() ? name : title);

        findViewById(com.aliya.hyfilemgr.R.id.btn_iv_back).setOnClickListener(v -> finish());
        findViewById(com.aliya.hyfilemgr.R.id.btn_iv_info).setOnClickListener(v -> toggleInfo());

        // ── 底部功能栏 ──
        // zip 虚拟路径与 SAF uri 既不能删除也不能设为背景（无真实文件 /
        // 删除会破坏包结构），但可以分享（zip 条目解出后分享临时文件）
        View del = findViewById(com.aliya.hyfilemgr.R.id.btn_iv_delete);
        View wp = findViewById(com.aliya.hyfilemgr.R.id.btn_iv_wallpaper);
        del.setOnClickListener(v -> { if (current != null) confirmDelete(current.raw); });
        wp.setOnClickListener(v -> { if (current != null) askWallpaperTarget(current.raw); });
        findViewById(com.aliya.hyfilemgr.R.id.btn_iv_share).setOnClickListener(
                v -> shareImage(current));

        // 设置背景是整页黑的（沉浸），顶栏文字用白色
        setupPager();
        setupStatusBarAndInsets();
        setBarsVisible(true);
        refreshBottomButtons();
    }

    // ══════ ViewPager2 ══════

    private void setupPager() {
        adapter = new GalleryAdapter();
        pager.setAdapter(adapter);
        // 单页时禁止滑动，避免误以为能拖
        pager.setUserInputEnabled(gallery != null && gallery.length > 1);
        // 只保留相邻一页存活；具体解码由 scheduleLoad 控制
        pager.setOffscreenPageLimit(1);
        pager.setCurrentItem(galleryIndex, false);

        pageCallback = new ViewPager2.OnPageChangeCallback() {
            @Override public void onPageSelected(int position) {
                galleryIndex = position;
                current = gallery[position];
                updateTitleAndCounter(current.displayName);
                scheduleLoad(position);
                refreshBottomButtons();
                // 翻页时信息层跟着换内容（若正开着）
                if (infoVisible) refreshInfo();
            }
        };
        pager.registerOnPageChangeCallback(pageCallback);
    }

    /**
     * 三级预加载调度。
     *
     * <p>内存与体验的折中：</p>
     * <ul>
     *   <li><b>当前页</b>按「查看画质」解码，并挂上深缩放层</li>
     *   <li><b>左右邻页</b>按「预加载画质」解码（默认高清），翻页秒切</li>
     *   <li><b>超出半径的页</b>不持有位图，交给 ViewPager2 的正常回收</li>
     * </ul>
     *
     * <p>为什么邻页不用原图：48MP 照片原图 192MB，三张就 576MB。
     * 邻页用户还没看到，加载原图是纯浪费。</p>
     */
    private void scheduleLoad(int position) {
        View cur = findPage(position);
        if (cur instanceof ImagePage) {
            ((ImagePage) cur).ensureLoaded(settings.viewQuality, sessionViewQuality);
        }
        if (settings.preloadEnabled) {
            preloadNeighbor(position - 1);
            preloadNeighbor(position + 1);
        }
    }

    /** 预加载某一页到「预加载画质」；越界或已加载则跳过 */
    private void preloadNeighbor(int position) {
        if (position < 0 || position >= gallery.length) return;
        View v = findPage(position);
        if (v instanceof ImagePage) {
            ((ImagePage) v).preload(settings.preloadQuality);
        }
    }

    /** 底栏按钮可用性：只有真实文件能删除/设背景 */
    private void refreshBottomButtons() {
        boolean editable = current != null && current.isEditable();
        int vis = editable ? View.VISIBLE : View.GONE;
        findViewById(com.aliya.hyfilemgr.R.id.btn_iv_delete).setVisibility(vis);
        findViewById(com.aliya.hyfilemgr.R.id.btn_iv_wallpaper).setVisibility(vis);
    }

    private void updateTitleAndCounter(String title) {
        TextView tvTitle = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_title);
        tvTitle.setText(title);
        TextView counter = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_counter);
        if (gallery != null && gallery.length > 1) {
            counter.setVisibility(View.VISIBLE);
            counter.setText(String.format(Locale.US, "%02d/%02d",
                    galleryIndex + 1, gallery.length));
        } else {
            counter.setVisibility(View.GONE);
        }
    }

    /** 取当前 ViewPager2 内部 RecyclerView 中承载指定 position 的页 View */
    private View findPage(int position) {
        try {
            RecyclerView rv = (RecyclerView) pager.getChildAt(0);
            if (rv == null) return null;
            for (int i = 0; i < rv.getChildCount(); i++) {
                View child = rv.getChildAt(i);
                int pos = rv.getChildAdapterPosition(child);
                if (pos == position) return child;
            }
        } catch (Throwable ignored) { }
        return null;
    }

    /** ViewPager2 适配器 */
    private class GalleryAdapter extends RecyclerView.Adapter<GalleryAdapter.VH> {

        @NonNull @Override
        public VH onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ImagePage page = new ImagePage();
            page.setLayoutParams(new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            return new VH(page);
        }

        @Override public void onBindViewHolder(@NonNull VH holder, int position) {
            // 只记录来源，**不在此解码**：ViewPager2 会预创建相邻页，
            // 在这里解码等于「看一张，解三张」。真正的解码由
            // onPageSelected（当前页）和首屏初始化触发。
            ImagePage page = (ImagePage) holder.itemView;
            page.setPending(gallery[position]);
            if (position == galleryIndex) {
                page.ensureLoaded(settings.viewQuality, sessionViewQuality);
            } else if (settings.preloadEnabled
                    && Math.abs(position - galleryIndex) == 1) {
                // 相邻页在绑定时就开解：等 onPageSelected 再解的话，
                // 滑动过程中这张页是空白的，停下来才突然出现（闪烁）。
                page.preload(settings.preloadQuality);
            }
        }

        @Override public int getItemCount() {
            return gallery == null ? 0 : gallery.length;
        }

        class VH extends RecyclerView.ViewHolder {
            VH(@NonNull View itemView) { super(itemView); }
        }
    }

    // ══════ 单页 ══════

    /**
     * 单张图片页。
     *
     * <p>三层结构见类注释。手势分工：</p>
     * <ul>
     *   <li>水平拖动 → 不拦截，交给 ViewPager2 翻页</li>
     *   <li>垂直拖动（未放大）→ 本页接管：下滑关闭、上滑信息层</li>
     *   <li>放大后 → 深缩放层自己处理平移，本页不接管</li>
     * </ul>
     */
    private class ImagePage extends FrameLayout {
        private final ImageView fast;
        private SubsamplingScaleImageView deep;
        private pl.droidsonroids.gif.GifImageView gifView;
        private final GestureDetector taps;

        private ViewerSource pending;
        private ViewerSource bindSource;
        private ViewerSettings.Quality boundQuality;
        private boolean decoding;
        /** 解码序号：连续翻页时只认最后一次，防旧图晚到覆盖新图 */
        private int seq;

        /** 垂直拖动状态 */
        private float downX, downY;
        private boolean verticalDrag;
        private final int slop;

        ImagePage() {
            super(ImageViewerActivity.this);
            slop = dp(8);

            fast = new ImageView(ImageViewerActivity.this);
            fast.setScaleType(ImageView.ScaleType.FIT_CENTER);
            fast.setBackgroundColor(0x00000000);
            addView(fast, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

            taps = new GestureDetector(ImageViewerActivity.this,
                    new GestureDetector.SimpleOnGestureListener() {
                        @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                            handleSingleTap(e.getX());
                            return true;
                        }

                        @Override public void onLongPress(MotionEvent e) {
                            toggleHd();
                        }
                    });
            // 事件只喂给手势识别，不消费（消费权在 SSIV / 本页 onTouchEvent）
            // 注：快速层不可点击，触摸实际落到本页 onTouchEvent —— 那里也会喂 taps
            fast.setClickable(false);
        }

        /** 单击：两侧 1/7 翻页，中间切换栏 */
        private void handleSingleTap(float x) {
            int w = getWidth();
            if (gallery.length > 1 && w > 0) {
                if (x < w / 7f) {
                    if (galleryIndex > 0) pager.setCurrentItem(galleryIndex - 1, true);
                    return;
                }
                if (x > w * 6f / 7f) {
                    if (galleryIndex < gallery.length - 1) {
                        pager.setCurrentItem(galleryIndex + 1, true);
                    }
                    return;
                }
            }
            if (infoVisible) {
                toggleInfo();
            } else {
                toggleBars();
            }
        }

        void setPending(ViewerSource src) {
            pending = src;
        }

        void ensureLoaded(ViewerSettings.Quality quality, ViewerSettings.Quality override) {
            ViewerSettings.Quality want = override != null ? override : quality;
            if (pending == null) return;
            boolean pathChanged = !pending.raw.equals(bindSource == null ? null : bindSource.raw);
            boolean qualityChanged = boundQuality != want;
            if (pathChanged || qualityChanged) {
                bind(pending, want, true);
            }
        }

        /** 预加载邻页：按低一档画质先出图，翻过去时 ensureLoaded 会重新按查看画质解码 */
        void preload(ViewerSettings.Quality quality) {
            if (pending == null) return;
            if (bindSource != null && pending.raw.equals(bindSource.raw) && boundQuality == quality) {
                return;
            }
            // 邻页只解快速层：每个邻页都挂深缩放层会同时开三倍的分块解码
            bind(pending, quality, false);
        }

        private void bind(ViewerSource src, ViewerSettings.Quality quality, boolean attachDeep) {
            if (src == null) return;
            // 同一张图只换画质时不要清屏：旧位图留着顶上，新图解码完再替换，
            // 否则翻页/切换画质会先空一帧再淡入（用户看到的就是闪烁）。
            final boolean sameSource = bindSource != null
                    && src.raw.equals(bindSource.raw)
                    && fast.getDrawable() != null;
            final int mySeq = ++seq;
            bindSource = src;
            boundQuality = quality;
            decoding = true;

            if (!sameSource) {
                removeDeep();
                removeGif();
                clearFast();
                fast.setAlpha(0f);
            }

            if (src.isGif()) {
                if (sameSource && gifView != null) {
                    // 已在该 GIF 上：重载会从头播，不重播
                    decoding = false;
                    return;
                }
                loadGif(mySeq, src);
                return;
            }
            loadFast(mySeq, src, quality);
            if (attachDeep) {
                // 深缩放层延迟叠加：先把画面给出来
                postDelayed(() -> {
                    if (mySeq != seq || !isAttachedToWindow()) return;
                    addDeep(src);
                }, DEEP_DELAY_MS);
            }
        }

        // ── 快速层 ──

        private void loadFast(final int mySeq, final ViewerSource src,
                              final ViewerSettings.Quality quality) {
            decodePool.execute(() -> {
                // 排队期间可能已被新图取代：此时连解码都不必做
                if (mySeq != seq) return;
                Bitmap bmp = null;
                ViewerSettings.Quality[] actualQ = { quality };
                try {
                    bmp = decodeFast(src, quality, actualQ);
                } catch (Throwable t) {
                    log(ViewerSettings.LogLevel.ERROR, "解码失败 " + src.raw + ": " + t);
                }
                final Bitmap fb = bmp;
                post(() -> {
                    if (isDestroyed()) {
                        if (fb != null && !fb.isRecycled()) fb.recycle();
                        return;
                    }
                    if (mySeq != seq) {
                        // 序号已变：这张图没人用，必须回收，否则翻页几分就撑爆堆
                        if (fb != null && !fb.isRecycled()) fb.recycle();
                        return;
                    }
                    decoding = false;
                    if (fb == null) return;
                    // 换图时旧位图才回收；直接丢掉会丢正在显示的帧
                    android.graphics.drawable.Drawable old = fast.getDrawable();
                    fast.setImageBitmap(fb);
                    if (old instanceof android.graphics.drawable.BitmapDrawable) {
                        Bitmap ob = ((android.graphics.drawable.BitmapDrawable) old).getBitmap();
                        if (ob != null && ob != fb && !ob.isRecycled()) ob.recycle();
                    }
                    // 只在首次出图时淡入；换画质时直接替换，避免闪一下
                    if (fast.getAlpha() < 1f) {
                        fast.animate().alpha(1f).setDuration(FADE_MS).start();
                    }
                });
            });
        }

        private void clearFast() {
            fast.animate().cancel();
            android.graphics.drawable.Drawable d = fast.getDrawable();
            fast.setImageDrawable(null);
            if (d instanceof android.graphics.drawable.BitmapDrawable) {
                Bitmap b = ((android.graphics.drawable.BitmapDrawable) d).getBitmap();
                if (b != null && !b.isRecycled()) b.recycle();
            }
        }

        // ── 深缩放层 ──

        private void addDeep(ViewerSource src) {
            Uri uri = src.asUri(ImageViewerActivity.this);
            if (uri == null) return;
            if (deep != null) return;

            SubsamplingScaleImageView v = new SubsamplingScaleImageView(ImageViewerActivity.this);
            v.setMaxScale(10f);
            v.setDoubleTapZoomStyle(SubsamplingScaleImageView.ZOOM_FOCUS_FIXED);
            v.setMinimumTileDpi(minTileDpi());
            v.setMaxTileSize(4096);
            v.setAlpha(0f);
            v.setOnTouchListener((view, ev) -> { taps.onTouchEvent(ev); return false; });
            v.setOnImageEventListener(new SubsamplingScaleImageView.DefaultOnImageEventListener() {
                @Override public void onReady() {
                    // 双击倍率按「图片宽高比 vs 屏幕宽高比」算，
                    // 固定 2 倍会让长图双击后停在半屏
                    float target = doubleTapScaleFor(v.getSWidth(), v.getSHeight());
                    if (target > 0) v.setDoubleTapZoomScale(target);
                    v.animate().alpha(1f).setDuration(FADE_MS).start();
                    // 深缩放层接手后，快速层就没用了，回收省内存
                    fast.animate().alpha(0f).setDuration(FADE_MS).start();
                }

                @Override public void onImageLoadError(Exception e) {
                    // 深缩放失败不影响观看：快速层还在
                    log(ViewerSettings.LogLevel.WARN, "深缩放加载失败 " + src.raw + ": " + e);
                    if (deep == v) {
                        removeView(v);
                        deep = null;
                    }
                    fast.setAlpha(1f);
                }
            });

            deep = v;
            addView(v, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            try {
                v.setImage(ImageSource.uri(uri));
            } catch (Throwable t) {
                log(ViewerSettings.LogLevel.WARN, "深缩放初始化失败: " + t);
                removeDeep();
            }
        }

        private void removeDeep() {
            if (deep == null) return;
            try {
                removeView(deep);
                deep.recycle();
            } catch (Throwable ignored) { }
            deep = null;
        }

        // ── GIF ──

        private void loadGif(final int mySeq, final ViewerSource src) {
            new Thread(() -> {
                pl.droidsonroids.gif.GifDrawable drawable = null;
                String local = src.resolvable(ImageViewerActivity.this);
                try {
                    if (local == null) throw new IllegalStateException("no path");
                    if (src.kind == ViewerSource.Kind.URI) {
                        drawable = new pl.droidsonroids.gif.GifDrawable(
                                getContentResolver(), Uri.parse(local));
                    } else {
                        drawable = new pl.droidsonroids.gif.GifDrawable(local);
                    }
                } catch (Throwable t) {
                    log(ViewerSettings.LogLevel.WARN, "GIF 加载失败，回退静态图: " + t);
                }
                final pl.droidsonroids.gif.GifDrawable fd = drawable;
                post(() -> {
                    if (isDestroyed()) {
                        if (fd != null) fd.recycle();
                        return;
                    }
                    if (mySeq != seq) {
                        if (fd != null) fd.recycle();
                        return;
                    }
                    if (fd == null) {
                        // 不是动图或解码失败：走静态路径
                        loadFast(mySeq, src, ViewerSettings.Quality.HIGH);
                        return;
                    }
                    decoding = false;
                    clearFast();
                    if (gifView == null) {
                        gifView = new pl.droidsonroids.gif.GifImageView(ImageViewerActivity.this);
                        gifView.setScaleType(ImageView.ScaleType.FIT_CENTER);
                        gifView.setOnTouchListener((v, ev) -> { taps.onTouchEvent(ev); return false; });
                        addView(gifView, new FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT));
                    }
                    gifView.setImageDrawable(fd);
                    gifView.setAlpha(0f);
                    gifView.animate().alpha(1f).setDuration(FADE_MS).start();
                });
            }, "HyGifDecode").start();
        }

        private void removeGif() {
            if (gifView == null) return;
            android.graphics.drawable.Drawable d = gifView.getDrawable();
            gifView.setImageDrawable(null);
            if (d instanceof pl.droidsonroids.gif.GifDrawable) {
                ((pl.droidsonroids.gif.GifDrawable) d).recycle();
            }
            removeView(gifView);
            gifView = null;
        }

        // ── 状态 ──

        /** 是否处于放大状态（决定垂直拖动与翻页是否让位） */
        private boolean isZoomed() {
            if (deep == null || deep.getVisibility() != View.VISIBLE || !deep.isReady()) {
                return false;
            }
            return deep.getScale() > deep.getMinScale() * 1.01f;
        }

        void releaseBitmap() {
            seq++;
            removeDeep();
            removeGif();
            clearFast();
        }

        @Override public void onDetachedFromWindow() {
            // 页面被回收：在途解码靠 seq 作废，图层里的位图立即释放
            seq++;
            removeDeep();
            removeGif();
            clearFast();
            super.onDetachedFromWindow();
        }

        // ── 垂直拖动：下滑关闭 / 上滑信息层 ──

        @Override public boolean onInterceptTouchEvent(MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getX();
                    downY = ev.getY();
                    verticalDrag = false;
                    return false;
                case MotionEvent.ACTION_MOVE:
                    if (isZoomed()) return false;
                    float dx = Math.abs(ev.getX() - downX);
                    float dy = Math.abs(ev.getY() - downY);
                    if (dy > slop && dy > dx * 1.5f) {
                        verticalDrag = true;
                        return true;
                    }
                    return false;
                default:
                    return false;
            }
        }

        @Override public boolean onTouchEvent(MotionEvent ev) {
            // 快速层阶段（深缩放层还没就绪）事件会落到这里，
            // 深缩放层就绪后由它的 OnTouchListener 代喂，两条路都要覆盖
            taps.onTouchEvent(ev);

            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // 必须消费，否则收不到后续 MOVE/UP
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (!verticalDrag) return true;
                    float dy = ev.getY() - downY;
                    setTranslationY(dy);
                    float fade = Math.max(0.35f, 1f - Math.abs(dy) / (getHeight() * 1.2f));
                    setAlpha(fade);
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL: {
                    if (!verticalDrag) return true;
                    verticalDrag = false;
                    float dy = getTranslationY();
                    float h = getHeight();
                    if (ev.getActionMasked() == MotionEvent.ACTION_UP) {
                        if (dy > h * 0.20f) {
                            // 下滑够远：带动画关闭
                            animate().translationY(h).alpha(0f)
                                    .setDuration(160)
                                    .withEndAction(ImageViewerActivity.this::finish)
                                    .start();
                            return true;
                        }
                        if (dy < -h * 0.10f) {
                            // 上滑：呼出信息层
                            resetDrag();
                            if (!infoVisible) toggleInfo();
                            return true;
                        }
                    }
                    resetDrag();
                    return true;
                }
            }
            return true;
        }

        private void resetDrag() {
            animate().translationY(0f).alpha(1f).setDuration(160).start();
        }
    }

    // ══════ 信息层 ══════

    private void toggleInfo() {
        infoVisible = !infoVisible;
        if (infoVisible) {
            refreshInfo();
            infoPanel.setVisibility(View.VISIBLE);
            infoPanel.setAlpha(0f);
            infoPanel.animate().alpha(1f).setDuration(160).start();
            // 信息层与操作栏互斥：否则文字被按钮压住
            setBarsVisible(false);
        } else {
            infoPanel.animate().alpha(0f).setDuration(160)
                    .withEndAction(() -> infoPanel.setVisibility(View.GONE))
                    .start();
        }
    }

    private void refreshInfo() {
        final ViewerSource src = current;
        if (src == null) return;
        infoBody.setText("读取中…");
        new Thread(() -> {
            String text;
            try {
                text = ExifInfo.describe(ImageViewerActivity.this, src);
            } catch (Throwable t) {
                text = "读取失败：" + t;
            }
            final String out = text;
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                if (current != src) return;   // 期间翻页了
                infoBody.setText(out);
            });
        }, "HyExif").start();
    }

    // ══════ 状态栏与 insets ══════

    private void setupStatusBarAndInsets() {
        android.view.Window w = getWindow();
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(w, false);
        w.setStatusBarColor(0x00000000);
        w.setNavigationBarColor(0x99000000);

        final LinearLayout top = (LinearLayout) topBar;
        final LinearLayout bot = (LinearLayout) bottomBar;
        final View root = findViewById(com.aliya.hyfilemgr.R.id.iv_root);
        View.OnClickListener applyInsets = v -> {
            androidx.core.view.WindowInsetsCompat ins =
                    androidx.core.view.ViewCompat.getRootWindowInsets(root);
            if (ins == null) return;
            androidx.core.graphics.Insets sys = ins.getInsets(
                    androidx.core.view.WindowInsetsCompat.Type.systemBars());
            top.setPadding(top.getPaddingLeft(), sys.top + dp(8), top.getPaddingRight(), dp(8));
            bot.setPadding(bot.getPaddingLeft(), dp(10),
                    bot.getPaddingRight(), sys.bottom + dp(10));
            infoPanel.setPadding(infoPanel.getPaddingLeft(), infoPanel.getPaddingTop(),
                    infoPanel.getPaddingRight(), sys.bottom + dp(14));
        };
        root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View v) { applyInsets.onClick(null); }
            @Override public void onViewDetachedFromWindow(View v) { }
        });
        root.post(() -> applyInsets.onClick(null));
        androidx.core.view.WindowCompat.getInsetsController(w, w.getDecorView())
                .setAppearanceLightStatusBars(false);
    }

    /**
     * 退出查看器：销毁本次用到的压缩包缓存。
     *
     * <p><b>为什么在这里清</b>（用户要求「不管是否在预览界面，退出就销毁」）：
     * 查看器是独立 Activity，不在文件管理器的 reload 链路上 ——
     * 只在 FileManagerModule.maybePurgeArchiveCache 里清的话，
     * 用户看完压缩包内的图片、直接按返回退出查看器、再退出文件管理器，
     * 这批缓存要到「离开压缩包路径」那一刻才轮到清，中间一直占着空间。</p>
     *
     * <p>只清**本页用到的那几个包**（从 gallery 的 zip:// 路径里提取），
     * 不动用户在别的压缩包里开的缓存。</p>
     */
    @Override protected void onDestroy() {
        try {
            decodePool.shutdownNow();
        } catch (Throwable ignored) {
        }
        if (pager != null && pageCallback != null) {
            try {
                pager.unregisterOnPageChangeCallback(pageCallback);
            } catch (Throwable t) {
                android.util.Log.w(TAG_IV, "unregister page callback failed", t);
            }
            pageCallback = null;
        }
        try {
            android.view.ViewGroup vg = pager == null ? null
                    : (android.view.ViewGroup) pager.getChildAt(0);
            if (vg != null) {
                for (int i = 0; i < vg.getChildCount(); i++) {
                    android.view.View v = vg.getChildAt(i);
                    if (v instanceof ImagePage) ((ImagePage) v).releaseBitmap();
                }
            }
        } catch (Throwable t) {
            android.util.Log.w(TAG_IV, "release page bitmaps failed", t);
        }

        super.onDestroy();
        try {
            java.util.Set<String> archives = new java.util.HashSet<>();
            if (gallery != null) {
                for (ViewerSource src : gallery) {
                    String a = com.aliya.hyfilemgr.archive.ZipCache.archiveOf(src.raw);
                    if (a != null) archives.add(a);
                }
            }
            long freed = 0;
            for (String a : archives) {
                freed += com.aliya.hyfilemgr.archive.ZipCache.purgeArchive(a);
            }
            if (freed > 0) {
                android.util.Log.i("HyZipCache", "退出查看器，释放 " + freed + " 字节");
            }
        } catch (Throwable ignored) { }
    }

    // ══════ 画质 ══════

    /**
     * 长按循环切换查看画质（只影响本次会话，不回写设置）。
     *
     * <p>默认值来自设置页「图片查看器 → 高清模式」（持久化在
     * hyvq_filemgr 的 viewer_hd_default）。临时行为不覆盖用户偏好。</p>
     */
    private void toggleHd() {
        ViewerSettings.Quality cur = currentViewQuality();
        ViewerSettings.Quality[] all = ViewerSettings.Quality.values();
        int next = (cur.ordinal() + 1) % all.length;
        sessionViewQuality = all[next];
        UiKit.toast(this, "查看画质：" + all[next].label);
        View page = findPage(galleryIndex);
        if (page instanceof ImagePage) {
            ImagePage ip = (ImagePage) page;
            ip.bindSource = null;
            ip.boundQuality = null;
            ip.ensureLoaded(settings.viewQuality, sessionViewQuality);
        }
    }

    /**
     * 快速层的单张位图解码上限（ARGB_8888 下 16MP ≈ 64MB）。
     *
     * <p><b>只约束快速层</b>：深缩放层是分块解码的，不会一次把整张图读进内存，
     * 所以 48MP 的原图依然能放大到 1:1 —— 这正是引入 SSIV 的意义。</p>
     */
    private static final long MAX_FAST_PIXELS = 16_000_000L;

    /** 当前应使用的查看画质（会话覆盖优先） */
    private ViewerSettings.Quality currentViewQuality() {
        return sessionViewQuality != null ? sessionViewQuality : settings.viewQuality;
    }

    /**
     * 快速层解码：按画质档位算采样率，并受内存预算与像素上限约束。
     */
    private Bitmap decodeFast(ViewerSource src, ViewerSettings.Quality wanted,
                              ViewerSettings.Quality[] outActual) throws Exception {
        String path = src.resolvable(this);
        if (path == null) return null;
        boolean isUri = src.kind == ViewerSource.Kind.URI;

        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        if (isUri) {
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(path))) {
                BitmapFactory.decodeStream(in, null, o);
            }
        } else {
            BitmapFactory.decodeFile(path, o);
        }

        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int sample = MemoryBudget.sampleSizeFor(wanted, o.outWidth, o.outHeight,
                screenW, screenH);

        long used = MemoryBudget.usedHeapBytes();
        ViewerSettings.Quality actual = MemoryBudget.resolveQuality(
                wanted, o.outWidth, o.outHeight, screenW, screenH,
                used, settings.memoryLimitBytes());
        if (actual != wanted) {
            sample = MemoryBudget.sampleSizeFor(actual, o.outWidth, o.outHeight,
                    screenW, screenH);
            log(ViewerSettings.LogLevel.WARN,
                    "内存不足降级: " + wanted.label + " → " + actual.label
                            + "（已用 " + (used / 1024 / 1024) + "MB, 上限 "
                            + settings.memoryLimitMb + "MB）");
        }

        // 快速层像素上限：超大图不在这里硬解，交给深缩放层分块
        if (actual == ViewerSettings.Quality.ORIGINAL
                && (long) o.outWidth * o.outHeight > MAX_FAST_PIXELS) {
            actual = ViewerSettings.Quality.HIGH;
            sample = MemoryBudget.sampleSizeFor(actual, o.outWidth, o.outHeight,
                    screenW, screenH);
        }

        o.inSampleSize = sample;
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = actual == ViewerSettings.Quality.LOW
                ? Bitmap.Config.RGB_565 : Bitmap.Config.ARGB_8888;

        log(ViewerSettings.LogLevel.DEBUG,
                "解码 " + o.outWidth + "x" + o.outHeight
                        + " → sample=" + sample + " " + actual.label
                        + " 堆已用 " + (used / 1024 / 1024) + "MB");

        if (outActual != null) outActual[0] = actual;

        if (isUri) {
            try (InputStream in = getContentResolver().openInputStream(Uri.parse(path))) {
                return BitmapFactory.decodeStream(in, null, o);
            }
        }
        return BitmapFactory.decodeFile(path, o);
    }

    /**
     * 双击目标的缩放比例：让双击后图片正好铺满一个方向。
     *
     * <p>固定 2 倍的问题：长图（宽高比远离屏幕）双击后只放大到一半高度，
     * 用户还得再拖。Fossify 为此连修三版，算法就是比宽高比。</p>
     *
     * @return 目标 scale；无法判断时返回 -1（沿用库默认）
     */
    private float doubleTapScaleFor(int imgW, int imgH) {
        if (imgW <= 0 || imgH <= 0) return -1f;
        int vw = pager.getWidth(), vh = pager.getHeight();
        if (vw <= 0 || vh <= 0) return -1f;

        float fillW = vw / (float) imgW;      // 按宽度铺满
        float fillH = vh / (float) imgH;      // 按高度铺满
        float fit = Math.min(fillW, fillH);   // 整图装进屏幕（SSIV 的最小缩放）
        float fill = Math.max(fillW, fillH);  // 铺满屏幕（会裁切）

        // 图片比例与屏幕接近：铺满与装下差不多，双击用 2 倍更自然
        if (fill <= fit * 1.05f) return fit * 2f;
        // 否则双击直接到「铺满」，长图不会再停在半屏
        return fill;
    }

    /** 按设备 DPI 选瓦片精度：高分屏要更细的瓦片，低端机省内存 */
    private int minTileDpi() {
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        float avg = (m.xdpi + m.ydpi) / 2f;
        if (avg > 400) return 320;
        if (avg > 300) return 220;
        return 160;
    }

    private void log(ViewerSettings.LogLevel level, String msg) {
        if (!settings.logLevel.allows(level)) return;
        switch (level) {
            case ERROR: android.util.Log.e(TAG_IV, msg); break;
            case WARN:  android.util.Log.w(TAG_IV, msg); break;
            case INFO:  android.util.Log.i(TAG_IV, msg); break;
            case DEBUG: android.util.Log.d(TAG_IV, msg); break;
            default: break;
        }
    }

    // ══════ 顶/底栏显隐 ══════

    private void toggleBars() {
        setBarsVisible(!barsVisible);
    }

    private void setBarsVisible(boolean show) {
        barsVisible = show;
        int vis = show ? View.VISIBLE : View.GONE;
        topBar.setVisibility(vis);
        bottomBar.setVisibility(show && !infoVisible ? View.VISIBLE : View.GONE);

        View root = findViewById(com.aliya.hyfilemgr.R.id.iv_root);
        ImageView backBtn = findViewById(com.aliya.hyfilemgr.R.id.btn_iv_back);
        ImageView infoBtn = findViewById(com.aliya.hyfilemgr.R.id.btn_iv_info);
        TextView title = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_title);
        TextView info = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_info);
        TextView counter = findViewById(com.aliya.hyfilemgr.R.id.tv_iv_counter);
        int mainText = show ? 0xFF1A1A1A : 0xFFFFFFFF;
        int scrim = show ? 0x00000000 : 0x99000000;
        topBar.setBackgroundColor(scrim);
        bottomBar.setBackgroundColor(scrim);
        backBtn.setColorFilter(mainText);
        infoBtn.setColorFilter(mainText);
        title.setTextColor(mainText);
        info.setTextColor(mainText);
        counter.setTextColor(mainText);
        tintBottomButtons(mainText);

        android.animation.ValueAnimator bgAnim = android.animation.ValueAnimator.ofObject(
                new android.animation.ArgbEvaluator(), currentBg, show ? 0xFFFFFFFF : 0xFF000000);
        bgAnim.setDuration(firstApply ? 0 : BG_ANIM_MS);
        bgAnim.addUpdateListener(a -> {
            currentBg = (int) a.getAnimatedValue();
            root.setBackgroundColor(currentBg);
        });
        bgAnim.start();
        firstApply = false;

        android.view.Window w = getWindow();
        w.setStatusBarColor(show ? 0xFFFFFFFF : 0x00000000);
        androidx.core.view.WindowCompat.getInsetsController(w, w.getDecorView())
                .setAppearanceLightStatusBars(show);
    }

    /** 底部栏三按钮图标+文字换色 */
    private void tintBottomButtons(int color) {
        int[][] ids = {
                {com.aliya.hyfilemgr.R.id.btn_iv_share, com.aliya.hyfilemgr.R.id.iv_share_icon},
                {com.aliya.hyfilemgr.R.id.btn_iv_delete, com.aliya.hyfilemgr.R.id.iv_delete_icon},
                {com.aliya.hyfilemgr.R.id.btn_iv_wallpaper,
                        com.aliya.hyfilemgr.R.id.iv_wallpaper_icon}};
        for (int[] pair : ids) {
            LinearLayout row = findViewById(pair[0]);
            ImageView icon = row.findViewById(pair[1]);
            TextView label = (TextView) row.getChildAt(1);
            icon.setColorFilter(color);
            label.setTextColor(color);
        }
    }

    // ══════ 底部功能栏动作 ══════

    /** 系统分享：content:// 用原 Uri，本地文件走 FileProvider，zip 条目先解出 */
    private void shareImage(ViewerSource src) {
        if (src == null) return;
        try {
            String realPath = src.resolvable(this);
            if (realPath == null) {
                UiKit.toast(this, "解出失败，无法分享");
                return;
            }
            Uri uri;
            String name;
            if (src.kind == ViewerSource.Kind.URI) {
                uri = Uri.parse(realPath);
                name = src.displayName;
            } else {
                File f = new File(realPath);
                uri = androidx.core.content.FileProvider.getUriForFile(
                        this, getPackageName() + ".fileprovider", f);
                name = f.getName();
            }
            String mime = getMimeType(name);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType(mime != null ? mime : "image/*");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "分享图片"));
        } catch (Throwable t) {
            UiKit.toast(this, "分享失败：" + t.getMessage());
        }
    }

    /** 删除确认：确认后回传主界面，由模块走回收站+列表刷新 */
    private void confirmDelete(String path) {
        String name = new File(path).getName();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("⚠ 删除确认");
        title.setTextSize(15);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(0xFFFFFFFF);
        title.setPadding(dp(4), 0, dp(4), dp(6));
        box.addView(title);

        TextView tv = new TextView(this);
        tv.setText("确定删除「" + name + "」吗？\n（将按主界面设置移入回收站或直接删除）");
        tv.setTextSize(13);
        tv.setTextColor(0xCCFFFFFF);
        tv.setPadding(dp(4), 0, dp(4), dp(8));
        box.addView(tv);

        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(android.view.Gravity.END);

        final android.app.Dialog dialog = UiKit.glassDialog(this, box);
        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(15);
        cancel.setTextColor(0xCCFFFFFF);
        cancel.setPadding(dp(16), dp(8), dp(16), dp(8));
        cancel.setOnClickListener(v -> UiKit.dismissWithAnim(dialog));
        TextView ok = new TextView(this);
        ok.setText("删除");
        ok.setTextSize(15);
        ok.setTypeface(null, android.graphics.Typeface.BOLD);
        ok.setTextColor(0xFFFF6E6E);
        ok.setPadding(dp(16), dp(8), dp(16), dp(8));
        ok.setOnClickListener(v -> {
            UiKit.dismissWithAnim(dialog);
            Intent data = new Intent();
            data.putExtra(RESULT_ACTION_DELETE, path);
            setResult(RESULT_OK, data);
            finish();
        });
        btns.addView(cancel);
        btns.addView(ok);
        box.addView(btns);

        dialog.show();
    }

    /**
     * 设为背景：先选目标（全局 / 文件列表页），确认后回传主界面。
     *
     * <p>不用 AlertDialog：framework 主题下它是深底深字，与暗色沉浸不一致。</p>
     */
    private void askWallpaperTarget(String path) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("设为背景图");
        title.setTextSize(15);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(0xFFFFFFFF);
        title.setPadding(dp(4), 0, dp(4), dp(6));
        box.addView(title);

        final android.app.Dialog dialog = UiKit.glassDialog(this, box);

        String[] targets = {"全局背景", "文件列表页背景"};
        for (int i = 0; i < targets.length; i++) {
            final int which = i;
            TextView row = new TextView(this);
            row.setText(targets[i]);
            row.setTextSize(15);
            row.setTextColor(0xE6FFFFFF);
            row.setPadding(dp(4), dp(12), dp(4), dp(12));
            row.setBackgroundResource(com.aliya.hyfilemgr.R.drawable.bg_ripple);
            row.setClickable(true);
            row.setOnClickListener(v -> {
                UiKit.dismissWithAnim(dialog);
                Intent data = new Intent();
                data.putExtra(RESULT_ACTION_WALLPAPER, path);
                data.putExtra(EXTRA_FOR_FM, which == 1);
                setResult(RESULT_OK, data);
                finish();
            });
            box.addView(row);
        }

        TextView cancel = new TextView(this);
        cancel.setText("取消");
        cancel.setTextSize(13);
        cancel.setTextColor(0x99FFFFFF);
        cancel.setPadding(dp(4), dp(10), dp(4), dp(2));
        cancel.setOnClickListener(v -> UiKit.dismissWithAnim(dialog));
        box.addView(cancel);

        dialog.show();
    }

    private String getMimeType(String name) {
        String ext = "";
        int i = name.lastIndexOf('.');
        if (i >= 0) ext = name.substring(i + 1).toLowerCase(Locale.ROOT);
        switch (ext) {
            case "png": return "image/png";
            case "jpg": case "jpeg": return "image/jpeg";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "bmp": return "image/bmp";
            case "heic": case "heif": return "image/heic";
            case "avif": return "image/avif";
            default: return null;
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
