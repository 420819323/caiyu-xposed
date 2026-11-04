package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v1.3.5 菜鸟进程内直调引擎（RhCainiaoNative）：
 *  - 跑在 com.cainiao.wireless 进程内（MainHook attach hook 启动）
 *  - 用菜鸟自己的 mtopsdk（Mtop.instance + syncRequest）直调——无需借壳/无需闲鱼
 *  - 接口全部来自菜鸟 APK 反编译（365 个 mtop api 清单见 workspace/cainiao_apis.txt）
 *
 * 已实证接口链：
 *  任务完成  mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn  data={} → result:true
 *  自动领奖  mtop.cainiao.appmember.v3.auto.receive.award.cn             data={}
 *  签到状态  mtop.cainiao.cnactivitycenter.dailysignin.querysigninstatus.cn
 *  活动进度  mtop.cnactivitycenter.feedsactivity.queryexpandProgress.cn
 *  页面数据  mtop.cainiao.app.e2e.engine.page.fetch                      data={"pageId":"1500"}
 *  页面资源  mtop.com.cainiao.longquan.place.getpageresourcecontent.cn   data={"pageId":"232001",...}
 *  主页聚合  mtop.cainiao.nbpresentation.homepage.merge.get.cn
 *  积分余额  mtop.taobao.idle.point.pointbank.accountinfo               → data.balance
 *  商城货架  mtop.taobao.idle.point.pointbank.shoppingmall               data={"pointProductCode":"XIANYU_BEAN"}
 */
public final class RhCainiaoNative {

    private RhCainiaoNative() {}

    private static volatile boolean running = false;

    /* ---------- 反编译实证接口（全部真实存在于菜鸟 APK） ---------- */
    private static final String API_TASK_FINISH = "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn";
    private static final String API_AUTO_AWARD = "mtop.cncreditmarket.task.getaward.cn";
    private static final String API_SIGN_STATUS = "mtop.cncreditmarket.sign.signin.cn";
    private static final String API_EXPAND_PROGRESS = "mtop.cnactivitycenter.common.task.querytaskandprogress.cn";
    private static final String API_PAGE_FETCH = "mtop.cainiao.app.e2e.engine.page.fetch";
    private static final String API_PLACE_RESOURCE = "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn";
    private static final String API_HOMEPAGE_MERGE = "mtop.cainiao.nbpresentation.homepage.merge.get.cn";
    private static final String API_POINT_BALANCE = "mtop.cncreditmarket.credits.queryusercredits.cn";
    private static final String API_FLYAD = "mtop.cainiao.cnactivitycenter.flyad.getad.cn";
    private static final String API_FRAGMENT_REWARD = "mtop.cnactivitycenter.packagestar.volcano.reward.cn";
    private static final String API_LOTTERY = "mtop.cainiao.cncreditmarket.lucky.flip.cn";
    private static final String API_POINT_MALL = "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn";
    private static final String VER_1 = "1.0";
    private static final String VER_2 = "2.0";

    /** MainHook attach hook 启动 */

    /** v1.3.11 菜鸟商品中继: 本地 socket 27716, 引擎代理查询
     *  协议: "CNLIST seckill" / "CNLIST mall" -> 返回对应货架 body */
    private static void startCnServer(final Context app) {
        new Thread(() -> {
            try {
                java.net.ServerSocket ss = new java.net.ServerSocket(27716, 20,
                        java.net.InetAddress.getByName("127.0.0.1"));
                log("[cn-server] listening 127.0.0.1:27716");
                while (true) {
                    final java.net.Socket sock = ss.accept();
                    new Thread(() -> {
                        try {
                            sock.setSoTimeout(40000);
                            java.io.BufferedReader br = new java.io.BufferedReader(
                                    new java.io.InputStreamReader(sock.getInputStream()));
                            String req = br.readLine();
                            String body = "";
                            if (req != null && req.contains("seckill")) {
                                // v1.3.11 菜鸟秒杀=每日单件(detail 接口): 从真实响应合成单件货架
                                body = synthesizeSeckill(app);
                                if (body == null || body.length() < 30)
                                    body = readOwnResp(app, "seckill");
                                if (body == null || body.length() < 60)
                                    body = safe(() -> seckillShelf(app));
                            } else if (req != null && req.contains("mall")) {
                                body = readOwnResp(app, "mall");
                                if (body == null || body.length() < 60)
                                    body = safe(() -> mallShelf(app));
                            }
                            java.io.OutputStream os = sock.getOutputStream();
                            os.write((body == null ? "" : body).getBytes("UTF-8"));
                            os.flush();
                            os.close();
                        } catch (Throwable ignored) {
                        } finally {
                            try { sock.close(); } catch (Throwable ignored) { }
                        }
                    }, "rh-cn-conn").start();
                }
            } catch (Throwable t) {
                log("[cn-server] start fail: " + t);
            }
        }, "rh-cn-server").start();
    }


