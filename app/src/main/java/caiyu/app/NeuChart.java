package caiyu.app;

import android.animation.ValueAnimator;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.widget.TextView;

/**
 * v1.3.9 图表灰度 <-> 彩色 渐变
 *
 * 规格：开启后图表由灰度渐变为彩色；关闭时反向渐暗。
 * 实现：
 *   - 文字(TextView)：用 ColorMatrix 对当前文字色做饱和度插值 -> 灰度色
 *   - 背景(Drawable)：挂 ColorMatrixColorFilter
 *   动画 240ms，结束带轻微回弹。
 */
public final class NeuChart {

    private NeuChart() { }

    private static final ColorMatrix SAT = new ColorMatrix();


    /** 简单实现: 直接用 HSL 饱和度换算 */
    private static int applySat(int color, float sat) {
        try {
            float[] hsv = new float[3];
            android.graphics.Color.colorToHSV(color, hsv);
            hsv[1] = hsv[1] * sat;
            return android.graphics.Color.HSVToColor(hsv);
        } catch (Throwable t) {
            return color;
        }
    }

    /** 对目标 View 设置饱和度(0=灰度, 1=原色) */
    public static void setSaturation(View v, float sat) {
        try {
            if (v == null) return;
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                int base = tv.getTag() instanceof Integer ? (Integer) tv.getTag() : tv.getCurrentTextColor();
                if (!(tv.getTag() instanceof Integer)) {
                    tv.setTag(Integer.valueOf(base));
                }
                tv.setTextColor(applySat(base, sat));
            } else {
                Drawable d = v.getBackground();
                if (d != null) {
                    SAT.setSaturation(sat);
                    d.setColorFilter(new ColorMatrixColorFilter(SAT));
                    d.invalidateSelf();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 动画到目标状态(彩色=true) */
    public static void animateTo(final View v, final boolean color, boolean animate) {
        try {
            if (v == null) return;
            final float from = color ? 0f : 1f;
            final float to = color ? 1f : 0f;
            if (!animate) {
                setSaturation(v, to);
                return;
            }
            ValueAnimator va = ValueAnimator.ofFloat(from, to);
            va.setDuration(240);
            va.setInterpolator(new android.view.animation.OvershootInterpolator(1.4f));
            va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
                @Override
                public void onAnimationUpdate(ValueAnimator a) {
                    setSaturation(v, (Float) a.getAnimatedValue());
                }
            });
            va.start();
        } catch (Throwable ignored) {
        }
    }
}
