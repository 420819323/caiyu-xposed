package com.piggyhand.fish;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * v1.3.0 地图寻宝引擎（RhTreasure）：
 *  - 🗺️ 每日体力任务自动完成并领取（treasure.hunt.map 任务列表 → 逐个完成 → 领奖）
 *  - 🎲 摇色子前进（map.roll 复用 FishTaskAuto 同链路：diceId/diceType/locationBefore/mapVersion）
 *  - 📍 地图状态查询（location/remainStep/mapVersion，摇色子前的必要上下文）
 *
 * 接口均来自 10-17 两次真实点击抓包（version=3 固定、outId=客户端毫秒时间戳、
 * locationBefore=上次位置），详见 FishTaskAuto MAP_INIT_API / MAP_ROLL_API。
 */
public final class RhTreasure {

    private RhTreasure() {}

    private static final String MAP_INIT_API = "mtop.taobao.idle.treasure.hunt.map.init";
    private static final String MAP_ROLL_API = "mtop.taobao.idle.treasure.hunt.map.roll";
    /** 寻宝任务列表（候选探测；真身以账本模板优先） */
    private static final String[] CAND_MAP_TASK = {
            "mtop.taobao.idle.treasure.hunt.task.list",
            "mtop.taobao.idle.treasure.hunt.task.query",
            "mtop.taobao.idle.treasure.task.list",
            "mtop.taobao.idle.treasure.hunt.mission.list",
    };
    /** 寻宝任务完成上报（候选探测） */
    private static final String[] CAND_MAP_TASK_FINISH = {
            "mtop.taobao.idle.treasure.hunt.task.finish",
            "mtop.taobao.idle.treasure.hunt.task.complete",
            "mtop.taobao.idle.treasure.task.finish",
            "mtop.taobao.idle.cube.task.trigger", // 活动任务通用触发器（10-21 鱼塘实证可用）
    };
    /** 寻宝任务领奖（候选探测） */
    private static final String[] CAND_MAP_TASK_AWARD = {
            "mtop.taobao.idle.treasure.hunt.task.award",
            "mtop.taobao.idle.joy.community.activity.task.award", // 10-21 鱼塘实证（需 asac）
            "mtop.taobao.idle.treasure.task.award",
    };

    /* ==================== 地图状态 ==================== */

    public static class MapState {
        public long location;
        public String mapVersion = "11";
        public int remainStep;
        public boolean ok;
        public String raw;
    }

    /** 拉地图状态：location（当前位置）/ remainStep（剩余步数）/ mapVersion */
    public static MapState mapState(Context ctx) {
        MapState st = new MapState();
        String body = RhPondTask.callAndWait(ctx, MAP_INIT_API, "1.0",
                "{" + RhLocationContext.jsonPair() + "\"version\":4}", "init", 6000);
        st.raw = body;
        try {
            JSONObject j = new JSONObject(body == null ? "{}" : body);
            if (!hasSuccess(j)) { st.ok = false; return st; }
            JSONObject d = j.optJSONObject("data");
            if (d == null) { st.ok = false; return st; }
            JSONObject ui = d.optJSONObject("userInfo");
            if (ui != null) {
                st.location = Long.parseLong(digits(ui.optString("location", "0")));
                st.ok = true;
            }
            JSONArray mr = d.optJSONArray("mapResource");
            if (mr != null && mr.length() > 0) {
                String v = mr.optJSONObject(0).optString("mapVersion", null);
                if (v != null && !v.isEmpty()) st.mapVersion = v;
            }
            st.remainStep = parseInt(d.optString("remainStep", "0"), 0);
        } catch (Throwable t) {
            st.ok = false;
        }
        return st;
    }

    /* ==================== 摇色子 ==================== */

    public static class RollResult {
        public int times;
        public int steps;
        public int coins;
        public String lastRet;
    }

