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
    private static final String API_AUTO_AWARD = "mtop.cainiao.appmember.v3.auto.receive.award.cn";
    private static final String API_SIGN_STATUS = "mtop.cainiao.cnactivitycenter.dailysignin.querysigninstatus.cn";
    private static final String API_EXPAND_PROGRESS = "mtop.cnactivitycenter.feedsactivity.queryexpandProgress.cn";
    private static final String API_PAGE_FETCH = "mtop.cainiao.app.e2e.engine.page.fetch";
    private static final String API_PLACE_RESOURCE = "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn";
    private static final String API_HOMEPAGE_MERGE = "mtop.cainiao.nbpresentation.homepage.merge.get.cn";
    private static final String API_POINT_BALANCE = "mtop.taobao.idle.point.pointbank.accountinfo";
    private static final String API_FLYAD = "mtop.cainiao.cnactivitycenter.flyad.getad.cn";
    private static final String API_LOTTERY = "mtop.cainiao.cncreditmarket.lucky.flip.cn";
    private static final String API_POINT_MALL = "mtop.taobao.idle.point.pointbank.shoppingmall";
    private static final String VER_1 = "1.0";
    private static final String VER_2 = "2.0";

    /** MainHook attach hook 启动 */
    public static void start(Context ctx) {
        if (running) return;
        running = true;
        final Context app = ctx.getApplicationContext();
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
                            String probe = ApiDirect.sendWait(app.getClassLoader(), API_TASK_FINISH, "1.0", "{}", 5000L);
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
                            String fa = ApiDirect.sendWait(app.getClassLoader(), API_FLYAD, "1.0", "{}", 8000L);
                            log("[native] flyad(找裹酱) len=" + (fa == null ? -1 : fa.length()) + (fa == null ? "" : (fa.contains("SUCCESS") ? " SUCCESS" : " other")));
                        } catch (Throwable t) { log("[native] flyad err " + t); }
                        // v1.3.5 积分夺宝：lucky.flip 翻牌
                        try {
                            String lo = ApiDirect.sendWait(app.getClassLoader(), API_LOTTERY, "1.0", "{}", 8000L);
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
    public static String runAll(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("📋 菜鸟任务报告（进程内直调·反编译接口） ").append(now()).append('\n');
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();

        /* 1. 积分余额 */
        String balBody = ApiDirect.sendWait(cl, API_POINT_BALANCE, VER_1, "{}", 8000L);
        if (balBody != null) {
            try {
                JSONObject j = new JSONObject(balBody);
                JSONObject d = j.optJSONObject("data");
                if (d != null) sb.append("[余额] 裹酱积分 ").append(d.optInt("balance", -1)).append('\n');
            } catch (Throwable ignored) { }
        } else {
            sb.append("[余额] 查询失败（页面未热）\n");
        }

        /* 2. 每日签到状态 */
        String signBody = ApiDirect.sendWait(cl, API_SIGN_STATUS, VER_1, "{}", 8000L);
        if (signBody != null) {
            try {
                JSONObject j = new JSONObject(signBody);
                sb.append("[签到] ").append(j.optJSONObject("data") != null
                        ? j.optJSONObject("data").toString() : "状态未知").append('\n');
            } catch (Throwable ignored) { }
        }

        /* 3. 活动进度（喂鸟任务） */
        String progBody = ApiDirect.sendWait(cl, API_EXPAND_PROGRESS, VER_1, "{}", 8000L);
        if (progBody != null) {
            sb.append("[进度] 已查询（").append(progBody.length()).append(" 字节）\n");
        }

        /* 4. 任务完成 ×10（stealgj，data={} 每次完成一次）
         * v1.3.5 双通道：直调 + pendingInvoke 页面载体（setApiName hook 已在菜鸟进程实证工作） */
        int taskOk = 0;
        for (int i = 0; i < 10; i++) {
            // 通道A：进程内直调
            String body = ApiDirect.sendWait(cl, API_TASK_FINISH, VER_1, "{}", 6000L);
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
            if (body == null) { sb.append("[任务] #").append(i + 1).append(" 直调无响应，已挂页面载体\n"); break; }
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


    /* 5.5 裹酱商城货架（pointbank XIANYU_BEAN 码，抓包实证一分兑商品） */
        String mallReq = "{\"pageNumber\":1,\"pageSize\":23,\"pointProductCode\":\"XIANYU_BEAN\",\"withInventoryDetail\":true}";
        String mallBody = ApiDirect.sendWait(cl, API_POINT_MALL, VER_2, mallReq, 12000L);
        if (mallBody != null) {
            try {
                JSONObject mj = new JSONObject(mallBody);
                JSONObject md = mj.optJSONObject("data");
                JSONArray items = md == null ? null : md.optJSONArray("data");
                if (items != null && items.length() > 0) {
                    sb.append("[商城] 货架商品 ").append(items.length()).append(" 件:\n");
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
            String body = ApiDirect.sendWait(cl, API_AUTO_AWARD, VER_1, "{}", 8000L);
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
        sb.append("[领奖] 自动领取 ").append(awardOk).append(" 次\n");

        /* 6. 最终余额 */
        String bal2 = ApiDirect.sendWait(cl, API_POINT_BALANCE, VER_1, "{}", 8000L);
        if (bal2 != null) {
            try {
                JSONObject j = new JSONObject(bal2);
                JSONObject d = j.optJSONObject("data");
                if (d != null) sb.append("[结算] 裹酱积分 ").append(d.optInt("balance", -1)).append('\n');
            } catch (Throwable ignored) { }
        }

        return sb.toString();
    }

        /** v1.3.5 通用货架直调：按码拉取并存独立快照（勋章/包裹/金豆共用） */
    public static String codeShelf(Context ctx, String code) {
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) cl = RhCainiaoNative.class.getClassLoader();
        String body = ApiDirect.sendWait(cl, API_POINT_MALL, VER_2,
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
        String body = ApiDirect.sendWait(cl, API_POINT_MALL, VER_2,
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
        String body = ApiDirect.sendWait(cl, "mtop.cainiao.guajiang.flashsale.list", VER_1, data, 15000L);
        if (body == null) return null;
        try {
            JSONObject j = new JSONObject(body);
            JSONObject out = new JSONObject();
            out.put("api", "mtop.cainiao.guajiang.flashsale.list");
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