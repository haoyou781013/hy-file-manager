package com.aliya.hyfilemgr.crash;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Environment;
import android.text.method.ScrollingMovementMethod;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.aliya.hyfilemgr.ui.UiKit;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 崩溃展示页。
 *
 * <p>由 {@link CrashHandler} 冷启动；展示完整崩溃报告，右下角提供四个操作：</p>
 * <ul>
 *   <li><b>反馈</b>：一键把崩溃报告提交到开发者的 GitHub Issues（无需注册账号）</li>
 *   <li><b>复制</b>：整份报告写入剪贴板</li>
 *   <li><b>导出</b>：写到公共「下载/HY文件管理-崩溃日志/」，无需存储权限（Android 10+ 走 MediaStore）</li>
 *   <li><b>重启</b>：直接重新拉起 App</li>
 * </ul>
 */
public class CrashActivity extends Activity {

    public static final String EXTRA_REPORT = "crash_report";
    public static final String EXTRA_LOG_PATH = "crash_log_path";

    /** 导出子目录（下载目录下） */
    private static final String EXPORT_DIR = "HY文件管理-崩溃日志";

    private String report = "";
    private String logPath = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        Intent in = getIntent();
        report = in == null ? "" : orEmpty(in.getStringExtra(EXTRA_REPORT));
        logPath = in == null ? "" : orEmpty(in.getStringExtra(EXTRA_LOG_PATH));
        if (report.isEmpty() && !logPath.isEmpty()) {
            report = CrashHandler.readReport(this, logPath);
        }
        if (report.isEmpty()) report = "（未获取到崩溃信息）";

        // 用户已经看到崩溃页 = 已知情，清除 pending 标记，
        // 避免下次启动又被当成「未处理的异常退出」再提示一次。
        CrashHandler.clearPendingCrash(this);

