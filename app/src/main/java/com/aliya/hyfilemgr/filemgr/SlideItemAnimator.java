package com.aliya.hyfilemgr.filemgr;

import android.view.View;
import android.view.animation.DecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SimpleItemAnimator;

import java.util.ArrayList;
import java.util.List;

/**
 * 目录切换的滑动动画：由 RecyclerView 在数据变更时驱动。
 *
 * <p><b>为什么不用「手动遍历子 View 播动画」</b>（旧实现）：
 * 子 View 会被回收复用，手动动画一旦被打断（连点目录、滚动、DiffUtil 重绑）
 * 就会留下 translationX 残留 —— 表现为行错位、切换过程中闪一下。
 * 开源做法（wasabeef/recyclerview-animators 的 BaseItemAnimator）是把动画
 * 交给 {@link SimpleItemAnimator}：RecyclerView 自己知道哪一行是新增、
 * 哪一行是移除、动画何时该结束，回收与复位都由框架保证。</p>
 *
 * <p><b>方向</b>：{@link #setDirection(float)} 设置 1 或 -1。
 * 1 = 前进（新行从右滑入、旧行向左滑出），-1 = 返回（方向相反）。</p>
 */
public final class SlideItemAnimator extends SimpleItemAnimator {

    private static final long ADD_MS = 110L;
    private static final long REMOVE_MS = 90L;
    private static final long STEP_MS = 8L;
    private static final int MAX_STAGGER = 10;

    /** 1 = 从右进/向左出；-1 = 从左进/向右出 */
    private float direction = 1f;

    private final List<RecyclerView.ViewHolder> pendingAdds = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> pendingRemoves = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningAdds = new ArrayList<>();
    private final List<RecyclerView.ViewHolder> runningRemoves = new ArrayList<>();

    public SlideItemAnimator() {
        setAddDuration(ADD_MS);
        setRemoveDuration(REMOVE_MS);
        setMoveDuration(ADD_MS);
        setChangeDuration(ADD_MS);
        // 不做 change 动画：目录切换是整表替换，change 与 add/remove 并存时
        // 收尾时序很难保证，直接禁用
        setSupportsChangeAnimations(false);
    }

    /** 切换方向：1 = 进入（从右滑入），-1 = 返回（从左滑入） */
    public void setDirection(float dir) {
        direction = dir >= 0 ? 1f : -1f;
    }

    // ── 增删 ──

    @Override
    public boolean animateRemove(@NonNull RecyclerView.ViewHolder holder) {
        endAnimation(holder);
        pendingRemoves.add(holder);
        return true;
    }

    @Override
    public boolean animateAdd(@NonNull RecyclerView.ViewHolder holder) {
        endAnimation(holder);
        View v = holder.itemView;
        v.setTranslationX(direction * widthOf(v));
        v.setAlpha(0f);
        pendingAdds.add(holder);
        return true;
    }

    @Override
    public void runPendingAnimations() {
        // 逐条 remove(0)，期间被 endAnimation 收尾的条目不会被重复启动
        final long addStart = pendingRemoves.isEmpty() ? 0 : REMOVE_MS / 2;
        int i = 0;
        while (!pendingRemoves.isEmpty()) {
            startRemove(pendingRemoves.remove(0), Math.min(i++, MAX_STAGGER) * STEP_MS);
        }
        i = 0;
        while (!pendingAdds.isEmpty()) {
            startAdd(pendingAdds.remove(0), addStart + Math.min(i++, MAX_STAGGER) * STEP_MS);
        }
    }

