package com.aliya.hyfilemgr.editor;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 编辑器标签与草稿的持久化。
 *
 * <p>从 {@code FileManagerModule} 抽出的第一块：这段逻辑不碰 UI、不碰
 * View，只读写 SharedPreferences 与私有目录，是整份 God Class 里边界
 * 最清楚的一块。</p>
 *
 * <p><b>为什么值得单独成类</b>：草稿功能出过一次「写完即被自己删掉」的
 * 数据丢失事故——根因是三处文件名不一致（写入 {@code .new}、改名去掉扩展名、
 * 清理与恢复却只认 {@code .txt}）。这类靠字符串手写维系的约定，放在一万八千行
 * 的模块里没人能一眼看全；收进一个类之后，至少改一处能看到其余两处。</p>
 */
public final class EditorDraftStore {

    private static final String TAG = "HyEditor";

    /** 与 FileManagerModule.fmPrefs() 同一个文件，不能另起一个 */
    private static final String PREFS = "hyvq_filemgr";
    private static final String PREF_TABS = "editor_tabs";
    private static final String PREF_DRAFTS = "editor_drafts_meta";

    private static final String DIR_NAME = "editor_drafts";

    /** 草稿正式文件的扩展名。写入用 ".new" 临时名，改名时补上它 */
    private static final String DRAFT_EXT = ".txt";
    private static final String DRAFT_TMP_EXT = ".new";
    private static final String DRAFT_PREFIX = "draft_";

    private final Context ctx;

