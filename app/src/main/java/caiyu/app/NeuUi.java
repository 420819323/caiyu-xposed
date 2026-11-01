package caiyu.app;

import android.animation.ObjectAnimator;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;

/**
 * v1.3.9 新拟物交互工具
 *   - 悬停：轻微浮起（translationY -2dp）
 *   - 按下：外阴影转内阴影并下沉 2dp
 *   - 松手：回弹（OvershootInterpolator，180ms）
 */
public final class NeuUi {

    private NeuUi() { }

    /** 给键帽控件挂上"浮起/下沉/回弹"交互 */
    public static void keycap(final View v) {
        try {
            if (v == null) return;
            final float dp = v.getResources().getDisplayMetrics().density;
            v.setOnTouchListener(new View.OnTouchListener() {
                @Override
                public boolean onTouch(View view, MotionEvent e) {
                    switch (e.getActionMasked()) {
                        case MotionEvent.ACTION_DOWN:
                            sink(view, dp);
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            rise(view, dp);
                            if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                                view.performClick();
                            }
                            return true;
                        default:
                            return false;
                    }
                }
            });
            // 悬停浮起(鼠标/触控板)
            try {
                v.setOnHoverListener(new View.OnHoverListener() {
                    @Override
                    public boolean onHover(View view, MotionEvent e) {
                        ObjectAnimator a = ObjectAnimator.ofFloat(view, "translationY",
                                e.getAction() == MotionEvent.ACTION_HOVER_ENTER ? -2f * dp : 0f);
                        a.setDuration(180);
                        a.setInterpolator(new OvershootInterpolator(1.8f));
                        a.start();
                        return false;
                    }
                });
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 下沉 2dp（配合 inset 背景 = 内阴影） */
    public static void sink(View v, float dp) {
        try {
            v.animate().cancel();
            v.setTranslationY(2f * dp);
            v.setElevation(0f);
            v.setBackgroundResource(R.drawable.bg_neu_inset);
        } catch (Throwable ignored) {
        }
    }

    /** 浮起回弹 */
    public static void rise(View v, float dp) {
        try {
            ObjectAnimator a = ObjectAnimator.ofFloat(v, "translationY", 0f);
            a.setDuration(200);
            a.setInterpolator(new OvershootInterpolator(2.4f));
            a.start();
            v.setElevation(3f * dp);
            v.setBackgroundResource(R.drawable.bg_neu_key);
        } catch (Throwable ignored) {
        }
    }

    /** 菜单项：当前项保持按下态(凹陷) + 蓝色指示灯 */
    public static void menuState(View item, View lamp, boolean current) {
        try {
            if (item != null) {
                item.setSelected(current);
                item.setBackgroundResource(current ? R.drawable.bg_neu_inset : R.drawable.bg_neu_tab);
            }
            if (lamp != null) {
                lamp.setSelected(current);
                lamp.setAlpha(current ? 1f : 0.35f);
            }
        } catch (Throwable ignored) {
        }
    }
}