    private void startRemove(final RecyclerView.ViewHolder holder, long delay) {
        runningRemoves.add(holder);
        final View v = holder.itemView;
        v.animate()
                .translationX(-direction * widthOf(v))
                .alpha(0f)
                .setDuration(REMOVE_MS)
                .setStartDelay(delay)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (!runningRemoves.remove(holder)) return;  // 已被 endAnimation 收尾
                    v.setAlpha(1f);
                    v.setTranslationX(0f);
                    dispatchRemoveFinished(holder);
                    dispatchAnimationFinished(holder);
                })
                .start();
    }

    private void startAdd(final RecyclerView.ViewHolder holder, long delay) {
        runningAdds.add(holder);
        final View v = holder.itemView;
        v.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(ADD_MS)
                .setStartDelay(delay)
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    if (!runningAdds.remove(holder)) return;
                    v.setAlpha(1f);
                    v.setTranslationX(0f);
                    dispatchAddFinished(holder);
                    dispatchAnimationFinished(holder);
                })
                .start();
    }

    // ── 移动 / 改变 ──

    @Override
    public boolean animateMove(@NonNull RecyclerView.ViewHolder holder,
                               int fromX, int fromY, int toX, int toY) {
        final View v = holder.itemView;
        fromX += (int) v.getTranslationX();
        fromY += (int) v.getTranslationY();
        endAnimation(holder);
        int dx = toX - fromX;
        int dy = toY - fromY;
        if (dx == 0 && dy == 0) {
            dispatchMoveFinished(holder);
            return false;
        }
        if (dx != 0) v.setTranslationX(-dx);
        if (dy != 0) v.setTranslationY(-dy);
        runningMoves.add(holder);
        v.animate()
                .translationX(0f)
                .translationY(0f)
                .setDuration(getMoveDuration())
                .setInterpolator(new DecelerateInterpolator())
                .withEndAction(() -> {
                    runningMoves.remove(holder);
                    dispatchMoveFinished(holder);
                    dispatchAnimationFinished(holder);
                })
                .start();
        return true;
    }

    private final List<RecyclerView.ViewHolder> runningMoves = new ArrayList<>();

    @Override
    public boolean animateChange(@NonNull RecyclerView.ViewHolder oldHolder,
                                 @NonNull RecyclerView.ViewHolder newHolder,
                                 int fromX, int fromY, int toX, int toY) {
        // 内容变化不做额外动画：由 DiffUtil 的 add/remove 覆盖主要场景
        dispatchChangeFinished(oldHolder, true);
        if (newHolder != oldHolder) dispatchChangeFinished(newHolder, false);
        return false;
    }

    // ── 收尾 ──

    @Override
    public void endAnimation(@NonNull RecyclerView.ViewHolder item) {
        final View v = item.itemView;
        v.animate().cancel();
        boolean ended = false;
        if (pendingAdds.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchAddFinished(item);
            ended = true;
        }
        if (pendingRemoves.remove(item)) {
            dispatchRemoveFinished(item);
            ended = true;
        }
        if (runningAdds.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchAddFinished(item);
            ended = true;
        }
        if (runningRemoves.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchRemoveFinished(item);
            ended = true;
        }
        if (runningMoves.remove(item)) {
            v.setTranslationY(0f);
            dispatchMoveFinished(item);
            ended = true;
        }
        // ⚠ 只有真的结束了一个动画才能派发 animationFinished。
        // 无条件派发会让 RecyclerView 认为该 holder 已收尾（从 hidden 列表移除），
        // 随后 layout 时 attach 一个未 detach 的 child：
        // 「Called attach on a child which is not detached」崩溃。
        if (ended) dispatchAnimationFinished(item);
    }

    @Override
    public void endAnimations() {
        while (!pendingRemoves.isEmpty()) {
            dispatchRemoveFinished(pendingRemoves.remove(0));
        }
        while (!pendingAdds.isEmpty()) {
            RecyclerView.ViewHolder h = pendingAdds.remove(0);
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchAddFinished(h);
        }
        while (!runningRemoves.isEmpty()) {
            RecyclerView.ViewHolder h = runningRemoves.remove(0);
            h.itemView.animate().cancel();
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchRemoveFinished(h);
        }
        while (!runningAdds.isEmpty()) {
            RecyclerView.ViewHolder h = runningAdds.remove(0);
            h.itemView.animate().cancel();
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchAddFinished(h);
        }
        while (!runningMoves.isEmpty()) {
            RecyclerView.ViewHolder h = runningMoves.remove(0);
            h.itemView.animate().cancel();
            h.itemView.setTranslationY(0f);
            dispatchMoveFinished(h);
        }
        dispatchAnimationsFinished();
    }

    @Override
    public boolean isRunning() {
        return !pendingAdds.isEmpty() || !pendingRemoves.isEmpty()
                || !runningAdds.isEmpty() || !runningRemoves.isEmpty()
                || !runningMoves.isEmpty();
    }

    private static int widthOf(View v) {
        int w = v.getRootView().getWidth();
        return w > 0 ? w : 1080;
    }
}
