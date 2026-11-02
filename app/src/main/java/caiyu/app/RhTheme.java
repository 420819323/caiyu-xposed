package caiyu.app;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONObject;

/**
 * v1.3.2 主题管理（RhTheme）：
 *  - 主题模式：auto（跟随时间 6:00-18:30 浅色 / 其余深色）、light、dark
 *  - 自定义背景颜色：用户任选色值替换 bg_blobs 底色（叠加在光斑图之下）
 *  - 深色模式：反转页面底色 + 卡面/文字对比度（玻璃卡改为深色半透 + 亮字）
 *
 * 持久化：SP "config"（themeMode: auto|light|dark；themeBgColor: #RRGGBB|""）
 * 模块侧（引擎）不受影响：主题纯 UI 层。
 */
public final class RhTheme {

    private RhTheme() {}

    public static final String MODE_AUTO = "auto";
    public static final String MODE_LIGHT = "light";
    public static final String MODE_DARK = "dark";
    public static final String MODE_BLACK = "black";   // v1.3.5 纯黑高对比主题
    public static final String MODE_MECHA = "mecha";   // v1.3.5 机甲风格（灰暗云层+高对比）

    // v1.3.5 机甲配色（钢青+琥珀 HUD）
    static final int MECHA_GLASS_FILL = 0xFFF2E8E0;   // v1.3.9 新拟物暖米白
    static final int MECHA_GLASS_STROKE = 0x4D4FC3F7;
    static final int MECHA_TEXT_MAIN = 0xFF23201D;
    static final int MECHA_TEXT_SUB = 0xFF6E655E;

    /** 机甲风格开关（SP mechaOn，默认开=本次改版全局生效） */
    public static boolean mechaOn(Context c) {
        return sp(c).getBoolean("mechaOn", true);
    }

    public static void setMechaOn(Context c, boolean on) {
        sp(c).edit().putBoolean("mechaOn", on).apply();
        invalidate();
    }

    /* 深色模式色板（对比度对齐 WCAG AA：正文 ≥4.5:1） */
    // v1.3.9 模块统一浅色新拟物: 背景已改暖米白, 深色色板的浅字会看不清
    static final int DARK_PAGE_BG = 0xFFF2E8E0;
    static final int DARK_GLASS_FILL = 0xB21E2126;   // 深色玻璃面
    static final int DARK_GLASS_STROKE = 0x33FFFFFF; // 暗发丝描边
    static final int DARK_TEXT_MAIN = 0xFF23201D;
    static final int DARK_TEXT_SUB = 0xFF6E655E;
    static final int DARK_CARD_DIALOG = 0xFF1E2126;
    // v1.3.5 纯黑高对比主题（BLACK）：
    static final int BLACK_PAGE_BG = 0xFF000000;       // 纯黑页
    static final int BLACK_GLASS_FILL = 0xE60A0A0C;    // 近黑玻璃面
    static final int BLACK_GLASS_STROKE = 0x55FFFFFF;  // 更亮描边
    static final int BLACK_TEXT_MAIN = 0xFFFFFFFF;     // 纯白主字
    static final int BLACK_TEXT_SUB = 0xFFC8CDD4;      // 亮银副字（对比度 ~11:1）

    private static Boolean sDarkCache;

    /** 当前是否深色（按 SP 模式；auto 按 6:00-18:30 浅色判定） */
    public static boolean isDark(Context c) {
        if (sDarkCache != null) return sDarkCache;
        String mode = mode(c);
        if (mechaOn(c)) return true;   // v1.3.5 机甲风格恒暗底
        boolean dark;
        if (MODE_LIGHT.equals(mode)) dark = false;
        else if (MODE_DARK.equals(mode)) dark = true;
        else if (MODE_BLACK.equals(mode)) dark = true;
        else {
            java.util.Calendar cal = java.util.Calendar.getInstance();
            int h = cal.get(java.util.Calendar.HOUR_OF_DAY);
            int m = cal.get(java.util.Calendar.MINUTE);
            double t = h + m / 60.0;
            dark = !(t >= 6.0 && t < 18.5); // 6:00-18:30 浅色，其余深色
        }
        sDarkCache = dark;
        return dark;
    }

    /** 主题/背景改动后调用：清缓存（下次 isDark 重算） */
    public static void invalidate() {
        sDarkCache = null;
    }

    public static String mode(Context c) {
        return sp(c).getString("themeMode", MODE_AUTO);
    }

    public static void setMode(Context c, String mode) {
        sp(c).edit().putString("themeMode", mode).apply();
        invalidate();
    }

    /** 自定义背景色（"" = 默认光斑图） */
    public static String bgColor(Context c) {
        return sp(c).getString("themeBgColor", "");
    }

