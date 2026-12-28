## 1.0.11 — 2026-12-28（vc17）

> **更新包三件事**（ABI 分包 / sha256 校验 / Range 断点续传）+
> 修复底部导航栏遮挡（issue #7），并把构建工具链统一到 AGP 9.3.1 + Gradle 9.5.0。

### 修复：底部导航栏遮挡设置页底部（issue #7）
- **现象**：开启底部导航栏（三键或手势条）时，设置页最后几项与底部导航栏被系统导航栏盖住。
- **原因**：`MainActivity` 调了 `setDecorFitsSystemWindows(false)`（edge-to-edge），系统不再替内容避让系统栏；
  而 `FileManagerModule` 只给 `body` 顶部加过状态栏高度，底部/左右完全没处理。
- **改法**：
  - `createMainView` 给 `body` 挂 `ViewCompat.setOnApplyWindowInsetsListener`，用
    `WindowInsetsCompat.Type.systemBars()` 四边设置内边距（基础值不变：8/4/8/4 dp）；
    attach 后另用 `getRootWindowInsets` 兜底算一次。原 `applyStatusBarInset()` 删除，
    换成 `applySystemBarInsets()` / `applySystemBarInsetsFromWindow()`。
  - 侧边栏：`navOverlay` 只留顶部让位，`navPanel` 内边距加底部/左右 inset。
  - 新增纯函数 `ui/InsetPad`（基础内边距 + inset、负值截 0、幂等比较）+ `InsetPadTest`（6 例）。
- **验证**：单测 207 → 213；导航栏 inset 变化（切三键/手势、横屏）自动重算，无需重启。

### 新增：按 ABI 分包（更新包瘦身）
- `app/build.gradle.kts` 加 `splits { abi { isEnable = true; reset();
  include("armeabi-v7a", "arm64-v8a", "x86", "x86_64"); isUniversalApk = true } }`。
- 产出 5 包：universal 7,070,123 B / arm64-v8a 5,110,948 B / armeabi-v7a 4,967,335 B /
  x86 5,151,577 B / x86_64 5,217,679 B。arm64 版比全量包少 **1.96 MB（≈ 28%）**。
- 保留 universal 两重理由：不在列表里的 ABI 仍可装；`apkUrl` 仍指全量包，
  旧客户端（不认 `apks` 字段）不受影响。

### 新增：下载后 SHA-256 校验 + Range 断点续传
- 新增 `update/UpdateDownload`（纯函数）：`plan(already, httpCode, contentRange)` 定续传/覆盖，
  `parseContentRange()`、`alreadyComplete()`、`sha256Hex()` / `sha256Matches()`，
  `partName()`=`update_<ver>.apk.part` / `finalName()`=`.apk`。
- `downloadOne` 重写：下到 `.apk.part`；已有 part 带 `Range: bytes=<已下>-`；
  仅 206 且 Content-Range 起点一致时追加（200/416/起点不符一律从头写，不拼坏文件）；
  总大小优先用清单 `size`；下完比对大小 + `sha256`，不符删 part 换源；
  失败**不删** part（下次续传），只删正式名。
- `UpdateFeed`：`UpdateInfo` 新增 `sha256` / `size` / `apks`（abi → `ApkEntry{url,sha256,size}`）
  / `chosenAbi` / `chosenUrl` / `chosenSha256` / `chosenSize`；新增 `pickAbi(info, abis)`
  （按 `Build.SUPPORTED_ABIS` 顺序命中，否则 `universal`）、`selectForAbi()`、
  `releaseAssetName(ver, abi)`；`buildDownloadSources()` 改用 `chosenUrl` + 按 ABI 拼
  GitHub Release 附件名。
- `fetchLatestUpdate()` 拉完清单后调 `pickAbi` + `selectForAbi`；下载用 `chosen*`。
- `clearUpdateApks()` / `updateApkSize()` 过滤条件改为 `startsWith("update_")`，把 `.part` 算进去。
- 老清单（无 `apks`/`sha256`/`size`）行为不变。
  **不做增量更新**：调研结论——无 root 拿不到已安装 APK 基准；dex 字节 diff 匹配率 36%，
  全包估约 2.6 MB（37%）；v2 签名要求逐字节一致。

### 构建/门禁
- 工具链：AGP 8.9.3 → **9.3.1**，Gradle 8.14 → **9.5.0**（与工作区其余 6 个项目统一）；
  `gradle.properties` 加 `android.sync.suppressAgpWarnings=UNSUPPORTED_PROJECT_OPTION_USE`。
- `tools/preflight.sh`：自动定位 `ANDROID_HOME`/`JAVA_HOME`（签名校验不再被误跳过）；
  签名段改为遍历所有 release APK（以前 `head -1` 只看一个）。

## 1.0.10 — 2026-12-17（vc16）

> **主题体系重做（Material 3 Expressive）+ Shared Axis Z 过渡**，
> 并修复主题切换后颜色不刷新 / 页面重置、PathAlias 零宽泄漏。

### 新增：Material 3 Expressive 主题体系
- `Theme.HYFileManager.Expressive`（DayNight）+ `.Light` + `.Dark`：M3 baseline 高饱和紫
  `#6750A4`（light 容器 EADDFF / surface FEF7FF；dark primary D0BCFF / surface 141218），
  覆盖 M3 全量 color attrs；`applyTheme()`：默认主题（theme 0）→ Expressive，工业风格（theme 1）保留
- `values/colors.xml` + 新增 `values-night/colors.xml` 的 `exp_*` 色板

### 新增/重做：主题切换过渡（Material Shared Axis Z）
- `ThemeTransition`：旧画面 alpha 1→0 + scale 1→0.92；新界面（content）alpha 0→1 + scale 1.08→1；
  250ms Material standard easing（PathInterpolator 0.4,0,0.2,1）；系统「减少动画」时直接切
- （期间试做过 Flutter AnimatedTheme 式 200ms 线性淡出，已弃用）

### 修复
- **亮暗切换后卡片/侧边栏不刷新（要重启才生效）**：`UiKit.COLOR_CACHE` 静态缓存
  在强制亮/暗（uiMode 1/2，系统 night mask 不变）时不清 → `MainActivity.onCreate` 在
  `applyTheme()` 后强制 `UiKit.invalidateColorCache()`；两处切换点也清
- **切换后回到文件管理页**：`pendingThemePath`（目录）+ `pendingSettingsPage`（设置页/子页标题）
  → `createMainView` 末尾 `navigateTo` 原目录 + `restoreSettingsPage(title)` 重开原设置子页
- **PathAlias 零宽别名逃出 IO 层**：`FileProvider.getUriForFile` 两处（`renderSystemOpeners` / `doInstall`）
  从 `AccessRouter.fileOf(...)`（受限目录为带 U+200B 的别名 File）→ `new File(PathAlias.real(pathOrUri))`
  （零宽不再进入 content:// URI / 外部应用）；其余调用点审计为仅 IO 内部使用
- 确认 MainActivity 已无「冷启动外部存储探测」遗留（TODO 勾销）

### 新增：自适应启动图标
- `mipmap-anydpi-v26/ic_launcher.xml`（background 色 + foreground inset 18% + `monochrome`）；
  移除 manifest `roundIcon`（非圆形 png 被 lint `IconLauncherShape` 报）
- 5 密度 png 尺寸修正 48/72/96/144/192；launcher/fg 去白底（flood-fill 透明）；前景补齐各密度
- lint 图标类清零：IconLauncherShape / IconDipSize / IconDuplicatesConfig / IconMissingDensityFolder / MonochromeLauncherIcon

### 文档
- README 重写（1.0.9 新能力 + 主题体系/图标/构建信息统一）

## 1.0.9 — 2026-12-10（vc15）

> 以**图片查看器、root 目录、搜索体系、APK 信息页**为主线，
> 另有两轮审查（批次 1/2/4/5）修出的数据安全、并发、OOM 与泄漏问题。
> 详细变动见 `DEVLOG.md` 的 1.0.9 段落（即 versions.json 的 body）。

### 新增

- 图片查看器：1:1 放大、分块加载大图、GIF 与拍摄信息
- root 模式列真实目录并可写（/、/data、/storage）
- APK 信息页：签名方案（V1/V2/V3）实际解析、加固识别、已安装信息
- 镜像 / 磁盘 / 设计文件识别（魔数）
- 搜索：遍历全部子目录、零宽别名扫描 Android/data、进度弹窗、
  ⋮「搜索结果」入口、点击定位并绿色高亮
- 设置：搜索扫描子目录、安装方式、下载镜像

### 改进

