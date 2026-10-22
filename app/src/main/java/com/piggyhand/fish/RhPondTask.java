package com.piggyhand.fish;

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
            final java.io.File f = new java.io.File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json");
            // 10-21 修复：连续调用同一接口时，先删旧响应文件再发请求。
            // 旧实现仅比 mtime，1s 内连发会读到上一次的旧响应（多次型任务永远判不到 AWARD）
            try {
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
            long t0 = System.currentTimeMillis();
            boolean sent = ApiDirect.send(ctx.getClassLoader(), api, version, data);
            if (!sent) return null;
            long deadline = System.currentTimeMillis() + maxWaitMs;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(250);
                if (f.exists() && f.lastModified() >= t0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    return new String(b, "UTF-8");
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
