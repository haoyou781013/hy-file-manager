package com.aliya.hyfilemgr.editor;

import java.io.File;
import java.util.ArrayList;

/**
 * 编辑器标签的内存态。
 *
 * <p>原先是 {@code FileManagerModule} 的私有内部类。搬出来是因为它本身
 * 不是 UI、也不依赖模块实例，却被「编辑会话」和「草稿持久化」两边共用 ——
 * 不先成为独立类型，草稿逻辑就没法从 18,000 行的模块里抽走。</p>
 */
public final class EditorTabState {

    public final File file;

    /** Root 编辑：非空表示这是 root 文件的缓存副本，保存后需写回该真实路径 */
    public final String rootTarget;

    public String content;
    public String savedContent;
    public boolean dirty;
    public String encoding;

    /** "LF" | "CRLF" */
    public String lineEnding;

    public final ArrayList<String> undoStack = new ArrayList<>();
    public final ArrayList<String> redoStack = new ArrayList<>();

    public EditorTabState(File file, String content, String encoding) {
        this(file, content, encoding, null);
    }

    public EditorTabState(File file, String content, String encoding, String rootTarget) {
        this.file = file;
        this.rootTarget = rootTarget;
        this.content = content;
        this.savedContent = content;
        this.dirty = false;
        this.encoding = encoding;
        this.lineEnding = content.contains("\r\n") ? "CRLF" : "LF";
    }

    /** 写入持久化时用的路径：root 标签取真实路径，其余取缓存副本路径 */
    public String persistPath() {
        return rootTarget != null ? rootTarget : file.getAbsolutePath();
    }
}