    public static void setBgColor(Context c, String colorHex) {
        sp(c).edit().putString("themeBgColor", colorHex == null ? "" : colorHex).apply();
    }

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("config", Context.MODE_PRIVATE);
    }

    /* ==================== 应用到界面 ==================== */

    /**
     * 把主题应用到 MainActivity 根视图：
     *  - 根/页面底色：深色时 DARK_PAGE_BG（或自定义色），浅色时透明（bg_blobs 显示）
     *  - bg_glass 卡：深色时换深色面（遍历同背景 drawable 的 ViewGroup 着色）
     *  - 主/副文字：深色换亮色
     * 自定义背景色优先于 bg_blobs：设置后 ImageView 换成纯色。
     */
    public static void apply(final Activity act) {
        try {
            View root = act.findViewById(android.R.id.content);
            if (root == null) return;
            boolean dark = isDark(act);
            boolean black = MODE_BLACK.equals(mode(act));

            // 1. 自定义背景色（优先）
            View bgLayer = ((View) root).findViewWithTag("themeBg");
            String bg = bgColor(act);
            if (bgLayer instanceof android.widget.ImageView) {
                android.widget.ImageView iv = (android.widget.ImageView) bgLayer;
                if (bg != null && bg.matches("#[0-9A-Fa-f]{6}")) {
                    try {
                        iv.setColorFilter(Color.parseColor(bg));
                        iv.setImageAlpha(255);
                    } catch (Throwable ignored) {
                    }
                } else {
                    iv.clearColorFilter();
                }
            }

            // 2. 深色/纯黑：遍历着色（玻璃卡/文字/分隔线）
            if (dark) {
                android.graphics.drawable.Drawable glassRef = act.getDrawable(R.drawable.bg_glass);
                tintTree((android.view.ViewGroup) root, glassRef, black);
            }
            if (black) {
                // 纯黑页背景
                try {
                    View decor = act.getWindow().getDecorView();
                    decor.setBackgroundColor(BLACK_PAGE_BG);
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 深色遍历着色：玻璃卡换深色面、主/副文字换亮色 */
    private static void tintTree(android.view.ViewGroup vg, android.graphics.drawable.Drawable glassRef, boolean black) {
        for (int i = 0; i < vg.getChildCount(); i++) {
            View v = vg.getChildAt(i);
            if (v instanceof TextView) {
                TextView tv = (TextView) v;
                int cur = tv.getCurrentTextColor();
                // 主文字（原 #17181C 系）→ 亮；副文字（#8A8B92 系）→ 暗亮
                boolean mecha = black || mechaOn(((android.view.View) vg).getContext());
                if (isNear(cur, 0xFF17181C, 40) || isNear(cur, 0xFF2A2E35, 40) || isNear(cur, 0xFF3C3F45, 40)) {
                    tv.setTextColor(black ? BLACK_TEXT_MAIN : (mecha ? MECHA_TEXT_MAIN : DARK_TEXT_MAIN));
                } else if (isNear(cur, 0xFF8A8B92, 40) || isTranslucentSub(cur)) {
                    tv.setTextColor(black ? BLACK_TEXT_SUB : (mecha ? MECHA_TEXT_SUB : DARK_TEXT_SUB));
                }
            } else if (v instanceof android.view.ViewGroup) {
                // 玻璃卡识别：与 bg_glass 同 constant state（aapt2 同资源共享）
                android.graphics.drawable.Drawable bg = v.getBackground();
                if (bg != null && glassRef != null
                        && bg.getConstantState() != null
                        && bg.getConstantState().equals(glassRef.getConstantState())) {
                    android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
                    boolean mecha2 = mechaOn(((android.view.View) vg).getContext());
                    d.setCornerRadius(dp(v, mecha2 ? 4 : 18));   // 机甲=小圆角硬朗
                    d.setColor(black ? BLACK_GLASS_FILL : (mecha2 ? MECHA_GLASS_FILL : DARK_GLASS_FILL));
                    d.setStroke(1, black ? BLACK_GLASS_STROKE : (mecha2 ? MECHA_GLASS_STROKE : DARK_GLASS_STROKE));
                    v.setBackground(d);
                }
                tintTree((android.view.ViewGroup) v, glassRef, black);
            }
        }
    }

    /** 深色玻璃替换：给 bg_glass 容器打 tag 后调用（XML 加 android:tag="glassBg" 的容器统一换色） */
    public static void tintGlass(View v, boolean dark) {
        if (v == null) return;
        if (dark) {
            android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
            d.setCornerRadius(dp(v, 18));
            d.setColor(DARK_GLASS_FILL);
            d.setStroke(1, DARK_GLASS_STROKE);
            v.setBackground(d);
        }
        // 浅色不回写（保留原 bg_glass）；退出深色需重建视图（MainActivity recreate）
    }

    /** 深色下 RhUiMatrix 动态玻璃卡（glassify 画的）统一换深色面；磁贴构建完成后调用 */
    public static void tintDynamicGlass(View v) {
        if (v == null || !isDark(v.getContext())) return;
        if (v instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) v;
            // RhUiMatrix glassify 用 1px GLASS_STROKE 描边 + 半透白面——按背景非空即换（动态构建区全部是玻璃卡/按钮）
            android.graphics.drawable.Drawable bg = v.getBackground();
            if (bg instanceof android.graphics.drawable.GradientDrawable
                    && !(v instanceof android.widget.Button)
                    && !(v instanceof android.widget.Switch)) {
                android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
                d.setCornerRadius(dp(v, 18));
                d.setColor(DARK_GLASS_FILL);
                d.setStroke(1, DARK_GLASS_STROKE);
                v.setBackground(d);
            }
            for (int i = 0; i < ll.getChildCount(); i++) tintDynamicGlass(ll.getChildAt(i));
        }
    }

    private static boolean isNear(int color, int target, int tol) {
        return Math.abs(Color.red(color) - Color.red(target)) <= tol
                && Math.abs(Color.green(color) - Color.green(target)) <= tol
                && Math.abs(Color.blue(color) - Color.blue(target)) <= tol;
    }

    /** 半透副文字识别（如 #6617181C 系 kicker）：RGB 接近主文字色即视为副文字 */
    private static boolean isTranslucentSub(int color) {
        int a = Color.alpha(color);
        if (a <= 0 || a >= 0xFF) return false;
        int r = Color.red(color), g = Color.green(color), b = Color.blue(color);
        return Math.abs(r - 0x17) <= 40 && Math.abs(g - 0x18) <= 40 && Math.abs(b - 0x1C) <= 40;
    }

    private static int dp(View v, int val) {
        return (int) (val * v.getResources().getDisplayMetrics().density + 0.5f);
    }
}