- 设置页单值修改不再整页重建
- 列表增删动画由系统 DefaultItemAnimator 驱动并按系统动画缩放折算
- DiffUtil 精确通知；排序移后台线程（1 万项不卡首帧）
- 复制显示进度；写入先 `.part` 后改名
- 窄窗（分屏/折叠屏）自动单列
- 图标：APK/EXE/ICO 真实图标、圆角、透明角 PNG、配置文件图标

### 修复

- 数据安全：SAF 空目录误判、压缩漏内容、删除不校验、粘贴链路
- Android 6–10 存储权限链路
- 并发：前台保活按队列、草稿串行、播放器与弹窗释放、解码限流
- 审查批次 5：OOM 上限、漏 fd、半截缓存、主线程重活、外置卷枚举、
  右栏图标（共享 RecycledViewPool 导致的交叉覆盖）等 12 项

## 1.0.8 — 2026-12-03（vc14）

> 本轮以**相册路径重构 + 图标包统一 + 页面转场重做**为主线，另有一轮全量
> 代码审查（7 个子代理 + Lint + Manifest）修出的严重问题。
> 22 个提交，99 文件，+5093 / -1076。测试由 118 个用例增至 196 个。

### 相册扫描路径（`6636bab` + `e8c8415`）

路径管理抽成 `gallery/GalleryPaths`（220 行）并独立成页。原实现散在
`FileManagerModule` 里、与画质设置混在同一页。

修掉一个旧 bug：原逻辑「读到空字符串」就填默认值并落盘，用户删光路径后
下次读取又冒出来 —— 删不掉。现在区分「键不存在」（首次启动）与
「键存在但为空」（用户删光了）。

扫描深度可配 1/2/3 层，迭代式 BFS。分组键从「目录名」改为「相对 rootPath
的路径」：深度 >1 时 `A/Photos` 与 `B/Photos` 会撞键。加 5000 文件上限。

三个添加入口：SAF / 应用内浏览 / 手动输入，统一收口到 `addGalleryPathAndRefresh`。
SAF 结果映射回真实路径时踩了三个坑（审查发现）：

| 问题 | 根因 |
|---|---|
| API 23 上恒失效 | `DocumentsContract.isTreeUri` / `getTreeDocumentId` 都是 API 24+；API 23 落到 `getDocumentId`，它只认 `document/` 段 |
| 含 `%` 的目录名映射错 | `getTreeDocumentId` 返回已解码明文，再 `Uri.decode` 是二次解码 |
| 孤儿持久化授权 | 扫描不用 SAF URI，取了即弃；还让目录额外出现在侧边栏「挂载」里 |

### 压缩包（`64b9fd6` + `f53d407`）

**退出包根回到进入前的位置。** 原实现用 `zip.getParent()`，在搜索结果 /
最近文件 / 收藏 / 嵌套包场景下都跳错（嵌套包会甩到 cacheDir）。
新增 `Pane.zipReturnStack` 记录包的归属链，与 `backStack` 分开 ——
包内目录点击也会压 `backStack`，混用会导致「弹回自己」。

**双「..」修复。** `loadZip` 加了一个正确父条目，`finishReload` 又无条件
加了一个通用的；后者用 `new File("zip:///…").getParent()` 算出
`zip:/storage/emulated/0` 这种非法路径，点进去是空列表。通用父条目现在
只对真实路径与 `content://` 生效。

### 页面转场（`1a727d9` + `5e5a549` + `27fe9fd`）

对齐 AiCode 的 `PageMotion`（Material shared axis X）：

```
位移  容器宽的 25%，两页同向
退场  260ms 滑走 + 90ms 快淡出
入场  260ms 滑入 + 延迟 60ms 再淡入 200ms
曲线  FastOutSlowIn
```

淡出快、淡入延后是避免重叠期混色发糊的关键，也是原实现「只动入场、
出场直接 GONE」缺少的部分。

用 `AnimatorSet` + `ObjectAnimator`：`ViewPropertyAnimator` 一个 View 只有
一个 animator，位移与透明度无法用不同时长/延迟。不乘 `animScale` ——
系统会按「动画时长缩放」自动缩放，再乘是双重缩放。

`settingsEmbedContent` 从 `LinearLayout` 换成 `FrameLayout`：转场期间两页
必须叠放，LinearLayout 会把新页排到下方（整屏窜动）。

### 图标（`f7acdb4`）

59 个图标换成 Material Symbols · Outlined（Apache-2.0）。原状态混着两套：
`ic_folder` / `ic_settings` 是已归档的经典 Material Icons（实心），
`ic_search` 是 Material Symbols（描边）。

官方矢量图需三处适配：去 `tint`（会盖掉运行时 colorFilter）、
`white → #FF000000`、补 XML 声明。规则固化在 `tools/fetch-icons.sh`，
映射表 `tools/icon-map.txt`，约定见 `docs/ICON-PACK.md`。

文档类型按 7 类细分（PDF / Word / Excel / PPT / 文本 / 代码 / 电子书），
映射集中在 `util/DocIcons`，文件列表与编辑器抽屉共用。

### 代码审查修复（`f159be1` + `280ec9b`）

7 个子代理分区审查（God Class / 播放器 / 图片查看器 / 压缩包安全 /
存储访问 / 文件列表 / UI 基建），配合 Lint 与 Manifest 检查，8 条严重问题
修掉 6 条：

| 问题 | 影响 |
|---|---|
| `java.nio.file` 在 API 23–25 抛 `NoClassDefFoundError` | 它是所有 catch 的统一出口 —— 兜底代码自己成了崩溃源 |
| 编辑器草稿写完即被删 | 三处命名不一致（`.new` → 无扩展名 vs `.txt`），改到一半关掉必丢 |
| 加密 zip 的 `ZipFile` 未关闭 | FD 泄漏，反复解压带密码包会耗尽 |
| 磁盘缩略图缓存上限失效 | `diskBytesAcc` 只读不写，「超限」永不成立 |
| 缩略图贴错行 | VH 复用未清 `setTag`，旧请求匹配到新行 |
| `GalleryPaths` 首启空列表落盘 | 首次失败被固化成用户决策 |

主线程阻塞移后台两处（字体预览读整份字体、zip 内视频解压）；
图片查看器销毁时补上回收位图 / 注销回调 / 判 `isDestroyed`；
原图档加 16MP 像素硬闸（`MAX_DECODE_PIXELS` 此前是无引用的死常量）。

`boundQuality` 未按审查建议改成记录实际档位 —— 它参与「是否需要重解」
的判定，记实际值会导致每次翻回都判定不一致而反复重解。

### 其他

- 调试内容统一到「调试工具」页（`daa19ad`），顺带修掉关于页崩溃日志
  入口「调了方法却丢弃返回值」导致页面打不开的问题
- DASH（`.mpd`）播放支持（`29d9df4`）
- 异常分类体系 `diag/FsDiag` + 75 处静默吞异常替换（`3bae415` `aaf2c56`）
- 读写队列分离（`1b7713d`）
- 功能域索引 18 项 + 4 条维护禁忌（`6f00f54`）
- 清理 31 处孤儿 Javadoc（`d805a66`）

### 已知未处理

- **内置 GitHub token**：`FeedbackSender` 硬编码了一枚有 issue 写权限的
  token，混淆只是提高门槛。需先吊销，再改预填链接方案
- **播放器状态机未接线**：`PlayerReducer` / `PlayerUiState` / `PlayerEvent`
  零调用，`PlayerRenderer` 不存在；Activity 仍有 90 个可变字段
- 压缩比防线只剩 4GB / 空闲空间 80% 的字节兜底
- RAR 单条解出无配额
- SAF 递归复制无环检测

## 1.0.7 — 2026-11-22（vc13）

> 本轮以**视频播放器重构**为主线，同时做了全项目 lint 清算
> （问题 236 → 57，Error 21 → 0）与一批老系统兼容性修复。
> 测试由 24 个用例增至 118 个。

### 视频播放器架构重做

分三阶段完成，方案文档见 `docs/PLAYER-REDESIGN-V2.md`。

**阶段 1 · 状态机骨架**（`b080b27`）

新增 `PlayerUiState`（17 字段不可变状态）/ `PlayerEvent`（15 种语义事件）/
`PlayerReducer`（纯函数 `reduce`）。替代原先散落在 Activity 里的 30+ 可变字段。

Reducer 刻意不接 `Context` / `Player` / View，因此可在 JVM 上直接单测。
测试抓到一处不变式缺陷：`locked ⇒ controlsVisible=false` 只在经过
`LockToggled` 事件时成立，外部直接置 `locked=true` 时控制条仍可见。

**阶段 2 · 手势控制器**（`c80401a` + `814e446`）

抽出 `GestureSink`（语义出口）+ `GestureController`（223 行，只识别不执行）。
删除 113 行内联手势与 4 个散落字段。

