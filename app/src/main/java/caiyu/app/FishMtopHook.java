package caiyu.app;

import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.LinkedHashSet;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;

/**
 * 淘系 mtop Hook：
 * 1. 侦察 —— 目标 App 发出的每一个 mtop 请求（api/version/data）全部打日志，
 *    走一遍"闲鱼币-赚更多"任务流程即可拿到全部任务接口。
 * 2. 借壳直调 —— 广播设置待发请求；App 下一次发出任意 mtop 请求时，在
 *    MtopBuilder.createMtopContext 之后把该请求的 api/version/data 偷梁换柱成
 *    我们的目标。签名、登录态、session、设备上下文 100% 复用 App 自己的，
 *    服务端视角就是一个完全合法的请求。响应由包装过的 listener 捕获打日志。
 *
 * 用法（root shell）：
 *   adb shell am broadcast -a caiyu.MTOP_CALL \
 *     --es api mtop.taobao.idle.xxx --es version 1.0 --es data '{"taskId":1}'
 * 结果看 LSPosed 日志里的 [hijack] 行。App 空闲时几秒内会有轮询请求触发发送。
 */
public final class FishMtopHook {
    /** v1.3.11 直调深度(>0 = 本响应来自我们自己的直调, 不得落盘覆盖官方数据) */
    public static volatile int directCallDepth = 0;


    /**
     * v1.3.9 借壳模式
     *   0 = 不借壳(纯被动捕获; 商店商品/任务领奖会拿不到响应)
     *   1 = 静默借壳(默认): 拉起原生页产生请求, 0.8s 后立刻回桌面 -> 只闪一下, 不长期占前台
     *   2 = 前台借壳(旧行为, 会把用户拽到闲鱼/菜鸟界面)
     */
    private static int borrowMode() {
        try {
            Context c = appCtx;
            if (c == null) return 1;
            android.content.SharedPreferences sp =
                    c.getSharedPreferences("config", android.content.Context.MODE_PRIVATE);
            String raw = sp.getString("config_json", null);
            if (raw == null || raw.isEmpty()) return 1;
            org.json.JSONObject o = new org.json.JSONObject(raw);
            if (!o.has("borrowMode")) return 1;            // 默认静默借壳
            return Math.max(0, Math.min(2, o.optInt("borrowMode", 1)));
        } catch (Throwable t) {
            return 1;
        }
    }

