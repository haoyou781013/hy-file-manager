package com.aliya.hyfilemgr.editor;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 草稿文件命名的回归测试。
 *
 * <p><b>为什么单独测这个</b>：草稿功能出过一次数据丢失——写入用的是
 * {@code draft_0.new}，改名时只去掉了 {@code .new} 得到 {@code draft_0}，
 * 而清理只保留 {@code draft_<k>.txt}、恢复也只读 {@code .txt}。
 * 于是草稿刚写完就被当成残留删掉，用户「关掉再打开」内容全丢。</p>
 *
 * <p>三处命名靠字符串手写维系，散在一万八千行的模块里没人能一眼看全。
 * 现在它们收在一个类里，这里再把不变量钉死：临时名经改名后必须正好
 * 等于正式名，且清理白名单认的就是正式名。</p>
 */
public class EditorDraftStoreTest {

    @Test
    public void tmpName_renamed_equalsFinalName() {
        for (int i = 0; i < 5; i++) {
            String tmp = EditorDraftStore.draftTmpName(i);
            assertEquals("第 " + i + " 个草稿：改名后与正式名不一致",
                    EditorDraftStore.draftFileName(i),
                    EditorDraftStore.finalNameOf(tmp));
        }
    }

    @Test
    public void finalName_usesTxtExtension() {
        // 清理循环与恢复逻辑都按 .txt 判定，扩展名一变整条链路就断
        assertTrue(EditorDraftStore.draftFileName(0).endsWith(".txt"));
    }

    @Test
    public void tmpName_usesNewExtension() {
        // 写入期间用 .new，保证「写完整批才生效」
        assertTrue(EditorDraftStore.draftTmpName(0).endsWith(".new"));
    }

    @Test
    public void finalNameOf_leavesForeignNamesAlone() {
        // 清理循环会对目录里每个文件调它，非临时名必须原样返回
        assertEquals("readme.md", EditorDraftStore.finalNameOf("readme.md"));
        assertEquals("draft_0.txt", EditorDraftStore.finalNameOf("draft_0.txt"));
    }

    @Test
    public void finalNameOf_handlesNull() {
        assertNull(EditorDraftStore.finalNameOf(null));
    }
}
