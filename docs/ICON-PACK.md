# 图标包：Material Symbols

> 来源：https://github.com/google/material-design-icons
> 风格：Material Symbols · Outlined
> 许可证：Apache License 2.0
> 入库方式：下载为矢量图（vector drawable），不做运行时依赖

---

## 为什么是这套

项目本身已依赖 `com.google.android.material:material` 并使用 Material 3 组件，
图标与组件同属一套设计语言才不会有「细看哪里都不对」的违和感。

同类可选项的取舍：

| 图标集 | 结论 |
|---|---|
| Lucide / Tabler / Heroicons | 24px 2px 描边的网页风格，与 Material 组件混用会明显不协调 |
| 经典 Material Icons（实心） | 与 Android 一致，但 Google 已归档，不再新增图标 |
| **Material Symbols** | 官方现行版本，Apache-2.0，官方直接提供 Android Vector Drawable |

---

## 存放方式

图标**编进 APK**，不加运行时依赖：

```
app/src/main/res/drawable/ic_*.xml      ← 59 个矢量图
tools/icon-map.txt                       ← 项目内名 → 官方名 的映射
tools/fetch-icons.sh                     ← 同步脚本
```

不用图标字体（如 iconics）的原因：字体文件固定几百 KB 且无法按需裁剪，
而这套图标只有实际用到的才会进包；另外字体图标无法直接用 `colorFilter` 上色，
本项目所有图标都靠运行时 `colorFilter` 跟主题色联动。

---

## 官方文件需要适配的三处

官方仓库的 Android 矢量图不能直接拷进来：

| 官方写法 | 问题 | 本项目的处理 |
|---|---|---|
| `android:tint="?attr/colorControlNormal"` | drawable 自带的 tint 会盖掉运行时的 `colorFilter` | 删除该属性 |
| `android:fillColor="@android:color/white"` | 去掉 tint 后白色在浅色背景上不可见 | 改为 `#FF000000` |
| 无 XML 声明 | 部分工具链会报格式问题 | 补 `<?xml version="1.0" encoding="utf-8"?>` |

另外官方用的是 **960×960 viewport**（早期图标是 24×24）。矢量图自适应缩放，
两者可以共存，不需要统一。

---

## 怎么加新图标

1. 在 https://fonts.google.com/icons 搜到图标，记下**下划线命名**的名称
   （右上角「Android」标签页里显示的名字，不是显示标题）。
2. 在 `tools/icon-map.txt` 追加一行：`ic_你的名字 官方图标名`
3. 运行：

```bash
./tools/fetch-icons.sh ic_你的名字     # 只拉这一个
./tools/fetch-icons.sh                 # 全量重同步
```

4. 代码里用 `R.drawable.ic_你的名字`。

脚本默认走 `gh-proxy.com` 镜像。GitHub 可直连时：

```bash
ICON_BASE=https://raw.githubusercontent.com/google/material-design-icons/master ./tools/fetch-icons.sh
```

同名图标更新（官方改了路径）也走同一命令，脚本是覆盖写入。

---

## 几个非一比一的命名

官方没有完全对应的概念，按语义就近选的：

| 项目内 | 官方名 | 说明 |
|---|---|---|
| `ic_apk` | `android` | 官方没有「APK」概念，用 Android 标志表示安装包 |
| `ic_audio` | `graphic_eq` | 「音频文件」用均衡器波形，比 `audiotrack`（单个音符）更能表示音频类 |
| `ic_video` | `movie` | 表示视频文件类别，不是播放动作（播放是 `ic_play`） |
| `ic_restore` | `settings_backup_restore` | 回收站的「恢复」用回环箭头 |
| `ic_encode` | `data_object` | 编辑器抽屉的「编码与行尾符」 |
| `ic_goto` | `arrow_right_alt` | 编辑器「跳转行」 |
| `ic_preview` | `preview` | HTML/Markdown 预览 |
| `ic_compress` | `compress` | 文件夹压缩动作（`ic_archive` 是压缩包文件类型） |
| `ic_file` | `draft` | 未知类型文件（`ic_doc` 是已知文档类型） |
| `ic_doc_word` | `article` | Word 类文档；`ic_doc` 用 `description` 做通用文档 |

---

## 文档类型图标的细分

`Exts.DOC` 里的扩展名按 7 类分图标与配色，映射写在
`app/src/main/java/com/aliya/hyfilemgr/util/DocIcons.java`，
文件列表与编辑器抽屉共用，不要在两处各写一份。

| 类型 | 图标 | 扩展名 | 颜色 |
|---|---|---|---|
| PDF | `picture_as_pdf` | pdf | 红 `#E53935` |
| Word | `article` | doc, docx, rtf, odt, pages | 蓝 `#1E88E5` |
| Excel | `table_chart` | xls, xlsx, csv, ods, numbers | 绿 `#43A047` |
| PPT | `slideshow` | ppt, pptx, odp, key | 橙 `#FB8C00` |
| 纯文本 | `notes` | txt, md, log | 蓝灰 `#78909C` |
| 代码 | `code` | html, htm, xml, json, tex | 紫 `#7E57C2` |
| 电子书 | `menu_book` | epub, mobi, azw3, chm | 棕 `#8D6E63` |

改动这张表要同步改 `DocIcons` 与 `DocIconsTest`。

---

## 维护约束

- **不要手工改 `ic_*.xml` 里的 pathData**。下次跑 `fetch-icons.sh` 会被覆盖，
  改动应落在 `tools/icon-map.txt`（换图标）或脚本的 `normalize()`（改适配规则）。
- 已删除的图标记得从 `icon-map.txt` 一并移除，否则全量同步会把它又拉回来。
- `ic_*.xml` 的 viewport 不统一（24 与 960 混存）是正常的，别为了「整齐」去改。
