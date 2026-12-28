# HY 文件管理 · 待办

> 更新：2026-12-28 · 当前版本 1.0.11（vc17）。
> 本文件替代会话内的临时清单；完成一项就删一行，新增项补在最前面。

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
- [ ] 下一个版本（1.1.0）：见下方功能/审查待办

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

- [ ] **P1-5 token 增量迁移**：`ui/Tokens`（间距/圆角/字号/时长）与
      `ui/Motion` 已建好，列表 ItemAnimator 已接入；其余按模块增量替换
      （**不做一次性批量替换**，18k 行回归风险高）
- [ ] **P1-7 大目录分页**：先评估收益——RecyclerView 已虚拟化，
      >3000 项已退回 notifyDataSetChanged，实际瓶颈可能不在这一层
- [ ] **P2-8 拆分 `FileManagerModule`（18k 行）**
      建议顺序：设置页构建 → 对话框/菜单 → 文件操作 → 列表交互。
      每拆一块先跑一次 assembleRelease + lint，避免一次性大改
- [ ] **P2-9 基准脚本**：进 1 万文件目录耗时、复制 1GB 速率；
      多设备矩阵需要真机，当前只有 OnePlus PLQ110（Android 16）

## 五、构建与环境（本机约束）

- 构建命令（**低内存，避免把 AiCode 自己搞死**）：
  ```bash
  cd ~/workspace/HY文件管理
  export JAVA_HOME=/usr/lib/jvm/java-17-openjdk-arm64 ANDROID_HOME=/opt/android-sdk
  /opt/gradle/gradle-8.14/bin/gradle assembleRelease --no-daemon --console=plain \
    --max-workers=1 --no-build-cache \
    -Dorg.gradle.jvmargs="-Xmx1400m -XX:MaxMetaspaceSize=384m" \
    -Dkotlin.compiler.execution.strategy=in-process -Dorg.gradle.parallel=false
  ```
- 装机：Shizuku → `cat <工作区真实路径> > /data/local/tmp/x.apk && pm install -r`
- 构建后如出现 `java` 进程 RSS 1.7G 常驻，是 Gradle single-use daemon 残留，
  可 `kill <pid>`（2026-12-08 实测，杀掉后可用内存 +1.85 GB）
- lint：`abortOnError = true`，Error 会阻断构建；当前 0 Error / 60 Warning

## 六、禁止事项（踩过的坑）

- ❌ 用自定义 `RecyclerView.ItemAnimator`（整表替换必崩）
- ❌ 对 RecyclerView 做缩放动画（结束回 1 时重新栅格化，观感是闪烁）
- ❌ 删 `.git` 里的 `.l2s.tmp_*` 文件（那是 git 对象本体，会毁仓库）
- ❌ 用 Gradle 8.7 构建本项目（AGP 8.9.3 要求 ≥ 8.11.1）
