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
        // v1.3.9 若传入的是 mtop 名(如 mtop.taobao.idle.medal.goods.list),
        //   换成学习到的【协议栈 api 名】, 否则 apiNameAndVersion 找不到 -> FAIL_SYS_API_NOT_FOUNDED
        try {
            String proto = RhApiLearner.protoOf(FishMtopHook.appCtx, api);
            if (proto != null && proto.length() > 1 && !proto.equals(api)) {
                log("[direct] proto api: " + api + " -> " + proto);
                api = proto;
            }
        } catch (Throwable ignored) {
        }
        // v1.3.9 参数优先用【协议账本模板 RhProtoBook】(现成机制, 记录过真实请求的 api/version/data)
        //   手拼 data 缺场次/session/位置参数 -> 必然空货架或 FAIL_SYS_API_NOT_FOUNDED
        try {
            boolean empty = (jsonParams == null || jsonParams.length() < 4
                    || jsonParams.equals("{}") || jsonParams.equals("{\"data\":{}}"));
            if (empty) {
                org.json.JSONObject tpl = RhProtoBook.templateByApiAny(api);
                if (tpl != null) {
                    String d = tpl.optString("data", null);
                    if (d != null && d.length() > 4) {
                        jsonParams = RhProtoBook.replayData(d, null);
                        if (version == null || "1.0".equals(version)) {
                            String v = tpl.optString("version", null);
                            if (v != null && v.length() > 1) version = v;
                        }
                        log("[direct] use proto-book template: " + api
                                + " data=" + jsonParams.substring(0, Math.min(90, jsonParams.length())));
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        // v1.3.9 兜底: 用接口自学习器记下的真实请求参数
        try {
            String learned = RhApiLearner.lastData(FishMtopHook.appCtx, api);
            if (learned != null && learned.length() > 4) {
                String lp = learned.toLowerCase();
                boolean learnedEmpty = lp.contains("\"data\":{}") || lp.equals("{}");
                if (learnedEmpty && (jsonParams == null || jsonParams.length() < 4
                        || jsonParams.equals("{}"))) {
                    jsonParams = learned;
                    log("[direct] use learned data: " + learned.substring(0, Math.min(90, learned.length())));
                }
            }
        } catch (Throwable ignored) {
        }
        // SEND_DEPTH_MARK: send 路径同样标记为直调, 避免直调响应覆盖官方捕获
        FishMtopHook.directCallDepth++;
        try {
            return sendInternal(hostCl, api, version, jsonParams) != null;
        } finally {
            FishMtopHook.directCallDepth--;
        }
    }

    /**
     * v1.3.5 直调 + 等响应落盘：返回响应 body（超时/失败返回 null）。
     * 菜鸟进程内直调任务接口用（响应经全局 MtopFinishEvent hook 落盘 rh_resp_<尾段>.json）。
     */
    /**
     * v1.3.11 直调包装: 期间标记 directCallDepth>0,
     *   使响应钩子不把【我们自己的直调响应】落盘(避免覆盖官方 App 抓到的真实数据)
     */
    public static String sendWaitDirect(ClassLoader hostCl, String api, String version,
                                        String jsonParams, long timeoutMs) {
        FishMtopHook.directCallDepth++;
        try {
            String r = sendWait(hostCl, api, version, jsonParams, timeoutMs);
            // SESSION_RETRY: session 过期 -> 触发一次自动登录后重试一次
            if (r != null && (r.contains("SESSION_EXPIRED") || r.contains("SESSION_EXPIRE"))) {
                log("[session] expired for " + api + " -> relogin & retry");
                try { autoLogin(hostCl); } catch (Throwable ignored) { }
                try { Thread.sleep(1200L); } catch (Throwable ignored) { }
                String r2 = sendWait(hostCl, api, version, jsonParams, timeoutMs);
                if (r2 != null && r2.length() > 4) return r2;
            }
            return r;
        } finally {
            FishMtopHook.directCallDepth--;
        }
    }

    /**
     * v1.3.11 原样重放【宿主 App 自己捕获的请求体】
     *   菜鸟接口的真身参数(含 body.apiName)只存在于 App 的真实请求里,
     *   自造信封/空 body 会被服务端判无效 -> 直调无响应。
     */
    public static String replayBody(android.content.Context ctx, String api) {
        try {
            if (ctx == null) ctx = FishMtopHook.appCtx;   // 进程级上下文(菜鸟进程内=菜鸟的 ctx)
            if (ctx == null || api == null) return "{}";
            // v1.3.11 直读学习器文件: 账本模板 data 常是 {} (菜鸟侧即如此),
            //   而学习器里存着 App 真实请求体(含 body.apiName) -> 直接按 api 精确匹配
            try {
                java.io.File lf = new java.io.File(ctx.getFilesDir(), "rh_apis_learned.json");
                if (lf.exists() && lf.length() > 20) {
                    byte[] lb = new byte[(int) lf.length()];
                    java.io.FileInputStream lin = new java.io.FileInputStream(lf);
                    int ln = lin.read(lb);
                    lin.close();
                    if (ln > 20) {
                        org.json.JSONObject lo = new org.json.JSONObject(
                                new String(lb, 0, ln, "UTF-8"));
                        org.json.JSONObject slots = lo.optJSONObject("slots");
                        if (slots != null) {
                            java.util.Iterator<String> it = slots.keys();
                            while (it.hasNext()) {
                                org.json.JSONArray arr = slots.optJSONArray(it.next());
                                if (arr == null) continue;
                                for (int i = 0; i < arr.length(); i++) {
                                    org.json.JSONObject e = arr.optJSONObject(i);
                                    if (e == null) continue;
                                    if (!api.equals(e.optString("api", ""))) continue;
                                    String d = e.optString("data", "");
                                    if (d != null && d.length() > 3 && !d.equals("{}")) {
                                        log("[replay] body from learner for " + api
                                                + " len=" + d.length());
                                        return d;
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (Throwable ignored) { }
            String learned = null;
            try { learned = RhApiLearner.lastData(ctx, api); } catch (Throwable ignored) { }
            if (learned != null && learned.length() > 3 && learned.contains("\"apiName\"")) {
                return learned;
            }
            try {
                org.json.JSONObject tpl = RhProtoBook.templateByApiAny(api);
                if (tpl != null) {
                    String d = tpl.optString("data", "");
                    if (d != null && d.length() > 3) return d;
                }
            } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
        return "{}";
    }


    /**
     * v1.3.14 直调无响应兜底: 很多宿主接口直调拿不到响应(缺签名/会话),
     *   此时改用【官方 App 自己抓到、且是本次调用之后写入】的响应作为结果,
     *   绝不用旧响应冒充(否则会误报成功)。
     */
    public static String sendWaitOrCaptured(android.content.Context ctx, String api,
                                             String version, String jsonParams, long timeoutMs) {
        String r = sendWaitDirect(ctx == null ? null : ctx.getClassLoader(),
                api, version, jsonParams, timeoutMs);
        if (r != null && r.length() > 20) return r;
        try {
            java.io.File kf = new java.io.File(new java.io.File(
                    FishMtopHook.appCtx.getFilesDir(), "rh_keep"),
                    "rh_resp_" + api.replace('.', '_') + ".json");
            if (kf.exists() && kf.length() > 40) {
                long age = System.currentTimeMillis() - kf.lastModified();
                if (age < 120000L) {   // 2 分钟内的新鲜捕获才认
                    byte[] kb = new byte[(int) kf.length()];
                    java.io.FileInputStream kin = new java.io.FileInputStream(kf);
                    int kn = kin.read(kb);
                    kin.close();
                    if (kn > 40) {
                        String body2 = new String(kb, 0, kn, "UTF-8");
                        if (!body2.contains("FAIL_SYS_")) {
                            log("[captured-fallback] " + api + " age=" + age + "ms len=" + kn);
                            return body2;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return r;
    }

    /** v1.3.11 自动登录一次(菜鸟/闲鱼通用, 用宿主自己的登录态刷新 session) */
    public static void autoLogin(ClassLoader hostCl) {
        try {
            String body = sendWait(hostCl, "com.taobao.mtop.mloginunitservice.autologin", "1.0",
                    "{\"api\":\"com.taobao.mtop.mloginunitservice.autologin\",\"data\":{\"actionType\":\"SUCCESS\"}}",
                    15000L);
            log("[session] autologin -> " + (body == null ? "null" : body.substring(0, Math.min(80, body.length()))));
        } catch (Throwable t) {
            log("[session] autologin fail: " + t);
        }
    }

    public static String sendWait(ClassLoader hostCl, String api, String version, String jsonParams, long timeoutMs) {
        String tail = api;   // fix62: 完整 api 名
        // v1.3.7 菜鸟域接口: 优先用菜鸟自己的 MTOPWrapper 发(带完整 session/asac/ttid),
        // 失败再回落原有 mtopsdk / 借壳 逻辑
        try {
            String low = api == null ? "" : api.toLowerCase();
            boolean cainiaoApi = low.contains("cainiao") || low.contains("cncreditmarket")
                    || low.contains("interact.sdk");
            if (cainiaoApi) {
                // v1.3.7 优先【Mtop.instance + asyncRequest + listener】(实测能出货的路径),
                // MTOPWrapper 作为兜底(能拿到服务端错误码便于诊断)
                Context c = FishMtopHook.appCtx;
                if (c != null && "com.cainiao.wireless".equals(c.getPackageName())) {
                    String r = sendViaMtopsdkNow(c.getClassLoader(), api,
                            version == null ? "1.0" : version, jsonParams, timeoutMs);
                    if (r != null && r.length() > 4) return r;
                    String r2 = sendViaCainiaoRpc(c, api, version == null ? "1.0" : version,
                            jsonParams, 6000L);
                    if (r2 != null && r2.length() > 4) return r2;
                }
            }
        } catch (Throwable ignored) {
        }
        // v1.3.12 不再预删响应文件!
        //   直调失败时删掉的就是【官方 App 抓到的真实响应】-> 商店数据被我们自己清空(实测 15 分钟内全消失)
        //   改为记录发送时间, 轮询时只接受比发送时间更新的文件
        long sendBefore = System.currentTimeMillis();
        try {
            File old = new File(respFilePath(api));
            if (old.exists()) sendBefore = Math.min(sendBefore, old.lastModified() - 1);
        } catch (Throwable ignored) {
        }
        String path = sendInternal(hostCl, api, version, jsonParams);
        if (path == null) return null;
        // 轮询响应文件（全局 hook 已落盘）—— 只接受本次发送后更新的文件
        long deadline = System.currentTimeMillis() + timeoutMs;
        File f = new File(path);
        try {
            long fp0 = f.exists() ? f.length() + f.lastModified() : -2L;
            String last = null;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(300);
                if (!f.exists()) continue;
                long fp = f.length() + f.lastModified();
                // 关键修复: 文件原本不存在时(fp0=-2)新建即命中；存在时按 size/mtime 变化判定
                boolean changed = (fp0 < 0) || (fp != fp0);
                if (!changed) continue;
                byte[] b = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                in.read(b);
                in.close();
                String body = new String(b, "UTF-8");
                if (body == null || body.length() < 8) continue;
                // 校验是本次 api 的响应(避免读到别的接口)
                try {
                    org.json.JSONObject j = new org.json.JSONObject(body);
                    String a2 = j.optString("api", "");
                    if (a2.length() > 0 && !a2.equalsIgnoreCase(api)) {
                        last = body;
                        continue;
                    }
                } catch (Throwable ignored) { }
                return body;
            }
            if (last != null) return last;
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


    /**
     * v1.3.14 照抄 小黄鱼 v1.2.6 CoinTaskEngine.send()（8424-8478 行）的同步版本：
     *   ① Class.forName(CLS_PROTO, true, host) 取宿主协议栈类, newInstance 后 apiNameAndVersion(api,version)
     *   ② ★ getParam() 取【现有】paramMap -> putAll(我们的参数) -> paramMap(cur) 回写
     *      （我方原先直接 paramMap(map)，会覆盖掉签名所需参数 -> 服务端不认）
     *   ③ ★ tryAddHeader: 往请求上加自定义头(如 asac)
     *   ④ ★ moduleForProtocol(PAPI) -> send(payload, new Cb(reply)) 回调取回响应
     *   ⑤ System property 标记"本条是模块自己发的"(供抓包区分), 不在返回后清除
     * 返回响应体 JSON 字符串; 超时/失败返回 null。
     */
    public static String sendViaXmcSync(final ClassLoader hostCl, final String api, final String version,
                                         final String jsonParams, long timeoutMs) {
        try {
            if (hostCl == null) return null;
            final String[] holder = new String[1];
            final Object lock = new Object();
            Context hctx = FishMtopHook.appCtx;
            ClassLoader host = hostCl;
            // ① 宿主协议栈
            Class<?> protoCls = Class.forName("com.taobao.idlefish.protocol.net.api.ApiProtocol", true, host);
            Object request = protoCls.getDeclaredConstructor().newInstance();
            Object payload = null;
            try {
                java.lang.reflect.Method withApi = findMethod(protoCls, "apiNameAndVersion", 2);
                Object built = withApi.invoke(request, api, version);
                if (built != null) payload = built;
            } catch (Throwable ignored) {
            }
            if (payload == null) payload = request;
            // ② 参数: getParam 取现有 Map -> putAll -> paramMap 回写
            Map<String, Object> params = toMap(jsonParams);
            if (!params.isEmpty()) {
                Object cur = null;
                try {
                    cur = findMethod(payload.getClass(), "getParam", 0).invoke(payload);
                } catch (Throwable ignored) {
                }
                if (cur instanceof Map) {
                    try {
                        @SuppressWarnings("unchecked")
                        Map<Object, Object> mm = (Map<Object, Object>) cur;
                        mm.putAll(params);
                    } catch (Throwable ignored) {
                        cur = null;
                    }
                }
                if (cur == null) {
                    cur = new HashMap<String, Object>(params);
                }
                try {
                    Object applied = findMethod(payload.getClass(), "paramMap", 1).invoke(payload, cur);
                    if (applied != null) payload = applied;
                } catch (Throwable ignored) {
                }
            }
            // NOTE_PROTO_NAME: 记录【协议栈 api 名】(apiNameAndVersion 解析出的真实名)
            //   会员签到等接口用 mtop 名在协议栈查不到(FAIL_SYS_API_NOT_FOUNDED), 必须用这个名字
            try {
                String protoName = null;
                // PROTO_NAME_WIDE: 协议栈名可能在 getApiName / getApi / getName 或字段里
                String[] getters = {"getApiName", "getApi", "getName", "getTarget"};
                for (int gi = 0; gi < getters.length && protoName == null; gi++) {
                    for (java.lang.reflect.Method mm : payload.getClass().getMethods()) {
                        if (getters[gi].equals(mm.getName()) && mm.getParameterTypes().length == 0) {
                            try {
                                Object v = mm.invoke(payload);
                                if (v != null) {
                                    String sv = String.valueOf(v);
                                    if (sv.length() > 3) { protoName = sv; break; }
                                }
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                }
                if (protoName == null) {
                    try {
                        for (java.lang.reflect.Field ff : payload.getClass().getFields()) {
                            if (ff.getName().toLowerCase().contains("api")
                                    || ff.getName().toLowerCase().contains("target")) {
                                Object v = ff.get(payload);
                                if (v != null) {
                                    String sv = String.valueOf(v);
                                    if (sv.length() > 3 && sv.contains(".")) { protoName = sv; break; }
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (protoName != null && protoName.length() > 3 && !protoName.equals(api)) {
                    RhApiLearner.noteProto(FishMtopHook.appCtx, api, protoName);
                    log("[proto-name] " + api + " -> " + protoName);
                }
            } catch (Throwable ignored) {
            }
            // ③ 自定义请求头(asac): 有就加
            try {
                // IDLE_ASAC_USED: 用闲鱼 asac(与 RhLocationContext/RhExchange 同源)
                String asac = IDLE_ASAC;
                if (asac != null && asac.length() > 4) {
                    tryAddHeader(payload, "asac", asac);
                }
            } catch (Throwable ignored) {
            }
            // ④ 发送(带回调)
            long t0 = System.currentTimeMillis();
            HOST_CB_BODY = "";   // HOST_CB_RESP: 清掉上一条, 避免串味
            Class<?> center = Class.forName("com.taobao.idlefish.xmc.XModuleCenter", true, host);
            Class<?> papi = Class.forName("com.taobao.idlefish.protocol.net.PApiContext", true, host);
            java.lang.reflect.Method forProtocol = center.getDeclaredMethod("moduleForProtocol", Class.class);
            Object module = forProtocol.invoke(null, papi);
            if (module == null) {
                log("[xmc-sync] moduleForProtocol -> null");
                return null;
            }
            java.lang.reflect.Method sendM = findMethod(module.getClass(), "send", 2);
            // ⑤ 自发标记(不返回即清, 交由 hook 侧按时间窗口判断)
            try {
                System.setProperty("caiyu.self.api", api);
                System.setProperty("caiyu.self.at", String.valueOf(System.currentTimeMillis()));
            } catch (Throwable ignored) {
            }
            // 照抄小黄鱼: ApiCallBack 是【抽象类】, 不能用 Proxy(会 IllegalArgumentException)
            // 回退: 宿主 send 的第二参类型是宿主抽象类, 我们无法构造 -> 传 null, 响应靠我方 hook 落盘
            // XMC_SEND_ONLY: 宿主 send 的第二个参数类型是【宿主自己的】ApiCallBack,
            //   我们无法构造同类型实例 -> 改用不带回调的重载, 响应由我方响应 hook 落盘后按 mtime 取
            boolean sent = false;
            for (java.lang.reflect.Method mm : module.getClass().getMethods()) {
                if ("send".equals(mm.getName()) && mm.getParameterTypes().length == 1) {
                    mm.invoke(module, payload);
                    sent = true;
                    break;
                }
            }
            if (!sent) {
                for (java.lang.reflect.Method mm : module.getClass().getMethods()) {
                    if ("send".equals(mm.getName()) && mm.getParameterTypes().length == 2) {
                        mm.invoke(module, payload, null);
                        sent = true;
                        break;
                    }
                }
            }
            if (!sent) {
                log("[xmc-sync] no usable send() on " + module.getClass().getName());
                return null;
            }
            long deadline = System.currentTimeMillis() + (timeoutMs > 0 ? timeoutMs : 12000L);
            synchronized (lock) {
                while (holder[0] == null && System.currentTimeMillis() < deadline) {
                    lock.wait(300);
                }
            }
            if (holder[0] != null) return holder[0];
            // HOST_CB_RESP: 优先用 hook 宿主 ApiCallBack.onSuccess 捕获的高层协议栈响应
            long cbDeadline = System.currentTimeMillis() + 4000L;
            while (System.currentTimeMillis() < cbDeadline) {
                String cb = HOST_CB_BODY;
                if (cb != null && cb.length() > 4) {
                    HOST_CB_BODY = "";
                    return cb;
                }
                try { Thread.sleep(200L); } catch (Throwable ignored) { }
            }
            // XMC_SEND_ONLY: 回调没来 -> 从我方响应落盘文件取"本次发送之后"的新响应
            try {
                java.io.File rf = new java.io.File(FishMtopHook.appCtx.getExternalCacheDir(),
                        "rh_resp_" + api + ".json");
                long newest = 0L;
                java.io.File dir = FishMtopHook.appCtx.getExternalCacheDir();
                java.io.File[] all = dir.listFiles();
                if (all != null) {
                    for (java.io.File f2 : all) {
                        if (f2.getName().startsWith("rh_resp_") && f2.getName().contains(api)
                                && f2.lastModified() > newest) {
                            newest = f2.lastModified();
                            rf = f2;
                        }
                    }
                }
                if (rf.exists() && rf.length() > 20 && rf.lastModified() >= t0 - 1500L) {
                    byte[] b = new byte[(int) rf.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(rf);
                    int n = in.read(b);
                    in.close();
                    if (n > 20) return new String(b, 0, n, "UTF-8");
                }
            } catch (Throwable ignored) {
            }
            return null;
        } catch (Throwable t) {
            log("[xmc-sync] fail " + api + ": " + t);
            return null;
        }
    }

    /** 找方法(含父类), 小黄鱼同款 */
    private static java.lang.reflect.Method findMethod(Class<?> cls, String name, int paramCount)
            throws NoSuchMethodException {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                if (m.getName().equals(name) && m.getParameterTypes().length == paramCount) {
                    m.setAccessible(true);
                    return m;
                }
            }
        }
        throw new NoSuchMethodException(cls.getName() + "." + name + "/" + paramCount);
    }

    /** 往请求上加自定义头(小黄鱼 tryAddHeader 同款) */
    private static void tryAddHeader(Object target, String k, String v) {
        String[] twoArg = {"addHeader", "addHeaders", "addExtHeaders", "addExtraHeaders",
                "setHeader", "putHeader", "header"};
        for (int i = 0; i < twoArg.length; i++) {
            try {
                java.lang.reflect.Method m = target.getClass().getMethod(twoArg[i],
                        String.class, String.class);
                m.invoke(target, k, v);
                return;
            } catch (Throwable ignored) {
            }
        }
        String[] oneArg = {"setExtHeaders", "setHeaders", "setExtHeader", "extHeaders"};
        for (int i = 0; i < oneArg.length; i++) {
            try {
                java.lang.reflect.Method m = target.getClass().getMethod(oneArg[i], Map.class);
                HashMap<String, String> h = new HashMap<String, String>();
                h.put(k, v);
                m.invoke(target, h);
                return;
            } catch (Throwable ignored) {
            }
        }
    }

    /** 协议回包 -> JSON 字符串 */
    private static String rspToJson(Object rsp) {
        try {
            if (rsp == null) return null;
            for (java.lang.reflect.Method m : rsp.getClass().getMethods()) {
                String mn = m.getName();
                if ("getMtopRetResponse".equals(mn) || "getResponse".equals(mn)
                        || "getMtopRetResponse".equals(mn) || "getRetCode".equals(mn)
                        || "getRetMsg".equals(mn) || "getData".equals(mn)) {
                    try {
                        Object inner = m.invoke(rsp);
                        if (inner != null) {
                            String sv = String.valueOf(inner);
                            if (sv.length() > 4) return sv;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return String.valueOf(rsp);
        } catch (Throwable t) {
            return null;
        }
    }

    // HOST_CB_RESP: 宿主 ApiCallBack.onSuccess 被 hook 后, 高层协议栈的响应落在这里
    private static volatile String HOST_CB_API = "";
    private static volatile String HOST_CB_BODY = "";

    /** 由 FishMtopHook 的 hook 调用: 宿主高层协议栈回调带回的响应 */
    public static void onHostCallback(String api, String body, String code) {
        try {
            if (body == null || body.length() < 5) return;
            HOST_CB_API = api == null ? "" : api;
            HOST_CB_BODY = body;
            log("[host-cb] resp api=" + HOST_CB_API + " len=" + body.length());
        } catch (Throwable ignored) {
        }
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
            // GOOFISH_GATEWAY: 会员链官方走 acs.m.goofish.com/gw/(抓包实证),
            //   与默认网关不同会被服务端判风控 -> "返回无结果"; 这里按官方网关对齐
            // MEMBER_SIGN_GATEWAY: 会员签到与会员任务同网关(官方抓包: acs.m.goofish.com)
            boolean needGoofish = api.contains("cube.task.trigger")
                    || api.contains("joy.community.activity.task.award")
                    || api.contains("oliver.show")
                    || api.contains("membersign.in")
                    || api.contains("member.signin")
                    || api.contains("member.sign.in")
                    || api.contains("user.member.signin");
            if (needGoofish) {
                try {
                    boolean done = false;
                    Class<?> k = req.getClass();
                    outer2:
                    while (k != null && k != Object.class) {
                        for (Method m : k.getDeclaredMethods()) {
                            String mn = m.getName();
                            if (("setDomain".equals(mn) || "setHost".equals(mn))
                                    && m.getParameterTypes().length == 1
                                    && m.getParameterTypes()[0] == String.class) {
                                m.setAccessible(true);
                                m.invoke(req, "acs.m.goofish.com");
                                log("[direct] domain set -> acs.m.goofish.com via " + k.getSimpleName() + "." + mn);
                                done = true;
                                break outer2;
                            }
                        }
                        k = k.getSuperclass();
                    }
                    if (!done) log("[direct] setDomain not found for " + api);
                } catch (Throwable t) {
                    log("[direct] setDomain(goofish) fail: " + t);
                }
            }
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




    /** 网关族响应 -> 统一商品数组(通用递归: 名称字段 + 标识字段) */
    public static org.json.JSONArray extractGatewayItems(String body) {
        org.json.JSONArray out = new org.json.JSONArray();
        try {
            Object root = new org.json.JSONObject(body);
            final String[] NAME_K = {"showName", "title", "name", "awardName", "goodsName",
                    "activityName", "prizeName", "productName", "subject", "awardTitle"};
            final String[] ID_K = {"rewardCode", "benefitId", "code", "awardId", "activityCode",
                    "itemId", "goodsId", "id", "skuId"};
            java.util.Set<String> seen = new java.util.HashSet<>();
            java.util.ArrayDeque<Object> stack = new java.util.ArrayDeque<>();
            stack.push(root);
            int guard = 0;
            while (!stack.isEmpty() && guard++ < 20000) {
                Object o = stack.poll();
                if (o instanceof org.json.JSONObject) {
                    org.json.JSONObject jo = (org.json.JSONObject) o;
                    String nm = null;
                    for (String k : NAME_K) {
                        Object v = jo.opt(k);
                        if (v instanceof String && ((String) v).length() > 1 && ((String) v).length() < 60
                                && ((String) v).indexOf('<') < 0) { nm = (String) v; break; }
                    }
                    String iid = null;
                    for (String k : ID_K) {
                        Object v = jo.opt(k);
                        if (v != null && !String.valueOf(v).isEmpty() && !String.valueOf(v).equals("0")) {
                            iid = String.valueOf(v); break;
                        }
                    }
                    if (nm != null && iid != null && seen.add(iid)) {
                        org.json.JSONObject item = new org.json.JSONObject();
                        item.put("id", iid);
                        item.put("benefitId", iid);
                        item.put("code", iid);
                        item.put("name", nm);
                        item.put("title", nm);
                        Object pr = jo.opt("consumePoints");
                        if (pr == null) pr = jo.opt("price");
                        if (pr == null) pr = jo.opt("point");
                        item.put("price", pr == null ? "" : String.valueOf(pr));
                        item.put("priceText", pr == null ? "" : String.valueOf(pr));
                        item.put("inventoryRemain", jo.opt("remainInventory") == null ? ""
                                : String.valueOf(jo.opt("remainInventory")));
                        item.put("startTimeStamp", jo.opt("activityAwardStartTime") == null ? ""
                                : String.valueOf(jo.opt("activityAwardStartTime")));
                        item.put("openTime", jo.opt("activityAwardStartTime") == null ? ""
                                : String.valueOf(jo.opt("activityAwardStartTime")));
                        item.put("mainImgUrl", jo.opt("image") == null ? "" : String.valueOf(jo.opt("image")));
                        out.put(item);
                    }
                    for (java.util.Iterator<String> it = jo.keys(); it.hasNext(); ) {
                        Object v = jo.opt(it.next());
                        if (v instanceof org.json.JSONObject || v instanceof org.json.JSONArray) stack.push(v);
                    }
                } else if (o instanceof org.json.JSONArray) {
                    org.json.JSONArray ja = (org.json.JSONArray) o;
                    for (int k = 0; k < ja.length(); k++) {
                        Object v = ja.opt(k);
                        if (v instanceof org.json.JSONObject || v instanceof org.json.JSONArray) stack.push(v);
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }


    /**
     * v1.3.7 统一响应文件定位: 写入用【完整 api 名】(fix62), 读取先找完整名, 回退旧尾段名。
     * 返回 null 表示还没有响应文件。
     */
    public static java.io.File respFile(Context ctx, String api) {
        try {
            if (ctx == null || api == null) return null;
            java.io.File dir = ctx.getExternalCacheDir();
            if (dir == null) return null;
            java.io.File f = new java.io.File(dir, "rh_resp_" + api + ".json");
            if (f.exists()) return f;
            String tail = api.substring(api.lastIndexOf('.') + 1);
            java.io.File f2 = new java.io.File(dir, "rh_resp_" + tail + ".json");
            if (f2.exists()) return f2;
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读取响应文本(没有则 null) */
    public static String readResp(Context ctx, String api) {
        try {
            java.io.File f = respFile(ctx, api);
            if (f == null || f.length() < 4) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 闲鱼 asac（网关族必需，与菜鸟 asac 不同） */
    public static final String IDLE_ASAC = "2A24A15RJ6Q2Z171J4TFXC";

    /**
     * v1.3.7 闲鱼侧网关族直调：mtop.cainiao.interact.sdk.gateway.<biz>.cn + 闲鱼 asac。
     * 实测：同一接口在菜鸟进程发 → 401；在闲鱼进程发 → 出货。
     */
    public static String sendGatewayIdle(final Context ctx, final String biz, final boolean sourceMode,
                                         long timeoutMs) {
        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : ApiDirect.class.getClassLoader();
            // v1.3.7 菜鸟网关族的真实 api 名与 asac(反编译自 MtopCainiaoInteractSdkGatewayGuojiangCnRequest)
            // v1.3.7 修正: 网关族 api 名就是 <biz>.cn(账本里的 key), 不是 guojiang.cn
            String api = "mtop.cainiao.interact.sdk.gateway." + biz + ".cn";
            String cnAsac = "7A25619TF7SGV61L3KDSCN";
            // 优先用账本里学到的完整模板(含 models/subType/exParams), 否则用最小结构
            String tpl = null;
            try {
                org.json.JSONObject v = RhProtoBook.templateByApiAny("mtop.cainiao.interact.sdk.gateway." + biz + ".cn");
                if (v != null && v.length() > 10) tpl = v.toString();
            } catch (Throwable ignored) { }
            if (tpl == null) {
                try {
                    org.json.JSONObject v = RhProtoBook.templateByApiAny("mtop.cainiao.interact.sdk.gateway.guojiang.cn");
                    if (v != null && v.length() > 10) tpl = v.toString();
                } catch (Throwable ignored) { }
            }
            String data;
            if (tpl != null) {
                // 模板原样使用(其 bizCode/asac/models/domain 都是服务端真实值)
                data = tpl;
                try {
                    org.json.JSONObject jo = new org.json.JSONObject(tpl);
                    if (!jo.has("asac")) jo.put("asac", cnAsac);
                    data = jo.toString();
                } catch (Throwable t2) {
                    data = tpl;
                }
            } else {
                data = "{\"asac\":\"" + cnAsac + "\",\"bizCode\":\"" + biz
                        + "\",\"domain\":\"TB\",\"models\":\"[{\"domainCode\":\"task\","
                        + "\"abilityCode\":\"getAward\",\"subType\":\"\",\"exParams\":{}}]\"}";
            }
            // v1.3.7 网关族必须在【菜鸟进程】发(闲鱼 XModuleCenter 只处理淘系, 发不出菜鸟域)
            String body = null;
            Context c = FishMtopHook.appCtx;
            if (c != null && "com.cainiao.wireless".equals(c.getPackageName())) {
                body = sendViaCainiaoRpc(c, api, "1.0", data, timeoutMs);
                if (body == null) body = sendWait(cl, api, "1.0", data, 8000L);
            } else {
                body = sendWait(cl, api, "1.0", data, timeoutMs);
            }
            if (body != null && body.length() > 20) {
                log("[gw-idle] " + biz + " -> " + body.length() + " bytes : "
                        + (body.length() > 160 ? body.substring(0, 160) : body));
                return body;
            }
            log("[gw-idle] " + biz + " -> 无响应");
            return null;
        } catch (Throwable t) {
            log("[gw-idle] fail: " + t);
            return null;
        }
    }

    /**
     * v1.3.7 菜鸟域直调：用菜鸟自己的 MTOPWrapper 发请求(它带完整 session/asac/ttid)。
     * 之前用 mtopsdk.Mtop.instance 直调一直无响应, 因为缺菜鸟的请求上下文。
     */
    public static String sendViaCainiaoRpc(final Context ctx, final String api, final String version,
                                            final String data, final long timeoutMs) {
        final java.util.concurrent.CountDownLatch latch = new java.util.concurrent.CountDownLatch(1);
        final String[] holder = new String[]{null};
        final String[] err = new String[]{null};
        try {
            ClassLoader cl = ctx != null ? ctx.getClassLoader() : ApiDirect.class.getClassLoader();
            Class<?> reqCls = Reflect.findClass("com.ali.user.open.core.model.RpcRequest", cl);
            Class<?> cbCls = Reflect.findClass("com.ali.user.open.core.model.RpcRequestCallbackWithCode", cl);
            Class<?> wrapperCls = Reflect.findClass("com.ali.user.open.mtop.rpc.MTOPWrapper", cl);
            Object req = Reflect.newInstance(reqCls);
            // target / version
            try {
                java.lang.reflect.Field f = reqCls.getField("target");
                f.set(req, api);
            } catch (Throwable ignored) { }
            try {
                java.lang.reflect.Field f = reqCls.getField("version");
                f.set(req, version);
            } catch (Throwable ignored) { }
            // data(JSON) -> paramNames / paramValues
            java.util.ArrayList<String> names = new java.util.ArrayList<>();
            java.util.ArrayList<String> values = new java.util.ArrayList<>();
            try {
                org.json.JSONObject jo = new org.json.JSONObject(data == null ? "{}" : data);
                java.util.Iterator<String> it = jo.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    names.add(k);
                    values.add(jo.opt(k) == null ? "" : String.valueOf(jo.opt(k)));
                }
            } catch (Throwable ignored) { }
            if (!names.isEmpty()) {
                try {
                    java.lang.reflect.Field f = reqCls.getField("paramNames");
                    f.set(req, names);
                    java.lang.reflect.Field f2 = reqCls.getField("paramValues");
                    f2.set(req, values);
                } catch (Throwable ignored) { }
            }
            // 回调
            Object callback = java.lang.reflect.Proxy.newProxyInstance(
                    cl, new Class<?>[]{cbCls}, new java.lang.reflect.InvocationHandler() {
                        @Override
                        public Object invoke(Object proxy, java.lang.reflect.Method m, Object[] a) {
                            try {
                                String mn = m.getName();
                                if ("onSuccess".equals(mn)) {
                                    Object resp = a != null && a.length > 0 ? a[0] : null;
                                    holder[0] = respToJson(resp);
                                } else if ("onError".equals(mn) || "onSystemError".equals(mn)) {
                                    err[0] = (a != null && a.length > 0 && a[0] != null)
                                            ? String.valueOf(a[0]) : mn;
                                    if (a != null && a.length > 1 && a[1] != null) {
                                        holder[0] = respToJson(a[1]);
                                    }
                                }
                                latch.countDown();
                            } catch (Throwable ignored) {
                            }
                            return null;
                        }
                    });
            Object wrapper = Reflect.callStaticMethod(wrapperCls, "getInstance");
            if (wrapper == null) {
                log("[mtsdk-rpc] getInstance fail");
                return null;
            }
            java.lang.reflect.Method m = null;
            for (java.lang.reflect.Method mm : wrapperCls.getMethods()) {
                if ("remoteBusiness".equals(mm.getName()) && mm.getParameterCount() == 3) { m = mm; break; }
            }
            if (m == null) { log("[mtsdk-rpc] remoteBusiness not found"); return null; }
            m.invoke(wrapper, req, null, callback);
            latch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (holder[0] != null && holder[0].length() > 4) {
                log("[mtsdk-rpc] " + api + " -> " + holder[0].length() + " bytes : "
                        + (holder[0].length() > 240 ? holder[0].substring(0, 240) : holder[0]));
                return holder[0];
            }
            log("[mtsdk-rpc] " + api + " -> 无响应" + (err[0] != null ? (" err=" + err[0]) : ""));
            return null;
        } catch (Throwable t) {
            log("[mtsdk-rpc] fail: " + t);
            return null;
        }
    }

    /** RpcResponse -> JSON 字符串(优先取 returnValue, 它就是响应体) */
    private static String respToJson(Object resp) {
        try {
            if (resp == null) return null;
            Class<?> c = resp.getClass();
            try {
                java.lang.reflect.Field f = c.getField("success");
                boolean ok = Boolean.TRUE.equals(f.get(resp));
                java.lang.reflect.Field fc = c.getField("code");
                Object code = fc.get(resp);
                java.lang.reflect.Field fr = c.getField("returnValue");
                Object rv = fr.get(resp);
                org.json.JSONObject o = new org.json.JSONObject();
                o.put("success", ok);
                o.put("code", code);
                if (rv != null) {
                    if (rv instanceof String) {
                        try { o.put("data", new org.json.JSONObject((String) rv)); }
                        catch (Throwable t2) { o.put("data", rv); }
                    } else if (rv instanceof org.json.JSONObject) {
                        o.put("data", rv);
                    } else {
                        o.put("data", rv);
                    }
                }
                return o.toString();
            } catch (Throwable ignored) {
                return String.valueOf(resp);
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * v1.3.5 菜鸟进程内直调：mtopsdk 通用栈（Mtop.instance）。菜鸟进程内 mtopsdk 完整存在，
     * 全局 MtopFinishEvent hook 已挂 → 响应自动落盘 rh_resp_<尾段>.json。
     */
    public static String sendViaMtopsdkNow(ClassLoader hostCl, String api, String version, String jsonParams, long timeoutMs) {
        try {
            String path = sendViaMtopsdk(hostCl, api, version, jsonParams);
            if (path == null) return null;
            File f = new File(path);
            long deadline = System.currentTimeMillis() + timeoutMs;
            // 关键: 先取"发送前"的指纹, 之后只在指纹变化时才算新响应
            long fp0 = f.exists() ? (f.length() * 31 + f.lastModified()) : -1L;
            // v1.3.7 不再删除旧响应(App 自己落的是唯一数据源), 改用备份, 直调失败时恢复
            java.io.File bak = null;
            try {
                if (f.exists() && f.length() > 0) {
                    bak = new java.io.File(f.getParentFile(), f.getName() + ".bak");
                    f.renameTo(bak);
                }
            } catch (Throwable ignored) {
            }
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(300);
                if (!f.exists()) continue;
                long fp = f.length() * 31 + f.lastModified();
                if (fp == fp0) continue;
                byte[] b = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                in.read(b);
                in.close();
                String s = new String(b, "UTF-8");
                if (s != null && s.length() > 8) return s;
            }
            // v1.3.7 无新响应 -> 恢复备份(别把 App 落的原始响应弄丢)
            try {
                if (bak != null && bak.exists() && (!f.exists() || f.length() < 4)) {
                    bak.renameTo(f);
                }
            } catch (Throwable ignored) {
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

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
            // v1.3.7 逐项容错: 任一 setter 缺失/异常都不应让整次直调失败
            try { Reflect.callMethod(mreq, "setApiName", api); }
            catch (Throwable e1) { log("[mtsdk] setApiName fail: " + e1); }
            try { Reflect.callMethod(mreq, "setVersion", version); }
            catch (Throwable e1) { log("[mtsdk] setVersion fail: " + e1); }
            if (jsonParams != null && jsonParams.length() > 2) {
                try { Reflect.callMethod(mreq, "setData", jsonParams); }
                catch (Throwable e1) { log("[mtsdk] setData fail: " + e1); }
            }
            try { Reflect.callMethod(mreq, "setNeedEcode", Boolean.FALSE); } catch (Throwable ignored) { }
            // v1.3.11 直调用 FALSE: TRUE 时请求会卡在本地不进 mtop 构建层(实测 WARN)
            //   (证据: 菜鸟 9 个任务全部 FAIL_SYS_SESSION_EXPIRED, 而 App 侧 autoLogin SUCCESS)
            try { Reflect.callMethod(mreq, "setNeedSession", Boolean.FALSE); } catch (Throwable ignored) { }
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
                        new java.lang.reflect.InvocationHandler() {
                            @Override
                            public Object invoke(Object proxy, java.lang.reflect.Method mth, Object[] args) {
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
                            }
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
            String tail = api;   // fix62: 完整 api 名
            java.io.File f0 = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + api + ".json");
            if (f0.exists()) return f0.getAbsolutePath();
            return new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json").getAbsolutePath();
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