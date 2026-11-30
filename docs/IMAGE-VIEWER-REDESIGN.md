# 图片查看器画质分级重做 · 方案

**日期**：2026-11-26
**对象**：`ImageViewerActivity.java`（915 行）
**起因**：用户要求调整画质档位语义 + 加内存上限 + 区域加载 + 重构设置页

---

## 一、现状

### 当前两档

| 模式 | 采样 | 色深 | 单张内存（48MP 为例） |
|---|---|---|---|
| 普通（默认） | 屏幕 2 倍封顶，16MP 硬闸 | **RGB_565** | ~96 MB |
| 高清 | 屏幕 2 倍封顶，16MP 硬闸 | ARGB_8888 | ~192 MB |

**关键代码**（`decodeSampled:657`）：

```java
o.inSampleSize = hdMode ? calcHdSample(...) : calcSample(...);
o.inPreferredConfig = hdMode ? ARGB_8888 : RGB_565;
```

`calcSample` 与 `calcHdSample` 采样规则几乎相同（都是屏幕 2 倍封顶 + 16MP 硬闸），
**唯一实质差异是色深**（RGB_565 vs ARGB_8888）。

### 问题

1. **两档画质差距太小** —— 只差色深，用户看不出明显区别
2. **"高清"名不副实** —— 仍然采样到屏幕 2 倍，不是真高清
3. **无内存上限** —— 只靠 16MP/张 的硬闸，翻页快时多张叠加可能 OOM
4. **设置页信息量不足** —— 只有一个开关，没有画质说明、内存占用、策略选择

---

## 二、目标

### 用户明确要求

| 档位 | 应改为 |
|---|---|
| **低画质**（默认） | 实际效果 = **现在的"高清"**（屏幕 2 倍 + ARGB_8888） |
| **高清模式** | 改为**加载原图**（不采样） |
| **内存上限** | 1 GB |
| **预加载策略** | **当前图原图，左右两张高清**，其余不加载 |

### 档位语义（新）

```
低画质  → 屏幕 2 倍采样 + ARGB_8888   ≈ 20 MB/张（普通屏幕）
高清    → 原图不采样                 ≈ 192 MB/张（48MP）
```

---

## 三、核心设计：三级预加载

```
┌─────────────────────────────────────────────┐
│  位置        规格                  内存      │
├─────────────────────────────────────────────┤
│  当前页     原图（不采样）          192 MB   │
│  左邻页     高清（2 倍屏 + ARGB）   20 MB   │
│  右邻页     高清（2 倍屏 + ARGB）   20 MB   │
│  其余页     不持有，回收                    │
├─────────────────────────────────────────────┤
│  合计                              ≈ 232 MB │
└─────────────────────────────────────────────┘
```

### 为什么这样设计

1. **当前图要看清细节** —— 放大时不能糊，所以原图
2. **左右邻图要秒切** —— 翻页时已经到了但还没解码会白屏，所以预加载
3. **邻图不需要原图** —— 用户还没看，加载原图是浪费
4. **1GB 上限下有 4 倍余量** —— 即使看 100MP 巨图（400MB）也安全

### 内存上限的作用

```java
// 每次解码前检查
long used = Runtime.getRuntime().totalMemory() - freeMemory();
if (used + estimatedBytes > MEMORY_LIMIT) {
    // ① 先回收左右邻图
    // ② 仍超限 → 当前图降级为高清采样
    // ③ 记录日志，供调试模式查看
}
```

**降级顺序**：邻图 → 当前图采样 → 极端情况下只留当前图。

---

## 四、实现改动

### 4.1 常量与状态

```java
/** 内存上限 1GB。超过后按「邻图 → 当前图」顺序降级。 */
private static final long MEMORY_LIMIT_BYTES = 1024L * 1024 * 1024;

/** 预加载半径：当前位置前后各 1 张 */
private static final int PRELOAD_RADIUS = 1;

/** 三级画质 */
private enum Quality {
    ORIGINAL,   // 原图不采样（当前页）
    HIGH,       // 屏幕 2 倍采样 + ARGB_8888（邻页）
    LOW         // 屏幕 2 倍采样 + RGB_565（兜底，仅在内存极紧张时）
}
```

### 4.2 解码入口改造

