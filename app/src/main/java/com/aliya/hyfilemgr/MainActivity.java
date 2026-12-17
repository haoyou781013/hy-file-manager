package com.aliya.hyfilemgr;

import android.content.Context;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;

import androidx.appcompat.app.AppCompatActivity;

import com.aliya.hyfilemgr.module.FileManagerModule;

/**
 * HY 文件管理 · 入口 Activity
 *
 * <p>直接托管 HY_VQ 的 FileManagerModule（完整剥离版）：
 * 双窗格、多选、复制粘贴、ZIP 浏览、SAF、root、打开器、编辑器等全部沿用 HY_VQ 实现。</p>
 */
public class MainActivity extends AppCompatActivity {

    private FileManagerModule module;

    /**
     * 系统照片选择器。
     *
     * <p>选背景图必须用它，不能用 {@code ACTION_OPEN_DOCUMENT} 或 {@code ACTION_PICK}：
     * <ul>
     *   <li>{@code ACTION_OPEN_DOCUMENT} 打开的是 DocumentsUI 文件树，不是相册；</li>
     *   <li>{@code ACTION_PICK} 带 CATEGORY_DEFAULT，多个应用能处理时会弹
     *       「打开方式」让用户再选一次，且各 ROM 的图库包名不同，
     *       硬编码包名只能覆盖部分机型。</li>
     * </ul>
     * {@code PickVisualMedia} 是 AndroidX 的跨版本封装：Android 13+ 走系统
     * Photo Picker，低版本自动回退到文档选择器，无需判断包名。
     * 注册必须在 onCreate 之前（成员初始化阶段），否则会抛 IllegalStateException。</p>
     */
    private final androidx.activity.result.ActivityResultLauncher<
            androidx.activity.result.PickVisualMediaRequest> bgPickerLauncher =
            registerForActivityResult(
                    new androidx.activity.result.contract.ActivityResultContracts
                            .PickVisualMedia(), uri -> {
                        if (module != null && uri != null) {
                            module.onPickBackgroundResult(uri);
                        }
                    });

    @Override
    protected void attachBaseContext(Context base) {
        // 读取已保存的 DPI 覆盖，在 Activity 创建前套用到 Context。
        // 必须在此处做：晚于 onCreate 时所有已布局的 View 尺寸不会重算。
        int dpi = base.getSharedPreferences("hyvq_filemgr", MODE_PRIVATE)
                .getInt("ui_dpi", 0);
        com.aliya.hyfilemgr.util.DpiUtils.setOverrideDpi(dpi);
        super.attachBaseContext(com.aliya.hyfilemgr.util.DpiUtils.wrap(base));
    }

    /** 主题偏好：0=默认，1=工业风格 */
    private static final String PREF_THEME = "ui_theme";
    /**
     * 关闭 Material3 主题（兼容模式）。
     *
     * <p>部分旧 ROM / 深度定制系统的 AppCompat + Material3 主题存在资源
     * 解析冲突（Theme.Material3 父链断裂、colorSurfaceContainer* 缺失），
     * 开启 MD3 后会白屏或直接崩溃。这些机型需要退回 AppCompat 主题。</p>
     *
     * <p>默认 false（用 MD3，观感更好）。因为「打不开就进不去设置」，
     * 另有两道保险：① 上次启动若在此崩溃，自动降级一次；
     * ② 支持 adb 命令直接置位（见 README）。</p>
     */
    private static final String PREF_MD3_OFF = "md3_off";
    /** 启动标记：用于检测「开着 MD3 起不来」的情况 */
    private static final String PREF_MD3_BOOT_GUARD = "md3_boot_guard";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        applyTheme();
        // recreate 后静态颜色缓存（UiKit.COLOR_CACHE）必须清：uiMode(强制亮/暗) 切换时
        // 系统 night mask 不变，缓存自愈逻辑不会触发 → 卡片/侧边栏还留着旧主题色。
        com.aliya.hyfilemgr.ui.UiKit.invalidateColorCache();
        super.onCreate(savedInstanceState);

        markBootOk();
        buildUi();
        ThemeTransition.play(this);