行为变更：双击分区对齐 YouTube / B站（左 1/3 后退、中 1/3 暂停、右 1/3 前进）；
新增边缘 16dp 保护区让位给系统返回手势。

回调参数传「比例」而非绝对值（`onSeekPreview(deltaRatio)`），
手势层不感知「2 分钟」这类业务参数。

测试抓到浮点边界 bug：
```
600/900 = 0.6666667f,  1f - 1f/3f = 0.6666666f
→ 0.6666667 > 0.6666666 成立 → 2/3 边界点被误判为 RIGHT
```
改用整数比较（`x*3 < width` / `x*3 > width*2`）。

**Media3 最佳实践对齐**（`b75c84e`）

- 播完无法重播：旧实现 `if (isPlaying()) pause(); else play()`，
  而 `STATE_ENDED` 下 `play()` 是 no-op。改用
  `Util.handlePlayPauseButtonAction(player)`。
- 图标状态不准：改用 `Util.shouldShowPlayButton(player)`
  （综合 `playWhenReady` + `playbackState` + `suppressionReason`）。

**一条判断被推翻**：原计划用 `isCommandAvailable(COMMAND_SEEK_TO_NEXT)`
禁用单文件的「下一个」按钮。实施时发现 `step()` 是循环语义
（`n >= length → 0`），单文件点「下一个」会重播自己，按钮本就该可点。
已移除并记录教训：调研时不该把外部经验当通用规律，须先核对本项目语义。

### 进度条重做（`e38a03c`）

量化依据：143 分钟视频 / 900px 轨道 ≈ **每像素 9.5 秒**。

- 三层差异高度：底 3dp / 缓冲 4dp / 已播 6dp
- `paddingHorizontal=0dp`（默认会预留半个 thumb，轨道变短精度再降）
- `layout_height` 固定 40dp（触摸区 = 控件高度；且圆点放大不触发重测量）
- 圆点 `selector`：常态 16dp / 按下 24dp（放大而非变色——变色会被指腹遮住）
- 新增 `seek_bubble` 时间气泡，位置经 `clampBubbleX()` 计算防边缘裁切

### 播放器设置页（`e38a03c` + `a72ddeb` + `c335e22`）

`PlayerSettings`（165 行）+ 设置页 6 项。三处用户反馈的修复：

1. **点击整页重建**：原写法走 `hideSettingsDialog()` + `showInSettingsDialog()`
   （完整建容器 + 淡入）。改为 `rebuildSettingsContent()`，
   只换内容 View 并恢复滚动位置。
2. **说明文字未进卡片**：设置页分组靠 `settingsGroup` 引用，
   `addInfoRow` 会塞进卡片，而 `box.addView(tip)` 绕过了它。
   新增 `tipText()` + `addTipToGroup()`。
3. **开关反复点同一个结果**（快照缺陷）：`boolean now = !cur.autoHide`
   里的 `cur` 是构建时快照，页面不重建就永远是旧值。
   改为 `PlayerSettings.load(ctx)` 现读。同一缺陷共 6 处
   （2 个布尔开关 + 4 个档位循环），全部修正。

### 全部修掉的 lint 问题（236 → 57，Error 21 → 0）

| 类别 | 数量 | 处理 |
|---|---|---|
| `NewApi` | 9（真崩） | 加版本守卫：`isExternalStorageManager`(30)、`DocumentsContract.isTreeUri`(24)×3、`StorageManager.getStorageVolumes`(24)、`PixelCopy`(24)、`canRequestPackageInstalls`(26) |
| `DefaultLocale` | 14 | `toLowerCase` / `format` 统一加 `Locale.ROOT` / `Locale.US` |
| `WrongThread` | 1 | GIF 解码挪出 UI 线程 |
| `DrawAllocation` | 3 | `onDraw` 里 `new Paint` / `new RectF` 改为字段预分配 |
| `InlinedApi` | 4 | `GET_SIGNING_CERTIFICATES`(28)、`ACTION_MANAGE_ALL_FILES_ACCESS`(30)、`MATCH_UNINSTALLED_PACKAGES`(24) 加守卫 |
| `UnusedResources` | 5 | 删除零引用 drawable |
| `UseSwitchCompatOrMaterialCode` | 1 | 平台 `Switch` → `SwitchMaterial` |

**一条错误注释掩盖了 P0**：`MediaPlayerActivity.java:1345` 写着
「本项目 minSdk 28」，但 `aapt2 dump badging` 实测 `sdkVersion:'23'`。
这条错误注释让所有读代码的人以为 API 24+ 调用是安全的，
9 处 `NewApi` 很可能就是这样积累下来的。已改正。

**`CompletableFuture` 其实没被脱糖**：`desugar_jdk_libs-2.1.5.jar` 里
带着该类，但实际产物 `desugar_lib_dex/release/classes1000.dex` 中只有
`ConcurrentHashMap` / `ThreadLocalRandom` / `atomic` 系列，没有
`CompletableFuture`。官方 CHANGELOG 的覆盖清单也未提及它。
已在 `ThumbLoader` 改用 `ConcurrentHashMap<String, List<Waiter>>` 自行实现去重
（双参 `remove` 只摘自己那份；`decode + writeDisk` 完成后才 remove，
避免与下一个 `putIfAbsent` 之间的并发写窗口产生半写文件）。

**lint 配置收紧**：`abortOnError` 从 `false` 改为 `true`、
`checkReleaseBuilds` 改 `true`（Error 已归零）。关闭三类已确认噪音：
`UnsafeOptInUsageError`（media3 `@UnstableApi`，非运行时问题）、
`SetTextI18n` / `HardcodedText`（项目不做 i18n）。

### God Class 局部拆解（`0d186a4`）

`FileManagerModule` 17776 行 / 455 方法。脚本扫出 58 个 `static` 方法，
逐个检查方法体是否引用实例状态，**57 个无依赖**，抽成三个类：

| 新类 | 行数 | 内容 |
|---|---|---|
| `SettingsFormat` | 141 | 时长/倍速/档位/进度/Markdown 格式化 |
| `FileTypes` | 159 | `mimeOf`（104 行查表）/ `guessExt` / `extOf` / `isImageName` |
| `ArchivePaths` | 118 | `splitZipPath` / `normalizeEntryName` / `containsGarbled` 等 |

主类 17776 → 17547（**减 1.3%**）。诚实结论：能抽的纯逻辑已抽完，
剩余约 80% 是 UI 构建代码，紧贴实例状态，真要降体量必须改架构。

价值在于**可测试性**：这些函数以前必须起整个模块，现在一行断言。
新增 45 个用例（`SettingsFormatTest` 26 + `ArchivePathsTest` 19），
其中 `splitZipPath` 的 15 种后缀逐个验证——该函数曾因后缀表漏项
导致点解压时 `StringIndexOutOfBounds` 崩溃。

### 测试

| 测试类 | 用例 |
|---|---|
| `FileNamesTest` | 24 |
| `PlayerReducerTest` | 24 |
| `GestureControllerTest` | 19 |
| `ArchivePathsTest` | 19 |
| `SettingsFormatTest` | 26 |
| `PlayerSettingsTest` | 6 |
| **合计** | **118**（1.0.6 时 24） |

### 其他修复

- 底部控制条重叠：`FrameLayout` 三组 `layout_gravity` 叠放改为
  `LinearLayout` 三段式 + `weight`（空间不足时挤压而非覆盖）
- HUD 对比度：背景 72% → 88% 黑 + 文字加阴影
- 弹幕可读性：先描黑边（`STROKE`，宽度字号 8%）再填本色
- 设置项展开动画：`if (cur.autoHide)` 条件创建改为始终创建 + 高度动画
  （条件创建时切换是瞬间出现，无过渡）
- 文件列表圆角：每行 `setCornerRadius` 改为按位置决定四角
  （首行上圆 / 末行下圆 / 中间直角），网格模式保持每格独立
- 删除死代码 `UiKit.iconRes()`

---

## 1.0.6 — 2026-11-17（vc12，二次发布）

> **本版曾二次发布**：vc11 的 1.0.6 存在「下载完成后闪退」，
> 修复后以 vc12 重建并覆盖 tag / Release。以下最后一节记录该修复。


> 本轮无新功能，是**四轮代码审查**（1 次自查 + 3 视角独立审查 + 5 维度独立审查）
> 与**两次用户反馈**的修复汇总。共修掉 4 个崩溃隐患、5 个丢数据路径、
> 7 处数据错乱，并做了性能与无障碍清算。审查报告见 `docs/reviews/`。

### 修复：`.tbz/.tbz2/.txz/.tzst` 压缩包打开即崩

