# HY 文件管理 · 待办

> 更新：2026-12-28 · 当前版本 1.0.11（vc17）。
> 本文件替代会话内的临时清单；完成一项就删一行，新增项补在最前面。

## 0. 下一版（1.0.12）待办

> 建于 2026-12-28（1.0.11 发布后）。这里的条目按「做不做」与「先后」排序，
> 做完一项就在这里打勾，不直接删（发版时统一清）。

### 0.1 已调研、可直接开工

- [ ] **测试版（beta）更新通道**（方案 A，详细方案见 2026-12-28 调研，未落文档）
      - `UpdateFeed.parse()` 增加 prerelease 过滤：普通用户只看稳定版；
        开了开关才接受 `X.Y.Z-beta.N`
      - `UpdateInfo` 增加 `prerelease` 字段（versions.json 里已有该字段，现在代码完全不读）
      - UI：设置 → 软件更新 加「接收测试版」开关（`PREF_ACCEPT_PRERELEASE`，默认关）
      - beta 版本号规则：`1.0.12-beta.1`，**versionCode 必须单调递增**（否则装了稳定版收不到测试版）
      - Gitee Release 建 beta 时必须传 `prerelease: true`（API 参数是字符串 `"true"`）
      - 参考 HY_VQ 踩过的坑：Gitee releases 列表**不按时间排序**、tag 缺 `v` 前缀、
        `hasPrerelease` 判断不可靠 → 只认 versionCode
- [ ] **Gitee 源不支持 Range 续传（已知限制）**
      - 实测：Gitee release 下载带 `Range: bytes=0-99` 返回 **200 整包**（不是 206）；
        GitHub 源返回 206，续传**只在 GitHub 兜底源生效**
      - 现有代码已防拼坏（`plan()` 见 200 就走覆盖写），但用户走 Gitee 时体验不到续传
      - 可选方向：① 给 Gitee 换下载域名/自托管（成本高）② 在某源返回 200 时
        给进度文案提示「本源不支持续传，已重新下载」③ 暂不处理
- [ ] **GitHub Actions CI 构建**（调研过，尚未建）
      - 当前仓库**无 `.github/` 目录、0 个 workflow**；vovotool 有
        `.github/workflows/build-apk.yml` 可参考
      - 卡点：GitHub Actions 权限 API 返 403（fine-grained token 无 `actions` 权限）
        → 需要能建 workflow 的 token 或网页端手工建
      - 环境：项目用 `gradlew`（LF 行尾正常）、wrapper jar 已入库；
        Gradle 9.5.0 走腾讯镜像（`maven.aliyun` 不可用，HEAD 404）
      - 目标：push tag 时自动跑单测 + `assembleRelease` + 上传产物，免得手动构建

### 0.2 体验待办（原「二、功能与观感」延续）

- [ ] **目录切换过渡**（容器级动画，**不用 ItemAnimator**）—— 详见「二」
- [ ] **相册一次性建几千个 View**（真机验证滚动手感；审查 5 遗留项）—— 详见「三」

### 0.3 技术债（原「四、架构与性能」延续）

- [x] P1-5 token 增量迁移（2026-12-28，`798e4dc`）
- [ ] P1-7 大目录分页 / P2-8 拆分 `FileManagerModule` /
      P2-9 基准脚本 —— 详见「四」

### 0.4 流程约定（已生效，发版时照做）

- [x] issue 回复规范：加「本回复由 AI 辅助生成」一行、少用专业名词、
      下载链接 GitHub 优先 Gitee 备用 → 见 `07-记忆库/54-issue回复规范.md`
- [ ] 下次发版前确认：`versions.json` 条目要带 `sha256` / `size` / `apks`（四 ABI），
      两端 Release 各传 5 个 APK（1.0.11 起的新约定）

## 一、待发布

- [x] **1.0.9 已发布（2026-12-10，vc15）**
      - 版本号 15/1.0.9；DEVLOG 段落即 versions.json body；CHANGELOG 已追加
      - tag v1.0.9 已推 gitee + GitHub
      - gitee Release + `HYFileManager-1.0.9.apk`（实测 200）
      - GitHub Release + `HYFileManager-1.0.9.apk`（assets 已验证）
- [x] **1.0.11 已发布（2026-12-28，vc17）**
      - 版本号 17/1.0.11；versions.json 带 sha256/size/apks（四 ABI）；CHANGELOG/README 已更新；DEVLOG 已清空
      - tag v1.0.11 已推 gitee + GitHub
      - 两端 Release 均上传 5 个包（通用 + 4 ABI）
- [ ] **下一个版本：1.0.12（待定；若纳入大改动则升 1.1.0）**—— 见下方「0. 下一版待办」

## 二、功能与观感

- [x] **issue #7 底部固定导航栏遮挡**（2026-12-28 未发布）——`body` 挂 WindowInsets
      `systemBars()` 监听（上/下/左/右四边），侧边栏面板同步；新增 `ui/InsetPad` + 6 单测。
      修复已包含在 1.0.11 发布
