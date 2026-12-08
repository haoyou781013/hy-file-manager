package com.aliya.hyfilemgr.util;

import com.aliya.hyfilemgr.R;

/**
 * 文档类文件的细分图标与配色。
 *
 * <p>{@link Exts#DOC} 里 28 种扩展名原本共用一个 {@code ic_doc}，
 * 列表中 PDF / Word / Excel / PPT 长得一模一样，只能靠文件名分辨。
 * 这里按常见类型拆成 7 类，各有独立轮廓和颜色。</p>
 *
 * <p>文件列表（{@code FileListAdapter}）和编辑器抽屉（{@code iconForDrawerFile}）
 * 共用这套映射，避免两处各写一遍扩展名判断。</p>
 */
public final class DocIcons {

    private DocIcons() {}

    /**
     * @return 细分图标资源；不是已知文档子类型返回 0（调用方回退 {@code ic_doc}）
     */
    public static int iconRes(String name) {
        int kind = kindOf(name);
        switch (kind) {
            case KIND_PDF:   return R.drawable.ic_doc_pdf;
            case KIND_WORD:  return R.drawable.ic_doc_word;
            case KIND_EXCEL: return R.drawable.ic_doc_excel;
            case KIND_PPT:   return R.drawable.ic_doc_ppt;
            case KIND_TEXT:  return R.drawable.ic_doc_text;
            case KIND_CODE:  return R.drawable.ic_doc_code;
            case KIND_BOOK:  return R.drawable.ic_doc_book;
            default:         return 0;
        }
    }

    /**
     * @return 细分配色；不是已知文档子类型返回 0（调用方回退通用文档色）
     */
    public static int color(String name) {
        switch (kindOf(name)) {
            case KIND_PDF:   return 0xFFE53935;   // 红：PDF 通用色
            case KIND_WORD:  return 0xFF1E88E5;   // 蓝：Word 品牌色
            case KIND_EXCEL: return 0xFF43A047;   // 绿：Excel 品牌色
            case KIND_PPT:   return 0xFFFB8C00;   // 橙：PowerPoint 品牌色
            case KIND_TEXT:  return 0xFF78909C;   // 蓝灰：纯文本，降低视觉权重
            case KIND_CODE:  return 0xFF7E57C2;   // 紫：代码/标记语言
            case KIND_BOOK:  return 0xFF8D6E63;   // 棕：电子书
            default:         return 0;
        }
    }

    // ── 类型判定 ──

    private static final int NONE = 0;
    private static final int KIND_PDF = 1;
    private static final int KIND_WORD = 2;
    private static final int KIND_EXCEL = 3;
    private static final int KIND_PPT = 4;
    private static final int KIND_TEXT = 5;
    private static final int KIND_CODE = 6;
    private static final int KIND_BOOK = 7;

    private static int kindOf(String name) {
        String ext = Exts.extOf(name);
        if (ext.isEmpty()) return NONE;
        switch (ext) {
            case "pdf":
                return KIND_PDF;
            case "doc": case "docx": case "rtf": case "odt": case "pages":
                return KIND_WORD;
            case "xls": case "xlsx": case "csv": case "ods": case "numbers":
                return KIND_EXCEL;
            case "ppt": case "pptx": case "odp": case "key":
                return KIND_PPT;
            case "txt": case "md": case "log":
                return KIND_TEXT;
            case "html": case "htm": case "xml": case "json": case "tex":
            case "cfg": case "conf": case "ini": case "toml":
            case "yaml": case "yml": case "properties": case "env":
                return KIND_CODE;
            case "epub": case "mobi": case "azw3": case "chm":
                return KIND_BOOK;
            default:
                return NONE;
        }
    }
}