    /** 静默借壳: 拉起原生页产生请求, 之后立刻回桌面(只闪一下) */
    private static void silentBorrow(final String pkg, final String cls) {
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c",
                                "am start -n " + pkg + "/" + cls + " --activity-no-animation"});
                        p.waitFor();
                    } catch (Throwable ignored) {
                    }
                    try { Thread.sleep(800L); } catch (InterruptedException ignored) { return; }
                    try {
                        Process p2 = Runtime.getRuntime().exec(new String[]{"su", "-c",
                                "input keyevent KEYCODE_HOME"});
                        p2.waitFor();
                    } catch (Throwable ignored) {
                    }
                }
            }, "rh-silent-borrow").start();
        } catch (Throwable ignored) {
        }
    }


    private static final String TAG = "RewardHook";
    public static final String ACTION_MTOP_CALL = "caiyu.MTOP_CALL";

    /** v1.3.9 最近一次请求的 api 名(供请求参数学习用) */
    private static volatile String lastApiName = "";

    /** 待发送请求 {api, version, data}，下一次 App 请求时借壳发出。
     *  v1.3.2 防覆盖：加入待发时间戳，25s 内未消费的旧 pending 不被新广播冲掉
     *  （菜鸟后台静默期广播密集，覆盖 = 前面的全饿死）。 */
    private static volatile String[] pendingInvoke;
    private static volatile long pendingAt = 0;
    private static final long PENDING_TTL_MS = 25_000L;
    /** 模块运行所在 App 的 context（读写缓存文件用） */
    static volatile Context appCtx; // 包级可见（RhLocationContext 落盘需要）
    /** 宿主 classLoader（兼容版 fallback hook 用；v1.3.14 供共享调用器使用） */
    public static volatile ClassLoader hostCl;

    /* ---------- 兼容版自检/降级（2026-10-19：Android 17 + HyperOS 3 构造 hook 失效个案） ---------- */
    /** MtopFinishEvent 构造 hook 命中计数（0 = 构造 hook 在此 ROM 上失效） */
    static volatile int ctorHits = 0;
    /** MtopRequest.setApiName 方法 hook 命中计数 */
    static volatile int methodHits = 0;
    /** 方法级 fallback 事件 hook 是否已挂 */
    static volatile boolean fallbackArmed = false;
    /** 最近一条 direct 发出的 api（4s 内未出现在构建层则告警） */
    static volatile String directSentApi = null;

    private FishMtopHook() {}

    /**
     * #8 兜底借壳：菜鸟等 App 的 mtop SDK 路径不经过 MtopBuilder.createMtopContext
     * （实测菜鸟原生请求只调用 MtopRequest.setApiName/setVersion/setData，createMtopContext
     * 不进此分支），导致 pending 永久等不到载体、[hijack] request replaced 永不出现、
     * 借壳请求饿死。这里在 SDK 无关的请求构造层（MtopRequest setter）直接覆盖参数，
     * 两个 App 都用 MtopRequest，所以该路径对所有宿主通用。
     * v1.3.4 事务修复：setApiName 消费 pending 后置空 → setVersion/setData 读不到 →
     * 发出"新 api + 页面旧 data/version"的畸形请求（服务端 API_NOT_FOUNDED 实锤）。
     * 改为：api setter 时把 pending 存入 activeTx（事务），version/data setter 从 activeTx 取值，
     * 三个 setter 全部走完（或超时）后清事务。同一 pending 快照贯穿整个请求构造。
     */
    private static volatile String[] activeTx;

    /** v1.3.5 业务域判断（getBytedata 兜底捕获用） */
    private static boolean la_ok(String api) {
        String la = api.toLowerCase();
        return la.startsWith("mtop.taobao.idle") || la.startsWith("mtop.cainiao.")
                || la.startsWith("mtop.com.cainiao.") || la.startsWith("mtop.cnactivitycenter.")
                || la.startsWith("mtop.idle.interact.") || la.startsWith("mtop.idle.play.")
                || la.startsWith("mtop.idle.challenge.");
    }

    private static void hijackSetterIfPending(String which, XC_MethodHook.MethodHookParam param) {
        try {
            if ("api".equals(which)) {
                String[] p = pendingInvoke;
                // PENDING_MATCH: 改写是否命中(定位菜鸟"借壳改写未命中")
                try {
                    log("[pending-match] setApiName cur=" + param.args[0]
                            + " pending=" + (p == null ? "(null)" : p[0]));
                } catch (Throwable ignored) { }
                if (p == null) return;
                param.args[0] = p[0];
                activeTx = p;                       // 开启事务（version/data 沿用同一快照）
                pendingInvoke = null;
                pendingAt = 0;
                log("[hijack] request replaced -> api=" + p[0] + " v=" + p[1] + " data=" + p[2]);
            } else if ("version".equals(which)) {
                String[] p = activeTx;
                if (p != null) param.args[0] = p[1];
            } else if ("data".equals(which)) {
                String[] p = activeTx;
                if (p != null) {
                    param.args[0] = p[2];
                    activeTx = null;                // data 是最后一个 setter → 事务完成
                }
            }
        } catch (Throwable t) {
            log("[hijack] setter override FAILED: " + t);
        }
    }

    public static void hook(final ClassLoader cl) {
        // HOOK_MTOPWRAPPER_ENTRY v1.3.7 真借壳入口
        try { log("[hijack-rpc] hook() enter"); hookMtopWrapper(cl); } catch (Throwable t) { log("[hijack-rpc] arm fail: " + t); }
        hostCl = cl;
        // ---------- 0. 高层协议栈响应捕获 ----------
        // HOST_CB_HOOK: 宿主 ApiCallBack 是抽象类, 我们构造不出同类型实例(IllegalArgumentException);
        //   改为 hook 它的 onSuccess(ResponseParameter), 宿主回调被触发时把响应交给我们。
        try {
            Class<?> cbCls = Reflect.findClass("com.taobao.idlefish.protocol.net.ApiCallBack", cl);
            Reflect.hookAllMethods(cbCls, "onSuccess", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        Object rsp = param.args != null && param.args.length > 0 ? param.args[0] : null;
                        if (rsp == null) return;
                        String api = "";
                        try {
                            java.lang.reflect.Method gm = rsp.getClass().getMethod("getApi");
                            Object v = gm.invoke(rsp);
                            if (v != null) api = String.valueOf(v);
                        } catch (Throwable ignored) {
                        }
                        String body = "";
                        try {
                            java.lang.reflect.Method gd = rsp.getClass().getMethod("getData");
                            Object v = gd.invoke(rsp);
                            if (v != null) body = String.valueOf(v);
                        } catch (Throwable ignored) {
                        }
                        String code = "";
                        try {
                            java.lang.reflect.Method gc = rsp.getClass().getMethod("getCode");
                            Object v = gc.invoke(rsp);
                            if (v != null) code = String.valueOf(v);
                        } catch (Throwable ignored) {
                        }
                        if (body.length() > 4) {
                            ApiDirect.onHostCallback(api, body, code);
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("[host-cb] ApiCallBack.onSuccess hooked");
        } catch (Throwable t) {
            log("[host-cb] hook fail: " + t);
        }
        /* ---------- 1. 请求侧侦察 ---------- */
        try {
            Class<?> reqCls = Reflect.findClass("mtopsdk.mtop.domain.MtopRequest", cl);
            Reflect.hookAllMethods(reqCls, "setApiName", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    methodHits++;
                    // #8 借壳兜底：pending 命中则直接改写 api（SDK 无关层，菜鸟也覆盖）
                    hijackSetterIfPending("api", param);
                    // 兼容版 direct 自检：发出的 api 出现在构建层 → 清除待告警标记
                    if (directSentApi != null && directSentApi.equals(String.valueOf(param.args[0]))) {
                        directSentApi = null;
                    }
                    log("[mtop-req] api = " + param.args[0]);
                    lastApiName = String.valueOf(param.args[0]);
                    // v1.3.9 接口自动学习: 归档真实 api 名(解决"一直抓不到接口"的历史痛点)
                    try {
                        RhApiLearner.note(appCtx, String.valueOf(param.args[0]), null);
                    } catch (Throwable ignored) {
                    }
                    // v1.3.9 学习【协议栈 api 名】: 直调要用 apiNameAndVersion(协议栈名),
                    //   传 mtop 名会 FAIL_SYS_API_NOT_FOUNDED(实测 api 字段为空)
                    try {
                        Object proto = Reflect.callMethod(param.thisObject, "getApiName");
                        if (proto != null) {
                            String ps = String.valueOf(proto);
                            if (ps.length() > 2 && !ps.startsWith("mtop.")) {
                                RhApiLearner.noteProto(appCtx, String.valueOf(param.args[0]), ps);
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    // v1.3.7 记录最近一次原生请求时间(供风控自愈判定"长时间无请求")
                    try { RhGuardService.noteMtopRequest(); } catch (Throwable ignored) { }
                }
            });
            Reflect.hookAllMethods(reqCls, "setVersion", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // #8 借壳兜底：pending 命中则改写 version
                    hijackSetterIfPending("version", param);
                    log("[mtop-req] version = " + param.args[0]);
                }
            });
            Reflect.hookAllMethods(reqCls, "setData", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    // #8 借壳兜底：pending 命中则改写 data
                    hijackSetterIfPending("data", param);
                    String raw = String.valueOf(param.args[0]);
                    // 1.1.2 位置上下文捕获（截断前喂原始体，快扫无命中零开销）
                    try {
                        RhLocationContext.capture(raw);
                    } catch (Throwable ignored) {
                    }
                    // B 类日志体量控制：data 全量可达数 KB（feeds 等高频接口一天几十 MB），截断 300 字符保诊断线索
                    String d = raw;
                    if (d.length() > 300) d = d.substring(0, 300) + "...(len=" + d.length() + ")";
                    log("[mtop-req] data = " + d);
                    // v1.3.9 参数学习: 记下真实请求参数(用于学 session/token 字段结构)
                    try { RhApiLearner.note(appCtx, lastApiName, d); } catch (Throwable ignored) { }
                    // v1.3.11 pointbank 货架配对: 用完整请求体提取 pointProductCode
                    try { noteShelfCode(lastApiName, raw); } catch (Throwable ignored) { }
                }
            });
            // v1.3.2 协议账本学习走 setter 层（SDK 无关）：菜鸟的请求不经过
            // MtopBuilder.createMtopContext（#8 实测），原来挂在 builder 上的
            // RhProtoBook.onRequest 在菜鸟进程零命中 → 菜鸟永远学不到模板。
            // setData 的下一拍 api 才是最终值，这里用 setApiName 命中时同步账本：
            // 由于 setApiName 先于 setData 调用，模板在 setData 时补记（api 已被 setter hook 改写后的值即最终值）。
            Reflect.hookAllMethods(reqCls, "setData", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object req = param.thisObject;
                        Object api = Reflect.callMethod(req, "getApiName");
                        if (api == null) return;
                        Object ver = Reflect.callMethod(req, "getVersion");
                        String a = String.valueOf(api);
                        String v = ver == null ? "1.0" : String.valueOf(ver);
                        String d = String.valueOf(param.args[0]);
                        RhProtoBook.onRequest(a, v, d);
                        // v1.3.4 内置抓包：请求侧（进程包名 = appCtx）
                        try {
                            Context pc = appCtx;
                            RhPacketCap.req(pc == null ? "?" : pc.getPackageName(), a, v, d);
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            /* ---------- v1.3.5 mtopsdk 响应捕获：hook setBytedata（数据写入时机截获，比 getter 可靠）----------
             *  实证：MtopFinishEvent 的 response getBytedata=null（空壳对象），真正数据在内部填充时经过 setter。 */
            try {
                Class<?> mrespCls2 = Reflect.findClass("mtopsdk.mtop.domain.MtopResponse", cl);
                Reflect.hookAllMethods(mrespCls2, "setBytedata", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            byte[] raw = (byte[]) param.args[0];
                            if (raw == null || raw.length < 40) return;
                            String body = new String(raw, "UTF-8");
                            if (!body.contains("ret")) return;
                            // 从响应 JSON 里拿 api 名（响应体内自含）
                            String a2 = "";
                            int p = body.indexOf("\"api\":\"");
                            if (p >= 0) { int q = body.indexOf('"', p + 7); if (q > p) a2 = body.substring(p + 7, q); }
                            if (a2.isEmpty()) a2 = "mtop.unknown";
                            Context pc = FishMtopHook.appCtx;
                            RhPacketCap.resp(pc == null ? "?" : pc.getPackageName(), a2, body, "SETTER", -1);
                            la_ok(a2);
                            writeTaskResp(a2, body);
                            XposedBridge.log("[RewardHook] [setter-resp] captured " + a2 + " len=" + body.length());
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("mtopsdk setBytedata hook armed");
            } catch (Throwable t) {
                log("setBytedata hook FAILED: " + t);
            }

            /* ---------- v1.3.5 mtopsdk 响应捕获（菜鸟进程 MtopFinishEvent 构造 hook 死掉时的兜底）----------
             *  hook MtopResponse.getBytedata：菜鸟 mtopsdk 直调响应都会过这里，拿 body 落盘。 */
            try {
                Class<?> mrespCls = Reflect.findClass("mtopsdk.mtop.domain.MtopResponse", cl);
                Reflect.hookAllMethods(mrespCls, "getBytedata", new XC_MethodHook() {
                    @Override
                    protected void afterHookedMethod(MethodHookParam param) {
                        try {
                            Object r = param.thisObject;
                            Object a = Reflect.callMethod(r, "getApi");
                            if (a == null) return;
                            String aS = String.valueOf(a);
                            Object retObj = Reflect.callMethod(r, "getRetCode");
                            byte[] raw = (byte[]) param.getResult();
                            String body = (raw != null) ? new String(raw, "UTF-8") : "";
                            Context pc = appCtx;
                            RhPacketCap.resp(pc == null ? "?" : pc.getPackageName(), aS, body,
                                    String.valueOf(retObj), -1);
                            // 与既有落盘通道一致（idleBiz/cainiaoBiz 判断简化为全落）
                            if (la_ok(aS)) writeTaskResp(aS, body);
                        } catch (Throwable ignored) {
                        }
                    }
                });
                log("mtopsdk resp getBytedata hook armed");
            } catch (Throwable t) {
                log("getBytedata hook FAILED: " + t);
            }
            log("mtop request spy armed");
        } catch (Throwable t) {
            log("mtop request hook FAILED: " + t);
        }

        /* ---------- 2. 借壳核心：createMtopContext 之后偷梁换柱 ---------- */
        try {
            Class<?> builderCls = Reflect.findClass("mtopsdk.mtop.intf.MtopBuilder", cl);
            Reflect.hookAllMethods(builderCls, "createMtopContext", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    final String[] p = pendingInvoke;
                    if (p == null) return;
                    try {
                        Object ctx = param.getResult();
                        if (ctx == null) return;

                        // 风控规避：优先借用前台请求；pageName 空但 App 在前台(backGround=false)也可
                        Object prop = getField(ctx, "property");
                        boolean bg = false;
                        Object pageName = null;
                        if (prop != null) {
                            pageName = getField(prop, "pageName");
                            Object bgFlag = getField(prop, "backGround");
                            bg = Boolean.TRUE.equals(bgFlag);
                        }
                        // 10-22 #8 修复：进入本分支时 pendingInvoke 必非空（即"我们要发请求"）。
                        // 旧逻辑对"明确的后台轮询"直接 return，导致菜鸟等纯后台功能永远等不到前台请求、
                        // 借壳请求饿死（[hijack] request replaced 不出现 + resolve FAILED）。
                        // 既然 api/version/data 会被我们完全覆盖，后台轮询照样可作载体，故不再跳过。
                        if (bg && (pageName == null || pageName.toString().length() == 0)) {
                            log("[hijack] carrier is background poll but pending exists -> reuse it");
                        }

                        pendingInvoke = null;
                        pendingAt = 0;
                        Object req = getField(ctx, "mtopRequest");
                        if (req == null) {
                            log("[hijack] ctx.mtopRequest is null, skip");
                            return;
                        }
                        // 诊断：记录被借掉的原始请求
                        Object origApi = Reflect.callMethod(req, "getApiName");
                        log("[hijack] carrier was: " + origApi);
                        Reflect.callMethod(req, "setApiName", p[0]);
                        Reflect.callMethod(req, "setVersion", p[1]);
                        Reflect.callMethod(req, "setData", p[2]);
                        Reflect.callMethod(req, "setNeedEcode", Boolean.FALSE);
                        Reflect.callMethod(req, "setNeedSession", Boolean.FALSE);

                        // 包装 listener 以捕获响应
                        Object listener = getField(ctx, "mtopListener");
                        if (listener != null) {
                            try {
                                Object proxy = proxyListener(cl, listener);
                                setField(ctx, "mtopListener", proxy);
                            } catch (Throwable t) {
                                log("[hijack] listener wrap failed: " + t);
                            }
                        }
                        log("[hijack] request replaced -> api=" + p[0] + " v=" + p[1] + " data=" + p[2]);
                    } catch (Throwable t) {
                        log("[hijack] FAILED: " + t);
                    }
                }
            });
            log("hijack armed on MtopBuilder.createMtopContext");        } catch (Throwable t) {
            log("createMtopContext hook FAILED: " + t);
        }

        /* ---------- 2.2 流量配对请求侧（v1.0.8）：注册在 hijack 之后，拿到最终 api/data ---------- */
        try {
            Class<?> builderCls2 = Reflect.findClass("mtopsdk.mtop.intf.MtopBuilder", cl);
            Reflect.hookAllMethods(builderCls2, "createMtopContext", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    try {
                        Object ctx = param.getResult();
                        if (ctx == null) return;
                        Object req = getField(ctx, "mtopRequest");
                        if (req == null) return;
                        Object api = Reflect.callMethod(req, "getApiName");
                        if (api == null) return;
                        Object data = Reflect.callMethod(req, "getData");
                        String ds = data == null ? "" : String.valueOf(data);
                        RhTrafficPair.onRequest(String.valueOf(api), ds);
                        RhTokenVault.scanRequest(String.valueOf(api), ds);
                        // v1.2.0 协议账本：全量抄录目标接口请求模板（api/version/data），供自动回放
                        try {
                            Object ver = Reflect.callMethod(req, "getVersion");
                            RhProtoBook.onRequest(String.valueOf(api),
                                    ver == null ? "1.0" : String.valueOf(ver), ds);
                        } catch (Throwable ignored) {
                        }
                    } catch (Throwable ignored) {
                    }
                }
            });
            log("traffic pair request side armed");
        } catch (Throwable t) {
            log("pair request hook FAILED: " + t);
        }

        /* ---------- 2.5 全局响应监听：App 自己的任务列表/领奖响应直接落盘 ---------- */
        try {
            final Class<?> finishEvtCls = Reflect.findClassIfExists("mtopsdk.mtop.common.MtopFinishEvent", cl);
            if (finishEvtCls == null) {
                log("finish event class not found, ctor hook skipped（响应靠 fallback 兜底）");
                return;
            }
            Reflect.hookAllConstructors(finishEvtCls, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    ctorHits++;
                    try {
                        boolean fed = false;
                        if (param.args != null) {
                            // 7.28.60 构造签名不再保证 args[0]=MtopResponse：遍历全部参数，
                            // handleMtopFinishEvent 内部有 isMtopResp 校验自动忽略非响应参数
                            for (Object a : param.args) {
                                if (a == null) continue;
                                handleMtopFinishEvent(finishEvtCls, a);
                                fed = true;
                            }
                        }
                        if (!fed) {
                            // 无参构造变体：响应经 setter 后填，构造点从对象字段捞一次
                            Object inner = null;
                            try {
                                inner = Reflect.callMethod(param.thisObject, "getMtopResponse");
                            } catch (Throwable ignored) {
                            }
                            if (inner != null) handleMtopFinishEvent(finishEvtCls, inner);
                        }
                    } catch (Throwable t) {
                        logLimit("task-resp hook error: " + t);
                    }
                }
            });
            log("global task response listener armed");
        } catch (Throwable t) {
            log("finish event hook FAILED: " + t);
        }

        /* ---------- 3. 捕获 ttid（诊断信息） ---------- */
        try {
            final Class<?> mtopCls = Reflect.findClass("mtopsdk.mtop.intf.Mtop", cl);
            Reflect.hookAllMethods(mtopCls, "build", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    if (param.args != null) {
                        for (Object a : param.args) {
                            if (a instanceof String) {
                                log("[mtop-build] ttid=" + a);
                                break;
                            }
                        }
                    }
                }
            });
        } catch (Throwable ignored) {
        }

        /* ---------- 4. 广播触发入口 ---------- */
        try {
            Method attach = Application.class.getDeclaredMethod("attach", Context.class);
            XposedBridge.hookMethod(attach, new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    registerInvoker((Context) param.args[0]);
                }
            });
        } catch (Throwable t) {
            log("application attach hook FAILED: " + t);
        }

        /* ---------- 5. v1.2.2 滑块自动过验证（WebView nc 检测 + 注入滑动） ---------- */
        try {
            RhSliderHelper.hook(cl, appCtx);
            // v1.3.8 原生滑块(阿里安全 ContainerActivity) —— WebView 方案对原生滑块无效
            try { RhSliderHelper.hookNativeSlider(cl); } catch (Throwable ignored) { }
        } catch (Throwable t) {
            log("[slider] arm FAILED: " + t);
        }
    }

    /**
     * v1.3.7 通道探测：菜鸟域接口不响应, 先弄清菜鸟到底用哪条请求通道。
     * 打印候选入口的调用(类名#方法 + 可能的 api 字符串), 只记日志不改行为。
     */
    public static void probeChannels(final ClassLoader cl) {
        try {
            final String[] classes = {
                    "mtopsdk.mtop.domain.MtopRequest",
                    "mtopsdk.mtop.domain.MtopBuilder",
                    "mtopsdk.mtop.common.Mtop",
                    "mtopsdk.mtop.intf.Mtop",
                    "mtopsdk.mtop.domain.MtopResponse",
                    "com.cainiao.wireless.network.CNMtopBusinessUtils",
                    "com.cainiao.wireless.mtop.combine.a",
                    "com.cainiao.wireless.mtop.combine.b",
                    "com.cainiao.wireless.mtop.combine.c",
                    "com.cainiao.wireless.mtop.combine.config.BaseCombineConfig",
                    "com.cainiao.wireless.mvp.model.impl.mtop.common.ECNMtopRequestType",
                    "com.cainiao.wireless.mvp.model.impl.mtop.AppVersionAPIAtlasImpl",
                    "com.cainiao.wireless.mtop.response.MtopResponse",
                    "com.cainiao.wireless.components.hybrid.helper.ProtocolHelper",
                    "com.alibaba.wireless.security.openplatform.ANet",
                    "com.alibaba.wireless.security.aliopsec.SecBody",
                    "com.alibaba.wireless.security.openplatform.ISecComponent",
                    "com.cainiao.wireless.protocol.PApiContext",
                    "com.taobao.idlefish.xmc.XModuleCenter" };
            final String[] methods = {"setApiName", "setApi", "setRequestApi", "setUrl", "setData",
                    "executeRequest", "syncRequest", "sendRequest", "asyncRequest", "build",
                    "request", "send", "execute", "commit", "performRequest", "post"};
            for (final String cn : classes) {
                Class<?> cc = null;
                try { cc = Reflect.findClassIfExists(cn, cl); } catch (Throwable ignored) { }
                if (cc == null) continue;
                final Class<?> c = cc;
                // v1.3.7 全方法模式: 把该类所有方法都挂上探针, 任何调用都打印(只在真被调用时输出)
                final java.util.Set<String> hooked = new java.util.HashSet<>();
                try {
                    for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                        if (m.isSynthetic() || m.isBridge()) continue;
                        String mn = m.getName();
                        if (!hooked.add(mn)) continue;
                        try {
                            XposedBridge.hookMethod(m, new XC_MethodHook() {
                                @Override
                                protected void beforeHookedMethod(MethodHookParam param) {
                                    try {
                                        StringBuilder sb = new StringBuilder("[probe] ");
                                        sb.append(c.getName()).append('#').append(mn);
                                        for (Object a : param.args) {
                                            if (a == null) continue;
                                            String v = String.valueOf(a);
                                            if (v.length() > 100) v = v.substring(0, 100);
                                            if (v.contains("mtop") || v.contains("cainiao")
                                                    || (v.length() > 10 && v.indexOf('.') > 3)) {
                                                sb.append(" arg=").append(v);
                                            }
                                        }
                                        log(sb.toString());
                                    } catch (Throwable ignored) { }
                                }
                            });
                        } catch (Throwable ignored) { }
                    }
                } catch (Throwable ignored) { }
                log("[probe] armed " + cn);
            }
        } catch (Throwable t) {
            log("[probe] fail: " + t);
        }
    }


    /**
     * v1.3.7 真借壳：改写菜鸟/淘宝自己发出的 RpcRequest(target/version/paramNames/paramValues)。
     * 菜鸟的 mtop 最终走 com.ali.user.open.mtop.rpc.MTOPWrapper#buildMtopRequest,
     * 这里把 api 名与 data 换成我们要的, 由 App 自己的请求通道发出去 → 响应必然回来。
     */
    private static void hijackRpcRequest(Object req) {
        try {
            java.lang.reflect.Field ft = req.getClass().getField("target");
            Object tv = ft.get(req);
            if (tv != null && String.valueOf(tv).startsWith("mtop.")) {
                captureRpcTemplate(String.valueOf(tv), req);
            }
        } catch (Throwable ignored) { }
        try {
            String[] pend = pendingInvoke;
            if (pend == null || pend[0] == null) return;
            String api = pend[0];
            String ver = pend[1] == null ? "1.0" : pend[1];
            String data = pend[2] == null ? "{}" : pend[2];
            Class<?> rc = req.getClass();
            java.lang.reflect.Field fTarget = rc.getField("target");
            java.lang.reflect.Field fVer = rc.getField("version");
            java.lang.reflect.Field fNames = rc.getField("paramNames");
            java.lang.reflect.Field fValues = rc.getField("paramValues");
            fTarget.set(req, api);
            fVer.set(req, ver);
            // data 的键值 -> paramNames/paramValues
            java.util.ArrayList<String> names = new java.util.ArrayList<>();
            java.util.ArrayList<String> values = new java.util.ArrayList<>();
            try {
                org.json.JSONObject jo = new org.json.JSONObject(data);
                java.util.Iterator<String> it = jo.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    names.add(k);
                    values.add(jo.opt(k) == null ? "" : String.valueOf(jo.opt(k)));
                }
            } catch (Throwable ignored) {
            }
            if (!names.isEmpty()) {
                fNames.set(req, names);
                fValues.set(req, values);
            }
            pendingInvoke = null;   // 只改写一次
            log("[hijack-rpc] rewritten -> " + api + " v" + ver + " data=" + data);
        } catch (Throwable t) {
            log("[hijack-rpc] fail: " + t);
        }
    }


    /** 捕获到的真实 RpcRequest 模板(菜鸟域直调用, 解决 401/406) */
    private static final java.util.concurrent.ConcurrentHashMap<String, String> RPC_TPL =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 记录一次真实请求的模板字段(target/version/实例名/编码开关/data) */
    private static void captureRpcTemplate(String api, Object req) {
        try {
            if (req == null || api == null) return;
            Class<?> c = req.getClass();
            org.json.JSONObject t = new org.json.JSONObject();
            String[] fs = {"target", "version", "mtopInstanceName", "mtopInstanceType",
                    "NEED_ECODE", "NEED_SESSION", "SHOW_LOGIN_UI"};
            for (String f : fs) {
                try {
                    java.lang.reflect.Field fl = c.getField(f);
                    Object v = fl.get(req);
                    if (v != null) t.put(f, v instanceof String ? v : String.valueOf(v));
                } catch (Throwable ignored) { }
            }
            try {
                java.lang.reflect.Field fl = c.getField("paramNames");
                java.lang.reflect.Field fv = c.getField("paramValues");
                Object ns = fl.get(req);
                Object vs = fv.get(req);
                if (ns instanceof java.util.List && vs instanceof java.util.List) {
                    org.json.JSONObject data = new org.json.JSONObject();
                    java.util.List<?> nl = (java.util.List<?>) ns;
                    java.util.List<?> vl = (java.util.List<?>) vs;
                    for (int i = 0; i < nl.size() && i < vl.size(); i++) {
                        data.put(String.valueOf(nl.get(i)), String.valueOf(vl.get(i)));
                    }
                    t.put("data", data);
                }
            } catch (Throwable ignored) { }
            java.io.File dir = FishMtopHook.appCtx.getFilesDir();
            java.io.File f = new java.io.File(dir, "rh_rpc_tpl.json");
            org.json.JSONObject all = new org.json.JSONObject();
            try {
                if (f.exists()) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    all = new org.json.JSONObject(new String(b, "UTF-8"));
                }
            } catch (Throwable ignored) { }
            all.put(api, t.toString());
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(all.toString());
            w.close();
            log("[rpc-tpl] captured " + api + " -> " + t.toString());
        } catch (Throwable t) {
            log("[rpc-tpl] fail: " + t);
        }
    }

    /** 挂上 MTOPWrapper 借壳钩子(两个实现: open / mobile) */
    public static void hookMtopWrapper(final ClassLoader cl) {
        for (final String cn : new String[]{
                "com.ali.user.open.mtop.rpc.MTOPWrapper",
                "com.ali.user.mobile.rpc.impl.MTOPWrapper"}) {
            try {
                Class<?> c = Reflect.findClassIfExists(cn, cl);
                if (c == null) { log("[hijack-rpc] class not found: " + cn); continue; }
                log("[hijack-rpc] class found: " + cn);
                for (final java.lang.reflect.Method m : c.getDeclaredMethods()) {
                    if (!m.getName().equals("buildMtopRequest")) continue;
                    log("[hijack-rpc] hook method " + cn + "#buildMtopRequest");
                    if (m.getParameterCount() != 1) continue;
                    XposedBridge.hookMethod(m, new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            try {
                                hijackRpcRequest(param.args[0]);
                            } catch (Throwable ignored) {
                            }
                        }
                    });
                }
                log("[hijack-rpc] armed " + cn);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 写公共目录报告：/sdcard/Download/<name>（跨 App 可读，菜鱼 UI 直接读） */
    static void writePublicReport(String name, String content) {
        try {
            java.io.File dir = new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), "Download");
            if (!dir.exists()) dir.mkdirs();
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, name), false);
            w.write(content == null ? "" : content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 广播接收器是否已注册(防重复注册导致广播多次触发) */
    private static volatile boolean invokerRegistered = false;

    public static synchronized void registerInvoker(final Context ctx) {
        if (invokerRegistered) return;
        try {
            appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            RhFileLog.init(appCtx); // B 类运行日志就绪（Application 上下文最早可用点）
            RhTokenVault.init(appCtx); // v1.0.8：token 保险库加载（files/zhushou_tokens.json）
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    final String api = intent.getStringExtra("api");
                    if (api == null) return;
                    // 只在主进程执行：子进程没有 mtop SDK
                    String proc = null;
                    try {
                        proc = (String) Application.class.getMethod("getProcessName").invoke(null);
                    } catch (Throwable ignored) {
                    }
                    if (proc != null && proc.contains(":")) return;
                    // 进程包名判定：闲鱼主进程跑完整引擎+Socket；菜鸟主进程只做借壳中继
                    boolean isIdle = "com.taobao.idlefish".equals(appCtx.getPackageName());
                    boolean isCainiao = "com.cainiao.wireless".equals(appCtx.getPackageName());
                    // v1.3.6 预热：任意目标进程内直调一次已知接口，把 mtopsdk 上下文热起来
                    if ("__WARM_UP__".equals(api)) {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    if (isCainiao) {
                                        String rep = RhCainiaoNative.warmUp(appCtx);
                                        log("[warmup] cainiao done");
                                    } else {
                                        // 空闲域: 用 RhMedal.shopList 直调一次即可预热
                                        String rep = RhMedal.shopList(appCtx, "XIANYU_MEDAL");
                                        log("[warmup] idle done: "
                                                + (rep == null ? "null" : String.valueOf(rep.length())));
                                    }
                                } catch (Throwable t) {
                                    log("[warmup] fail: " + t);
                                }
                            }
                        }, "rh-warmup").start();
                        return;
                    }
                    // v1.3.7 找裹酱 / 赚裹酱任务: 必须在【菜鸟进程】内执行
                    //   (在闲鱼进程发菜鸟域接口必然失败 —— 协议栈不匹配)
                    if (isCainiao && ("__CAINIAO_FIND__".equals(api) || "__CAINIAO_TASK__".equals(api))) {
                        final boolean isFind = "__CAINIAO_FIND__".equals(api);
                        pendingInvoke = null;   // 清掉旧 pending, 避免 pending busy 拦掉本次任务
                        pendingAt = 0;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    String rep = isFind
                                            ? RhCainiao.findAndClaim(appCtx)
                                            : RhCainiao.runTasks(appCtx);
                                    writePublicReport(isFind ? "rh_cainiao_find.txt" : "rh_cainiao_task.txt", rep);
                                    Intent back = new Intent("caiyu.RESULT");
                                    back.setPackage("caiyu");
                                    back.putExtra("report", rep == null ? "" : rep);
                                    appCtx.sendBroadcast(back);
                                    log("[cainiao-task] " + (isFind ? "find" : "task") + " done");
                                } catch (Throwable t) {
                                    log("[cainiao-task] fail: " + t);
                                }
                            }
                        }, "rh-cn-task-" + api).start();
                        return;
                    }
                    // v1.3.6 菜鸟任务入口：菜鸟主进程执行(菜鸟域接口必须由菜鸟进程发)
                    if (isCainiao && "__CAINIAO_TASKS__".equals(api)) {
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    // v1.3.7 借壳顺序修正:
                                    //   ① 先把目标 api 挂进 pending
                                    //   ② 再让菜鸟 App 自己发请求(被 setApiName/setData hook 改写成目标 api)
                                    //   ③ 等响应落盘, 逐个目标推进
                                    final String[] borrowTargets = {
                                            "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn",
                                            "mtop.cainiao.cncreditmarket.breed.selectandinitcredit.cn",
                                            "mtop.cainiao.interact.sdk.gateway.mapsearch.cn",
                                            "mtop.cainiao.pcs.package.check.cn" };
                                    StringBuilder prog = new StringBuilder();
                                    prog.append("📋 菜鸟任务(借壳执行) ")
                                            .append(new java.text.SimpleDateFormat("MM-dd HH:mm:ss")
                                                    .format(new java.util.Date())).append('\n');
                                    for (String tgt : borrowTargets) {
                                        String tpl = "{}";
                                        try {
                                            org.json.JSONObject tj = RhProtoBook.templateByApiAny(tgt);
                                            if (tj != null) {
                                                String v = tj.optString("data", "");
                                                if (v != null && v.length() > 2) tpl = v;
                                            }
                                        } catch (Throwable ignored) { }
                                        // v1.3.7 借壳: 持续重挂 pending(每 2.5s 一次), 只要 App 在前台发请求就会命中
                                        boolean hit = false;
                                        String got = null;
                                        for (int round = 0; round < 24 && !hit; round++) {
                                            pendingInvoke = new String[]{tgt, "1.0", tpl};
                                            pendingAt = System.currentTimeMillis();
                                            if (round == 0) log("[borrow] pending=" + tgt + " data=" + tpl);
                                            // 唤醒原生页(首页), 让 App 自身产生 mtop 请求
                                            if (round == 0) {
                                                // v1.3.9 借壳三级模式:
                                                //   0=不借壳(纯被动捕获) 1=静默借壳(默认, 拉起后 0.8s 立刻回桌面)
                                                //   2=前台借壳(旧行为, 会把用户拽到闲鱼/菜鸟界面)
                                                // 注: 商店商品列表 / 任务领奖响应都依赖借壳 -> 完全关掉就取不到数据
                                                try {
                                                    int mode = borrowMode();
                                                    if (mode >= 1) {
                                                        silentBorrow("com.cainiao.wireless",
                                                                "com.cainiao.wireless.thirdroute.OpenGuoGuoUrlActivity");
                                                        log("[borrow] mode=" + mode + " (1=静默 2=前台)");
                                                    } else {
                                                        log("[borrow] off (被动捕获)");
                                                    }
                                                } catch (Throwable ignored) { }
                                            }
                                            Thread.sleep(2500);
                                            String f = readCacheFile("rh_resp_" + tgt + ".json");
                                            if (f != null && f.length() > 40) { got = f; hit = true; }
                                        }
                                        pendingInvoke = null;
                                        prog.append("· ").append(tgt.substring(tgt.lastIndexOf('.') + 1))
                                                .append(" -> ")
                                                .append(got == null ? "未命中(App 未在前台发请求)" : ("已回 " + got.length() + " 字节"))
                                                .append('\n');
                                    }
                                    pendingInvoke = null;
                                    String rep = prog.toString();
                                    try { rep += "\n" + RhCainiaoNative.runAll(appCtx); } catch (Throwable ignored) { }
                                    writePublicReport("rh_cainiao_task.txt", rep);
                                    // 回传给菜鱼 App(它读不到别的 App 的 Android/data)
                                    Intent back = new Intent("caiyu.RESULT");
                                    back.setPackage("caiyu");
                                    back.putExtra("report", rep == null ? "" : rep);
                                    appCtx.sendBroadcast(back);
                                    log("[cainiao-tasks] done (" + (rep == null ? 0 : rep.length()) + " chars)");
                                } catch (Throwable t) {
                                    log("[cainiao-tasks] fail: " + t);
                                }
                            }
                        }, "rh-cainiao-tasks").start();
                        return;
                    }
                    // 全自动任务引擎入口（仅闲鱼主进程；菜鸟不跑闲鱼任务）
                    if (isIdle && "__RUN_TASKS__".equals(api)) {
                        FishTaskAuto.launch(appCtx, intent.getStringExtra("extras"));
                        log("[tasks] engine launched via broadcast");
                        return;
                    }
                    // 报告回传：把上次结果经广播发回模块 UI（仅闲鱼主进程）
                    if (isIdle && "__GET_RESULT__".equals(api)) {
                        final String rep = readCacheFile("rh_tasks_result.txt");
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    Intent back = new Intent("caiyu.RESULT");
                                    back.setPackage("caiyu");
                                    back.putExtra("report", rep == null ? "" : rep);
                                    appCtx.sendBroadcast(back);
                                    log("[tasks] result sent back (" + (rep == null ? 0 : rep.length()) + " chars)");
                                } catch (Throwable t) {
                                    log("[tasks] result sendback FAILED: " + t);
                                }
                            }
                        }, "rh-result").start();
                        return;
                    }
                    String version = intent.getStringExtra("version");
                    String data = intent.getStringExtra("data");
                    // data 也可从缓存文件读取（避免 adb shell 转义问题）
                    if (data == null || data.length() == 0) {
                        data = readCacheFile("rh_data.json");
                    }
                    // v1.3.2 防覆盖：旧 pending 尚在 TTL 内（未消费）→ 拒绝新广播冲掉
                    // （菜鸟后台静默期借壳广播密集，直接覆盖 = 前面的请求全饿死）
                    String[] old = pendingInvoke;
                    if (old != null && System.currentTimeMillis() - pendingAt < PENDING_TTL_MS) {
                        log("[hijack] pending busy (" + old[0] + "), reject new: " + api);
                        return;
                    }
                    pendingInvoke = new String[]{
                            api,
                            version == null ? "1.0" : version,
                            data == null ? "{}" : data};
                    pendingAt = System.currentTimeMillis();
                    log("[hijack] pending set: " + api + " data=" + data + " (waiting next request)");
                    // 直调通道优先：仅闲鱼主进程走自有 ApiProtocol 协议栈（菜鸟无此协议栈，强制不发生直调）
                    String mode = intent.getStringExtra("mode");
                    if (isIdle && (mode == null || !"hijack".equals(mode))) {
                        final String dApi = api;
                        final String dVer = version == null ? "1.0" : version;
                        final String dData = data == null ? "{}" : data;
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                // v1.3.9 直调前用【学习到的真实请求参数】补会话字段
                                //   直调缺 session -> FAIL_SYS_SESSION_EXPIRED -> 只能靠借壳
                                String dData2 = dData;
                                try {
                                    dData2 = RhApiLearner.fillSession(appCtx, dApi, dData);
                                } catch (Throwable ignored) {
                                }
                                boolean ok = ApiDirect.send(appCtx.getClassLoader(), dApi, dVer, dData2);
                                if (ok) {
                                    pendingInvoke = null; // 直调成功，取消借壳
                                    log("[direct] done, hijack cancelled");
                                } else {
                                    log("[direct] failed, keeping hijack pending as fallback");
                                }
                            }
                        }, "rh-direct").start();
                    }
                }
            };
            invokerRegistered = true;
            IntentFilter filter = new IntentFilter(FishMtopHook.ACTION_MTOP_CALL);
            try {
                // Android 13+ 动态 receiver 需要导出 flag（RECEIVER_EXPORTED = 2）
                Context.class
                        .getMethod("registerReceiver", BroadcastReceiver.class, IntentFilter.class, int.class)
                        .invoke(ctx, receiver, filter, 2);
            } catch (Throwable e) {
                ctx.registerReceiver(receiver, filter);
            }
            log("mtop invoker armed: am broadcast -a " + ACTION_MTOP_CALL + " --es api <api> [--es data <json> 或 push rh_data.json]");
            // 引擎只在闲鱼主进程跑：菜鸟主进程只承接借壳广播（receiver 内逻辑），不重复启动 socket / 闲鱼定时任务
            final boolean isIdleMain = "com.taobao.idlefish".equals(appCtx.getPackageName());
            if (isIdleMain) {
                // 每日自动跑（免电脑值守）：主进程 Application 就绪后检查日期标记，当日未跑则延迟触发
                FishTaskAuto.autoRunDaily(appCtx);
                // v1.0.9 🐟 鱼塘任务自动跑：开关 pond=true 且当日未跑时延迟 40s 触发
                RhPondTask.autoRunDaily(appCtx);
                // v1.2.0 ⚡ 兑换助手定时调度：礼品店定时兑换 / 晚间抢兑 / 一分兑（配置开关热读）
                RhExchange.startScheduler(appCtx);
                // 闲鱼币余额日志（差分法今日领取）：每分钟取值写 zhushou_*.log，仅主进程
                FishTaskAuto.startCoinBalanceLogger(appCtx);
                // 菜鸟模块自动跑（v1.3.0）：借壳中继，由闲鱼主进程触发，不依赖菜鸟前台
                RhCainiao.autoRunDaily(appCtx);
                // OLIVER_CMD_V2: 会员页顶部「500 每日经验」(20s) + 会员4条任务(45s) 两路错开
                //   放在这里是因为启动早期 appCtx 还没就绪(会导致调度被静默跳过)
                try {
                    RhOlivertask.autoRunDailyExp(appCtx);
                } catch (Throwable tExp) {
                    log("[oliver-exp] start fail: " + tExp);
                }
                try {
                    RhOlivertask.autoRunDaily(appCtx);
                } catch (Throwable tOli) {
                    log("[oliver] start fail: " + tOli);
                }

                // v1.3.3 商店列表常驻缓存：后台每 5 分钟自动抓全部 8 个商店，
                // UI 打开即显示缓存（零等待）；抢购调度到点直接用最新缓存
                RhListCache.start(appCtx);
                // 报告 Socket 服务（仅主进程）：模块 UI 经 127.0.0.1:27715 免权限读取钓鱼报告，
                // 绕过 MIUI 跨 App 广播拦截与 scoped storage
                startReportServer();
            }
            // 兼容版自检：25s 后盘点两类 hook 命中数；构造 hook 0 命中（新 ROM 失效个案）
            // 则动态挂方法级 fallback（EventCenter 参数含 MtopFinishEvent 的分发方法）。
            // 25s 窗口：闲鱼启动后请求已批量出现，且先于 autoRunDaily 40s 首轮触发。
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(25000);
                    } catch (InterruptedException ignored) {
                    }
                    log("[compat] self-check @25s: ctorHits=" + ctorHits + " methodHits=" + methodHits);
                    if (ctorHits == 0 && !fallbackArmed) {
                        log("[compat] constructor hook DEAD on this ROM, arming method-level fallback...");
                        armFallbackRespHook();
                    }
                }
            }, "rh-compat").start();
        } catch (Throwable t) {
            log("register invoker receiver FAILED: " + t);
        }
    }

    /* ---------------- 报告 Socket 服务 ---------------- */

    /** 本机回环端口服务：accept → 收到含 REPORT 的请求 → 回写钓鱼报告全文 */
    private static void startReportServer() {
        String proc = null;
        try {
            proc = (String) Application.class.getMethod("getProcessName").invoke(null);
        } catch (Throwable ignored) {
        }
        if (proc != null && proc.contains(":")) return; // 仅主进程

        new Thread(new Runnable() {
            @Override
            public void run() {
                java.net.ServerSocket ss = null;
                try {
                    ss = new java.net.ServerSocket(RhUser.port(), 50,
                            java.net.InetAddress.getByName("127.0.0.1"));
                    try { writeInjectedMark(); } catch (Throwable ignored) { }
                    // v1.3.13 照抄 piggyhand v1.1.10 FishMtopHook 345-349 行:
                    //   会员 4 条任务 -> 延迟 45s; 会员页顶部「500 每日经验」-> 延迟 20s
                    //   两路错开, 不抢同一条 mtop 通道
                    log("[report-server] listening 127.0.0.1:" + RhUser.port()
                        + " (user=" + RhUser.userId() + ")");
                    while (true) {
                        final java.net.Socket s = ss.accept();
                        // 每连接独立线程：单连接挂起不能堵死服务（串行循环曾致 CLOSE_WAIT 堆积）
                        new Thread(new Runnable() {
                            @Override
                            public void run() {
                                try {
                                    log("[report-server] conn accepted");
                                    s.setSoTimeout(3000); // 读超时防永久挂起
                                    java.io.BufferedReader br = new java.io.BufferedReader(
                                            new java.io.InputStreamReader(s.getInputStream()));
                                    String req = br.readLine();
                                    log("[report-server] req=" + req);
                                    String body = "";
                                    if (req != null && req.trim().equals("PING")) {
                                        // v1.2.1 守护服务探活指令：闲鱼进程活着即回 PONG
                                        body = "PONG";
                                    } else if (req != null && req.trim().equals("REPORT")) {
                                        body = readCacheFile("rh_tasks_result.txt");
                                        if (body == null) body = "";
                                    } else if (req != null && req.startsWith("BENEFIT ")) {
            // v1.3.9 查单个任务的奖励数量(菜鱼 App 读不了引擎目录, 故走 socket)
            try {
                String id = req.substring("BENEFIT ".length()).trim();
                // 领取列表里的数字是 benefitId, 先用 benefitId, 再试 deliveryId
                String data = "{\"benefitId\":\"" + id + "\"}";
                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                        "mtop.taobao.idle.task.getolivertaskbenefit", "1.0", data, 12000L);
                if (body == null || body.length() < 8) {
                    String d2 = "{\"deliveryId\":\"" + id + "\"}";
                    body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                            "mtop.taobao.idle.task.getolivertaskbenefit", "1.0", d2, 12000L);
                }
            } catch (Throwable t) {
                body = "ERR " + t;
            }
        } else if (req != null && req.startsWith("TOKEN_TABLE")) {
            // v1.3.9 今日代币数据表(来源/数量/所属软件)
            try {
                body = RhTokenTable.toJson(RhTokenTable.build(appCtx));
            } catch (Throwable t) {
                body = "{\"total\":0,\"rows\":[]}";
            }
        } else if (req != null && req.startsWith("TOKEN_STAT")) {
            // v1.3.7 每日代币/积分统计(从任务报告汇总)
            try {
                body = RhTokenStat.build(appCtx);
            } catch (Throwable t) {
                body = "TOKEN_STAT fail: " + t;
            }
        } else if (req != null && req.startsWith("PLAN_LIST")) {
            // v1.3.7 任务计划表清单
            body = RhTaskPlan.list();
        } else if (req != null && req.startsWith("PLAN_RUN ")) {
            // v1.3.7 执行一个任务计划(引擎进程内逐接口执行并回读响应)
            final String key = req.substring("PLAN_RUN ".length()).trim();
            try {
                body = RhTaskPlan.run(appCtx, key);
            } catch (Throwable t) {
                body = "PLAN_RUN fail: " + t;
            }
        } else if (req != null && req.startsWith("API_TABLE")) {
            // v1.3.7 接口能力表(实测固化, UI 一键查看每个功能的真实状态)
            body = RhApiTable.dump();
        } else if (req != null && req.startsWith("SHOP_STATS")) {
            // v1.3.7 各商店商品数统计(来自公共目录档案)
            try {
                StringBuilder sb = new StringBuilder();
                // v1.3.7 公共目录(/sdcard/Download)别的 App 读不到(EACCES), 改读引擎自己的 cache
                java.io.File[] dirs = new java.io.File[]{
                        appCtx.getExternalCacheDir(),
                        appCtx.getFilesDir(),
                        appCtx.getExternalFilesDir(null)};
                String[] codes = {"XIANYU_MEDAL", "BEAN", "PACKAGE_STAR", "MALL", "SECKILL",
                        "XIANYU_BEAN", "FISH_POND_ANT_ENERGY"};
                for (String c : codes) {
                    java.io.File f = null;
                    for (java.io.File d : dirs) {
                        if (d == null) continue;
                        java.io.File t = new java.io.File(d, "caiyu_shelf_" + c + ".json");
                        if (t.exists() && t.length() > 100) {
                            f = t;
                            break;
                        }
                    }
                    if (f == null) continue;
                    int n = 0;
                    if (f.exists() && f.length() > 100) {
                        byte[] b = new byte[(int) f.length()];
                        java.io.FileInputStream in = new java.io.FileInputStream(f);
                        int r = in.read(b);
                        in.close();
                        if (r > 0) {
                            try {
                                org.json.JSONObject j = new org.json.JSONObject(new String(b, 0, r, "UTF-8"));
                                org.json.JSONArray a = j.optJSONArray("items");
                                n = a == null ? 0 : a.length();
                            } catch (Throwable ignored) {
                            }
                        }
                    }
                    sb.append(c).append('=').append(n).append('\n');
                }
                body = sb.toString();
            } catch (Throwable t) {
                body = "ERR " + t;
            }
        } else if (req != null && req.startsWith("POND_REPORT")) {
                                        // v1.0.9 鱼塘任务报告读取
                                        body = readCacheFile("rh_tasks_pond.txt");
                                        if (body == null) body = "NO_REPORT";
                                    } else if (req != null && req.startsWith("POND")) {
                                        // v1.0.9 鱼塘任务引擎触发（后台执行，结果 POND_REPORT 读）
                                        final Context pc = appCtx;
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    RhPondTask.run(pc);
                                                    log("[pond] engine done");
                                                } catch (Throwable t) {
                                                    log("[pond] engine fail: " + t);
                                                }
                                                // v1.3.13 照抄 小黄鱼源码的鱼塘任务(赚饲料+收能量+复核)
                                                try {
                                                    // FROZEN_POND: 把配置开关传给鱼塘任务
                                                    try {
                                                        ConfigManager pcfg = ConfigManager.load();
                                                        RhPondTask.setPondSwitches(pcfg != null && pcfg.pondClaimOn,
                                                                pcfg != null && pcfg.pondFeedOn);
                                                    } catch (Throwable ignored) {
                                                    }
                                                    StringBuilder psb2 = new StringBuilder();
                                                    String pr2 = RhPondTask.earnFeedAndEnergy(pc, psb2);
                                                    String txt2 = (pr2 == null || pr2.length() < 4) ? psb2.toString() : pr2;
                                                    log("[pond-earn] " + txt2.replace("\n", " | "));
                                                    try {
                                                        java.io.File pf2 = new java.io.File(
                                                                pc.getExternalCacheDir(), "rh_pond_earn.txt");
                                                        java.io.FileWriter pw2 = new java.io.FileWriter(pf2, false);
                                                        pw2.write(txt2);
                                                        pw2.close();
                                                    } catch (Throwable ignored) { }
                                                } catch (Throwable t2) {
                                                    log("[pond-earn] fail: " + t2);
                                                }
                                            }
                                        }, "rh-pond").start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("RUN")) {
                                        // 任务触发指令（绕过 MIUI 对跨 App 广播的拦截）：
                                        // RUN            → 默认全任务
                                        // RUN {"signin":true,...} → 带 extras
                                        String extras = req.length() > 3 ? req.substring(3).trim() : null;
                                        if (extras != null && extras.isEmpty()) extras = null;
                                        FishTaskAuto.launch(appCtx, extras);
                                        body = "OK";
                                    } else if (req != null && req.startsWith("CALL ")) {
                                        // v1.1 直调指令：CALL {"api":"mtop...","version":"1.0","data":{...}}
                                        // 进程内 ApiDirect 直调 → 等全局 MtopFinishEvent 落盘 → 回传响应全文
                                        String json = req.substring(5).trim();
                                        try {
                                            org.json.JSONObject jo = new org.json.JSONObject(json);
                                            final String cApi = jo.optString("api");
                                            final String cVer = jo.optString("version", "1.0");
                                            Object dObj = jo.opt("data");
                                            final String cData = dObj == null ? "{}" : String.valueOf(dObj);
                                            // fix62: 完整 api 名做文件名(否则所有 .cn 接口写同一个 rh_resp_cn.json 互相覆盖)
                                            final String tail = cApi;
                                            final long t0 = System.currentTimeMillis();
                                            // 先删旧响应文件再轮询 exists()：部分 ROM（Android 10 sdcardfs）
                                            // lastModified 有缓存延迟，mtime 判断会漏掉新响应（MIX3 实测）
                                            try {
                                                java.io.File f0 = cacheFile("rh_resp_" + cApi + ".json");
            if (!f0.exists()) f0 = cacheFile("rh_resp_" + cApi.substring(cApi.lastIndexOf('.') + 1) + ".json");
                                                // v1.3.7 不删除 App 落的响应(唯一数据源), 改名备份
                                                if (f0 != null && f0.exists() && f0.length() > 0) {
                                                    try {
                                                        java.io.File bk = new java.io.File(f0.getParentFile(),
                                                                f0.getName() + ".bak");
                                                        f0.renameTo(bk);
                                                    } catch (Throwable ignored) {
                                                    }
                                                }
                                            } catch (Throwable ignored) {
                                            }
                                            boolean ok = ApiDirect.send(appCtx.getClassLoader(), cApi, cVer, cData);
                                            if (ok) {
                                                body = "NO_RESP";
                                                for (int i = 0; i < 16; i++) {
                                                    Thread.sleep(250);
                                                    java.io.File f = cacheFile("rh_resp_" + cApi + ".json");
            if (!f.exists()) f = cacheFile("rh_resp_" + cApi.substring(cApi.lastIndexOf('.') + 1) + ".json");
                                                    if (f != null && f.exists()) {
                                                        body = readCacheFile("rh_resp_" + cApi + ".json");
            if (body == null || body.length() < 4) body = readCacheFile("rh_resp_" + cApi.substring(cApi.lastIndexOf('.') + 1) + ".json");
                                                        break;
                                                    }
                                                }
                                            } else {
                                                body = "SEND_FAIL";
                                            }
                                        } catch (Throwable t) {
                                            body = "ERR " + t;
                                        }
                                    } else if (req != null && req.startsWith("DAYLOG")) {
                                        // v1.3.11 全天日志: 引擎直读自己的 zhushou_run 日志回传(无跨 App 权限问题)
                                        try {
                                            String d2 = new java.text.SimpleDateFormat("yyyy.MM.dd")
                                                    .format(new java.util.Date());
                                            java.io.File dir = appCtx.getExternalFilesDir(null);
                                            java.io.File f = dir == null ? null
                                                    : new java.io.File(dir, "zhushou_run_" + d2 + ".log");
                                            if (f != null && f.exists() && f.length() > 10) {
                                                long len = f.length();
                                                long skip = Math.max(0, len - 140000L);
                                                java.io.FileInputStream in = new java.io.FileInputStream(f);
                                                if (skip > 0) in.skip(skip);
                                                byte[] bb = new byte[(int) (len - skip)];
                                                int n = in.read(bb);
                                                in.close();
                                                body = n > 0 ? new String(bb, 0, n, "UTF-8") : "";
                                            } else {
                                                body = "";
                                            }
                                        } catch (Throwable t) {
                                            body = "";
                                        }
                                    } else if (req != null && req.startsWith("SHELF_VERIFY ")) {
                                        // v1.3.14 一致性自检: 模块显示清单 vs 官方 App 原始响应
                                        //   逐项比对(件数 / 前若干个标题 / 价签), 输出可核对的结果
                                        try {
                                            String[] parts = req.substring("SHELF_VERIFY ".length())
                                                    .trim().split("\\s+");
                                            String api = parts.length > 0 ? parts[0] : "";
                                            String code = parts.length > 1 ? parts[1] : "";
                                            org.json.JSONObject res = new org.json.JSONObject();
                                            // (1) 模块侧: 按码归档清单
                                            String mine = "";
                                            try {
                                                java.io.File mf = new java.io.File(
                                                        new java.io.File(appCtx.getFilesDir(), "rh_keep"),
                                                        "rh_code_" + api.replace('.', '_') + "__" + code + ".json");
                                                if (!mf.exists()) mf = new java.io.File(
                                                        appCtx.getExternalCacheDir(), "rh_shelf_" + code + ".json");
                                                if (mf.exists() && mf.length() > 40) {
                                                    byte[] mb = new byte[(int) mf.length()];
                                                    java.io.FileInputStream mi = new java.io.FileInputStream(mf);
                                                    int mn = mi.read(mb);
                                                    mi.close();
                                                    if (mn > 40) mine = new String(mb, 0, mn, "UTF-8");
                                                }
                                            } catch (Throwable ignored) { }
                                            // (2) 官方侧: 官方 App 自己请求的原始响应
                                            String off = "";
                                            try {
                                                // v1.3.14 官方侧按【码】取(官方 App 打开该店页时的真实响应)
                                                java.io.File of = new java.io.File(
                                                        new java.io.File(appCtx.getFilesDir(), "rh_keep"),
                                                        "rh_code_" + api.replace('.', '_') + "__" + code + ".json");
                                                if (!of.exists()) of = new java.io.File(
                                                        appCtx.getExternalCacheDir(),
                                                        "rh_resp_" + api + ".json");
                                                if (!of.exists()) of = new java.io.File(
                                                        new java.io.File(appCtx.getFilesDir(), "rh_keep"),
                                                        "rh_resp_" + api.replace('.', '_') + ".json");
                                                if (of.exists() && of.length() > 40) {
                                                    byte[] ob = new byte[(int) of.length()];
                                                    java.io.FileInputStream oi = new java.io.FileInputStream(of);
                                                    int on = oi.read(ob);
                                                    oi.close();
                                                    if (on > 40) off = new String(ob, 0, on, "UTF-8");
                                                }
                                            } catch (Throwable ignored) { }
                                            res.put("code", code);
                                            res.put("mineCount", countShelf(mine));
                                            res.put("officialCount", countShelf(off));
                                            res.put("same", countShelf(mine) == countShelf(off)
                                                    && countShelf(mine) > 0);
                                            res.put("mineHead", headShelf(mine, 3));
                                            res.put("officialHead", headShelf(off, 3));
                                            body = res.toString();
                                        } catch (Throwable t5) {
                                            body = "ERR " + t5;
                                        }
                                    } else if (req != null && req.startsWith("SHELF_CODE ")) {
                                        // v1.3.12 按码读官方清单(分档归档, 不串货)
                                        try {
                                            String[] parts = req.substring("SHELF_CODE ".length()).trim().split("\\s+");
                                            String api = parts.length > 0 ? parts[0] : "";
                                            String code = parts.length > 1 ? parts[1] : "";
                                            java.io.File kf3 = new java.io.File(
                                                    new java.io.File(appCtx.getFilesDir(), "rh_keep"),
                                                    "rh_code_" + api.replace('.', '_') + "__" + code + ".json");
                                            String b3 = "";
                                            if (kf3.exists() && kf3.length() > 40) {
                                                byte[] kb3 = new byte[(int) kf3.length()];
                                                java.io.FileInputStream kin3 = new java.io.FileInputStream(kf3);
                                                int kn3 = kin3.read(kb3);
                                                kin3.close();
                                                if (kn3 > 40) b3 = new String(kb3, 0, kn3, "UTF-8");
                                            }
                                            // SHELF_FROZEN (2026-11-04): 商店清单读取【固化】
                                            //   只按"码"取, 且只认两个文件名, 不再改读取逻辑:
                                            //     1) files/rh_keep/rh_code_<api>__<码>.json  (按码归档)
                                            //     2) cache/rh_shelf_<码>.json              (引擎按码写入)
                                            //   鱼塘(FISH_POND_ANT_ENERGY)已实测与官方逐项一致(17件) ✅
                                            if (b3.length() < 40 && code.length() > 0) {
                                                try {
                                                    java.io.File sf = new java.io.File(
                                                            appCtx.getExternalCacheDir(),
                                                            "rh_shelf_" + code + ".json");
                                                    if (sf.exists() && sf.length() > 40) {
                                                        byte[] sb3 = new byte[(int) sf.length()];
                                                        java.io.FileInputStream sin3 =
                                                                new java.io.FileInputStream(sf);
                                                        int sn3 = sin3.read(sb3);
                                                        sin3.close();
                                                        if (sn3 > 40) b3 = new String(sb3, 0, sn3, "UTF-8");
                                                    }
                                                } catch (Throwable ignored) { }
                                            }
                                            // SHELF_NORM_V2: 统一规范化为 {"items":[...]}（UI 按此判定）
                                            body = normalizeShelf(b3);
                                        } catch (Throwable t4) {
                                            body = "";
                                        }
                                    } else if (req != null && req.startsWith("SHELF_RAW ")) {
                                        // v1.3.12 读【官方原始响应】: 先读持久副本 rh_keep, 再读 external cache
                                        try {
                                            String api = req.substring("SHELF_RAW ".length()).trim();
                                            String body2 = "";
                                            try {
                                                java.io.File kf = new java.io.File(
                                                        new java.io.File(appCtx.getFilesDir(), "rh_keep"),
                                                        "rh_resp_" + api.replace('.', '_') + ".json");
                                                if (kf.exists() && kf.length() > 40) {
                                                    byte[] kb = new byte[(int) kf.length()];
                                                    java.io.FileInputStream kin = new java.io.FileInputStream(kf);
                                                    int kn = kin.read(kb);
                                                    kin.close();
                                                    if (kn > 40) body2 = new String(kb, 0, kn, "UTF-8");
                                                }
                                            } catch (Throwable ignored) { }
                                            if (body2.length() < 40) {
                                                String f = readCacheFile("rh_resp_" + api + ".json");
                                                if (f != null && f.length() > 40) body2 = f;
                                            }
                                            body = normalizeShelf(body2);
                                        } catch (Throwable t3) {
                                            body = "";
                                        }
                                    } else if (req != null && req.startsWith("SHELF_FILE ")) {
                                        // v1.3.11 官方页面捕获(WebCap 按码归档) —— 最高优先级真源
                                        try {
                                            String code = req.substring("SHELF_FILE ".length()).trim();
                                            String f = readCacheFile("rh_shelf_" + code + ".json");
                                            body = (f == null || f.length() < 60) ? "" : f;
                                        } catch (Throwable t2) {
                                            body = "";
                                        }
                                    } else if (req != null && req.startsWith("SHELF ")) {
                                        // v1.3.11 货架接口【固化·第二版以当前文件为准】
                                        //   一分兑(XIANYU_BEAN)/勋章(XIANYU_MEDAL)/碎片(XIANYU_COIN)
                                        //     -> pointbank.shoppingmall + 各自码, 剔除分区头伪商品
                                        //   鱼塘(FISH_POND_ANT_ENERGY)
                                        //     -> mtop.taobao.idle.forest.animal.benefit.material(学习器参数)
                                        //   包裹星球(PARCEL_SHOP)
                                        //     -> mtop.taobao.idle.parcel.shop.list(学习器参数)
                                        //   菜鸟秒杀/裹酱商城(CN_*) -> 27716 中继回放真实响应
                                        try {
                                            String code = req.substring("SHELF ".length()).trim();
                                            if (code.startsWith("CN_")) {
                                                body = cnProxy("CNLIST " +
                                                        ("CN_SECKILL".equals(code) ? "seckill" : "mall"));
                                            } else if ("FISH_POND_ANT_ENERGY".equals(code)) {
                                                // v1.3.12 鱼塘真身 = forest.shoppingmall.extra(鱼塘商店)
                                                String fl = RhApiLearner.lastData(appCtx,
                                                        "mtop.taobao.idle.forest.shoppingmall.extra");
                                                org.json.JSONObject fd2 = new org.json.JSONObject(
                                                        fl == null || fl.length() < 3
                                                                ? "{\"pageNum\":1,\"pageSize\":30,\"startId\":\"\"}"
                                                                : fl);
                                                fd2.put("pageNum", 1);
                                                fd2.put("pageSize", 30);
                                                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                        "mtop.taobao.idle.forest.shoppingmall.extra",
                                                        "1.0", fd2.toString(), 15000L);
                                                body = normalizeShelf(body);
                                            } else if ("FISH_POND_OLD".equals(code)) {
                                                // v1.3.11 修正: 鱼塘【商店】列表 = forest.shoppingmall.extra
                                                //   (benefit.material 是喂食/能量材料, 不是礼品店货架)
                                                String tpl = RhApiLearner.lastData(appCtx,
                                                        "mtop.taobao.idle.forest.shoppingmall.extra");
                                                if (tpl == null || tpl.length() < 3)
                                                    tpl = "{\"pageNum\":1,\"pageSize\":30,\"startId\":\"\"}";
                                                org.json.JSONObject d = new org.json.JSONObject(
                                                        tpl == null || tpl.length() < 3
                                                                ? "{\"categoryId\":140001,\"coinExchangeMall\":true,\"pointProductCode\":\"FISH_POND_ANT_ENERGY\",\"pageNumber\":1,\"pageSize\":30}"
                                                                : tpl);
                                                d.put("categoryId", 140001);
                                                d.put("coinExchangeMall", true);
                                                d.put("pointProductCode", "FISH_POND_ANT_ENERGY");
                                                d.put("pageNumber", 1);
                                                d.put("pageSize", 30);
                                                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                        "mtop.taobao.idle.forest.shoppingmall.extra",
                                                        "1.0", d.toString(), 15000L);
                                                body = normalizeShelf(body);
                                            } else if ("MEDAL_SHOP".equals(code)) {
                                                // v1.3.11 勋章商店: 官方页面捕获归档优先, 退 pointbank 码, 再退直调
                                                String cap = readCacheFile("rh_shelf_XIANYU_MEDAL.json");
                                                if (cap == null || cap.length() < 100 || cap.contains("FAIL_SYS_"))
                                                    cap = readCacheFile("rh_shelf_UNKNOWN.json");
                                                if (cap != null && cap.length() > 100 && !cap.contains("FAIL_SYS_")) {
                                                    body = cap;
                                                } else {
                                                    String mt = RhApiLearner.lastData(appCtx,
                                                            "mtop.taobao.idle.medal.goods.list");
                                                    org.json.JSONObject md = new org.json.JSONObject(
                                                            mt == null || mt.length() < 3 ? "{}" : mt);
                                                    String r1 = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                            "mtop.taobao.idle.medal.goods.list",
                                                            "1.0", md.toString(), 15000L);
                                                    if (r1 != null && r1.length() > 100 && !r1.contains("FAIL_SYS_")) {
                                                        body = normalizeShelf(r1);
                                                    } else {
                                                        // 退 pointbank 勋章码(真机抓到过 XIANYU_MEDAL)
                                                        String tp = RhApiLearner.lastData(appCtx,
                                                                "mtop.taobao.idle.point.pointbank.shoppingmall");
                                                        org.json.JSONObject pd = new org.json.JSONObject(
                                                                tp == null || tp.length() < 3 ? "{}" : tp);
                                                        pd.put("pointProductCode", "XIANYU_MEDAL");
                                                        pd.put("pageNumber", 1);
                                                        pd.put("pageSize", 30);
                                                        pd.put("withInventoryDetail", true);
                                                        body = normalizeShelf(ApiDirect.sendWaitDirect(
                                                                appCtx.getClassLoader(),
                                                                "mtop.taobao.idle.point.pointbank.shoppingmall",
                                                                "1.0", pd.toString(), 15000L));
                                                    }
                                                }
                                            } else if ("PARCEL_SHOP".equals(code)) {
                                                String pt = RhApiLearner.lastData(appCtx,
                                                        "mtop.taobao.idle.parcel.shop.list");
                                                org.json.JSONObject pd = new org.json.JSONObject(
                                                        pt == null || pt.length() < 3 ? "{}" : pt);
                                                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                        "mtop.taobao.idle.parcel.shop.list",
                                                        "1.0", pd.toString(), 15000L);
                                                body = normalizeShelf(body);
                                            } else if ("XIANYU_BEAN".equals(code)) {
                                                // SHELF_UPLOAD: 一分兑真身 = pointbank.shoppingmall.upload(上架抢购列表)
                                                String ut = RhApiLearner.lastData(appCtx,
                                                        "mtop.taobao.idle.point.pointbank.shoppingmall.upload");
                                                org.json.JSONObject ud = new org.json.JSONObject(
                                                        ut == null || ut.length() < 3
                                                                ? "{\"pageNumber\":1,\"pageSize\":23,\"pointProductCode\":\"XIANYU_BEAN\",\"withInventoryDetail\":true}"
                                                                : ut);
                                                ud.put("pointProductCode", "XIANYU_BEAN");
                                                ud.put("pageNumber", 1);
                                                ud.put("pageSize", 30);
                                                ud.put("withInventoryDetail", true);
                                                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                        "mtop.taobao.idle.point.pointbank.shoppingmall.upload",
                                                        "1.0", ud.toString(), 15000L);
                                                body = normalizeShelf(body);
                                            } else {
                                                // v1.3.14 先翻页取全清单(不分页截断, 未开抢/无库存也显示)
                                                String allItems = fetchPointbankAll(code, 5);
                                                if (allItems != null && allItems.length() > 20) {
                                                    body = allItems;
                                                } else {
                                                String tpl = RhApiLearner.lastData(appCtx,
                                                        "mtop.taobao.idle.point.pointbank.shoppingmall");
                                                org.json.JSONObject d = new org.json.JSONObject(
                                                        tpl == null || tpl.length() < 3 ? "{}" : tpl);
                                                d.put("pointProductCode", code);
                                                d.put("pageNumber", 1);
                                                d.put("pageSize", 30);
                                                d.put("withInventoryDetail", true);
                                                body = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                                                        "mtop.taobao.idle.point.pointbank.shoppingmall",
                                                        "1.0", d.toString(), 15000L);
                                                body = normalizeShelf(body);
                                                // 剔除分区头伪商品(精选推荐: 无图无价且 benefitId==categoryId)
                                                try {
                                                    org.json.JSONObject oo = new org.json.JSONObject(body);
                                                    org.json.JSONArray aa = oo.optJSONArray("items");
                                                    if (aa != null) {
                                                        org.json.JSONArray keep = new org.json.JSONArray();
                                                        for (int i = 0; i < aa.length(); i++) {
                                                            org.json.JSONObject it = aa.optJSONObject(i);
                                                            if (it == null) continue;
                                                            String t1 = it.optString("title", it.optString("name", ""));
                                                            String img = it.optString("mainImgUrl", it.optString("icon", ""));
                                                            String pr = it.optString("price", "");
                                                            String bid = it.optString("benefitId", "");
                                                            String cid = it.optString("categoryId", "");
                                                            boolean header = (t1.length() == 0 || bid.equals(cid))
                                                                    && img.length() == 0;
                                                            if (header) continue;
                                                            keep.put(it);
                                                        }
                                                        oo.put("items", keep);
                                                        body = oo.toString();
                                                    }
                                                } catch (Throwable ignored) { }
                                            }
                                            }
                                        } catch (Throwable t) {
                                            body = "";
                                            logLimit("[shelf] SHELF err " + t);
                                        }
                                    } else if (req != null && req.startsWith("SHOP_COUNTS")) {
                                        // v1.3.11 各商店代币数量汇总(商店页/日志页共用)
                                        try {
                                            org.json.JSONObject c = new org.json.JSONObject();
                                            c.put("coin", String.valueOf(repNum("起始币余额") + repNum2()));
                                            c.put("medal", callNum("RhMedal", "medalCount"));
                                            c.put("fragment", callNum("RhParcel", "fragmentCount"));
                                            c.put("bean", callNum("RhRedPacket", "beanCount"));
                                            c.put("guojiang", callNum("RhCainiao", "guojiangCount"));
                                            try {
                                                String fp = readCacheFile("rh_resp_mtop.taobao.idle.oliver.show.json");
                                                if (fp != null && fp.length() > 20) {
                                                    org.json.JSONObject fo = new org.json.JSONObject(fp);
                                                    org.json.JSONObject fd = fo.optJSONObject("data");
                                                    org.json.JSONArray tl = fd == null ? null : fd.optJSONArray("taskList");
                                                    if (tl != null) {
                                                        int tt = 0, cc = 0;
                                                        for (int i = 0; i < tl.length(); i++) {
                                                            org.json.JSONObject it = tl.optJSONObject(i);
                                                            if (it == null) continue;
                                                            tt++;
                                                            if ("COMPLETE".equals(it.optString("idleTaskStatus"))) cc++;
                                                        }
                                                        c.put("fishpond", cc + "/" + tt);
                                                    }
                                                }
                                            } catch (Throwable ignored) { }
                                            body = c.toString();
                                        } catch (Throwable t) {
                                            body = "{\"error\":\"" + t.getClass().getSimpleName() + "\"}";
                                        }
                                    } else if (req != null && req.startsWith("WHEEL_RUN")) {
                                        // v1.3.13 至尊大转盘(照抄小黄鱼: feeds->bet, 默认关需开背包道具全部用掉)
                                        try {
                                            StringBuilder wb = new StringBuilder();
                                            int wk = FishTaskAuto.useWheel(appCtx, wb, req.contains("force"));
                                            body = "WHEEL " + wk + " :: " + wb.toString().replace("\n", " | ");
                                        } catch (Throwable t6) {
                                            body = "ERR " + t6;
                                        }
                                    } else if (req != null && req.startsWith("TMALL_BROWSE")) {
                                        // v1.3.13 闲鱼币天猫浏览+下单(linkedmall)
                                        try {
                                            StringBuilder tb = new StringBuilder();
                                            int tk2 = FishTaskAuto.tmallBrowseTask(appCtx, tb, req.contains("force"));
                                            body = "TMALL " + tk2 + " :: " + tb.toString().replace("\n", " | ");
                                        } catch (Throwable t7) {
                                            body = "ERR " + t7;
                                        }
                                    } else if (req != null && req.startsWith("OLIVER_ONE ")) {
                                        // v1.3.14 逐条定位会员任务(只跑一条)
                                        try {
                                            String tid2 = req.substring("OLIVER_ONE ".length()).trim();
                                            body = RhOlivertask.runSingleTask(appCtx, tid2);
                                        } catch (Throwable t6) {
                                            body = "ERR " + t6;
                                        }
                                    } else if (req != null && req.startsWith("OLIVER_RUN")) {
                                        // v1.3.14 手动触发会员任务链(验真用): 同步跑一遍并回报告
                                        try {
                                            Context oc2 = appCtx;
                                            final StringBuilder osb = new StringBuilder();
                                            new Thread(new Runnable() {
                                                @Override
                                                public void run() {
                                                    try {
                                                        log("[oliver-run] begin");
                                                        String r2 = RhOlivertask.run(oc2);
                                                        log("[oliver-run] done len="
                                                                + (r2 == null ? 0 : r2.length()));
                                                        try {
                                                            java.io.File of = new java.io.File(
                                                                    oc2.getExternalCacheDir(), "rh_tasks_oliver.txt");
                                                            java.io.FileWriter ow = new java.io.FileWriter(of, false);
                                                            ow.write(r2 == null ? "(空)" : r2);
                                                            ow.close();
                                                        } catch (Throwable ignored) {
                                                        }
                                                    } catch (Throwable t3) {
                                                        log("[oliver-run] ERROR " + t3);
                                                        try {
                                                            java.io.File of = new java.io.File(
                                                                    oc2.getExternalCacheDir(), "rh_tasks_oliver.txt");
                                                            java.io.FileWriter ow = new java.io.FileWriter(of, false);
                                                            ow.write("ERROR " + t3);
                                                            ow.close();
                                                        } catch (Throwable ignored) {
                                                        }
                                                    }
                                                }
                                            }, "rh-oliver-manual").start();
                                            body = "OK started";
                                        } catch (Throwable t4) {
                                            body = "ERR " + t4;
                                        }
                                    } else if (req != null && req.startsWith("POND_EARN")) {
                                        // v1.3.13 立即实跑鱼塘任务(赚饲料+收能量, 带完成复核)
                                        try {
                                            StringBuilder psb = new StringBuilder();
                                            String pr = RhPondTask.earnFeedAndEnergy(appCtx, psb);
                                            body = (pr == null || pr.length() < 4) ? psb.toString() : pr;
                                            try { logLimit("[pond-run] " + body.replace("\n", " | ")); } catch (Throwable ignored) { }
                                            try {
                                                java.io.File pf = new java.io.File(
                                                        appCtx.getExternalCacheDir(), "rh_tasks_pond.txt");
                                                java.io.FileWriter pw = new java.io.FileWriter(pf, false);
                                                pw.write(body); pw.close();
                                            } catch (Throwable ignored) { }
                                        } catch (Throwable t5) {
                                            body = "ERR " + t5;
                                        }
                                    } else if (req != null && req.startsWith("POINT_BALANCE")) {
                                        // v1.3.10 抢购代币余额(按钮后显示)
                                        body = String.valueOf(RhXhyScenes.pointBalance(appCtx));
                                    } else if (req != null && req.startsWith("CN_SHOPS")) {
                                        // v1.3.9 主动拉菜鸟商城/秒杀商品(写档案 + 回传)
                                        try {
                                            String mall = RhCainiao.mallList(appCtx);
                                            String sec = RhCainiao.seckillList(appCtx);
                                            org.json.JSONObject o = new org.json.JSONObject();
                                            o.put("mall", mall);
                                            o.put("seckill", sec);
                                            body = o.toString();
                                        } catch (Throwable t) {
                                            body = "{\"error\":\"" + t.getClass().getSimpleName() + "\"}";
                                        }
                                    } else if (req != null && req.startsWith("SCENES_RUN")) {
                                        // v1.3.9 场景任务(小黄鱼移植)
                                        body = runXhyScenes();
                                    } else if (req != null && req.startsWith("TASK_STATS")) {
                                        // v1.3.9 结构化任务统计(完成数/代币数/剩余/后续计划)
                                        body = buildTaskStats();
                                    } else if (req != null && req.startsWith("LIST_REFRESH")) {
                                        // v1.3.9 立即刷新全部商店列表(引擎侧异步执行)
                                        body = RhListCache.refreshAllNow();
                                    } else if (req != null && req.startsWith("LIST_CACHE ")) {
                                        // v1.3.3 秒回商店列表缓存（RhListCache 常驻刷新）；未命中回空 JSON
                                        String lbl = req.substring(11).trim();
                                        String cached = RhListCache.get(lbl);
                                        body = (cached != null && !cached.isEmpty())
                                                ? cached : "{}";
                                    } else if (req != null && req.startsWith("CAP_LOG")) {
                                        // v1.3.4 内置抓包：拉最近 mtop 请求/响应流（默认 200 条）
                                        int lim = 200;
                                        try {
                                            String[] ps = req.trim().split("\\s+");
                                            if (ps.length > 1) lim = Integer.parseInt(ps[1].trim());
                                        } catch (Throwable ignored) {
                                        }
                                        String idleSeg = RhPacketCap.dump(Math.min(500, Math.max(10, lim)));
                                        // v1.3.5 菜鸟段放前面（当前关注焦点），闲鱼段在后
                                        StringBuilder merged = new StringBuilder();
                                        try {
                                            Process p = Runtime.getRuntime().exec(new String[]{
                                                    "su", "-c",
                                                    "tail -c 100000 /storage/emulated/0/Android/data/com.cainiao.wireless/cache/rh_cap_cainiao.txt 2>/dev/null"});
                                            java.io.BufferedReader r = new java.io.BufferedReader(
                                                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
                                            StringBuilder cn = new StringBuilder();
                                            String ln;
                                            while ((ln = r.readLine()) != null) cn.append(ln).append('\n');
                                            p.waitFor();
                                            if (cn.toString().trim().length() > 0) {
                                                merged.append("━━━━ 📦 菜鸟进程抓包（最新） ━━━━\n").append(cn.toString());
                                            }
                                        } catch (Throwable ignored) {
                                        }
                                        merged.append("\n━━━━ 🐟 闲鱼进程抓包 ━━━━\n").append(idleSeg);
                                        body = merged.toString();
                                    } else if (req != null && req.startsWith("CAP_ON")) {
                                        RhPacketCap.setOn(true);
                                        body = "OK cap on (" + RhPacketCap.size() + " buffered)";
                                    } else if (req != null && req.startsWith("CAP_OFF")) {
                                        RhPacketCap.setOn(false);
                                        body = "OK cap off";
                                    } else if (req != null && req.startsWith("CAP_CLEAR")) {
                                        RhPacketCap.clear();
                                        body = "OK cap cleared";
                                    } else if (req != null && req.startsWith("LOGS_CLEAR")) {
                                        // v1.3.6 清空任务/收菜日志(各报告文件)
                                        String[] logs = {
                                                "rh_tasks_result.txt", "rh_cainiao_run.txt",
                                                "rh_cainiao_find.txt", "rh_cainiao_task.txt",
                                                "rh_cainiao_lottery.txt", "rh_cainiao_seckill.txt",
                                                "rh_treasure_report.txt", "rh_redpacket_run.txt",
                                                "rh_parcel_run.txt", "rh_medal_run.txt",
                                                "rh_native_task.txt", "rh_tasks_pond.txt" };
                                        int n = 0;
                                        for (String lg : logs) {
                                            try {
                                                java.io.File f = cacheFile(lg);
                                                if (f != null && f.exists() && f.delete()) n++;
                                            } catch (Throwable ignored) { }
                                        }
                                        body = "OK logs cleared (" + n + " files)";
                                    } else if (req != null && req.startsWith("SHOP_LIST")) {
                                        // v1.2.0 礼品店列表（同步执行，UI 长超时读取）
                                        body = RhExchange.shopListNow();
                                    } else if (req != null && req.startsWith("RUSH_LIST")) {
                                        // v1.3.0 兑好礼列表：RUSH_LIST [rush|onecent|all]
                                        final String mode = req.length() > 9 ? req.substring(9).trim() : "all";
                                        body = RhExchange.rushListNow(mode.isEmpty() ? "all" : mode);
                                    } else if (req != null && req.startsWith("EXCHANGE_POND ")) {
                                        // v1.2.0 立即兑换：EXCHANGE_POND <itemId>
                                        String pid = req.substring(14).trim();
                                        body = RhExchange.exchangeNow(RhProtoBook.TAG_POND_EXCHANGE,
                                                new String[]{"mtop.taobao.idle.forest.gift.exchange"}, pid, "手动兑换");
                                    } else if (req != null && req.startsWith("EXCHANGE_RUSH ")) {
                                        String rid = req.substring(14).trim();
                                        body = RhExchange.exchangeNow(RhProtoBook.TAG_COIN_EXCHANGE,
                                                new String[]{"mtop.taobao.idle.coin.exchange"}, rid, "手动抢兑");
                                    } else if (req != null && req.equals("FEED")) {
                                        new Thread(new Runnable() {
                                            @Override public void run() {
                                                try {
                                                    StringBuilder sb = new StringBuilder();
                                                    RhExchange.doPondFeed(sb);
                                                } catch (Throwable ignored) {
                                                }
                                            }
                                        }, "rh-feed").start();
                                        body = "OK started";
                                    } else if (req != null && req.equals("MEMBER")) {
                                        body = RhExchange.doMemberSignin();
                                    } else if (req != null && req.equals("LEARN")) {
                                        body = RhProtoBook.summary();
                                    } else if (req != null && req.equals("EXCH_REPORT")) {
                                        body = RhExchange.readReport();
                                    } else if (req != null && req.equals("CAINIAO_REPORT")) {
                                        // v1.3.0 收菜（菜鸟）日志汇总
                                        body = RhCainiao.readAllReports();
                                    } else if (req != null && req.startsWith("TREASURE")) {
                                        // v1.3.0 地图寻宝：体力任务 + 摇色子（后台执行，TREASURE_REPORT 读）
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    String rep = RhTreasure.runDailyTasks(appCtx);
                                                    writeCacheFile("rh_treasure_report.txt", rep);
                                                    log("[treasure] engine done");
                                                } catch (Throwable t) {
                                                    log("[treasure] engine fail: " + t);
                                                }
                                            }
                                        }, "rh-treasure").start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("TREASURE_REPORT")) {
                                        body = readCacheFile("rh_treasure_report.txt");
                                        if (body == null) body = "NO_REPORT";
                                    } else if (req != null && req.startsWith("EXCHANGE_LIST ")) {
                                        // v1.3.1 同步列表：EXCHANGE_LIST medal|parcel|redpacket|mall|seckill|lottery
                                        String fn = req.substring(14).trim();
                                        try {
                                            if ("medal".equals(fn)) body = RhMedal.shopList(appCtx);
                                            else if ("parcel".equals(fn)) body = RhParcel.exchangeList(appCtx, "normal");
                                            else if ("redpacket".equals(fn)) body = RhRedPacket.exchangeList(appCtx, "redpacket");
                                            else if ("mall".equals(fn)) body = RhCainiao.mallList(appCtx);
                                            else if ("seckill".equals(fn)) body = RhCainiao.seckillList(appCtx);
                                            else if ("lottery".equals(fn)) body = RhCainiao.lotteryList(appCtx);
                                            else body = "UNKNOWN_KIND";
                                        } catch (Throwable t) {
                                            body = "ERR " + t;
                                        }
                                    } else if (req != null && req.startsWith("CAINIAO ")) {
                                        // v1.3.0 菜鸟功能：CAINIAO find|task|lottery|mall|seckill
                                        final String fn = req.substring(8).trim();
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    String rep = RhCainiao.dispatch(appCtx, fn);
                                                    writeCacheFile("rh_cainiao_run.txt", rep);
                                                    log("[cainiao] " + fn + " done");
                                                } catch (Throwable t) {
                                                    log("[cainiao] " + fn + " fail: " + t);
                                                }
                                            }
                                        }, "rh-cainiao-" + fn).start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("MEDAL")) {
                                        // v1.3.0 勋章：MEDAL list（列表）/ MEDAL count（实时数量）
                                        final String fn = req.substring(5).trim();
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    String rep = "list".equals(fn)
                                                            ? RhMedal.shopList(appCtx) : RhMedal.medalCount(appCtx);
                                                    writeCacheFile("rh_medal_run.txt", rep);
                                                    log("[medal] " + fn + " done");
                                                } catch (Throwable t) {
                                                    log("[medal] fail: " + t);
                                                }
                                            }
                                        }, "rh-medal").start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("MEDAL_REPORT")) {
                                        body = readCacheFile("rh_medal_run.txt");
                                        if (body == null) body = "NO_REPORT";
                                    } else if (req != null && req.startsWith("PARCEL")) {
                                        // v1.3.0 包裹星球：PARCEL task|open|sharecard
                                        final String fn = req.substring(6).trim();
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    String rep = RhParcel.dispatch(appCtx, fn);
                                                    writeCacheFile("rh_parcel_run.txt", rep);
                                                    log("[parcel] " + fn + " done");
                                                } catch (Throwable t) {
                                                    log("[parcel] " + fn + " fail: " + t);
                                                }
                                            }
                                        }, "rh-parcel-" + fn).start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("PARCEL_REPORT")) {
                                        body = readCacheFile("rh_parcel_run.txt");
                                        if (body == null) body = "NO_REPORT";
                                    } else if (req != null && req.startsWith("REDPACKET")) {
                                        // v1.3.0 天天领红包：REDPACKET task|redpacket|physical
                                        final String fn = req.substring(9).trim();
                                        new Thread(new Runnable() {
                                            @Override
                                            public void run() {
                                                try {
                                                    String rep = RhRedPacket.dispatch(appCtx, fn);
                                                    writeCacheFile("rh_redpacket_run.txt", rep);
                                                    log("[redpacket] " + fn + " done");
                                                } catch (Throwable t) {
                                                    log("[redpacket] fail: " + t);
                                                }
                                            }
                                        }, "rh-redpacket-" + fn).start();
                                        body = "OK started";
                                    } else if (req != null && req.startsWith("REDPACKET_REPORT")) {
                                        body = readCacheFile("rh_redpacket_run.txt");
                                        if (body == null) body = "NO_REPORT";
                                    }
                                    java.io.OutputStream os = s.getOutputStream();
                                    os.write(body.getBytes("UTF-8"));
                                    os.flush();
                                    log("[report-server] responded " + body.length() + " chars");
                                } catch (Throwable t) {
                                    log("[report-server] conn err: " + t);
                                } finally {
                                    try {
                                        s.close();
                                    } catch (Throwable ignored) {
                                    }
                                }
                            }
                        }, "rh-report-conn").start();
                    }
                } catch (Throwable t) {
                    log("[report-server] FAILED: " + t);
                } finally {
                    try {
                        if (ss != null) ss.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "rh-report-srv").start();
    }

    /* ---------------- 兼容版：响应捕获公共通道 + 方法级 fallback ---------------- */

    /**
     * MtopFinishEvent 统一处理：构造 hook 与方法级 fallback 共用。
     * 从事件对象取 MtopResponse（args[0]），按 api 域名过滤后落盘+联动。
     * @return true = 本次调用实际落盘（respHook 依赖它做去重登记）
     */
    private static boolean handleMtopFinishEvent(Class<?> finishEvtCls, Object resp) throws Throwable {
        // 确认 resp 是 MtopResponse（fireEvent 分发时参数可能混入其他事件类型）
        // 7.28.60 起类从 mtopsdk.mtop.common 迁到 mtopsdk.mtop.domain：按类名尾匹配
        if (resp == null) {
            logLimit("[resp-diag] handleMtopFinishEvent got null resp (getMtopResponse 反射失败或未填充)");
            return false;
        }
        Class<?> respCls = resp.getClass();
        boolean isMtopResp = false;
        for (Class<?> k = respCls; k != null && k != Object.class; k = k.getSuperclass()) {
            String kn = k.getName();
            if (kn.endsWith(".MtopResponse")) {
                isMtopResp = true;
                break;
            }
        }
        if (!isMtopResp) {
            logLimit("[resp-diag] finishEvent arg not MtopResponse: " + respCls.getName());
            return false;
        }

        Object api = null;
        try {
            api = Reflect.callMethod(resp, "getApi");
        } catch (Throwable ignored) {
        }
        // v1.3.5 菜鸟 MtopResponse.getApi 混淆 → 用"最近直调的 api"兜底
        if (api == null) {
            api = directSentApi;
            if (api == null) {
                logLimit("[resp-diag] getApi null and no directSent on " + respCls.getName());
                return false;
            }
            logLimit("[resp-diag] getApi null, using directSentApi=" + api);
        }
        String a = String.valueOf(api);
        String la = a.toLowerCase();
        try {
        // v1.0.8 🎣 详情媒体提取（不依赖接口名：含 imageInfos 键才真正解析）
        // v1.0.8 🎣 详情媒体提取（不依赖接口名：含 imageInfos 键才真正解析）
            RhFishMedia.parseResponse(respBody(resp, 200000));
        } catch (Throwable ignored) {
        }
        // 闲鱼业务接口全量落盘（探测新链路需要）；排除高频噪音接口防刷盘
        // 注意 "mtop.taobao.idle" 不带点：兼容 mtop.taobao.idlemtopsearch.*（搜索域）
        boolean idleBiz = la.startsWith("mtop.taobao.idle")
                && !la.contains("device.report")
                && !la.contains("ut.log")
                && !la.contains("highway.upload")
                && !la.contains("comment.list")
                && !la.contains("item.recommend")
                && !la.contains("bubble.show");
        // v1.3.0 菜鸟业务接口落盘：借壳中继时响应同样落盘，供协议账本学习与回放
        // v1.3.4 补充：mtop.cnactivitycenter.*（菜鸟活动中心——赚裹酱任务体系真身！）
        // 与 mtop.idle.*（闲鱼互动域，一分兑/任务）也在菜鸟域跑，一并落盘
        boolean cainiaoBiz = la.startsWith("mtop.cainiao.") || la.startsWith("mtop.com.cainiao.")
                || la.startsWith("mtop.cnactivitycenter.")
                || la.startsWith("mtop.idle.interact.")
                || la.startsWith("mtop.idle.play.")
                || la.startsWith("mtop.idle.challenge.");
        if (idleBiz || cainiaoBiz) {
            String body = respBody(resp, -1);
            boolean written = writeTaskResp(a, body);
            // v1.3.4 内置抓包：响应侧（全量 mtop 响应进 RhPacketCap，含 ret/耗时配对）
            try {
                String retQ = "null";
                try {
                    org.json.JSONObject rj0 = new org.json.JSONObject(body);
                    org.json.JSONArray rr = rj0.optJSONArray("ret");
                    retQ = rr != null && rr.length() > 0 ? rr.optString(0) : "null";
                } catch (Throwable ignored) {
                }
                Context pc = appCtx;
                RhPacketCap.resp(pc == null ? "?" : pc.getPackageName(), a, body, retQ,
                        RhTrafficPair.lastElapsed(a));
            } catch (Throwable ignored) {
            }
            if (written) {
                log("[task-resp] captured " + a);
                // v1.0.8 流量配对：请求-响应闭环 + elapsed + 状态
                String pairLine = RhTrafficPair.onResponse(a, body);
                if (pairLine != null) log(pairLine);
                // v1.0.8 token 捞取（响应体扫风控字段）
                RhTokenVault.scanResponse(a, body);
                // v1.2.0 协议账本确认：SUCCESS 的模板标记 confirmed（回放优先级最高）
                RhProtoBook.onResponse(a, body);
            }
            // 闲鱼币余额白送字段（差分日志）：signin→data.idleCoinAmount / map.init→coinNum
            if (la.equals("mtop.taobao.idle.coin.signin")
                    || la.equals("mtop.taobao.idle.treasure.hunt.map.init")) {
                try {
                    org.json.JSONObject rj = new org.json.JSONObject(body);
                    org.json.JSONObject d2 = rj.optJSONObject("data");
                    String cv = d2 != null ? d2.optString("idleCoinAmount", "") : "";
                    if (cv.length() == 0 && d2 != null) cv = d2.optString("coinNum", "");
                    if (cv.length() == 0 && d2 != null) {
                        org.json.JSONObject ui = d2.optJSONObject("userInfo");
                        if (ui != null) cv = ui.optString("coinNum", "");
                    }
                    long lv = FishTaskAuto.parseCoinNum(cv);
                    if (lv > 0 && appCtx != null) FishTaskAuto.recordCoinBalance(appCtx, lv);
                } catch (Throwable ignored) {
                }
            }
            return written;
        }
        return false;
    }

    /**
     * 方法级 fallback：构造 hook 失效的 ROM 上从消费端兜住响应。
     * 路径 A（原）：遍历 mtopsdk.mtop.infra.EventCenter 全部方法，凡参数表含
     *   MtopFinishEvent 的全部 hook，after 里扫描参数调 handleMtopFinishEvent。
     * 路径 B（7.28.60+，EventCenter 类名被混淆移除后新增）：直接 hook
     *   MtopResponse 的消费端方法（isApiSuccess/getBytedata/getStringData/
     *   getDataJsonObject/getRetCode）——业务解析响应必调其一，方法级 hook 与
     *   setApi/build 同机制已验证存活；after 里以 thisObject 喂
     *   handleMtopFinishEvent（WeakHashMap 引用级 3s 去重防同响应重复落盘）。
     */
    private static void armFallbackRespHook() {
        try {
            // findClass 是 Class.forName 直抛 CNFE（Reflect.java:19），EventCenter 在 7.28.60
            // 被混淆移除时曾把整个 fallback 炸进外层 catch、路径 B 永远挂不上（外部用户
            // OnePlus/Android17 实证）——统一改 findClassIfExists，各段独立 try 不互相阻断
            final Class<?> finishEvtCls = Reflect.findClassIfExists("mtopsdk.mtop.common.MtopFinishEvent", hostCl);
            if (finishEvtCls == null) {
                log("[compat] fallback target not found (MtopFinishEvent), give up");
                return;
            }
            int armed = 0;
            try {
                Class<?> ecCls = Reflect.findClassIfExists("mtopsdk.mtop.infra.EventCenter", hostCl);
                if (ecCls != null) {
                    for (final Method m : ecCls.getDeclaredMethods()) {
                        boolean touches = false;
                        for (Class<?> p : m.getParameterTypes()) {
                            if (p == finishEvtCls) {
                                touches = true;
                                break;
                            }
                        }
                        if (!touches) continue;
                        Reflect.hookAllMethods(ecCls, m.getName(), new XC_MethodHook() {
                            @Override
                            protected void afterHookedMethod(MethodHookParam param) {
                                try {
                                    if (param.args == null) return;
                                    for (Object arg : param.args) {
                                        if (arg != null && finishEvtCls.isInstance(arg)) {
                                            Object inner = null;
                                            try {
                                                inner = Reflect.callMethod(arg, "getMtopResponse");
                                            } catch (Throwable ignored) {
                                            }
                                            if (inner == null) continue;
                                            handleMtopFinishEvent(finishEvtCls, inner);
                                            break;
                                        }
                                    }
                                } catch (Throwable t) {
                                    logLimit("fallback hook error: " + t);
                                }
                            }
                        });
                        armed++;
                    }
                }
            } catch (Throwable ec) {
                logLimit("[compat] EventCenter fallback arm skipped: " + ec);
            }
            fallbackArmed = true;
            log("[compat] fallback armed on EventCenter: " + armed + " method(s) hooked");
            // 路径 B：MtopResponse 消费端方法级钩子（无论 EventCenter 是否存在都补挂，
            // 双保险；7.28.60 类迁包 common→domain，新旧包名双尝试）
            try {
                Class<?> respCls = null;
                for (String cn : new String[]{"mtopsdk.mtop.common.MtopResponse",
                        "mtopsdk.mtop.domain.MtopResponse"}) {
                    respCls = Reflect.findClassIfExists(cn, hostCl);
                    if (respCls != null) {
                        log("[compat] MtopResponse fallback target: " + cn);
                        break;
                    }
                }
                if (respCls != null) {
                    final java.util.Map<Object, Long> seen =
                            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Long>());
                    XC_MethodHook respHook = new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            try {
                                Object resp = param.thisObject;
                                if (resp == null) return;
                                long now = android.os.SystemClock.uptimeMillis();
                                Long last = seen.get(resp);
                                if (last != null && now - last < 3000) return;
                                // 去重只在成功落盘后登记：响应生命周期早期消费端方法
                                // （isApiSuccess 等）被调时 bytedata 可能尚未填充，若此时
                                // 占坑会把响应对象钉死在坏状态（外部用户 parse fail 根因）
                                boolean written = handleMtopFinishEvent(finishEvtCls, resp);
                                if (written) seen.put(resp, now);
                            } catch (Throwable t) {
                                logLimit("resp-fallback error: " + t);
                            }
                        }
                    };
                    int mArmed = 0;
                    for (String mn : new String[]{"isApiSuccess", "getBytedata", "getStringData",
                            "getDataJsonObject", "getRetCode"}) {
                        try {
                            Reflect.hookAllMethods(respCls, mn, respHook);
                            mArmed++;
                        } catch (Throwable ignored) {
                        }
                    }
                    log("[compat] fallback armed on MtopResponse: " + mArmed + " method(s) hooked");
                } else {
                    log("[compat] MtopResponse fallback: class not found in both packages");
                }
            } catch (Throwable t) {
                log("[compat] MtopResponse fallback arm FAILED: " + t);
            }
        } catch (Throwable t) {
            log("[compat] fallback arm FAILED: " + t);
        }
    }

    /** 兼容版 direct 自检：ApiDirect.send 成功后调用，4s 内 api 未出现在构建层则告警 */
    static void noteDirectSent(final String api) {
        directSentApi = api;
        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    Thread.sleep(4000);
                } catch (InterruptedException ignored) {
                }
                String p = directSentApi;
                if (p != null && p.equals(api)) {
                    log("[direct] WARN: " + api + " 发出 4s 未进入 mtop 构建层"
                            + "（send 疑似静默失败，响应监听大概率同时失效）");
                }
            }
        }, "rh-dcheck").start();
    }

    /** 限频错误日志：同类异常 1 分钟最多打 1 条（防刷盘） */
    private static volatile String lastErrSig = null;
    private static volatile long lastErrAt = 0;

    private static void logLimit(String msg) {
        long now = System.currentTimeMillis();
        String sig = msg.length() > 48 ? msg.substring(0, 48) : msg;
        synchronized (FishMtopHook.class) {
            if (sig.equals(lastErrSig) && now - lastErrAt < 60000) return;
            lastErrSig = sig;
            lastErrAt = now;
        }
        log(msg);
    }

    /* ---------------- 文件通道 ---------------- */


    /**
     * v1.3.9 结构化任务统计(供日志页展示)
     *   done      : 已完成任务 + 每个任务获得的代币数
     *   total     : 今日任务总数
     *   remaining : 还能领的数量
     *   coins     : 今日代币总量
     *   next      : 后续计划(到点时间 + 任务名)
     */

    /** v1.3.11 pointbank 系商店配对: api 相同, 靠请求参数 pointProductCode 区分货架 */
    private static final java.util.HashMap<String, String> sShelfCodeByApi =
            new java.util.HashMap<>();

    private static void noteShelfCode(String api, String data) {
        try {
            if (api == null || !api.contains("pointbank")) return;
            String code = "";
            if (data != null) {
                org.json.JSONObject d = new org.json.JSONObject(data);
                code = d.optString("pointProductCode", "");
            }
            if (code.length() > 0) sShelfCodeByApi.put(api, code);
        } catch (Throwable ignored) {
        }
    }


    /** v1.3.11 反射调引擎计数器, 解析出数字(无则 -1) */
    private static long callNum(String cls, String method) {
        try {
            Class<?> c = Class.forName("caiyu." + cls);
            Object v;
            try {
                v = c.getMethod(method).invoke(null);
            } catch (NoSuchMethodException nsme) {
                v = c.getMethod(method, Context.class).invoke(null, appCtx);
            }
            if (v == null) return -1;
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)")
                    .matcher(String.valueOf(v));
            return m.find() ? Long.parseLong(m.group(1)) : -1;
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static long repNum(String key) {
        String t = readCacheFile("rh_tasks_result.txt");
        if (t == null) return 0;
        int i = t.indexOf(key);
        if (i < 0) return 0;
        return digitsAt(t, i + key.length());
    }

    private static long repNum2() {
        String t = readCacheFile("rh_tasks_result.txt");
        if (t == null) return 0;
        int i = t.indexOf("今日币变化");
        if (i < 0) return 0;
        return digitsAt(t, i + 5);
    }

    /** 从 from 起跳过非数字, 取第一段连续数字 */
    private static long digitsAt(String s, int from) {
        try {
            int i = Math.max(0, Math.min(from, s.length()));
            while (i < s.length()) {
                char ch = s.charAt(i);
                if (ch >= '0' && ch <= '9') break;
                i++;
            }
            int j = i;
            while (j < s.length()) {
                char ch = s.charAt(j);
                if (ch < '0' || ch > '9') break;
                j++;
            }
            if (j <= i) return 0;
            return Long.parseLong(s.substring(i, j));
        } catch (Throwable ignored) {
            return 0;
        }
    }



    /** v1.3.11 货架响应规范化: 任意形态 -> {"items":[...]} */

    /** v1.3.14 清单件数(兼容 data.data / data.items / items) */
    public static int countShelf(String body) {
        try {
            if (body == null || body.length() < 5) return 0;
            org.json.JSONObject o = new org.json.JSONObject(body);
            org.json.JSONArray a = firstArray(o, 0);
            return a == null ? 0 : a.length();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** v1.3.14 清单前 N 个标题(用于人工核对) */
    public static String headShelf(String body, int n) {
        try {
            if (body == null || body.length() < 5) return "";
            org.json.JSONObject o = new org.json.JSONObject(body);
            org.json.JSONArray a = firstArray(o, 0);
            if (a == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length() && i < n; i++) {
                org.json.JSONObject it = a.optJSONObject(i);
                if (it == null) continue;
                String t = it.optString("title", it.optString("name", ""));
                if (t.length() == 0) {
                    try {
                        org.json.JSONObject md = it.optJSONObject("materialDTO");
                        if (md != null) t = md.optString("title", "");
                    } catch (Throwable ignored) { }
                }
                if (sb.length() > 0) sb.append(" | ");
                sb.append(t);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * v1.3.14 翻页取全清单(不分页截断; 未开抢/无库存的货也全部显示, 便于选品到点抢购)
     */
    public static String fetchPointbankAll(String code, int maxPages) {
        try {
            org.json.JSONArray all = new org.json.JSONArray();
            for (int page = 1; page <= maxPages; page++) {
                org.json.JSONObject d = new org.json.JSONObject();
                d.put("pointProductCode", code);
                d.put("pageNumber", page);
                d.put("pageSize", 30);
                d.put("withInventoryDetail", true);
                String b = ApiDirect.sendWaitDirect(appCtx.getClassLoader(),
                        "mtop.taobao.idle.point.pointbank.shoppingmall", "1.0", d.toString(), 15000L);
                if (b == null || b.length() < 20) break;
                org.json.JSONArray items = null;
                boolean more = false;
                try {
                    org.json.JSONObject o = new org.json.JSONObject(b);
                    org.json.JSONObject dd = o.optJSONObject("data");
                    if (dd != null) {
                        items = dd.optJSONArray("data");
                        more = "true".equalsIgnoreCase(dd.optString("hasNextPage", "false"));
                    }
                } catch (Throwable ignored) {
                }
                if (items == null || items.length() == 0) break;
                for (int i = 0; i < items.length(); i++) all.put(items.get(i));
                if (!more) break;
            }
            if (all.length() == 0) return "";
            org.json.JSONObject out = new org.json.JSONObject();
            out.put("items", all);
            return out.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    public static String normalizeShelf(String body) {
        try {
            org.json.JSONObject ro = new org.json.JSONObject(body);
            org.json.JSONArray ra = FishMtopHook.firstArray(ro, 0);
            if (ra != null) {
                org.json.JSONObject out = new org.json.JSONObject();
                out.put("items", ra);
                out.put("ret", ro.optJSONArray("ret"));
                return out.toString();
            }
            return body;
        } catch (Throwable t) {
            return body;
        }
    }

    /** v1.3.11 代理到菜鸟进程 27716 */
    private static String cnProxy(String line) {
        try {
            java.net.Socket sk = new java.net.Socket();
            sk.connect(new java.net.InetSocketAddress("127.0.0.1", 27716), 4000);
            sk.setSoTimeout(40000);
            java.io.OutputStream os = sk.getOutputStream();
            os.write((line + "\n").getBytes("UTF-8"));
            os.flush();
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            java.io.InputStream is = sk.getInputStream();
            byte[] bb = new byte[8192];
            int n;
            while ((n = is.read(bb)) > 0) {
                bo.write(bb, 0, n);
                if (bo.size() > 600000) break;
            }
            sk.close();
            return bo.toString("UTF-8");
        } catch (Throwable t) {
            return "";
        }
    }

    /** 递归找第一个非空数组(限 3 层): data.data / data.items / items / 任意 list; 跳过 ret/api/v */
    public static org.json.JSONArray firstArray(org.json.JSONObject o, int depth) {
        try {
            if (o == null || depth > 3) return null;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("ret".equals(k) || "api".equals(k) || "v".equals(k)) continue;
                Object v = o.opt(k);
                if (v instanceof org.json.JSONArray && ((org.json.JSONArray) v).length() > 0) {
                    return (org.json.JSONArray) v;
                }
            }
            it = o.keys();
            while (it.hasNext()) {
                Object v = o.opt(it.next());
                if (v instanceof org.json.JSONObject) {
                    org.json.JSONArray r = firstArray((org.json.JSONObject) v, depth + 1);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }


    /** v1.3.13 引擎内直读官方响应(持久副本优先), 供同进程逻辑使用
     *  注意: 不要用 socket 自查(引擎连自己会阻塞) */
    public static String readOfficialResp(String api) {
        try {
            if (api == null) return null;
            Context c = appCtx;
            if (c != null) {
                java.io.File kf = new java.io.File(new java.io.File(c.getFilesDir(), "rh_keep"),
                        "rh_resp_" + api.replace('.', '_') + ".json");
                if (kf.exists() && kf.length() > 40) {
                    byte[] kb = new byte[(int) kf.length()];
                    java.io.FileInputStream kin = new java.io.FileInputStream(kf);
                    int kn = kin.read(kb);
                    kin.close();
                    if (kn > 40) return new String(kb, 0, kn, "UTF-8");
                }
            }
            String f = readCacheFile("rh_resp_" + api + ".json");
            if (f != null && f.length() > 40) return f;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String buildTaskStats() {
        try {
            org.json.JSONObject out = new org.json.JSONObject();
            org.json.JSONArray done = new org.json.JSONArray();
            int total = 0, remain = 0;
            long coins = 0;
            String unit = "金币";
            // ① 任务报告(外部 cache 优先; 内部 cache 兜底 —— 引擎两处都可能写)
            String rep = readCacheFile("rh_tasks_result.txt");
            if (rep == null || rep.length() < 10) {
                try {
                    if (FishMtopHook.appCtx != null) {
                        java.io.File in = new java.io.File(
                                FishMtopHook.appCtx.getCacheDir(), "rh_tasks_result.txt");
                        if (in.exists() && in.length() > 10) {
                            byte[] bb = new byte[(int) in.length()];
                            java.io.FileInputStream fi = new java.io.FileInputStream(in);
                            int n = fi.read(bb);
                            fi.close();
                            if (n > 0) rep = new String(bb, 0, n, "UTF-8");
                        }
                    }
                } catch (Throwable ignored) { }
            }
            if (rep == null || rep.length() < 10) rep = readCacheFile("rh_tasks_result.json");
            // ② 代币明细(每个 benefitId 的奖励)
            java.util.HashMap<String, Long> benefit = new java.util.HashMap<>();
            try {
                java.io.File bf = cacheFile("rh_resp_mtop.taobao.idle.task.getolivertaskbenefit.json");
                if (bf != null && bf.exists() && bf.length() > 20) {
                    String bb = readCacheFile("rh_resp_mtop.taobao.idle.task.getolivertaskbenefit.json");
                    org.json.JSONObject jo = new org.json.JSONObject(bb);
                    org.json.JSONArray arr = jo.optJSONArray("items");
                    if (arr == null) {
                        org.json.JSONObject dd = jo.optJSONObject("data");
                        if (dd != null) arr = dd.optJSONArray("data");
                    }
                    if (arr != null) {
                        for (int i = 0; i < arr.length(); i++) {
                            org.json.JSONObject it = arr.optJSONObject(i);
                            if (it == null) continue;
                            String bid = it.optString("benefitId", it.optString("id", ""));
                            long v = 0;
                            String[] vk = {"amount", "coin", "coinAmount", "rewardAmount", "value"};
                            for (String k : vk) {
                                if (it.has(k)) { v += it.optLong(k); }
                            }
                            if (bid.length() > 0 && v > 0) benefit.put(bid, v);
                        }
                    }
                }
            } catch (Throwable ignored) { }
            // ③ 解析报告
            if (rep != null) {
                for (String line : rep.split("\n")) {
                    String l = line.trim();
                    java.util.regex.Matcher mt = java.util.regex.Pattern.compile("任务总数\\s*[:：]?\\s*(\\d+)").matcher(l);
                    if (mt.find()) { try { total = Integer.parseInt(mt.group(1)); } catch (Throwable ignored) { } }
                    java.util.regex.Matcher mr = java.util.regex.Pattern.compile("可领\\s*[:：]?\\s*(\\d+)").matcher(l);
                    if (mr.find()) { try { remain = Integer.parseInt(mr.group(1)); } catch (Throwable ignored) { } }
                    java.util.regex.Matcher mc = java.util.regex.Pattern.compile("今日币变化\\s*\\+(\\d+)").matcher(l);
                    if (mc.find()) { try { coins = Long.parseLong(mc.group(1)); } catch (Throwable ignored) { } }
                    // [领取] 任务名 -> SUCCESS ...
                    java.util.regex.Matcher mg = java.util.regex.Pattern.compile("^\\[领取\\]\\s*(.+?)\\s*->\\s*SUCCESS").matcher(l);
                    if (mg.find()) {
                        String name = mg.group(1).trim();
                        long c = 0;
                        java.util.regex.Matcher mi = java.util.regex.Pattern.compile("\\((\\d+)\\)").matcher(name);
                        if (mi.find()) {
                            Long v = benefit.get(mi.group(1));
                            if (v != null) c = v;
                        }
                        org.json.JSONObject o = new org.json.JSONObject();
                        o.put("name", name);
                        o.put("coin", c);
                        done.put(o);
                    }
                }
            }
            out.put("done", done);
            out.put("total", total);
            out.put("remaining", remain);
            out.put("coins", coins);
            out.put("coinUnit", unit);
            // ④ 后续计划(配置里的固定场次)
            org.json.JSONArray next = new org.json.JSONArray();
            try {
                ConfigManager cfg = ConfigManager.load();
                if (cfg != null) {
                    String[][] slots = {{cfg.rushTime, "抢购·闲鱼币/一分兑"},
                            {cfg.medalTime, "抢购·勋章"}, {cfg.parcelTime, "抢购·包裹星球"},
                            {cfg.beanTime, "抢购·金豆"}, {cfg.oneCentTime, "抢购·一分兑"}};
                    java.util.Calendar cal = java.util.Calendar.getInstance();
                    for (String[] sl : slots) {
                        if (sl[0] == null || sl[0].trim().isEmpty()) continue;
                        String t = sl[0].trim();
                        try {
                            String[] hm = t.split(":");
                            int hh = Integer.parseInt(hm[0]), mm = Integer.parseInt(hm[1]);
                            java.util.Calendar c2 = java.util.Calendar.getInstance();
                            c2.set(java.util.Calendar.HOUR_OF_DAY, hh);
                            c2.set(java.util.Calendar.MINUTE, mm);
                            c2.set(java.util.Calendar.SECOND, 0);
                            if (c2.getTimeInMillis() <= cal.getTimeInMillis()) {
                                c2.add(java.util.Calendar.DAY_OF_YEAR, 1);
                            }
                            org.json.JSONObject o = new org.json.JSONObject();
                            o.put("time", t);
                            o.put("name", sl[1]);
                            o.put("at", c2.getTimeInMillis());
                            next.put(o);
                        } catch (Throwable ignored) { }
                    }
                }
            } catch (Throwable ignored) { }
            out.put("next", next);
            return out.toString();
        } catch (Throwable t) {
            // v1.3.9 带出异常详情(便于定位, 不再静默吞掉)
            try {
                org.json.JSONObject e = new org.json.JSONObject();
                e.put("error", t.getClass().getName() + ": " + t.getMessage());
                if (t.getStackTrace().length > 0) {
                    e.put("at", t.getStackTrace()[0].toString());
                }
                return e.toString();
            } catch (Throwable ignored) {
                return "{\"error\":\"unknown\"}";
            }
        }
    }


    /**
     * v1.3.9 【小黄鱼移植】按场景跑任务(闲鱼币/闲鱼游戏/现金签到/闲鱼会员/神奇鱼塘)
     *   场景参数与接口名移植自 小黄鱼 v1.2.7 CoinTaskEngine
     */
    private static String runXhyScenes() {
        try {
            final java.util.List<String> lines = new java.util.ArrayList<>();
            final Context ctx = appCtx;
            if (ctx == null) return "{\"error\":\"no context\"}";
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        RhXhyScenes.Scene[] scenes = RhXhyScenes.scenes();
                        for (RhXhyScenes.Scene sc : scenes) {
                            try {
                                // v1.3.9 真正执行场景任务(查询->触发->取奖励), 不再只查列表
                                String rep = RhXhyScenes.runSceneTasks(ctx, sc);
                                lines.add(rep == null ? (sc.name + " -> 无响应") : rep.trim());
                            } catch (Throwable t) {
                                lines.add(sc.name + " -> 异常 " + t.getClass().getSimpleName());
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                    try {
                        StringBuilder sb = new StringBuilder();
                        sb.append("【场景任务】(小黄鱼 v1.2.7 移植)\n");
                        for (String l : lines) sb.append(l).append('\n');
                        writeCacheFile("rh_scenes_report.txt", sb.toString());
                    } catch (Throwable ignored) {
                    }
                }
            }, "rh-scenes").start();
            return "RUNNING";
        } catch (Throwable t) {
            return "{\"error\":\"" + t.getClass().getSimpleName() + "\"}";
        }
    }

    /** 任务响应落盘：rh_resp.json 总线 + rh_resp_<api尾段>.json 分文件（避免 PC 端清空竞争）
     *  内容校验：非 { [ 开头（对象 toString/空串等坏内容）一律丢弃不落盘——
     *  坏文件被 callApi 读到会 parse fail 报「无响应」，宁缺勿坏让轮询等好内容。
     *  @return true = 实际落盘 */
    private static boolean writeTaskResp(String api, String body) {
        // EMPTY_BODY_KEEP: 空/过短的响应一律不落盘(曾把官方 12KB 好数据覆盖成 0 字节)
        if (body == null || body.length() < 40) {
            try { logLimit("[resp-keep] skip empty body, keep existing for " + api); } catch (Throwable ignored) { }
            return false;
        }
        // DIRECT_RESP_FILE: 我们自己直调的响应写到【独立文件】rh_direct_<api>.json,
        //   不覆盖官方捕获 rh_resp_<api>.json(覆盖会让商店空),
        //   而直调方(callAndWait/callApi)又能从独立文件读到自己的结果。
        if (directCallDepth > 0) {
            try {
                writeCacheFile("rh_direct_" + (api == null ? "unknown" : api) + ".json", body);
                logLimit("[direct-resp] own resp saved: " + api);
            } catch (Throwable ignored) { }
            return false;
        }
        // 落盘放后台线程: 避免在 mtop 回调线程做文件 IO 压主线程(闲鱼曾 ANR)
        final String fApi = api;
        final String fBody = body;
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try { writeTaskRespNow(fApi, fBody); } catch (Throwable ignored) { }
                }
            }, "rh-resp-write").start();
            return true;
        } catch (Throwable ignored) { }
        return writeTaskRespNow(api, body);
    }

    /** v1.3.11 实际落盘(后台线程) */
    private static boolean writeTaskRespNow(String api, String body) {
        if (body == null || body.isEmpty()
                || (body.charAt(0) != '{' && body.charAt(0) != '[')) {
            // v1.3.2：带前 8 字节 hex，便于确诊压缩/二进制体（此前只有长度，无从判断）
            String head = "";
            if (body != null) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < Math.min(8, body.length()); i++) {
                    sb.append(String.format("%02x ", (int) body.charAt(i) & 0xFF));
                }
                head = sb.toString().trim();
            }
            logLimit("[task-resp] discard non-json body for " + api
                    + " (len=" + (body == null ? -1 : body.length()) + " head=" + head + ")");
            return false;
        }
        // v1.3.9 货架响应保护(泛化到所有商店接口):
        //   直调失败/空响应 不得覆盖 用户真实请求拿到的成功响应
        //   (此前只保护 pointbank.shoppingmall, 导致 medal.goods.list / medal.shop.goods.list
        //    等被直调的 FAIL_SYS_API_NOT_FOUNDED 覆盖 -> 商店一直空)
        {
            String apiLower = api == null ? "" : api.toLowerCase();
            boolean shelfLike = apiLower.contains("goods.list") || apiLower.contains("shop.goods")
                    || apiLower.contains("shoppingmall") || apiLower.contains("medal.")
                    || apiLower.contains("packagestar") || apiLower.contains("package.star")
                    || apiLower.contains("dailyredpacket") || apiLower.contains("pointbank")
                    || apiLower.contains("antenergy") || apiLower.contains("fishpond")
                    || apiLower.contains("guajiang") || apiLower.contains("seckill")
                    || apiLower.contains("mall.list") || apiLower.contains("store.list");
            if (shelfLike) {
                try {
                    org.json.JSONObject jc = new org.json.JSONObject(body);
                    boolean respHasItems = false;
                    org.json.JSONObject dc = jc.optJSONObject("data");
                    if (dc != null) {
                        org.json.JSONArray ic = dc.optJSONArray("data");
                        if (ic != null && ic.length() > 0) respHasItems = true;
                        org.json.JSONArray ic2 = dc.optJSONArray("items");
                        if (ic2 != null && ic2.length() > 0) respHasItems = true;
                    }
                    org.json.JSONArray top = jc.optJSONArray("items");
                    if (top != null && top.length() > 0) respHasItems = true;
                    // 本次响应本身是错误(FAIL_SYS_*) 或 空
                    boolean bad = body.contains("FAIL_SYS_") || body.contains("SESSION_EXPIRED")
                            || body.contains("\"api\":\"\"") || !respHasItems;
                    if (bad) {
                        java.io.File existing = cacheFile("rh_resp_" + api + ".json");
                        if (existing == null || !existing.exists()) {
                            existing = cacheFile("rh_resp_" + api.substring(api.lastIndexOf('.') + 1) + ".json");
                        }
                        if (existing != null && existing.exists() && existing.length() > 400) {
                            byte[] ob = new byte[(int) existing.length()];
                            java.io.FileInputStream oin = new java.io.FileInputStream(existing);
                            int on = oin.read(ob);
                            oin.close();
                            if (on > 0) {
                                String os = new String(ob, 0, on, "UTF-8");
                                if (os.contains("\"data\":[{") || os.contains("\"items\":[{")
                                        || os.contains("\"items\": [ {")) {
                                    logLimit("[shelf] empty/err resp for " + api
                                            + " -> keep existing good data");
                                    return true;   // 保留好数据, 不覆盖
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) { }
            }
        }
        // v1.3.6 防风控: 命中验证类响应 → 冷静期(暂停列表刷新), 避免持续请求把滑块越打越凶
        try {
            String b = body == null ? "" : body;
            if (b.contains("USER_VALIDATE") || b.contains("VALIDATE") || b.contains("captcha")
                    || b.contains("punish") || b.contains("\u9a8c\u8bc1\u7801") || b.contains("\u6ed1\u5757")) {
                RhListCache.enterCooldown(30);
                logLimit("[cooldown] verify response detected -> list refresh paused 30min");
            }
        } catch (Throwable ignored) { }
        // V113_NO_OVERWRITE_GOOD: 失败/空响应绝不覆盖已有的成功响应
        //   (直调失败体曾把官方 App 抓到的真实响应冲掉 -> 商店全空)
        boolean badBody = body == null || body.length() < 40
                || body.contains("FAIL_SYS_") || body.contains("\"api\":\"\"");
        if (badBody) {
            try {
                java.io.File keep = cacheFile("rh_resp_" + (api == null ? "unknown" : api) + ".json");
                if (keep != null && keep.exists() && keep.length() > 40) {
                    byte[] ob = new byte[(int) keep.length()];
                    java.io.FileInputStream oin = new java.io.FileInputStream(keep);
                    int on = oin.read(ob);
                    oin.close();
                    String os = new String(ob, 0, Math.max(on, 0), "UTF-8");
                    if (!os.contains("FAIL_SYS_")) {
                        logLimit("[resp-keep] keep good resp for " + api);
                        return true;   // 保留官方好数据
                    }
                }
            } catch (Throwable ignored) { }
        }
        // v1.3.11 成功但空架(data:[]) 也不覆盖官方已有的有货响应
        try {
            if (body != null && body.contains("\"data\":[]")) {
                java.io.File keep2 = cacheFile("rh_resp_" + (api == null ? "unknown" : api) + ".json");
                if (keep2 != null && keep2.exists() && keep2.length() > 200) {
                    byte[] kb = new byte[(int) keep2.length()];
                    java.io.FileInputStream kin = new java.io.FileInputStream(keep2);
                    int kn = kin.read(kb);
                    kin.close();
                    String ks = new String(kb, 0, Math.max(kn, 0), "UTF-8");
                    if (!ks.contains("\"data\":[]") && !ks.contains("FAIL_SYS_")) {
                        logLimit("[resp-keep] keep non-empty resp for " + api);
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) { }
        // RH_CODE_ARCHIVE: 同一接口不同 pointProductCode 的货架清单必须分档
        //   (否则 XIANYU_BEAN/XIANYU_MEDAL/XIANYU_COIN 的清单互相覆盖 -> 商店串货)
        try {
            String scode = sShelfCodeByApi.get(api);
            if (scode != null && scode.length() > 0) {
                java.io.File kd2 = new java.io.File(appCtx.getFilesDir(), "rh_keep");
                if (!kd2.exists()) kd2.mkdirs();
                java.io.File kf2 = new java.io.File(kd2, "rh_code_"
                        + (api == null ? "unknown" : api.replace('.', '_'))
                        + "__" + scode + ".json");
                java.io.FileOutputStream ko2 = new java.io.FileOutputStream(kf2, false);
                ko2.write(body.getBytes("UTF-8"));
                ko2.flush();
                ko2.close();
            }
        } catch (Throwable ignored) { }
        // v1.3.12 持久副本: external cache 会被系统/自身清理, 内部 files 目录稳定
        try {
            java.io.File kd = new java.io.File(appCtx.getFilesDir(), "rh_keep");
            if (!kd.exists()) kd.mkdirs();
            java.io.File kf = new java.io.File(kd, "rh_resp_"
                    + (api == null ? "unknown" : api.replace('.', '_')) + ".json");
            java.io.FileOutputStream ko = new java.io.FileOutputStream(kf, false);
            ko.write(body.getBytes("UTF-8"));
            ko.flush();
            ko.close();
        } catch (Throwable ignored) { }
        writeCacheFile("rh_resp.json", body);
        // fix62: 完整 api 名做文件名(所有 .cn 接口写同一个 rh_resp_cn.json 会互相覆盖)
        String last = api == null ? "unknown" : api;
        writeCacheFile("rh_resp_" + last + ".json", body);
        // v1.3.9 回退: 页面货架快照只对 pointbank.shoppingmall(原实现)
        //   泛化到所有含 items 的响应会存进表情包/分类等无关接口, 反而把商店列表弄乱
        if (api != null && api.contains("pointbank")) {
            // v1.3.11 按请求参数 pointProductCode 写 per-code 货架档案(根治一分兑/勋章/金豆/鱼塘串档)
            String code = sShelfCodeByApi.get(api);
            if (code != null && code.length() > 0 && body.contains("\"data\":[{")) {
                writeCacheFile("rh_shelf_" + code + ".json", body);
                logLimit("[shelf] per-code archive " + code);
            }
        }
        if (api != null && api.contains("point.pointbank.shoppingmall")
                && body.contains("\"data\":[{")) {
            try {
                org.json.JSONObject j = new org.json.JSONObject(body);
                org.json.JSONObject d = j.optJSONObject("data");
                org.json.JSONArray items = d == null ? null : d.optJSONArray("data");
                if (items != null && items.length() > 0) {
                    writeCacheFile("rh_shelf_snapshot.json", body);
                    logLimit("[shelf] page snapshot saved items=" + items.length());
                }
            } catch (Throwable ignored) {
            }
        }
        return true;
    }

    private static java.io.File cacheFile(String name) {
        Context c = appCtx;
        if (c == null) return null;
        try {
            return new java.io.File(c.getExternalCacheDir(), name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readCacheFile(String name) {
        try {
            java.io.File f = cacheFile(name);
            if (f == null || !f.exists()) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            log("readCacheFile " + name + " FAIL: " + t);
            return null;
        }
    }

    public static void writeCacheFile(String name, String content) {
        try {
            java.io.File f = cacheFile(name);
            if (f == null) return;
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable t) {
            log("writeCacheFile " + name + " FAIL: " + t);
        }
    }

    /* ---------------- 反射字段工具 ---------------- */

    private static Object getField(Object obj, String name) {
        try {
            Class<?> c = obj.getClass();
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    return f.get(obj);
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
        } catch (Throwable t) {
            log("getField " + name + " FAIL: " + t);
        }
        return null;
    }

    private static void setField(Object obj, String name, Object value) {
        try {
            Class<?> c = obj.getClass();
            while (c != null) {
                try {
                    Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    f.set(obj, value);
                    return;
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
            throw new NoSuchFieldException(name);
        } catch (Throwable t) {
            log("setField " + name + " FAIL: " + t);
        }
    }

    /* ---------------- listener 代理 ---------------- */

    private static Object proxyListener(final ClassLoader cl, final Object orig) {
        LinkedHashSet<Class<?>> ifaces = new LinkedHashSet<>();
        Class<?> c = orig.getClass();
        while (c != null) {
            for (Class<?> i : c.getInterfaces()) ifaces.add(i);
            c = c.getSuperclass();
        }
        Class<?>[] arr = ifaces.toArray(new Class<?>[0]);
        return Proxy.newProxyInstance(cl, arr, new java.lang.reflect.InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) throws Throwable {
                if (args != null) {
                    for (Object a : args) {
                        if (a != null && a.getClass().getName().endsWith("MtopFinishEvent")) {
                            Object resp = Reflect.callMethod(a, "getMtopResponse");
                            if (resp != null) {
                                String body = respBody(resp, -1);
                                Object api = Reflect.callMethod(resp, "getApi");
                                log("[hijack-resp] " + describeResp(resp));
                                // 完整响应写文件（供 PC 端读取，无截断；总线+分文件双写）
                                writeTaskResp(api == null ? "hijack" : String.valueOf(api),
                                        body == null ? "" : body);
                            }
                        }
                    }
                }
                try {
                    Method m = orig.getClass().getMethod(method.getName(), method.getParameterTypes());
                    m.setAccessible(true);
                    return m.invoke(orig, args);
                } catch (Throwable t) {
                    log("[hijack-resp] forward fail: " + t);
                    return null;
                }
            }
        });
    }

    private static String describeResp(Object resp) {
        return respBody(resp, 30000);
    }

    private static String respBody(Object resp, int max) {
        if (resp == null) return "null";
        byte[] raw = null;
        try {
            Object ret = Reflect.callMethod(resp, "getBytedata");
            if (ret instanceof byte[]) raw = (byte[]) ret;
        } catch (Throwable ignored) {
        }
        if (raw == null) {
            // v1.3.5 菜鸟 MtopResponse.getBytedata 混淆 → 逐个尝试常见取值方法
            for (String mn : new String[]{"getData", "getBytedataBytes", "loadData", "getResponseBody"}) {
                try {
                    Object v = Reflect.callMethod(resp, mn);
                    if (v instanceof byte[] && ((byte[]) v).length > 0) { raw = (byte[]) v; break; }
                    if (v instanceof String && ((String) v).length() > 0) { raw = ((String) v).getBytes("UTF-8"); break; }
                } catch (Throwable ignored) { }
            }
        }
        if (raw == null) {
            // v1.3.5 字段直接访问（方法混淆但字段通常保留）
            StringBuilder fields = new StringBuilder();
            Class<?> k = resp.getClass();
            while (k != null && k != Object.class && raw == null) {
                for (java.lang.reflect.Field fd : k.getDeclaredFields()) {
                    try {
                        fd.setAccessible(true);
                        Object v = fd.get(resp);
                        fields.append(fd.getName()).append(':').append(v == null ? "null" : v.getClass().getSimpleName()).append(' ');
                        if (v instanceof byte[] && ((byte[]) v).length > 0) { raw = (byte[]) v; break; }
                    } catch (Throwable ignored) { }
                }
                k = k.getSuperclass();
            }
            if (raw == null) {
                logLimit("[resp-body] all fields: " + fields);
            }
        }
        if (raw == null) return String.valueOf(resp);
        // v1.3.2 修复商店列表全灭：响应体可能是 gzip 压缩（1f 8b 开头）——
        // 旧逻辑直接 new String 后以非 { 开头被 writeTaskResp 丢弃，callApi 永远等不到落盘。
        // 这里统一解压/解码后再返回；解压失败按原文。
        String s = maybeGunzip(raw);
        return max > 0 && s.length() > max ? s.substring(0, max) + "...(truncated)" : s;
    }

    /** gzip 魔数（1f 8b）→ 解压；否则按 UTF-8 解码。解压/解码失败返回空串由调用方兜底 */
    private static String maybeGunzip(byte[] b) {
        if (b == null || b.length < 2) return "";
        try {
            if ((b[0] & 0xFF) == 0x1F && (b[1] & 0xFF) == 0x8B) {
                java.io.ByteArrayInputStream bin = new java.io.ByteArrayInputStream(b);
                java.util.zip.GZIPInputStream gz = new java.util.zip.GZIPInputStream(bin);
                java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = gz.read(buf)) > 0) out.write(buf, 0, n);
                gz.close();
                return out.toString("UTF-8");
            }
        } catch (Throwable t) {
            logLimit("[resp-body] gunzip fail: " + t);
        }
        return new String(b, java.nio.charset.StandardCharsets.UTF_8);
    }

    private static void log(String msg) {
        XposedBridge.log("[" + TAG + "] " + msg);
        RhFileLog.write(msg);
    }

    /**
     * v1.3.7 启动即借壳: 读 <cache>/rh_pending.json 挂 pending,
     * 让菜鸟 App 自己的第一个 mtop 请求被改写成我们的目标接口。
     * 实测依据: 菜鸟进程内 Mtop.instance 直调不进入构建层; MTOPWrapper 直调一律 406;
     * 只有借壳(App 自己的请求通道)能带完整 session/签名。
     */
    public static void armPendingFromFile(Context c) {
        try {
            if (c == null) return;
            java.io.File f = new java.io.File(c.getExternalCacheDir(), "rh_pending.json");
            if (!f.exists()) { log("[hijack] no pending file"); return; }
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            if (n <= 0) return;
            org.json.JSONObject j = new org.json.JSONObject(new String(b, 0, n, "UTF-8"));
            String api = j.optString("api", "");
            if (api.length() < 6) { log("[hijack] pending file bad api"); return; }
            long ts = j.optLong("ts", 0L);
            if (ts > 0 && System.currentTimeMillis() - ts > 15 * 60_000L) {
                log("[hijack] pending file expired: " + api);
                return;
            }
            String ver = j.optString("version", "1.0");
            String data = j.optString("data", "{}");
            pendingInvoke = new String[]{api, ver, data};
            pendingAt = System.currentTimeMillis();
            log("[hijack] armed from file: " + api + " v" + ver + " data=" + data);
        } catch (Throwable t) {
            log("[hijack] arm from file fail: " + t);
        }
    }

    /** v1.3.13 写注入标记(按用户空间隔离, 供 App 判定本分身是否激活) */


    /**
     * v1.3.14 借壳执行: 改写宿主 App 自己的下一个 mtop 请求为指定 api(带真实 body),
     *   响应由我方响应 hook 捕获落盘 -> 这里按 mtime 取回。
     *   (XMC 协议栈通道的响应只能靠宿主回调拿, 而宿主回调类型无法构造, 故走 mtopsdk 借壳)
     */
    public static String borrowViaPending(Context c, String api, String ver, String data, long waitMs) {
        try {
            java.io.File f = new java.io.File(c.getExternalCacheDir(), "rh_resp_" + api + ".json");
            long old = f.exists() ? f.lastModified() : 0L;
            setPendingInvoke(api, ver, data);
            long deadline = System.currentTimeMillis() + (waitMs > 0 ? waitMs : 12000L);
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(500);
                if (f.exists() && f.lastModified() > old && f.length() > 20) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    int n = in.read(b);
                    in.close();
                    if (n > 20) return new String(b, 0, n, "UTF-8");
                }
            }
            return null;
        } catch (Throwable t) {
            log("[borrow] fail " + api + ": " + t);
            return null;
        }
    }

    /** v1.3.14 设置待改写的请求(借壳用): 宿主 App 的下一个 mtop 请求会被换成这个 api */
    public static void setPendingInvoke(String api, String ver, String data) {
        try {
            pendingInvoke = new String[]{api, ver == null ? "1.0" : ver, data == null ? "{}" : data};
            pendingAt = System.currentTimeMillis();
            log("[pending-set] " + api + " v" + (ver == null ? "1.0" : ver));
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.3.14 借壳执行: 让宿主 App 自己发这个 api(带真签名/会话), 然后等它的响应落盘。
     *   用于直调拿不到响应的接口(会员 cube.task.trigger 等)。
     */
    public static String borrowCall(Context c, String api, String ver, String data, long waitMs) {
        try {
            java.io.File f = new java.io.File(c.getExternalCacheDir(), "rh_resp_" + api + ".json");
            long oldM = f.exists() ? f.lastModified() : 0L;
            setPendingInvoke(api, ver, data);
            long deadline = System.currentTimeMillis() + waitMs;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(400);
                if (f.exists() && f.lastModified() > oldM) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    int n = in.read(b);
                    in.close();
                    if (n > 8) return new String(b, 0, n, "UTF-8");
                }
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void writeInjectedMark() {
        try {
            Context c = appCtx;
            if (c == null) return;
            java.io.File d = new java.io.File(c.getFilesDir(), "rh_injected.txt");
            java.io.FileWriter w = new java.io.FileWriter(d, false);
            w.write("user=" + RhUser.userId() + " at=" + System.currentTimeMillis() + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }


}