- [ ] **目录切换过渡**（容器级动画，**不用 ItemAnimator**）
      自定义 ItemAnimator 在「DiffUtil 整表替换」时稳定触发
      `Called attach on a child which is not detached` 崩溃（两次实测），
      已整体回退为系统 `DefaultItemAnimator`。要更好的观感只能动容器
      （RecyclerView 的 translationX/alpha），且必须：
      原点在 `setData` **之前**设、动画在布局完成后启动、不加缩放
      （缩放回 1 会重新栅格化，观感是「结束才刷新」）
- [x] **自适应启动图标**（lint `IconLauncherShape` ×5）——mipmap-anydpi-v26 adaptive + drawable/ic_launcher_foreground（inset 18%）
      Android 8+ 桌面按圆形/方形裁切，当前图标边角会被切
- [x] **图标资源清理**（lint `IconDipSize` / `IconDuplicatesConfig` ×2）——各密度 png 修正为 48/72/96/144/192

## 三、审查遗留（子代理全量审查 50 条，已修批次 1/2/3/4）

- [x] **审查 5：其余 P2（已完成 12/15）**
      - [x] ApkIconParser / IcoDecoder 预分配加 cap（防 OOM）
      - [x] ThumbLoader 磁盘缓存 tmp+rename
      - [x] ThumbLoader 缓存键路径归一
      - [x] MarkdownUtils 行内代码正则预编译
      - [x] 退出时 ZIP 缓存清理移后台线程
      - [x] 搜索完成回调校验 detach
      - [x] MediaPlayer 切集预解析改单线程池 + seq 退出
      - [x] StorageStrategy API<30 用 getExternalFilesDirs 反推 SD 卷根
      - [x] 双窗格初始路径用 Environment.getExternalStorageDirectory()
      - [x] ExifInfo 的 ExifInterface(InputStream) 关流
      - [x] 搜索/结果回调 detach 校验
      - [x] FileListAdapter DiffUtil：评估后保持现状（已有 3000 项阈值兜底，
            小列表主线程 O(n) 可接受）
      - [ ] 相册一次性建几千个 View（需真机验证滚动，单独一轮）
      - [x] PathAlias 零宽别名逃出 IO 层——已修：2 处 FileProvider.getUriForFile（renderSystemOpeners/doInstall）改用 PathAlias.real 的真实路径；其余调用点审计为仅 IO 内部使用
      - [x] MainActivity 冷启动外部存储探测——已确认代码中无该方法（MainActivity 295 行，grep 无 ExternalStorage/probe）

## 四、架构与性能

- [x] **P1-5 token 增量迁移**（2026-12-28 完成，`798e4dc`）——字号 207 处、圆角 30 处
      改引 `UiKit.TYPE_*` / `UiKit.RADIUS_*`；顺带修 3 处 `rounded(ctx, dp(N))` 双重换算。
      **剩余：8/5/3/0 四类半径不在标尺上**（未动，待定新档）
- [ ] **P1-7 大目录分页**：先评估收益——RecyclerView 已虚拟化，
      >3000 项已退回 notifyDataSetChanged，实际瓶颈可能不在这一层
- [ ] **P2-8 拆分 `FileManagerModule`（18k 行）**
      建议顺序：设置页构建 → 对话框/菜单 → 文件操作 → 列表交互。
      每拆一块先跑一次 assembleRelease + lint，避免一次性大改
- [ ] **P2-9 基准脚本**：进 1 万文件目录耗时、复制 1GB 速率；
      多设备矩阵需要真机，当前只有 OnePlus PLQ110（Android 16）

## 五、构建与环境（本机约束）

- 构建命令（**2026-12-28 更新：JDK21 + Gradle 9.5.0**；构建在 proot 副本里做）：
  ```bash
  cd /root/proj
  export JAVA_HOME=/opt/jdk21 ANDROID_HOME=/opt/android-sdk \
         GRADLE_USER_HOME=/root/.gradle HY_KEYS_DIR=/root/keys
  /root/.gradle/wrapper/dists/gradle-9.5.0-all/1rsjz3joo2ioxecfvvnmxyd43/gradle-9.5.0/bin/gradle \
    :app:assembleRelease --offline
  ```
  （`./gradlew` 在 proot bash 下报 `Syntax error: "(" unexpected`，直接用上面的 gradle 路径）
- 装机：Shizuku → `cat <工作区真实路径> > /data/local/tmp/x.apk && pm install -r`
- 构建后如出现 `java` 进程 RSS 1.7G 常驻，是 Gradle single-use daemon 残留，
  可 `kill <pid>`（2026-12-08 实测，杀掉后可用内存 +1.85 GB）
- lint：`abortOnError = true`，Error 会阻断构建；当前 0 Error / 60 Warning

## 六、禁止事项（踩过的坑）

- ❌ 用自定义 `RecyclerView.ItemAnimator`（整表替换必崩）
- ❌ 对 RecyclerView 做缩放动画（结束回 1 时重新栅格化，观感是闪烁）
- ❌ 删 `.git` 里的 `.l2s.tmp_*` 文件（那是 git 对象本体，会毁仓库）
- ❌ 用 Gradle 8.7 构建本项目（现 AGP 9.3.1 需 Gradle 9.5.0）