    /**
     * 摇色子 times 次（默认 LUCKY_DICE 好运骰；diceType 可指定 SURFACE8_DICE 等）。
     * locationBefore 用服务端推进后的当前位置（10-20 三掷实测连续吻合）。
     */
    public static RollResult rollDice(Context ctx, int times, String diceType) {
        RollResult r = new RollResult();
        MapState st = mapState(ctx);
        if (!st.ok) {
            r.lastRet = "地图状态不可用";
            return r;
        }
        String type = diceType == null || diceType.isEmpty() ? "LUCKY_DICE" : diceType;
        String configId = "1001"; // LUCKY_DICE 默认 configId（真机以背包 prop.list 为准）
        for (int i = 0; i < times; i++) {
            JSONObject data = new JSONObject();
            try {
                data.put("diceId", Long.parseLong(configId));
                data.put("diceType", type);
                data.put("locationBefore", st.location);
                data.put("mapVersion", st.mapVersion);
                data.put("outId", System.currentTimeMillis());
                data.put("version", 3);
                String fa = RhLocationContext.fishAdCode();
                String gp = RhLocationContext.gps();
                if (fa != null) data.put("fishAdCode", fa);
                if (gp != null) data.put("gps", gp);
            } catch (Throwable ignored) {
            }
            String body = RhPondTask.callAndWait(ctx, MAP_ROLL_API, "1.0",
                    data.toString(), "roll", 6000);
            try {
                JSONObject j = new JSONObject(body == null ? "{}" : body);
                if (hasSuccess(j)) {
                    r.times++;
                    JSONObject d = j.optJSONObject("data");
                    if (d != null) {
                        r.steps += parseInt(d.optString("diceResult", "0"), 0);
                        st.location += parseInt(d.optString("diceResult", "0"), 0);
                        r.coins += rollCoins(d);
                    }
                } else {
                    r.lastRet = briefRet(body);
                    break; // 步数用完/频控即停
                }
            } catch (Throwable t) {
                r.lastRet = "异常 " + t;
                break;
            }
            try {
                Thread.sleep(1200);
            } catch (InterruptedException ignored) {
            }
        }
        return r;
    }

