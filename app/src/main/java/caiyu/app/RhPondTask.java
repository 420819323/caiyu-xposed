package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v1.2.3 鱼塘任务引擎（RhPondTask）：
 * 进程内直调（复用 ApiDirect 通道 + 全局 MtopFinishEvent 落盘），
 * 全自动完成「赚饲料」全部可协议部分：
 *   1. oliver.show 拉任务列表（activityId=104042，taskInstanceId 即领奖 taskId）
 *   2. [新] ACCEPTED 任务触发推进：cube.task.trigger 记账到 AWARD
 *      （广告类先 play.ad.event.push 自报完成；多次型循环触发到 needTimes 满）
 *   3. AWARD 任务逐个 joy.community.activity.task.award 领取
 *      （必须带 asac；awardIndexList 传全部未领档位，一次全领）
 *   4. forest.energy.list 拉能量/签到气泡 → 逐个 forest.energy.issue 领取
 *   5. 投喂 + 复核补领一轮，输出报告（rh_tasks_pond.txt + 返回值）
 *
 * 10-21 实测（Redmi K20 Pro）：21 个任务 19 个 COMPLETE，累计 +380g 饲料。
 * 仍 ACCEPTED 的属服务端强行为校验（需真实打开第三方 App），触发即 FAIL 由报告呈现。
 */
public final class RhPondTask {

    private RhPondTask() {}

