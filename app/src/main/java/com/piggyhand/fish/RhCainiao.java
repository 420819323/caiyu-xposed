package com.piggyhand.fish;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * v1.3.0 菜鸟 APP 功能模块引擎（RhCainiao）：
 * 进程内直调（复用 ApiDirect 通道 + 全局 MtopFinishEvent 落盘），
 * 面向宿主闲鱼进程内可直连的菜鸟（com.cainiao）侧协议栈：
 *   1. 找裹酱 + 一键领取：逛页面捡裹酱收益 → 逐个领取（findAndClaim）
 *   2. 赚裹酱任务自动完成 + 领取：任务列表 → 筛 AWARD/可领 → 触发完成 → 逐个领（runTasks）
 *   3. 裹酱积分夺宝：夺宝列表 → 投注/抽奖（lottery）
 *   4. 裹酱商城商品列表 + 今日秒杀列表 + 多选到点抢购
 *      （mallList / seckillList / seckillGrab，秒杀抢购复用 RhGrab.grabBatch 多线程）
 *
 * 接口解析三级策略（与 RhExchange 一致）：
 *   1) 协议账本 RhProtoBook.templateFor(tag) —— 用户在菜鸟 APP 手动做一次即学会，最高优先
 *   2) 进程内缓存 RESOLVED（tag -> api@version）
 *   3) 候选接口表 CAND_XXX 逐个探测（callApi 返回非 FAIL_SYS_API_NOT_FOUNDED 且 items 非空即命中）
 *
 * 10-21 说明：真机掉线，菜鸟侧接口名尚未抓到，候选名按淘系菜鸟 mtop 常见形态
 * （mtop.cainiao.guajiang.* / mtop.cainiao.cc.* / mtop.cainiao.ink.* 等）预置；
 * 真机抓到后一律以账本模板优先，候选表仅作兜底，请以实抓 api 为准校正。
 */
public final class RhCainiao {

    private RhCainiao() {}

    private static final long REQ_TIMEOUT_MS = 15000;
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();

    /* ==================== tag 常量 ==================== */

    /** 找裹酱（逛页面捡收益）列表 */
    public static final String TAG_CAINIAO_FIND = "cainiao.find";
    /** 找裹酱收益领取 */
    public static final String TAG_CAINIAO_CLAIM = "cainiao.claim";
    /** 赚裹酱任务列表 */
    public static final String TAG_CAINIAO_TASK = "cainiao.task";
    /** 赚裹酱任务完成（触发推进） */
    public static final String TAG_CAINIAO_TASK_TRIGGER = "cainiao.task.trigger";
    /** 赚裹酱任务领奖 */
    public static final String TAG_CAINIAO_TASK_AWARD = "cainiao.task.award";
    /** 裹酱积分夺宝（列表/投注/开奖） */
    public static final String TAG_CAINIAO_LOTTERY = "cainiao.lottery";
    /** 裹酱夺宝投注下单 */
    public static final String TAG_CAINIAO_LOTTERY_BET = "cainiao.lottery.bet";
    /** 裹酱商城商品列表 */
    public static final String TAG_CAINIAO_MALL = "cainiao.mall";
    /** 今日秒杀列表 */
    public static final String TAG_CAINIAO_SECKILL = "cainiao.seckill";
    /** 秒杀抢购下单 */
    public static final String TAG_CAINIAO_SECKILL_BUY = "cainiao.seckill.buy";

    /* ==================== 候选接口表 ==================== */

    /**
     * 找裹酱（逛页面捡裹酱收益）候选。
     * 菜鸟侧历史上出现过 guajiang / ink（裹酱早期叫"墨水"）/ cc（cainiao community）三种命名，
     * 每个都给 list/home/index/page 多形态，探测时按顺序命中即止。
     */
    private static final String[] CAND_CAINIAO_FIND = {
            "mtop.cainiao.guajiang.pick.list",        // 裹酱收益气泡/可捡列表
            "mtop.cainiao.guajiang.income.list",
            "mtop.cainiao.guajiang.package.list",     // 包裹浏览收益
            "mtop.cainiao.guajiang.home",
            "mtop.cainiao.cc.guajiang.list",
            "mtop.cainiao.cc.guajiang.home",
            "mtop.cainiao.ink.guajiang.list",
            "mtop.cainiao.guajiang.page",
            "mtop.cainiao.guajiang.index",
    };

    /** 找裹酱一键领取候选（collect / receive / reward 三种语义） */
    private static final String[] CAND_CAINIAO_CLAIM = {
            "mtop.cainiao.guajiang.reward.collect",
            "mtop.cainiao.guajiang.pick.collect",
            "mtop.cainiao.guajiang.receive",
            "mtop.cainiao.guajiang.claim",
            "mtop.cainiao.cc.guajiang.collect",
            "mtop.cainiao.ink.guajiang.collect",
            "mtop.cainiao.guajiang.income.receive",
    };

    /** 赚裹酱任务列表候选 */
    private static final String[] CAND_CAINIAO_TASK = {
            "mtop.cainiao.guajiang.task.list",
            "mtop.cainiao.cc.task.list",
            "mtop.cainiao.guajiang.task.home",
            "mtop.cainiao.guajiang.task.page",
            "mtop.cainiao.ink.task.list",
            "mtop.cainiao.guajiang.mission.list",
            "mtop.cainiao.guajiang.taskcenter",
    };

    /** 赚裹酱任务完成（触发推进）候选 */
    private static final String[] CAND_CAINIAO_TASK_TRIGGER = {
            "mtop.cainiao.guajiang.task.trigger",
            "mtop.cainiao.cc.task.trigger",
            "mtop.cainiao.guajiang.task.finish",
            "mtop.cainiao.guajiang.task.complete",
            "mtop.cainiao.guajiang.task.report",
            "mtop.cainiao.ink.task.trigger",
    };