        setContentView(buildUi());
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    // ── UI ──

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF12151A);
        int pad = dp(16);
        root.setPadding(pad, dp(24), pad, pad);

        // 标题
        TextView title = new TextView(this);
        title.setText("应用崩溃了");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_HEADLINE);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(0xFFFF6B6B);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("以下信息可帮助定位问题。日志已自动保存在应用缓存目录。");
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_MICRO);
        sub.setTextColor(0xFF8A94A6);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(6);
        subLp.bottomMargin = dp(10);
        root.addView(sub, subLp);

        // 报告正文（可滚动、可选中）
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(0xFF1B1F26);
        int sp = dp(12);
        scroll.setPadding(sp, sp, sp, sp);
        TextView body = new TextView(this);
        body.setText(report);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_MICRO);
        body.setTextColor(0xFFD5DBE5);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextIsSelectable(true);
        body.setMovementMethod(new ScrollingMovementMethod());
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        root.addView(scroll, scrollLp);

        // 底部按钮行：左侧「关闭」 右侧「复制 / 导出 / 重启」
        LinearLayout btns = new LinearLayout(this);
        btns.setOrientation(LinearLayout.HORIZONTAL);
        btns.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams btnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnsLp.topMargin = dp(14);
        root.addView(btns, btnsLp);

        btns.addView(makeBtn("关闭", 0xFF3A4048, v -> finish()), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        View spacer = new View(this);
        btns.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        btns.addView(makeBtn("反馈", 0xFF6A3FB5, v -> submitFeedback()));
        btns.addView(makeBtn("复制", 0xFF2A3340, v -> copyReport()));
        btns.addView(makeBtn("导出", 0xFF2A3340, v -> exportReport()));
        btns.addView(makeBtn("重启", 0xFF1E88E5, v -> restartApp()));

        return root;
    }

    // ── 反馈崩溃 ──

    /**
     * 一键把崩溃报告提交到 GitHub Issues。
     *
     * <p><b>为什么崩溃页要直接给反馈入口</b>：用户在崩溃页时是最有动力反馈的时刻，
     * 让他先去「设置→问题反馈」再手动粘贴堆栈，绝大多数人不会做。
     * 这里直接把完整报告作为「崩溃堆栈」附件提交，开发者拿到一手信息。</p>
     *
     * <p><b>隐私</b>：报告里只有堆栈、设备与系统信息，可能包含用户当时打开的
     * 文件路径（异常堆栈会带 path）。因此提交前弹窗明确告知并让用户确认，
     * 同时提供「先看内容」（就是本页正文）。</p>
     */
    private void submitFeedback() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);

        TextView title = new TextView(this);
        title.setText("反馈此崩溃");
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_BODY_LARGE);
        title.setTypeface(null, Typeface.BOLD);
        title.setTextColor(0xFFE8ECF3);
        title.setPadding(dp(4), 0, dp(4), dp(6));
        box.addView(title);

        TextView tip = new TextView(this);
        tip.setText("将把崩溃堆栈、设备与系统信息提交到开发者的 GitHub Issues，无需注册账号。\n\n"
                + "请注意：崩溃堆栈可能包含你当时打开的文件路径。若介意，请先点「复制」自行去除后再反馈。"
                + "\n\n（可选）补充说明发生了什么：");
        tip.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_BODY);
        tip.setTextColor(0xFFC8D0DC);
        tip.setLineSpacing(dp(2), 1f);
        tip.setPadding(dp(4), 0, dp(4), dp(8));
        box.addView(tip);

        final android.widget.EditText input = new android.widget.EditText(this);
        input.setHint("例如：打开某个文件夹时闪退");
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_BODY);
        input.setTextColor(0xFFE8ECF3);
        input.setHintTextColor(0xFF7A8496);
        android.graphics.drawable.GradientDrawable bg = new android.graphics.drawable.GradientDrawable();
        bg.setCornerRadius(dp(10));
        bg.setColor(0xFF1B1F26);
        bg.setStroke(dp(1), 0xFF2E3742);
        input.setBackground(bg);
        input.setPadding(dp(12), dp(10), dp(12), dp(10));
        input.setMinLines(2);
        input.setMaxLines(4);
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.addView(input);

        final android.app.Dialog dialog = new android.app.Dialog(this);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setContentView(box);
        if (dialog.getWindow() != null) {
            android.graphics.drawable.GradientDrawable panelBg = new android.graphics.drawable.GradientDrawable();
            panelBg.setCornerRadius(dp(18));
            panelBg.setColor(0xFF20262E);
            box.setBackground(panelBg);
            box.setPadding(dp(18), dp(18), dp(18), dp(18));
            dialog.getWindow().setBackgroundDrawable(
                    new android.graphics.drawable.ColorDrawable(0x00000000));
            dialog.getWindow().setLayout(
                    (int) (getResources().getDisplayMetrics().widthPixels * 0.9f),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
        }

        LinearLayout btns = new LinearLayout(this);
        btns.setGravity(Gravity.END);
        TextView cancel = makeBtn("取消", 0xFF3A4048, v -> dialog.dismiss());
        final TextView ok = makeBtn("提交", 0xFF6A3FB5, null);
        ok.setOnClickListener(v -> {
            final String extra = input.getText() == null ? ""
                    : input.getText().toString().trim();
            ok.setEnabled(false);
            ok.setAlpha(0.5f);
            ok.setText("提交中…");
            new Thread(() -> {
                String userText = extra.isEmpty() ? "打开应用后发生崩溃，详情见下方堆栈。" : extra;
                final com.aliya.hyfilemgr.feedback.FeedbackSender.Result r =
                        com.aliya.hyfilemgr.feedback.FeedbackSender.submit(
                                this, com.aliya.hyfilemgr.feedback.FeedbackSender.TYPE_CRASH,
                                userText, report);
                runOnUiThread(() -> {
                    ok.setEnabled(true);
                    ok.setAlpha(1f);
                    ok.setText("提交");
                    dialog.dismiss();
                    if (r.ok) {
                        toast("已提交，编号 #" + r.issueNumber + "，感谢反馈！");
                    } else {
                        toast("提交失败：" + r.message + "\n可点「复制」后到网页反馈");
                    }
                });
            }, "HyCrashFeedback").start();
        });
        LinearLayout.LayoutParams okLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        okLp.leftMargin = dp(8);
        btns.addView(cancel);
        btns.addView(ok, okLp);
        LinearLayout.LayoutParams btnsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        btnsLp.topMargin = dp(12);
        box.addView(btns, btnsLp);

        dialog.show();
    }

    /** 胶囊按钮 */
    private TextView makeBtn(String text, int bgColor, View.OnClickListener onClick) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, UiKit.TYPE_BODY);
        tv.setTextColor(0xFFFFFFFF);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(16), dp(9), dp(16), dp(9));
        android.graphics.drawable.GradientDrawable g = new android.graphics.drawable.GradientDrawable();
        g.setCornerRadius(dp(10));
        g.setColor(bgColor);
        tv.setBackground(g);
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(v -> {
            v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(70)
                    .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f)
                            .setDuration(130).start()).start();
            onClick.onClick(v);
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.leftMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    // ── 三个操作 ──

    /** 复制整份报告到剪贴板 */
    private void copyReport() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) {
                toast("剪贴板不可用");
                return;
            }
            cm.setPrimaryClip(ClipData.newPlainText("HY 崩溃日志", report));
            toast("已复制崩溃日志（" + report.length() + " 字符）");
        } catch (Throwable t) {
            toast("复制失败：" + t);
        }
    }

    /**
     * 导出到「下载/HY文件管理-崩溃日志/」。
     *
     * <p>Android 10+ 走 MediaStore（无需存储权限）；低版本用公共 Download 目录 + WRITE 权限。</p>
     */
    private void exportReport() {
        String name = "crash_" + new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US)
                .format(new Date()) + ".log";
        try {
            String saved;
            if (android.os.Build.VERSION.SDK_INT >= 29) {
                // ── MediaStore: Downloads ──
                android.content.ContentValues cv = new android.content.ContentValues();
                cv.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, name);
                cv.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "text/plain");
                cv.put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH,
                        Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_DIR);
                android.net.Uri uri = getContentResolver().insert(
                        android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (uri == null) {
                    toast("导出失败：无法创建文件");
                    return;
                }
                try (java.io.OutputStream out = getContentResolver().openOutputStream(uri)) {
                    if (out == null) {
                        toast("导出失败：无法打开输出流");
                        return;
                    }
                    out.write(report.getBytes("UTF-8"));
                    out.flush();
                }
                saved = Environment.DIRECTORY_DOWNLOADS + "/" + EXPORT_DIR + "/" + name;
            } else {
                // ── 低版本：直接写公共 Download ──
                File dir = new File(Environment.getExternalStoragePublicDirectory(
                        Environment.DIRECTORY_DOWNLOADS), EXPORT_DIR);
                if (!dir.exists() && !dir.mkdirs()) {
                    toast("导出失败：无法创建目录");
                    return;
                }
                File f = new File(dir, name);
                try (FileOutputStream out = new FileOutputStream(f)) {
                    out.write(report.getBytes("UTF-8"));
                    out.flush();
                }
                saved = f.getAbsolutePath();
            }
            toast("已导出到：\n" + saved);
        } catch (Throwable t) {
            toast("导出失败：" + t);
        }
    }

    /** 重启应用：结束当前进程后由系统/自身重新拉起 */
    private void restartApp() {
        try {
            Intent i = new Intent(this, com.aliya.hyfilemgr.MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            // 用 PendingIntent + AlarmManager 延迟拉起：
            // 原来 startActivity → finish → killProcess 连发，进程在
            // MainActivity 冷启动前就被杀掉，重启必然失败。
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    this, 0, i,
                    android.app.PendingIntent.FLAG_CANCEL_CURRENT
                            | android.app.PendingIntent.FLAG_IMMUTABLE);
            // 三段各自 try：setExact 在 API 31+ 无 SCHEDULE_EXACT_ALARM 时抛
            // SecurityException，若与 finishAffinity/kill 同块会被连带跳过，
            // 导致进程不退出、崩溃页留在栈上。
            // 改用 set()（非精确闹钟，免权限，400ms 精度对重启足够）。
            try {
                android.app.AlarmManager am =
                        (android.app.AlarmManager) getSystemService(ALARM_SERVICE);
                if (am != null) {
                    am.set(android.app.AlarmManager.RTC,
                            System.currentTimeMillis() + 400, pi);
                }
            } catch (Throwable ignored) {
                // 闹钟设不上时退化为立即 startActivity
                try {
                    startActivity(i);
                } catch (Throwable ignored2) {
                }
            }

            try {
                finishAffinity();
            } catch (Throwable ignored) {
            }

            // 给 Alarm 留下调度时间再退出（不要立即 kill）
            try {
                new android.os.Handler(getMainLooper()).postDelayed(
                        () -> android.os.Process.killProcess(android.os.Process.myPid()),
                        200);
            } catch (Throwable ignored) {
                android.os.Process.killProcess(android.os.Process.myPid());
            }
        } catch (Throwable t) {
            toast("重启失败：" + t);
        }
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }
}
