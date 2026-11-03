package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * v1.3.9 【小黄鱼 v1.2.7 源码移植】场景任务引擎
 *
 * 来源: cases/idlefish/deliver/sources/com/xiaohuangyu/idlefish/hook/CoinTaskEngine.java
 *       (jadx 反编译, 0 错误) —— 移植其【接口名 / 版本 / 场景参数 / 兜底顺序】。
 *
 * 覆盖用户要求的功能:
 *   · 现金签到      mtop.idle.play.signin.cash.main / .open / .withdraw,  sceneId=7066
 *   · 闲鱼币1分兑    mtop.taobao.idle.task.queryolivertasklist(sceneId=496)
 *                   mtop.taobao.idle.point.pointbank.shoppingmall
 *   · 闲鱼游戏配置    mtop.taobao.idle.mini.game.task.channel.query
 *                   mtop.taobao.idle.gamecenter.degrade.list
 *   · 神奇鱼塘配置    mtop.taobao.pentaprism.scene.query / .trigger / .award
 *                   mtop.taobao.idle.forest.* (energy/animal/feed/head)
 *   · 闲鱼币任务      mtop.taobao.idle.task.queryolivertasklist / uploadolivertasktrigger
 *                   mtop.taobao.idle.oliver.show(activityId=102178/104042)
 *   · 会员任务        同上 oliver.show + activityId=102178
 *
 * 直调通道: 复用本模块 ApiDirect(协议栈) + RhProtoBook(账本模板) + RhApiLearner(参数学习)
 */
public final class RhXhyScenes {

    /* ============ 场景 ID(对方源码取值) ============ */
    public static final String SCENE_ID_COIN = "496";        // 闲鱼币
    public static final String SCENE_ID_CASH = "7066";       // 现金签到
    public static final String ACTIVITY_ID_MEMBER = "102178"; // 闲鱼会员
    public static final String ACTIVITY_ID_FEED = "104042";   // 鱼塘/feed
    public static final String PROP_BIZ_CODE = "coinMap";    // 道具业务码

    /* ============ 接口常量(对方源码取值) ============ */
    // 任务
    public static final String API_QUERY = "mtop.taobao.idle.task.queryolivertasklist";
    public static final String API_TRIGGER = "mtop.taobao.idle.task.uploadolivertasktrigger";
    public static final String API_UPLOAD_OLIVER = "mtop.taobao.idle.task.uploadOliverTaskTrigger";
    public static final String API_BENEFIT = "mtop.taobao.idle.task.getolivertaskbenefit";
    public static final String API_OLIVER_SHOW = "mtop.taobao.idle.oliver.show";
    public static final String API_NEXTFRESH = "mtop.taobao.idle.task.nextfresh";
    // 现金签到
    public static final String API_CASH_MAIN = "mtop.idle.play.signin.cash.main";
    public static final String API_CASH_OPEN = "mtop.idle.play.signin.cash.open";
    public static final String API_CASH_WITHDRAW = "mtop.idle.play.signin.cash.withdraw";
    public static final String API_CHALLENGE_SIGN_INFO = "mtop.idle.challenge.idleCoinSign.info";
    public static final String API_CHALLENGE_SIGN_DO = "mtop.idle.challenge.idleCoinSign.sign";
    // 游戏
    public static final String API_GAME_CHANNEL_QUERY = "mtop.taobao.idle.mini.game.task.channel.query";
    public static final String API_GAME_CENTER = "mtop.taobao.idle.gamecenter.degrade.list";
    public static final String API_PLAY_SIGN_HOME = "mtop.taobao.idle.play.sign.in.home";
    public static final String API_PLAY_SIGN = "mtop.taobao.idle.play.sign.in";
    // 鱼塘 / pentaprism 场景
    public static final String API_POND_QUERY = "mtop.taobao.pentaprism.scene.query";
    public static final String API_POND_TRIGGER = "mtop.taobao.pentaprism.scene.trigger";
    public static final String API_POND_AWARD = "mtop.taobao.pentaprism.scene.award";
    public static final String API_FOREST_FEED_TASK_EXTRA = "mtop.taobao.idle.forest.feed.task.extra";
    public static final String API_FOREST_HEAD_EXTRA = "mtop.taobao.idle.forest.head.extra";
    public static final String API_FOREST_ENERGY_LIST = "mtop.taobao.idle.forest.energy.list";
    public static final String API_FOREST_ENERGY_ISSUE = "mtop.taobao.idle.forest.energy.issue";
    public static final String API_FOREST_ANIMAL_LIST = "mtop.taobao.idle.forest.animal.list";
    public static final String API_FOREST_ANIMAL_FEED = "mtop.taobao.idle.forest.animal.feed";
    // 其它
    public static final String API_PROP_LIST = "mtop.taobao.idle.play.prop.list";
    public static final String API_PROP_USE = "mtop.taobao.idle.play.prop.use";
    public static final String API_TASK_AWARD = "mtop.taobao.idle.joy.community.activity.task.award";
    public static final String API_CUBE_TRIGGER = "mtop.taobao.idle.cube.task.trigger";
    public static final String API_CYCLE_INFO = "mtop.idle.interact.cycle.challenge.info";
    public static final String API_COIN_INFO = "mtop.taobao.idle.coin.activity.user.info";
    public static final String API_SIGN_CARD = "mtop.taobao.idle.point.signin.sendcard";
    public static final String API_ONE_CENT = "mtop.taobao.idle.item.buy.feeds";
    public static final String API_SECOND_TRIGGER = "mtop.taobao.idle.second.task.trigger";
    public static final String API_EXCHANGE_LIST = "mtop.idle.delivery.data.query";
    public static final String API_PLAY_AD_QUERY = "mtop.taobao.idle.play.ad.query";
    public static final String API_PLAY_AD_EVENT_QUERY = "mtop.taobao.idle.play.ad.event.query";