```java
// 现在
private Bitmap decodeSampled(String src, boolean isUri) {
    ...
    o.inSampleSize = hdMode ? calcHdSample(...) : calcSample(...);
    o.inPreferredConfig = hdMode ? ARGB_8888 : RGB_565;
}

// 改为
private Bitmap decodeWithQuality(String src, boolean isUri, Quality q) {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inJustDecodeBounds = true;
    // ... 读尺寸

    switch (q) {
        case ORIGINAL:
            o.inSampleSize = 1;                  // 不采样
            o.inPreferredConfig = ARGB_8888;
            break;
        case HIGH:
            o.inSampleSize = calcHighSample(o.outWidth, o.outHeight);
            o.inPreferredConfig = ARGB_8888;
            break;
        case LOW:
            o.inSampleSize = calcHighSample(o.outWidth, o.outHeight);
            o.inPreferredConfig = RGB_565;
            break;
    }

    // 内存闸：估算解码后字节数，超限自动降级
    long bytes = (long)(o.outWidth / o.inSampleSize) * (o.outHeight / o.inSampleSize) * bytesPerPixel(q);
    q = clampByMemory(q, bytes);

    // ... 解码
}
```

### 4.3 预加载调度

```java
// onPageSelected(position) 中
private void scheduleLoad(int position) {
    // ① 当前页：原图
    loadPage(position, Quality.ORIGINAL);

    // ② 左右邻页：高清（仅当内存允许）
    if (position - 1 >= 0) loadPage(position - 1, Quality.HIGH);
    if (position + 1 < itemCount) loadPage(position + 1, Quality.HIGH);

    // ③ 超出半径的页：主动回收
    reclaimOutside(position, PRELOAD_RADIUS);
}
```

### 4.4 内存闸

```java
private Quality clampByMemory(Quality wanted, long bytes) {
    long used = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
    if (used + bytes <= MEMORY_LIMIT_BYTES) return wanted;

    // 降级链：ORIGINAL → HIGH → LOW
    switch (wanted) {
        case ORIGINAL:
            // 先尝试释放邻图
            if (reclaimNeighbors() && fitsAfterReclaim(bytes)) return ORIGINAL;
            return HIGH;
        case HIGH:
            return LOW;
        default:
            return LOW;
    }
}
```

---

## 五、设置页重构

### 当前设置页（`buildGallerySettings`，约 70 行）

```
图片查看器
├─ 高清模式（开关）
└─ 相册扫描路径
   ├─ 路径列表
   └─ 快捷添加
```

**问题**：只有一个开关，用户不知道"高清"到底意味着什么。

### 新设置页结构

```
图片查看器
├─ 画质
│   ├─ 画质档位        低画质（默认） / 高清原图
│   └─ 说明文字        当前档位的内存占用与适用场景
├─ 加载策略
│   ├─ 预加载相邻图片  开（左右各 1 张，翻页秒切）/ 关（省内存）
│   └─ 内存上限        1 GB（默认）/ 512 MB / 2 GB
├─ 相册扫描路径
│   ├─ 路径列表
│   └─ 快捷添加
```

### 每项的行为

| 设置项 | 选项 | 落点 |
|---|---|---|
| **画质档位** | 低画质 / 高清原图 | `hdMode` → 改为 `qualityLevel`（0/1） |
| **预加载相邻图片** | 开 / 关 | `preloadEnabled`，关掉则不加载邻图 |
| **内存上限** | 512MB / 1GB / 2GB | `memoryLimitMb` |

**画质档位的说明文字**（动态）：

```
低画质：屏幕 2 倍分辨率，翻页流畅。单张约 20 MB
高清原图：完整原图，放大不糊。48MP 照片单张约 192 MB
```

---

## 六、风险

| 风险 | 说明 | 缓解 |
|---|---|---|
| **原图 OOM** | 100MP 巨图原图 = 400MB | 内存闸降级到 HIGH |
| **翻页卡顿** | 原图解码慢（48MP 约 1-2 秒） | 邻图预加载已缓冲，当前页显示占位 |
| **邻图浪费** | 用户只看当前页，邻图白加载 | 提供开关，默认开启 |
| **降级不透明** | 用户不知道被降级了 | 调试模式下显示实际画质 |

---

## 七、实施步骤

| 步 | 内容 | 可验证 |
|---|---|---|
| 1 | 抽 `Quality` 枚举 + `decodeWithQuality` | 编译 |
| 2 | 实现内存闸与降级链 | 单测（纯逻辑） |
| 3 | 改造 `onPageSelected` 为三级预加载 | 装机实测 |
| 4 | 重构设置页 UI | 截图 |
| 5 | 常量抽到 `PlayerSettings` 风格的工具类 | 单测 |

---

## 八、待确认

1. **默认画质**：低画质（屏幕 2 倍）还是高清原图？
   → 按你的要求是**低画质默认**

2. **预加载开关**：是否要给用户关闭的选项？
   → 建议给，低端机可关

3. **内存上限选项**：512MB / 1GB / 2GB 三档是否合适？