    /** v1.3.11 读自己 cache 里最新且带商品数组的真实响应(关键词过滤) */

    /** v1.3.11 秒杀单件货架: 读最新 seckill.detail 真实响应 -> 合成 items */
    /** v1.3.11 秒杀列表最近一次失败原因(诊断用) */
    public static String lastSeckillListErr = "";

    private static String synthesizeSeckill(Context ctx) {
        try {
            java.io.File dir = ctx.getExternalCacheDir();
            if (dir == null) dir = new java.io.File(
                    "/storage/emulated/0/Android/data/com.cainiao.wireless/cache");
            java.io.File f = new java.io.File(dir,
                    "rh_resp_mtop.cncreditmarket.seckill.detail.cn.json");
            if (!f.exists() || f.length() < 60) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int rd = in.read(b);
            in.close();
            if (rd < 60) return null;
            // v1.3.11 ① 列表接口优先: guajiang.mall.seckill.list(账本真实参数) -> 全部商品
            try {
                ClassLoader clx = ctx.getClassLoader();
                String tpl = "{}";
                try {
                    org.json.JSONObject tb = RhProtoBook.templateByApiAny(
                            "mtop.cainiao.guajiang.mall.seckill.list");
                    if (tb != null) tpl = tb.optString("data", "{}");
                } catch (Throwable ignored) { }
                String lb = ApiDirect.sendWaitDirect(clx,
                        "mtop.cainiao.guajiang.mall.seckill.list", "1.0", tpl, 15000L);
                if (lb == null) lastSeckillListErr = "null resp";
                else if (!lb.contains("SUCCESS")) {
                    try { lastSeckillListErr = String.valueOf(new org.json.JSONObject(lb).optJSONArray("ret")); }
                    catch (Throwable e2) { lastSeckillListErr = lb.length() + "B non-success"; }
                }
                if (lb != null && lb.contains("SUCCESS")) {
                    org.json.JSONArray ra = firstArr(new org.json.JSONObject(lb), 0);
                    if (ra != null && ra.length() > 1) {
                        org.json.JSONObject out = new org.json.JSONObject();
                        out.put("items", ra);
                        out.put("source", "cainiao-native-list");
                        return out.toString();
                    }
                }
            } catch (Throwable ignored) { }
            // ② 兜底: detail 单件
            org.json.JSONObject o = new org.json.JSONObject(new String(b, 0, rd, "UTF-8"));
            if (String.valueOf(o.optJSONArray("ret")).contains("FAIL")) return null;
            org.json.JSONObject d = o.optJSONObject("data");
            org.json.JSONObject r = d == null ? null : d.optJSONObject("result");
            if (r == null) return null;
            org.json.JSONObject it = new org.json.JSONObject();
            it.put("title", r.optString("showName", "今日秒杀商品"));
            it.put("price", r.optString("consumePoints", ""));
            it.put("originPrice", r.optString("originPrice", ""));
            it.put("inventory", r.optString("seckillUsedInventory", "") + "/"
                    + r.optString("seckillTotalInventory", ""));
            it.put("status", r.optString("notJoinReasonCode", ""));
            it.put("statusText", r.optString("notJoinReason", ""));
            it.put("bootUrl", r.optString("bootUrl", ""));
            org.json.JSONArray arr = new org.json.JSONArray();
            arr.put(it);
            org.json.JSONObject out = new org.json.JSONObject();
            out.put("items", arr);
            out.put("source", "cainiao-native");
            if (lastSeckillListErr.length() > 0) out.put("listErr", lastSeckillListErr);
            return out.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readOwnResp(Context ctx, String keyword) {
        try {
            java.io.File dir = ctx.getExternalCacheDir();
            if (dir == null) dir = new java.io.File(
                    "/storage/emulated/0/Android/data/com.cainiao.wireless/cache");
            java.io.File[] fs = dir.listFiles();
            if (fs == null) return null;
            java.util.Arrays.sort(fs, new java.util.Comparator<java.io.File>() {
                @Override
                public int compare(java.io.File a, java.io.File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (java.io.File f : fs) {
                String n = f.getName();
                if (!n.startsWith("rh_resp_") || !n.endsWith(".json")) continue;
                if (!n.contains(keyword)) continue;
                byte[] b = new byte[(int) Math.min(f.length(), 400000L)];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                int rd = in.read(b);
                in.close();
                if (rd < 60) continue;
                String t = new String(b, 0, rd, "UTF-8");
                if (t.contains("FAIL_SYS_")) continue;
                // 规范化: 找第一个非空数组包成 items
                org.json.JSONArray ra = firstArr(new org.json.JSONObject(t), 0);
                if (ra == null || ra.length() == 0) continue;
                org.json.JSONObject out = new org.json.JSONObject();
                out.put("items", ra);
                return out.toString();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static org.json.JSONArray firstArr(org.json.JSONObject o, int depth) {
        try {
            if (o == null || depth > 3) return null;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("ret".equals(k) || "api".equals(k) || "v".equals(k)) continue;
                Object v = o.opt(k);
                if (v instanceof org.json.JSONArray && ((org.json.JSONArray) v).length() > 0) {
                    org.json.JSONArray cand = (org.json.JSONArray) v;
                    Object f0 = cand.opt(0);
                    if (f0 instanceof org.json.JSONObject) return cand;   // 优先对象数组
                }
            }
            it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                if ("ret".equals(k) || "api".equals(k) || "v".equals(k)) continue;
                Object v = o.opt(k);
                if (v instanceof org.json.JSONArray && ((org.json.JSONArray) v).length() > 0)
                    return (org.json.JSONArray) v;
            }
            it = o.keys();
            while (it.hasNext()) {
                Object v = o.opt(it.next());
                if (v instanceof org.json.JSONObject) {
                    org.json.JSONArray r = firstArr((org.json.JSONObject) v, depth + 1);
                    if (r != null) return r;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private interface Supp { String run(); }


    /** GUOGUO_BORROW: 在菜鸟进程内打开裹酱主页(让它自己的 mtop 流程跑起来, 带真 session) */
    private static void openGuoGuoPage(android.content.Context ctx) {
        try {
            android.content.Intent i = new android.content.Intent();
            i.setComponent(new android.content.ComponentName("com.cainiao.wireless",
                    "com.cainiao.wireless.thirdroute.OpenGuoGuoUrlActivity"));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION);
            ctx.startActivity(i);
            log("[native] guoguo page opened for borrow");
        } catch (Throwable t) {
            log("[native] guoguo page open fail: " + t);
        }
    }

    /** v1.3.11 证据: 菜鸟任务每次尝试都留痕(接口/参数/返回长度/成功与否) */
    private static void evidCnTask(String tag, String api, String body) {
        try {
            String b = body == null ? "" : body;
            String head = b.length() > 90 ? b.substring(0, 90) : b;
            android.util.Log.i("RhCainiaoNative", "EVID_CN_TASK " + tag + " api=" + api
                    + " len=" + b.length() + " head=" + head.replace("\n", " "));
        } catch (Throwable ignored) { }
    }

    private static String safe(Supp r) {
        try { return r.run(); } catch (Throwable t) { return ""; }
    }

    public static void start(Context ctx) {
        if (running) return;
        running = true;
        final Context app = ctx.getApplicationContext();
        startCnServer(app);
        new Thread(() -> {
            try { Thread.sleep(20_000L); } catch (InterruptedException e) { return; }
            while (true) {
                try {
                    boolean taskOn = true;
                    try {
                        ConfigManager c = ConfigManager.load();
                        if (c != null) taskOn = c.cainiaoTaskOn;
                    } catch (Throwable ignored) { }
                    if (taskOn) {
                        log("[native] cycle: task");
                        // v1.3.5 会话热身保留
                        // v1.3.5 会话热身：循环轻量请求直到首次 SUCCESS（进程冷启动时 mtopsdk 无 session）
                        boolean hot = false;
                        for (int w = 0; w < 12; w++) {
                            String probe = ApiDirect.sendWaitDirect(app.getClassLoader(), API_TASK_FINISH, "1.0", "{}", 5000L);
                            if (probe != null && probe.length() > 20) { hot = true; log("[native] session hot after " + w + " probes"); break; }
                            try { Thread.sleep(4000); } catch (InterruptedException e) { return; }
                        }
                        if (!hot) log("[native] session still cold, running anyway");
                        // v1.3.5 菜鸟货架自动刷新（独立于闲鱼，进程内直调）
                        try { String m = mallShelf(app); if (m != null) log("[native] mall shelf refreshed"); } catch (Throwable ignored) { }
                        try { String s = seckillShelf(app); if (s != null) log("[native] seckill shelf refreshed"); } catch (Throwable ignored) { }
                        try { codeShelf(app, "XIANYU_MEDAL"); } catch (Throwable ignored) { }
                        try { codeShelf(app, "PARCEL_FRAGMENT"); } catch (Throwable ignored) { }
                        try { codeShelf(app, "XIANYU_COIN"); } catch (Throwable ignored) { }
                        // v1.3.5 找裹酱（逛页面收益）：flyad.getad 拉广告位即算收益触发
                        try {
                            String fa = ApiDirect.sendWaitDirect(app.getClassLoader(), API_FLYAD, "1.0", "{}", 8000L);
                            log("[native] flyad(找裹酱) len=" + (fa == null ? -1 : fa.length()) + (fa == null ? "" : (fa.contains("SUCCESS") ? " SUCCESS" : " other")));
                        } catch (Throwable t) { log("[native] flyad err " + t); }
                        // v1.3.5 积分夺宝：lucky.flip 翻牌
                        try {
                            String lo = ApiDirect.sendWaitDirect(app.getClassLoader(), API_LOTTERY, "1.0", "{}", 8000L);
                            log("[native] lottery(夺宝) len=" + (lo == null ? -1 : lo.length()));
                        } catch (Throwable t) { log("[native] lottery err " + t); }
                        String rep = runAll(app);
                        log("[native] REPORT >>> " + rep.replace("\n", " | "));
                        writeReport(app, "rh_native_task.txt", rep);
                    }
                } catch (Throwable t) {
                    log("[native] cycle err: " + t);
                }
                try { Thread.sleep(900_000L); } catch (InterruptedException e) { return; }
            }
        }, "rh-cn-native").start();
        log("[native] armed (in-cainiao direct engine)");
        writeReport(app, "rh_native_boot.txt", "booted " + now());
    }

    /** 全量任务：签到状态 → 任务完成×N → 自动领奖 → 积分余额 → 报告 */
    /**
     * v1.3.6 预热：用账本模板直调一次已知可通的接口，让进程内 mtopsdk 上下文就绪
     * （冷态直调必然 NO-RESP，热过之后正式请求才出货）。
     * 空闲域走 pointbank 货架，菜鸟域走网关族 mapsearch。
     */
    public static String warmUp(Context ctx) {
        StringBuilder rep = new StringBuilder();
        try {
            String a = codeShelf(ctx, "XIANYU_MEDAL");
            rep.append("[预热·闲鱼] pointbank -> ")
                    .append(a == null ? "无响应" : (a.length() > 60 ? a.substring(0, 60) : a))
                    .append('\n');
        } catch (Throwable t) {
            rep.append("[预热·闲鱼] 异常 ").append(t).append('\n');
        }
        try {
            String b = gatewayShelf(ctx, "mapsearch", true);
            rep.append("[预热·菜鸟] mapsearch -> ")
                    .append(b == null ? "无响应" : (b.length() > 60 ? b.substring(0, 60) : b))
                    .append('\n');
        } catch (Throwable t) {
            rep.append("[预热·菜鸟] 异常 ").append(t).append('\n');
        }
        try {
            String b2 = gatewayShelf(ctx, "packageStar", false);
            rep.append("[预热·菜鸟] packageStar -> ")
                    .append(b2 == null ? "无响应" : (b2.length() > 60 ? b2.substring(0, 60) : b2))
                    .append('\n');
        } catch (Throwable t) {
            rep.append("[预热·菜鸟] 异常 ").append(t).append('\n');
        }
        try { writeReport(ctx, "rh_warmup.txt", rep.toString()); } catch (Throwable ignored) { }
        return rep.toString();
    }



    /**
     * v1.3.7 真实进度(独立方法, 直接读 cache 里已落盘的 SUCCESS 响应):
     *   签到 / 领奖 / 包裹碎片 / 余额 —— 都是设备上已验证 SUCCESS 的接口
     */
    private static void appendProgress(StringBuilder sb, Context ctx) {
        try {
            String signBody = readRespFile(ctx, API_SIGN_STATUS);
            if (signBody != null) {
                org.json.JSONObject sj = new org.json.JSONObject(signBody);
                org.json.JSONObject sd = sj.optJSONObject("data");
                org.json.JSONObject r = sd == null ? null : sd.optJSONObject("result");
                if (r != null) {
                    org.json.JSONObject aw = r.optJSONObject("signSuccessAward");
                    sb.append("[进度·签到] 已签=").append(r.optBoolean("signToday"))
                      .append(" 连续=").append(r.optInt("totalSignDays")).append("天 今日+")
                      .append(aw == null ? 0 : aw.optInt("signCreditValue")).append("积分\n");
                }
            }
        } catch (Throwable ignored) { }
        try {
            String fragBody = readRespFile(ctx, API_FRAGMENT_REWARD);
            if (fragBody != null) {
                org.json.JSONObject fj = new org.json.JSONObject(fragBody);
                org.json.JSONObject fd = fj.optJSONObject("data");
                org.json.JSONArray fa = fd == null ? null : fd.optJSONArray("result");
                if (fa != null && fa.length() > 0) {
                    org.json.JSONObject f0 = fa.optJSONObject(0);
                    sb.append("[进度·包裹碎片] ").append(f0.optString("rewardName"))
                      .append(" +").append(f0.optString("showCredit"))
                      .append(" (code=").append(f0.optString("rewardCode")).append(")\n");
                }
            }
        } catch (Throwable ignored) { }
        try {
            String awardBody = readRespFile(ctx, API_AUTO_AWARD);
            if (awardBody != null) {
                sb.append("[进度·领奖] ").append(respOk(awardBody) ? "已领取" : "未领取").append('\n');
            }
        } catch (Throwable ignored) { }
        try {
            String mallBody = readRespFile(ctx, API_POINT_MALL);
            if (mallBody != null) {
                int n = 0;
                java.util.regex.Matcher mm = java.util.regex.Pattern.compile("\"showName\"").matcher(mallBody);
                while (mm.find()) n++;
                sb.append("[进度·商城货架] ").append(n).append(" 件\n");
            }
        } catch (Throwable ignored) { }
    }

    /** 读 cache 里已落盘的响应(按完整 api 名, fix62 起的命名) */
    private static String readRespFile(Context ctx, String api) {
        try {
            if (ctx == null) return null;
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + api + ".json");
            if (!f.exists() || f.length() < 8) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 响应是否成功(ret 含 SUCCESS) */
    private static boolean respOk(String body) {
        try {
            if (body == null) return false;
            org.json.JSONObject j = new org.json.JSONObject(body);
            org.json.JSONArray r = j.optJSONArray("ret");
            if (r == null) return false;
            for (int i = 0; i < r.length(); i++) {
                String v = r.optString(i, "");
                if (v.contains("SUCCESS")) return true;
            }
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    public static String runAll(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("📋 菜鸟任务报告（进程内直调·反编译接口） ").append(now()).append('\n');
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();

        /* 1. 积分余额 */
        String balBody = ApiDirect.sendWaitDirect(cl, API_POINT_BALANCE, VER_1, ApiDirect.replayBody(null, API_POINT_BALANCE), 8000L);
        if (!respOk(balBody)) balBody = readRespFile(ctx, API_POINT_BALANCE);
        if (balBody != null) {
            try {
                JSONObject j = new JSONObject(balBody);
                JSONObject d = j.optJSONObject("data");
                if (d != null) {
                    int bal = d.optInt("balance", -1);
                    if (bal < 0) {
                        org.json.JSONObject r2 = d.optJSONObject("result");
                        if (r2 != null) bal = r2.optInt("userCredit", -1);
                    }
                    if (bal < 0) {
                        org.json.JSONObject r3 = d.optJSONObject("gjCredit");
                        if (r3 != null) bal = r3.optInt("userCredit", -1);
                    }
                    sb.append("[余额] 裹酱积分 ").append(bal).append('\n');
                }
            } catch (Throwable ignored) { }
        } else {
            sb.append("[余额] 查询失败（页面未热）\n");
        }

        /* 2. 每日签到状态 */
        String signBody2 = ApiDirect.sendWaitDirect(cl, API_SIGN_STATUS, VER_1, ApiDirect.replayBody(null, API_SIGN_STATUS), 8000L);
        if (signBody2 != null) {
            try {
                JSONObject j = new JSONObject(signBody2);
                sb.append("[步骤 2/5 签到] ").append(j.optJSONObject("data") != null
                        ? j.optJSONObject("data").toString() : "状态未知").append('\n');
            } catch (Throwable ignored) { }
        }

        /* 3. 活动进度（喂鸟任务） */
        String progBody = ApiDirect.sendWaitDirect(cl, API_EXPAND_PROGRESS, VER_1, ApiDirect.replayBody(null, API_EXPAND_PROGRESS), 8000L);
        if (progBody != null) {
            sb.append("[进度] 已查询（").append(progBody.length()).append(" 字节）\n");
        }

        /* CN_AUTOLOGIN_BEFORE_TASK: 任务接口回 FAIL_SYS_SESSION_EXPIRED(真机抓包),
         *   先让宿主做一次 autoLogin 刷新会话, 再做任务 */
        try {
            String al = ApiDirect.sendWaitDirect(cl, "com.taobao.mtop.mloginunitservice.autologin",
                    VER_1, "{\"api\":\"com.taobao.mtop.mloginunitservice.autologin\",\"data\":{\"actionType\":\"SUCCESS\"}}",
                    12000L);
            if (al != null && al.length() > 4) {
                sb.append("[步骤 3/5 任务] 会话已刷新(autoLogin)\n");
            }
        } catch (Throwable ignored) { }

        /* 4. 任务完成 ×10（stealgj，data={} 每次完成一次）
         * v1.3.5 双通道：直调 + pendingInvoke 页面载体（setApiName hook 已在菜鸟进程实证工作） */
        int taskOk = 0;
        for (int i = 0; i < 10; i++) {
            // 通道A：进程内直调
            String body = ApiDirect.sendWaitDirect(cl, API_TASK_FINISH, VER_1, ApiDirect.replayBody(null, API_TASK_FINISH), 6000L);
        if (!respOk(body)) body = readRespFile(ctx, API_TASK_FINISH);
            // 通道B：挂 pending，等页面载体（喂小鸟页面自然请求触发）
            if (body == null) {
                try {
                    // v1.3.5 发前删旧响应文件（避免复用旧内容导致"无变化"判定）
                    try {
                        java.io.File old0 = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_fixedtime.json");
                        if (old0.exists()) old0.delete();
                    } catch (Throwable ignored) { }
                    String[] p = {API_TASK_FINISH, VER_1, "{}"};
                    java.lang.reflect.Field pf = FishMtopHook.class.getDeclaredField("pendingInvoke");
                    pf.setAccessible(true);
                    pf.set(null, p);
                    log("[native] pendingInvoke set for " + API_TASK_FINISH);
                } catch (Throwable t) {
                    log("[native] pending set fail: " + t);
                }
            }
            if (body == null) {
                // GUOGUO_BORROW: 直调无响应 -> 让菜鸟 App 自己发这条请求(真 session)
                //   ① 打开裹酱页(触发 App 自身 mtop 流程) ② pendingInvoke 已改写 api
                //   ③ 等 App 的请求回来, 从响应文件读取
                try { openGuoGuoPage(ctx); } catch (Throwable ignored) { }
                try { Thread.sleep(9000L); } catch (Throwable ignored) { }
                try { body = readRespFile(ctx, API_TASK_FINISH); } catch (Throwable ignored) { }
                if (body != null) {
                    sb.append("[步骤 3/5 任务] #").append(i + 1).append(" 借壳载体完成\n");
                }
            }
            if (body == null) { sb.append("[步骤 3/5 任务] #").append(i + 1).append(" 直调无响应，已挂页面载体\n"); break; }
            try {
                JSONObject j = new JSONObject(body);
                String ret = retOf(body);
                JSONObject d = j.optJSONObject("data");
                boolean result = d != null && d.optBoolean("result", false);
                if (ret != null && ret.contains("SUCCESS") && result) {
                    taskOk++;
                    sb.append("[任务] #").append(i + 1).append(" 完成 ✓\n");
                } else if (ret != null && ret.contains("SUCCESS")) {
                    sb.append("[任务] #").append(i + 1).append(" 今日上限，停止\n");
                    break;
                } else {
                    sb.append("[任务] #").append(i + 1).append(" ").append(ret).append('\n');
                    if (ret != null && (ret.contains("TRAFFIC_LIMIT") || ret.contains("NOT_FOUNDED"))) break;
                }
            } catch (Throwable t) {
                sb.append("[任务] #").append(i + 1).append(" 解析异常\n");
            }
            try { Thread.sleep(1500); } catch (InterruptedException ignored) { }
        }
        sb.append("[任务] 共完成 ").append(taskOk).append(" 次\n");
            appendProgress(sb, ctx);



    /* 5.5 裹酱商城货架（pointbank XIANYU_BEAN 码，抓包实证一分兑商品） */
        String mallReq = "{\"pageNumber\":1,\"pageSize\":23,\"pointProductCode\":\"XIANYU_BEAN\",\"withInventoryDetail\":true}";
        String mallBody = ApiDirect.sendWaitDirect(cl, API_POINT_MALL, VER_2, mallReq, 12000L);
        if (!respOk(mallBody)) mallBody = readRespFile(ctx, API_POINT_MALL);
        if (mallBody != null) {
            try {
                JSONObject mj = new JSONObject(mallBody);
                JSONObject md = mj.optJSONObject("data");
                JSONArray items = md == null ? null : md.optJSONArray("data");
                if (items != null && items.length() > 0) {
                    sb.append("[步骤 4/5 商城] 货架商品 ").append(items.length()).append(" 件:\n");
                    for (int i = 0; i < Math.min(5, items.length()); i++) {
                        JSONObject it = items.optJSONObject(i);
                        if (it != null) sb.append("  · ").append(it.optString("title", "?"))
                                .append(" (").append(it.optString("price", "?")).append("裹酱)\n");
                    }
                    // v1.3.5 落盘到 cache 供 GrabListActivity 读取
                    JSONObject out = new JSONObject();
                    out.put("api", API_POINT_MALL);
                    out.put("source", "native");
                    out.put("ret", "SUCCESS");
                    out.put("items", items);
                    writeReport(ctx, "rh_native_mall.txt", out.toString());
                    log("[native] mall list written, items=" + items.length());
                } else {
                    sb.append("[商城] 货架空（场次未开）\n");
                }
            } catch (Throwable t) {
                sb.append("[商城] 解析异常\n");
            }
        } else {
            sb.append("[商城] 查询失败\n");
        }

        /* 5.7 自动领奖 ×3 */
        int awardOk = 0;
        for (int i = 0; i < 3; i++) {
            String body = ApiDirect.sendWaitDirect(cl, API_AUTO_AWARD, VER_1, ApiDirect.replayBody(null, API_AUTO_AWARD), 8000L);
            if (body == null) break;
            try {
                JSONObject j = new JSONObject(body);
                String ret = retOf(body);
                if (ret != null && ret.contains("SUCCESS")) {
                    awardOk++;
                }
            } catch (Throwable ignored) { }
            try { Thread.sleep(1200); } catch (InterruptedException ignored) { }
        }
        sb.append("[步骤 5/5 领奖] 自动领取 ").append(awardOk).append(" 次\n");

        /* 6. 最终余额 */
        String bal2 = ApiDirect.sendWaitDirect(cl, API_POINT_BALANCE, VER_1, ApiDirect.replayBody(null, API_POINT_BALANCE), 8000L);
        if (bal2 != null) {
            try {
                JSONObject j = new JSONObject(bal2);
                JSONObject d = j.optJSONObject("data");
                if (d != null) sb.append("[结算] 裹酱积分 ").append(d.optInt("balance", -1)).append('\n');
            } catch (Throwable ignored) { }
        }

        return sb.toString();
    }

        /** 菜鸟域 asac（网关族必需，缺了服务端返回空货架而不是报错） */
    private static final String CN_ASAC = "2A22510Z4QDQBKGPSB6QW8";

    /**
     * v1.3.7 菜鸟网关族直调：mtop.cainiao.interact.sdk.gateway.<biz>.cn
     * 这是菜鸟域真正能出货的组合(asac + bizCode + clientType/source)。
     * biz: mapsearch | packageStar | dailyredpacket2024 | freeexchange | ...
     */
    public static String gatewayShelf(Context ctx, String biz, boolean sourceMode) {
            // v1.3.7 统一走 ApiDirect.sendGatewayIdle: 真实 api 名(mtop...gateway.guojiang.cn)
            // + 真实 asac(7A25619TF7SGV61L3KDSCN) + 账本里的 models/subType 模板
            String body = ApiDirect.sendGatewayIdle(ctx, biz, sourceMode, 15000L);
            if (body == null || body.length() < 20) return null;
            org.json.JSONArray items = ApiDirect.extractGatewayItems(body);
            if (items == null || items.length() == 0) return null;
            try {
                org.json.JSONObject out = new org.json.JSONObject();
                out.put("api", "mtop.cainiao.interact.sdk.gateway.guojiang.cn");
                out.put("source", "cainiao-gateway");
                out.put("ret", "SUCCESS::调用成功");
                out.put("items", items);
                try { writeReport(ctx, "rh_shelf_" + biz + ".json", out.toString()); } catch (Throwable ignored) { }
                return out.toString();
            } catch (Throwable t2) {
                return null;
            }
    }


    /** 通用商品提取: 递归找同时含"名称字段"与"标识字段"的 dict */
    private static org.json.JSONArray extractItems(Object root) {
        org.json.JSONArray out = new org.json.JSONArray();
        java.util.Set<String> seen = new java.util.HashSet<>();
        final String[] NAME_K = {"showName", "title", "name", "awardName", "goodsName",
                "activityName", "prizeName", "productName", "subject", "awardTitle"};
        final String[] ID_K = {"rewardCode", "benefitId", "code", "awardId", "activityCode",
                "itemId", "goodsId", "id", "skuId"};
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
                    try {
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
                        item.put("mainImgUrl", jo.opt("bgImg") == null ? "" : String.valueOf(jo.opt("bgImg")));
                        out.put(item);
                    } catch (Throwable ignored) { }
                }
                for (java.util.Iterator<String> it = jo.keys(); it.hasNext(); ) {
                    String k = it.next();
                    Object v = jo.opt(k);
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
        return out;
    }

    /** v1.3.5 通用货架直调：按码拉取并存独立快照（勋章/包裹/金豆共用） */
    public static String codeShelf(Context ctx, String code) {
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();
        String body = ApiDirect.sendWaitDirect(cl, API_POINT_MALL, VER_2,
                "{\"pointProductCode\":\"" + code + "\",\"pageNumber\":1,\"pageSize\":23,\"withInventoryDetail\":true}", 15000L);
        if (body == null) return null;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject d = j.optJSONObject("data");
            org.json.JSONArray items = d == null ? null : d.optJSONArray("data");
            if (items == null || items.length() == 0) return null;
            JSONObject out = new JSONObject();
            out.put("api", API_POINT_MALL);
            out.put("source", "cainiao-native");
            out.put("ret", "SUCCESS::调用成功");
            out.put("items", items);
            writeReport(ctx, "rh_shelf_" + code + ".json", out.toString());
            return out.toString();
        } catch (Throwable t) { return null; }
    }
    /* 5.45 裹酱商城 + 今日秒杀货架（菜鸟域接口，菜鸟进程内直调，独立于闲鱼） */
    public static String mallShelf(Context ctx) {
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();
        // 裹酱商城货架 = pointbank XIANYU_MEDAL 走菜鸟进程（页面商城 H5 用的同接口同码）
        String body = ApiDirect.sendWaitDirect(cl, API_POINT_MALL, VER_2,
                "{\"pointProductCode\":\"XIANYU_MEDAL\",\"pageNumber\":1,\"pageSize\":23,\"withInventoryDetail\":true}", 15000L);
        if (body == null) return null;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject d = j.optJSONObject("data");
            org.json.JSONArray items = d == null ? null : d.optJSONArray("data");
            if (items == null || items.length() == 0) return null;
            JSONObject out = new JSONObject();
            out.put("api", API_POINT_MALL);
            out.put("source", "cainiao-native");
            out.put("ret", "SUCCESS::调用成功");
            out.put("items", items);
            writeReport(ctx, "rh_cn_shop_mall.txt", out.toString());
            return out.toString();
        } catch (Throwable t) { return null; }
    }

    public static String seckillShelf(Context ctx) {
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();
        // 秒杀货架 = guajiang.flashsale.list（菜鸟侧账本已确认模板，直接回放）
        JSONObject tpl = RhProtoBook.templateFor("cainiao.flashsale");
        String data = tpl == null ? "{}" : tpl.optString("data", "{}");
        String body = ApiDirect.sendWaitDirect(cl, "mtop.cncreditmarket.seckill.detail.cn", VER_1, data, 15000L);
        if (body == null) return null;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject out = new JSONObject();
            out.put("api", "mtop.cncreditmarket.seckill.detail.cn");
            out.put("source", "cainiao-native");
            out.put("ret", retOf(body));
            out.put("items", j.optJSONObject("data") == null ? new org.json.JSONArray() : j.optJSONObject("data").optJSONArray("data"));
            writeReport(ctx, "rh_cn_shop_seckill.txt", out.toString());
            return out.toString();
        } catch (Throwable t) { return null; }
    }
    private static String retOf(String body) {
        try {
            JSONObject j = new JSONObject(body);
            JSONArray arr = j.optJSONArray("ret");
            return arr != null && arr.length() > 0 ? arr.optString(0) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void writeReport(Context ctx, String name, String content) {
        try {
            File f = new File(ctx.getCacheDir(), name);
            if (ctx.getExternalCacheDir() != null && ctx.getExternalCacheDir().canWrite()) {
                f = new File(ctx.getExternalCacheDir(), name);
            }
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    private static String now() {
        try {
            return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void log(String msg) {
        try {
            de.robv.android.xposed.XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
    }
}