**现象**：点开这些格式的压缩包 → 点「解压」时崩溃（`StringIndexOutOfBoundsException`）。

**根因**：`splitZipPath`（切分 `zip://` 虚拟路径）的后缀表只列到 `.tgz`，
漏了这 4 个；而解压侧 `ArchiveExtractor.canExtract` 与侧边栏「压缩包」分类
都支持它们 → 用户能看到、能点开。切分失败后回退到首个 `/`，
整个 `zip://…/x.tbz` 被当成包路径 → 下游 `substring` 越界。

更深层原因：**同一份后缀知识散在三个地方各自维护**（详见下条）。

### 重构：压缩包后缀表三份 → 一份

原先有三处等价但形式不同的清单，互相独立维护：

| 位置 | 形式 | 用途 |
|---|---|---|
| `ArchiveExtractor.canExtract` | switch | 判能否解压 |
| `ARCHIVE_NAME_SUFFIXES` | 带点数组 | 剥后缀做输出目录名 |
| `splitZipPath` | 内联 if 链 | 切分虚拟路径 |

第 3 份漏了 4 个后缀 → 上面那个崩溃。现统一到 `ArchiveExtractor`：
`EXTRACTABLE_EXTS`（16 项）+ `NAME_SUFFIXES`（20 项，长后缀在前）。

### 修复：Android 6/7 上进入任何目录都崩

**根因**：`minSdk = 23`，但 `AccessRouter.toEntry` 对每个条目调
`java.nio.file.Files.isSymbolicLink` —— 那是 **API 26** 才有的类。
同文件的 `isSymlink()` 早已有 `SDK_INT >= 26` 判断，这两处漏了。

**改动**：`toEntry` 全面改用 `android.system.Os.lstat`（API 21+），
一次拿到 `st_mode/st_size/st_mtime`，用 `st_mode & S_IFMT` 判 DIR/LINK/FILE。
失败时退回纯 `java.io.File` 的 `fallback`（零 nio 依赖）。
顺带把每个条目 4 次 syscall 降到 1 次。

### 修复：未启用 desugaring 却用 API 24/33 库

代码用了 `Supplier`/`Consumer`（24）、`computeIfAbsent`/`removeIf`（24）、
`String.repeat`（33），而 `lint.abortOnError=false` 把 NewApi 检查掩盖了。
启用 `coreLibraryDesugaring`（`desugar_jdk_libs:2.1.5`），
`String.repeat` 改用自有的 `repeatSpaces`。

### 修复：SAF 复制失败被当成功 → 删源丢数据

`copyFileToSaf` 里 `listFiles()` 返回 null（无读权限/目录已删/SELinux 拦截）
时静默跳过循环，`ok` 保持 true → 目标只建成空目录却报成功。
而 `moveInto` 第③步是「copyInto 成功 → deleteDocument(源)」
→ **源目录连同内容被删，界面报「成功」**。
改为「读不到」显式返回失败并清理已建目标目录。
同类问题在 `copySafToSaf`（`listChildren` 失败与真空目录都返回空 list）
—— 新增 `listChildrenOrNull()` 区分两者。

### 修复：编辑器保存非原子 + dirty 竞态

- **非原子写**：`new FileOutputStream(tab.file)` 原地截断，写一半被杀/掉电
  → 原文件变半截或 0 字节。改为写 `xxx.hysave.tmp` → `getFD().sync()` →
  `renameTo`（原子）；rename 失败降级为「备份原文件 + 复制 + 失败回滚」。
- **dirty 竞态**：保存大文件期间用户继续输入（TextWatcher 置 dirty=true），
  worker 完成后**无条件** `tab.dirty = false` → 关闭标签判 `!dirty` 直接移除，
  **新输入静默丢弃**。改为比对保存前快照，期间有改动则保持 dirty。

### 修复：`FileOps.deleteRecursive` / `deleteDirQuiet` 不判符号链接

`f.isDirectory()` 对「指向目录的 symlink」返回 true，旧实现递归进去**真删目标内容**。
调用链：跨分区移动删源、移入回收站删源、从回收站恢复删临时。
模块内 `deleteTree` 与 `ArchiveExtractor.deleteTreeQuietly` 都判了，唯独这两处漏。
现均改为委托 `deleteTree`（显式栈 + `isSymlink`，顺带修掉深目录栈溢出）。

### 修复：下拉刷新等于没刷

**现象**：外部改写了文件，下拉刷新看不到新大小。

**根因**：刷新回调只清了压缩包缓存，没清目录快照 `dirCache`；
`reload` 发现指纹（mtime + 子项数）没变 → 直接读旧快照。
**实测复现**：文件 2 字节 → 改写为 49 字节，目录 mtime 与子项数均未变。

### 修复：切换目录不回到顶部

两层原因叠加：
1. `p.entries` 是同一个 List 实例（`clear()` + `addAll()`），
   `notifyDataSetChanged()` 后 RecyclerView 保留旧锚点；
2. 旧的滚动位置记忆机制**从未真正执行**——门控在 `restoreScrollOnLoad` 上，
   而唯一该置 true 的 `markReturnToForeground()` 全项目零调用。

现为：三个切目录入口（`navigateTo`/`navBack`/`navForward`）显式滚到顶部；
排序、写操作后刷新、下拉刷新都保留当前位置。
整套 `scrollStateByDir` / `restoreScrollOnLoad` / `SCROLL_STATE_MAX` 已删除。

### 修复：7 处数据错乱

- **属性框两个占位符互相顶掉**：项目数与大小两个后台线程都用
  `tv.getText().replace("计算中…", x)`，先回来的会把另一个也替掉
- **`uniqueName()` 未回写 `existing`**：同批粘贴同名文件拿到同一个名字
  → provider 后写覆盖前写，用户少一个文件
- **`ZipCache.extract` 无锁无临时文件**：并发时读到半截文件，
  且半截文件满足 `length()>0` 被长期复用
- **回收站清理留孤儿 `.trashmeta`**：下次同名条目复用旧 meta → 恢复到错误路径
- **解压到已存在目录会清空整棵树**（GBK 重解路径的 `deleteTreeQuietly`）
- **`isImageName` 只认 6 种扩展名**：HEIC/HEIF/SVG/TIFF/RAW 照片在背景图
  浏览器里完全不显示
- **`.xapk` 解压目录名不一致**：两份后缀表只有一份有它

### 修复：两个既有线程 bug

`runTask` 的两处 `UiKit.alert` 在后台线程执行，而 `alert` 创建 View/Dialog
必须主线程。一处在提交失败分支，一处在任务执行体的 `catch`。

### 性能

- **目录枚举下沉后台**：`reload()` 缓存未命中时原在主线程 `listFiles` +
  再枚举一次数子项，万级目录 100~500ms。现枚举与计数在 `HyDirLoad` 线程，
  配 `Pane.loadSeq` 序号守卫 + 路径校验防竞态
- **缓存命中不再 `listFiles`**：只比 mtime
- **排序 26 万字符串 → 1 万**：`FileEntry.lowerName()` 惰性缓存，
  比较器不再内部 `toLowerCase`
- **`UiKit.color` 加 `SparseIntArray` 缓存**：每行 4~8 次属性解析 → 命中即返回。
  失效用「显式 `invalidateColorCache()` + `uiMode` 兜底」双保险
- **`formatSize`/`formatDate` 加 LruCache**（各 512 条），
  `yearOf()` 改 `ThreadLocal<Calendar>`
- **`trimDisk` 加 30 秒节流**：原每写一张缩略图就全盘扫一次（5000 张时每张 5000 次 stat）
- **拖动框选精确刷新**：去掉 `if (changed || true)`，改
  `PAYLOAD_SELECTION` + 轻量 `bindSelection()`，只刷变化区间
- **任务队列加界 16**：原 `newSingleThreadExecutor()` 是无界队列
- **冷启动回收站清扫移后台 + 24h 节流**
- **`savePrefInt`/`savePrefBool` 走后台**（原 25 处主线程 `commit`）
- **图片查看器高清上限收紧**：判据 4× 屏幕 → 2×，新增 16MP 总像素硬闸

### 内存上限

| 对象 | 原状态 | 现 |
|---|---|---|
| `dirCache` | 无界 | LRU 24 |
| `backStack`/`fwdStack` | 无界 | 50 |
| `appIconCache` | 无界 | 64 + 插入序淘汰 |
| `cardStyleMap` | `IdentityHashMap` 强引用 View | `WeakHashMap` |
| 缩略图黑帧 Bitmap | 泄漏（不 recycle） | 已回收 |

### 无障碍与设计系统

- **字号 14 种 → 6 种（213 处）**：原标尺含 12/13/14 三个 1sp 相邻档，
  实测 11/12/13 三档占 63%，读者分不出层级。新标尺档差 ≥2sp