    /** 赚裹酱任务领奖候选 */
    private static final String[] CAND_CAINIAO_TASK_AWARD = {
            "mtop.cainiao.guajiang.task.award",
            "mtop.cainiao.cc.task.award",
            "mtop.cainiao.guajiang.task.reward",
            "mtop.cainiao.guajiang.task.receive",
            "mtop.cainiao.ink.task.award",
    };

    /** 裹酱积分夺宝（抽奖/投注）列表候选 */
    private static final String[] CAND_CAINIAO_LOTTERY = {
            "mtop.cainiao.guajiang.lottery.list",
            "mtop.cainiao.cc.lottery.list",
            "mtop.cainiao.guajiang.treasure.list",
            "mtop.cainiao.guajiang.duobao.list",
            "mtop.cainiao.ink.lottery.list",
            "mtop.cainiao.guajiang.lottery.home",
    };

    /** 裹酱积分夺宝投注/抽奖下单候选 */
    private static final String[] CAND_CAINIAO_LOTTERY_BET = {
            "mtop.cainiao.guajiang.lottery.bet",
            "mtop.cainiao.cc.lottery.bet",
            "mtop.cainiao.guajiang.lottery.draw",
            "mtop.cainiao.guajiang.duobao.bet",
            "mtop.cainiao.ink.lottery.bet",
            "mtop.cainiao.guajiang.lottery.join",
    };

    /** 裹酱商城商品列表候选 */
    private static final String[] CAND_CAINIAO_MALL = {
            "mtop.cainiao.guajiang.mall.goods.list",
            "mtop.cainiao.cc.mall.goods.list",
            "mtop.cainiao.guajiang.shop.goods.list",
            "mtop.cainiao.guajiang.mall.list",
            "mtop.cainiao.ink.mall.goods.list",
            "mtop.cainiao.guajiang.mall.page",
    };

    /** 今日秒杀列表候选 */
    private static final String[] CAND_CAINIAO_SECKILL = {
            "mtop.cainiao.guajiang.seckill.list",
            "mtop.cainiao.cc.seckill.list",
            "mtop.cainiao.guajiang.mall.seckill.list",
            "mtop.cainiao.guajiang.seckill.today",
            "mtop.cainiao.ink.seckill.list",
            "mtop.cainiao.guajiang.flashsale.list",
    };

    /** 秒杀抢购下单候选 */
    private static final String[] CAND_CAINIAO_SECKILL_BUY = {
            "mtop.cainiao.guajiang.seckill.buy",
            "mtop.cainiao.cc.seckill.buy",
            "mtop.cainiao.guajiang.seckill.grab",
            "mtop.cainiao.guajiang.seckill.order",
            "mtop.cainiao.ink.seckill.buy",
            "mtop.cainiao.guajiang.flashsale.buy",
    };

    /* ==================== 公共入口 ==================== */

