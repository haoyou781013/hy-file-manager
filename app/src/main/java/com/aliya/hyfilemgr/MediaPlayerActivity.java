package com.aliya.hyfilemgr;

import android.app.Activity;
import android.app.Dialog;
import android.graphics.Bitmap;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.view.PixelCopy;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.media3.common.C;
import androidx.media3.common.MimeTypes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.ui.AspectRatioFrameLayout;
import androidx.media3.ui.PlayerView;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import com.aliya.hyfilemgr.player.GestureController;
import com.aliya.hyfilemgr.player.GestureSink;
import com.aliya.hyfilemgr.player.PlayerCore;
import com.aliya.hyfilemgr.player.PlayerSettings;
import com.aliya.hyfilemgr.ui.UiKit;
/**
 * 内置播放器（Media3 / ExoPlayer 统一内核）。
 *
 * <p>改造前用原生 {@code VideoView}，注释自承「本页只处理视频，音频走文件管理的弹窗播放器
 * ——{@code VideoView} 依赖 Surface，把 View 隐藏后音频无输出」。现在换成 {@link ExoPlayer}：
 * 它**不依赖 Surface**，音频可直接出声，于是音视频共用同一个内核。</p>
 *
 * <p>另一项关键收益：**能注入请求头**（{@link PlayerCore#create}）。实测采集到的番剧源
 * 几乎都要求特定 User-Agent / Referer / Cookie，而 {@code VideoView} 连 headers 重载都没有，
 * 且 {@code MediaPlayer} 的 headers 对 HLS 分片不生效。</p>
 *
 * <p>支持**同目录左右切换**：打开时收到当前目录下的音视频列表与起始索引，
 * 点「上一个 / 下一个」切换并自动播放（列表由文件管理收集同目录同类型文件）。</p>
 *
 * <p>新增：{@link #EXTRA_HEADERS} 可随 Intent 传入请求头（网络播放用），
 * 以及直接播放 http(s) 地址（在线源用）。</p>
 */
public class MediaPlayerActivity extends Activity {

