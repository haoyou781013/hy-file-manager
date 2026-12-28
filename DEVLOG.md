# 开发日志（未发布改动累积）

> 本文件记录**尚未发布**的改动。用户说「发布新版本」时，把这里的内容
> 汇总进 `versions.json`（面向用户）+ `CHANGELOG.md`（面向开发者），
> 然后清空本文件。
>
> 记录规则：每条写「改了什么 / 为什么 / 影响面」，不写调试过程。

---

## 设计 token 迁移（间距/圆角/字号）

- **改了什么**
  - 按 `UiKit.TYPE_*` / `UiKit.RADIUS_*` 既有标尺，把全项目 **207 处** `setTextSize(TypedValue.COMPLEX_UNIT_SP, N)`
    和 **30 处** `UiKit.rounded(ctx, N, ...)` 的硬编码数值换成常量引用。
  - 字号映射：11→TYPE_MICRO、13→TYPE_BODY、15→TYPE_BODY_LARGE、17→TYPE_TITLE、
    20→TYPE_HEADLINE、26→TYPE_DISPLAY；12→TYPE_BODY、14→TYPE_BODY_LARGE、16→TYPE_TITLE
    （与 UiKit 注释里已定的收敛表一致）。
  - 圆角：6→RADIUS_XS、10→RADIUS_SMALL、14→RADIUS_MEDIUM、16→RADIUS_LARGE、999→RADIUS_PILL。
  - 涉及 6 个文件：FileManagerModule（181 字号 + 24 半径）、UiKit、FileListAdapter、
    FontPreviewActivity、CrashActivity、MediaPlayerActivity。
  - **顺带修掉 3 处 double-dp**：`UiKit.rounded(ctx, dp(14), ...)` / `dp(6)` / `dp(10)`
    ——`rounded()` 内部已做 dp 换算，外面再包一层 dp() 会被换算两次（3x 屏上圆角偏大 3 倍，
    `cardSurface` 的注释里早写过这个坑，只是这 3 处漏了）。改成常量后自动修正。
- **没改什么（重要）**：
  - 8dp / 5dp / 3dp / 0 四类半径**仍在标尺外**（标尺里没有对应档），保持原值不动，
    没替用户选“最接近的档位”（会悄悄变外观）。要收敛需先定新档。
- **影响面**：纯常量替换，像素值不变（除上述 3 处修正）。单测 244 全过、编译通过。

（当前无未发布改动。）
