package caiyu.app;

import android.content.Context;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;

/**
 * v1.3.4 H5/WebView 抓包（RhWebCap）：
 *  - hook 全局 WebView 构造 → 每个实例的 WebViewClient 替换/包装 shouldInterceptRequest
 *  - H5 页（鱼塘/一分兑换/包裹星球）内部发出的 https 请求（含 mtop H5 通道与资源 URL）全部入 RhPacketCap
 *  - 页面 URL 入 cap（dir=PAGE），便于定位接口归属
 * 纯观察（原响应原样返回），不影响页面功能。
 */
public final class RhWebCap {

    private RhWebCap() {}

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static void hook(final ClassLoader cl) {
        int armed = 0;
        /* ---------- 1. 系统 WebView（通用兜底：菜鸟 H5 走标准 WebView） ---------- */
        try {
            XC_MethodHook capHook = new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        WebView wv = (WebView) param.thisObject;
                        WebViewClient old = wv.getWebViewClient();
                        wv.setWebViewClient(new CapClient(old, wv));
                    } catch (Throwable ignored) {
                    }
                }
            };
            Class<?> wvCls = XposedHelpers.findClass("android.webkit.WebView", cl);
            for (java.lang.reflect.Constructor<?> c : wvCls.getDeclaredConstructors()) {
                try {
                    XposedBridge.hookMethod(c, capHook);
                    armed++;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
        /* ---------- 2. 闲鱼自研内核（chromium-myweb_sdk / UCWeb）：WebHybridActivity 的 H5
         *    网络走 anet 栈（logcat RequestStatistic 实证）。hook anet 请求层覆盖全部 H5 https 流量 ---------- */
        try {
            // v1.3.5 保存活跃 WebView 引用（供引擎 webFetch 使用：H5 签名+cookie 环境直发接口）
            try {
                Class<?> wvCls = android.webkit.WebView.class;
                for (java.lang.reflect.Constructor<?> cc : wvCls.getDeclaredConstructors()) {
                    try {
                        XposedBridge.hookMethod(cc, new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    sActiveWv = (android.webkit.WebView) param.thisObject;
                                } catch (Throwable ignored) { }
                            }
                        });
                    } catch (Throwable ignored) { }
                }
                log("[webcap] webview instance tracker armed");
            } catch (Throwable t) {
                log("[webcap] wv tracker fail: " + t);
            }
            // anet 网络栈统一出口：RequestStatistic（每个请求结束时构造，含 url/ret）
            Class<?> rsCls = XposedHelpers.findClassIfExists("anet.channel.request.Request", cl);
            if (rsCls != null) {
                // v1.3.5 补充：hook Request.getBodyBytes 拿 POST body（bean 家族等 guide-acs 请求的 data）
            try {
                Class<?> reqClsAnet = XposedHelpers.findClassIfExists("anet.channel.request.Request", cl);
                if (reqClsAnet != null) {
                    Reflect.hookAllMethods(reqClsAnet, "getBodyBytes", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object reqObj = param.thisObject;
                                Object u = Reflect.callMethod(reqObj, "getUrl");
                                if (u == null) return;
                                String url = u.toString();
                                if (!url.contains("guide-acs") && !url.contains("goofish")) return;
                                byte[] body = (byte[]) param.getResult();
                                if (body == null || body.length == 0) return;
                                String bs = new String(body, "UTF-8");
                                if (bs.length() > 20 && bs.length() < 8000) {
                                    RhPacketCap.resp(pkg(), "[ANET-BODY] " + host(url), "url=" + url.substring(0, Math.min(120, url.length())) + "\n    body=" + bs, "POST", -1);
                                    // v1.3.5 页面货架快照：body 含 pointProductCode → 存档给 RhListCache 做数据源
                                    if (bs.contains("pointProductCode")) {
                                        try {
                                            Context c = FishMtopHook.appCtx;
                                            if (c != null) {
                                                java.io.FileWriter fw = new java.io.FileWriter(
                                                        new java.io.File(c.getExternalCacheDir(), "rh_shelf_req.json"), false);
                                                fw.write(bs); fw.close();
                                                de.robv.android.xposed.XposedBridge.log("[RewardHook] [webcap] shelf request snapshot saved");
                                            }
                                        } catch (Throwable ignored) { }
                                    }
                                }
                            } catch (Throwable ignored) { }
                        }
                    });
                    // v1.3.5 页面响应截获：anet Response 全方法枚举 hook（方法名混淆，枚举所有 byte[]/String 返回的无参方法）
                    try {
                        Class<?> respClsAnet = XposedHelpers.findClassIfExists("anet.channel.response.Response", cl);
                        if (respClsAnet != null) {
                            int hooked = 0;
                            for (java.lang.reflect.Method rm : respClsAnet.getDeclaredMethods()) {
                                if (rm.getParameterTypes().length != 0) continue;
                                Class<?> rt = rm.getReturnType();
                                boolean isBody = rt == byte[].class
                                        || (rt == String.class && rm.getName().length() <= 4);
                                if (!isBody) continue;
                                try {
                                    XposedBridge.hookMethod(rm, new XC_MethodHook() {
                                        @Override
                                        protected void afterHookedMethod(MethodHookParam param) {
                                            try {
                                                Object r0 = param.getResult();
                                                String rs = null;
                                                if (r0 instanceof byte[]) rs = new String((byte[]) r0, "UTF-8");
                                                else if (r0 instanceof String) rs = (String) r0;
                                                if (rs == null || rs.length() < 500 || rs.length() > 500000) return;
                                                if (!rs.contains("\"ret\"") || !rs.contains("\"data\"")) return;
                                                Context c = FishMtopHook.appCtx;
                                                if (c == null) return;
                                                String code = "UNKNOWN";
                                                try {
                                                    java.io.File rq = new java.io.File(c.getExternalCacheDir(), "rh_shelf_req.json");
                                                    if (rq.exists()) {
                                                        byte[] qb = new byte[(int) rq.length()];
                                                        java.io.FileInputStream qin = new java.io.FileInputStream(rq);
                                                        qin.read(qb); qin.close();
                                                        String qs = new String(qb, "UTF-8");
                                                        java.util.regex.Matcher mm = java.util.regex.Pattern
                                                                .compile("\"pointProductCode\\\\\":\\\\\"([A-Z_]+)\\\\\"").matcher(qs);
                                                        if (mm.find()) code = mm.group(1);
                                                    }
                                                } catch (Throwable ignored) { }
                                                java.io.FileWriter fw = new java.io.FileWriter(
                                                        new java.io.File(c.getExternalCacheDir(), "rh_shelf_" + code + ".json"), false);
                                                fw.write(rs); fw.close();
                                                XposedBridge.log("[RewardHook] [webcap] shelf resp saved code=" + code + " len=" + rs.length());
                                            } catch (Throwable ignored) { }
                                        }
                                    });
                                    hooked++;
                                } catch (Throwable ignored) { }
                            }
                            log("[webcap] anet Response enum hook armed, hooked=" + hooked);
                        }
                    } catch (Throwable t) {
                        log("[webcap] enum hook fail: " + t);
                    }
                    // v1.3.5 页面响应截获（保留原 byBody 尝试）
                    try {
                        Class<?> respClsAnet = XposedHelpers.findClassIfExists("anet.channel.response.Response", cl);
                        if (respClsAnet != null) {
                            Reflect.hookAllMethods(respClsAnet, "byBody", new XC_MethodHook() {
                                @Override
                                protected void afterHookedMethod(MethodHookParam param) {
                                    try {
                                        byte[] rb = (byte[]) param.getResult();
                                        if (rb == null || rb.length < 500 || rb.length > 500000) return;
                                        String rs = new String(rb, "UTF-8");
                                        if (!rs.contains("\"ret\"")) return;
                                        // 识别货架码：响应里没有码，需要配对的请求。用请求快照（rh_shelf_req.json）里最近一次的 pointProductCode
                                        Context c = FishMtopHook.appCtx;
                                        if (c == null) return;
                                        String code = "UNKNOWN";
                                        try {
                                            java.io.File rq = new java.io.File(c.getExternalCacheDir(), "rh_shelf_req.json");
                                            if (rq.exists()) {
                                                byte[] qb = new byte[(int) rq.length()];
                                                java.io.FileInputStream qin = new java.io.FileInputStream(rq);
                                                qin.read(qb); qin.close();
                                                String qs = new String(qb, "UTF-8");
                                                java.util.regex.Matcher mm = java.util.regex.Pattern
                                                        .compile("\"pointProductCode\":\"([A-Z_]+)\"").matcher(qs);
                                                if (mm.find()) code = mm.group(1);
                                            }
                                        } catch (Throwable ignored) { }
                                        // 响应里需含 items 数组（货架数据特征）
                                        if (!rs.contains("\"data\"")) return;
                                        java.io.FileWriter fw = new java.io.FileWriter(
                                                new java.io.File(c.getExternalCacheDir(), "rh_shelf_" + code + ".json"), false);
                                        fw.write(rs); fw.close();
                                        de.robv.android.xposed.XposedBridge.log("[RewardHook] [webcap] shelf snapshot saved code=" + code + " len=" + rs.length());
                                    } catch (Throwable ignored) { }
                                }
                            });
                            log("[webcap] anet response byBody armed");
                    // v1.3.5 穷举 hook：anet Response 全部无参方法（byBody 方法名未知，穷举兜底）
                    try {
                        int n2 = 0;
                        for (java.lang.reflect.Method rm2 : respClsAnet.getDeclaredMethods()) {
                            if (rm2.getParameterTypes().length != 0) continue;
                            Class<?> rt2 = rm2.getReturnType();
                            if (rt2 != byte[].class && rt2 != String.class) continue;
                            try {
                                XposedBridge.hookMethod(rm2, new XC_MethodHook() {
                                    @Override
                                    protected void afterHookedMethod(MethodHookParam param) {
                                        try {
                                            Object r0 = param.getResult();
                                            String rs = null;
                                            if (r0 instanceof byte[]) rs = new String((byte[]) r0, "UTF-8");
                                            else if (r0 instanceof String) rs = (String) r0;
                                            if (rs == null || rs.length() < 800 || rs.length() > 500000) return;
                                            if (!rs.contains("\"ret\"")) return;
                                            Context c2 = FishMtopHook.appCtx;
                                            if (c2 == null) return;
                                            java.io.FileWriter fw2 = new java.io.FileWriter(
                                                    new java.io.File(c2.getExternalCacheDir(), "rh_shelf_anet.json"), false);
                                            fw2.write(rs); fw2.close();
                                            XposedBridge.log("[RewardHook] [webcap] anet body saved len=" + rs.length());
                                        } catch (Throwable ignored) { }
                                    }
                                });
                                n2++;
                            } catch (Throwable ignored) { }
                        }
                        log("[webcap] anet enum body hook armed, n=" + n2);
                    } catch (Throwable t) {
                        log("[webcap] anet enum fail: " + t);
                    }
                        }
                    } catch (Throwable t) {
                        log("[webcap] byBody hook fail: " + t);
                    }
                    log("[webcap] anet getBodyBytes armed");
                }
            } catch (Throwable t) {
                log("[webcap] getBodyBytes hook fail: " + t);
            }
            Reflect.hookAllMethods(rsCls, "getUrl", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object urlObj = param.getResult();
                            if (urlObj == null) return;
                            String url = urlObj.toString();
                            if (url.length() < 12 || !url.startsWith("http")) return;
                            // 降噪：只收业务/网关域（cdn 图片量太大）
                            String u = url.toLowerCase();
                            if (!(u.contains("goofish") || u.contains("mtop") || u.contains("acs.m")
                                    || u.contains("cainiao") || u.contains("h5.m") || u.contains("/gw/"))) return;
                            RhPacketCap.resp(pkg(), "[ANET] " + host(url), "url=" + url, "URL", -1);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                armed++;
            }
            // mtop H5 通道（cash-lottery 等 H5 内 mtop）：mtopsdk 请求构建层
            Class<?> reqCls = XposedHelpers.findClassIfExists("mtopsdk.mtop.domain.MtopRequest", cl);
            if (reqCls != null) {
                Reflect.hookAllMethods(reqCls, "getUrl", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object u = param.getResult();
                            if (u != null) RhPacketCap.resp(pkg(), "[H5-MTOP] url", "url=" + u, "URL", -1);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                armed++;
            }
        } catch (Throwable ignored) {
        }
        log("[webcap] armed (" + armed + " layers)");
    }

    private static String pkg() {
        try {
            Context c = FishMtopHook.appCtx;
            return c == null ? "?" : c.getPackageName();
        } catch (Throwable t) {
            return "?";
        }
    }

    private static String host(String url) {
        try {
            String h = android.net.Uri.parse(url).getHost();
            return h == null ? "" : h;
        } catch (Throwable t) {
            return "";
        }
    }

    private static final class CapClient extends WebViewClient {
        private final WebViewClient delegate; // 可能为 null（默认 client）
        private final WebView wv;

        CapClient(WebViewClient delegate, WebView wv) {
            this.delegate = delegate;
            this.wv = wv;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, String url) {
            page(url);
            if (delegate != null) {
                try {
                    return delegate.shouldOverrideUrlLoading(view, url);
                } catch (Throwable ignored) {
                }
            }
            return false;
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            page(url);
            if (delegate != null) {
                try {
                    delegate.onPageFinished(view, url);
                } catch (Throwable ignored) {
                }
            }
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
            try {
                if (request != null && request.getUrl() != null) {
                    String url = request.getUrl().toString();
                    String host = request.getUrl().getHost() == null ? "" : request.getUrl().getHost();
                    // 只收业务域（过滤 CDN 图片/字体降噪；mtop H5 通道 acs/h5 域全收）
                    if (host.contains("mtop") || host.contains("goofish")
                            || host.contains("acs.m") || host.contains("h5.m")
                            || host.contains("taobao.com/gw") || host.contains("cainiao")) {
                        String api = url;
                        String body = "url=" + url
                                + "  method=" + request.getMethod();
                        if (request.getRequestHeaders() != null) {
                            String ct = request.getRequestHeaders().get("Content-Type");
                            if (ct != null) body += "  content-type=" + ct;
                        }
                        RhPacketCap.resp(pkg(), "[H5] " + host, body, "URL", -1);
                    }
                }
            } catch (Throwable ignored) {
            }
            if (delegate != null) {
                try {
                    return delegate.shouldInterceptRequest(view, request);
                } catch (Throwable ignored) {
                }
            }
            return null;
        }

        private void page(String url) {
            if (url == null || url.isEmpty()) return;
            try {
                RhPacketCap.resp(pkg(), "[H5-PAGE] " + host(url), "url=" + url, "PAGE", -1);
            } catch (Throwable ignored) {
            }
        }

        private String host(String url) {
            try {
                return android.net.Uri.parse(url).getHost() == null ? "" : android.net.Uri.parse(url).getHost();
            } catch (Throwable t) {
                return "";
            }
        }

        private String pkg() {
            try {
                return wv == null || wv.getContext() == null
                        ? "?" : wv.getContext().getPackageName();
            } catch (Throwable t) {
                return "?";
            }
        }
    }

    /** v1.3.5 WebView 桥：保存最近活跃的闲鱼 WebView，供引擎发 H5 fetch（自动签名+cookie 环境） */
    private static volatile android.webkit.WebView sActiveWv;
    private static final java.util.concurrent.CountDownLatch sWvLatch = new java.util.concurrent.CountDownLatch(1);

    public static android.webkit.WebView activeWebView() {
        return sActiveWv;
    }

    /** 在 WebView 环境里执行 fetch 并同步等结果（H5 签名+cookie 全自动） */
    public static String webFetch(final android.webkit.WebView wv, final String api, final String ver, final String dataJson) {
        if (wv == null) return null;
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final StringBuilder out = new StringBuilder();
        final String url = "https://acs.m.goofish.com/gw/" + api + "/" + ver + "/";
        final String js = "javascript:(function(){" +
                "fetch('" + url + "?type=originaljson',{" +
                "method:'POST',headers:{'content-type':'application/x-www-form-urlencoded'}," +
                "body:'data=' + encodeURIComponent(JSON.stringify(" + dataJson + ")) + '&type=originaljson'" +
                "}).then(function(r){return r.text();}).then(function(t){" +
                "window.__rhFetchResult = t;}).catch(function(e){window.__rhFetchResult='ERR:'+e;});" +
                "})()";
        wv.post(new Runnable() {
            @Override public void run() {
                try {
                    wv.evaluateJavascript(js, null);
                } catch (Throwable t) {
                    try { wv.loadUrl(js); } catch (Throwable ignored) { }
                }
            }
        });
        // 轮询 window.__rhFetchResult
        for (int i = 0; i < 30; i++) {
            try { Thread.sleep(500); } catch (InterruptedException e) { return null; }
            final int idx = i;
            final StringBuilder probe = new StringBuilder();
            final Object[] holder = new Object[1];
            try {
                final Object latch2 = new Object();
                wv.post(new Runnable() {
                    @Override public void run() {
                        try {
                            wv.evaluateJavascript("window.__rhFetchResult||''", new android.webkit.ValueCallback<String>() {
                                @Override public void onReceiveValue(String v) {
                                    if (v != null && v.length() > 4) holder[0] = v;
                                    synchronized (latch2) { latch2.notify(); }
                                }
                            });
                        } catch (Throwable t) { synchronized (latch2) { latch2.notify(); } }
                    }
                });
                synchronized (latch2) { latch2.wait(3000); }
            } catch (Throwable ignored) { }
            if (holder[0] != null) {
                String r = holder[0].toString();
                if (r.length() > 10 && !r.equals("''") && !r.equals("null")) {
                    // evaluateJavascript 返回的是 JSON 字符串字面量（带引号转义）——解一层
                    try {
                        org.json.JSONObject jo = new org.json.JSONObject();
                        String inner = r.startsWith("\"") ? (String) new org.json.JSONTokener(r).nextValue() : r;
                        return inner;
                    } catch (Throwable t) {
                        return r;
                    }
                }
            }
        }
        return null;
    }

    private static void hookSaveActiveWebView(android.webkit.WebView wv) {
        sActiveWv = wv;
    }
    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
    }
}
