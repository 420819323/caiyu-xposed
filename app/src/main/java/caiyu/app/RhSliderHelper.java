package caiyu.app;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.InputDevice;
import android.view.MotionEvent;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * v1.2.2 闲鱼滑块自动过验证：
 * 阿里系滑块（mosgram/nocaptcha/nc）本质是弹出 H5 WebView 容器。方案（无 root、无 UiAutomation 依赖）：
 *  1) hook android.webkit.WebView.loadUrl + com.tencent.smtt.sdk.WebView.loadUrl（X5 兜底）
 *     —— URL 命中 punish/captcha/nc → 进入 30s 观察窗；
 *  2) 每 700ms 扫前台 Activity 视树找 WebView，URL 命中即往里钻：
 *     a) JS 层：main + 同源 iframe 里找 .btn_slide / #nc_1_n1z，取调度矩形；
 *        若 window.nc.verify 存在直接调（新版 nc 自带自动化轨道动画）；
 *     b) 原生层：按 JS 返回的 css 矩形 → view 像素缩放（wv.width / clientWidth），
 *        dispatchTouchEvent 造一段 22 步的拟人滑动轨迹（起点/终点带随机抖动）。
 *  3) 25s 未过 → 停手打日志（不吞验证框，用户手动滑兜底）。
 */
public final class RhSliderHelper {

    private RhSliderHelper() {}

    private static volatile boolean armed = false;
    private static volatile boolean watching = false;
    private static volatile long startedAt = 0L;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** 已尝试 poke 次数（>4 则本窗口放弃，等用户） */
    private static volatile int pokes = 0;
    /** v1.3.8 滑块尝试计数(用于重试与冷却) */
    private static volatile int trySeq = 0;
    private static volatile long lastFailAt = 0L;