    /** 切集预解析用单线程池：裸线程不可取消，快速切集会同时跑多个 */
    private static final java.util.concurrent.ExecutorService PREPARE_EXECUTOR =
            java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "HyPlayerPrepare");
                t.setDaemon(true);
                return t;
            });


    /** 应用级 DPI 覆盖：让「设置 → 显示密度」只对本应用生效（见 DpiUtils） */
    @Override
    protected void attachBaseContext(android.content.Context base) {
        super.attachBaseContext(com.aliya.hyfilemgr.util.DpiUtils.wrap(base));
    }

    public static final String EXTRA_PATH = "media_path";     // 兼容单文件调用
    public static final String EXTRA_URI = "media_uri";       // 兼容单文件调用
    public static final String EXTRA_TITLE = "media_title";
    public static final String EXTRA_LIST = "media_list";     // String[] 播放列表
    public static final String EXTRA_INDEX = "media_index";   // 起始索引
    public static final String EXTRA_IS_URI = "media_is_uri"; // 列表项是否为 content://
    /** 请求头 Bundle（网络播放用）。键值均为 String。 */
    public static final String EXTRA_HEADERS = "media_headers";
    /** 观看历史的业务键（动漫模块传「集页面地址」），用于回写进度 */
    public static final String EXTRA_HISTORY_KEY = "media_history_key";
    /** 续播起点（毫秒） */
    public static final String EXTRA_START_MS = "media_start_ms";
    /** B站番剧 season_id（取弹幕用，<=0 表示不加载弹幕） */
    public static final String EXTRA_DANMAKU_SEASON = "media_danmaku_season";
    /** 集序号（1 起） */
    public static final String EXTRA_DANMAKU_EP = "media_danmaku_ep";

    // ── 动漫模式（播放器内选集用；参考 Kazumi 的选集面板）──
    /** 集标题数组 */
    public static final String EXTRA_EP_TITLES = "media_ep_titles";
    /** 集页面地址数组（切集时用它重新解析拿直链） */
    public static final String EXTRA_EP_URLS = "media_ep_urls";
    /** 当前集下标 */
    public static final String EXTRA_EP_INDEX = "media_ep_index";
    /** 源配置 JSON（切集解析用） */
    public static final String EXTRA_SOURCE_JSON = "media_source_json";
    /** 线路名 */
    public static final String EXTRA_CHANNEL_NAME = "media_channel_name";
    /** 显示标题（番剧名 · 线路） */
    public static final String EXTRA_DISPLAY_TITLE = "media_display_title";

    /**
     * 构造「播放单个网络地址」的 Intent —— 在线源（番剧/远程媒体）走这里。
     *
     * <p>本页原有的调用方 {@code FileManagerModule.openWithBuiltInPlayer} 是为**本地文件列表**
     * 设计的（会收集同目录文件做左右切换），网络地址没有"同目录"可言，所以单开这个入口。
     * 二者共用同一个 Media3 内核。</p>
     *
     * @param headers 请求头（Referer / User-Agent / Cookie 等），可为 null。
     *                注意：这些头会作用于**播放列表与全部分片请求**（见 PlayerCore 的说明）。
     */
    public static android.content.Intent urlIntent(android.content.Context ctx, String url,
                                                   String title, Map<String, String> headers) {
        return urlIntent(ctx, url, title, headers, null, 0L);
    }

    /**
     * 带观看历史键与续播起点的版本（动漫模块专用：key = 集页面地址）。
     *
     * @param historyKey 用于回写进度；null 表示不记录（普通文件播放）
     * @param startMs    续播起点，0 表示从头
     */
    public static android.content.Intent urlIntent(android.content.Context ctx, String url,
                                                   String title, Map<String, String> headers,
                                                   String historyKey, long startMs) {
        return urlIntent(ctx, url, title, headers, historyKey, startMs, null, null, -1, null, null);
    }

    /**
     * 完整版（动漫模块用）：额外带上整条线路的集列表与源配置，
     * 这样**播放器内部就能选集**，不必退回动漫页。
     */
    public static android.content.Intent urlIntent(android.content.Context ctx, String url,
                                                   String title, Map<String, String> headers,
                                                   String historyKey, long startMs,
                                                   String[] epTitles, String[] epUrls, int epIndex,
                                                   String sourceJson, String channelName) {
        android.content.Intent i = new android.content.Intent(ctx, MediaPlayerActivity.class);
        i.putExtra(EXTRA_URI, url);
        i.putExtra(EXTRA_IS_URI, true);
        i.putExtra(EXTRA_TITLE, title);
        if (headers != null && !headers.isEmpty()) {
            Bundle b = new Bundle();
            for (Map.Entry<String, String> e : headers.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    b.putString(e.getKey(), e.getValue());
                }
            }
            i.putExtra(EXTRA_HEADERS, b);
        }
        if (historyKey != null && !historyKey.isEmpty()) i.putExtra(EXTRA_HISTORY_KEY, historyKey);
        if (startMs > 0) i.putExtra(EXTRA_START_MS, startMs);
        if (epTitles != null && epUrls != null && epTitles.length == epUrls.length && epTitles.length > 0) {
            i.putExtra(EXTRA_EP_TITLES, epTitles);
            i.putExtra(EXTRA_EP_URLS, epUrls);
            i.putExtra(EXTRA_EP_INDEX, epIndex);
            i.putExtra(EXTRA_DISPLAY_TITLE, title);
            if (sourceJson != null) i.putExtra(EXTRA_SOURCE_JSON, sourceJson);
            if (channelName != null) i.putExtra(EXTRA_CHANNEL_NAME, channelName);
        }
        i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    // 扩展名集合已统一到 util/Exts。

    private PlayerView playerView;
    private ExoPlayer player;
    private View placeholder, controls, topBar;
    private ImageView btnPlay, btnPrev, btnNext;
    private SeekBar seekBar;
    /** 拖动进度条时跟随手指的时间气泡 */
    private TextView seekBubble;
    private TextView tvPos, tvDur, tvTitle, tvCounter, tvAudioName;
    /** 播放器增强（对齐 Kazumi）：倍速与画面比例用文字按钮循环切换 */
    private TextView tvSpeed, tvRatio;
    // ── 弹幕（基础版：B站弹幕源 + 自绘引擎）──
    private com.aliya.hyfilemgr.player.DanmakuView danmakuView;
    private TextView btnDanmaku;
    private boolean danmakuOn = false;
    private long danmakuSeasonId = -1;
    private int danmakuEpNo = 1;
    /** 播放器设置快照（onCreate 时读一次；改设置后下次进入生效） */
    private PlayerSettings settings = PlayerSettings.defaults();

    private static final float[] SPEEDS = {1.0f, 1.25f, 1.5f, 2.0f, 0.5f, 0.75f};
    private static final String[] SPEED_LABELS = {"1.0×", "1.25×", "1.5×", "2.0×", "0.5×", "0.75×"};
    private static final int[] RATIOS = {
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
    };
    private static final String[] RATIO_LABELS = {"适应", "拉伸", "裁剪"};
    private int speedIdx = 0;
    private int ratioIdx = 0;

    // ── 手势（对齐 Kazumi/主流播放器）：水平快进、左半亮度、右半音量、双击暂停、长按加速 ──
    /** 手势识别器（阶段 2 抽出，只识别不执行） */
    private GestureController gestureController;
    /** 手势语义出口的实现（把比例换成秒数/亮度增量） */
    private GestureSink gestureSink;

    // ── 动漫模式：播放器内选集 ──
    private boolean animeMode = false;
    private String[] epTitles, epUrls;
    private int epIndex = 0;
    private String sourceJson, channelName, displayTitle;
    private LinearLayout errorOverlay;
    private TextView tvError;
    private TextView btnEpisodes;

    // ── 观看历史（续播 + 进度回写）──
    private com.aliya.hyfilemgr.anime.WatchHistory watchHistory;
    private String historyKey;
    private long pendingStartMs = 0L;
    private final Handler historyHandler = new Handler(Looper.getMainLooper());
    private final Runnable historyTick = new Runnable() {
        @Override public void run() {
            saveHistoryProgress();
            historyHandler.postDelayed(this, 5000L);
        }
    };
    // ── 手势反馈 HUD ──
    /** 手势提示浮层（双击暂停 / 长按倍速 / 滑动 seek 时短暂显示） */
    private View gestureHud;
    private ImageView hudIcon;
    private TextView hudText;
    private Runnable hudHideRunnable;
    /** HUD 文字节流：上次更新时间戳，避免滑动 seek 时每帧重排 */
    private long lastHudUpdateMs = 0L;

    private boolean longPressing = false;
    private long seekTargetMs = -1;

    private String[] playlist;
    private int idx = 0;
    private boolean isUri = false;
    private Map<String, String> headers;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean dragging = false;
    private boolean controlsVisible = true;
    /** 控制条自动隐藏延迟；由 settings.hideDelayMs 决定，不再硬编码 */
    private long controlsAutoHideMs = PlayerSettings.DEFAULT_HIDE_DELAY_MS;
    /** 自动隐藏任务；显示控制条时重排，隐藏时撤掉 */
    private Runnable controlsHideRunnable;
    /** 是否已进入可播状态（对应原 VideoView 的 prepared 语义） */
    private boolean prepared = false;
    /** 标记"是我们主动切换"的加载，用于区分播放结束与出错 */
    private boolean switching = false;
    /** 播放请求序号：后台解析完成后，只有最后一次请求的结果能落地 */
    private int playSeq = 0;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            syncProgress();
            syncDanmakuTime();
            handler.postDelayed(this, 500);
        }
    };

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        // 播放器设置快照（是否自动隐藏 / 隐藏延迟 / 长按倍速 / 双击跳转秒数）。
        // 在 setContentView 之前读，保证首次布局就按用户配置走。
        settings = PlayerSettings.load(this);
        controlsAutoHideMs = settings.autoHide ? settings.hideDelayMs : 0L;

        setContentView(R.layout.activity_media_player);

        // 弹幕季 id / 集数：此前从未读取 extra，导致 initDanmaku() 首行
        // (danmakuSeasonId <= 0) 直接 return，弹幕永远是 0 条
        danmakuSeasonId = getIntent().getIntExtra(EXTRA_DANMAKU_SEASON, -1);
        danmakuEpNo = getIntent().getIntExtra(EXTRA_DANMAKU_EP, 1);
        playerView = findViewById(R.id.video_view);
        placeholder = findViewById(R.id.audio_placeholder);
        controls = findViewById(R.id.player_controls);
        topBar = findViewById(R.id.player_top);
        btnPlay = findViewById(R.id.btn_player_play);
        btnPrev = findViewById(R.id.btn_player_prev);
        btnNext = findViewById(R.id.btn_player_next);
        ImageView btnBack = findViewById(R.id.btn_player_back);
        seekBar = findViewById(R.id.seek_player);
        seekBubble = findViewById(R.id.seek_bubble);
        tvPos = findViewById(R.id.tv_player_pos);
        tvDur = findViewById(R.id.tv_player_dur);
        tvTitle = findViewById(R.id.tv_player_title);
        tvCounter = findViewById(R.id.tv_player_counter);
        tvAudioName = findViewById(R.id.tv_audio_name);
        View root = findViewById(R.id.player_root);
        // 手势反馈浮层：可见性由 showGestureHud() 控制
        gestureHud = findViewById(R.id.player_gesture_hud);
        hudIcon = findViewById(R.id.hud_icon);
        hudText = findViewById(R.id.hud_text);

        // ── 请求头（网络源需要）──
        // 动漫模式：带上整条线路的集列表，播放器内即可选集
        epTitles = getIntent().getStringArrayExtra(EXTRA_EP_TITLES);
        epUrls = getIntent().getStringArrayExtra(EXTRA_EP_URLS);
        epIndex = getIntent().getIntExtra(EXTRA_EP_INDEX, 0);
        sourceJson = getIntent().getStringExtra(EXTRA_SOURCE_JSON);
        channelName = getIntent().getStringExtra(EXTRA_CHANNEL_NAME);
        displayTitle = getIntent().getStringExtra(EXTRA_DISPLAY_TITLE);
        animeMode = epTitles != null && epUrls != null && epTitles.length == epUrls.length
                && epTitles.length > 0;

        // 观看历史：续播起点 + 进度回写键
        historyKey = getIntent().getStringExtra(EXTRA_HISTORY_KEY);
        pendingStartMs = getIntent().getLongExtra(EXTRA_START_MS, 0L);
        if (historyKey != null && !historyKey.isEmpty()) {
            watchHistory = new com.aliya.hyfilemgr.anime.WatchHistory(this);
        }

        Bundle hb = getIntent().getBundleExtra(EXTRA_HEADERS);
        if (hb != null && !hb.isEmpty()) {
            headers = new HashMap<>();
            for (String k : hb.keySet()) {
                String v = hb.getString(k);
                if (k != null && v != null) headers.put(k, v);
            }
        }

        // ── 组装播放列表（优先取列表，兼容旧的单文件传参）──
        String[] list = getIntent().getStringArrayExtra(EXTRA_LIST);
        int startIdx = getIntent().getIntExtra(EXTRA_INDEX, 0);
        isUri = getIntent().getBooleanExtra(EXTRA_IS_URI, false);
        if (list == null || list.length == 0) {
            String path = getIntent().getStringExtra(EXTRA_PATH);
            String uriStr = getIntent().getStringExtra(EXTRA_URI);
            String single = (path != null && !path.isEmpty()) ? path : uriStr;
            if (single == null || single.isEmpty()) {
                UiKit.toast(this, "缺少播放地址");
                finish();
                return;
            }
            isUri = (uriStr != null && !uriStr.isEmpty());
            list = new String[]{single};
            startIdx = 0;
        }
        playlist = list;
        idx = Math.max(0, Math.min(startIdx, playlist.length - 1));

        // ── 创建统一内核（headers 在这里生效，作用于播放列表与全部分片请求）──
        // zip 虚拟路径需要 cacheDir 解出，先注入 Application context
        PlayerCore.init(getApplicationContext());
        player = PlayerCore.create(this, headers);
        playerView.setPlayer(player);
        player.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (state == Player.STATE_READY) {
                    prepared = true;
                    switching = false;
                    hideError();
                    // 续播定位（只做一次）
                    if (pendingStartMs > 0) {
                        try {
                            player.seekTo(pendingStartMs);
                        } catch (Throwable ignored) {
                        }
                        pendingStartMs = 0L;
                    }
                    // 启动进度回写（每 5 秒）
                    historyHandler.removeCallbacks(historyTick);
                    if (watchHistory != null) historyHandler.postDelayed(historyTick, 5000L);
                    int dur = (int) Math.max(0, player.getDuration());
                    seekBar.setMax(dur);
                    tvDur.setText(fmt(dur));
                    updatePlayIcon();
                    handler.removeCallbacks(ticker);
                    handler.post(ticker);
                    syncDanmakuTime();
                    if (player.getPlayWhenReady() && !player.isPlaying()) {
                        // READY 但未播（如暂停后的 seek），保持用户意图不动
                    }
                } else if (state == Player.STATE_ENDED) {
                    updatePlayIcon();
                    // 循环列表：播完自动下一个，最后一个播完回到第一个
                    playAt(idx < playlist.length - 1 ? idx + 1 : 0);
                } else if (state == Player.STATE_BUFFERING) {
                    if (!prepared) tvDur.setText("缓冲中…");
                }
            }

            @Override public void onPlayerError(PlaybackException error) {
                switching = false;
                prepared = false;
                String msg = error.getErrorCodeName();
                // 打日志：下次出问题能直接从 logcat 定位（含 cause 链与当前 URL）
                try {
                    StringBuilder sb = new StringBuilder("playback error: ").append(msg)
                            .append(" | media=").append(
                                    (playlist != null && idx >= 0 && idx < playlist.length)
                                            ? playlist[idx] : "?")
                            .append(" | headers=").append(headers == null ? "none" : headers.keySet());
                    Throwable c = error.getCause();
                    int depth = 0;
                    while (c != null && depth++ < 4) {
                        sb.append(" <- ").append(c.getClass().getSimpleName()).append(": ").append(c.getMessage());
                        c = c.getCause();
                    }
                    android.util.Log.e("HYVQ_PLAYER", sb.toString());
                } catch (Throwable ignored) {
                }
                tvDur.setText("无法播放");
                // 内嵌显示（不再弹 Toast），并给出可读的说明
                showError(friendlyError(msg), error);
            }

            @Override public void onIsPlayingChanged(boolean isPlaying) {
                updatePlayIcon();
                // 播放状态变了：控制条若可见，重新计时（暂停 → 停表不隐藏；恢复播放 → 重新 3 秒）
                if (controlsVisible) scheduleControlsAutoHide();
            }
        });

        setupGestures(root);
        btnBack.setOnClickListener(v -> finish());
        btnPlay.setOnClickListener(v -> togglePlay());
        btnPrev.setOnClickListener(v -> step(-1));
        btnNext.setOnClickListener(v -> step(1));
        ImageView btnList = findViewById(R.id.btn_player_list);
        if (btnList != null) btnList.setOnClickListener(v -> showPlaylistPicker());

        // ── 弹幕（基础版）──
        initDanmaku();

        // 内嵌错误浮层（用户要求：不要用弹出的界面）
        errorOverlay = findViewById(R.id.player_error_overlay);
        tvError = findViewById(R.id.tv_player_error);
        TextView btnRetry = findViewById(R.id.btn_player_retry);
        if (btnRetry != null) btnRetry.setOnClickListener(v -> {
            hideError();
            if (playlist != null && idx >= 0 && idx < playlist.length) playAt(idx);
        });

        // 选集按钮：仅动漫模式可用（参考 Kazumi 的选集）
        btnEpisodes = findViewById(R.id.btn_player_episodes);
        if (btnEpisodes != null) {
            btnEpisodes.setVisibility(animeMode ? View.VISIBLE : View.GONE);
            if (animeMode) btnEpisodes.setOnClickListener(v -> showEpisodePicker());
        }

        // ── 播放器增强：倍速 / 画面比例 / 截图 ──
        tvSpeed = findViewById(R.id.btn_player_speed);
        tvRatio = findViewById(R.id.btn_player_ratio);
        if (tvSpeed != null) tvSpeed.setOnClickListener(v -> showSpeedPicker());
        if (tvRatio != null) tvRatio.setOnClickListener(v -> cycleRatio());
        if (tvSpeed != null) tvSpeed.setOnLongClickListener(v -> { captureFrame(); return true; });

        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (!fromUser) return;
                // 左侧时间同步更新（精度数字的第二个落点）
                tvPos.setText(fmt(progress));
                // 跟随气泡：143 分钟的视频每像素约 9.5 秒，
                // 只有精确数字才让用户能定位。气泡比 tvPos 更近手指、字号更大。
                showSeekBubble(sb, progress);
            }

            @Override public void onStartTrackingTouch(SeekBar sb) {
                dragging = true;
                // 拖进度条时不许自动隐藏（否则拖到一半控制条没了）
                cancelControlsAutoHide();
                if (seekBubble != null) seekBubble.setVisibility(View.VISIBLE);
            }

            @Override public void onStopTrackingTouch(SeekBar sb) {
                dragging = false;
                if (seekBubble != null) seekBubble.setVisibility(View.GONE);
                // 松手后重新开始 3 秒倒计时
                if (controlsVisible) scheduleControlsAutoHide();
                if (prepared && player != null) player.seekTo(sb.getProgress());
            }
        });

        playAt(idx);
    }

    /** 切到第 i 个并自动播放 */
    private void playAt(int i) {
        // 切换媒体后 ExoPlayer 会保留 playbackSpeed，按钮文案无需重置
        if (playlist == null || i < 0 || i >= playlist.length || player == null) return;
        idx = i;
        final String path = playlist[i];
        String name = baseName(path);
        // 动漫模式：显示「番剧名 · 线路 · 第N集」，而不是 index.m3u8 这种地址末段
        if (animeMode && epIndex >= 0 && epIndex < epTitles.length) {
            String ep = epTitles[epIndex];
            String head = displayTitle == null || displayTitle.isEmpty()
                    ? "" : displayTitle + " · ";
            tvTitle.setText(head + (ep == null || ep.isEmpty() ? ("第 " + (epIndex + 1) + " 集") : ep));
            tvCounter.setText((epIndex + 1) + " / " + epTitles.length);
        } else {
            tvTitle.setText(name);
            tvCounter.setText((i + 1) + " / " + playlist.length);
        }

        boolean isVideo = isVideoFile(name);
        placeholder.setVisibility(isVideo ? View.GONE : View.VISIBLE);
        playerView.setVisibility(isVideo ? View.VISIBLE : View.INVISIBLE);
        if (!isVideo) tvAudioName.setText(name);

        prepared = false;
        switching = true;
        updatePlayIcon();
        seekBar.setProgress(0);
        // 切歌/切集后把控制条显示出来并重新计时，让用户看到新标题
        if (!controlsVisible) {
            controlsVisible = true;
            applyControlsVisible();
        }
        scheduleControlsAutoHide();
        seekBar.setMax(0);
        tvPos.setText("00:00");
        tvDur.setText("00:00");
        btnPrev.setAlpha(i > 0 ? 1f : 0.35f);
        btnNext.setAlpha(i < playlist.length - 1 ? 1f : 0.35f);

        // 解析 MediaItem 可能很重：zip:// 场景要把视频整段解到缓存（动辄几百 MB），
        // 外挂字幕也要读文件。全放主线程会让「点开视频」卡住数秒，直接 ANR。
        // 后台解析 → 回主线程 prepare；playSeq 防快速切集时旧结果覆盖新结果。
        final int mySeq = ++playSeq;
        final boolean fIsUri = isUri;
        // 单线程池代替裸线程：切集时旧任务不会无限堆积；任务内再用 seq 快速退出
        PREPARE_EXECUTOR.execute(() -> {
            if (mySeq != playSeq) return;
            List<androidx.media3.common.MediaItem.SubtitleConfiguration> subs = null;
            androidx.media3.common.MediaItem base = null;
            String err = null;
            try {
                // 外挂字幕（对齐 Kazumi）：优先用 ExoPlayer 内建字幕轨道，
                // 支持 SRT / SSA(ASS) / VTT；ASS 特效需 libass，本项目不做。
                subs = findSubtitles(path, fIsUri);
                base = PlayerCore.mediaItem(path, fIsUri);
            } catch (Throwable t) {
                err = t.getMessage();
            }
            final List<androidx.media3.common.MediaItem.SubtitleConfiguration> fSubs = subs;
            final androidx.media3.common.MediaItem fBase = base;
            final String fErr = err;
            runOnUiThread(() -> {
                if (isDestroyed() || mySeq != playSeq || player == null) return;
                if (fErr != null) {
                    UiKit.toast(this, "打开失败：" + fErr);
                    return;
                }
                if (fBase == null) {
                    UiKit.toast(this, "无效的播放地址");
                    return;
                }
                androidx.media3.common.MediaItem mi = fBase;
                if (fSubs != null && !fSubs.isEmpty()) {
                    mi = fBase.buildUpon().setSubtitleConfigurations(fSubs).build();
                    UiKit.toast(this, "已加载 " + fSubs.size() + " 条字幕");
                }
                player.setMediaItem(mi);
                player.setPlayWhenReady(true);
                player.prepare();
            });
        });
    }

    /** 左下角「选择文件」：列出当前播放列表（当前目录的音视频文件），点选即切换播放 */
    private void showPlaylistPicker() {
        if (playlist == null || playlist.length == 0) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(UiKit.sectionHeader(this, "播放列表（" + playlist.length + "）"));

        android.widget.ScrollView sc = new android.widget.ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        sc.addView(col);
        android.widget.LinearLayout.LayoutParams slp = new android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT,
                (int) (getResources().getDisplayMetrics().density * 300));
        box.addView(sc, slp);

        final android.app.Dialog d = UiKit.glassDialog(this, box);
        int primary = UiKit.color(this, com.google.android.material.R.attr.colorPrimary);
        int normal = UiKit.color(this, com.google.android.material.R.attr.colorOnSurface);
        int pad = (int) (getResources().getDisplayMetrics().density * 10);

        for (int i = 0; i < playlist.length; i++) {
            final int index = i;
            TextView tv = new TextView(this);
            tv.setText((i + 1) + ".  " + baseName(playlist[i]));
            tv.setTextSize(13);
            tv.setPadding(pad, pad, pad, pad);
            tv.setMaxLines(1);
            tv.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
            tv.setTextColor(i == idx ? primary : normal);
            if (i == idx) tv.setTypeface(null, android.graphics.Typeface.BOLD);
            tv.setOnClickListener(v -> {
                d.dismiss();
                playAt(index);
            });
            col.addView(tv);
        }
        d.show();
    }

    /** 左右切换（循环）：首尾相接，不做越界提示打断 */
    private void step(int delta) {
        if (playlist == null || playlist.length == 0) return;
        int n = idx + delta;
        if (n < 0) n = playlist.length - 1;
        if (n >= playlist.length) n = 0;
        playAt(n);
    }

    private static String baseName(String p) {
        if (p == null) return "";
        int s = p.lastIndexOf('/');
        return (s >= 0 && s < p.length() - 1) ? p.substring(s + 1) : p;
    }

    private boolean isVideoFile(String name) {
        if (name == null) return true;
        // 网络地址常带 ?query#fragment，必须先剥离——
        // 否则 "a.m3u8?token=x" 取到的后缀是 "m3u8?token=x"，落不进白名单，视频会被误判成音频。
        int q = name.indexOf('?');
        if (q >= 0) name = name.substring(0, q);
        int h = name.indexOf('#');
        if (h >= 0) name = name.substring(0, h);
        int dot = name.lastIndexOf('.');
        if (dot < 0) return true;
        String ext = name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT);
        // 流媒体后缀也按视频处理
        if ("m3u8".equals(ext) || "mpd".equals(ext)) return true;
        return com.aliya.hyfilemgr.util.Exts.isVideo(ext);
    }

    /**
     * 播放/暂停切换。
     *
     * <p><b>改用 Media3 官方 Util</b>：旧实现 {@code if (isPlaying()) pause(); else play();}
     * 有两个问题——</p>
     * <ul>
     *   <li>播完后 ExoPlayer 处于 {@code STATE_ENDED}，此时 {@code play()} 是 no-op，
     *       用户点播放键<b>毫无反应</b>，只能退出去重进；</li>
     *   <li>缓冲中 / 被音频焦点抑制时 {@code isPlaying()} 返回 false，
     *       但语义上不是「暂停」，点了会变成「又调一次 play」。</li>
     * </ul>
     * <p>{@link androidx.media3.common.util.Util#handlePlayPauseButtonAction}
     * 内部已处理 ENDED（先 seekToDefaultPosition 再 play）、
     * playbackSuppressionReason、以及 COMMAND_PLAY_PAUSE 可用性检查。</p>
     */
    private void togglePlay() {
        if (player == null) return;
        if (!prepared) {
            playAt(idx);
            return;
        }
        androidx.media3.common.util.Util.handlePlayPauseButtonAction(player);
        updatePlayIcon();
    }

    /**
     * 按播放器实际状态刷新中央按钮图标。
     *
     * <p>用 {@code Util.shouldShowPlayButton()} 而不是 {@code isPlaying()}：
     * 后者在 ENDED / BUFFERING / 被抑制时都为 false，但应该显示「播放」还是「暂停」
     * 取决于是不是「用户点了就能开始播」——这正是官方方法的判断语义。</p>
     */
    private void updatePlayIcon() {
        if (btnPlay == null || player == null) return;
        boolean showPlay = androidx.media3.common.util.Util.shouldShowPlayButton(player);
        btnPlay.setImageResource(showPlay ? R.drawable.ic_play : R.drawable.ic_pause);
    }

    /**
     * 显示手势反馈浮层。
     *
     * <p><b>为什么必须有</b>：双击暂停、长按 2× 加速、左右滑动 seek、上下滑亮度/音量
     * ——这四类手势此前完全没有视觉反馈。用户不知道操作生效了没有，
     * 长按加速时尤其毫无感知（1× 和 2× 的画面差别要盯几秒才看得出来）。</p>
     *
     * @param iconRes 图标资源；0 表示只显示文字
     * @param text    提示文字（如「2.0× 加速中」「快进 00:30」）
     * @param sticky  true 表示不自动消失（长按加速期间要一直显示，松手才收起）
     */
    private void showGestureHud(int iconRes, String text, boolean sticky) {
        if (gestureHud == null) return;
        // handler 是 final 字段（类初始化时已创建），不需要惰性初始化
        // 先撤掉上一次的自动隐藏，避免它把这次的新内容提前收掉
        if (hudHideRunnable != null) handler.removeCallbacks(hudHideRunnable);

        if (iconRes != 0 && hudIcon != null) {
            hudIcon.setImageResource(iconRes);
            hudIcon.setVisibility(View.VISIBLE);
        } else if (hudIcon != null) {
            hudIcon.setVisibility(View.GONE);
        }
        if (hudText != null) hudText.setText(text);

        if (gestureHud.getVisibility() != View.VISIBLE) {
            gestureHud.setAlpha(0f);
            gestureHud.setVisibility(View.VISIBLE);
            gestureHud.animate().alpha(1f).setDuration(120).start();
        }
        if (!sticky) {
            hudHideRunnable = this::hideGestureHud;
            handler.postDelayed(hudHideRunnable, 700);
        } else {
            // sticky 兜底：ACTION_UP/CANCEL 可能收不到（手指移出边界、
            // 系统手势、来电、多指操作都会吞掉 UP）。
            //
            // ⚠ 这里必须调 endLongPressBoost() 而不是 hideGestureHud()：
            // 旧版兜底只隐藏 HUD，**没有恢复播放速度** → HUD 消失了但
            // 速度永久停在 2.0×，用户只能退出去重进。
            hudHideRunnable = this::endLongPressBoost;
            handler.postDelayed(hudHideRunnable, 15_000L);
        }
    }

    /**
     * 结束「长按加速」，恢复用户选中的倍速。
     *
     * <p><b>为什么必须抽成单一出口</b>：之前只在 {@code ACTION_UP}/{@code ACTION_CANCEL}
     * 里恢复速度，但有三种情况收不到这两个事件：</p>
     * <ul>
     *   <li>手指移出播放器 View 的边界（接收不到后续 MOVE/UP）</li>
     *   <li>长按过程中被系统手势 / 来电 / 多指操作打断</li>
     *   <li>长按后开始横向滑动 seek，手势被 seek 逻辑接管</li>
     * </ul>
     * <p>结果就是 <b>速度永久卡在 2.0×，HUD 也卡在屏幕上</b>——
     * 用户只能退出去重进。</p>
     *
     * <p>现在它被三处调用：ACTION_UP/CANCEL、{@link #onPause}、
     * 以及 {@link #showGestureHud} 的 sticky 兜底。幂等（重复调用无副作用）。</p>
     */
    private void endLongPressBoost() {
        if (!longPressing) return;
        longPressing = false;
        // 保留这条日志：长按卡住是已上报过的 bug，出问题时能直接从
        // logcat 看出「恢复逻辑有没有跑到」。频率极低，不影响性能。
        android.util.Log.i("HYVQ_PLAYER", "endLongPressBoost: 恢复倍速 " + SPEED_LABELS[speedIdx]);
        hideGestureHud();
        try {
            if (player != null) player.setPlaybackSpeed(SPEEDS[speedIdx]);
            if (tvSpeed != null) tvSpeed.setText(SPEED_LABELS[speedIdx]);
        } catch (Throwable ignored) {
        }
    }

    /** 倍速文案：2.0 → "2"，1.25 → "1.25"（去掉多余的 .0） */
    private static String trimSpeed(float sp) {
        if (sp == Math.round(sp)) return String.valueOf((int) sp);
        return String.valueOf(sp);
    }

    /** 收起手势反馈浮层（淡出 180ms） */
    private void hideGestureHud() {
        if (gestureHud == null || gestureHud.getVisibility() != View.VISIBLE) return;
        gestureHud.animate().alpha(0f).setDuration(180)
                .withEndAction(() -> {
                    if (gestureHud != null) gestureHud.setVisibility(View.GONE);
                }).start();
    }

    /**
     * 显示/隐藏控制条。
     *
     * <p><b>新增自动隐藏</b>：以前只能手动点掉，用户看片时控制条一直挡着画面底部。
     * 现在显示后 3 秒自动收起；播放中才自动隐藏——**暂停时不隐藏**，
     * 否则用户暂停后找不到播放键。</p>
     */
    private void toggleControls() {
        controlsVisible = !controlsVisible;
        applyControlsVisible();
        if (controlsVisible) scheduleControlsAutoHide();
        else cancelControlsAutoHide();
    }

    /** 按 controlsVisible 应用到 View，并处理淡入淡出 */
    private void applyControlsVisible() {
        if (controls == null || topBar == null) return;
        if (controlsVisible) {
            controls.setVisibility(View.VISIBLE);
            topBar.setVisibility(View.VISIBLE);
            controls.animate().alpha(1f).setDuration(120).start();
            topBar.animate().alpha(1f).setDuration(120).start();
        } else {
            controls.animate().alpha(0f).setDuration(180)
                    .withEndAction(() -> {
                        if (controls != null && !controlsVisible) controls.setVisibility(View.GONE);
                    }).start();
            topBar.animate().alpha(0f).setDuration(180)
                    .withEndAction(() -> {
                        if (topBar != null && !controlsVisible) topBar.setVisibility(View.GONE);
                    }).start();
        }
    }

    /** 排定 3 秒后自动隐藏（只在「控制条可见 + 正在播放 + 没在拖动进度」时） */
    private void scheduleControlsAutoHide() {
        cancelControlsAutoHide();
        // 用户在设置里关掉了自动隐藏（controlsAutoHideMs <= 0）→ 什么都不排。
        // 这是设置项「是否自动隐藏控制条」的直接落点。
        if (controlsAutoHideMs <= 0) return;
        controlsHideRunnable = () -> {
            if (!controlsVisible) return;
            // 暂停时不自动隐藏：用户暂停就是想操作
            if (player == null || !player.isPlaying()) return;
            // 拖动进度条时不隐藏
            if (dragging) return;
            // 手势 HUD 正在显示时不隐藏（避免同时两个浮层闪）
            if (gestureHud != null && gestureHud.getVisibility() == View.VISIBLE) {
                scheduleControlsAutoHide();   // 稍后重试
                return;
            }
            controlsVisible = false;
            applyControlsVisible();
        };
        handler.postDelayed(controlsHideRunnable, controlsAutoHideMs);
    }

    private void cancelControlsAutoHide() {
        if (controlsHideRunnable != null && handler != null) {
            handler.removeCallbacks(controlsHideRunnable);
            controlsHideRunnable = null;
        }
    }

    /**
     * 显示并定位拖动时间气泡。
     *
     * <p>气泡水平跟随拇指，垂直固定在进度条上方 40dp（高于手指，
     * 避免被指腹遮住）。位置计算走 {@link GestureController#clampBubbleX}
     * 保证不会被屏幕边缘裁掉。</p>
     */
    private void showSeekBubble(SeekBar sb, int progressMs) {
        if (seekBubble == null) return;
        seekBubble.setText(fmt(progressMs));
        seekBubble.setVisibility(View.VISIBLE);

        // 拇指中心相对控制条容器的 X：按 progress/max 比例换算轨道位置
        int max = Math.max(1, sb.getMax());
        float ratio = Math.min(1f, Math.max(0f, progressMs / (float) max));
        float trackW = sb.getWidth();
        float thumbX = ratio * trackW;

        // seekBar 相对于 root 的位置，用于把坐标搬到 root 坐标系
        int[] sbLoc = new int[2];
        int[] rootLoc = new int[2];
        sb.getLocationInWindow(sbLoc);
        View root = findViewById(R.id.player_root);
        root.getLocationInWindow(rootLoc);

        float fingerXInRoot = thumbX + (sbLoc[0] - rootLoc[0]);

        // 先量出气泡宽度（wrap_content，文本变了宽度会变）
        seekBubble.measure(
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        int bubbleW = seekBubble.getMeasuredWidth();
        float margin = dpInt(8);
        float left = com.aliya.hyfilemgr.player.GestureController.clampBubbleX(
                fingerXInRoot, bubbleW, root.getWidth(), margin);

        // 垂直：贴在进度条上方。seekBar 顶边 - 气泡高度 - 8dp 间距
        float sbTopInRoot = sbLoc[1] - rootLoc[1];
        float top = sbTopInRoot - seekBubble.getMeasuredHeight() - dpInt(8);

        seekBubble.setX(left);
        seekBubble.setY(Math.max(dpInt(8), top));
    }

    private void syncProgress() {
        if (!prepared || dragging || player == null) return;
        try {
            int pos = (int) Math.max(0, player.getCurrentPosition());
            seekBar.setProgress(pos);
            tvPos.setText(fmt(pos));
            updatePlayIcon();
            // 缓冲进度：网络源 / HLS 分片时让用户看出「哪里已经缓冲好了」。
            // 之前完全没有 secondaryProgress，seek 到未缓冲区域只会卡住不给提示，
            // 用户以为播放器死了。
            long buf = player.getBufferedPosition();
            if (buf > 0) seekBar.setSecondaryProgress((int) Math.min(buf, Integer.MAX_VALUE));
        } catch (Throwable ignored) {
        }
    }

    /**
     * 手势接入（阶段 2）：用 {@link GestureController} 替换原来 113 行内联实现。
     *
     * <p>这次接入同时对齐了主流播放器的双击分区（左 1/3 后退、中 1/3 暂停、
     * 右 1/3 前进），并补上边缘 16dp 保护区（避免与系统返回手势打架）。</p>
     */
    private void setupGestures(final View root) {
        gestureSink = new GestureSink() {

            // ── 点击类 ──

            @Override public void onSurfaceTap() {
                // 设置项「单击画面切换控制条」：
                // 关闭后单击只在控制条隐藏时把它叫出来，不会反向隐藏——
                // 适合习惯「点一下就出来、等它自己收」的用户。
                if (settings.tapToggle) {
                    toggleControls();
                } else if (!controlsVisible) {
                    controlsVisible = true;
                    applyControlsVisible();
                    scheduleControlsAutoHide();
                }
            }

            @Override public void onDoubleTap(GestureSink.Zone zone) {
                switch (zone) {
                    case LEFT:
                        seekBy(-settings.doubleTapSeekMs);
                        showGestureHud(0, "后退 " + (settings.doubleTapSeekMs / 1000) + " 秒", false);
                        break;
                    case RIGHT:
                        seekBy(settings.doubleTapSeekMs);
                        showGestureHud(0, "前进 " + (settings.doubleTapSeekMs / 1000) + " 秒", false);
                        break;
                    case CENTER:
                    default:
                        togglePlay();
                        // 双击的反馈必须立刻给：暂停/继续的画面变化在暗场景下看不出来
                        boolean playing = player != null && player.isPlaying();
                        showGestureHud(playing ? R.drawable.ic_play : R.drawable.ic_pause,
                                playing ? "播放" : "暂停", false);
                        break;
                }
            }

            @Override public void onLongPressStart() {
                // 长按临时加速到 2×，松手恢复（Kazumi 同款）
                longPressing = true;
                try {
                    float sp = settings.longPressSpeed;
                    if (player != null) player.setPlaybackSpeed(sp);
                    if (tvSpeed != null) tvSpeed.setText(trimSpeed(sp) + "×");
                    // sticky：加速期间一直显示，否则用户看不出现在是几倍
                    showGestureHud(R.drawable.ic_play, trimSpeed(sp) + "× 加速中", true);
                } catch (Throwable ignored) {
                }
            }

            @Override public void onLongPressEnd() {
                endLongPressBoost();
            }

            // ── 滑动类 ──

            @Override public void onSeekPreview(float deltaRatio) {
                if (!prepared || player == null) return;
                // 整屏宽对应的跳转时长由设置决定（默认 2 分钟）
                long delta = (long) (deltaRatio * settings.seekFullWidthMs);
                long target = Math.max(0, Math.min(player.getDuration(),
                        player.getCurrentPosition() + delta));
                seekTargetMs = target;
                tvPos.setText(fmt((int) target) + "  ⟶");
                // 节流：MOVE 每秒几十次，每次都 showGestureHud 会不停
                // removeCallbacks/重排，导致 HUD 永远不消失
                long nowMs = System.currentTimeMillis();
                if (nowMs - lastHudUpdateMs >= 100) {
                    lastHudUpdateMs = nowMs;
                    long diff = target - player.getCurrentPosition();
                    String arrow = diff >= 0 ? "快进 " : "快退 ";
                    showGestureHud(0, arrow + fmt((int) Math.abs(diff)), false);
                }
            }

            @Override public void onSeekCommit(float deltaRatio) {
                if (!prepared || player == null) return;
                if (seekTargetMs >= 0) {
                    try {
                        player.seekTo(seekTargetMs);
                    } catch (Throwable ignored) {
                    }
                    seekTargetMs = -1;
                    hideGestureHud();
                }
            }

            @Override public void onVerticalSwipe(float deltaRatio, boolean leftSide) {
                if (leftSide) adjustBrightness(deltaRatio * 1.2f);
                else adjustVolume(deltaRatio * 1.2f);
            }
        };

        gestureController = new GestureController(this, gestureSink);
        gestureController.attach(root);

        root.setOnTouchListener((v, ev) ->
                gestureController.onTouchEvent(ev, v.getWidth(), v.getHeight()));
    }

    /**
     * 按增量跳转。用于双击快进/快退。
     *
     * @param deltaMs 正数前进、负数后退
     */
    private void seekBy(long deltaMs) {
        if (!prepared || player == null) return;
        try {
            long target = Math.max(0, Math.min(player.getDuration(),
                    player.getCurrentPosition() + deltaMs));
            player.seekTo(target);
        } catch (Throwable ignored) {
        }
    }

    private void adjustBrightness(float delta) {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            float cur = lp.screenBrightness;
            if (cur < 0) cur = 0.5f;              // -1 表示跟随系统
            cur = Math.max(0.01f, Math.min(1f, cur + delta));
            lp.screenBrightness = cur;
            getWindow().setAttributes(lp);
        } catch (Throwable ignored) {
        }
    }

    private void adjustVolume(float delta) {
        try {
            AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am == null) return;
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int next = Math.max(0, Math.min(max, cur + Math.round(delta * max)));
            if (next != cur) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0);
            }
        } catch (Throwable ignored) {
        }
    }

    private int dpInt(int v) {
        return (int) (getResources().getDisplayMetrics().density * v);
    }

    // ══════════════ 弹幕（基础版） ══════════════

    /** 初始化弹幕：仅当有 season_id 时才展示开关并拉取弹幕 */
    private void initDanmaku() {
        danmakuView = findViewById(R.id.danmaku_view);
        btnDanmaku = findViewById(R.id.btn_player_danmaku);
        if (danmakuView == null || btnDanmaku == null) return;
        if (danmakuSeasonId <= 0) return;        // 无 B站 元数据 → 不展示入口

        btnDanmaku.setVisibility(View.VISIBLE);
        // 读用户偏好（主设置可改默认值）
        try {
            danmakuOn = getSharedPreferences("anime_prefs", MODE_PRIVATE)
                    .getBoolean("danmaku_default_on", true);
        } catch (Throwable ignored) {
        }
        if (danmakuOn) {
            btnDanmaku.setText("弹幕·开");
            btnDanmaku.setTextColor(0xFF00E676);
        }
        btnDanmaku.setOnClickListener(v -> {
            danmakuOn = !danmakuOn;
            // 记住用户选择（覆盖默认）
            // 用 apply：这是纯 UI 偏好，丢了无所谓；
            // commit 会在播放线程上与视频解码抢 IO（10-30ms 卡顿）
            getSharedPreferences("anime_prefs", MODE_PRIVATE)
                    .edit().putBoolean("danmaku_default_on", danmakuOn).apply();
            btnDanmaku.setText(danmakuOn ? "弹幕·开" : "弹幕");
            btnDanmaku.setTextColor(danmakuOn
                    ? 0xFF00E676 : android.graphics.Color.WHITE);
            danmakuView.setEnabled(danmakuOn);
            if (danmakuOn && danmakuView.count() == 0) loadDanmaku();
            syncDanmakuTime();
        });

        // 后台预取弹幕（不阻塞起播）
        new Thread(this::loadDanmaku, "danmaku-fetch").start();
    }

    private void loadDanmaku() {
        try {
            java.util.List<com.aliya.hyfilemgr.player.DanmakuView.Danmaku> list =
                    com.aliya.hyfilemgr.anime.BilibiliDanmaku.fetch(danmakuSeasonId, danmakuEpNo);
            final int n = list == null ? 0 : list.size();
            runOnUiThread(() -> {
                if (danmakuView == null) return;
                if (list != null) danmakuView.setDanmaku(list);
                if (n > 0) {
                    danmakuView.setEnabled(danmakuOn);
                    if (btnDanmaku != null && !danmakuOn) {
                        btnDanmaku.setText("弹幕(" + n + ")");
                    }
                } else if (btnDanmaku != null) {
                    btnDanmaku.setText("弹幕·无");
                }
                syncDanmakuTime();
            });
        } catch (Throwable ignored) {
        }
    }

    /** 把播放进度同步给弹幕引擎（每次 ticker / 状态变化都调） */
    private void syncDanmakuTime() {
        if (danmakuView == null || player == null) return;
        try {
            danmakuView.syncTime(player.getCurrentPosition(), player.isPlaying());
        } catch (Throwable ignored) {
        }
    }

    /** 把当前进度回写给观看历史（播放器与动漫模块之间靠 historyKey 解耦） */
    private void saveHistoryProgress() {
        if (watchHistory == null || historyKey == null || player == null) return;
        try {
            long pos = player.getCurrentPosition();
            long dur = player.getDuration();
            long safeDur = dur == androidx.media3.common.C.TIME_UNSET ? 0L : dur;
            watchHistory.updateProgress(historyKey, pos, safeDur);
        } catch (Throwable ignored) {
        }
    }

    // ══════════════ 播放错误：内嵌显示（不用 Toast） ══════════════

    private void showError(String msg, PlaybackException err) {
        if (errorOverlay == null) return;
        errorOverlay.setVisibility(View.VISIBLE);
        if (tvError != null) {
            String code = err == null ? null : err.getErrorCodeName();
            tvError.setText(msg + (code == null || code.isEmpty() ? "" : "\n\n" + code));
        }
    }

    private void hideError() {
        if (errorOverlay != null) errorOverlay.setVisibility(View.GONE);
    }

    /** 把 ExoPlayer 的错误码翻译成用户能懂的话（原始码一并显示在下方） */
    private String friendlyError(String code) {
        if (code == null) return "播放失败。";
        if (code.contains("PARSING_CONTAINER_UNSUPPORTED")) {
            return "服务器返回的内容不是视频流。\n"
                    + "常见原因：源站防盗链（缺 Referer）、直链已过期，\n"
                    + "或该地址其实是个网页。建议换一条线路。";
        }
        if (code.contains("PARSING_MANIFEST_UNSUPPORTED")) {
            return "播放列表格式无法解析（可能是加密或私有格式的 m3u8）。";
        }
        if (code.contains("DECODING")) {
            return "解码失败：该视频的编码格式本机不支持\n（常见于 AV1 或 HEVC 10bit）。";
        }
        if (code.contains("NETWORK") || code.contains("IO")) {
            return "网络读取失败，直链可能已过期。\n建议换线路，或退回动漫页重新解析。";
        }
        if (code.contains("BEHIND_LIVE_WINDOW")) {
            return "直播窗口已过期。";
        }
        return "播放失败，可尝试换线路或重试。";
    }

    // ══════════════ 倍速自选（参考 Kazumi 的面板式选择） ══════════════

    /** 弹出倍速面板，直接选一个值（而不是逐个循环） */
    private void showSpeedPicker() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(UiKit.sectionHeader(this, "播放速度"));

        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(4);
        box.addView(grid);

        final Dialog d = UiKit.glassDialog(this, box);
        for (int i = 0; i < SPEEDS.length; i++) {
            final int fi = i;
            boolean cur = (i == speedIdx);
            TextView t = new TextView(this);
            t.setText(SPEED_LABELS[i]);
            t.setTextSize(13);
            t.setGravity(android.view.Gravity.CENTER);
            t.setPadding(dpInt(10), dpInt(10), dpInt(10), dpInt(10));
            t.setTextColor(cur ? UiKit.color(this,
                    com.google.android.material.R.attr.colorOnPrimary)
                    : UiKit.color(this, com.google.android.material.R.attr.colorOnSurface));
            t.setBackground(UiKit.rounded(this, UiKit.RADIUS_SMALL, UiKit.color(this,
                    cur ? com.google.android.material.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorSurfaceContainerHigh), 0));
            t.setClickable(true);
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f);
            lp.width = 0;
            lp.height = -2;
            lp.setMargins(dpInt(4), dpInt(4), dpInt(4), dpInt(4));
            t.setOnClickListener(v -> {
                speedIdx = fi;
                try {
                    if (player != null) player.setPlaybackSpeed(SPEEDS[fi]);
                    if (tvSpeed != null) tvSpeed.setText(SPEED_LABELS[fi]);
                } catch (Throwable ignored) {
                }
                d.dismiss();
            });
            grid.addView(t, lp);
        }
        d.show();
    }

    // ══════════════ 播放器内选集（参考 Kazumi 的选集网格） ══════════════

    /** 网格卡片式选集：当前集高亮 */
    private void showEpisodePicker() {
        if (!animeMode) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.addView(UiKit.sectionHeader(this, "选集"
                + (displayTitle == null || displayTitle.isEmpty() ? "" : " · " + displayTitle)));

        ScrollView sv = new ScrollView(this);
        android.widget.GridLayout grid = new android.widget.GridLayout(this);
        grid.setColumnCount(4);
        sv.addView(grid);
        box.addView(sv, new LinearLayout.LayoutParams(-1, dpInt(320)));

        final Dialog d = UiKit.glassDialog(this, box);
        for (int i = 0; i < epTitles.length; i++) {
            final int fi = i;
            boolean cur = (i == epIndex);
            String label = epTitles[i];
            if (label == null || label.isEmpty()) label = "第 " + (i + 1) + " 集";

            TextView t = new TextView(this);
            t.setText(label);
            t.setTextSize(13);
            t.setGravity(android.view.Gravity.CENTER);
            t.setMaxLines(2);
            t.setPadding(dpInt(6), dpInt(12), dpInt(6), dpInt(12));
            t.setTextColor(cur ? UiKit.color(this,
                    com.google.android.material.R.attr.colorOnPrimary)
                    : UiKit.color(this, com.google.android.material.R.attr.colorOnSurface));
            t.setBackground(UiKit.rounded(this, UiKit.RADIUS_SMALL, UiKit.color(this,
                    cur ? com.google.android.material.R.attr.colorPrimary
                        : com.google.android.material.R.attr.colorSurfaceContainerHigh), 0));
            t.setClickable(true);
            android.widget.GridLayout.LayoutParams lp = new android.widget.GridLayout.LayoutParams();
            lp.columnSpec = android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f);
            lp.width = 0;
            lp.height = -2;
            lp.setMargins(dpInt(4), dpInt(4), dpInt(4), dpInt(4));
            t.setOnClickListener(v -> {
                d.dismiss();
                if (fi == epIndex) return;
                switchEpisode(fi);
            });
            grid.addView(t, lp);
        }
        d.show();
    }

    /**
     * 切集：用存档的源配置重新解析目标集，拿到新直链**和新请求头**后重启本页。
     *
     * <p>为什么要重启 Activity：每集的 Referer 不同，而 ExoPlayer 的
     * OkHttpDataSource 请求头是在创建时固定的（PlayerCore.create(headers)），
     * 无法在播放中替换。重启一次最可靠，代价是短暂闪一下。</p>
     */
    private void switchEpisode(final int i) {
        if (epUrls == null || i < 0 || i >= epUrls.length) return;
        tvTitle.setText("解析中…");
        showError("正在解析第 " + (i + 1) + " 集…", null);
        errorOverlay.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                com.aliya.hyfilemgr.anime.AnimeSource src =
                        com.aliya.hyfilemgr.anime.AnimeSource.parse(sourceJson);
                if (src == null) throw new java.io.IOException("缺少源配置，无法在播放器内切集");
                com.aliya.hyfilemgr.anime.AnimeSource.Episode ep =
                        new com.aliya.hyfilemgr.anime.AnimeSource.Episode("", epTitles[i], epUrls[i]);
                com.aliya.hyfilemgr.anime.AnimeSource.PlayLink pl =
                        new com.aliya.hyfilemgr.anime.SourceEngine().resolve(src, ep, channelName);
                final com.aliya.hyfilemgr.anime.AnimeSource.PlayLink link = pl;
                runOnUiThread(() -> {
                    android.content.Intent ni = urlIntent(this, link.url, displayTitle, link.headers,
                            epUrls[i], 0L, epTitles, epUrls, i, sourceJson, channelName);
                    ni.addFlags(android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
                    startActivity(ni);
                    finish();
                });
            } catch (Throwable t) {
                final String msg = t.getMessage();
                runOnUiThread(() -> {
                    hideError();
                    tvTitle.setText(baseName(playlist != null && idx < playlist.length
                            ? playlist[idx] : ""));
                    showError("切换失败：" + msg, null);
                });
            }
        }, "anime-switch-ep").start();
    }

    /** 画面比例循环切换：适应 / 拉伸 / 裁剪 */
    private void cycleRatio() {
        ratioIdx = (ratioIdx + 1) % RATIOS.length;
        try {
            if (playerView != null) playerView.setResizeMode(RATIOS[ratioIdx]);
            if (tvRatio != null) tvRatio.setText(RATIO_LABELS[ratioIdx]);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 查找同目录的外挂字幕（对齐 Kazumi 的字幕能力）。
     *
     * <p>匹配规则：与视频同名前缀的字幕文件，例如
     * {@code ep01.mp4} ↔ {@code ep01.srt} / {@code ep01.zh.ass} / {@code ep01.chs.vtt}。</p>
     * <p>只走 ExoPlayer 内建解析：SRT / SSA(ASS) / VTT。ASS 的特效渲染需要 libass，不做。</p>
     */
    private List<androidx.media3.common.MediaItem.SubtitleConfiguration> findSubtitles(
            String mediaPath, boolean isUri) {
        List<androidx.media3.common.MediaItem.SubtitleConfiguration> out = new ArrayList<>();
        if (mediaPath == null || isUri) return out;              // 网络流不找本地字幕
        try {
            File f = new File(mediaPath);
            File dir = f.getParentFile();
            if (dir == null || !dir.isDirectory()) return out;
            String base = f.getName();
            int dot = base.lastIndexOf('.');
            if (dot > 0) base = base.substring(0, dot);

            File[] files = dir.listFiles();
            if (files == null) return out;
            for (File sub : files) {
                String n = sub.getName();
                String lower = n.toLowerCase(java.util.Locale.ROOT);
                if (!lower.startsWith(base.toLowerCase(java.util.Locale.ROOT))) continue;
                String mime = null;
                if (lower.endsWith(".srt")) mime = MimeTypes.APPLICATION_SUBRIP;
                else if (lower.endsWith(".ass") || lower.endsWith(".ssa")) mime = MimeTypes.TEXT_SSA;
                else if (lower.endsWith(".vtt")) mime = MimeTypes.TEXT_VTT;
                if (mime == null) continue;
                try {
                    out.add(new androidx.media3.common.MediaItem.SubtitleConfiguration.Builder(
                            android.net.Uri.fromFile(sub))
                            .setMimeType(mime)
                            .setLanguage(detectLanguage(lower))
                            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                            .setLabel(n)
                            .build());
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 从文件名猜语言（zh/en/ja），猜不出用 und */
    private String detectLanguage(String lowerName) {
        if (lowerName.contains("chs") || lowerName.contains("cht")
                || lowerName.contains("zh") || lowerName.contains("中文")
                || lowerName.contains("简") || lowerName.contains("繁")) return "zh";
        if (lowerName.contains("eng") || lowerName.contains("en.")) return "en";
        if (lowerName.contains("jpn") || lowerName.contains("jp")) return "ja";
        return "und";
    }

    /**
     * 截图当前画面，存到 /sdcard/Pictures/HY_VQ/。
     *
     * <p>用 {@link android.view.PixelCopy} 从 Surface 取帧，该 API 需要
     * <b>API 24</b>。本项目 minSdk 是 <b>23</b>（`aapt2 dump badging` 实测
     * `sdkVersion:'23'`）——此处原注释写「本项目 minSdk 28」，是错的，
     * 正是它让这个越界调用一直没被发现。已加版本守卫。</p>
     *
     * <p>写外部存储依赖清单里的 MANAGE_EXTERNAL_STORAGE。</p>
     */
    private void captureFrame() {
        try {
            if (playerView == null) return;
            // PixelCopy 需 API 24；低版本没有等价的可靠方案
            // （getDrawingCache 对 SurfaceView 无效——Surface 的内容不在
            //  View 的绘制缓存里）。直接提示不支持，不静默失败。
            if (Build.VERSION.SDK_INT < 24) {
                UiKit.toast(this, "系统版本过低（需 Android 7.0+）不支持截图");
                return;
            }
            android.view.View surfaceView = playerView.getVideoSurfaceView();
            if (!(surfaceView instanceof SurfaceView)) {
                UiKit.toast(this, "当前画面不支持截图");
                return;
            }
            final SurfaceView sv = (SurfaceView) surfaceView;
            if (sv.getWidth() <= 0 || sv.getHeight() <= 0) {
                UiKit.toast(this, "画面尚未就绪");
                return;
            }
            final Bitmap bmp = Bitmap.createBitmap(sv.getWidth(), sv.getHeight(), Bitmap.Config.ARGB_8888);
            PixelCopy.request(sv, bmp, result -> {
                if (result != PixelCopy.SUCCESS) {
                    UiKit.toast(this, "截图失败（code " + result + "）");
                    // 失败分支原本直接 return，绕过 finally 的 recycle，
                    // 每失败一次泄漏一张全屏 ARGB_8888（4K 约 33MB）
                    if (!bmp.isRecycled()) bmp.recycle();
                    return;
                }
                try {
                    File dir = new File(Environment.getExternalStorageDirectory(), "Pictures/HY_VQ");
                    if (!dir.exists() && !dir.mkdirs()) {
                        UiKit.toast(this, "无法创建截图目录");
                        if (!bmp.isRecycled()) bmp.recycle();
                        return;
                    }
                    String name = "HYVQ_" + new java.text.SimpleDateFormat("yyyyMMdd_HHmmss",
                            java.util.Locale.CHINA).format(new java.util.Date()) + ".png";
                    File out = new File(dir, name);
                    try (java.io.FileOutputStream fos = new java.io.FileOutputStream(out)) {
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos);
                    }
                    UiKit.toast(this, "已保存：" + name);
                } catch (Throwable t) {
                    UiKit.toast(this, "保存失败：" + t.getMessage());
                } finally {
                    bmp.recycle();
                }
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable t) {
            UiKit.toast(this, "截图异常：" + t.getMessage());
        }
    }

    private String fmt(int ms) {
        if (ms < 0) ms = 0;
        int total = ms / 1000;
        return String.format(java.util.Locale.CHINA, "%02d:%02d", total / 60, total % 60);
    }

    @Override protected void onPause() {
        // 切后台时：收浮层 + 结束长按加速 + 撤自动隐藏计时。
        // 三个都要做——只隐藏 HUD 会让速度停在 2.0×（旧版的真 bug）。
        endLongPressBoost();
        hideGestureHud();
        cancelControlsAutoHide();
        super.onPause();
        try {
            if (player != null && player.isPlaying()) player.pause();
        } catch (Throwable ignored) {
        }
        updatePlayIcon();
        handler.removeCallbacks(ticker);
        saveHistoryProgress();                       // 离开页面即落盘
        historyHandler.removeCallbacks(historyTick);
    }

    @Override protected void onStop() {
        super.onStop();
        // 用 pause 而非 stop：ExoPlayer.stop() 会回到 STATE_IDLE，
        // 必须重新 prepare 才能播，而 onResume 只重启 ticker 不恢复，
        // 结果切后台再回前台从头重播、进度丢失。
        // 真正的释放由 onDestroy 的 release 负责；pause 已足够让出解码器。
        try {
            // 不能加 isPlaying() 守卫：切集时 startActivity → finish() 触发
            // onPause（那里已 pause，isPlaying 变 false），到 onStop 时判断为
            // false 就整块跳过 → pause 从未执行，解码器仍被旧实例持有。
            if (player != null) player.pause();
        } catch (Throwable t) {
            android.util.Log.w("HYMedia", "onStop pause failed", t);
            // pause 失败时不要清 ticker，否则进度条冻结而视频继续播
            return;
        }
        handler.removeCallbacks(ticker);
    }

    @Override protected void onResume() {
        super.onResume();
        if (prepared) handler.post(ticker);
        if (watchHistory != null) historyHandler.postDelayed(historyTick, 5000L);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacks(ticker);
        try {
            if (danmakuView != null) danmakuView.clear();
        } catch (Throwable ignored) {
        }
        saveHistoryProgress();
        historyHandler.removeCallbacks(historyTick);
        try {
            if (playerView != null) playerView.setPlayer(null);
            if (player != null) {
                player.stop();
                player.release();
                player = null;
            }
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }
}
