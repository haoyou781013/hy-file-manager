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

## 更新包瘦身：ABI 分包 + sha256 校验 + Range 断点续传

- **改了什么**
  - `app/build.gradle.kts` 加 `splits { abi { ... isUniversalApk = true } }`，
    `include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")`。`assembleRelease` 产出 5 个包：
    universal 7,070,131 B / arm64-v8a 5,110,948 B / armeabi-v7a 4,967,338 B /
    x86 5,151,583 B / x86_64 5,217,700 B。arm64 版比全量包少 1.96 MB（≈ 28%）。
  - 新增 `update/UpdateDownload.java`（纯函数）：`plan(already, httpCode, contentRange)`
    决定「续传 / 从头写」；`parseContentRange()`；`alreadyComplete()`；`sha256Hex()` /
    `sha256Matches()`；`partName()`=`update_<ver>.apk.part` / `finalName()`=`.apk`。
  - `FileManagerModule.downloadOne` 重写：下到 `.apk.part`，已有 part 则带
    `Range: bytes=<已下>-`；只在 206 且 Content-Range 起点一致时追加（200/416/起点不符
    一律从头写）；总大小优先用清单 `size`；下完比对大小 + `sha256`，不符删 part 换源；
    通过后 `renameTo` 成正式名。失败**不删** part（下次继续续传），只删正式名。
  - `UpdateFeed`：`UpdateInfo` 新增 `sha256` / `size` / `apks`（abi → `ApkEntry{url,sha256,size}`）
    / `chosenAbi` / `chosenUrl` / `chosenSha256` / `chosenSize`；新增
    `pickAbi(info, abis)`（按 `Build.SUPPORTED_ABIS` 顺序命中，否则 `universal`）、
    `selectForAbi()`、`releaseAssetName(ver, abi)`（`HYFileManager-<ver>[-<abi>].apk`）；
    `buildDownloadSources()` 改用 `chosenUrl` + 按 ABI 拼 GitHub Release 附件名。
  - `fetchLatestUpdate()` 拉完清单后调 `pickAbi` + `selectForAbi`；下载用 `chosen*`。
  - `clearUpdateApks()` / `updateApkSize()` 过滤条件改为 `startsWith("update_")`，
    把残留的 `.apk.part` 也算进去。
  - `tools/preflight.sh` 签名段改为遍历所有 release APK（以前 `head -1` 只看一个）。
- **为什么**：调研过增量更新（逐条目按内容哈希复用 944/1049 项；dex 字节 diff 匹配率
  36%，全包估约 2.6 MB），收益有限且无 root 拿不到基准 APK、v2 签名要求逐字节一致，
  最终不做；改做三项低成本高收益：分包省 28% 流量、sha256 防下坏/被篡改（旧实现
  只对长度不对内容）、Range 续传让弱网/切网不断头重下（5~7 MB 包从 0 重下很疼）。
- **影响面**：只动更新下载链路 + 构建配置。清单缺 `apks`/`sha256`/`size` 的老格式仍可用
  （`chosen*` 自动回退 `apkUrl`）；旧客户端不认 `apks` 也不受影响（`apkUrl` 仍指全量包）。
  单测 213 → 244（新增 `UpdateDownloadTest` 19 例 + `UpdateFeedTest` 12 例），全过；
  `assembleRelease` 成功，preflight 全过（5 个包 v2 签名均有效）。
- **发布时要同步（本次未做，等发版指令）**：
  - `versions.json` 新条目加 `sha256` / `size` / `apks`（四 ABI 的 url+sha256+size）；
  - 两端 Release 除 `HYFileManager-<ver>.apk` 外再传 4 个分包
    `HYFileManager-<ver>-<abi>.apk`；
  - `docs/STATUS.md`、`README.md` 下载说明一并提分包。

（除上述外当前无未发布改动。）
