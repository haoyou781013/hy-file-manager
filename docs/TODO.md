# HY 文件管理 · 待办

> 更新：2026-12-08 · 项目暂停在 1.0.8（vc14），1.0.9 改动未发布。
> 本文件替代会话内的临时清单；完成一项就删一行，新增项补在最前面。

## 一、待发布

- [ ] **发布 1.0.9**（需用户明示）：版本号 15/"1.0.9"，把 `DEVLOG.md`
      顶部段落写进 `versions.json` 的 body，追加 `CHANGELOG.md`，打 tag，
      推 gitee + GitHub（origin master:main）
- 发布前确认：`DEVLOG.md` 的 1.0.9 段落与代码一致（最近一次重写：58d5192）

## 二、功能与观感

- [ ] **目录切换过渡**（容器级动画，**不用 ItemAnimator**）
      自定义 ItemAnimator 在「DiffUtil 整表替换」时稳定触发
      `Called attach on a child which is not detached` 崩溃（两次实测），
      已整体回退为系统 `DefaultItemAnimator`。要更好的观感只能动容器
      （RecyclerView 的 translationX/alpha），且必须：
      原点在 `setData` **之前**设、动画在布局完成后启动、不加缩放
      （缩放回 1 会重新栅格化，观感是「结束才刷新」）
- [ ] **自适应启动图标**（lint `IconLauncherShape` ×5）
      Android 8+ 桌面按圆形/方形裁切，当前图标边角会被切
- [ ] **图标资源清理**（lint `IconDipSize` / `IconDuplicatesConfig` ×2）

## 三、审查遗留（子代理全量审查 50 条，已修批次 1/2/3/4）

- [ ] **审查 5：其余 P2**
      - `ApkIconParser:169` 按 zip 声明长度预分配（可 OOM）→ 加上限
      - `IcoDecoder:105` 目录项长度直接 `new byte[]` → 加上限
      - `FileListAdapter:256` DiffUtil 在主线程 → 大数据集后台算
      - `ThumbLoader:652` 磁盘缓存直接写目标文件 → tmp+rename
      - `ThumbLoader:144` 缓存键不做路径归一（/sdcard 与 /emulated/0 各一份）
      - `MarkdownUtils:165/224` 每行编译正则 + 伪线性扫描 → 长文档卡 UI
      - `FileManagerModule:885` 退出时主线程递归删 300MB ZIP 缓存
      - `FileManagerModule:5010` 相册一次性建几千个 View
      - `MainActivity:97` 冷启动主线程探测外部存储
      - `MediaPlayerActivity:523` 切集起新线程不可取消
      - `FileManagerModule:16341` 搜索/结果回调不校验 detach
      - `StorageStrategy:38` 卷枚举在 API 24–29 是死代码（SD 卡不可达）
      - `FileManagerModule:774` 双窗格初始路径硬编码 `/storage/emulated/0`
      - `ExifInfo:62` `ExifInterface(InputStream)` 不关流（漏 fd）
      - `PathAlias` 零宽别名会逃出 IO 层（分享/设为背景带 U+200B）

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