- **圆角标尺重定**：`RADIUS_*` 原外部引用 0 次（纯摆设），
  实际散写 12 种。新标尺 `6/10/14/16/24/999`
- **触摸目标补 48dp**：音乐控制 34→48、同步按钮 40→48、
  编辑器标签 30→44 + 关闭键补 `minWidth/minHeight`
- **3 处对比度不达标**：失败原因红字 2.78:1、编辑器浅色强调 2.65:1、
  标签激活态 ≈2.3:1（标准 4.5:1），全部按明暗动态修正。
  新增 `UiKit.isDarkTheme()` / `relativeLuminance()` / `contrastRatio()`
- **`contentDescription` 6 → 11 处**：补底栏 4 个按钮与编辑器标签关闭键
- **同步按钮圆圈偏大**：`GradientDrawable` 画在含 padding 的完整边界上，
  改用 `InsetDrawable` 让椭圆只占中间 40dp

### 代码卫生

- **扩展名集合 10 套 → 1 套**（`util/Exts`）
- **`fmtStorageSize` 并入 `AccessUtil.formatStorageSize`**（20011 个值验证零差异）
- **抽出 `util/FileNames`（6 个纯函数）**
- **建立单元测试底座**（项目此前零测试）：`FileNamesTest` 24 用例，
  `gradle testReleaseUnitTest` 全通过
- 删死代码：`fixGbkName`、`PREFIX_CAT`、`catCache`、`findBySuffix`、
  `buildBookmarkSection`、`itemMenuGridRow`
- 移除 5 处调试 `Log.d` + `proguard` 剥 `Log.d`/`Log.v`（保留 `Log.w`/`Log.e`）
- Manifest 4 处缩进统一

---

### 二次发布修复：下载完成后闪退（vc12）

用户反馈修复：1.0.6 引入的下载更新崩溃 + 闪退后需重下。

#### 修复：下载完成后闪退（`CalledFromWrongThreadException`）

**现象**：点「下载并安装」，更新包下载**完成的那一刻**闪退。
重新进入后发现又要重新下载。

**崩溃栈**（logcat 实录）：

```
FATAL EXCEPTION: HyUpdateDownload
android.view.ViewRootImpl$CalledFromWrongThreadException:
  Only the original thread that created a view hierarchy can touch its views.
  Expected: main  Calling: HyUpdateDownload
    at ViewRootImpl.checkThread
    at View.requestLayout
    at WorldDown.paytorch.preview.ViewExtImpl.hookRequestLayout
```

**根因**：`downloadAndInstall` 的下载线程里写着一行裸的 UI 调用：

```java
if (net != null && net[0] > 0) {
    ok = true;
    cancelBtn.setVisibility(View.GONE);   // ← 在 HyUpdateDownload 线程
    handler.post(() -> { ... });
```

`setVisibility` 内部触发 `requestLayout()`，它必须在创建 View 的线程（主线程）执行。
同方法里其他 UI 操作都正确包了 `handler.post`，唯独这一行漏了 ——
而且是**下载成功才走**的分支，所以测下载失败场景测不出来。

**改动**：把它并入后面已有的 `handler.post` 块（顺带少一次跨线程调度）。

**同类排查**：用脚本扫描全项目所有 `new Thread` 的 lambda 体
（剔除 `handler.post` / `runOnUiThread` 块后）检查是否还有裸 UI 调用
—— 结果**只有这一处**，已全部修复。

#### 改进：断点复用，闪退/退出后不必重下

1.0.6 及之前，下载包存在 `cacheDir/update_<ver>.apk`，但没有任何复用逻辑：
只要没装成（权限未给、崩溃、用户退出），下次点更新都从头下载。

现在下载前先检查：

1. 文件存在 → 用 `getPackageArchiveInfo` 校验三条：
   - 能解析（ZIP 结构完整、AndroidManifest 可读）
   - 包名与本 App 一致
   - `versionName` 与目标版本一致
2. 校验通过 → 直接调 `doInstall`，提示「已下载过 vX，直接安装」
3. 校验失败 → 删掉重下（半截 APK 交给系统安装器只会得到
   「解析包时出现问题」这种无信息量的报错）

不做签名校验：本 App 自签名、更新源固定，且 `apksigner` 逻辑要引额外依赖；
真正安装时系统会拦签名不符的包。

**影响面**：`FileManagerModule.downloadAndInstall`、新增 `isCompleteApk`。

---

---


## 1.0.5 — 2026-11-14

### 修复：音频文件点开即崩溃

**现象**：点任何音频 → 立即闪退。NPE 堆栈落在
`Player.addListener` 上，调用方是 `showAudioPlayerDialog`。

**根因**：`showAudioPlayerDialog` 里写着 `final ExoPlayer p = null;`
然后紧接着 `p.addListener(...)`。周边逻辑（状态监听、切歌、进度、
循环列表、错误处理、按钮绑定）全都写好了，唯独「创建播放器」这一步
留成桩代码没替换。

**改动**：
- 改用 `PlayerCore.create(ctx)` 真正创建（全项目唯一 ExoPlayer 出口，
  自带 audio focus 管理与耳机拔出自动暂停）
- 切歌前释放旧实例（`stop()` + `release()`），
  否则每切一首多占一个 codec，连听几十首会卡
- 弹窗入口补 `PlayerCore.init(ctx)`——音频弹窗不经过 MediaPlayerActivity，
  `zip://` 虚拟路径解出需要 cacheDir

**影响面**：`FileManagerModule.showAudioPlayerDialog`。

### 加固：reloadAll 双层异常隔离

`reloadAll` 是「点击 → 刷新」链路的公共出口，任一窗格 NPE 会崩掉整个 App。
改为外层 try-catch + 逐窗格独立 try-catch，单个窗格失败只记 `HyReload` 日志。

### 新增：文件列表下拉刷新

`buildPane` 返回值从 `RecyclerView` 改为外包的 `SwipeRefreshLayout`。

- 触发距离 **96dp**（默认 64dp 偏灵敏，轻微下拉就出转圈；
  96dp ≈ 1.5 个列表行高，需要明确的下拉意图）
- `setOnChildScrollUpCallback` 显式接管「只有滚到顶部才允许下拉」，
  否则往下滑列表会误触刷新
- 双窗格各有独立刷新容器，只刷新本窗格
- 压缩包内刷新先清 `archiveItemsCache`，否则读到旧目录树
- 刷新后 400ms 收起转圈（`reload` 是同步 `listFiles`，无完成回调）
- 新增 `Pane.swipeRefresh` 字段

**新依赖**：`androidx.swiperefreshlayout:swiperefreshlayout:1.1.0`。

### 变更：压缩包内图片改为按需解出 + 退出即清

**① 点击哪张解哪张**

`ViewPager2` 的 `offscreenPageLimit` 最小为 1（设 0 也会当 1），
而 `onBindViewHolder` 在页面被预创建时就调 `bind()` 解码 ——
这是「看一张解三张」的根源。

改法：`onBindViewHolder` 只 `setPendingPath()` 记路径不解码；
真正解码由 `onPageSelected`（用户翻到该页）与首屏初始化触发 `ensureLoaded()`。

**② 退出销毁本次缓存（不管是否还在预览界面）**

此前只在 `maybePurgeArchiveCache`（离开 `zip://` 路径时）清。
用户「从压缩包看图 → 退出查看器 → 退出文件管理器」这条路径上，
缓存会一直留到「离开压缩包」那一刻。

新增 `ImageViewerActivity.onDestroy()`：从 `gallery` 的 `zip://` 路径
提取涉及的包逐个 `purgeArchive`。只清本次用到的包，不影响别的压缩包。

**③「解出中」toast 改弹窗**

新增 `showLoadingDialog(message)`：不确定进度条 + 文案，不可取消
（解出中取消会留半截缓存文件，支持中断超出本次范围）。

三处替换：解到对侧（`HyVqZipToOther`）、加密条目解密解出（`HyVqZipEnc`）、
打开压缩包内条目（`HyVqZipEntry`）。完成后统一 `dismissQuiet(loading)`
（未 show / 已 dismiss / Activity 已销毁都不抛）。

### 修复：状态栏看不清 + 顶栏上方白带

用户两个反馈，各一个根因：

**① 状态栏看不清**

`MainActivity` 在 `module.createMainView()` **之后**执行一段
`setAppearanceLightStatusBars(false)`，把模块刚按用户设置算好的图标明暗
覆盖回浅色。用户 `statusBarAlpha=0`（透明）时，模块判定「无背景图 →
不透明浅色底 + 深色图标」，紧接着被改成浅色图标 → 白图标压浅底。