    public static void hook(ClassLoader cl, Context appCtx) {
        if (armed) return;
        armed = true;
        // 系统 WebView
        try {
            Class<?> wv = android.webkit.WebView.class;
            XposedBridge.hookAllMethods(wv, "loadUrl", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    onUrl(String.valueOf(param.args[0]));
                }
            });
        } catch (Throwable t) {
            log("[slider] system webview hook FAILED: " + t);
        }
        // X5 兼容（闲鱼国内包内含腾讯 X5 的可能性）
        try {
            Class<?> x5 = XposedHelpers.findClass("com.tencent.smtt.sdk.WebView", cl);
            XposedBridge.hookAllMethods(x5, "loadUrl", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    onUrl(String.valueOf(param.args[0]));
                }
            });
        } catch (Throwable ignored) {
        }
        log("[slider] webview hooks armed");
    }

    private static void onUrl(String url) {
        try {
            if (url == null || url.length() < 4) return;
            if (url.contains("punish") || url.contains("captcha") || url.contains("nocaptcha")
                    || url.contains("x5validate") || url.contains("/nc/")
                    || url.contains("aliyuncs") && url.contains("verify")
                    || url.contains("mosgram")) {
                if (!watching) {
                    log("[slider] captcha webview detected: " + url);
                    startWatch();
                } else {
                    startedAt = System.currentTimeMillis(); // 网址刷新时刷新观察窗
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static void startWatch() {
        watching = true;
        pokes = 0;
        startedAt = System.currentTimeMillis();
        MAIN.removeCallbacks(WATCH_RUN);
        MAIN.postDelayed(WATCH_RUN, 900);
    }

    private static final Runnable WATCH_RUN = new Runnable() {
        @Override public void run() {
            if (!watching) return;
            try {
                if (System.currentTimeMillis() - startedAt > 30000L || pokes > 4) {
                    log("[slider] watchdog done (pokes=" + pokes + "), leave to user");
                    watching = false;
                    return;
                }
                boolean poked = tryPoke();
                if (poked) {
                    pokes++;
                    MAIN.postDelayed(this, 2500);  // 等 nc 上报轨迹后复查是否仍弹框
                } else {
                    MAIN.postDelayed(this, 700);   // 没找到，继续扫
                }
            } catch (Throwable t) {
                watching = false;
                log("[slider] watch err " + t);
            }
        }
    };

    private static boolean tryPoke() {
        Activity act = currentForegroundActivity();
        if (act == null) return false;
        return scanAndPoke(act.getWindow().getDecorView(), 0);
    }

    /** ActivityThread.mActivities 里找当前未 paused 的 Activity（Xposed 进程内反射） */
    private static Activity currentForegroundActivity() {
        try {
            Object at = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", Activity.class.getClassLoader()),
                    "currentActivityThread");
            Object table = at == null ? null : XposedHelpers.getObjectField(at, "mActivities");
            if (!(table instanceof java.util.Map)) return null;
            for (Object v : ((java.util.Map<?, ?>) table).values()) {
                try {
                    Object r = XposedHelpers.getObjectField(v, "activity");
                    if (r == null) continue;
                    Object fin = XposedHelpers.getObjectField(r, "mFinished");
                    Object pau = XposedHelpers.getObjectField(v, "paused");
                    if (Boolean.TRUE.equals(fin)) continue;
                    if (Boolean.TRUE.equals(pau)) continue;
                    return (Activity) r;
                } catch (Throwable ignored) {
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean scanAndPoke(View v, int depth) {
        if (depth > 16 || v == null) return false;
        try {
            String cls = v.getClass().getName();
            boolean isWeb = v instanceof android.webkit.WebView
                    || cls.contains("WebView") || cls.contains("webview")
                    || cls.contains("smtt.sdk");
            if (isWeb) {
                String u = "";
                try {
                    Object url = XposedHelpers.callMethod(v, "getUrl");
                    u = url == null ? "" : String.valueOf(url);
                } catch (Throwable ignored) {
                }
                if (u.contains("punish") || u.contains("captcha") || u.contains("nocaptcha")
                        || u.contains("x5validate") || u.contains("/nc/")
                        || u.contains("mosgram") || u.contains("aliyun")) {
                    log("[slider] found captcha webview, url=" + u);
                    return pokeWebView(v);
                }
            }
            if (v instanceof ViewGroup || cls.contains("Layout")) {
                ViewGroup g = (ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    if (scanAndPoke(g.getChildAt(i), depth + 1)) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 1) JS 找滑块 tnfy 位置（main + 同源 iframes）→ 2) 原生 MotionEvent 拖轨 */
    private static final String JS_PROBE =
            "javascript:(function(){"
            + "var find=function(doc){"
            + " var sel=['#nc_1_n1z','.btn_slide','#nc_1_n1t .btn_slide','[data-nc-role=\"slider-btn\"]',"
            + "'.nc-lang-cnt','#nocaptcha .nc-container','#aliyunCaptcha-sliding'];"
            + " for(var i=0;i<sel.length;i++){var e=doc.querySelector(sel[i]);"
            + "  if(e && e.getBoundingClientRect){var r=e.getBoundingClientRect();"
            + "   if(r.width>10 && r.height>10){"
            + "    var track=e.parentElement?e.parentElement.getBoundingClientRect():r;"
            + "    return {x:r.left+doc.defaultView.pageXOffset,y:r.top+doc.defaultView.pageYOffset,"
            + "     w:r.width,h:r.height,vw:doc.documentElement.clientWidth,vh:doc.documentElement.clientHeight,"
            + "     tx:track.left+doc.defaultView.pageXOffset,tw:track.width};}"
            + "  }} return null;};"
            + " var hit=find(document);"
            + " if(!hit){var fs=document.querySelectorAll('iframe');"
            + "  for(var j=0;j<fs.length;j++){try{var d=fs[j].contentDocument;"
            + "   if(d){hit=find(d); if(hit) break;}}catch(e){}}}"
            + " if(!hit){try{var nc=window.nc||window.___nc||window.NCApp;"
            + "  if(nc&&nc.verify){nc.verify(function(){});return 'nc-called';}}catch(e){}}"
            + " return hit?JSON.stringify(hit):'none';})()";

    /** 灵活版 dispatch：既有 android.webkit.WebView 也有 X5，统一反射 */
    private static boolean pokeWebView(final View wv) {
        try {
            MHandle.cb = new MCallback() {
                @Override public void onProbe(String json) {
                    try {
                        log("[slider] probe=" + json);
                        if (json == null || json.startsWith("none") || json.startsWith("nc-called")
                                || json.startsWith("e:")) return;
                        applySwipe(wv, json);
                    } catch (Throwable t) {
                        log("[slider] apply err " + t);
                    }
                }
            };
            // 切回 UI 线程执行 evaluateJavascript
            wv.post(new Runnable() {
                @Override public void run() {
                    try {
                        MHandle.eval(wv, JS_PROBE);
                    } catch (Throwable t) {
                        log("[slider] eval err " + t);
                    }
                }
            });
            return true;
        } catch (Throwable t) {
            log("[slider] poke err " + t);
            return false;
        }
    }

    private interface MCallback { void onProbe(String json); }

    /** 反射进程间兼容的 WebView 助手：android.webkit / 腾讯 X5 双轨 */
    private static final class MHandle {
        static volatile MCallback cb;
        static void eval(View wv, String js) throws Throwable {
            String cls = wv.getClass().getName();
            if (cls.contains("smtt")) {
                // X5: evaluateJavascript(String, ValueCallback)
                try {
                    java.lang.reflect.Method m = wv.getClass()
                            .getMethod("evaluateJavascript", String.class, Class.forName("com.tencent.smtt.sdk.ValueCallback"));
                    m.invoke(wv, js, proxyX5Callback());
                } catch (Throwable t) {
                    // 兜底仍走 loadUrl（回调丢但结果会写进 page）
                    java.lang.reflect.Method m2 = wv.getClass().getMethod("loadUrl", String.class);
                    m2.invoke(wv, js);
                }
            } else {
                String r = (String) wv.getClass()
                        .getMethod("evaluateJavascript", String.class,
                                Class.forName("android.webkit.ValueCallback"))
                        .invoke(wv, js, proxyWebCallback());
                if (r != null && cb != null) cb.onProbe(r);
            }
        }
        private static Object proxyWebCallback() {
            try {
                Class<?> cbCls = Class.forName("android.webkit.ValueCallback");
                return java.lang.reflect.Proxy.newProxyInstance(
                        cbCls.getClassLoader(), new Class<?>[]{cbCls},
                        new java.lang.reflect.InvocationHandler() {
                            @Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                                if (a != null && a.length > 0 && a[0] instanceof String && cb != null) {
                                    cb.onProbe((String) a[0]);
                                }
                                return null;
                            }
                        });
            } catch (Throwable t) {
                return null;
            }
        }
        private static Object proxyX5Callback() {
            try {
                Class<?> cbCls = Class.forName("com.tencent.smtt.sdk.ValueCallback");
                return java.lang.reflect.Proxy.newProxyInstance(
                        cbCls.getClassLoader(), new Class<?>[]{cbCls},
                        new java.lang.reflect.InvocationHandler() {
                            @Override public Object invoke(Object p, java.lang.reflect.Method m, Object[] a) {
                                if (a != null && a.length > 0 && a[0] instanceof String && cb != null) {
                                    cb.onProbe((String) a[0]);
                                }
                                return null;
                            }
                        });
            } catch (Throwable t) {
                return null;
            }
        }
    }

    /** css 局部矩形 → view 像素化 + 22 步拟人滑动轨（含速度起伏 + 落点抖动） */
    private static void applySwipe(View wv, String json) {
        try {
            org.json.JSONObject j = new org.json.JSONObject(trimResp(json));
            float viewW = wv.getWidth() > 0 ? wv.getWidth() : j.getInt("vw");
            float scale = viewW / j.getInt("vw");
            float bx = j.getInt("x") * scale + j.getInt("w") * scale * 0.5f;
            float by = (j.getInt("y") * scale) + (j.getInt("h") * scale * 0.5f);
            float ex = j.getInt("tx") * scale + j.getInt("tw") * scale * 0.92f;  // 终点回缩 8% 匀速带感稳妥

            long base = android.os.SystemClock.uptimeMillis();
            MotionEvent down = MotionEvent.obtain(base, base, MotionEvent.ACTION_DOWN, bx, by, 0);
            down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            wv.dispatchTouchEvent(down);
            down.recycle();
            // v1.3.8 拟人增强: 步数/时长随机化 + 过冲回弹(滑过头再回落一点, 真实用户行为)
            int steps = 20 + (int) (Math.random() * 10);          // 20~29 步
            long durMs = 520 + (long) (Math.random() * 420);       // 520~940ms
            float over = 0.02f + (float) (Math.random() * 0.04f); // 过冲 2%~6%
            float back = 0.015f + (float) (Math.random() * 0.03f);
            float lastX = bx, lastY = by;
            float ty = by + (float) (Math.random() * 3 - 1.5);     // 终点 y 轻抖
            float span = ex - bx;
            for (int i = 1; i <= steps; i++) {
                float prog = (float) i / steps;
                // 速度曲线: 起步慢 -> 中段快 -> 末端减速(缓入缓出)
                float eased;
                if (prog < 0.18f) {
                    eased = (float) (Math.pow(prog / 0.18, 1.9) * 0.16);     // 缓起
                } else if (prog < 0.78f) {
                    eased = (float) (0.16 + Math.pow((prog - 0.18) / 0.60, 1.05) * 0.72);
                } else {
                    eased = (float) (0.88 + Math.pow((prog - 0.78) / 0.22, 1.6) * 0.12); // 缓收
                }
                if (eased > 1f) eased = 1f;
                float x = bx + span * eased + (float) (Math.random() * 2.2 - 1.1);
                float y = by + (ty - by) * eased + (float) (Math.random() * 2.2 - 1.1);
                // v1.3.8 每步间隔抖动(设备指纹层面更像人手)
                long step = (long) (durMs / steps + Math.random() * 26 - 13);
                if (step < 4) step = 4;
                long t = base + (long) (durMs * prog);
                MotionEvent mv = MotionEvent.obtain(base, t, MotionEvent.ACTION_MOVE, x, y, 0);
                mv.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                wv.dispatchTouchEvent(mv);
                mv.recycle();
                lastX = x; lastY = y;
                try { Thread.sleep(step); } catch (InterruptedException ignored) { }
            }
            // v1.3.8 过冲再回落(阿里系会看是否回弹)
            try {
                float overX = lastX + span * over;
                long t1 = base + durMs + 40;
                MotionEvent o1 = MotionEvent.obtain(base, t1, MotionEvent.ACTION_MOVE, overX, lastY, 0);
                o1.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                wv.dispatchTouchEvent(o1);
                o1.recycle();
                try { Thread.sleep(60); } catch (InterruptedException ignored) { }
                float backX = overX - span * back;
                long t2 = base + durMs + 120;
                MotionEvent o2 = MotionEvent.obtain(base, t2, MotionEvent.ACTION_MOVE, backX, lastY, 0);
                o2.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                wv.dispatchTouchEvent(o2);
                o2.recycle();
                lastX = backX;
                try { Thread.sleep(70); } catch (InterruptedException ignored) { }
            } catch (Throwable ignored) {
            }
            MotionEvent up = MotionEvent.obtain(base, base + durMs + 200,
                    MotionEvent.ACTION_UP, lastX, lastY, 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            wv.dispatchTouchEvent(up);
            up.recycle();
            log("[slider] swipe injected try=" + trySeq + " steps=" + steps + " dur=" + durMs
                    + "ms (" + (int) bx + "," + (int) by + " -> " + (int) lastX + "," + (int) lastY + ")");
        } catch (Throwable t) {
            log("[slider] applySwipe err " + t);
        }
    }


    /* ==================== v1.3.8 原生滑块(阿里安全 ContainerActivity) ==================== */

    /** 阿里安全滑块容器 Activity 名单 */
    private static final String[] NATIVE_SLIDER_ACTS = {
            "com.alibaba.wireless.security.open.middletier.fc.ui.ContainerActivity",
            "com.alibaba.wireless.security.open.middletier.fc.ui.MiddleTierActivity",
            "com.alibaba.wireless.security.middletier.fc.ui.ContainerActivity" };

    /** 挂原生滑块 Activity 的 onResume/onCreate */
    public static void hookNativeSlider(final ClassLoader cl) {
        for (final String cn : NATIVE_SLIDER_ACTS) {
            try {
                Class<?> c = Reflect.findClassIfExists(cn, cl);
                if (c == null) continue;
                for (final java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals("onResume") && !m.getName().equals("onCreate")
                            && !m.getName().equals("onWindowFocusChanged")) continue;
                    try {
                        XposedBridge.hookMethod(m, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try { scheduleNativeSlider(); } catch (Throwable ignored) { }
                            }
                        });
                    } catch (Throwable ignored) {
                    }
                }
                log("[slider] native hook armed: " + cn);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 延迟扫描并尝试拖动原生滑块 */
    private static void scheduleNativeSlider() {
        try {
            MAIN.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try { nativeSlider(); } catch (Throwable t) { log("[slider] native err " + t); }
                }
            }, 1600);
        } catch (Throwable ignored) {
        }
    }

    /** 找滑块 View 并拖动; 找不到则按经验位置拖 */
    private static void nativeSlider() {
        Activity act = currentForegroundActivity();
        if (act == null) return;
        View root = null;
        try { root = act.getWindow().getDecorView().getRootView(); } catch (Throwable ignored) { }
        if (root == null) return;
        int[] screen = new int[2];
        try { root.getLocationOnScreen(screen); } catch (Throwable ignored) { }
        int sw = root.getWidth();
        int sh = root.getHeight();
        if (sw <= 0 || sh <= 0) return;
        View knob = findKnob(root, 0);
        float sx, sy, tx;
        if (knob != null) {
            int[] loc = new int[2];
            try { knob.getLocationOnScreen(loc); } catch (Throwable ignored) { }
            sx = loc[0] + knob.getWidth() * 0.5f;
            sy = loc[1] + knob.getHeight() * 0.5f;
            tx = Math.min(sx + sw * 0.72f, screen[0] + sw * 0.95f);
            log("[slider] native knob found at " + (int) sx + "," + (int) sy);
        } else {
            // 经验位置: 滑块一般在水平中线附近, 左侧起点
            sx = screen[0] + sw * 0.12f;
            sy = screen[1] + sh * 0.56f;
            tx = screen[0] + sw * 0.88f;
            log("[slider] native knob not found, use fallback position");
        }
        dragOnView(root, sx, sy, tx, sy);
    }

    /** 递归找"小而靠左"的可拖动控件 */
    private static View findKnob(View v, int depth) {
        try {
            if (v == null || depth > 8) return null;
            if (v.getVisibility() != View.VISIBLE) return null;
            int w = v.getWidth(), h = v.getHeight();
            if (w > 0 && h > 0 && w < 260 && h > 20 && h < 260) {
                // 靠左(相对屏幕)且不太扁 -> 可能是滑块圆点
                int[] loc = new int[2];
                try { v.getLocationOnScreen(loc); } catch (Throwable ignored) { }
                if (loc[0] < 400 && loc[1] > 200) return v;
            }
            if (v instanceof android.view.ViewGroup) {
                android.view.ViewGroup g = (android.view.ViewGroup) v;
                for (int i = 0; i < g.getChildCount(); i++) {
                    View r = findKnob(g.getChildAt(i), depth + 1);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 在指定 View 上派发拟人拖动轨迹 */
    private static void dragOnView(View target, float sx, float sy, float tx, float ty) {
        try {
            long base = android.os.SystemClock.uptimeMillis();
            int steps = 22 + (int) (Math.random() * 8);
            long dur = 560 + (long) (Math.random() * 320);
            MotionEvent down = MotionEvent.obtain(base, base, MotionEvent.ACTION_DOWN, sx, sy, 0);
            down.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            target.dispatchTouchEvent(down);
            down.recycle();
            float span = tx - sx;
            float lastX = sx, lastY = sy;
            for (int i = 1; i <= steps; i++) {
                float prog = (float) i / steps;
                float eased;
                if (prog < 0.2f) eased = (float) (Math.pow(prog / 0.2, 1.8) * 0.18);
                else if (prog < 0.8f) eased = (float) (0.18 + Math.pow((prog - 0.2) / 0.6, 1.05) * 0.74);
                else eased = (float) (0.92 + Math.pow((prog - 0.8) / 0.2, 1.5) * 0.08);
                float x = sx + span * eased + (float) (Math.random() * 2.4 - 1.2);
                float y = sy + (ty - sy) * eased + (float) (Math.random() * 2.4 - 1.2);
                MotionEvent mv = MotionEvent.obtain(base, base + (long) (dur * prog),
                        MotionEvent.ACTION_MOVE, x, y, 0);
                mv.setSource(InputDevice.SOURCE_TOUCHSCREEN);
                target.dispatchTouchEvent(mv);
                mv.recycle();
                lastX = x; lastY = y;
            }
            MotionEvent up = MotionEvent.obtain(base, base + dur + 40,
                    MotionEvent.ACTION_UP, lastX, lastY, 0);
            up.setSource(InputDevice.SOURCE_TOUCHSCREEN);
            target.dispatchTouchEvent(up);
            up.recycle();
            log("[slider] native drag done (" + (int) sx + "," + (int) sy + " -> " + (int) lastX + "," + (int) lastY + ")");
        } catch (Throwable t) {
            log("[slider] native drag err " + t);
        }
    }

    private static String trimResp(String s) {
        try {
            if (s == null) return "{}";
            String t = s.trim();
            if (t.startsWith("\"") && t.endsWith("\"") && t.length() >= 2) {
                t = t.substring(1, t.length() - 1)
                        .replace("\\\"", "\"").replace("\\\\", "\\");
            }
            int b = t.indexOf('{');
            int e = t.lastIndexOf('}');
            if (b >= 0 && e > b) t = t.substring(b, e + 1);
            return t;
        } catch (Throwable tt) {
            return "{}";
        }
    }

    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