    /** 签到三级兜底(对方源码 SIGN_ACTION_TRY) */
    public static final String[][] SIGN_ACTION_TRY = {
            {API_PLAY_SIGN, "1.0"},
            {API_CHALLENGE_SIGN_DO, "1.0"},
            {"mtop.taobao.idle.coin.signin", "1.0"} };

    private RhXhyScenes() { }

    /* ============ 场景定义 ============ */

    /** 一个场景: 名字 + 任务列表接口 + 参数 + 版本 */
    public static final class Scene {
        public final String name;
        public final String api;
        public final String version;
        public final Map<String, Object> params = new LinkedHashMap<>();

        Scene(String name, String api, String version) {
            this.name = name;
            this.api = api;
            this.version = version;
        }

        Scene put(String k, Object v) {
            params.put(k, v);
            return this;
        }
    }

    /** 构造四个场景(与对方源码第 920-944 行一致) */
    public static Scene[] scenes() {
        return new Scene[]{
                new Scene("闲鱼币", API_QUERY, "1.0")
                        .put("sceneId", SCENE_ID_COIN),
                new Scene("闲鱼游戏", API_GAME_CHANNEL_QUERY, "1.0"),
                new Scene("现金签到", API_POND_QUERY, "1.0")
                        .put("sceneId", SCENE_ID_CASH),
                new Scene("闲鱼会员", API_OLIVER_SHOW, "2.0")
                        .put("activityId", ACTIVITY_ID_MEMBER)
                        .put("needBenefits", Boolean.TRUE)
                        .put("needHadWin", Boolean.FALSE)
                        .put("showEmptyInventory", Boolean.FALSE)
                        .put("withInventoryDetail", Boolean.FALSE),
                new Scene("鱼塘任务", API_OLIVER_SHOW, "2.0")
                        .put("activityId", ACTIVITY_ID_FEED)
                        .put("needBenefits", Boolean.TRUE)
                        .put("needHadWin", Boolean.FALSE)
                        .put("showEmptyInventory", Boolean.FALSE)
                        .put("withInventoryDetail", Boolean.FALSE),
        };
    }


