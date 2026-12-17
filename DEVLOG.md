# 开发日志（未发布改动累积）

> 本文件记录**尚未发布**的改动。用户说「发布新版本」时，把这里的内容
> 汇总进 `versions.json`（面向用户）+ `CHANGELOG.md`（面向开发者），
> 然后清空本文件。
>
> 记录规则：每条写「改了什么 / 为什么 / 影响面」，不写调试过程。

---

## 待发布（对比 1.0.9，vc15 → 下一版）

### 修复：PathAlias 零宽别名逃出 IO 层

- **改了什么**：`FileProvider.getUriForFile` 两处（`FileManagerModule.renderSystemOpeners`
  的「系统打开方式」列表、`doInstall` 的安装 APK）从 `AccessRouter.fileOf(pathOrUri)`
  改为 `new File(PathAlias.real(pathOrUri))`（真实路径）。
- **为什么**：受限目录（`Android/data` / `obb` / `media`）的 `fileOf` 返回的是插了
  U+200B 的别名 File；把它交给 FileProvider，生成的 `content://` URI 会带上零宽字符
  （泄漏到系统/第三方应用，且可能被 FileProvider 拒绝）。
- **影响面**：受限目录中文件的「系统打开方式」与 APK 安装两处；
  已审计其余 `PathAlias.io` / `AccessRouter.fileOf` 调用点，均为 IO 内部使用（安全）。

### 新增：自适应启动图标（Android 8+）

- **改了什么**：
  - `mipmap-anydpi-v26/ic_launcher.xml`：background `@color/ic_launcher_background`（白）+
    foreground `@drawable/ic_launcher_foreground`（inset 18%）+ `<monochrome>`（Android 13 主题图标）
  - 移除 manifest `android:roundIcon`（非圆形 png 会被 lint `IconLauncherShape` 报）
  - 5 个密度 mipmap png 尺寸修正为 48/72/96/144/192
  - launcher/fg png 去白底（flood-fill 透明轮廓）；foreground 补齐各密度
- **为什么**：旧图标是满方形白底 png，桌面裁切后边缘空白；补齐自适应图标后
  系统按圆/方等形状自动遮罩，Android 13 支持单色主题图标。
- **影响面**：仅桌面图标显示；lint 图标类告警清零（`IconLauncherShape` /
  `IconDipSize` / `IconDuplicatesConfig` / `IconMissingDensityFolder` / `MonochromeLauncherIcon` 全 0）。

### 文档

- README 重写：补 1.0.9 起的新能力（root 真实目录/可写、搜索、APK 信息页、
  镜像/磁盘/设计文件识别、图片 1:1 + 分块加载）；构建信息统一
  （Gradle 8.14 / AGP 8.9.3 / compileSdk 36 / min 23 / target 34）。
- `docs/TODO.md`：勾销「PathAlias 零宽逃出 IO 层」「MainActivity 冷启动外部存储探测
  （已确认代码中无该遗留）」「自适应启动图标」「图标资源清理」。
