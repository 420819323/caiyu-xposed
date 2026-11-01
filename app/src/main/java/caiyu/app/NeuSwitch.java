package caiyu.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.OvershootInterpolator;
import android.animation.ValueAnimator;

/**
 * v1.3.9 新拟物拨动开关（soft UI）
 *
 * 规格：
 *   - 轨道凹陷（inset 暗/亮双向阴影），圆角正圆
 *   - 旋钮正圆凸起（左上亮 / 右下暗阴影）
 *   - 切换带吸附与回弹（OvershootInterpolator，220ms）
 *   - 开启：指示灯亮起（钴蓝 #2F4BD0），轨道带蓝调
 *   - 关闭：指示灯灭（灰），轨道纯色
 */
public class NeuSwitch extends View {

    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect = new RectF();
    private boolean on = false;
    private float progress = 0f;          // 0=关 1=开
    private float downX = 0f;
    private boolean dragging = false;
    private OnToggleListener listener;

    public interface OnToggleListener {
        void onToggled(boolean on);
    }

    public NeuSwitch(Context c) {
        super(c);
        init();
    }

    public NeuSwitch(Context c, AttributeSet a) {
        super(c, a);
        init();
    }

    private void init() {
        setLayerType(View.LAYER_TYPE_SOFTWARE, null);   // 允许 setShadowLayer
        setClickable(true);
        setFocusable(true);
    }

    public void setOnToggleListener(OnToggleListener l) {
        this.listener = l;
    }

    public boolean isOn() {
        return on;
    }

    public void setOn(boolean v, boolean animate) {
        on = v;
        if (animate) {
            animateTo(v ? 1f : 0f);
        } else {
            progress = v ? 1f : 0f;
            invalidate();
        }
    }

    private void animateTo(final float target) {
        ValueAnimator va = ValueAnimator.ofFloat(progress, target);
        va.setDuration(220);
        va.setInterpolator(new OvershootInterpolator(2.2f));   // 轻微回弹
        va.addUpdateListener(new ValueAnimator.AnimatorUpdateListener() {
            @Override
            public void onAnimationUpdate(ValueAnimator a) {
                progress = (Float) a.getAnimatedValue();
                invalidate();
            }
        });
        va.start();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                dragging = true;
                setPressed(true);
                return true;
            case MotionEvent.ACTION_MOVE:
                if (dragging && Math.abs(e.getX() - downX) > 12) {
                    // 横向滑动吸附
                    float target = e.getX() > getWidth() / 2f ? 1f : 0f;
                    if (target != progress) {
                        animateTo(target);
                    }
                    dragging = false;
                }
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                setPressed(false);
                if (dragging) {
                    boolean v = !on;
                    on = v;
                    animateTo(v ? 1f : 0f);
                    if (listener != null) listener.onToggled(v);
                }
                dragging = false;
                return true;
            default:
                return super.onTouchEvent(e);
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        float w = getWidth();
        float h = getHeight();
        float r = h / 2f;
        float pad = h * 0.12f;

        // ① 轨道(凹陷): 暗影在下左, 亮影在上右
        rect.set(pad, pad, w - pad, h - pad);
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getResources().getColor(R.color.neu_press_track));
        paint.setShadowLayer(h * 0.12f, -h * 0.05f, -h * 0.05f, 0xFFFFFFFF);
        c.drawRoundRect(rect, r, r, paint);
        paint.clearShadowLayer();

        // ② 轨道内侧暗边(凹陷感)
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(Math.max(1f, h * 0.03f));
        paint.setColor(0x22D6C8BD);
        c.drawRoundRect(rect, r, r, paint);

        // ③ 开启时的蓝调
        if (progress > 0.01f) {
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb((int) (40 * progress), 0x2F, 0x4B, 0xD0));
            c.drawRoundRect(rect, r, r, paint);
        }

        // ④ 旋钮(正圆凸起)
        float knobR = h * 0.34f;
        float cx = rect.left + knobR + (rect.width() - knobR * 2) * progress;
        float cy = rect.centerY();
        paint.setStyle(Paint.Style.FILL);
        paint.setColor(getResources().getColor(R.color.neu_bg));
        paint.setShadowLayer(h * 0.14f, h * 0.06f, h * 0.06f, 0xFFD6C8BD);   // 右下暗影
        c.drawCircle(cx, cy, knobR, paint);
        paint.setShadowLayer(h * 0.14f, -h * 0.06f, -h * 0.06f, 0xFFFFFFFF); // 左上亮影
        c.drawCircle(cx, cy, knobR, paint);
        paint.clearShadowLayer();

        // ⑤ 指示灯(正圆, 开启亮钴蓝)
        float lampR = h * 0.09f;
        float lx = rect.right - lampR * 1.4f;
        float ly = rect.centerY();
        if (progress > 0.01f) {
            paint.setColor(Color.argb((int) (255 * progress), 0x2F, 0x4B, 0xD0));
            paint.setShadowLayer(lampR * 1.2f, 0, 0, Color.argb((int) (120 * progress), 0x2F, 0x4B, 0xD0));
        } else {
            paint.setColor(0xFFCFC4BA);
            paint.clearShadowLayer();
        }
        c.drawCircle(lx, ly, lampR, paint);
        paint.clearShadowLayer();
    }
}