    /**
     * 执行一个场景的全部任务: 查询 -> 解析可领项 -> 触发 -> 取奖励数量
     * @return 报告行(可直接写进任务报告)
     */
    public static String runSceneTasks(Context ctx, Scene scene) {
        StringBuilder sb = new StringBuilder();
        try {
            if (ctx == null || scene == null) return "场景为空";
            String raw = queryScene(ctx, scene);
            if (raw == null || raw.length() < 10) {
                sb.append(scene.name).append(" -> 无响应(").append(scene.api).append(")");
                return sb.toString();
            }
            org.json.JSONObject o = new org.json.JSONObject(raw);
            org.json.JSONObject d = o.optJSONObject("data");
            if (d == null) d = o;
            long pointBalance = d.optLong("pointBalance", 0);
            org.json.JSONObject ado = d.optJSONObject("activityDO");
            if (ado != null) {
                pointBalance = ado.optLong("pointBalance", pointBalance);
            }
            org.json.JSONArray list = d.optJSONArray("taskList");
            if (list == null) list = extractTaskList(o);
            int total = 0, can = 0, done = 0, fail = 0;
            long coin = 0;
            if (list != null) {
                total = list.length();
                for (int i = 0; i < list.length(); i++) {
                    org.json.JSONObject it = list.optJSONObject(i);
                    if (it == null) continue;
                    // 任务名: materialDTO.title
                    org.json.JSONObject md = it.optJSONObject("materialDTO");
                    String name = md == null ? "" : md.optString("title", "");
                    if (name.length() == 0) name = md == null ? "" : md.optString("desc", "");
                    if (name.length() == 0) continue;
                    String status = it.optString("idleTaskStatus", "");
                    // 奖励代币数: extend.pointNum
                    org.json.JSONObject ext = it.optJSONObject("extend");
                    long pointNum = ext == null ? 0 : ext.optLong("pointNum", 0);
                    if ("COMPLETE".equals(status)) {
                        can++;
                        // v1.3.11 快路径: 闲鱼币任务条目自带 deliveryId/groupId/sceneId
                        //   真实触发参数(实机抓包): {deliveryId, groupId, idleTaskStatus, sceneId}
                        String dv0 = it.optString("deliveryId", "");
                        String gp0 = it.optString("groupId", "");
                        if (dv0.length() > 0 && gp0.length() > 0) {
                            org.json.JSONObject ex0 = new org.json.JSONObject();
                            ex0.put("deliveryId", dv0);
                            ex0.put("groupId", gp0);
                            String sv0 = it.optString("sceneId", "");
                            if (sv0.length() > 0) ex0.put("sceneId", sv0);
                            String stv = it.optString("idleTaskStatusValue", "");
                            if (stv.length() == 0) stv = "2";
                            ex0.put("idleTaskStatus", stv);
                            String tr0 = trigger(ctx, API_TRIGGER, "1.0", ex0);
                            boolean ok0 = tr0 != null && tr0.contains("SUCCESS");
                            if (ok0) { done++; coin += pointNum; } else { fail++; }
                            sb.append("[领取] ").append(name).append(" -> ")
                                    .append(ok0 ? "SUCCESS" : "FAIL")
                                    .append(pointNum > 0 ? ("  +" + pointNum) : "").append('\n');
                            continue;
                        }
                        // v1.3.11 快路径2: 会员/鱼塘(oliver.show)结构
                        //   实机抓包: {activityId, idempotentKey, taskInstanceId}
                        String tIns2 = it.optString("taskInstanceId", "");
                        if (dv0.length() == 0 && tIns2.length() > 0) {
                            org.json.JSONObject ex2 = new org.json.JSONObject();
                            String ad2 = ado == null ? "" : ado.optString("activityId", "");
                            if (ad2.length() > 0) ex2.put("activityId", ad2);
                            ex2.put("idempotentKey", System.currentTimeMillis());
                            ex2.put("taskInstanceId", tIns2);
                            // v1.3.11 会员/鱼塘(oliver.show)的领取接口是 cube.task.trigger(实机抓包确认)
                            String tr2 = trigger(ctx, API_CUBE_TRIGGER, "1.0", ex2);
                            boolean ok2 = tr2 != null && tr2.contains("SUCCESS");
                            if (ok2) { done++; coin += pointNum; } else { fail++; }
                            sb.append("[领取] ").append(name).append(" -> ")
                                    .append(ok2 ? "SUCCESS" : "FAIL")
                                    .append(pointNum > 0 ? ("  +" + pointNum) : "").append('\n');
                            continue;
                        }
                        // v1.3.10 真实领取链:
                        //   ① 先 getolivertaskbenefit 拿 deliveryId/groupId/implId/extra
                        //   ② 再 uploadolivertasktrigger, 参数用上面这些
                        org.json.JSONObject q = new org.json.JSONObject();
                        String tIns = it.optString("taskInstanceId", "");
                        String openId = it.optString("openId", "");
                        if (tIns.length() > 0) q.put("taskInstanceId", tIns);
                        if (openId.length() > 0) q.put("openId", openId);
                        String bid = "";
                        org.json.JSONObject aim = it.optJSONObject("awardInfoDTOMap");
                        if (aim != null && aim.length() > 0) {
                            java.util.Iterator<String> it2 = aim.keys();
                            if (it2.hasNext()) {
                                String k = it2.next();
                                org.json.JSONObject a = aim.optJSONObject(k);
                                if (a != null) {
                                    bid = a.optString("benefitId", a.optString("deliveryId", ""));
                                    if (pointNum <= 0) pointNum = a.optLong("amount", a.optLong("pointNum", 0));
                                }
                            }
                        }
                        if (bid.length() == 0) {
                            org.json.JSONArray bds = d.optJSONArray("benefitDOs");
                            if (bds != null && bds.length() > 0) {
                                org.json.JSONObject b0 = bds.optJSONObject(0);
                                if (b0 != null) bid = b0.optString("benefitCode", b0.optString("idleOliverBenefitCode", ""));
                            }
                        }
                        if (bid.length() > 0) q.put("benefitId", bid);
                        String ben = trigger(ctx, API_BENEFIT, "1.0", q);
                        // 从 benefit 响应里抽真实领取参数
                        org.json.JSONObject extra = new org.json.JSONObject();
                        String deliveryId = "", groupId = "", implId = "";
                        String oliverActivityId = "", oliverType = "", oliverBenefitCode = "";
                        try {
                            org.json.JSONObject bo = new org.json.JSONObject(ben == null ? "{}" : ben);
                            org.json.JSONObject bd = bo.optJSONObject("data");
                            org.json.JSONObject td = bd == null ? null : bd.optJSONObject("taskDTO");
                            if (td != null) {
                                deliveryId = td.optString("deliveryId", "");
                                groupId = td.optString("groupId", "");
                                implId = td.optString("implId", "");
                                org.json.JSONObject md2 = td.optJSONObject("materialDTO");
                                if (md2 != null) {
                                    org.json.JSONObject ex = md2.optJSONObject("extra");
                                    if (ex != null) {
                                        oliverActivityId = ex.optString("oliverActivityId", "");
                                        oliverType = ex.optString("oliverType", "");
                                        oliverBenefitCode = ex.optString("oliverBenefitCode", "");
                                    }
                                }
                            }
                        } catch (Throwable ignored) { }
                        if (deliveryId.length() > 0) extra.put("deliveryId", deliveryId);
                        if (groupId.length() > 0) extra.put("groupId", groupId);
                        if (implId.length() > 0) extra.put("implId", implId);
                        if (oliverActivityId.length() > 0) extra.put("oliverActivityId", oliverActivityId);
                        if (oliverType.length() > 0) extra.put("oliverType", oliverType);
                        if (oliverBenefitCode.length() > 0) extra.put("oliverBenefitCode", oliverBenefitCode);
                        if (bid.length() > 0) {
                            extra.put("benefitId", bid);
                            extra.put("benefitCode", bid);
                        }
                        String ad = ado == null ? "" : ado.optString("activityId", "");
                        if (ad.length() > 0) extra.put("activityId", ad);
                        if (tIns.length() > 0) extra.put("taskInstanceId", tIns);
                        String tr = trigger(ctx, API_TRIGGER, "1.0", extra);
                        boolean ok = tr != null && tr.contains("SUCCESS");
                        if (ok) {
                            done++;
                            coin += pointNum;
                        } else {
                            fail++;
                            String why = tr == null ? "null" : tr;
                            try {
                                org.json.JSONObject to = new org.json.JSONObject(tr);
                                why = String.valueOf(to.opt("ret"));
                            } catch (Throwable ignored) { }
                            if (why.length() > 60) why = why.substring(0, 60);
                            sb.append("      触发失败: ").append(why).append('\n');
                        }
                        sb.append("[领取] ").append(name).append(" -> ")
                                .append(ok ? "SUCCESS" : "FAIL")
                                .append(pointNum > 0 ? ("  +" + pointNum) : "").append('\n');
                    } else {
                        sb.append("[任务] ").append(name).append(" -> ").append(status)
                                .append("（需在 App 内完成）").append('\n');
                    }
                }
            }
            sb.append(scene.name).append(" -> 共").append(total).append("个, 可领").append(can)
                    .append(", 领取成功").append(done).append(", 失败").append(fail)
                    .append(coin > 0 ? (", 代币+" + coin) : "")
                    .append(pointBalance > 0 ? (", 当前代币余额 " + pointBalance) : "")
                    .append('\n');
        } catch (Throwable t) {
            sb.append("异常 ").append(t.getClass().getSimpleName());
        }
        return sb.toString();
    }