修法：删掉那段覆盖，明暗全权交给模块。

**② 顶栏上方白带**

与 ① 同源：模块原逻辑「`statusBarAlpha < 30` 就切浅色图标」，
但没考虑**没有背景图**时 alpha=0 意味着「不画底色、透出浅色主题背景」，
而非「透出照片」。

修法：
- 无背景图时按不透明处理（`effectiveAlpha = 100`）
- 图标明暗改由**最终底色的实际亮度**决定（WCAG 整数近似），
  不再靠「有没有背景图」猜 —— 背景图也可能是一张纯浅色图片
- 保留「底色确实透明时用浅色图标」的保守分支

### 修复：弹窗模糊背景白带

这条白带查了三轮，每轮根因不同，三个修复叠加才彻底解决：

**① 模糊图整体下移一个状态栏高**

只加 `FLAG_LAYOUT_IN_SCREEN` 不够——窗口矩形从 y=0 算，
但内容区仍被系统 inset（高度 = 屏高 - 状态栏 - 导航栏），
配 `setGravity(CENTER)` 会垂直居中。
必须 `setDecorFitsSystemWindows(window, false)` 让内容区铺满整个窗口矩形。

**② `BitmapDrawable + Gravity.FILL` 不等于拉伸**

FILL 在宽高比与窗口不一致时按「填满」规整（等价 `CENTER_CROP`），
横向先填满、纵向超出部分居中裁掉 —— 实测顶部被切约 100px，
表现为顶栏只露下半截。改为自定义 Drawable 顶部对齐等比填充。

**③ `decor.draw()` 拿不到状态栏像素**

`decor.draw()` 只画 View 树自己，状态栏是系统在另一层画的，
decor 那里透明。透明区模糊后仍透明，被 `liftBrightness` 提亮 →
成品白带（实测 224px）。

改用 `PixelCopy` 抓窗口真实合成像素。**关键坑**：PixelCopy 回调若绑
主线程 Handler，而调用方又在主线程 `await` 阻塞 —— 主线程永远空闲不下来
执行回调，必然超时。必须绑独立 `HandlerThread`。80ms 超时回退 `decor.draw`。

另：`liftBrightness` 支持负值（压暗）。浅色主题下截图近白，
再提亮会与弹窗面板糊成一片；改为按底色平均亮度自适应
（暗底 +0.18 提亮，亮底 -0.08 压暗）。

### 修复：共享顶栏降高

54dp → 46dp，路径点击区撑满、字号 12 → 13sp。

### 修复：ZIP 相关一批

- 压缩包内目录层级错误，并列显示「测试A」「测试A/测试B」
- 压缩包内图片可滑动切换 + 列表显示缩略图
- 压缩包内视频播放器显示「1/2」（窗格虚拟路径 + 当前临时文件两项）
- 视频缩略图黑帧：取 10% 时长 + `isAllBlack` 检测
- 缓存名碰撞
- 新增 `archive/ZipCache.java` 统一管理解出缓存，
  退出压缩包 / 退出应用即销毁

### 其它

- README 版本号此前停留在 1.0.3，本次补到 1.0.5

## 1.0.4 — 2026-11-12

### 新增：图片查看器底部功能栏

打开图片后，点击画面唤出顶栏与底部功能栏（再点隐藏，无超时）。底部栏三个操作：

- **分享**：调系统分享面板，任意应用可接收
- **删除**：确认后按主界面设置移入回收站（可恢复）或直接删除，列表自动刷新
- **设为背景**：一键把当前图片设为 App 全局背景或文件列表页背景

### 新增：左右滑动切换同目录图片

在文件列表里打开图片后，直接**左右滑动即可查看同目录的其它图片**，不用返回列表再点：

- 底栏显示「01/32」两位计数，一眼看出看到第几张、一共几张
- 滑动到底自动回绕
- 切换图片有淡入淡出过渡，不刺眼
- 删除、设为背景等操作跟随当前显示的图片
- 图片放大拖动时滑动仍是拖图，快速甩动才切换

### 新增：图片高清模式

查看大图时**长按图片**切换高清模式（再长按关闭）：

- 普通模式：按屏幕尺寸采样，加载快、省内存
- 高清模式：接近原图分辨率 + 真彩色，放大看细节、渐变、文字不发虚
- 信息位会标注「· 高清」

### 新增：相册浏览页

侧边栏 → 工具 → **图片查看器**：按扫描路径浏览相册图片。

- 路径标签行可切换目录，也可点「＋」添加
- 目录分组网格：缩略图 3 列正方形，本层图片一组、子目录一组
- 点任意图进入查看器，左右滑切换同目录图片
- GIF 图片右下角带「GIF」标记，点开后在查看器里直接播放动图
- 设置 → 工具 → 图片查看器：管理扫描路径（点路径删除、快捷添加常用路径）
- 默认扫描：DCIM、Camera、Pictures、Screenshots、Download（存在才显示）

### 新增：EXE / DLL / ICO 真实图标显示

以前这些文件在列表里统一显示一个通用图标，现在能直接看到程序自己的图标：

- **.exe / .dll**：读出 Windows 程序内嵌的图标并显示（兼容 32/64 位、多尺寸、PNG 压缩图标）
- **.ico**：直接解析图标文件（之前虽然归为图片但实际无法显示）
- 加壳或损坏的文件自动回退到通用图标，不会报错

### 界面变化

- 进入时白底 + 功能栏展开，点击画面切换黑底沉浸（带渐变过渡）
- 功能栏常驻，不再自动隐藏

### 修复

- **打开图片闪退**：部分机型上点开图片会直接崩溃（主题样式不兼容）
- **更新页发布日期显示空白**：部分版本的说明缺少发布日期时，「检查更新」会显示"发布日期："（冒号后面空），现在显示"未知"
- **弹窗文字看不清**：删除确认、设为背景选择框在深色背景下黑字黑底，现在改为浅色文字
- **查看器进入时的显示错位**：打开图片时背景与功能栏状态不一致，现在进入即为白底 + 功能栏展开

---

## 1.0.3 — 2026-11-10


### 新增：存储管理页

设置 → 基础设置 → 存储管理。

- **存储总览**：已用 / 总量 / 百分比 / 可用，配一条进度条
- **应用占用明细**，每项独立显示大小并可单独清理：

| 项 | 清理策略 |
|---|---|
| 缩略图缓存 | 直接清 |
| ZIP 浏览缓存 | 直接清 |
| 更新包缓存 | 直接清 |
| 编辑器草稿 | 二次确认 |
| 背景图 | 二次确认，只清当前未使用的旧图 |
| 回收站 | 二次确认 |
| 应用私有数据合计 | 只读 |

- **一键清理**：只清三项缓存，草稿 / 背景图 / 回收站不受影响
- 统计跑后台线程（`FileOps.dirSize` 递归遍历，回收站上万文件时主线程会卡）

新增 `fmtStorageSize()`：统计失败显示 `—` 而非 `-`，并补 TB 档。
其余刻度与 `formatSize` 一致，避免同一屏两种单位口径。

### 新增：Android/data 访问（零宽字符路径别名）

Android 11+ 把 `/sdcard/Android/{data,obb,media}` 交给 FUSE 做**路径字符串**拦截，
即使有 `MANAGE_EXTERNAL_STORAGE`，`listFiles()` 对这些目录仍返回 null。
但目录真实权限是 `drwxrws--x`（有 x 位），inode 权限从未收紧 ——
在 `Android` 与 `data` 之间插入 U+200B 后，FUSE 匹配不上而 VFS 能解析到同一 inode。

本机 Android 16 实测：列目录 / 读 / 写 / 删 **全部通过**。

- 新增 `access/PathAlias.java`：`io()` / `real()` / `isGuarded()`，幂等
- `AccessRouter.list()` 失败后换别名重试；条目 path 用**真实父路径**拼回
- `AccessRouter.fileOf(FileEntry)` / `fileOf(String)` 作为唯一 IO 入口
- `FileOps` 的 copy / move / delete / mkdir / createFile / rename 全部先转别名
- `FileManagerModule` 里 24 处 `new File(e.path)` / `new File(pathOrUri)` 改走 `fileOf`

**零宽字符绝不泄漏到 UI**：`FileEntry.path` 始终是真实路径。

**风险**：这是利用未修复的系统行为，不是官方支持能力。
`PathAlias.java` 顶部有完整注释说明。Google 一旦修复即失效，回退到「无权限」空列表。

### 新增：状态栏透明 + 可调不透明度

- `setDecorFitsSystemWindows(false)` + `setStatusBarColor(TRANSPARENT)`，背景图铺到状态栏后面
- `body` 与 `navOverlay` **各自**加状态栏 inset（`root` / `rootContainer` / `bgImageView` 不加，
  否则背景图会被一起推下去，状态栏区域反而露白）