    public EditorDraftStore(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    private SharedPreferences prefs() {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** 草稿目录；建不出来返回 null */
    public File draftDir() {
        File d = new File(ctx.getFilesDir(), DIR_NAME);
        if (!d.exists() && !d.mkdirs()) return null;
        return d;
    }

    /** 清空所有草稿（文件 + meta）。用户选「放弃修改」时调用 */
    public void clearAll() {
        try {
            File dir = draftDir();
            if (dir != null) {
                File[] fs = dir.listFiles();
                if (fs != null) {
                    for (File f : fs) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
            prefs().edit().remove(PREF_DRAFTS).commit();
        } catch (Throwable t) {
            Log.w(TAG, "clearAll failed", t);
        }
    }

    /** 草稿正式文件名（写入先用 {@link #draftTmpName}，全批成功后再改成这个） */
    static String draftFileName(int idx) {
        return DRAFT_PREFIX + idx + DRAFT_EXT;
    }

    /** 草稿写入用的临时名 */
    static String draftTmpName(int idx) {
        return DRAFT_PREFIX + idx + DRAFT_TMP_EXT;
    }

    /**
     * 临时名 → 正式名：去 {@code .new} 补 {@code .txt}。
     *
     * <p><b>这个转换必须和 {@link #draftFileName} 一致</b>。曾经不一致：
     * 改名只去掉了 .new 却忘了补 .txt，写出的是 {@code draft_0}；
     * 而清理只保留 {@code draft_<k>.txt}、恢复也只读 {@code .txt} ——
     * 草稿刚写完就被当成残留删掉，等于整个功能失效。抽出成方法是为了能被单测盯住。</p>
     */
    static String finalNameOf(String tmpName) {
        if (tmpName == null || !tmpName.endsWith(DRAFT_TMP_EXT)) return tmpName;
        return tmpName.substring(0, tmpName.length() - DRAFT_TMP_EXT.length()) + DRAFT_EXT;
    }

    // ── 标签列表 ──

    /** 保存标签路径。root 标签带 {@code root://} 前缀，恢复时据此区分 */
    public void saveTabs(List<EditorTabState> tabs) {
        JSONArray arr = new JSONArray();
        for (EditorTabState t : tabs) {
            arr.put(t.rootTarget != null ? "root://" + t.rootTarget : t.file.getAbsolutePath());
        }
        prefs().edit().putString(PREF_TABS, arr.toString()).commit();
    }

    /** 读标签路径；无记录返回空表 */
    public List<String> loadTabPaths() {
        List<String> out = new ArrayList<>();
        String json = prefs().getString(PREF_TABS, "");
        if (json.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                out.add(arr.getString(i));
            }
        } catch (Throwable t) {
            Log.w(TAG, "loadTabPaths failed", t);
        }
        return out;
    }

    // ── 草稿 ──

    /**
     * 把有未保存修改的标签写成草稿。
     *
     * <p><b>顺序很重要</b>：先写新草稿，全部写成功后再删旧的。旧实现先删光
     * 旧草稿再写新的——若删完、写完第 1 个就进程被杀，草稿只剩 1 个，
     * 等于「为了防丢反而制造丢失」。</p>
     *
     * @return null 表示成功；非 null 是给用户看的失败原因
     */
    public String saveDrafts(List<EditorTabState> tabs) {
        File dir = draftDir();
        if (dir == null) return null;   // 目录建不出来时静默跳过，与原实现一致
        try {
            JSONArray meta = new JSONArray();
            int idx = 0;
            List<File> written = new ArrayList<>();
            for (EditorTabState t : tabs) {
                if (!t.dirty || t.content == null) continue;
                File f = new File(dir, draftTmpName(idx));
                try (FileOutputStream fos = new FileOutputStream(f)) {
                    fos.write(t.content.getBytes(StandardCharsets.UTF_8));
                }
                written.add(f);
                JSONObject o = new JSONObject();
                o.put("i", idx);
                o.put("path", t.persistPath());
                o.put("root", t.rootTarget != null);
                o.put("enc", t.encoding == null ? "UTF-8" : t.encoding);
                o.put("le", t.lineEnding == null ? "LF" : t.lineEnding);
                meta.put(o);
                idx++;
            }
            // 本批全部写完 → 改成正式名（同目录 rename，原子）
            for (File f : written) {
                File dst = new File(dir, finalNameOf(f.getName()));
                if (!f.renameTo(dst)) {
                    // rename 失败（ENOSPC / 权限）。保留 .new 不删——恢复端会读它兜底
                    Log.w(TAG, "rename failed: " + f.getName());
                }
            }
            // 清掉不属于本批的残留
            File[] left = dir.listFiles();
            if (left != null) {
                for (File f : left) {
                    String nm = f.getName();
                    if (nm.endsWith(DRAFT_TMP_EXT)) {
                        // 只清理「本批没写过」的 .new；本批的是 rename 失败的兜底
                        String stem = nm.substring(0, nm.length() - DRAFT_TMP_EXT.length());
                        if (!inBatch(stem, idx)) {
                            //noinspection ResultOfMethodCallIgnored
                            f.delete();
                        }
                        continue;
                    }
                    if (!inBatch(nm, idx, DRAFT_EXT)) {
                        //noinspection ResultOfMethodCallIgnored
                        f.delete();
                    }
                }
            }
            prefs().edit().putString(PREF_DRAFTS, meta.toString()).commit();
            return null;
        } catch (Throwable t) {
            Log.w(TAG, "saveDrafts failed", t);
            return msgOf(t);
        }
    }

    /**
     * 把草稿内容套回对应标签（按路径匹配）。
     *
     * <p>只在标签恢复之后调用；匹配不上（文件被删/改名）就跳过，
     * 不新建标签，避免造出幽灵条目。</p>
     *
     * @return 恢复的标签数
     */
    public int restoreDrafts(List<EditorTabState> tabs) {
        String json = prefs().getString(PREF_DRAFTS, "");
        if (json.isEmpty()) return 0;
        File dir = draftDir();
        if (dir == null) return 0;
        int restored = 0;
        try {
            JSONArray meta = new JSONArray(json);
            for (int i = 0; i < meta.length(); i++) {
                JSONObject o = meta.getJSONObject(i);
                String path = o.optString("path", "");
                if (path.isEmpty()) continue;
                int idx = o.optInt("i", -1);
                File draft = new File(dir, draftFileName(idx));
                if (!draft.isFile()) {
                    // rename 失败时会保留 .new，这里兼顾
                    File pending = new File(dir, draftTmpName(idx));
                    if (pending.isFile()) draft = pending;
                    else continue;
                }
                // 不能因 0 字节跳过：那是「用户把内容全删了」的合法状态
                String text = readAll(draft);
                for (EditorTabState t : tabs) {
                    if (!t.persistPath().equals(path)) continue;
                    t.content = text;
                    t.dirty = true;          // 仍是未保存状态，由用户决定
                    t.encoding = o.optString("enc", t.encoding);
                    t.lineEnding = o.optString("le", t.lineEnding);
                    // 撤销栈起点对准磁盘版内容，保证「撤销」能回到保存态
                    t.undoStack.clear();
                    t.redoStack.clear();
                    t.undoStack.add(t.savedContent == null ? "" : t.savedContent);
                    restored++;
                    break;
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "restoreDrafts failed", t);
        }
        return restored;
    }

    // ── 内部 ──

    private static boolean inBatch(String name, int count) {
        return inBatch(name, count, "");
    }

    private static boolean inBatch(String name, int count, String ext) {
        for (int k = 0; k < count; k++) {
            if (name.equals(DRAFT_PREFIX + k + ext)) return true;
        }
        return false;
    }

    private static String readAll(File f) throws Exception {
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static String msgOf(Throwable t) {
        if (t == null) return "未知错误";
        String m = t.getMessage();
        return t.getClass().getSimpleName() + (m == null ? "" : "：" + m);
    }
}