    /** 取当前代币余额(抢购页面按钮后显示用) */
    public static long pointBalance(Context ctx) {
        try {
            for (RhXhyScenes.Scene sc : scenes()) {
                String raw = queryScene(ctx, sc);
                if (raw == null || raw.length() < 10) continue;
                org.json.JSONObject o = new org.json.JSONObject(raw);
                org.json.JSONObject d = o.optJSONObject("data");
                if (d == null) continue;
                long v = d.optLong("pointBalance", 0);
                if (v > 0) return v;
                org.json.JSONObject ado = d.optJSONObject("activityDO");
                if (ado != null) {
                    v = ado.optLong("pointBalance", 0);
                    if (v > 0) return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 从响应里挖出任务数组(多种结构都试) */
    private static org.json.JSONArray extractTaskList(org.json.JSONObject o) {
        try {
            org.json.JSONArray a = o.optJSONArray("items");
            if (a != null && a.length() > 0) return a;
            org.json.JSONObject d = o.optJSONObject("data");
            if (d != null) {
                String[] keys = {"taskList", "items", "list", "data", "records", "awardList"};
                for (String k : keys) {
                    org.json.JSONArray x = d.optJSONArray(k);
                    if (x != null && x.length() > 0) return x;
                }
            }
            org.json.JSONArray t = o.optJSONArray("taskList");
            return t;
        } catch (Throwable e) {
            return null;
        }
    }

    private static String firstNonEmpty(org.json.JSONObject o, String... keys) {
        for (String k : keys) {
            try {
                String v = o.optString(k, "");
                if (v != null && v.length() > 0) return v;
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    /** 从奖励响应里解析金额 */
    private static long parseAmount(String body) {
        try {
            if (body == null || body.length() < 8) return 0;
            org.json.JSONObject o = new org.json.JSONObject(body);
            String[] keys = {"amount", "coin", "coinAmount", "rewardAmount", "value", "num"};
            for (String k : keys) {
                long v = o.optLong(k, 0);
                if (v > 0) return v;
            }
            org.json.JSONArray a = o.optJSONArray("items");
            if (a != null && a.length() > 0) {
                long sum = 0;
                for (int i = 0; i < a.length(); i++) {
                    org.json.JSONObject it = a.optJSONObject(i);
                    if (it == null) continue;
                    for (String k : keys) {
                        long v = it.optLong(k, 0);
                        if (v > 0) { sum += v; break; }
                    }
                }
                return sum;
            }
            org.json.JSONObject d = o.optJSONObject("data");
            if (d != null) {
                for (String k : keys) {
                    long v = d.optLong(k, 0);
                    if (v > 0) return v;
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
    }

    /** 1分兑: 拉取可兑商品(对方用 pointbank.shoppingmall / item.buy.feeds) */
    public static String oneCentQuery() {
        return API_ONE_CENT;
    }

    /** 现金签到三步: main -> open -> withdraw */
    public static String[][] cashSignChain() {
        return new String[][]{
                {API_CASH_MAIN, "1.0"}, {API_CASH_OPEN, "1.0"}, {API_CASH_WITHDRAW, "1.0"} };
    }

    /** 神奇鱼塘能量: list -> issue(v3.0) */
    public static String[][] forestEnergyChain() {
        return new String[][]{
                {API_FOREST_ENERGY_LIST, "1.0"}, {API_FOREST_ENERGY_ISSUE, "3.0"} };
    }

    /** 道具: list -> use */
    public static String[][] propChain() {
        return new String[][]{
                {API_PROP_LIST, "1.0"}, {API_PROP_USE, "1.0"} };
    }

    /** 闲鱼币/会员 领奖: uploadolivertasktrigger -> getolivertaskbenefit */
    public static String[][] awardChain() {
        return new String[][]{
                {API_TRIGGER, "1.0"}, {API_BENEFIT, "1.0"} };
    }

    /**
     * 直调一个场景的任务列表(复用本模块直调通道)
     * @return 响应原文; 失败返回 null
     */
    public static String queryScene(Context ctx, Scene scene) {
        try {
            if (ctx == null || scene == null) return null;
            org.json.JSONObject data = new org.json.JSONObject();
            for (Map.Entry<String, Object> e : scene.params.entrySet()) {
                data.put(e.getKey(), e.getValue());
            }
            // 参数不全时用协议账本模板补(录到的真实请求参数)
            JSONObject tpl = RhProtoBook.templateByApiAny(scene.api);
            if (tpl != null) {
                String d = tpl.optString("data", null);
                if (d != null && d.length() > 2) {
                    try {
                        JSONObject td = new JSONObject(d);
                        java.util.Iterator<String> it = td.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            if (!data.has(k)) data.put(k, td.get(k));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return ApiDirect.sendWaitDirect(ctx.getClassLoader(), scene.api, scene.version, data.toString(), 12000L);
        } catch (Throwable t) {
            try { RhFileLog.write("RhXhyScenes queryScene fail " + scene.name + ": " + t); } catch (Throwable ignored) { }
            return null;
        }
    }

    /** 触发型接口(触发任务/领奖/领能量等) */
    public static String trigger(Context ctx, String api, String version, JSONObject extra) {
        try {
            if (ctx == null) return null;
            JSONObject data = extra == null ? new JSONObject() : extra;
            JSONObject tpl = RhProtoBook.templateByApiAny(api);
            if (tpl != null) {
                String d = tpl.optString("data", null);
                if (d != null && d.length() > 2) {
                    try {
                        JSONObject td = new JSONObject(d);
                        java.util.Iterator<String> it = td.keys();
                        while (it.hasNext()) {
                            String k = it.next();
                            if (!data.has(k)) data.put(k, td.get(k));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            return ApiDirect.sendWaitDirect(ctx.getClassLoader(), api, version, data.toString(), 12000L);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 全部已移植接口(填进"接口能力表"面板, 便于对照与自测) */
    public static String[][] apiList() {
        return new String[][]{
                {"现金签到", API_CASH_MAIN, "xhy"},
                {"现金签到", API_CASH_OPEN, "xhy"},
                {"现金签到提现", API_CASH_WITHDRAW, "xhy"},
                {"现金签到-挑战", API_CHALLENGE_SIGN_DO, "xhy"},
                {"现金签到-挑战信息", API_CHALLENGE_SIGN_INFO, "xhy"},
                {"闲鱼币任务列表", API_QUERY, "xhy"},
                {"任务触发", API_TRIGGER, "xhy"},
                {"任务触发2", API_UPLOAD_OLIVER, "xhy"},
                {"任务奖励明细", API_BENEFIT, "xhy"},
                {"会员/鱼塘任务", API_OLIVER_SHOW, "xhy"},
                {"闲鱼游戏配置", API_GAME_CHANNEL_QUERY, "xhy"},
                {"游戏中心配置", API_GAME_CENTER, "xhy"},
                {"游戏签到首页", API_PLAY_SIGN_HOME, "xhy"},
                {"鱼塘场景查询", API_POND_QUERY, "xhy"},
                {"鱼塘场景触发", API_POND_TRIGGER, "xhy"},
                {"鱼塘场景领奖", API_POND_AWARD, "xhy"},
                {"神奇鱼塘任务", API_FOREST_FEED_TASK_EXTRA, "xhy"},
                {"神奇鱼塘能量", API_FOREST_ENERGY_LIST, "xhy"},
                {"神奇鱼塘能量领取", API_FOREST_ENERGY_ISSUE, "xhy"},
                {"神奇鱼塘动物", API_FOREST_ANIMAL_LIST, "xhy"},
                {"神奇鱼塘喂食", API_FOREST_ANIMAL_FEED, "xhy"},
                {"闲鱼币1分兑", API_ONE_CENT, "xhy"},
                {"道具列表", API_PROP_LIST, "xhy"},
                {"道具使用", API_PROP_USE, "xhy"},
                {"乐园任务领奖", API_TASK_AWARD, "xhy"},
                {"魔方任务", API_CUBE_TRIGGER, "xhy"},
                {"循环挑战信息", API_CYCLE_INFO, "xhy"},
                {"闲鱼币活动信息", API_COIN_INFO, "xhy"},
                {"积分签到送卡", API_SIGN_CARD, "xhy"},
                {"二级任务触发", API_SECOND_TRIGGER, "xhy"},
                {"兑换列表", API_EXCHANGE_LIST, "xhy"},
        };
    }
}