- 新增 `PREF_STATUS_BAR_ALPHA` + 「状态栏不透明度」滑块（0 = 透明，100 = 实色）
- 图标明暗按 alpha 决定：alpha < 30 强制浅色图标（透明底是照片，偏暗）
- 图标控制权从 `MainActivity` 移交给模块，避免两处打架

**踩坑记录**：`createMainView` 阶段 DecorView 还没 attach，
`getRootWindowInsets()` 返回 null → 回退 `status_bar_height` 资源值。
ColorOS 上该值是 119px 而真实值 141px，差 22px 就是「顶栏与状态栏有一点重叠」。
修法：`body.addOnAttachStateChangeListener` 里 attach 后重算一次，再 `post` 一帧确认。

### 新增：包名文件夹应用图标角标

`Android/data`、`obb`、`media` 的直接子目录若名字像包名，
文件夹图标右下角叠该应用图标。仅视觉标记，不改变点击行为。
设置 → 文件管理 可关闭，默认开。

- 图标**必须缓存**：`onBindViewHolder` 滚动时整屏重绑，包名解析走
  `PackageManager` IPC，几十行就是几十次跨进程调用，直接掉帧
- 查不到（未安装 / 不可见）静默跳过，不报错不重试
- manifest 加 `QUERY_ALL_PACKAGES`，否则系统应用图标拿不到

### 修复：底部功能栏遮挡

`BOTTOM_NAV_RESERVE` 固定 62dp 不够：`opBar`（多选栏，内容撑高约 100dp）
与 `bottomNav`（固定 48dp + 8 边距）共用同一个值，多选时必然遮住最后几行。

改为 `updateListBottomReserve()` 量当前可见栏的 `getHeight()`，
三处触发（启动 / 多选切换 / 栏可见性变化），`post` 一帧等布局完成。

### 修复：.apk 点击被当成压缩包

`.apk` 本质是 zip，`isZip()` 对它返回 true，点击先命中压缩包分支直接进内部浏览，
用户看到的 是 zip 目录树而不是安装界面。

- 新增 `isInstallerExt()`：apk / aab / xapk / apks / apkm / zipx
- 点击分发里排在压缩包分支**之前**
- apk / xapk → `installApkByName`（含 APK 信息预检）
- aab / apks / apkm / zipx → 打开方式弹窗（系统安装器不认）

### 新增：设置页分组卡片布局

设置主页改为三张分组卡：**基础设置** / **工具** / **软件**。
每个标题下面是选项列表，行间用 1px 分割线隔开，
不再是「标题一张卡 + 每行一张卡」。

实现要点（踩过两个坑）：

- `settingsGroup` 记录当前分组卡，`sectionHeaderInCard()` **无条件**建卡。
  原先加了「有背景图才分组」的条件，而本机没有背景图，逻辑整个静默失效
- `addSettingsRow` / `addInfoRow` / `addSliderRow` **三处必须同步改**，
  只改其中一两个会出现「分组卡有了但行还在卡外」
- `addGroupDivider()` 不能因 `childCount <= 1` 提前 return ——
  标题是第 0 个孩子，提前 return 会让标题与首行之间少一条线
- `showInSettingsDialog()` 前后置空 `settingsGroup`，
  否则关于页这类「先加行后加标题」的页面会继承上一页的分组

### 修复

- **存储管理页「内部存储」只剩标题**：容量数字 / 百分比 / 进度条
  直接 `box.addView` 落在分组卡外面，设了背景图后白字压白墙。
  改用 `addToSettingsGroup()` 统一塞进卡片
- **关于页正文「有背景图才套卡」**：无背景图时裸放，
  卡片不透明度滑块对它有作用 / 没作用，行为漂移。
  改为无条件套卡
- **设完背景图不立即落盘**：只在 `onDetach` 落盘，
  设完马上被后台杀掉时文件名就丢。补 `persistState()`

### 移除

- 删除成功的 toast（「已移入回收站 N 项」/「已彻底删除 N 项」）。
  删除是高频操作，列表条目立即消失本身就是反馈。**失败仍然弹**

---

## 1.0.2 — 2026-11-07

主题系统重构 + 一批状态/持久性缺陷修复。

### 新增：主题设置（原「个性化」）
- **全局背景层**：`ImageView` 铺满 `rootContainer` index 0，上层页面半透明叠着。
  逐页设背景会在切页时跳一下，一层铺满则完全稳定。
- **三档滑块**：
  - 背景不透明度 0-100%（改 `ImageView.alpha`，不重渲染）
  - 背景模糊度 0-25（先 1/4 缩小 → box blur → 放大，快一个数量级）
  - 卡片不透明度 0-100%
- **选图双入口**：系统照片选择器 + 自建文件列表（单列，只显示目录与图片）
- **解码采样**：先读边界算 `inSampleSize` 再解码。4000×3000 全尺寸在堆里 48MB。
- **解码与模糊移出主线程**：`HyBgDecode` 线程 + `bgLoadSeq` 序号丢弃过期结果。

### 新增：文件管理主题
文件列表页独立于全局主题：
- 独立背景图（`fmbg_` 前缀，不覆盖全局 `bg_`）
- 独立背景不透明度/模糊度、文件行卡片不透明度、列表密度
- 取值器 `fmActiveXxx()`：开关关闭时自动回落全局值，调用点不判开关
- 选图分流：`pickForFmTheme` 标志决定落点

### 卡片化
| 元素 | 改动 |
|---|---|
| 共享顶栏 | `topBarSurface()`，alpha 跟 `cardAlpha` 同步 |
| 文件列表行 | `FileListAdapter.rowAlpha`，`makeBg` 按它压 alpha |
| 滑块行 | `wrap` 原先无背景，改 `cardSurface` + `CARD_TAG_KEY` |
| `buildSimpleRow` / `addPickerRow` | 静态 `bg_ripple_round` → `cardSurface` |
| `sectionHeader` | 套 `cardSurface`；无背景图时仍返回裸标题 |
| 关于页标题/正文 | 套 `cardSurface` |
| 更新页版本卡 | 硬编码色 → `cardSurface(10)` |

**标题与内容分层**：标题用 `colorSurfaceContainerHigh` + 圆角 8dp，
内容用 `Low` + 10dp。递归重刷读 `CARD_TAG_HDR_KEY` 保留标题色。

**套卡片后压平 padding**：`UiKit.sectionHeader` 自带 `上 12 / 下 6`，
套进卡片后变上 14 / 下 8，文字偏下。卡片内归零，由卡片给对称 10dp。

### 修复
- **侧边栏崩溃**：`ClassCastException: ImageView cannot be cast to ViewGroup`。
  背景层插 index 0 后，「第一个非 navOverlay 的子 View」成了 ImageView。
  两处（打开 + 关闭路径）都加 `instanceof ViewGroup`。
  关闭路径原来被 `try-catch` 吞掉，症状是「模糊清不掉」。
- **六个滑块不落盘**：只改内存字段，没调 `savePrefInt`，重启丢失。
- **文件管理页状态不同步**：「隐藏文件」「缩略图」只改变量 + toast，
  不重建 UI，状态文字与圆点是构建时写死的。
- **抽屉展开项无容器**：`trashHeader` 用静态 `bg_ripple_round`，
  展开区无视觉归属。标题行卡片化 + 展开区左侧缩进 12dp。
- **相册选图打开文件树**：`ACTION_OPEN_DOCUMENT` 是 DocumentsUI。
  改用 `ACTION_PICK_IMAGES` + `setPackage("com.android.photopicker")`，
  回退 `PickVisualMedia`，再回退自建列表。
- **设置返回层级**：`handleBackPressed` 一刀切 `setContentMode(FILES)`，
  任意子页按返回都跳回文件列表。改为子页 → 主页 → 文件列表。

### 移除
- 文件列表三点菜单的「缩略图」（已移至设置 → 文件管理）
- 文件列表三点菜单的「切换到网格视图」

### 已知限制
- 网格视图入口已移除，`gridMode` 的持久化与渲染逻辑仍保留（旧设置不会崩，
  但无法再切换）。
- 卡片透明度与侧边栏不透明度只作用于设置页/文件列表，弹窗需重进才生效。

---

# 更新日志（开发者版）

> 本文件是**技术记录**，给开发和排查用，保留实现细节。
> 用户在 App「设置 → 软件更新」里看到的是 `versions.json` 的 `body` 字段 ——
> 那份按**普通用户视角**写：只讲能感知到的变化，不出现类名、API 名和技术术语。
>
> 发版时两处都要更新：
> - `versions.json` → 面向用户的通俗说明
> - `CHANGELOG.md` → 面向开发者的完整技术记录

