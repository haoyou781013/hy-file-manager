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

## 多选 UI 重做（Material 3 上下文操作栏）

- **改了什么**
  - **选中态**：行左侧 24dp 勾选器（`ic_check_circle_outline` / `ic_check_circle_filled`
    两张新矢量图），选中时实心主色 + 对勾、未选中时描边圆；只在多选模式出现，
    平时 GONE 且宽度 0（不挤压列表）。取代原来“隐藏 CheckBox + 只靠蓝底蓝框”的做法。
  - **计数上移到顶栏**：进入多选后顶栏切「✕ 关闭 + 已选 N 项」（Material 3
    contextual action bar 规范）：`enterSelectionTopBar()` / `leaveSelectionTopBar()`，
    `topBarLeftIcon` 多选时变为 `ic_close`，回退逻辑保持原样（菜单/返回）。
  - **底栏单行**：原「已选 N 项」一行 + 6 个动作格（高~100dp）改为单行 5 个动作
    （全选/复制/剪切/删除/更多），栏高与底部导航同高（48dp），进出场不再有高度跳动，
    列表底部也不再被盖住一大块。
  - **取消 0.985 缩放**：选中态不再做 item 缩放（缩回 1 会重新栅格化，观感闪烁；
    这条坑上次已记录）。
  - `toggle()` 改用 `notifyItemChanged(pos, PAYLOAD_SELECTION)` 局部刷新（不重绑整行、
    不重新请求缩略图），与拖动框选共用同一 payload 路径。
- **为什么**：截图实证（2026-12-28）多选栏有两行、占高且把列表压得只剩几行；
  选中态仅靠蓝底+蓝框，不易分辨；计数放在底部而不是顶栏，与 Android 惯例相反。
- **影响面**：仅多选模式 UI。单测 244 → 258（新增 `PathAliasTest` 14 例）全过，
  `assembleRelease` 通过。

## 零宽字符别名：现状与“为什么本机真机测不了”

- 2026-12-28 实测：本机（一加 Ace 6 / Android 16，但**自编译susfs内核**
  `6.6.118-android15-8-ge10635625ae9`，Oct 23 2026 编译，`susfs` 伪造 uname 为原厂串）
  下，`/storage/emulated/0/Android/<U+200B>data` 无论 root shell 还是
  切到应用 uid（10455）都是 Permission denied / No such file。
  **不是 Android 修复**（系统版本从未升级）；换自编译内核后连 MT 管理器非 root 也进不去。
- **结论：不改码**。零宽方案（`PathAlias` / `AccessRouter` / `FileOps`）保持原样 ——
  原厂固件上一加仍存在此行为；只是本机现在测不了。
- 为保证将来不被默坏：新增 `PathAliasTest`（14 例）锁定 `io()` 幂等、`real()` 还原、
  `isGuarded` 边界、多用户卷号保留、零宽不泄漏到 UI 路径等纯函数行为。
- **未验证事项**（等换回原厂内核再真机确认）：列目录/读写/删除全链路可用。

## 过渡动画重做（Material 3 motion token + 页面联动）

- **改了什么**
  - `ui/Motion` 新增 M3 时长/曲线 token（取值对齐 AndroidX `MotionTokens.kt`）：
    `DURATION_SHORT_1..4`(50/100/150/200)、`DURATION_MEDIUM_1..4`(250/300/350/400)，
    四条曲线 `emphasized()`(0.2,0,0,1)、`emphasizedDecelerate()`(0.05,0.7,0.1,1)、
    `emphasizedAccelerate()`(0.3,0,0.8,0.15)、`legacyStandard()`(0.4,0,0.2,1)。
  - **页面转场（整页 + 设置子页）统一到 M3**：
    时长 360ms → **250ms**（DURATION_MEDIUM_1）；退场 200ms、入场淡入 250ms（delay 20ms）；
    曲线从 `FastOutSlowInInterpolator`（Legacy standard）换成
    **退场 emphasizedAccelerate / 入场 emphasizedDecelerate**；
    位移改**视差**：退场 4% 宽、**入场 9% 宽**（原来两边都 4%），
    两页速度差形成“旧页被推走、新页跟进”的层次，而不是“旧页没了、新页才出现”。
  - **目录切换有了方向 + 联动**：原来 `forward`（进入/返回方向）算完**根本没用**。
    现在传给 `animateListSwap()`：RecyclerView 容器级 ×6% 宽位移 + 淡入（**不用
    ItemAnimator**，避开之前实测的 ChildHelper 崩溃；**不缩放**，避开重栅格化闪烁）；
    同时新增 `animateBreadcrumb()`：路径文字同向位移 ×12%、同时长 250ms，
    与列表形成前后层次（“页面联动性”）。
  - **侧边栏 / 多选栏 / 底部导航 / FAB** 进出场也改 M3 token：
    侧边栏开 250ms emphasizedDecelerate、关 200ms emphasizedAccelerate；
    opBar 开 250ms / 关 200ms；bottomNav 进 250ms；全部去掉默认 `DecelerateInterpolator`。
- **为什么**：网络调研（AndroidX MotionTokens 源码）后对照实测：旧实现全部用 Legacy
  standard 曲线、时长五花八门（360/240/220/160/140…），且退/入场幅度相同，
  观感“硬、黏、没方向”。
- **影响面**：只改动画参数与转场方式，不改业务逻辑。单测 258 全过，
  `assembleRelease` 通过。
- **保留未动**：按压回弹的 OvershootInterpolator（是弹性反馈，不是过渡）；
  列表项 stagger（已符合官方约束：12ms 间隔、150ms 上限）。

（当前无未发布改动。）
