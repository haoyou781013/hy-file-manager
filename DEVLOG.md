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

（除此之外当前无未发布改动。）