---

## 1.0.1 — 2026-11-05

22 个提交。以「修数据丢失」和「重做导航手感」两条线为主。

### 数据安全（12 项）

| # | 问题 | 后果 |
|---|---|---|
| 1 | `copyRecursive` 遇 `listFiles()==null` 静默跳过 | 剪切时源被删、目标缺块、报成功 |
| 2 | 粘贴前 SAF 列举失败 | 静默覆盖目标同名文件 |
| 3 | **回收站失败降级为物理删除** | 勾了「移入回收站」→ 实际永久删除 |
| 4 | 回收站半截文件无 `.trashmeta` | 恢复得到残缺数据 |
| 5 | `deleteTree` 跟随符号链接 | `ln -s . loop` → StackOverflow，溢出前已删上层文件 |
| 6 | Guard 压缩比防线是死代码 | `compressedBytes` 与 `total` 同源，比值恒 ≈1 |
| 7 | RAR 分支完全绕过 Guard | 条目数/单文件/总量三条全失效 |
| 8 | 「放弃修改」后草稿复活 | 用户永远丢不掉一次放弃 |
| 9 | 0 字节草稿被跳过 | 「把文件清空」这个修改永久丢失 |
| 10 | 草稿写入非原子 | 崩溃时 meta 与文件错位，旧草稿套到错标签 |
| 11 | 无 `onPause` 落盘 | 编辑中按 Home 被 OOM 杀掉，草稿一次都不写 |
| 12 | 多选删除失败不报具体原因 | 用户不知道哪个文件失败、为什么 |

修法要点：
- `copyRecursive` 改为抛 IOException；三个调用方全部核实安全
- 回收站失败**绝不降级**，报错并保留原文件；copy 异常时先 `deleteTree(dest)`
- `isSymlink()` 显式判断（API26+ 用 `Files.isSymbolicLink`），栈递归改显式栈
- `checkZipRatio4j()` 用 `zip4j` 的 `FileHeader.getCompressedSize/getUncompressedSize`
- RAR 包一层计数 `OutputStream` 过 `guard.addBytes`
- `finishEditor(boolean discardDrafts)` + `clearEditorDrafts()`
- 草稿写 `.new` → 全部成功 → rename → 清本批外；`renameTo` 失败保留 `.new`
- 新增 `FileManagerModule.onPause()`，IO 在后台线程

### 崩溃 / 卡顿（5 项）

- `runningTasks` 静态 int 无同步 → 计数可负 → 前台服务永不停止。改 `AtomicInteger`
- `archiveItemsCache` 无上限 → 改 `LinkedHashMap(accessOrder=true)` LRU，上限 8
- 缩略图缓存 32 位 `hashCode()` → 出生悖论下串图。改 SHA-256 前 128 位
- ReDoS：`replaceCurrent`/`replaceAll` 无检查。新增 `safeCompile()`
- 撤销栈只限条数 200 → 2MB 文件约 800MB 堆。改条数 + 32M 字符双上限

### 软件更新（5 项）

- 新增「软件更新」「关于」两页
- 四源优先级：Gitee → jsdelivr → gh-proxy → GitHub 原始
- 取 `versionCode` **最大**项（不取数组首个），与版本条数解耦
- 启动时自动检查（延迟 3s、失败静默、同版本只提示一次）
- 下载 APK 到 cacheDir 并调起安装；先查 `canRequestPackageInstalls()`
- `stripMarkdown()`：弹窗不再显示 `##` / `**`

**1.0.1 重发补丁**（首版发布后用户实测发现）：
- 权限弹窗按钮用 `((View)v.getParent()).getTag()` 取 Dialog，但从未 setTag
  → 取到 null → `dismissWithAnim(null)` 无效 →「取消」点不动，
    「去开启」跳设置后弹窗不关，回来仍盖在最上层
- 改为弹窗持有自身引用 `pkgInstallDialog`；「去开启」先 dismiss 再跳
- 新增 `pendingInstallInfo` + `onResume → resumePendingInstall()`：
  授权返回后延迟 400ms 自动续上下载；未授权则清待办并提示

### 导航（8 项）

- 顶栏图标三态：文件页/设置主页=☰，设置子页=←
- `currentSettingsPage` 作为层级真相源，`showInSettingsDialog(title, ...)` 统一写入
- **删掉 5 处页内返回行 + `buildSettingsBackRow` 方法**（净减 1240 行含格式化）
- 侧边栏「本地」目录项：先 `setContentMode(FILES)` 再跳
- 侧边栏「文件管理」：直接回文件列表，**不动路径与焦点**
- 文件 ↔ 设置切换加 180ms 位移+淡入
- 翻目录整体交叉淡化（与逐项 stagger 分离）
- 删除 FTP/HTTP（619 行死代码）

### UI

- 底部功能栏固定 48dp；列表底部 padding 62dp + `clipToPadding=false`
- 同步键重做成单个 40×40 圆形交换图标，带焦点方向判断
- 列表密度 SeekBar → 左右布局 + 锚定小弹窗（右对齐 + 1px 边框）
- 卡片圆角 14 → 10 → 6dp
- `toolIcon` 36 → 48dp，同步箭头 32×16 → 40×32

### 权限

- 补 `INTERNET`（1.0.0 的更新检查因此全部失败）
- 删 `ACCESS_NETWORK_STATE`（FTP 删后零使用）
- `REQUEST_INSTALL_PACKAGES` 保留（现在真的需要）

### 文档

- `versions.json` 面向用户；`CHANGELOG.md` 面向开发者；`DEVLOG.md` 累积未发布
- `docs/` 终端与终末地残留按准则 5 标注失效而非删除

### 未实测

- 回收站跨分区失败路径
- RAR 炸弹拦截（无样本）
- 符号链接环删除
- 按 Home 后强杀恢复草稿
- 下载并安装完整链路
- 启动自动检查（当前已最新，不会弹）

---

## 1.0.0 — 2026-11-04

首个正式版。

### 新增
- 软件更新（设置页）：读取 `versions.json` 取 `versionCode` 最大项，与发布顺序/版本条数解耦；GitHub 优先、Gitee 回落
- 关于页：版本信息、仓库地址、开发说明
- 压缩包内部浏览扩展到 7z / rar / tar 家族
- 长任务前台服务（dataSync），切后台不再被杀
- 系统返回键接管：多选 → 侧边栏 → 设置页 → 压缩包内逐级 → 历史栈 → 退出
- RecyclerView 三项优化：固定尺寸、视图缓存 10、双窗格共享回收池
- 错误提示改可关闭弹框（47 处失败类 Toast）

### 数据安全
- 修复 `copyRecursive` 遇无权限子目录静默跳过 → 剪切时源被删、目标缺块、报成功
- 修复粘贴前 SAF 列举失败 → 静默覆盖目标同名文件
- 修复多选删除失败不报告具体原因
- 修复剪切时 SAF 源删除失败被静默（源留两处）
- 修复回收站路径多插一层、目录结构被拍平、恢复路径靠反推

### 功能修复
- 修复加密包解密链路完全断裂（加密压的 7z 本 App 打不开）
- 修复压缩炸弹防护三处失效（7z 绕过 guard / 单流无 guard / 压缩比死代码）
- 修复归档预览四处缺陷（扩展名白名单 / 7z 时间戳 / tar 的 `./` 前缀 / 子目录双斜杠）
- 修复「解到对侧」整包解压 → 定点提取
- 「打开方式」对文件夹禁用

### 崩溃/卡顿
- 修复正则 ReDoS（`(.*a){20}$` 28 字符 25 秒，主线程）
- 修复属性面板主线程枚举目录
- 修复 `childCount` 全量读内存（十万项目录 OOM）
- 修复 `reload` 一次扫三遍 `listFiles`
- 修复对话框高度无上限导致按钮不可达
- 修复 PopupWindow 泄漏（切主题残留）
- 修复折叠面板需要点两次
- 修复菜单禁用项反而有动效（ripple 与 setClickable 无关）
- 修复 `commons-codec` 未声明导致所有 tar 家族压缩运行期 NoClassDefFoundError

### 移除
- 终端功能
- 终末地主题

---

## 0.2.0-beta.3 — 2026-10-31

第三轮八代理全量审查后的修复（26 项）。详见 `versions.json`。

## 0.2.0-beta.2 — 2026-10-30

第二轮八代理全量审查后的修复，含 8 条回归修复。详见 `versions.json`。

## 0.2.0-beta.1 — 2026-10-30

第一轮八代理全量审查后的修复。详见 `versions.json`。

## 0.1.0-dev — 2026-10-25

初始开发版。详见 `versions.json`。