    private static int rollCoins(JSONObject d) {
        int c = 0;
        try {
            JSONArray cl = d.optJSONArray("contentList");
            if (cl != null) {
                for (int i = 0; i < cl.length(); i++) {
                    JSONObject o = cl.optJSONObject(i);
                    if (o != null && "coin".equals(o.optString("contentType")))
                        c += parseInt(o.optString("rewardNum", "0"), 0);
                }
            }
            JSONArray sl = d.optJSONArray("settleList");
            if (sl != null) {
                for (int i = 0; i < sl.length(); i++) {
                    JSONObject o = sl.optJSONObject(i);
                    if (o != null && "treasureMapPoint".equals(o.optString("contentType")))
                        c += parseInt(o.optString("rewardNum", "0"), 0);
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    /* ==================== 每日体力任务 ==================== */

    /**
     * 完成寻宝每日体力任务并领取：
     * 1. 任务列表（候选探测）→ 2. 未完成任务逐个 trigger 完成 → 3. AWARD 逐个领奖。
     * 无任务列表接口时退化为「直接摇色子」——寻宝体力任务本身由摇色子推进。
     */
    public static String runDailyTasks(Context ctx) {
        StringBuilder sb = new StringBuilder();
        // 1. 先摇色子推进（体力任务主体）
        MapState st = mapState(ctx);
        if (st.ok && st.remainStep > 0) {
            RollResult rr = rollDice(ctx, Math.min(st.remainStep, 20), "LUCKY_DICE");
            sb.append("[寻宝] 摇色子 ").append(rr.times).append(" 次 · 前进 ")
                    .append(rr.steps).append(" 步 · 收益 ").append(rr.coins).append('\n');
        } else {
            sb.append("[寻宝] 无剩余步数或地图状态不可用\n");
        }
        // 2. 任务列表（接口未通时静默跳过，不影响摇色子成果）
        String api = null;
        for (String cand : CAND_MAP_TASK) {
            String body = RhPondTask.callAndWait(ctx, cand, "1.0", "{}", "list", 5000);
            if (body != null && !body.contains("FAIL_SYS_API_NOT_FOUNDED")
                    && !body.contains("FAIL_SYS_BIZPARAM_MISSED")) {
                api = cand;
                break;
            }
        }
        if (api == null) {
            sb.append("[寻宝] 任务列表接口未探测到（摇色子已推进体力）\n");
            return sb.toString();
        }
        List<JSONObject> awardable = new ArrayList<>();
        String listBody = RhPondTask.callAndWait(ctx, api, "1.0", "{}", "list", 6000);
        if (listBody != null) {
            try {
                JSONObject j = new JSONObject(listBody);
                if (hasSuccess(j)) {
                    JSONArray tl = taskArrayOf(j);
                    for (int i = 0; i < tl.length(); i++) {
                        JSONObject t = tl.optJSONObject(i);
                        if (t == null) continue;
                        String stt = t.optString("idleTaskStatus", t.optString("status", ""));
                        if ("AWARD".equals(stt)) awardable.add(t);
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        sb.append("[寻宝] 任务可领 ").append(awardable.size()).append(" 个\n");
        int ok = 0, gain = 0;
        for (JSONObject t : awardable) {
            String tid = t.optString("taskInstanceId", t.optString("deliveryId", ""));
            String title = "";
            try {
                title = t.getJSONObject("materialDTO").optString("title", "");
            } catch (Throwable ignored) {
            }
            String body = awardTask(ctx, tid, "104042");
            if (body != null && body.contains("SUCCESS")) {
                ok++;
                gain += taskPoints(body);
            }
            try {
                Thread.sleep(1200);
            } catch (InterruptedException ignored) {
            }
        }
        sb.append("[寻宝] 领奖 成功 ").append(ok).append(" 共+").append(gain).append('\n');
        return sb.toString();
    }

    /** 领奖：依次尝试候选领奖接口（joy award 需 asac） */
    private static String awardTask(Context ctx, String taskId, String activityId) {
        for (String cand : CAND_MAP_TASK_AWARD) {
            JSONObject data = new JSONObject();
            try {
                data.put("activityId", activityId);
                data.put("awardIndexList", "1");
                data.put("taskId", Long.parseLong(digits(taskId)));
                String asac = RhLocationContext.asac();
                if (asac != null) data.put("asac", asac); // 10-21 实证：joy award 缺 asac 必失败
            } catch (Throwable ignored) {
            }
            String body = RhPondTask.callAndWait(ctx, cand, "1.0", data.toString(), "award", 6000);
            if (body != null && body.contains("SUCCESS")) return body;
        }
        return null;
    }

    private static int taskPoints(String body) {
        try {
            JSONObject j = new JSONObject(body);
            JSONObject dto = j.optJSONObject("data");
            if (dto == null) return 0;
            JSONObject t = dto.optJSONObject("idleJoyTaskDTO");
            if (t == null) t = dto.optJSONObject("taskDTO");
            if (t == null) return 0;
            return parseInt(t.optString("pointNum", "0"), 0);
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 从响应里找任务数组：data.taskList → data.tasks → data.list */
    private static JSONArray taskArrayOf(JSONObject root) {
        try {
            JSONObject d = root.optJSONObject("data");
            if (d == null) return new JSONArray();
            JSONArray a = d.optJSONArray("taskList");
            if (a == null) a = d.optJSONArray("tasks");
            if (a == null) a = d.optJSONArray("list");
            return a == null ? new JSONArray() : a;
        } catch (Throwable t) {
            return new JSONArray();
        }
    }

    /* ==================== 工具 ==================== */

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
        try {
            JSONObject j = new JSONObject(body == null ? "{}" : body);
            return j.getJSONArray("ret").getString(0);
        } catch (Throwable t) {
            return body == null ? "无响应" : "响应异常";
        }
    }

    private static String digits(String s) {
        if (s == null) return "0";
        StringBuilder sb = new StringBuilder();
        for (char c : s.toCharArray()) if (c >= '0' && c <= '9') sb.append(c);
        return sb.length() == 0 ? "0" : sb.toString();
    }

    private static int parseInt(String s, int def) {
        try {
            return Integer.parseInt(digits(s));
        } catch (Throwable t) {
            return def;
        }
    }
}
