package caiyu.app;

import android.content.Context;

import java.io.File;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

import de.robv.android.xposed.XposedBridge;

/**
 * 闲鱼自有高层协议栈直调通道：不走 mtopsdk 借壳，直接调闲鱼自己的高层协议栈
 *   XModuleCenter.moduleForProtocol(PApiContext) -> sender
 *   ApiProtocol.newInstance().apiNameAndVersion(api, ver).paramMap(map)
 *   sender.send(request, null)
 * 登录态/签名/wua 全部由闲鱼自己的协议栈处理。
 * 响应复用全局 MtopFinishEvent 监听落盘（rh_resp_<api>.json）。
 *
 * 调用链定位自闲鱼 7.25.31 dex 静态分析。
 */
public final class ApiDirect {

    private ApiDirect() {}

    /** 尝试直调；成功返回 true（响应由全局监听落盘），失败返回 false（调用方回落借壳） */
    public static boolean send(ClassLoader hostCl, String api, String version, String jsonParams) {
        return sendInternal(hostCl, api, version, jsonParams) != null;
    }

    /**
     * v1.3.5 直调 + 等响应落盘：返回响应 body（超时/失败返回 null）。
     * 菜鸟进程内直调任务接口用（响应经全局 MtopFinishEvent hook 落盘 rh_resp_<尾段>.json）。
     */
    public static String sendWait(ClassLoader hostCl, String api, String version, String jsonParams, long timeoutMs) {
        String tail = api.substring(api.lastIndexOf('.') + 1);
        String path = sendInternal(hostCl, api, version, jsonParams);
        if (path == null) return null;
        // 轮询响应文件（全局 hook 已落盘）
        long deadline = System.currentTimeMillis() + timeoutMs;
        File f = new File(path);
        try {
            long fp0 = f.exists() ? f.length() + f.lastModified() : -1;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(350);
                long fp = f.exists() ? f.length() + f.lastModified() : -1;
                if (fp >= 0 && fp != fp0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    return new String(b, "UTF-8");
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * v1.3.5 双栈直调核心；返回响应落盘文件绝对路径（供 sendWait 轮询），失败 null。
     * 闲鱼进程：XModuleCenter 自有协议栈（原路径）。
     * 菜鸟进程：XModuleCenter 不存在 → 改用 mtopsdk 通用栈（Mtop.instance(build,openh5)）直调。
     */
    private static String sendInternal(ClassLoader hostCl, String api, String version, String jsonParams) {
        Context ctx = FishMtopHook.appCtx;
        boolean isIdle = ctx != null && "com.taobao.idlefish".equals(ctx.getPackageName());
        if (isIdle) {
            return sendViaXmc(hostCl, api, version, jsonParams);
        }
        return sendViaMtopsdk(hostCl, api, version, jsonParams);
    }

    /** 闲鱼自有协议栈（原逻辑） */
    private static String sendViaXmc(ClassLoader hostCl, String api, String version, String jsonParams) {
        String respPath = respFilePath(api);
        try {
            /* 1. sender = XModuleCenter.moduleForProtocol(PApiContext.class) */
            Class<?> xmc = Reflect.findClass("com.taobao.idlefish.xmc.XModuleCenter", hostCl);
            Class<?> papi = Reflect.findClass("com.taobao.idlefish.protocol.net.PApiContext", hostCl);
            Object sender = Reflect.callStaticMethod(xmc, "moduleForProtocol", papi);
            if (sender == null) {
                log("[direct] moduleForProtocol -> null");
                return null;
            }

            /* 2. req = new ApiProtocol().apiNameAndVersion(api, version) */
            Class<?> apiCls = Reflect.findClass("com.taobao.idlefish.protocol.net.api.ApiProtocol", hostCl);
            Object apiObj = Reflect.newInstance(apiCls);
            Object req = null;
            for (Method m : apiCls.getMethods()) {
                if ("apiNameAndVersion".equals(m.getName()) && m.getParameterTypes().length == 2) {
                    req = m.invoke(apiObj, api, version);
                    break;
                }
            }
            if (req == null) {
                log("[direct] apiNameAndVersion not found on " + apiCls.getName());
                return null;
            }

            /* 3. req.paramMap(params)（链式，返回值可能是新对象）
             *    实测 coin.fishing.sold 带 data={} 会 FAIL_SYS_API_NOT_FOUNDED，
             *    无参则正常——因此参数为空时整段跳过不调 paramMap（请求不带 data）。 */
            // v1.3.5 反编译实证：pointbank 货架接口页面真实走 guide-acs.m.taobao.com 网关
            //（goofish 网关同接口返回空/错误货架）→ 请求对象 setDomain 切网关
            boolean isBean = jsonParams != null && jsonParams.contains("XIANYU_BEAN");
            if (api.contains("point.pointbank.shoppingmall") && isBean) {
                try {
                    boolean done = false;
                    Class<?> k = req.getClass();
                    outer:
                    while (k != null && k != Object.class) {
                        for (Method m : k.getDeclaredMethods()) {
                            String mn = m.getName();
                            if (("setDomain".equals(mn) || "setHost".equals(mn))
                                    && m.getParameterTypes().length == 1
                                    && m.getParameterTypes()[0] == String.class) {
                                m.setAccessible(true);
                                m.invoke(req, "guide-acs.m.taobao.com");
                                log("[direct] domain set -> guide-acs.m.taobao.com via " + k.getSimpleName() + "." + mn);
                                done = true;
                                break outer;
                            }
                        }
                        k = k.getSuperclass();
                    }
                    if (!done) {
                        StringBuilder names = new StringBuilder();
                        k = req.getClass();
                        while (k != null && k != Object.class) {
                            for (Method m : k.getDeclaredMethods()) {
                                if (m.getParameterTypes().length == 1
                                        && m.getParameterTypes()[0] == String.class
                                        && m.getName().toLowerCase().contains("domain")) {
                                    names.append(k.getSimpleName()).append('.').append(m.getName()).append(' ');
                                }
                            }
                            k = k.getSuperclass();
                        }
                        log("[direct] setDomain not found; domain-ish methods: " + names);
                    }
                } catch (Throwable t) {
                    log("[direct] setDomain fail: " + t);
                }
            }
            Map<String, Object> params = toMap(jsonParams);
            if (!params.isEmpty()) {
                try {
                    for (Method m : req.getClass().getMethods()) {
                        if ("paramMap".equals(m.getName()) && m.getParameterTypes().length == 1
                                && Map.class.isAssignableFrom(m.getParameterTypes()[0])) {
                            Object r2 = m.invoke(req, params);
                            if (r2 != null) req = r2;
                            break;
                        }
                    }
                } catch (Throwable t) {
                    log("[direct] paramMap fail: " + t);
                }
            }

            /* 4. sender.send(req, null) —— callback 传 null 合法 */
            for (Method m : sender.getClass().getMethods()) {
                if ("send".equals(m.getName()) && m.getParameterTypes().length == 2) {
                    FishMtopHook.noteDirectSent(api);
                    m.invoke(sender, req, null);
                    log("[direct] sent: " + api + " v" + version + " via " + sender.getClass().getName());
                    return respPath;
                }
            }
            log("[direct] send method not found on " + sender.getClass().getName());
            return null;
        } catch (Throwable t) {
            log("[direct] FAIL: " + t);
            return null;
        }
    }

    /**
     * v1.3.5 菜鸟进程内直调：mtopsdk 通用栈（Mtop.instance）。菜鸟进程内 mtopsdk 完整存在，
     * 全局 MtopFinishEvent hook 已挂 → 响应自动落盘 rh_resp_<尾段>.json。
     */
    private static String sendViaMtopsdk(ClassLoader hostCl, String api, String version, String jsonParams) {
        String respPath = respFilePath(api);
        try {
            Class<?> mtopCls = Reflect.findClass("mtopsdk.mtop.intf.Mtop", hostCl);
            Class<?> buildCls = Reflect.findClass("mtopsdk.mtop.intf.MtopBuilder", hostCl);
            // Mtop.instance(String ttid, Context) 或 Mtop.instance(Context)
            Object mtop = null;
            Context ctx = FishMtopHook.appCtx;
            for (Method m : mtopCls.getMethods()) {
                if (!"instance".equals(m.getName())) continue;
                Class<?>[] ps = m.getParameterTypes();
                try {
                    if (ps.length == 2 && ps[0] == String.class && ps[1].isAssignableFrom(Context.class)) {
                        mtop = m.invoke(null, "cainiao4android", ctx);
                        break;
                    }
                    if (ps.length == 1 && ps[0].isAssignableFrom(Context.class)) {
                        mtop = m.invoke(null, ctx);
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (mtop == null) {
                log("[mtsdk] Mtop.instance fail");
                return null;
            }
            // new MtopRequest() + setApiName/setVersion/setData
            Class<?> reqCls = Reflect.findClass("mtopsdk.mtop.domain.MtopRequest", hostCl);
            Object mreq = Reflect.newInstance(reqCls);
            Reflect.callMethod(mreq, "setApiName", api);
            Reflect.callMethod(mreq, "setVersion", version);
            if (jsonParams != null && jsonParams.length() > 2) {
                Reflect.callMethod(mreq, "setData", jsonParams);
            }
            Reflect.callMethod(mreq, "setNeedEcode", Boolean.FALSE);
            Reflect.callMethod(mreq, "setNeedSession", Boolean.FALSE);
            // new MtopBuilder(mtopRequest, ttid)
            Object builder = null;
            for (java.lang.reflect.Constructor<?> c : buildCls.getDeclaredConstructors()) {
                Class<?>[] ps = c.getParameterTypes();
                try {
                    if (ps.length == 2 && ps[0].isInstance(mreq)) {
                        builder = c.newInstance(mreq, "cainiao4android");
                        break;
                    }
                    if (ps.length == 1 && ps[0].isInstance(mreq)) {
                        builder = c.newInstance(mreq);
                        break;
                    }
                } catch (Throwable ignored) {
                }
            }
            if (builder == null) {
                log("[mtsdk] MtopBuilder new fail");
                return null;
            }
            /* v1.3.5 菜鸟 mtopsdk（反编译确认）：builder.addListener(MtopFinishListener) 链式
             * → builder.asyncRequest() 无参返回 ApiID。
             * 回调 onFinished(MtopFinishEvent, MtopRequest, MtopResponse) —— response 在 args[2]。 */
            java.io.File rf = new File(respPath);
            try {
                Class<?> finLsnCls = Reflect.findClass("mtopsdk.mtop.common.MtopCallback$MtopFinishListener", hostCl);
                Object listener = java.lang.reflect.Proxy.newProxyInstance(
                        hostCl, new Class<?>[]{finLsnCls},
                        (proxy, mth, args) -> {
                            try {
                                log("[mtsdk-async] onFinished called, args=" + (args == null ? 0 : args.length));
                                if (args != null && args.length >= 1 && args[0] != null) {
                                    // v1.3.5 签名：onFinished(MtopFinishEvent, Object) → event.getMtopResponse()
                                    Object mr = Reflect.callMethod(args[0], "getMtopResponse");
                                    if (mr != null) {
                                        // v1.3.5 轮询 bytedata：回调触发时 body 可能尚未填充（异步解析）
                                        for (int w = 0; w < 20; w++) {
                                            try {
                                                Object bd = Reflect.callMethod(mr, "getBytedata");
                                                if (bd instanceof byte[] && ((byte[]) bd).length > 0) {
                                                    String body = new String((byte[]) bd, "UTF-8");
                                                    log("[mtsdk-async] resp len=" + body.length() + " after " + (w * 200) + "ms api=" + api);
                                                    try {
                                                        java.io.FileWriter fw = new java.io.FileWriter(rf, false);
                                                        fw.write(body); fw.close();
                                                    } catch (Throwable wt) { log("[mtsdk-async] write fail: " + wt); }
                                                    return null;
                                                }
                                                if (w == 19) log("[mtsdk-async] bytedata still null after 4s");
                                            } catch (Throwable t2) { }
                                            try { Thread.sleep(200); } catch (InterruptedException ie) { return null; }
                                        }
                                    } else {
                                        log("[mtsdk-async] getMtopResponse null");
                                    }
                                }
                            } catch (Throwable t1) { log("[mtsdk-async] cb fail: " + t1); }
                            return null;
                        });                // addListener(listener) 链式返回 builder
                Method addLsn = null;
                for (Method m : buildCls.getMethods()) {
                    if ("addListener".equals(m.getName()) && m.getParameterTypes().length == 1
                            && m.getParameterTypes()[0].isAssignableFrom(finLsnCls)) {
                        addLsn = m; break;
                    }
                }
                if (addLsn == null) {
                    log("[mtsdk] addListener not found");
                    return null;
                }
                addLsn.invoke(builder, listener);
                // asyncRequest() 无参
                Method asyncM = null;
                for (Method m : buildCls.getMethods()) {
                    if ("asyncRequest".equals(m.getName()) && m.getParameterTypes().length == 0) {
                        asyncM = m; break;
                    }
                }
                if (asyncM == null) {
                    log("[mtsdk] asyncRequest() not found");
                    return null;
                }
                FishMtopHook.noteDirectSent(api);
                asyncM.invoke(builder);
                log("[mtsdk] async sent (listener-registered): " + api + " v" + version);
                return respPath;
            } catch (Throwable t) {
                log("[mtsdk] async setup fail: " + t);
                return null;
            }
        } catch (Throwable t) {
            log("[mtsdk] FAIL: " + t);
            return null;
        }
    }

    /** 响应落盘文件绝对路径（与 FishMtopHook.writeTaskResp 命名一致） */
    private static String respFilePath(String api) {
        try {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) return null;
            String tail = api.substring(api.lastIndexOf('.') + 1);
            return new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json")
                    .getAbsolutePath();
        } catch (Throwable t) {
            return null;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> toMap(String json) {
        Map<String, Object> out = new HashMap<>();
        if (json == null || json.isEmpty()) return out;
        try {
            org.json.JSONObject j = new org.json.JSONObject(json);
            java.util.Iterator<String> it = j.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = j.get(k);
                // org.json 的 Boolean/Integer 与 fastjson 参数兼容；JSONArray 等复杂值直接透传
                out.put(k, v);
            }
        } catch (Throwable t) {
            log("[direct] params json parse fail: " + t);
        }
        return out;
    }

    private static void log(String msg) {
        XposedBridge.log("[RewardHook] " + msg);
        RhFileLog.write(msg);
    }
}