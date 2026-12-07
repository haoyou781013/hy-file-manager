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

    private static final long ADD_MS = 150L;
    private static final long REMOVE_MS = 130L;
    private static final long STEP_MS = 12L;
    private static final int MAX_STAGGER = 12;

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
        final List<RecyclerView.ViewHolder> removes = new ArrayList<>(pendingRemoves);
        final List<RecyclerView.ViewHolder> adds = new ArrayList<>(pendingAdds);
        pendingRemoves.clear();
        pendingAdds.clear();

        for (int i = 0; i < removes.size(); i++) {
            startRemove(removes.get(i), Math.min(i, MAX_STAGGER) * STEP_MS);
        }
        // 新增在移除之后稍晚开始：视觉上「旧行先退，新行再进」
        final long addStart = removes.isEmpty() ? 0 : REMOVE_MS / 2;
        for (int i = 0; i < adds.size(); i++) {
            startAdd(adds.get(i), addStart + Math.min(i, MAX_STAGGER) * STEP_MS);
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
                    v.setAlpha(1f);
                    v.setTranslationX(0f);
                    runningRemoves.remove(holder);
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
                    v.setAlpha(1f);
                    v.setTranslationX(0f);
                    runningAdds.remove(holder);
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
        if (pendingAdds.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchAddFinished(item);
        }
        if (pendingRemoves.remove(item)) {
            dispatchRemoveFinished(item);
        }
        if (runningAdds.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchAddFinished(item);
        }
        if (runningRemoves.remove(item)) {
            v.setAlpha(1f);
            v.setTranslationX(0f);
            dispatchRemoveFinished(item);
        }
        if (runningMoves.remove(item)) {
            v.setTranslationY(0f);
            dispatchMoveFinished(item);
        }
        dispatchAnimationFinished(item);
    }

    @Override
    public void endAnimations() {
        for (RecyclerView.ViewHolder h : new ArrayList<>(pendingRemoves)) {
            dispatchRemoveFinished(h);
        }
        for (RecyclerView.ViewHolder h : new ArrayList<>(pendingAdds)) {
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchAddFinished(h);
        }
        for (RecyclerView.ViewHolder h : new ArrayList<>(runningRemoves)) {
            h.itemView.animate().cancel();
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchRemoveFinished(h);
        }
        for (RecyclerView.ViewHolder h : new ArrayList<>(runningAdds)) {
            h.itemView.animate().cancel();
            h.itemView.setAlpha(1f);
            h.itemView.setTranslationX(0f);
            dispatchAddFinished(h);
        }
        for (RecyclerView.ViewHolder h : new ArrayList<>(runningMoves)) {
            h.itemView.animate().cancel();
            h.itemView.setTranslationY(0f);
            dispatchMoveFinished(h);
        }
        pendingAdds.clear();
        pendingRemoves.clear();
        runningAdds.clear();
        runningRemoves.clear();
        runningMoves.clear();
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