        // 上次异常退出提示：崩溃页可能因进程被杀没来得及展示，
        // 或者用户直接杀了崩溃页。这里补一次轻量提示，并提供日志入口。
        maybeShowCrashRecovery();
    }

    /**
     * 上次运行异常退出时，启动后提示用户。
     *
     * <p><b>为什么需要它</b>：{@code CrashHandler} 会拉起 {@code CrashActivity}，
     * 但那条路径不保证走通 —— 进程可能被系统提前杀掉、用户可能直接划掉。
     * 结果是「崩溃日志存在，用户却不知道」，下次遇到同样问题还是没法反馈。</p>
     *
     * <p><b>为什么不用全屏对话框</b>：启动即弹大弹窗对正常使用是打扰。
     * 用 toast + 只在调试模式或用户主动进设置时才引导到详情页。</p>
     */
    private void maybeShowCrashRecovery() {
        try {
            if (!com.aliya.hyfilemgr.crash.CrashHandler.hasPendingCrash(this)) return;
            String logName = com.aliya.hyfilemgr.crash.CrashHandler
                    .pendingCrashLogName(this);

            // 主线程延迟一点，避免和 buildUi 的布局动画抢时间
            new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(() -> {
                try {
                    if (isFinishing() || isDestroyed()) return;
                    String msg = "上次运行时发生异常"
                            + (logName.isEmpty() ? "" : "（" + logName + "）")
                            + "，报告已保存";
                    com.aliya.hyfilemgr.ui.UiKit.toast(this, msg);

                    // 清除标记：提示过就算已知情，避免每次启动都弹。
                    // 报告文件本身保留，用户可在调试模式的崩溃日志页查看。
                    com.aliya.hyfilemgr.crash.CrashHandler.clearPendingCrash(this);
                } catch (Throwable ignored) {
                }
            }, 1200L);
        } catch (Throwable ignored) {
        }
    }

    /**
     * 应用主题。必须在 super.onCreate 之前调用。
     *
     * <p>若上次开启 MD3 时启动失败（boot guard 未被清除），
     * 本次自动降级为兼容主题，避免用户永远进不去。</p>
     */
    private void applyTheme() {
        android.content.SharedPreferences sp =
                getSharedPreferences("hyvq_filemgr", MODE_PRIVATE);

        boolean md3Off = sp.getBoolean(PREF_MD3_OFF, false);
        // 上次启动没走到 markBootOk → 说明 MD3 主题在这台机器上起不来，自动降级
        boolean lastBootFailed = sp.getBoolean(PREF_MD3_BOOT_GUARD, false);
        if (!md3Off && lastBootFailed) {
            md3Off = true;
            sp.edit().putBoolean(PREF_MD3_OFF, true).apply();
        }

        int theme = Math.max(0, Math.min(1, sp.getInt(PREF_THEME, 0)));
        int mode = sp.getInt("ui_mode", 0);

        if (md3Off) {
            if (theme == 1) {
                // 工业风格本来就是深色，兼容模式用 Dark AppCompat 近似
                setTheme(R.style.Theme_HYFileManager_Compat_Dark);
            } else if (mode == 1) {
                setTheme(R.style.Theme_HYFileManager_Compat_Light);
            } else if (mode == 2) {
                setTheme(R.style.Theme_HYFileManager_Compat_Dark);
            } else {
                setTheme(R.style.Theme_HYFileManager_Compat);
            }
            return;
        }

        if (theme == 1) {
            setTheme(R.style.Theme_HYFileManager_Industrial);
        } else if (mode == 1) {
            // Material 3 Expressive（重做主题体系：baseline 紫 + 大圆角 + 弹性动效）
            setTheme(R.style.Theme_HYFileManager_Expressive_Light);
        } else if (mode == 2) {
            setTheme(R.style.Theme_HYFileManager_Expressive_Dark);
        } else {
            setTheme(R.style.Theme_HYFileManager_Expressive);
        }
    }

    /** 启动成功：清掉 boot guard */
    private void markBootOk() {
        getSharedPreferences("hyvq_filemgr", MODE_PRIVATE)
                .edit().putBoolean(PREF_MD3_BOOT_GUARD, false).apply();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        module = new FileManagerModule();
        module.setBgPickerLauncher(() -> bgPickerLauncher.launch(
                new androidx.activity.result.PickVisualMediaRequest.Builder()
                        .setMediaType(androidx.activity.result.contract
                                .ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                        .build()));
        // ⚠️ 必须先 onAttach：它内部调用 restoreState() 读取用户偏好
        // （隐藏文件 / 缩略图 / 排序 / 网格）。此前直接 createMainView 会跳过
        // 恢复流程，导致所有设置写入成功却永远不会被读回，表现为重启后丢失。
        module.onAttach(this, null);
        View v = module.createMainView(LayoutInflater.from(this), root);
        root.addView(v);

        setContentView(root);

        // ── 状态栏透明 + 内容延伸到状态栏后面 ──
        //
        // 目标：背景图铺到状态栏区域，不再有那条与标题栏不同色的横条。
        //
        // 关键点（前几轮踩过的坑，这里写清楚）：
        //   · setStatusBarColor(TRANSPARENT) 只让颜色透明，**内容仍然从状态栏
        //     下方开始**，于是状态栏区域露出的是 window 背景 —— 看着还是纯色。
        //   · 必须同时 setDecorFitsSystemWindows(false)，让根 View 铺满到
        //     状态栏后面；此时内容会被状态栏盖住，需要各页面自己加 inset。
        //   · inset **不能加在 root / rootContainer 上**：那会把背景图一起
        //     推下去，状态栏区域反而露白。要加在 body 和 navOverlay 上
        //     （见 FileManagerModule.createMainView / buildNavOverlay）。
        try {
            android.view.Window win = getWindow();
            // 系统栏颜色设为透明，让底下的背景层透出来
            win.setStatusBarColor(android.graphics.Color.TRANSPARENT);
            win.setNavigationBarColor(android.graphics.Color.TRANSPARENT);
            // API 30+ 用 WindowInsetsController，以下用兼容库
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(win, false);
            // ⚠ 状态栏底色与图标明暗**都交给模块**（见 FileManagerModule.applyStatusBarAlpha）。
            //
            // 这里曾经写过 setAppearanceLightStatusBars(false) 作为「安全初值」，
            // 但本方法在 module.createMainView() **之后**执行 —— 模块已经按用户设置
            // 设好了底色与图标，这段又把图标改回浅色，直接覆盖掉正确结果。
            // 后果（用户反馈「状态栏看不清」）：
            //   用户把 statusBarAlpha 设为 0（透明），模块判定「无背景图 → 按不透明
            //   浅色底 + 深色图标」；但这里强设 lightBars=false，变成白图标压浅底，
            //   时间电量几乎看不见，观感上还像顶栏上方多了一条白带。
            //
            // 只保留 setDecorFitsSystemWindows(false)（内容延伸到状态栏后面），
            // 明暗交由模块在 applyStatusBarAlpha 里按实际底色亮度决定。
        } catch (Throwable ignored) {
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (module != null) module.onResume();
    }

    @Override
    protected void onPause() {
        if (module != null) module.onPause();
        super.onPause();
    }

    /**
     * SAF 授权结果转发（openSafAuthorize 用 REQ_SAF_MOUNT=1005 发起）。
     * 此前无接收点 → 授权结果丢失、takePersistableUriPermission 从未调用。
     */
    @Override
    protected void onActivityResult(int requestCode, int resultCode, android.content.Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        // 背景图选图结果转发给模块（模块持有壁纸落盘与渲染逻辑）
        if (module != null) module.onPickBackgroundResult(requestCode, resultCode, data);
        // 图片查看器回传：删除已确认 / 设为背景已选择
        if (module != null) module.onViewerResult(requestCode, resultCode, data);
        // 相册扫描路径：系统目录选择器结果
        if (module != null) module.onPickGalleryDirResult(requestCode, resultCode, data);
        if (requestCode != 1005 || resultCode != RESULT_OK || data == null) return;
        android.net.Uri treeUri = data.getData();
        if (treeUri == null) return;
        // 只读 provider（只读卷、部分网盘）只会给 READ grant。无条件要 READ|WRITE
        // 会整体抛 SecurityException，连 READ 都保存不下来 —— 重启后挂载直接消失。
        int takeFlags = data.getFlags()
                & (android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
                   | android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        if (takeFlags == 0) takeFlags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION;
        try {
            getContentResolver().takePersistableUriPermission(treeUri, takeFlags);
            if ((takeFlags & android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == 0) {
                android.widget.Toast.makeText(this,
                        "该目录只授予了读取权限（写入会失败）",
                        android.widget.Toast.LENGTH_LONG).show();
            }
        } catch (Throwable t) {
            android.util.Log.w("HYSAF", "takePersistableUriPermission failed", t);
            android.widget.Toast.makeText(this,
                    "目录授权未能持久化，重启后可能需要重新授权",
                    android.widget.Toast.LENGTH_LONG).show();
        }
        com.aliya.hyfilemgr.module.FileManagerModule.onSafGrantedStatic();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode,
                                           String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        // 存储（0x2001）/ 通知（0x2002）：授权后要立刻刷新提示条并重载列表，
        // 否则用户授完权回来列表还是空的
        if (requestCode == 0x2001 || requestCode == 0x2002) {
            if (module != null) module.onPermissionsChanged();
        }
    }

    @Override
    protected void onDestroy() {
        if (module != null) module.onDetach();
        super.onDestroy();
    }
}