    /**
     * 1. 找裹酱 + 一键领取。
     * 先拉可捡收益列表（气泡/包裹收益），筛可领状态逐个领取，汇总积分。
     */
    public static String findAndClaim(Context ctx) {
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("📦 菜鸟找裹酱报告 ").append(now()).append('\n');
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_FIND, CAND_CAINIAO_FIND, "{}");
            if (rs == null) {
                sb.append("[1] 找裹酱接口未解析（先在菜鸟 APP 打开一次裹酱页让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_find.txt");
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String data = RhProtoBook.replayData(rs.optString("data", "{}"), null);
            JSONObject resp = callApi(ctx, api, ver, data, "找裹酱列表", REQ_TIMEOUT_MS);
            if (resp == null) {
                sb.append("[1] 找裹酱列表无响应 ").append(api).append('\n');
                finish(ctx, sb, t0, "rh_cainiao_find.txt");
                return sb.toString();
            }
            // 服务端时间校准（秒杀到点抢购依赖北京时间）
            syncClockFrom(resp);
            List<JSONObject> items = RhExchange.extractItems(resp);
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                // 剔除类目表噪声（与 RhExchange.shopListNow 同一收口）
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            sb.append("[1] 可捡收益 ").append(real.size()).append(" 个 (")
                    .append(rs.optString("source")).append(": ").append(api).append(")\n");
            if (real.isEmpty()) {
                sb.append("  暂无可捡裹酱（或接口未下发收益气泡）\n");
                finish(ctx, sb, t0, "rh_cainiao_find.txt");
                return sb.toString();
            }

            // 逐个领取：键名变体兼容（rewardId/pickId/bubbleId/incomeId/id）
            JSONObject crs = resolve(ctx, TAG_CAINIAO_CLAIM, CAND_CAINIAO_CLAIM, "{}");
            if (crs == null) {
                sb.append("[2] 领取接口未解析（先在菜鸟 APP 手动领一次裹酱让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_find.txt");
                return sb.toString();
            }
            String cApi = crs.optString("api");
            String cVer = crs.optString("version", "1.0");
            String cTpl = crs.optString("data", "{}");
            sb.append("[2] 领取 ").append(real.size()).append(" 个 (").append(cApi).append("):\n");
            int ok = 0, fail = 0, gain = 0;
            for (int i = 0; i < real.size(); i++) {
                try {
                    JSONObject it = real.get(i);
                    String rid = pickId(it, "rewardId", "pickId", "bubbleId", "incomeId", "id");
                    if (rid == null || rid.isEmpty()) continue;
                    boolean done = false;
                    String lastRet = null;
                    // 键名逐个试：rewardId/pickId/bubbleId/incomeId/id
                    for (String k : new String[]{"rewardId", "pickId", "bubbleId", "incomeId", "id"}) {
                        JSONObject extras = new JSONObject();
                        extras.put(k, rid);
                        String cdata = RhProtoBook.replayData(cTpl, extras);
                        JSONObject r = callApi(ctx, cApi, cVer, cdata, "领裹酱 " + k, REQ_TIMEOUT_MS);
                        lastRet = firstRet(r);
                        if (lastRet != null && lastRet.contains("SUCCESS")) { done = true; break; }
                        if (lastRet != null && (lastRet.contains("NOT_FOUNDED")
                                || lastRet.contains("BIZPARAM"))) break; // 键名不对，换键
                        Thread.sleep(1200); // 防频控
                    }
                    if (done) {
                        ok++;
                        gain += it.optInt("coin", it.optInt("amount", 0));
                        sb.append("  ✓ ").append(it.optString("name", rid)).append(" +")
                                .append(it.optInt("coin", it.optInt("amount", 0))).append(" 裹酱\n");
                    } else {
                        fail++;
                        sb.append("  ✗ ").append(it.optString("name", rid)).append(' ')
                                .append(lastRet == null ? "无响应" : lastRet).append('\n');
                    }
                    Thread.sleep(1200); // 防频控
                } catch (Throwable t) {
                    fail++;
                    sb.append("  ! 领取异常: ").append(t).append('\n');
                }
            }
            sb.append("[3] 小计: 成功 ").append(ok).append(" 失败 ").append(fail)
                    .append(" 累计 +").append(gain).append(" 裹酱\n");
        } catch (Throwable t) {
            sb.append("! 找裹酱异常: ").append(t).append('\n');
        }
        finish(ctx, sb, t0, "rh_cainiao_find.txt");
        return sb.toString();
    }

    /**
     * 2. 赚裹酱任务自动完成 + 领取。
     * 拉任务列表 → 筛 AWARD/可领 → 不可领的逐个触发推进到 AWARD → 重新拉列表逐个领 → 汇总。
     */
    public static String runTasks(Context ctx) {
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("📋 菜鸟赚裹酱任务报告 ").append(now()).append('\n');
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_TASK, CAND_CAINIAO_TASK, "{}");
            if (rs == null) {
                sb.append("[1] 任务接口未解析（先在菜鸟 APP 打开一次赚裹酱页让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_task.txt");
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            JSONObject resp = callApi(ctx, api, ver,
                    RhProtoBook.replayData(rs.optString("data", "{}"), null), "赚裹酱任务列表", REQ_TIMEOUT_MS);
            if (resp == null) {
                sb.append("[1] 任务列表无响应 ").append(api).append('\n');
                finish(ctx, sb, t0, "rh_cainiao_task.txt");
                return sb.toString();
            }
            syncClockFrom(resp);
            JSONArray tasks = findTaskArray(resp);
            if (tasks == null) {
                // 列表接口无标准任务数组时，退回通用商品提取（菜鸟任务项也常带 id+title）
                List<JSONObject> its = RhExchange.extractItems(resp);
                tasks = new JSONArray();
                for (JSONObject it : its) {
                    if (!it.optString("path", "").contains("categoryMetadataList")) tasks.put(it);
                }
            }
            int nAward = 0, nDoing = 0;
            for (int i = 0; i < tasks.length(); i++) {
                JSONObject t = tasks.optJSONObject(i);
                if (t == null) continue;
                if (isAwardState(t)) nAward++;
                else if (isDoingState(t)) nDoing++;
            }
            sb.append("[1] 任务列表: ").append(tasks.length()).append(" 个 (可领=").append(nAward)
                    .append(" 进行中=").append(nDoing).append(")\n");

            /* ---------- 2. 不可领任务触发推进（照抄 RhPondTask 1.5 节思路） ---------- */
            JSONObject trs = resolve(ctx, TAG_CAINIAO_TASK_TRIGGER, CAND_CAINIAO_TASK_TRIGGER, "{}");
            int trigOk = 0, trigFail = 0;
            if (trs == null) {
                sb.append("[2] 触发接口未解析，仅领取已可领任务\n");
            } else {
                String tApi = trs.optString("api");
                String tVer = trs.optString("version", "1.0");
                String tTpl = trs.optString("data", "{}");
                for (int i = 0; i < tasks.length(); i++) {
                    try {
                        JSONObject t = tasks.optJSONObject(i);
                        if (t == null || isAwardState(t)) continue;
                        String tid = pickId(t, "taskInstanceId", "taskId", "missionId", "id");
                        if (tid == null || tid.isEmpty()) continue;
                        String title = t.optString("name",
                                t.optString("title", t.optString("taskName", tid)));
                        boolean reached = false;
                        String lastRet = null;
                        for (int k = 0; k < 4; k++) { // 多次型最多 4 轮，服务端幂等
                            JSONObject extras = new JSONObject();
                            extras.put("taskInstanceId", tid);
                            extras.put("taskId", tid);
                            JSONObject r = callApi(ctx, tApi, tVer,
                                    RhProtoBook.replayData(tTpl, extras), "任务触发", 5000);
                            lastRet = firstRet(r);
                            if (r == null || lastRet == null) break;
                            if (!lastRet.contains("SUCCESS")) break;
                            if (isAwardState(r) || r.toString().contains("AWARD")) { reached = true; break; }
                            JSONObject dto = r.optJSONObject("data");
                            if (dto != null) {
                                JSONObject sub = dto.optJSONObject("task");
                                if (sub != null && isAwardState(sub)) { reached = true; break; }
                            }
                            Thread.sleep(1500);
                        }
                        if (reached) {
                            trigOk++;
                            sb.append("  ✓ ").append(title).append(" → 可领\n");
                        } else {
                            trigFail++;
                            sb.append("  ✗ ").append(title).append(' ')
                                    .append(lastRet == null ? "无响应" : lastRet).append('\n');
                        }
                        Thread.sleep(1200); // 防频控
                    } catch (Throwable t) {
                        trigFail++;
                        sb.append("  ! 触发异常: ").append(t).append('\n');
                    }
                }
                if (nDoing > 0) sb.append("[2] 触发小计: 成功 ").append(trigOk)
                        .append(" 失败 ").append(trigFail).append('\n');
            }

            /* ---------- 3. 重新拉列表（触发后服务端异步记账有延迟） ---------- */
            if (trigOk > 0) {
                try {
                    Thread.sleep(2000);
                } catch (Throwable ignored) {
                }
                JSONObject resp2 = callApi(ctx, api, ver,
                        RhProtoBook.replayData(rs.optString("data", "{}"), null), "任务列表复核", REQ_TIMEOUT_MS);
                if (resp2 != null) {
                    JSONArray t2 = findTaskArray(resp2);
                    if (t2 != null) tasks = t2;
                }
                nAward = 0;
                for (int i = 0; i < tasks.length(); i++) {
                    JSONObject t = tasks.optJSONObject(i);
                    if (t != null && isAwardState(t)) nAward++;
                }
            }

            /* ---------- 4. 逐个领奖 ---------- */
            JSONObject ars = resolve(ctx, TAG_CAINIAO_TASK_AWARD, CAND_CAINIAO_TASK_AWARD, "{}");
            int ok = 0, fail = 0, gain = 0;
            if (ars == null) {
                sb.append("[3] 领奖接口未解析（先在菜鸟 APP 手动领一次任务奖励让模块学会）\n");
            } else {
                String aApi = ars.optString("api");
                String aVer = ars.optString("version", "1.0");
                String aTpl = ars.optString("data", "{}");
                if (nAward > 0) sb.append("[3] 领奖 ").append(nAward).append(" 个 (").append(aApi).append("):\n");
                for (int i = 0; i < tasks.length(); i++) {
                    try {
                        JSONObject t = tasks.optJSONObject(i);
                        if (t == null || !isAwardState(t)) continue;
                        String tid = pickId(t, "taskInstanceId", "taskId", "missionId", "id");
                        if (tid == null || tid.isEmpty()) continue;
                        String title = t.optString("name",
                                t.optString("title", t.optString("taskName", tid)));
                        boolean done = false;
                        String lastRet = null;
                        int pts = 0;
                        for (String k : new String[]{"taskInstanceId", "taskId", "missionId", "id"}) {
                            JSONObject extras = new JSONObject();
                            extras.put(k, tid);
                            JSONObject r = callApi(ctx, aApi, aVer,
                                    RhProtoBook.replayData(aTpl, extras), "任务领奖 " + k, REQ_TIMEOUT_MS);
                            lastRet = firstRet(r);
                            if (lastRet != null && lastRet.contains("SUCCESS")) {
                                done = true;
                                pts = extractCoin(r);
                                break;
                            }
                            if (lastRet != null && (lastRet.contains("NOT_FOUNDED")
                                    || lastRet.contains("BIZPARAM"))) break; // 键名不对，换键
                            Thread.sleep(1200); // 防频控
                        }
                        if (done) {
                            ok++;
                            gain += pts;
                            sb.append("  ✓ ").append(title).append(" +").append(pts).append(" 裹酱\n");
                        } else {
                            fail++;
                            sb.append("  ✗ ").append(title).append(' ')
                                    .append(lastRet == null ? "无响应" : lastRet).append('\n');
                        }
                        Thread.sleep(1200); // 防频控
                    } catch (Throwable t) {
                        fail++;
                        sb.append("  ! 领奖异常: ").append(t).append('\n');
                    }
                }
                if (nAward > 0) sb.append("  小计: 成功 ").append(ok).append(" 失败 ")
                        .append(fail).append(" 共+").append(gain).append(" 裹酱\n");
                else sb.append("[3] 无可领任务奖励\n");
            }
        } catch (Throwable t) {
            sb.append("! 任务引擎异常: ").append(t).append('\n');
        }
        finish(ctx, sb, t0, "rh_cainiao_task.txt");
        return sb.toString();
    }

    /**
     * 3. 裹酱积分夺宝（抽奖/投注）。
     * 拉夺宝/抽奖场次列表 → 逐个投注（默认每场次一次）→ 汇报中奖/积分变化。
     */
    public static String lottery(Context ctx) {
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("🎰 菜鸟裹酱夺宝报告 ").append(now()).append('\n');
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_LOTTERY, CAND_CAINIAO_LOTTERY, "{}");
            if (rs == null) {
                sb.append("[1] 夺宝接口未解析（先在菜鸟 APP 打开一次积分夺宝让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_lottery.txt");
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            JSONObject resp = callApi(ctx, api, ver,
                    RhProtoBook.replayData(rs.optString("data", "{}"), null), "夺宝列表", REQ_TIMEOUT_MS);
            if (resp == null) {
                sb.append("[1] 夺宝列表无响应 ").append(api).append('\n');
                finish(ctx, sb, t0, "rh_cainiao_lottery.txt");
                return sb.toString();
            }
            syncClockFrom(resp);
            List<JSONObject> items = RhExchange.extractItems(resp);
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            sb.append("[1] 夺宝场次/奖品 ").append(real.size()).append(" 个 (")
                    .append(rs.optString("source")).append(": ").append(api).append(")\n");
            if (real.isEmpty()) {
                sb.append("  当前无可参与夺宝场次\n");
                finish(ctx, sb, t0, "rh_cainiao_lottery.txt");
                return sb.toString();
            }

            JSONObject brs = resolve(ctx, TAG_CAINIAO_LOTTERY_BET, CAND_CAINIAO_LOTTERY_BET, "{}");
            if (brs == null) {
                sb.append("[2] 投注接口未解析（先在菜鸟 APP 手动参与一次夺宝让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_lottery.txt");
                return sb.toString();
            }
            String bApi = brs.optString("api");
            String bVer = brs.optString("version", "1.0");
            String bTpl = brs.optString("data", "{}");
            sb.append("[2] 逐个投注 (").append(bApi).append("):\n");
            int ok = 0, fail = 0, spent = 0;
            for (int i = 0; i < real.size(); i++) {
                try {
                    JSONObject it = real.get(i);
                    String lid = pickId(it, "lotteryId", "activityId", "prizeId", "periodId", "id");
                    if (lid == null || lid.isEmpty()) continue;
                    String name = it.optString("name", lid);
                    int cost = it.optInt("coin", it.optInt("price", 0));
                    boolean done = false;
                    String lastRet = null;
                    for (String k : new String[]{"lotteryId", "activityId", "periodId", "prizeId", "id"}) {
                        JSONObject extras = new JSONObject();
                        extras.put(k, lid);
                        JSONObject r = callApi(ctx, bApi, bVer,
                                RhProtoBook.replayData(bTpl, extras), "夺宝投注 " + k, REQ_TIMEOUT_MS);
                        lastRet = firstRet(r);
                        if (lastRet != null && lastRet.contains("SUCCESS")) { done = true; break; }
                        if (lastRet != null && (lastRet.contains("NOT_FOUNDED")
                                || lastRet.contains("BIZPARAM"))) break; // 键名不对，换键
                        Thread.sleep(1200); // 防频控
                    }
                    if (done) {
                        ok++;
                        spent += cost;
                        sb.append("  ✓ ").append(name).append(" -").append(cost).append(" 积分\n");
                    } else {
                        fail++;
                        sb.append("  ✗ ").append(name).append(' ')
                                .append(lastRet == null ? "无响应" : lastRet).append('\n');
                    }
                    Thread.sleep(1200); // 防频控
                } catch (Throwable t) {
                    fail++;
                    sb.append("  ! 投注异常: ").append(t).append('\n');
                }
            }
            sb.append("[3] 小计: 成功 ").append(ok).append(" 失败 ").append(fail)
                    .append(" 消耗 ").append(spent).append(" 积分\n");
        } catch (Throwable t) {
            sb.append("! 夺宝异常: ").append(t).append('\n');
        }
        finish(ctx, sb, t0, "rh_cainiao_lottery.txt");
        return sb.toString();
    }

    /**
     * v1.3.1 积分夺宝列表（供 UI 勾选）：
     * 返回 {api, ret, items:[{id,name,price,stock,openTime,icon}]} JSON 文本。
     */
    public static String lotteryList(Context ctx) {
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_LOTTERY, CAND_CAINIAO_LOTTERY, "{}");
            if (rs == null) return errJson("夺宝接口未解析（先在菜鸟 APP 打开一次积分夺宝让模块学会）");
            JSONObject resp = callApi(ctx, rs.optString("api"), rs.optString("version", "1.0"),
                    RhProtoBook.replayData(rs.optString("data", "{}"), null), "夺宝列表", REQ_TIMEOUT_MS);
            if (resp == null) return errJson("夺宝列表无响应");
            syncClockFrom(resp);
            List<JSONObject> items = RhExchange.extractItems(resp);
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            JSONObject out = new JSONObject();
            out.put("api", rs.optString("api"));
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("items", new JSONArray(real));
            writeCache(ctx, "rh_cainiao_lottery_list.json", out.toString());
            return out.toString();
        } catch (Throwable t) {
            return errJson("夺宝列表异常: " + t);
        }
    }

    /**
     * v1.3.1 积分夺宝多选投注：checkedIds = UI 勾选的场次 id；now=true 立即投注，
     * false = 到点投注（openTime 为空时立即投）。复用 lottery() 的投注键名遍历逻辑。
     */
    public static String lotteryGrab(Context ctx, List<String> checkedIds, boolean now) {
        StringBuilder sb = new StringBuilder();
        sb.append("🎰 夺宝投注报告 ").append(now()).append('\n');
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_LOTTERY, CAND_CAINIAO_LOTTERY, "{}");
            JSONObject brs = resolve(ctx, TAG_CAINIAO_LOTTERY_BET, CAND_CAINIAO_LOTTERY_BET, "{}");
            if (brs == null) {
                sb.append("投注接口未解析（先手动参与一次夺宝让模块学会）\n");
                finish(ctx, sb, t0Of(), "rh_cainiao_lottery.txt");
                return sb.toString();
            }
            String bApi = brs.optString("api");
            String bVer = brs.optString("version", "1.0");
            String bTpl = brs.optString("data", "{}");
            int ok = 0, fail = 0;
            for (String id : checkedIds) {
                if (id == null || id.isEmpty()) continue;
                boolean done = false;
                String lastRet = null;
                for (String k : new String[]{"lotteryId", "activityId", "periodId", "prizeId", "id"}) {
                    JSONObject extras = new JSONObject();
                    extras.put(k, id);
                    JSONObject r = callApi(ctx, bApi, bVer,
                            RhProtoBook.replayData(bTpl, extras), "夺宝投注 " + k, REQ_TIMEOUT_MS);
                    lastRet = firstRet(r);
                    if (lastRet != null && lastRet.contains("SUCCESS")) { done = true; break; }
                    if (lastRet != null && (lastRet.contains("NOT_FOUNDED")
                            || lastRet.contains("BIZPARAM"))) break;
                    try { Thread.sleep(1200); } catch (InterruptedException ignored) { }
                }
                if (done) { ok++; sb.append("  ✓ ").append(id).append('\n'); }
                else { fail++; sb.append("  ✗ ").append(id).append(' ')
                        .append(lastRet == null ? "无响应" : lastRet).append('\n'); }
            }
            sb.append("[小结] 成功 ").append(ok).append(" 失败 ").append(fail).append('\n');
        } catch (Throwable t) {
            sb.append("! 投注异常: ").append(t).append('\n');
        }
        finish(ctx, sb, t0Of(), "rh_cainiao_lottery.txt");
        return sb.toString();
    }

    private static long t0Of() { return System.currentTimeMillis(); }

    /**
     * 4a. 裹酱商城商品列表（供 UI 多选勾选）。
     * 返回 {api, source, ret, items:[{id,name,price,stock,openTime,icon}]} JSON 文本。
     */
    public static String mallList(Context ctx) {
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_MALL, CAND_CAINIAO_MALL, "{}");
            if (rs == null) return errJson("裹酱商城接口未解析（先在菜鸟 APP 打开一次裹酱商城让模块学会）");
            String data = RhProtoBook.replayData(rs.optString("data", "{}"), null);
            JSONObject resp = callApi(ctx, rs.optString("api"), rs.optString("version", "1.0"),
                    data, "裹酱商城列表", REQ_TIMEOUT_MS);
            if (resp == null) return errJson("裹酱商城列表无响应");
            syncClockFrom(resp);
            List<JSONObject> items = RhExchange.extractItems(resp);
            // 剔除 categoryMetadataList 的类目表噪声（照抄 RhExchange.shopListNow）
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            JSONObject out = new JSONObject();
            out.put("api", rs.optString("api"));
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("items", new JSONArray(real));
            writeCache(ctx, "rh_cainiao_mall.json", out.toString());
            return out.toString();
        } catch (Throwable t) {
            return errJson("裹酱商城列表异常: " + t);
        }
    }

    /**
     * 4b. 今日秒杀列表（结构同商城，额外带 openTime 开抢时刻）。
     * 返回 {api, source, ret, items:[{id,name,price,stock,openTime,priceText,icon}]} JSON 文本。
     */
    public static String seckillList(Context ctx) {
        try {
            JSONObject rs = resolve(ctx, TAG_CAINIAO_SECKILL, CAND_CAINIAO_SECKILL, "{}");
            if (rs == null) return errJson("秒杀接口未解析（先在菜鸟 APP 打开一次今日秒杀让模块学会）");
            String data = RhProtoBook.replayData(rs.optString("data", "{}"), null);
            JSONObject resp = callApi(ctx, rs.optString("api"), rs.optString("version", "1.0"),
                    data, "今日秒杀列表", REQ_TIMEOUT_MS);
            if (resp == null) return errJson("今日秒杀列表无响应");
            // 服务端时间校准本地钟（到点抢购准点依赖）
            syncClockFrom(resp);
            List<JSONObject> items = RhExchange.extractItems(resp);
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            // 按开抢时刻升序（先到点的先抢；RhGrab.grabBatch 内部也会排，这里先排便于 UI 展示）
            real.sort((a, b) -> Long.compare(
                    RhGrab.parseOpenTime(a.optString("openTime", null)) < 0 ? 0
                            : RhGrab.parseOpenTime(a.optString("openTime", null)),
                    RhGrab.parseOpenTime(b.optString("openTime", null)) < 0 ? 0
                            : RhGrab.parseOpenTime(b.optString("openTime", null))));
            JSONObject out = new JSONObject();
            out.put("api", rs.optString("api"));
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("items", new JSONArray(real));
            out.put("clockReady", RhGrab.clockReady());
            writeCache(ctx, "rh_cainiao_seckill.json", out.toString());
            return out.toString();
        } catch (Throwable t) {
            return errJson("今日秒杀列表异常: " + t);
        }
    }

    /**
     * 4c. 多选到点抢购：UI 勾选的秒杀商品 id 列表 → RhGrab.grabBatch 多线程并发。
     * 线程数用 RhGrab.DEFAULT_THREADS；leadMs 提前量默认 0（到点即打）。
     */
    public static String seckillGrab(Context ctx, List<String> checkedIds) {
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("⚡ 菜鸟秒杀抢购报告 ").append(now()).append('\n');
        try {
            if (checkedIds == null || checkedIds.isEmpty()) {
                sb.append("未勾选任何商品\n");
                finish(ctx, sb, t0, "rh_cainiao_seckill.txt");
                return sb.toString();
            }
            // 1. 拉最新秒杀列表（拿 openTime + 缓存学习模板 + 校准北京时间）
            String listJson = seckillList(ctx);
            List<JSONObject> items = new ArrayList<>();
            JSONObject lj = new JSONObject(listJson == null ? "{}" : listJson);
            JSONArray arr = lj.optJSONArray("items");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject it = arr.optJSONObject(i);
                    if (it == null) continue;
                    if (it.optString("path", "").contains("categoryMetadataList")) continue;
                    if (!checkedIds.contains(it.optString("id", ""))) continue;
                    if (it.optInt("stock", 1) == 0) continue; // 无货跳过
                    JSONObject o = new JSONObject();
                    o.put("id", it.optString("id", ""));
                    o.put("name", it.optString("name", it.optString("id", "")));
                    o.put("openTime", it.optString("openTime",
                            it.optString("startTime", it.optString("beginTime", ""))));
                    items.add(o);
                }
            }
            if (items.isEmpty()) {
                sb.append("勾选商品未出现在秒杀列表中或已无货: ").append(checkedIds).append('\n');
                finish(ctx, sb, t0, "rh_cainiao_seckill.txt");
                return sb.toString();
            }
            sb.append("[1] 目标 ").append(items.size()).append(" 项，")
                    .append(RhGrab.DEFAULT_THREADS).append(" 线程待命\n");
            for (JSONObject it : items) {
                sb.append("  ▸ ").append(it.optString("name")).append(" (id=")
                        .append(it.optString("id")).append(") 开抢: ")
                        .append(it.optString("openTime", "立即")).append('\n');
            }
            // 2. 到点多线程抢购（grabBatch 内部等点 + MAX_TRY 连发；SOLD_OUT/ALREADY 即停）
            RhGrab.GrabResult gr = RhGrab.grabBatch(
                    TAG_CAINIAO_SECKILL_BUY, CAND_CAINIAO_SECKILL_BUY,
                    items, RhGrab.DEFAULT_THREADS, 0);
            sb.append("[2] ").append(gr.summary()).append('\n');
            for (String d : gr.detail) sb.append("  ").append(d).append('\n');
        } catch (Throwable t) {
            sb.append("! 秒杀抢购异常: ").append(t).append('\n');
        }
        finish(ctx, sb, t0, "rh_cainiao_seckill.txt");
        return sb.toString();
    }

    /**
     * socket 指令分发（v1.3.0 UI 磁贴触发用）：
     * CAINIAO find|task|lottery|mall|seckill —— 未知参数给用法说明
     */
    public static String dispatch(Context ctx, String fn) {
        if (fn == null) fn = "";
        switch (fn.trim()) {
            case "find": return findAndClaim(ctx);
            case "task": return runTasks(ctx);
            case "lottery": return lottery(ctx);
            case "mall": return mallList(ctx);
            case "seckill": return seckillList(ctx);
            default:
                return "用法：CAINIAO find|task|lottery|mall|seckill\n"
                        + "  find     找裹酱 + 一键领取\n"
                        + "  task     赚裹酱任务自动完成+领取\n"
                        + "  lottery  裹酱积分夺宝\n"
                        + "  mall     裹酱商城商品列表\n"
                        + "  seckill  今日秒杀列表";
        }
    }

    /**
     * 5. 汇总四个落盘报告（找裹酱 / 赚裹酱任务 / 夺宝 / 秒杀抢购）为一段文本，
     * 同时写 rh_cainiao_all.txt 供 UI 一键查看。
     */
    public static String readAllReports() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("📚 菜鸟模块报告汇总 ").append(now()).append('\n');
            String[] names = {
                    "rh_cainiao_find.txt",
                    "rh_cainiao_task.txt",
                    "rh_cainiao_lottery.txt",
                    "rh_cainiao_seckill.txt",
            };
            String[] labels = {"找裹酱", "赚裹酱任务", "裹酱夺宝", "秒杀抢购"};
            int any = 0;
            for (int i = 0; i < names.length; i++) {
                String body = readCacheFile(names[i]);
                sb.append("──────── ").append(labels[i]).append(" ────────\n");
                if (body == null || body.trim().isEmpty()) {
                    sb.append("（暂无记录）\n\n");
                } else {
                    any++;
                    sb.append(body.trim()).append('\n');
                    sb.append('\n');
                }
            }
            if (any == 0) sb.append("尚无任何菜鸟功能运行记录\n");
            // 汇总落盘
            try {
                writeCache(FishMtopHook.appCtx, "rh_cainiao_all.txt", sb.toString());
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            sb.append("汇总异常: ").append(t).append('\n');
        }
        return sb.toString();
    }

    /* ==================== 三级接口解析 ==================== */

    /**
     * 三级解析（照抄 RhExchange.resolve）：
     *   1) 账本模板 RhProtoBook.templateFor(tag)
     *   2) 进程内缓存 RESOLVED（tag -> api@version）
     *   3) 候选逐个探测：非 FAIL_SYS_API_NOT_FOUNDED 且 items 非空即命中，缓存
     * 返回 {api, version, data, source} 或 null。
     */
    private static JSONObject resolve(Context ctx, String tag, String[] candidates, String fallbackData) {
        // 1) 协议账本模板（用户在菜鸟 APP 手动做一次即学会，最高优先）
        JSONObject tpl = RhProtoBook.templateFor(tag);
        if (tpl != null) {
            try {
                tpl.put("source", "learn");
            } catch (Throwable ignored) {
            }
            return tpl;
        }
        // 2) 进程内探测缓存
        String hit = RESOLVED.get(tag);
        if (hit != null) {
            String[] av = hit.split("@");
            try {
                JSONObject out = new JSONObject();
                out.put("api", av[0]);
                out.put("version", av.length > 1 ? av[1] : "1.0");
                out.put("data", fallbackData);
                out.put("source", "probe");
                return out;
            } catch (Throwable ignored) {
            }
        }
        // 3) 候选逐个探测
        for (String cand : candidates) {
            if (cand == null) continue;
            JSONObject r = callApi(ctx, cand, "1.0", "{}", "探测 " + tag, 8000);
            if (r == null) continue;
            String ret = firstRet(r);
            if (ret == null || ret.contains("FAIL_SYS_API_NOT_FOUNDED")
                    || ret.contains("FAIL_SYS_TRAFFIC_LIMIT")) {
                continue; // 接口不存在（或限流，下一个）
            }
            // 附加校验：ret 存在但货物列表为空壳的候选跳过（防误命中导航类接口）
            List<JSONObject> pi = RhExchange.extractItems(r);
            if (pi.isEmpty()) {
                log("[cainiao] probe " + cand + " ret=" + ret + " items=0 (skip)");
                continue;
            }
            String v = String.valueOf(r.opt("v"));
            if (v == null || v.equals("null") || v.length() == 0) v = "1.0";
            RESOLVED.put(tag, cand + "@" + v);
            log("[cainiao] probe resolved " + tag + " -> " + cand + " v" + v
                    + " (" + ret + ") items=" + pi.size());
            try {
                JSONObject out = new JSONObject();
                out.put("api", cand);
                out.put("version", v);
                out.put("data", "{}");
                out.put("source", "probe");
                return out;
            } catch (Throwable ignored) {
            }
        }
        log("[cainiao] resolve FAILED for " + tag + "（无模板且候选全灭——请在菜鸟 APP 手动做一次该动作让模块学会）");
        return null;
    }

    /* ==================== 直调通道 ==================== */

    /**
     * 进程内直调一个 mtop 接口并等待响应落盘。
     * RhExchange.callApi 为 private static 不可复用，这里照抄 RhPondTask.callAndWait：
     * 先删旧响应文件再发请求（连续调同一接口时避免读到上一次的旧响应）。
     */
    private static JSONObject callApi(Context ctx, String api, String ver,
                                      String dataJson, String tag, long timeoutMs) {
        try {
            if (ctx == null) {
                Context c = FishMtopHook.appCtx;
                if (c != null) ctx = c;
            }
            if (ctx == null) return null;
            String tail = api.substring(api.lastIndexOf('.') + 1);
            File f = new File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json");
            try {
                if (f.exists()) f.delete();
            } catch (Throwable ignored) {
            }
            long t0 = System.currentTimeMillis();
            boolean sent = ApiDirect.send(ctx.getClassLoader(), api, ver, dataJson);
            if (!sent) {
                log("[cainiao] direct send failed: " + api);
                return null;
            }
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(250);
                if (f.exists() && f.lastModified() >= t0 && f.length() > 0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    String body = new String(b, "UTF-8");
                    try {
                        JSONObject j = new JSONObject(body);
                        log("[cainiao] " + tag + " -> " + firstRet(j));
                        return j;
                    } catch (Throwable e) {
                        log("[cainiao] " + tag + " resp not json: " + brief(body));
                        return null;
                    }
                }
            }
            log("[cainiao] timeout: " + tag + " (" + api + ")");
            return null;
        } catch (Throwable t) {
            log("[cainiao] callApi " + api + " err: " + t);
            return null;
        }
    }

    /* ==================== 工具 ==================== */

    private static String now() {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss",
                    java.util.Locale.CHINA).format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void finish(Context ctx, StringBuilder sb, long t0, String name) {
        sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000).append("s\n");
        try {
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(sb.toString());
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[cainiao] write report fail: " + t);
        }
        RhFileLog.write(sb.toString());
    }

    /** 读 external cache 下的报告/缓存文件（不存在返回 null） */
    private static String readCacheFile(String name) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return null;
            File f = new File(c.getExternalCacheDir(), name);
            if (!f.exists() || f.length() == 0) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            return new String(b, "UTF-8");
        } catch (Throwable t) {
            RhFileLog.write("[cainiao] read " + name + " fail: " + t);
            return null;
        }
    }

    /** 从响应里取服务端时间校准本地钟（消除设备时钟漂移；供秒杀到点抢购用） */
    private static void syncClockFrom(JSONObject resp) {
        try {
            if (resp == null) return;
            String st = resp.optString("systemTime", null);
            if (st == null || st.isEmpty()) {
                JSONObject d = resp.optJSONObject("data");
                if (d != null) st = d.optString("systemTime", null);
            }
            if (st == null || st.isEmpty()) {
                JSONObject d = resp.optJSONObject("data");
                if (d != null) st = d.optString("serverTime", null);
            }
            if (st != null && !st.isEmpty()) RhGrab.syncClock(st);
        } catch (Throwable ignored) {
        }
    }

    /** 任务数组查找：依次试 taskList/missionList/tasks/data（list）/data 自身 */
    private static JSONArray findTaskArray(JSONObject resp) {
        try {
            JSONObject d = resp.optJSONObject("data");
            String[] keys = {"taskList", "missionList", "tasks", "list", "taskListV2", "data"};
            for (JSONObject scope : new JSONObject[]{resp, d}) {
                if (scope == null) continue;
                for (String k : keys) {
                    JSONArray a = scope.optJSONArray(k);
                    if (a != null && a.length() > 0) return a;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 可领状态判定：AWARD / status=2 / rewardStatus 可领 / buttonText 含"领" */
    private static boolean isAwardState(JSONObject t) {
        try {
            for (String k : new String[]{"status", "taskStatus", "idleTaskStatus", "rewardStatus"}) {
                String v = t.optString(k, "");
                if ("AWARD".equals(v) || "COMPLETE".equals(v) || "FINISHED".equals(v)) return true;
                if ("2".equals(v)) return true;
            }
            String btn = t.optString("buttonText", t.optString("actionText", ""));
            if (btn.contains("领")) return true;
            if (t.optBoolean("canReceive", false) || t.optBoolean("canAward", false)) return true;
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 进行中（未完成）状态判定：ACCEPTED / DOING / status=1 */
    private static boolean isDoingState(JSONObject t) {
        try {
            for (String k : new String[]{"status", "taskStatus", "idleTaskStatus"}) {
                String v = t.optString(k, "");
                if ("ACCEPTED".equals(v) || "DOING".equals(v) || "PROCESSING".equals(v)
                        || "1".equals(v)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 按优先级从对象里取第一个非空 id（兼容各期字段命名漂移） */
    private static String pickId(JSONObject o, String... keys) {
        for (String k : keys) {
            String v = o.optString(k, null);
            if (v != null && v.length() > 0 && !v.equals("null")) return v;
        }
        return null;
    }

    /** 从领奖响应里提取积分（coin/point/guajiang/amount 多命名） */
    private static int extractCoin(JSONObject resp) {
        try {
            JSONObject d = resp.optJSONObject("data");
            for (JSONObject scope : new JSONObject[]{resp, d}) {
                if (scope == null) continue;
                for (String k : new String[]{"coin", "point", "points", "guajiang",
                        "guajiangNum", "coinNum", "amount", "rewardCoin", "totalCoin"}) {
                    if (scope.has(k)) {
                        int n = optInt(scope.optString(k, "0"), 0);
                        if (n > 0) return n;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return 0;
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

    private static String firstRet(JSONObject resp) {
        if (resp == null) return null;
        JSONArray ret = resp.optJSONArray("ret");
        return ret != null && ret.length() > 0 ? ret.optString(0) : String.valueOf(resp.opt("ret"));
    }

    private static String brief(String body) {
        if (body == null) return "无响应";
        return body.length() > 200 ? body.substring(0, 200) + "..." : body;
    }

    private static String errJson(String msg) {
        try {
            JSONObject o = new JSONObject();
            o.put("error", msg);
            o.put("items", new JSONArray());
            return o.toString();
        } catch (Throwable t) {
            return "{\"error\":\"" + msg + "\",\"items\":[]}";
        }
    }

    private static void writeCache(Context ctx, String name, String content) {
        try {
            File f = new File(ctx.getExternalCacheDir(), name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    private static void log(String msg) {
        try {
            de.robv.android.xposed.XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
