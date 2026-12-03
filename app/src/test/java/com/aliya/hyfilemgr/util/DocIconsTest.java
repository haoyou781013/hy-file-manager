package com.aliya.hyfilemgr.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import com.aliya.hyfilemgr.R;

import org.junit.Test;

/**
 * {@link DocIcons} 的映射测试。
 *
 * <p>重点防两类回归：</p>
 * <ul>
 *   <li><b>扩展名归属错</b> —— 例如 csv 归到 Word、markdown 归到代码。
 *       这类错误不会崩溃，只是图标看起来「不对劲」，靠肉眼很难发现。</li>
 *   <li><b>颜色撞车</b> —— 两类文档同色时，列表里又变成分不出来。</li>
 * </ul>
 */
public class DocIconsTest {

    @Test
    public void pdf() {
        assertEquals(R.drawable.ic_doc_pdf, DocIcons.iconRes("a.pdf"));
    }

    @Test
    public void word() {
        assertEquals(R.drawable.ic_doc_word, DocIcons.iconRes("a.doc"));
        assertEquals(R.drawable.ic_doc_word, DocIcons.iconRes("a.docx"));
        assertEquals(R.drawable.ic_doc_word, DocIcons.iconRes("a.odt"));
        assertEquals(R.drawable.ic_doc_word, DocIcons.iconRes("a.rtf"));
    }

    @Test
    public void excel() {
        assertEquals(R.drawable.ic_doc_excel, DocIcons.iconRes("a.xls"));
        assertEquals(R.drawable.ic_doc_excel, DocIcons.iconRes("a.xlsx"));
        assertEquals(R.drawable.ic_doc_excel, DocIcons.iconRes("a.csv"));
        assertEquals(R.drawable.ic_doc_excel, DocIcons.iconRes("a.ods"));
    }

    @Test
    public void ppt() {
        assertEquals(R.drawable.ic_doc_ppt, DocIcons.iconRes("a.ppt"));
        assertEquals(R.drawable.ic_doc_ppt, DocIcons.iconRes("a.pptx"));
        assertEquals(R.drawable.ic_doc_ppt, DocIcons.iconRes("a.odp"));
    }

    @Test
    public void text() {
        assertEquals(R.drawable.ic_doc_text, DocIcons.iconRes("a.txt"));
        assertEquals(R.drawable.ic_doc_text, DocIcons.iconRes("a.md"));
        assertEquals(R.drawable.ic_doc_text, DocIcons.iconRes("a.log"));
    }

    @Test
    public void code() {
        assertEquals(R.drawable.ic_doc_code, DocIcons.iconRes("a.html"));
        assertEquals(R.drawable.ic_doc_code, DocIcons.iconRes("a.xml"));
        assertEquals(R.drawable.ic_doc_code, DocIcons.iconRes("a.json"));
        assertEquals(R.drawable.ic_doc_code, DocIcons.iconRes("a.tex"));
    }

    @Test
    public void book() {
        assertEquals(R.drawable.ic_doc_book, DocIcons.iconRes("a.epub"));
        assertEquals(R.drawable.ic_doc_book, DocIcons.iconRes("a.mobi"));
        assertEquals(R.drawable.ic_doc_book, DocIcons.iconRes("a.azw3"));
    }

    @Test
    public void unknownDocReturnsZero() {
        // 0 表示「无细分」，调用方回退通用 ic_doc
        assertEquals(0, DocIcons.iconRes("a.unknown"));
        assertEquals(0, DocIcons.iconRes("noext"));
        assertEquals(0, DocIcons.iconRes(null));
    }

    @Test
    public void extensionCaseInsensitive() {
        // 用户从 Windows 拷来的文件常见大写扩展名
        assertEquals(R.drawable.ic_doc_pdf, DocIcons.iconRes("A.PDF"));
        assertEquals(R.drawable.ic_doc_excel, DocIcons.iconRes("A.XLSX"));
    }

    @Test
    public void colorsAreDistinct() {
        String[] names = {"a.pdf", "a.docx", "a.xlsx", "a.pptx",
                "a.txt", "a.json", "a.epub"};
        for (int i = 0; i < names.length; i++) {
            int a = DocIcons.color(names[i]);
            assertNotEquals("颜色不能为 0（未知类型）: " + names[i], 0, a);
            for (int j = i + 1; j < names.length; j++) {
                assertNotEquals("两类文档颜色相同: " + names[i] + " / " + names[j],
                        a, DocIcons.color(names[j]));
            }
        }
    }

    @Test
    public void unknownColorReturnsZero() {
        assertEquals(0, DocIcons.color("a.unknown"));
        assertEquals(0, DocIcons.color(null));
    }
}