    /**
     * 打开闲鱼自动跑一次（用户语义：开启状态打开闲鱼就自动跑）。
     * 当日标记存闲鱼 internal files（external cache 会被闲鱼清理）；
     * 手动 socket POND 触发不受本标记与开关限制。
     */
    public static void autoRunDaily(final Context ctx) {
        try {
            // 仅主进程
            String proc = null;
            try {
                proc = (String) android.app.Application.class.getMethod("getProcessName").invoke(null);
            } catch (Throwable ignored) {
            }
            if (proc != null && proc.contains(":")) return;

            boolean on;
            try {
                ConfigManager cfg = ConfigManager.load();
                on = cfg != null && cfg.pond;
            } catch (Throwable t) {
                on = true; // 配置读取失败按默认开
            }
            if (!on) {
                RhFileLog.write("[pond] auto-run disabled by config (pond=false), skip");
                return;
            }

            // 当日标记
            String today = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US)
                    .format(new java.util.Date());
            java.io.File dir = ctx.getFilesDir();
            java.io.File mark = new java.io.File(dir != null ? dir
                    : new java.io.File("/data/data/com.taobao.idlefish/files"), "rh_pond_date.txt");
            String last = "";
            try {
                last = new String(java.nio.file.Files.readAllBytes(mark.toPath()), "UTF-8").trim();
            } catch (Throwable ignored) {
            }
            if (today.equals(last)) {
                RhFileLog.write("[pond] auto-run already done today, skip");
                return;
            }

            // 40s 等 mtop 通道热 + 闲鱼初始化完成
            RhFileLog.write("[pond] auto-run scheduled in 40s");
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        Thread.sleep(40000);
                        RhPondTask.run(ctx);
                        // 落当日标记
                        try {
                            String td = new java.text.SimpleDateFormat("yyyyMMdd",
                                    java.util.Locale.US).format(new java.util.Date());
                            java.io.File d2 = ctx.getFilesDir();
                            java.io.File m2 = new java.io.File(d2 != null ? d2
                                    : new java.io.File("/data/data/com.taobao.idlefish/files"),
                                    "rh_pond_date.txt");
                            java.io.FileWriter w = new java.io.FileWriter(m2, false);
                            w.write(td);
                            w.close();
                        } catch (Throwable ignored) {
                        }
                        RhFileLog.write("[pond] auto-run finished, mark saved");
                    } catch (Throwable t) {
                        RhFileLog.write("[pond] auto-run fail: " + t);
                    }
                }
            }, "rh-pond-auto").start();
        } catch (Throwable t) {
            RhFileLog.write("[pond] autoRunDaily err: " + t);
        }
    }

    /** 城市区号 + 定位：默认走 RhLocationContext 动态捕获（ConfigManager pondFishAdCode/pondGps 可手动覆盖） */

    /** 后台线程调用；返回报告全文（同时写 rh_tasks_pond.txt） */

    // EARN_FEED_SRC: 照抄 小黄鱼 v1.2.7 CoinTaskEngine 的鱼塘任务原文实现
    //   赚饲料: mtop.taobao.idle.forest.feed.task.extra (body 用宿主捕获的真实 body)
    //   收能量: mtop.taobao.idle.forest.energy.issue  v3.0
    //           {bubbleId, secondScene(默认 FISH_POND), from:"FISH_POND"}
    //   能量列表: mtop.taobao.idle.forest.energy.list
    //   喂食    : mtop.taobao.idle.forest.animal.feed
    private static final String SRC_API_FEED_TASK_EXTRA = "mtop.taobao.idle.forest.feed.task.extra";
    private static final String SRC_API_ENERGY_ISSUE = "mtop.taobao.idle.forest.energy.issue";
    private static final String SRC_API_ENERGY_LIST = "mtop.taobao.idle.forest.energy.list";
    // POND_ANIMAL_FEED: 官方"赚饲料"真接口(官方请求体 {"feedId":...}) + 饲料来源列表
    private static final String SRC_API_ANIMAL_FEED = "mtop.taobao.idle.forest.animal.feed";
    private static final String SRC_API_ANIMAL_LIST = "mtop.taobao.idle.forest.animal.benefit.list";
    // POND_SRC_FLOW: 照抄 小黄鱼 v1.2.7 CoinTaskEngine 1904 行: 头部信息取 feedId 与剩余饲料
    private static final String SRC_API_FOREST_HEAD = "mtop.taobao.idle.forest.head.extra";
    // POND_FEED_ACTIVITY_104042: 鱼塘「领饲料」走 joy.community.activity.task.award
    //   活动 ID = 104042 (小黄鱼 v1.2.6 抓包实锤), 参数含 fishAdCode/gps/taskId
    //   (此前误用会员活动 102178 -> 领到的是会员经验, 所以鱼塘饲料一个都领不到)
    private static final String POND_FEED_ACTIVITY_ID = "104042";
    private static final String POND_FEED_AWARD_API = "mtop.taobao.idle.joy.community.activity.task.award";
    // POND_TRIGGER_104042: 鱼塘上报(昨天 11-03 09:53 实测有响应的形态):
    //   cube.task.trigger v1.0 {"activityId":"104042","idempotentKey":<毫秒>,"taskInstanceId":"1040423630"}
    private static final String POND_TRIGGER_API = "mtop.taobao.idle.cube.task.trigger";
    // POND_INBOX_ID: 饲料 inbox(官方抓包: mtop.idle.play.inbox.fetch {"inboxId":"1221"})
    private static final String SRC_API_INBOX = "mtop.idle.play.inbox.fetch";
    private static final String SRC_API_FOREST_FEED = "mtop.taobao.idle.forest.animal.feed";

    // EARN_FEED_V2_SRC: 严格照抄 小黄鱼 v1.2.7 CoinTaskEngine 鱼塘任务流程
    //   ① oliver.show v2.0 {activityId:104042} 取鱼塘任务列表
    //   ② 逐个任务 forest.feed.task.extra v1.0 (参数取自任务项 + fishAdCode + gps)
    //   ③ forest.energy.issue v3.0 {bubbleId, secondScene, from:FISH_POND} 收能量
    //   ④ 复核: 再拉一次任务列表, 只有状态真变化才计入完成(不误报)

    // FROZEN_POND: 鱼塘开关(由引擎侧读配置后写入)
    private static boolean pondClaimOn = false;
    private static boolean pondFeedOn = false;

    /** 引擎侧设置鱼塘开关 */
    public static void setPondSwitches(boolean claim, boolean feed) {
        pondClaimOn = claim;
        pondFeedOn = feed;
    }

    /** POND_DEEPSTRING: 照抄 小黄鱼 deepString —— feedId/canFeedTime 藏在 data.animalsFeeding 里 */
    private static String deepString(org.json.JSONObject o, String key, int depth) {
        try {
            if (o == null || depth > 3) return "";
            String v = o.optString(key, "");
            if (v != null && v.length() > 0) return v;
            org.json.JSONArray ks = o.names();
            if (ks != null) {
                for (int i = 0; i < ks.length(); i++) {
                    org.json.JSONObject sub = o.optJSONObject(ks.optString(i));
                    if (sub != null) {
                        String r = deepString(sub, key, depth + 1);
                        if (r.length() > 0) return r;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    public static String earnFeedAndEnergy(android.content.Context ctx, StringBuilder sb) {
        // POND_TNUM_SUM: 本次累计获得的饲料数
        int feedOk = 0, feedFail = 0, energyOk = 0, energyFail = 0, verified = 0;
        int feedGained = 0, feedLimit = 0;   // POND_TNUM_SUM: 本次累计获得的饲料数
        try {
            if (ctx == null) return "";
            ClassLoader cl = ctx.getClassLoader();
            String fish = "", gps = "";
            // POND_NULL_GUARD: fishAdCode/gps 可能为 null, 必须空判(之前直接 .length() NPE)
            try { fish = RhLocationContext.fishAdCode(); } catch (Throwable ignored) { }
            try { gps = RhLocationContext.gps(); } catch (Throwable ignored) { }
            if (fish == null) fish = "";
            if (gps == null) gps = "";
            sb.append("fishAdCode=").append(fish.length() > 0 ? fish : "(缺)")
                    .append(" gps=").append(gps.length() > 0 ? gps : "(缺)").append('\n');

            // ① 鱼塘任务列表: oliver.show v2.0 activityId=104042
            // POND_USE_CAPTURED / POND_DIRECT_READ: 任务列表优先用【官方抓包响应】(引擎内直读, 不走 socket)(直调常无响应),
            //   再退直调 —— 符合"用抓包任务接口数据"的要求
            String olBody = null;
            try {
                String cap = FishMtopHook.readOfficialResp("mtop.taobao.idle.oliver.show");
                if (cap != null && cap.length() > 100 && !cap.contains("FAIL_SYS_")
                        && cap.contains("\"taskList\"")) {
                    olBody = cap;
                    sb.append("[0] 任务列表来自官方抓包响应\n");
                }
            } catch (Throwable ignored) { }
            if (olBody == null) {
                olBody = ApiDirect.sendWaitDirect(cl, "mtop.taobao.idle.oliver.show", "2.0",
                        "{\"activityId\":\"104042\",\"needBenefits\":true,\"needHadWin\":false,"
                                + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}", 15000L);
            }
            org.json.JSONArray tasks = null;
            try {
                org.json.JSONObject oo = new org.json.JSONObject(olBody == null ? "{}" : olBody);
                org.json.JSONObject dd = oo.optJSONObject("data");
                if (dd != null) tasks = dd.optJSONArray("taskList");
            } catch (Throwable ignored) { }
            if (tasks == null || tasks.length() == 0) {
                sb.append("[1] 鱼塘任务列表为空/无响应 ").append(brief(olBody)).append('\n');
            } else {
                sb.append("[1] 鱼塘任务列表 ").append(tasks.length()).append(" 项\n");
                java.util.Set<String> before = new java.util.HashSet<>();
                for (int i = 0; i < tasks.length(); i++) {
                    try {
                        org.json.JSONObject it = tasks.getJSONObject(i);
                        String key = it.optString("taskInstanceId", it.optString("openId", ""))
                                + "|" + it.optString("idleTaskStatus", "");
                        before.add(key);
                    } catch (Throwable ignored) { }
                }
                // POND_REAL_FEED: 鱼塘赚饲料的真实接口就是 forest.feed.task.extra(官方请求体为空对象),
                //   之前误用了会员活动(oliver.show 102178)的任务列表, 所以条目全是"会员活动任务"。
                //   现在: 反复调用 feed.task.extra, 每次响应里的饲料增量即收益, 复核靠响应对比。
                // feedOk / feedFail 复用方法外层声明(见方法开头)
                for (int i = 0; i < 8; i++) {
                    // POND_INBOX_ID: 先问 inbox 要有效 inboxId(官方抓包: feed.task.extra 需要有效 inboxId,
                    //   空 inboxId 只会返回 tnum=0)
                    String inboxId = "";   // POND_NO_INBOX_DEP
                    try {
                        // POND_NO_INBOX_DEP: 源码无此步(官方 feed.task.extra 的 data 为空对象), 跳过
                        org.json.JSONObject inb = null;
                        if (inb != null) {
                            org.json.JSONObject id0 = inb.optJSONObject("data");
                            if (id0 != null) {
                                inboxId = id0.optString("inboxId", id0.optString("id", ""));
                                if (inboxId.length() == 0) {
                                    org.json.JSONObject ib = id0.optJSONObject("inbox");
                                    if (ib != null) inboxId = ib.optString("inboxId", "");
                                }
                            }
                            if (inboxId.length() == 0) inboxId = inb.optString("inboxId", "");
                        }
                    } catch (Throwable ignored) { }
                    if (inboxId.length() == 0) inboxId = "1221";   // 官方抓包值
                    String fb2 = "";
                    try {
                        fb2 = ApiDirect.replayBody(ctx, SRC_API_FEED_TASK_EXTRA);
                    } catch (Throwable ignored) { }
                    String useBody2 = "{}";   // POND_SRC_FLOW: 源码 2063 行 data=null
                    String r3 = null;
                    // POND_SHARED_CALLER: 用共享调用器(读直调独立响应文件 rh_direct_<api>.json);
                    //   证据: 同一接口手动直调返回 SUCCESS, 而旧路径读不到自己的响应
                    // POND_XMC_SYNC: 改走照抄小黄鱼的高层协议栈同步通道
                    try {
                        String rRaw = ApiDirect.sendViaXmcSync(cl, SRC_API_FEED_TASK_EXTRA, "1.0",
                                useBody2, 15000L);
                        if (rRaw != null && rRaw.length() > 8) r3 = rRaw;
                    } catch (Throwable ignored) { }
                    if (r3 == null || r3.length() < 8) {
                        try {
                            org.json.JSONObject rj3 = FishTaskAuto.callApiShared(
                                    SRC_API_FEED_TASK_EXTRA, "1.0", useBody2, "pondFeed");
                            if (rj3 != null) r3 = rj3.toString();
                        } catch (Throwable ignored) { }
                    }
                    if (r3 == null || r3.length() < 8) {
                        try {
                            r3 = ApiDirect.sendWaitDirect(cl, SRC_API_FEED_TASK_EXTRA, "1.0",
                                    useBody2, 12000L);
                        } catch (Throwable ignored) { }
                    }
                    boolean ok3 = respSuccess(r3);
                    if (ok3) {
                        feedOk++;
                        // POND_TNUM_SUM: 累加服务端返回的 tnum(本次实际获得的饲料数)
                        try {
                            org.json.JSONObject jo = new org.json.JSONObject(r3);
                            org.json.JSONObject jd = jo.optJSONObject("data");
                            if (jd != null) {
                                int tn = jd.optInt("tnum", 0);
                                int tl = jd.optInt("tnumLimit", 0);
                                if (tn > 0) feedGained += tn;
                                if (tl > 0) feedLimit = tl;
                            }
                        } catch (Throwable ignored) { }
                        sb.append("收集能量 🌾 获取[鱼塘饲料] 第").append(i + 1).append("次")
                                .append(brief(r3)).append('\n');
                    } else {
                        feedFail++;
                        sb.append("收集能量 🌾 获取[鱼塘饲料] 第").append(i + 1).append("次 失败 ")
                                .append(brief(r3)).append('\n');
                    }
                    try { Thread.sleep(1500L); } catch (Throwable ignored) { }
                }
                // ④ 复核: 再拉一次列表, 比较状态集合
                String ol2 = ApiDirect.sendWaitDirect(cl, "mtop.taobao.idle.oliver.show", "2.0",
                        "{\"activityId\":\"104042\",\"needBenefits\":true,\"needHadWin\":false,"
                                + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}", 15000L);
                java.util.Set<String> after = new java.util.HashSet<>();
                try {
                    org.json.JSONObject oo2 = new org.json.JSONObject(ol2 == null ? "{}" : ol2);
                    org.json.JSONObject dd2 = oo2.optJSONObject("data");
                    org.json.JSONArray t2 = dd2 == null ? null : dd2.optJSONArray("taskList");
                    if (t2 != null) {
                        for (int i = 0; i < t2.length(); i++) {
                            org.json.JSONObject it = t2.getJSONObject(i);
                            after.add(it.optString("taskInstanceId", it.optString("openId", ""))
                                    + "|" + it.optString("idleTaskStatus", ""));
                        }
                    }
                } catch (Throwable ignored) { }
                for (String k : after) {
                    if (!before.contains(k)) verified++;
                }
                sb.append("[复核] 复核后状态变化 ").append(verified).append(" 项(仅计入已核销)\n");
            }

            // ③ 收能量(源码原文 v3.0)
            String el = null;
            try {
                String capE = FishMtopHook.readOfficialResp("mtop.taobao.idle.forest.energy.list");
                if (capE != null && capE.length() > 40 && !capE.contains("FAIL_SYS_")) el = capE;
            } catch (Throwable ignored) { }
            if (el == null) {
                el = ApiDirect.sendWaitDirect(cl, SRC_API_ENERGY_LIST, "1.0",
                        "{\"pageNum\":1,\"pageSize\":30,\"startId\":\"\"}", 10000L);
            }
            org.json.JSONArray bubbles = null;
            try {
                org.json.JSONObject eo = new org.json.JSONObject(el == null ? "{}" : el);
                org.json.JSONObject ed = eo.optJSONObject("data");
                if (ed != null) bubbles = ed.optJSONArray("data");
            } catch (Throwable ignored) { }
            if (bubbles != null && bubbles.length() > 0) {
                for (int i = 0; i < bubbles.length(); i++) {
                    try {
                        org.json.JSONObject b = bubbles.getJSONObject(i);
                        String bid = b.optString("bubbleId", b.optString("id", ""));
                        if (bid.length() == 0) continue;
                        // POND_FROM_WODE: 官方真机请求体 from="wode" / secondScene 默认 qiandaonengliang-xy
                        String scene = b.optString("secondScene", "");
                        if (scene.length() == 0) scene = "qiandaonengliang-xy";
                        org.json.JSONObject data = new org.json.JSONObject();
                        data.put("bubbleId", bid);
                        data.put("secondScene", scene);
                        data.put("from", "wode");
                        String r2 = ApiDirect.sendWaitDirect(cl, SRC_API_ENERGY_ISSUE, "3.0",
                                data.toString(), 10000L);
                        boolean ok2 = respSuccess(r2);
                        if (ok2) energyOk++; else energyFail++;
                        sb.append("收集能量 🌾 获取[").append(bid).append("] ")
                                .append(ok2 ? "已收" : "失败").append(brief(r2)).append('\n');
                    } catch (Throwable t) {
                        energyFail++;
                    }
                }
            } else {
                sb.append("[收能量] 无能量气泡 ").append(brief(el)).append('\n');
            }
            // POND_SRC_FLOW: ① head.extra 取 feedId/剩余饲料(源码1904-1926) ⑤ 喂食(源码2108, 需10g)
            try {
                String headFeedId = "";
                int remainFeed = -1;
                try {
                    // POND_FEED_CANFEEDTIME: 照抄 小黄鱼 2229 行 send(API_FOREST_HEAD_EXTRA, API_VERSION, null, ...)
                    //   参数必须是 null(传 {} 会破坏宿主签名); 剩余饲料字段是 canFeedTime(每次 -10g)
                    // POND_XMC_SYNC: 走照抄小黄鱼的高层协议栈同步通道(回调取响应)
                    String hdRaw = ApiDirect.sendViaXmcSync(cl, SRC_API_FOREST_HEAD, "1.0", null, 15000L);
                    org.json.JSONObject hd = null;
                    try { if (hdRaw != null && hdRaw.length() > 8) hd = new org.json.JSONObject(hdRaw); }
                    catch (Throwable ignored) { }
                    // HEAD_RAW_DUMP: 打印原始响应, 便于定位 feedId 字段位置
                    try {
                        if (hdRaw != null && hdRaw.length() > 8) {
                            sb.append("  [头部原始] ").append(hdRaw.length() > 400
                                    ? hdRaw.substring(0, 400) : hdRaw).append('\n');
                            RhFileLog.write("[pond-head] " + hdRaw);
                        }
                    } catch (Throwable ignored) { }
                    if (hd != null) {
                        org.json.JSONObject dd = hd.optJSONObject("data");
                        if (dd != null) {
                            // POND_DEEPSTRING: feedId/canFeedTime 常藏在 data.animalsFeeding 里
                            String df = deepString(dd, "feedId", 0);
                            if (df != null && df.length() > 0) headFeedId = df;
                            String cf = deepString(dd, "canFeedTime", 0);
                            if (cf != null && cf.length() > 0) {
                                try { remainFeed = Integer.parseInt(cf.trim()); } catch (Throwable ignored) { }
                            }
                            if (remainFeed < 0) remainFeed = dd.optInt("feedNum", -1);
                            if (headFeedId.length() == 0) {
                                org.json.JSONObject h2 = dd.optJSONObject("head");
                                if (h2 != null) headFeedId = h2.optString("feedId", "");
                            }
                        }
                    }
                } catch (Throwable ignored) { }
                sb.append("  [头部] feedId=").append(headFeedId)
                        .append(" 剩余饲料=").append(remainFeed).append("g\n");
                sb.append("  神奇鱼塘头部 feedId=")
                        .append(headFeedId.length() > 0 ? headFeedId : "(无)")
                        .append(" 剩余饲料=").append(remainFeed).append("g\n");
                int feedTimes = 0;
                // FROZEN_POND: 投喂默认关闭(未试机验证)
                if (!pondFeedOn) {
                    sb.append("  [投喂] 开关未开启(已固化: 只做鱼塘赚饲料)\n");
                }
                if (pondFeedOn && headFeedId.length() > 0 && remainFeed >= 10) {
                    // POND_XMC_SYNC: 照抄 小黄鱼 2218 行 —— 逐次投喂, 每次 -10g, 直到不足 10g
                    for (int fi = 0; fi < 20; fi++) {
                        org.json.JSONObject fd2 = new org.json.JSONObject();
                        fd2.put("feedId", headFeedId);
                        String frRaw = ApiDirect.sendViaXmcSync(cl, SRC_API_ANIMAL_FEED, "1.0",
                                fd2.toString(), 15000L);
                        boolean okF2 = frRaw != null && frRaw.contains("SUCCESS");
                        if (!okF2) {
                            sb.append("  收集能量 🌾 投喂[").append(headFeedId).append("] 第")
                                    .append(fi + 1).append("次失败 ")
                                    .append(frRaw == null ? "(无响应)" : "").append('\n');
                            break;
                        }
                        feedTimes++;
                        if (remainFeed >= 10) remainFeed -= 10;
                        sb.append("  收集能量 🌾 投喂[").append(headFeedId).append("] 第")
                                .append(fi + 1).append("次成功, 剩余约 ").append(remainFeed).append("g\n");
                        if (remainFeed < 10) break;
                        try { Thread.sleep(800L); } catch (Throwable ignored) { }
                    }
                } else {
                    sb.append("  [投喂] 跳过(剩余饲料 ").append(remainFeed)
                            .append("g 不足 10g 或无 feedId)\n");
                }
                sb.append("  [投喂] 共 ").append(feedTimes).append(" 次\n");
            } catch (Throwable ignored) { }
            // POND_TRIGGER_104042: 先按昨天(11-03 09:53 实测 282ms 有响应)的形态上报
            try {
                String asac0 = "";
                try { asac0 = RhLocationContext.asac(); } catch (Throwable ignored) { }
                if (asac0 == null) asac0 = "";
                String fish0 = "";
                try { fish0 = RhLocationContext.fishAdCode(); } catch (Throwable ignored) { }
                String gps0 = "";
                try { gps0 = RhLocationContext.gps(); } catch (Throwable ignored) { }
                if (fish0 == null) fish0 = "";
                if (gps0 == null) gps0 = "";
                String tl0 = ApiDirect.sendWaitDirect(cl, "mtop.taobao.idle.oliver.show", "2.0",
                        "{\"activityId\":\"" + POND_FEED_ACTIVITY_ID + "\",\"needBenefits\":true,\"needHadWin\":false,"
                                + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}", 15000L);
                org.json.JSONArray tarr = null;
                try {
                    if (tl0 != null) {
                        org.json.JSONObject jo0 = new org.json.JSONObject(tl0);
                        org.json.JSONObject dd0 = jo0.optJSONObject("data");
                        if (dd0 != null) tarr = dd0.optJSONArray("taskList");
                    }
                } catch (Throwable ignored) { }
                int trigOk = 0, trigFail = 0;
                if (tarr != null) {
                    for (int i = 0; i < tarr.length(); i++) {
                        try {
                            org.json.JSONObject it = tarr.getJSONObject(i);
                            String st0 = it.optString("idleTaskStatus", "");
                            if (!"ACCEPTED".equals(st0) && !"AWARD".equals(st0)) continue;
                            String tid0 = it.optString("taskInstanceId", "");
                            if (tid0.length() == 0) continue;
                            org.json.JSONObject td = new org.json.JSONObject();
                            td.put("activityId", POND_FEED_ACTIVITY_ID);
                            td.put("idempotentKey", System.currentTimeMillis());
                            td.put("taskInstanceId", Long.parseLong(tid0));
                            String tr = ApiDirect.sendWaitDirect(cl, POND_TRIGGER_API, "1.0",
                                    td.toString(), 12000L);
                            boolean ok0 = tr != null && tr.contains("SUCCESS");
                            if (ok0) {
                                trigOk++;
                                sb.append("  收集能量 🌾 上报[").append(tid0).append("] 成功\n");
                            } else {
                                trigFail++;
                                sb.append("  收集能量 🌾 上报[").append(tid0).append("] 失败 ")
                                        .append(tr == null ? "(无响应)" : "").append('\n');
                            }
                            try { Thread.sleep(600L); } catch (Throwable ignored) { }
                        } catch (Throwable ignored) { }
                    }
                }
                sb.append("  [上报] 成功 ").append(trigOk).append(" 失败 ").append(trigFail).append('\n');
            } catch (Throwable tTr) {
                sb.append("  [上报] 异常 ").append(tTr.getClass().getSimpleName()).append('\n');
            }
            // POND_FEED_ACTIVITY_104042: 领饲料 = joy.community.activity.task.award
            //   参数(抓包实锤): {activityId:104042, asac, awardIndexList:"1", fishAdCode, gps, taskId}
            try {
                String asac = "";
                String actId2 = "";   // POND_AWARD_INDEX_FROM_TASK: activityDO.activityId
                try { asac = RhLocationContext.asac(); } catch (Throwable ignored) { }
                String fish2 = "";
                try { fish2 = RhLocationContext.fishAdCode(); } catch (Throwable ignored) { }
                String gps2 = "";
                try { gps2 = RhLocationContext.gps(); } catch (Throwable ignored) { }
                if (asac == null) asac = "";
                if (fish2 == null) fish2 = "";
                if (gps2 == null) gps2 = "";
                org.json.JSONArray tl2 = null;
                String lj2 = null;
                try {
                    // POND_CLAIM_FRESH_SHOW: 先用高层协议栈同步通道取一次 oliver.show(104042),
                    //   保证 taskList 是【本次】的; 失败再回落读已落盘文件
                    try {
                        String fresh = ApiDirect.sendViaXmcSync(cl, "mtop.taobao.idle.oliver.show", "2.0",
                                "{\"activityId\":\"" + POND_FEED_ACTIVITY_ID + "\",\"needBenefits\":true,"
                                        + "\"needHadWin\":false,\"showEmptyInventory\":false,"
                                        + "\"withInventoryDetail\":false}", 15000L);
                        if (fresh != null && fresh.length() > 200) lj2 = fresh;
                    } catch (Throwable ignored) { }
                    // POND_AWARD_FROM_FILE: 直调拿不到响应, 改读已落盘的 oliver.show 响应
                    if (lj2 == null || lj2.length() < 200) {
                        try {
                            java.io.File of = new java.io.File(ctx.getExternalCacheDir(),
                                    "rh_resp_mtop.taobao.idle.oliver.show.json");
                            if (of.exists() && of.length() > 200) {
                                byte[] ob = new byte[(int) of.length()];
                                java.io.FileInputStream oin = new java.io.FileInputStream(of);
                                int on = oin.read(ob);
                                oin.close();
                                if (on > 200) lj2 = new String(ob, 0, on, "UTF-8");
                            }
                        } catch (Throwable ignored) { }
                    }
                    if (lj2 == null || lj2.length() < 200) {
                        lj2 = ApiDirect.sendWaitDirect(cl, "mtop.taobao.idle.oliver.show", "2.0",
                                "{\"activityId\":\"" + POND_FEED_ACTIVITY_ID + "\",\"needBenefits\":true,\"needHadWin\":false,"
                                        + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}", 15000L);
                    }
                    if (lj2 != null) {
                        org.json.JSONObject jo2 = new org.json.JSONObject(lj2);
                        org.json.JSONObject dd2 = jo2.optJSONObject("data");
                        if (dd2 != null) {
                            tl2 = dd2.optJSONArray("taskList");
                            // POND_AWARD_INDEX_FROM_TASK: activityDO.asac / activityId(小黄鱼 2603-2608)
                            org.json.JSONObject act2 = dd2.optJSONObject("activityDO");
                            if (act2 != null) {
                                String a2 = act2.optString("asac", "");
                                if (a2 != null && a2.length() > 4) asac = a2;
                                String id2 = act2.optString("activityId", "");
                                if (id2 != null && id2.length() > 2) actId2 = id2;
                            }
                        }
                    }
                } catch (Throwable ignored) { }
                int awardOk = 0, awardFail = 0, gained2 = 0;
                if (tl2 != null && pondClaimOn) {
                    // POND_DEEPSTRING: 打印状态分布, 判断是"已领完"还是"状态字段不对"
                    try {
                        java.util.HashMap<String, Integer> stc = new java.util.HashMap<String, Integer>();
                        for (int si = 0; si < tl2.length(); si++) {
                            org.json.JSONObject so = tl2.optJSONObject(si);
                            if (so == null) continue;
                            String ss = so.optString("idleTaskStatus", "(无)");
                            Integer c = stc.get(ss);
                            stc.put(ss, c == null ? 1 : c + 1);
                        }
                        sb.append("  [104042 状态分布] ").append(stc.toString()).append('\n');
                    } catch (Throwable ignored) { }
                    for (int i = 0; i < tl2.length(); i++) {
                        try {
                            org.json.JSONObject it = tl2.getJSONObject(i);
                            String st2 = it.optString("idleTaskStatus", "");
                            if (!"AWARD".equals(st2) && !"ACCEPTED".equals(st2)) continue;
                            String tid2 = it.optString("taskInstanceId", it.optString("taskId", ""));
                            if (tid2.length() == 0) continue;
                            // POND_AWARD_INDEX_FROM_TASK: 档位下标取自任务项 awardInfoDTOMap
                            //   (小黄鱼 2642-2657: 取第一个 status!="2" 的 key; 恒发 "1" 会被判"已领")
                            String idx2 = "1";
                            try {
                                org.json.JSONObject aw = it.optJSONObject("awardInfoDTOMap");
                                if (aw != null) {
                                    org.json.JSONArray ks = aw.names();
                                    if (ks != null) {
                                        for (int k = 0; k < ks.length(); k++) {
                                            org.json.JSONObject one = aw.optJSONObject(ks.optString(k));
                                            if (one == null) continue;
                                            if (!"2".equals(one.optString("status"))) {
                                                idx2 = ks.optString(k);
                                                break;
                                            }
                                        }
                                    }
                                }
                            } catch (Throwable ignored) { }
                            org.json.JSONObject ad = new org.json.JSONObject();
                            ad.put("activityId", actId2.length() > 0 ? actId2 : POND_FEED_ACTIVITY_ID);
                            ad.put("asac", asac);
                            ad.put("awardIndexList", idx2);
                            ad.put("fishAdCode", fish2);
                            ad.put("gps", gps2);
                            try {
                                ad.put("taskId", Long.valueOf(tid2));
                            } catch (Throwable ignored) {
                                ad.put("taskId", tid2);
                            }
                            String ar = ApiDirect.sendWaitDirect(cl, POND_FEED_AWARD_API, "1.0",
                                    ad.toString(), 12000L);
                            boolean ok2 = ar != null && ar.contains("SUCCESS");
                            if (ok2) {
                                awardOk++;
                                try {
                                    org.json.JSONObject jo3 = new org.json.JSONObject(ar);
                                    org.json.JSONObject dd3 = jo3.optJSONObject("data");
                                    if (dd3 != null) {
                                        org.json.JSONObject map2 = dd3.optJSONObject("awardInfoDTOMap");
                                        if (map2 != null) {
                                            org.json.JSONObject one2 = map2.optJSONObject("1");
                                            if (one2 != null) {
                                                org.json.JSONObject ex2 = one2.optJSONObject("extend");
                                                if (ex2 != null) {
                                                    gained2 += ex2.optInt("expNumber", ex2.optInt("feedNum", 0));
                                                }
                                            }
                                        }
                                    }
                                } catch (Throwable ignored) { }
                                sb.append("  收集能量 🌾 领饲料[").append(tid2).append("] 成功")
                                        .append(gained2 > 0 ? (" +" + gained2) : "").append('\n');
                            } else {
                                awardFail++;
                                sb.append("  收集能量 🌾 领饲料[").append(tid2).append("] 失败 ")
                                        .append(ar == null ? "(无响应)" : "").append('\n');
                            }
                            try { Thread.sleep(800L); } catch (Throwable ignored) { }
                        } catch (Throwable ignored) { }
                    }
                }
                sb.append("  [领饲料] 成功 ").append(awardOk).append(" 失败 ").append(awardFail)
                        .append(" 本次获得 ").append(gained2).append('\n');
                // FROZEN_POND: 领奖/投喂默认关闭(未试机验证); 赚饲料保持启用
                if (!pondClaimOn) {
                    sb.append("  [领饲料] 开关未开启(已固化: 只做鱼塘赚饲料)\n");
                }
                // POND_AWARD_FROM_FILE: 领到饲料后立刻投喂(小黄鱼 3068-3077: 领到就重投)
                if (awardOk > 0) {
                    try {
                        String hb = ApiDirect.sendViaXmcSync(cl, SRC_API_FOREST_HEAD, "1.0", null, 15000L);
                        org.json.JSONObject ho = null;
                        try { if (hb != null && hb.length() > 8) ho = new org.json.JSONObject(hb); }
                        catch (Throwable ignored) { }
                        String fid3 = "";
                        int rem3 = -1;
                        if (ho != null) {
                            org.json.JSONObject hd3 = ho.optJSONObject("data");
                            if (hd3 != null) {
                                String df3 = deepString(hd3, "feedId", 0);
                                if (df3 != null && df3.length() > 0) fid3 = df3;
                                String cf3 = deepString(hd3, "canFeedTime", 0);
                                if (cf3 != null && cf3.length() > 0) {
                                    try { rem3 = Integer.parseInt(cf3.trim()); } catch (Throwable ignored) { }
                                }
                            }
                        }
                        int fed3 = 0;
                        while (fid3.length() > 0 && rem3 >= 10 && fed3 < 20) {
                            org.json.JSONObject fb = new org.json.JSONObject();
                            fb.put("feedId", fid3);
                            String fr3 = ApiDirect.sendViaXmcSync(cl, SRC_API_ANIMAL_FEED, "1.0",
                                    fb.toString(), 15000L);
                            if (fr3 == null || !fr3.contains("SUCCESS")) {
                                sb.append("  收集能量 🌾 投喂[").append(fid3).append("] 第")
                                        .append(fed3 + 1).append("次失败\n");
                                break;
                            }
                            fed3++;
                            rem3 -= 10;
                            sb.append("  收集能量 🌾 投喂[").append(fid3).append("] 第")
                                    .append(fed3).append("次成功, 剩余约 ").append(rem3).append("g\n");
                            try { Thread.sleep(800L); } catch (Throwable ignored) { }
                        }
                        sb.append("  [领后投喂] ").append(fed3).append(" 次\n");
                    } catch (Throwable ignored) {
                    }
                }
            } catch (Throwable tAw) {
                sb.append("  [领饲料] 异常 ").append(tAw.getClass().getSimpleName()).append('\n');
            }
            sb.append("[结果] 本次获得饲料 ").append(feedGained)
                    .append(" 个(上限 ").append(feedLimit).append("), 调用成功 ").append(feedOk)
                    .append("(失败 ").append(feedFail)
                    .append("), 收能量成功 ").append(energyOk).append("(失败 ").append(energyFail)
                    .append("), 复核通过 ").append(verified).append('\n');
            // POND_VERDICT_TNUM: 收益以【服务端 tnum 累计】为准(复核用的是任务列表状态, 与饲料无关)
            if (feedGained > 0) {
                sb.append("[结论] 本轮鱼塘【已投喂】").append(feedGained)
                        .append("/").append(feedLimit)
                        .append(" 次(服务端 tnum 计量); 饲料到账需以剩余饲料变化为准\n");
            } else if (feedOk + energyOk == 0) {
                sb.append("[结论] 本轮鱼塘任务【未完成】(不计入收益)\n");
            } else if (verified == 0 && feedOk > 0) {
                sb.append("[结论] 接口返回成功但未获得饲料(tnum=0, 不计入收益)\n");
            } else {
                sb.append("[结论] 鱼塘任务完成 ").append(feedOk + energyOk).append(" 项(已复核)\n");
            }
        } catch (Throwable t) {
            sb.append("[鱼塘任务] 异常 ").append(t.getClass().getSimpleName()).append('\n');
        }
        return sb.toString();
    }

    private static boolean respSuccess(String body) {
        try {
            if (body == null) return false;
            String s2 = body;
            int i = s2.indexOf("SUCCESS");
            return i >= 0 && !s2.contains("FAIL_SYS");
        } catch (Throwable t) {
            return false;
        }
    }

    private static String brief(String body) {
        try {
            if (body == null) return "(无响应)";
            int i = body.indexOf("FAIL_SYS");
            if (i > 0) return body.substring(i, Math.min(body.length(), i + 60));
            return "(" + body.length() + "B)";
        } catch (Throwable t) {
            return "";
        }
    }

    private static int countBubbles(String body) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(body == null ? "{}" : body);
            org.json.JSONObject d = o.optJSONObject("data");
            org.json.JSONArray a = d == null ? null : d.optJSONArray("data");
            return a == null ? -1 : a.length();
        } catch (Throwable t) {
            return -1;
        }
    }

    public static String run(Context ctx) {
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        String fish = RhLocationContext.fishAdCode(), gps = RhLocationContext.gps();
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg != null) {
                if (cfg.pondFishAdCode != null && cfg.pondFishAdCode.length() > 0)
                    fish = cfg.pondFishAdCode;
                if (cfg.pondGps != null && cfg.pondGps.length() > 0)
                    gps = cfg.pondGps;
            }
        } catch (Throwable ignored) {
        }
        sb.append("🐟 鱼塘任务报告 ").append(now()).append('\n');
        sb.append("fishAdCode=").append(fish == null ? "(动态缺省)" : fish)
                .append(" gps=").append(gps == null ? "(动态缺省)" : gps).append('\n');

        /* ---------- 1. 任务列表 ---------- */
        String showBody = callAndWait(ctx,
                "mtop.taobao.idle.oliver.show", "2.0",
                showData(), "show", 6000);
        JSONObject showJson = parse(showBody);
        JSONArray tasks = null;
        int nAward = 0, nAcc = 0, nComp = 0;
        if (showJson != null) {
            try {
                tasks = showJson.getJSONObject("data").getJSONArray("taskList");
                for (int i = 0; i < tasks.length(); i++) {
                    String st = tasks.getJSONObject(i).optString("idleTaskStatus");
                    if ("AWARD".equals(st)) nAward++;
                    else if ("ACCEPTED".equals(st)) nAcc++;
                    else if ("COMPLETE".equals(st)) nComp++;
                }
            } catch (Throwable ignored) {
            }
        }
        if (tasks == null) {
            sb.append("[1] 任务列表拉取失败 ").append(briefRet(showBody)).append('\n');
            finish(ctx, sb, t0);
            return sb.toString();
        }
        sb.append("[1] 任务列表: ").append(tasks.length()).append(" 个 (AWARD=").append(nAward)
                .append(" ACCEPTED=").append(nAcc).append(" COMPLETE=").append(nComp).append(")\n");

        /* ---------- 1.5 ACCEPTED 任务触发推进（v1.2.3：10-21 实测破防） ----------
         * cube.task.trigger {activityId, idempotentKey(当前毫秒), taskInstanceId} 让任务
         * 直接记账推进：一次触发即翻 AWARD（单次型），多次型需触发到 needTimes 满。
         * 广告类(showAds/adEventPush)在触发前先 play.ad.event.push 自报看完，
         * 与服务端广告会话双保险（无会话时 push 无响应也不阻断）。
         * 10-21 实测：21 任务 19 个 COMPLETE，累计 +380g 饲料。 */
        if (nAcc > 0) sb.append("[1.5] 触发推进 ").append(nAcc).append(" 个:\n");
        int trigOk = 0, trigFail = 0;
        for (int i = 0; i < tasks.length(); i++) {
            try {
                JSONObject t = tasks.getJSONObject(i);
                if (!"ACCEPTED".equals(t.optString("idleTaskStatus"))) continue;
                String tid = t.optString("taskInstanceId");
                if (tid.isEmpty()) continue;
                String title = "";
                String action = "";
                try {
                    JSONObject m = t.getJSONObject("materialDTO");
                    title = m.optString("title", "");
                    action = m.optString("action", "");
                } catch (Throwable ignored) {
                }
                // 广告类先自报播放完成（adEventPush 内嵌 JSON）
                if (action.contains("showAds")) {
                    String ev = FishTaskAuto.extractAdEventPush(action);
                    if (ev != null) {
                        try {
                            callAndWait(ctx, "mtop.taobao.idle.play.ad.event.push", "1.0",
                                    ev, "push", 4000);
                        } catch (Throwable ignored) {
                        }
                        sb.append("  ▸ ").append(title).append(" 广告自报完成\n");
                    }
                }
                // 触发到 AWARD（多次型最多 4 轮，服务端幂等）
                boolean reached = false;
                String lastRet = null;
                for (int k = 0; k < 4; k++) {
                    JSONObject data = new JSONObject();
                    data.put("activityId", "104042");
                    data.put("idempotentKey", System.currentTimeMillis());
                    data.put("taskInstanceId", tid);
                    String body = callAndWait(ctx,
                            "mtop.taobao.idle.cube.task.trigger", "1.0",
                            data.toString(), "trigger", 5000);
                    JSONObject rj = parse(body);
                    lastRet = rj != null && hasSuccess(rj) ? "SUCCESS" : briefRet(body);
                    if (rj == null || !hasSuccess(rj)) break;
                    JSONObject dto = rj.optJSONObject("data");
                    if (dto != null) {
                        JSONObject it = dto.optJSONObject("idleTaskDTO");
                        if (it != null) {
                            // AWARD 直接完成；或次数已满（times>=needTimes/maxTimes，服务端记账已达上限）
                            if ("AWARD".equals(it.optString("idleTaskStatus"))) {
                                reached = true;
                                break;
                            }
                            JSONObject pd = it.optJSONObject("progressDTO");
                            if (pd != null) {
                                int times = optInt(pd.optString("times"), -1);
                                int need = optInt(pd.optString("needTimes"), -1);
                                int mx = optInt(pd.optString("maxTimes"), -1);
                                if ((need >= 0 && times >= need) || (mx >= 0 && times >= mx)) {
                                    reached = true;
                                    break;
                                }
                            }
                        }
                    }
                    Thread.sleep(1500);
                }
                if (reached) {
                    trigOk++;
                    sb.append("  ✓ ").append(tid).append(' ').append(title).append(" → AWARD\n");
                } else {
                    trigFail++;
                    sb.append("  ✗ ").append(tid).append(' ').append(title)
                            .append(' ').append(lastRet == null ? "无响应" : lastRet).append('\n');
                }
                Thread.sleep(1200); // 防频控
            } catch (Throwable t) {
                trigFail++;
                sb.append("  ! 触发异常: ").append(t).append('\n');
            }
        }
        if (nAcc > 0) sb.append("  小计: 成功").append(trigOk).append(" 失败").append(trigFail).append('\n');

        /* ---------- 2. AWARD 任务逐个领奖（v1.2.3：必须带 asac；多次档位一次全领） ---------- */
        int gain = 0, okCnt = 0, failCnt = 0;
        // 重新拉列表拿触发后的最新状态（触发后服务端异步记账有延迟，等 2s）
        if (trigOk > 0) {
            try {
                Thread.sleep(2000);
            } catch (Throwable ignored) {
            }
            showBody = callAndWait(ctx, "mtop.taobao.idle.oliver.show", "2.0",
                    showData(), "show", 6000);
            JSONObject sj = parse(showBody);
            if (sj != null) {
                try {
                    tasks = sj.getJSONObject("data").getJSONArray("taskList");
                } catch (Throwable ignored) {
                }
            }
        }
        nAward = 0;
        try {
            for (int i = 0; i < tasks.length(); i++) {
                if ("AWARD".equals(tasks.getJSONObject(i).optString("idleTaskStatus"))) nAward++;
            }
        } catch (Throwable ignored) {
        }
        if (nAward > 0) sb.append("[2] 领奖 ").append(nAward).append(" 个:\n");
        for (int i = 0; i < tasks.length(); i++) {
            try {
                JSONObject t = tasks.getJSONObject(i);
                if (!"AWARD".equals(t.optString("idleTaskStatus"))) continue;
                String tid = t.optString("taskInstanceId");
                String title = "";
                try {
                    title = t.getJSONObject("materialDTO").optString("title");
                } catch (Throwable ignored) {
                }
                // 档位列表：awardInfoDTOMap 的 key 全部（1..N），已领(status=2)的剔除
                StringBuilder idx = new StringBuilder();
                try {
                    JSONObject am = t.getJSONObject("awardInfoDTOMap");
                    java.util.Iterator<String> it = am.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        if (!"2".equals(am.getJSONObject(k).optString("status"))) {
                            if (idx.length() > 0) idx.append(',');
                            idx.append(k);
                        }
                    }
                } catch (Throwable ignored) {
                }
                if (idx.length() == 0) continue; // 全部已领
                long tidNum = 0;
                try {
                    tidNum = Long.parseLong(tid);
                } catch (Throwable ignored) {
                }
                JSONObject data = new JSONObject();
                data.put("activityId", "104042");
                data.put("awardIndexList", idx.toString());
                String asac = RhLocationContext.asac();
                if (asac != null) data.put("asac", asac); // 10-21 实测：缺 asac 必 FAIL
                if (fish != null) data.put("fishAdCode", fish);
                if (gps != null) data.put("gps", gps);
                if (tidNum > 0) data.put("taskId", tidNum);
                else data.put("taskId", tid);
                String body = callAndWait(ctx,
                        "mtop.taobao.idle.joy.community.activity.task.award", "1.0",
                        data.toString(), "award", 6000);
                JSONObject rj = parse(body);
                boolean ok = rj != null && hasSuccess(rj);
                int pts = 0;
                if (ok) {
                    // 汇总本次领到的档位积分
                    try {
                        JSONObject dto = rj.getJSONObject("data").getJSONObject("idleJoyTaskDTO");
                        JSONObject am = dto.getJSONObject("awardInfoDTOMap");
                        java.util.Iterator<String> it = am.keys();
                        while (it.hasNext()) {
                            JSONObject slot = am.getJSONObject(it.next());
                            if ("2".equals(slot.optString("status"))) {
                                try {
                                    pts += Integer.parseInt(slot.getJSONObject("extend")
                                            .optString("pointNum", "0"));
                                } catch (Throwable ignored) {
                                }
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (ok) {
                    okCnt++;
                    gain += pts;
                    sb.append("  ✓ ").append(tid).append(' ').append(title)
                            .append(" +").append(pts).append("g\n");
                } else {
                    failCnt++;
                    sb.append("  ✗ ").append(tid).append(' ').append(title)
                            .append(' ').append(briefRet(body)).append('\n');
                }
                Thread.sleep(1200); // 防频控
            } catch (Throwable t) {
                failCnt++;
                sb.append("  ! 领奖异常: ").append(t).append('\n');
            }
        }
        if (nAward > 0) sb.append("  小计: 成功").append(okCnt).append(" 失败")
                .append(failCnt).append(" 共+").append(gain).append("g\n");

        /* ---------- 3. 能量/签到气泡（v1.2.3：list 失败自动重试，抗服务端瞬时 SERVER_ERROR） ---------- */
        String listBody = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            listBody = callAndWait(ctx,
                    "mtop.taobao.idle.forest.energy.list", "1.0",
                    "{\"fishAdCode\":\"" + fish + "\",\"gps\":\"" + gps
                            + "\",\"pageNum\":1,\"pageSize\":30,\"startId\":\"\"}",
                    "list", 6000);
            JSONObject lj0 = parse(listBody);
            if (lj0 != null && hasSuccess(lj0)) break; // 成功即止
            if (attempt < 2) {
                sb.append("[3] energy.list 第 ").append(attempt + 1).append(" 次失败，3s 后重试\n");
                try {
                    Thread.sleep(3000);
                } catch (Throwable ignored) {
                }
            }
        }
        JSONObject lj = parse(listBody);
        int bubOk = 0, bubFail = 0;
        JSONArray bubbles = null;
        if (lj != null && hasSuccess(lj)) {
            try {
                bubbles = lj.getJSONObject("data").optJSONArray("data");
            } catch (Throwable ignored) {
            }
        }
        if (bubbles != null && bubbles.length() > 0) {
            sb.append("[3] 能量气泡 ").append(bubbles.length()).append(" 个:\n");
            for (int i = 0; i < bubbles.length(); i++) {
                try {
                    JSONObject b = bubbles.getJSONObject(i);
                    String bid = b.optString("bubbleId", b.optString("id", ""));
                    String scene = b.optString("secondScene", "qiandaonengliang-xy");
                    if (bid.length() == 0) continue;
                    JSONObject data = new JSONObject();
                    data.put("bubbleId", bid);
                    data.put("fishAdCode", fish);
                    data.put("from", "wode");
                    data.put("gps", gps);
                    data.put("secondScene", scene);
                    String body = callAndWait(ctx,
                            "mtop.taobao.idle.forest.energy.issue", "3.0",
                            data.toString(), "issue", 6000);
                    JSONObject rj = parse(body);
                    boolean ok = rj != null && hasSuccess(rj);
                    if (ok) bubOk++;
                    else bubFail++;
                    sb.append("  ").append(ok ? "✓" : "✗").append(' ').append(bid)
                            .append(ok ? "" : " " + briefRet(body)).append('\n');
                    Thread.sleep(1000);
                } catch (Throwable t) {
                    bubFail++;
                }
            }
        } else {
            sb.append("[3] 能量气泡: 无可领 (").append(briefRet(listBody)).append(")\n");
        }

        /* ---------- 3.5 投喂（v1.2.0：开关 pondFeedOn；模板驱动，手动投喂一次即学会） ---------- */
        try {
            ConfigManager fcfg = ConfigManager.load();
            if (fcfg != null && fcfg.pondFeedOn) {
                RhExchange.doPondFeed(sb);
            }
        } catch (Throwable t) {
            sb.append("[3.5] 投喂异常 ").append(t).append('\n');
        }

        /* ---------- 4. 复核（含触发后新增 AWARD 的补领一轮） ---------- */
        String show2 = callAndWait(ctx,
                "mtop.taobao.idle.oliver.show", "2.0",
                showData(), "show", 6000);
        JSONObject sj2 = parse(show2);
        int nAward2 = -1;
        if (sj2 != null && hasSuccess(sj2)) {
            try {
                JSONArray tl2 = sj2.getJSONObject("data").getJSONArray("taskList");
                nAward2 = 0;
                for (int i = 0; i < tl2.length(); i++) {
                    if ("AWARD".equals(tl2.getJSONObject(i).optString("idleTaskStatus")))
                        nAward2++;
                }
                // 补领：触发后服务端异步翻 AWARD 的可能在 [2] 之后才出现
                if (nAward2 > 0) {
                    for (int i = 0; i < tl2.length(); i++) {
                        JSONObject t = tl2.getJSONObject(i);
                        if (!"AWARD".equals(t.optString("idleTaskStatus"))) continue;
                        String tid = t.optString("taskInstanceId");
                        StringBuilder idx = new StringBuilder();
                        try {
                            JSONObject am = t.getJSONObject("awardInfoDTOMap");
                            java.util.Iterator<String> it = am.keys();
                            while (it.hasNext()) {
                                String k = it.next();
                                if (!"2".equals(am.getJSONObject(k).optString("status"))) {
                                    if (idx.length() > 0) idx.append(',');
                                    idx.append(k);
                                }
                            }
                        } catch (Throwable ignored) {
                        }
                        if (idx.length() == 0) continue;
                        JSONObject data = new JSONObject();
                        data.put("activityId", "104042");
                        data.put("awardIndexList", idx.toString());
                        String asac = RhLocationContext.asac();
                        if (asac != null) data.put("asac", asac);
                        if (fish != null) data.put("fishAdCode", fish);
                        if (gps != null) data.put("gps", gps);
                        long tidNum = 0;
                        try { tidNum = Long.parseLong(tid); } catch (Throwable ignored) {}
                        data.put("taskId", tidNum > 0 ? tidNum : tid);
                        String body = callAndWait(ctx,
                                "mtop.taobao.idle.joy.community.activity.task.award", "1.0",
                                data.toString(), "award", 6000);
                        JSONObject rj = parse(body);
                        String title = "";
                        try {
                            title = t.getJSONObject("materialDTO").optString("title");
                        } catch (Throwable ignored) {
                        }
                        if (rj != null && hasSuccess(rj)) {
                            sb.append("  [补领] ✓ ").append(title).append('\n');
                        }
                        Thread.sleep(1200);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        sb.append("[4] 复核: 剩余待领 AWARD=").append(nAward2 < 0 ? "查询失败" : String.valueOf(nAward2)).append('\n');
        finish(ctx, sb, t0);
        return sb.toString();
    }

    private static String showData() {
        return "{\"activityId\":\"104042\",\"extend\":{}," + RhLocationContext.jsonPair()
                + "\"needBenefits\":true,\"needDetails\":true,\"needHadWin\":true,"
                + "\"showEmptyInventory\":false,\"withInventoryDetail\":false}";
    }

    private static String now() {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.CHINA).format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void finish(Context ctx, StringBuilder sb, long t0) {
        sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000).append("s\n");
        try {
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), "rh_tasks_pond.txt");
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(sb.toString());
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[pond] write report fail: " + t);
        }
        RhFileLog.write(sb.toString());
    }

    /** 进程内直调一个 mtop 接口并等待响应落盘（复用全局 MtopFinishEvent hook 的 rh_resp_<尾段>.json） */
    static String callAndWait(Context ctx, String api, String version,
                              String data, String tailKey, long maxWaitMs) {
        try {
            String tail = tailKey;
            int dot = api.lastIndexOf('.');
            if (dot >= 0) tail = api.substring(dot + 1);
            // v1.3.14 关键修复: 模块按【完整 api 名】落盘, 这里必须优先用完整名,
            //   否则永远读不到自己的响应 -> 鱼塘赚饲料/会员任务/大转盘/菜鸟 全都"无响应"
            // DIRECT_FILE_READ: 先读【直调自己的响应文件】, 再退官方捕获
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), "rh_direct_" + api + ".json");
            if (!f.exists()) {
                f = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + api + ".json");
            }
            if (!f.exists()) {
                f = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json");
            }
            // 不再预删响应文件(会删掉官方抓到的真实响应); 改用 mtime 判定本次响应
            long t0 = System.currentTimeMillis();
            long oldMtime = f.exists() ? f.lastModified() : 0L;
            boolean sent = ApiDirect.send(ctx.getClassLoader(), api, version, data);
            if (!sent) return null;
            long deadline = System.currentTimeMillis() + maxWaitMs;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(250);
                if (f.exists() && f.lastModified() > Math.max(oldMtime, t0 - 1)) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    int n = in.read(b);
                    in.close();
                    if (n > 8) return new String(b, 0, n, "UTF-8");
                }
            }
            return null;
        } catch (Throwable t) {
            RhFileLog.write("[pond] callAndWait " + api + " err: " + t);
            return null;
        }
    }

    private static int optInt(String s, int def) {
        try {
            if (s == null) return def;
            s = s.trim();
            if (s.length() == 0) return def;
            return Integer.parseInt(s);
        } catch (Throwable t) {
            return def;
        }
    }

    private static JSONObject parse(String body) {
        if (body == null || body.length() == 0) return null;
        try {
            return new JSONObject(body);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasSuccess(JSONObject j) {
        try {
            JSONArray ret = j.getJSONArray("ret");
            for (int i = 0; i < ret.length(); i++) {
                if (ret.getString(i).contains("SUCCESS")) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String briefRet(String body) {
        JSONObject j = parse(body);
        if (j == null) return body == null ? "无响应" : "响应异常";
        try {
            return j.getJSONArray("ret").getString(0);
        } catch (Throwable t) {
            return "ret解析失败";
        }
    }
}
