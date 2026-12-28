# 开发日志（未发布改动累积）

> 本文件记录**尚未发布**的改动。用户说「发布新版本」时，把这里的内容
> 汇总进 `versions.json`（面向用户）+ `CHANGELOG.md`（面向开发者），
> 然后清空本文件。
>
> 记录规则：每条写「改了什么 / 为什么 / 影响面」，不写调试过程。

---

## 构建工具链统一（AGP 9.3.1 + Gradle 9.5.0）

- **改了什么**：`settings.gradle.kts` 的 AGP 从 8.9.3 → 9.3.1；
  `gradle-wrapper.properties` 的 Gradle 从 8.14 → 9.5.0；
  `gradle.properties` 加 `android.sync.suppressAgpWarnings=UNSUPPORTED_PROJECT_OPTION_USE`
  （消除 `android.aapt2FromMavenOverride` 的实验性警告）。
- **为什么**：与工作区其余 6 个项目（HY-RJ-native / HYGameAssist / HYGen / HYLinux /
  HYWiFiMon / 4K-Zhuiju-native）的 AGP 9.3.1 + Gradle 9.5.0 统一；
  容器侧 `binutils-multiarch` 已装，`strip` 不再报 x86 `.so` 架构不识别。
- **影响面**：构建工具链，不改业务代码。已验证 `assembleDebug` 与 `assembleRelease` 均
  BUILD SUCCESSFUL（release APK 5.5 MB，R8 + lintVital 通过）。
  README 中两处工具链说明已同步更新。

## 修复：底部固定导航栏遮挡（issue #7）

- **改了什么**：
  - `FileManagerModule.createMainView` 给 `body` 挂 `ViewCompat.setOnApplyWindowInsetsListener`，
    用 `WindowInsetsCompat.Type.systemBars()` 的四边（top/bottom/left/right）设置 `body` 内边距
    （基础值不变：左右 8dp / 上 4dp / 下 4dp）；attach 后另用 `getRootWindowInsets` 兜底再算一次。
  - 原 `applyStatusBarInset()`（只加状态栏高度）删除，换成 `applySystemBarInsets()` /
    `applySystemBarInsetsFromWindow()`。
  - 侧边栏：`navOverlay` 只保留顶部状态栏让位（遮罩仍铺满全屏），`navPanel` 内边距加底部/左右 inset，
    避免面板底部「设置」入口与最后几行被系统导航栏盖住。
  - 新增纯函数 `ui/InsetPad`（基础内边距 + inset、负值截 0、幂等比较）与 `InsetPadTest`（6 例）。
- **为什么**：`MainActivity` 调了 `setDecorFitsSystemWindows(false)`，系统不再替内容避让系统栏。
  此前只在 `body` 顶部加过状态栏高度，底部与左右一点没加 —— 屏幕下方有固定导航栏（三键/手势条）时，
  设置页底部最后几项、底部导航栏都会被系统导航栏盖住（issue #7）。
  导航栏 inset 变化（切三键/手势、横屏导航栏挪到侧边）时监听会自动重算，不用重启。
- **影响面**：只改内边距。文件列表 / 设置页 / 相册页 / 侧边栏都在系统栏之上。
  单测 207 → 213（新增 6），全过。

（除上述外当前无未发布改动。）
