package caiyu.app;

import android.content.Context;
import android.content.Intent;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * v1.3.0 菜鸟 APP 功能模块引擎（RhCainiao）：
 * 跨进程借壳中继——引擎跑在闲鱼进程内（经 27715 socket 受 UI 调度），但菜鸟侧请求必须
 * 由菜鸟进程自己用其自有协议栈签名发出，因此所有菜鸟 mtop 走「借壳」：
 *   向 com.cainiao.wireless 主进程广播 MTOP_CALL（mode=hijack）设置其 pendingInvoke，
 *   菜鸟进程下一次自然 mtop 请求被改写为目标 api，响应落盘到【菜鸟私有 external cache】，
 *   闲鱼侧经 su cat 跨 App 读取。核心能力：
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
 * 菜鸟侧接口名按淘系菜鸟 mtop 常见形态预置；真机抓到后一律以账本模板优先，候选表仅作兜底。
 */
public final class RhCainiao {

    /** v1.3.9 菜鸟商品接口兜底候选(不依赖协议账本是否学到) */
    public static final String[] FALLBACK_MALL_APIS = {
            "mtop.cainiao.cc.mall.goods.list",
            "mtop.cainiao.cnactivitycenter.v2.mall.goods.list.cn" };
    public static final String[] FALLBACK_SECKILL_APIS = {
            "mtop.cainiao.cc.seckill.list",
            "mtop.cainiao.cnactivitycenter.v2.seckill.list.cn" };

    /** v1.3.9 菜鸟商品接口两套(原生 cc 栈 / 活动中心 cn 栈), 一套失败自动换另一套 */
    /** 依次尝试两个接口名, 取先成功的 */
    private static String tryShopApis(Context ctx, String api1, String api2, String data) {
        String r = null;
        try { r = ApiDirect.sendWaitDirect(ctx.getClassLoader(), api1, "1.0", data, 12000L); } catch (Throwable ignored) { }
        if (r != null && r.length() > 40 && !r.contains("FAIL_SYS") && r.contains("\"items\"")) return r;
        try { r = ApiDirect.sendWaitDirect(ctx.getClassLoader(), api2, "1.0", data, 12000L); } catch (Throwable ignored) { }
        return r;
    }

    public static final String ALT_MALL_GOODS_API = "mtop.cainiao.cnactivitycenter.v2.mall.goods.list.cn";
    public static final String ALT_SECKILL_LIST_API = "mtop.cainiao.cnactivitycenter.v2.seckill.list.cn";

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
    // CN_MALL_PAGE_API: 裹酱商城/秒杀列表的真实数据源(菜鸟进程官方响应 27KB)
    //   旧的 mtop.cainiao.guajiang.mall.seckill.list 回 FAIL_SYS_API_NOT_FOUNDED(接口不存在)
    private static final String[] CAND_CAINIAO_FIND = {
            "mtop.cainiao.guoguo.user.todo.task.expose.cn",
            "mtop.cainiao.pcs.packageservice.querypackagedynlist.cn",
            "mtop.cainiao.cnactivitycenter.v2.feeds.rewardv2.cn", // Observed 实抓（bizCode packageStar）
            "mtop.cainiao.cnactivitycenter.v2.feeds.reward.cn",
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
            "mtop.cainiao.guoguo.user.todo.task.click.cn",
            "mtop.cainiao.guoguo.ads.click.reply.cn",
            "mtop.cainiao.cnactivitycenter.v2.reward.collect.cn",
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
            "mtop.cainiao.cnactivitycenter.common.task.querytaskandprogress.cn",
            "mtop.cnactivitycenter.common.task.querytaskandprogress.cn",
            // v1.3.4 抓包实证（19:38 喂小鸟 H5）：任务完成真身 = stealgj.finishtask.fixedtime
            // （data:{} 回放即触发，SUCCESS result:true）。列表数据由 longquan place 页面承载。
            "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn",
            "mtop.cainiao.cnactivitycenter.v2.task.list.cn",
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
            "mtop.cainiao.interact.sdk.gateway.guojiang.cn",
            "mtop.cainiao.cncreditmarket.stealgj.finishtask.fixedtime.cn",
            "mtop.cainiao.cnactivitycenter.v2.task.trigger.cn",
            "mtop.cainiao.guajiang.task.trigger",
            "mtop.cainiao.cc.task.trigger",
            "mtop.cainiao.guajiang.task.finish",
            "mtop.cainiao.guajiang.task.complete",
            "mtop.cainiao.guajiang.task.report",
            "mtop.cainiao.ink.task.trigger",
    };

    /** 赚裹酱任务领奖候选 */
    private static final String[] CAND_CAINIAO_TASK_AWARD = {
            "mtop.cncreditmarket.task.getaward.cn",
            "mtop.cainiao.cnactivitycenter.v2.task.award.cn",
            "mtop.cainiao.guajiang.task.award",
            "mtop.cainiao.cc.task.award",
            "mtop.cainiao.guajiang.task.reward",
            "mtop.cainiao.guajiang.task.receive",
            "mtop.cainiao.ink.task.award",
    };

    /** 裹酱积分夺宝（抽奖/投注）列表候选 */
    private static final String[] CAND_CAINIAO_LOTTERY = {
            "mtop.cainiao.cnactivitycenter.v2.lottery.list.cn",
            "mtop.cainiao.guajiang.lottery.list",
            "mtop.cainiao.cc.lottery.list",
            "mtop.cainiao.guajiang.treasure.list",
            "mtop.cainiao.guajiang.duobao.list",
            "mtop.cainiao.ink.lottery.list",
            "mtop.cainiao.guajiang.lottery.home",
    };

    /** 裹酱积分夺宝投注/抽奖下单候选 */
    private static final String[] CAND_CAINIAO_LOTTERY_BET = {
            "mtop.cainiao.cnactivitycenter.v2.lottery.bet.cn",
            "mtop.cainiao.guajiang.lottery.bet",
            "mtop.cainiao.cc.lottery.bet",
            "mtop.cainiao.guajiang.lottery.draw",
            "mtop.cainiao.guajiang.duobao.bet",
            "mtop.cainiao.ink.lottery.bet",
            "mtop.cainiao.guajiang.lottery.join",
    };

    /** 裹酱商城商品列表候选 */
    private static final String[] CAND_CAINIAO_MALL = {
            "mtop.com.cainiao.longquan.place.getpageresourcecontent.cn",
            "mtop.cainiao.cnactivitycenter.v2.mall.goods.list.cn",
            "mtop.cainiao.guajiang.mall.goods.list",
            "mtop.cainiao.cc.mall.goods.list",
            "mtop.cainiao.guajiang.shop.goods.list",
            "mtop.cainiao.guajiang.mall.list",
            "mtop.cainiao.ink.mall.goods.list",
            "mtop.cainiao.guajiang.mall.page",
    };

    /** 今日秒杀列表候选 */
    private static final String[] CAND_CAINIAO_SECKILL = {
            "mtop.cncreditmarket.seckill.detail.cn",
            "mtop.cainiao.cnactivitycenter.v2.seckill.list.cn",
            "mtop.cainiao.guajiang.seckill.list",
            "mtop.cainiao.cc.seckill.list",
            "mtop.cainiao.app.e2e.engine.page.fetch",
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
        // v1.3.7 自动链路: 先试 taskKey 链路(服务端要求 taskKey), 失败再走原流程
        try {
            String auto = RhAutoFlow.findAndClaim(ctx);
            if (auto != null && auto.contains("taskKey")) return auto;
        } catch (Throwable ignored) {
        }
        return findAndClaimLegacy(ctx);
    }

    /** 原找裹酱流程(保留) */
    private static String findAndClaimLegacy(Context ctx) {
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
            // v1.3.4 抓包实证（19:38 喂小鸟 H5 签到/任务）：任务完成真身 = stealgj.finishtask.fixedtime
            // （data={} 回放即完成一次任务得裹酱，SUCCESS result:true；confirmed 已入账本）。
            // 旧"列表→触发→领取"三段链路依赖的列表接口（guajiang.task.page 等）服务端已下线。
            JSONObject rs = resolve(ctx, TAG_CAINIAO_TASK_TRIGGER, CAND_CAINIAO_TASK_TRIGGER, "{}");
            if (rs == null) {
                sb.append("[1] 任务完成接口未解析（先在菜鸟 APP 打开一次喂小鸟/赚裹酱页让模块学会）\n");
                finish(ctx, sb, t0, "rh_cainiao_task.txt");
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            sb.append("[1] 任务完成接口: ").append(api).append('\n');
            int ok = 0, skip = 0;
            StringBuilder detail = new StringBuilder();
            // 最多完成 10 次（防频控；每次间隔 1.2s）
            for (int i = 0; i < 10; i++) {
                JSONObject resp = callApi(ctx, api, ver,
                        RhProtoBook.replayData(rs.optString("data", "{}"), null),
                        "赚裹酱任务#" + (i + 1), REQ_TIMEOUT_MS);
                if (resp == null) { detail.append("  #").append(i + 1).append(" 无响应，中止\n"); break; }
                String ret = firstRet(resp);
                if (ret != null && ret.contains("SUCCESS")) {
                    boolean done = resp.optJSONObject("data") != null
                            && resp.optJSONObject("data").optBoolean("result", false);
                    if (done) { ok++; detail.append("  #").append(i + 1).append(" 完成 ✓\n"); }
                    else { skip++; detail.append("  #").append(i + 1).append(" 今日已达上限，停止\n"); break; }
                } else {
                    detail.append("  #").append(i + 1).append(" ").append(ret).append('\n');
                    if (ret != null && (ret.contains("FAIL_SYS_TRAFFIC_LIMIT") || ret.contains("NOT_FOUNDED"))) break;
                    skip++;
                }
                try { Thread.sleep(1200); } catch (InterruptedException ignored) { }
            }
            sb.append("[2] 完成任务 ").append(ok).append(" 次，停止/上限 ").append(skip).append(" 次\n");
            sb.append(detail);
            finish(ctx, sb, t0, "rh_cainiao_task.txt");
            return sb.toString();
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
            finish(ctx, sb, t0, "rh_cainiao_task.txt");
            return sb.toString();
        }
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
            if (rs == null) {
                // v1.3.9 账本未学到时用候选接口兜底
                for (String cand : FALLBACK_MALL_APIS) {
                    try {
                        String raw = ApiDirect.sendWaitDirect(ctx.getClassLoader(), cand, "1.0", "{}", 12000L);
                        if (raw != null && raw.length() > 40 && raw.contains("\"items\"")) {
                            JSONObject o = new JSONObject();
                            o.put("api", cand);
                            o.put("version", "1.0");
                            o.put("data", "{}");
                            rs = o;
                            break;
                        }
                    } catch (Throwable ignored) { }
                }
            }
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
            if (rs == null) {
                // v1.3.9 账本未学到时用候选接口兜底
                for (String cand : FALLBACK_SECKILL_APIS) {
                    try {
                        String raw = ApiDirect.sendWaitDirect(ctx.getClassLoader(), cand, "1.0", "{}", 12000L);
                        if (raw != null && raw.length() > 40 && raw.contains("\"items\"")) {
                            JSONObject o = new JSONObject();
                            o.put("api", cand);
                            o.put("version", "1.0");
                            o.put("data", "{}");
                            rs = o;
                            break;
                        }
                    } catch (Throwable ignored) { }
                }
            }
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
        syncCainiaoLearned();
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
    /** su cat 菜鸟进程的 cache 文件(菜鱼 App 读不到别的 App 的 Android/data) */
    private static String readCainiaoCache(String name) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "su", "-c",
                    "cat /storage/emulated/0/Android/data/com.cainiao.wireless/cache/" + name});
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String ln;
            while ((ln = r.readLine()) != null) sb.append(ln).append('\n');
            p.waitFor();
            String s = sb.toString();
            return s.trim().isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String readAllReports() {
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("📚 菜鸟模块报告汇总 ").append(now()).append('\n');
            // v1.3.6 只取菜鸟进程产出的报告(闲鱼进程写的同名文件混了闲鱼内容)
            String[] names = {
                    "rh_cainiao_find.txt",
                    "rh_cainiao_task.txt",
                    "rh_cainiao_lottery.txt",
                    "rh_cainiao_seckill.txt",
            };
            boolean cainiaoProc = "com.cainiao.wireless".equals(
                    FishMtopHook.appCtx == null ? "" : FishMtopHook.appCtx.getPackageName());
            String[] labels = {"找裹酱", "赚裹酱任务", "裹酱夺宝", "秒杀抢购"};
            int any = 0;
            for (int i = 0; i < names.length; i++) {
                String body = cainiaoProc ? readCacheFile(names[i])
                        : readCainiaoCache(names[i]);
                sb.append("──────── ").append(labels[i]).append(" ────────\n");
                if (body == null || body.trim().isEmpty()) {
                    sb.append("（暂无记录）\n\n");
                } else {
                    any++;
                    sb.append(body.trim()).append('\n');
                    sb.append('\n');
                }
            }
            // v1.3.5 菜鸟进程内直调引擎的真实报告（rh_native_task.txt 在菜鸟 cache，su cat 读取）
            sb.append("──────── 进程内直调任务 ────────\n");
            try {
                Process p = Runtime.getRuntime().exec(new String[]{
                        "su", "-c",
                        "cat /storage/emulated/0/Android/data/com.cainiao.wireless/cache/rh_native_task.txt"});
                java.io.BufferedReader r = new java.io.BufferedReader(
                        new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
                StringBuilder nb = new StringBuilder();
                String ln;
                while ((ln = r.readLine()) != null) nb.append(ln).append('\n');
                p.waitFor();
                if (nb.toString().trim().isEmpty()) {
                    sb.append("（暂无记录——菜鸟进程内引擎尚未运行）\n");
                } else {
                    any++;
                    sb.append(nb.toString().trim()).append('\n');
                }
            } catch (Throwable t) {
                sb.append("（读取失败: ").append(t.getMessage()).append("）\n");
            }
            sb.append('\n');
            if (any == 0) sb.append("尚无任何菜鸟功能运行记录\n");
            // 汇总落盘(进程内 cache + 公共目录, 菜鱼 App 读公共目录那份)
            try {
                writeCache(FishMtopHook.appCtx, "rh_cainiao_all.txt", sb.toString());
            } catch (Throwable ignored) {
            }
            try {
                java.io.File dir = new java.io.File(
                        android.os.Environment.getExternalStorageDirectory(), "Download");
                if (!dir.exists()) dir.mkdirs();
                java.io.FileWriter w = new java.io.FileWriter(
                        new java.io.File(dir, "rh_cainiao_all.txt"), false);
                w.write(sb.toString());
                w.close();
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            sb.append("汇总异常: ").append(t).append('\n');
        }
        return sb.toString();
    }

    /* ==================== 三级接口解析 ==================== */

    private static volatile boolean syncedBook = false;

    /**
     * v1.3.0 跨进程学习回拉（每进程一次）：
     * 菜鸟借壳调用时，菜鸟进程内 FishMtopHook.onRequest/onResponse 会把菜鸟侧接口
     * 模板写进【菜鸟私有缓存】的 rh_learn.json；本引擎跑在闲鱼进程里，templateFor
     * 读的是【闲鱼】的 rh_learn.json —— 两份账本互不相通。
     * 这里用 su cat 把菜鸟侧账本拉过来合并进闲鱼侧账本，闭合自动抓包学习闭环。
     */
    private static void syncCainiaoLearned() {
        if (syncedBook) return;
        synchronized (RhCainiao.class) {
            if (syncedBook) return;
            syncedBook = true;
            try {
                String path = CAINIAO_CACHE_DIR + "/rh_learn.json";
                String json = readCainiaoCacheViaSu(path);
                if (json != null && json.length() > 0) {
                    RhProtoBook.mergeExternalJson(json);
                } else {
                    log("[cainiao] syncCainiaoLearned: cainiao book absent (will learn on demand)");
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 三级解析（照抄 RhExchange.resolve）：
     *   1) 账本模板 RhProtoBook.templateFor(tag)
     *   2) 进程内缓存 RESOLVED（tag -> api@version）
     *   3) 候选逐个探测：非 FAIL_SYS_API_NOT_FOUNDED 且 items 非空即命中，缓存
     * 返回 {api, version, data, source} 或 null。
     */
    private static JSONObject resolve(Context ctx, String tag, String[] candidates, String fallbackData) {
        // 先把菜鸟进程自学的模板并入本进程账本，否则 templateFor 永远读不到菜鸟侧抓到的接口
        syncCainiaoLearned();
        // 1) 协议账本模板（用户在菜鸟 APP 手动做一次即学会，最高优先）
        JSONObject tpl = RhProtoBook.templateFor(tag);
        // v1.3.2 tag 兜底：模板可能被误打成别的 tag——按候选 api 名直取（api 名即强语义）
        if (tpl == null) {
            for (String cand : candidates) {
                tpl = RhProtoBook.templateByApiAny(cand);
                if (tpl != null) break;
            }
        }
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
            // v1.3.0 固化探测结果：写进闲鱼侧账本，重启后 tier-1 直接命中，免去重复借壳探测
            RhProtoBook.recordExternal(cand, v, "{}", tag);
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
     * 跨进程借壳调用一个菜鸟侧 mtop 接口：
     *   1) 向 com.cainiao.wireless 主进程广播 MTOP_CALL（mode=hijack）设置其 pendingInvoke；
     *   2) 菜鸟进程内下一次自然 mtop 请求（feeds/资源页等后台轮询）被改写为目标 api/version/data，
     *      并以菜鸟自身协议栈签名发送，响应落盘到【菜鸟自己的 external cache】；
     *   3) 闲鱼侧（运行本引擎的进程）无权读菜鸟私有目录，改用 su cat 跨 App 读取该响应文件。
     *
     * 为什么不用 ApiDirect：ApiDirect 直连的是闲鱼自有协议栈（com.taobao.idlefish.xmc），
     * 在菜鸟进程里 class 不存在会直接返回 false，所以菜鸟请求必须“借壳”在菜鸟进程内发出。
     */
    static final String CAINIAO_PKG = "com.cainiao.wireless";
    private static final String CAINIAO_CACHE_DIR =
            "/storage/emulated/0/Android/data/" + CAINIAO_PKG + "/cache";

    /**
     * v1.3.3 跨模块中继入口：包裹星球（RhParcel）/ 金豆兑换（RhRedPacket）等菜鸟域
     * 玩法经此走借壳通道（原 callApi 是私有——这两模块此前全按闲鱼域探测，必然 404）。
     */
    public static JSONObject callApiRelay(Context ctx, String api, String ver,
                                          String dataJson, String tag, long timeoutMs) {
        return callApi(ctx, api, ver, dataJson, tag, timeoutMs);
    }

    /** v1.3.3 借壳单飞锁：pending 是单槽位，多个调用方并发广播会互相覆盖/读到对方的响应文件。 */
    private static final Object RELAY_LOCK = new Object();

    private static JSONObject callApi(Context ctx, String api, String ver,
                                      String dataJson, String tag, long timeoutMs) {
        synchronized (RELAY_LOCK) {
            return callApiLocked(ctx, api, ver, dataJson, tag, timeoutMs);
        }
    }

    private static JSONObject callApiLocked(Context ctx, String api, String ver,
                                            String dataJson, String tag, long timeoutMs) {
        try {
            if (ctx == null) {
                Context c = FishMtopHook.appCtx;
                if (c != null) ctx = c;
            }
            if (ctx == null) return null;
            final String tail = api.substring(api.lastIndexOf('.') + 1);
            final String cainiaoRespPath = CAINIAO_CACHE_DIR + "/rh_resp_" + api + ".json";

            // 1) 清掉菜鸟侧旧响应，避免读到上一轮残留
            execSu("rm -f '" + cainiaoRespPath + "'");

            // 2) 借壳：只投给菜鸟主进程（setPackage），避免污染闲鱼进程自己的 pendingInvoke。
            //    v1.3.2：发广播前确保菜鸟进程活着（死了先 su 拉起等就绪），否则广播进黑洞全超时
            if (!ensureCainiaoAlive()) {
                log("[cainiao] host process not available, skip " + tag);
                return null;
            }
            Intent hijack = new Intent(FishMtopHook.ACTION_MTOP_CALL);
            hijack.setPackage(CAINIAO_PKG);
            hijack.putExtra("api", api);
            hijack.putExtra("version", ver == null ? "1.0" : ver);
            hijack.putExtra("data", dataJson == null ? "{}" : dataJson);
            hijack.putExtra("mode", "hijack");
            ctx.sendBroadcast(hijack);
            log("[cainiao] hijack broadcast sent -> " + api + " (waiting cainiao natural request)");

            // 3) 轮询菜鸟私有目录（su 读取），出现新内容即解析。
            //    v1.3.3：探测超时 12s——锁内串行不能拖太久（阻塞缓存调度）；
            //    载体就绪时单个请求 1-3s 即回，冷启动由 ensureCainiaoAlive 预热承担。
            long effTimeout = Math.max(Math.min(timeoutMs, 12_000L), 6_000L);
            long deadline = System.currentTimeMillis() + effTimeout;
            while (System.currentTimeMillis() < deadline) {
                Thread.sleep(500);
                String body = readCainiaoCacheViaSu(cainiaoRespPath);
                if (body != null && body.length() > 0) {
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
            log("[cainiao] timeout: " + tag + " (" + api + ") eff=" + effTimeout + "ms");
            return null;
        } catch (Throwable t) {
            log("[cainiao] callApi " + api + " err: " + t);
            return null;
        }
    }

    /** 通过 su 读取菜鸟私有缓存（闲鱼进程无跨 App 读权限） */
    private static String readCainiaoCacheViaSu(String path) {
        try {
            String[] out = suExec(new String[]{"su", "-c", "cat '" + path + "'"});
            String r = out == null ? null : out[0];
            return (r != null && r.length() > 0) ? r : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String[] suExec(String[] cmd) {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(cmd);
            boolean done = p.waitFor(12, java.util.concurrent.TimeUnit.SECONDS);
            if (!done) {
                p.destroy();
                return new String[]{null, "su 等待超时"};
            }
            String o = readAll(p.getInputStream());
            String e = readAll(p.getErrorStream());
            if (o != null && o.length() > 0) return new String[]{o, null};
            return new String[]{null, e};
        } catch (Throwable t) {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
            return new String[]{null, String.valueOf(t)};
        }
    }

    private static void execSu(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            p.waitFor(12, java.util.concurrent.TimeUnit.SECONDS);
            try { p.destroy(); } catch (Throwable ignored) { }
        } catch (Throwable ignored) {
        }
    }

    private static String readAll(java.io.InputStream is) throws java.io.IOException {
        java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(is));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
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
        String stamped = RhFileLog.stampLines(sb.toString());
        try {
            java.io.File f = new java.io.File(ctx.getExternalCacheDir(), name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(stamped);
            w.close();
        } catch (Throwable t) {
            RhFileLog.write("[cainiao] write report fail: " + t);
        }
        RhFileLog.write(stamped);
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

    /* ==================== 自动跑 + 保活（由闲鱼主进程引擎触发） ==================== */

    private static void sleepSafe(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    /**
     * 菜鸟自动跑（由闲鱼主进程 autoRunDaily 调用）：周期性驱动 find+task，
     * 内部走 dispatch → 跨进程借壳广播进菜鸟进程，不依赖菜鸟前台。
     */
    public static void autoRunDaily(final Context ctx) {
        try {
            // 仅主进程
            String proc = null;
            try {
                proc = (String) android.app.Application.class.getMethod("getProcessName").invoke(null);
            } catch (Throwable ignored) { }
            if (proc != null && proc.contains(":")) return;

            int intervalMin = 240;
            try {
                ConfigManager cfg = ConfigManager.load();
                if (cfg != null && !cfg.cainiaoOn) {
                    log("[cainiao-auto] disabled by config (cainiaoOn=false)");
                    return;
                }
                if (cfg != null) intervalMin = cfg.cainiaoIntervalMin;
            } catch (Throwable t) {
                log("[cainiao-auto] config read fail, use default: " + t);
            }
            final long intervalMs = Math.max(1, intervalMin) * 60000L;

            new Thread(new Runnable() {
                @Override
                public void run() {
                    sleepSafe(60000L); // 等闲鱼/菜鸟 mtop 通道热
                    while (true) {
                        try {
                            autoWake(ctx); // 保活：确保菜鸟进程在跑（不前台）
                            sleepSafe(3000L);
                            // v1.3.1 每轮重读配置：首页磁贴开关（cainiaoFindOn/cainiaoTaskOn）即时生效
                            boolean findOn = true, taskOn = true;
                            try {
                                ConfigManager c = ConfigManager.load();
                                if (c != null) {
                                    findOn = c.cainiaoFindOn;
                                    taskOn = c.cainiaoTaskOn;
                                }
                            } catch (Throwable ignored) { }
                            if (findOn) {
                                log("[cainiao-auto] cycle: find");
                                dispatch(ctx, "find");
                            } else {
                                log("[cainiao-auto] cycle: find skipped (cainiaoFindOn=false)");
                            }
                            sleepSafe(5000L);
                            if (taskOn) {
                                log("[cainiao-auto] cycle: task");
                                dispatch(ctx, "task");
                            } else {
                                log("[cainiao-auto] cycle: task skipped (cainiaoTaskOn=false)");
                            }
                        } catch (Throwable t) {
                            log("[cainiao-auto] cycle err: " + t);
                        }
                        sleepSafe(intervalMs);
                    }
                }
            }, "rh-cainiao-auto").start();
        } catch (Throwable t) {
            log("[cainiao-auto] init fail: " + t);
        }
    }

    /**
     * 菜鸟保活：探测菜鸟进程，死亡则 su 后台拉起（monkey LAUNCHER，随即回后台）。
     * v1.3.2 修复「菜鸟功能完全没运行」：原实现只探测不拉起，菜鸟被杀后借壳广播
     * 发给不存在的进程 → 全部超时、零日志。现进程死亡时自动复活，无需用户干预。
     */
    public static void autoWake(Context ctx) {
        try {
            boolean alive = ensureCainiaoAlive();
            if (alive) {
                log("[cainiao-wake] cainiao process alive, relay ready");
            } else {
                log("[cainiao-wake] cainiao process NOT running — 请在后台打开一次菜鸟（无需前台）以激活借壳");
            }
        } catch (Throwable t) {
            log("[cainiao-wake] err: " + t);
        }
    }

    /**
     * 确保菜鸟进程活着。三级拉起策略（逐级回退）：
     *   1) su monkey（需 root 授权；KSU 收回授权时走失败路径）
     *   2) 引擎进程 startActivity（闲鱼前台/近期前台时合法，零权限）
     *   3) 探测仍失败 → 返回 false（UI 提示用户手动开一次菜鸟）
     * @return true = 已就绪（本来活着或已成功拉起）
     */
    private static boolean ensureCainiaoAlive() {
        if (isCainiaoAlive()) return true;
        log("[cainiao-wake] cainiao dead, broadcasting engine-on...");
        boolean launched = false;
        // v1.3.9 只发广播唤起引擎, 绝不把菜鸟 App 拉到前台
        // (拉前台会触发 MIUI"后台弹出界面"权限页, 且用户可见)
        try {
            Context c = FishMtopHook.appCtx;
            if (c != null) {
                android.content.Intent it = new android.content.Intent("caiyu.MTOP_CALL");
                it.setPackage(CAINIAO_PKG);
                it.putExtra("api", "__ENGINE_ON__");
                c.getApplicationContext().sendBroadcast(it);
                launched = true;
                log("[cainiao-wake] broadcast engine-on sent");
            }
        } catch (Throwable t) {
            log("[cainiao-wake] broadcast fail: " + t);
        }
        if (!launched) return false;
        // 等进程出现并稳定（Application hook 注册借壳 receiver 需要几秒）
        for (int i = 0; i < 10; i++) {
            sleepSafe(2000L);
            if (isCainiaoAlive()) {
                log("[cainiao-wake] cainiao relaunched (wait " + ((i + 1) * 2) + "s)");
                // 再给 hook 装载留 3s（Application attach → receiver armed）
                sleepSafe(3000L);
                return true;
            }
        }
        log("[cainiao-wake] relaunch timeout (20s), cainiao still absent");
        return false;
    }

    private static boolean isCainiaoAlive() {
        // 进程表探测：su 可用走 ps；不可用走 ActivityManager（同 uid 平板 ROM 下可见全部）
        try {
            String[] out = suExec(new String[]{"su", "-c", "ps -ef 2>/dev/null | grep " + CAINIAO_PKG});
            String r = out == null ? null : out[0];
            if (r != null && r.contains(CAINIAO_PKG)) return true;
        } catch (Throwable ignored) {
        }
        // su 失败（未授权/被收回）→ ActivityManager 兜底（能列出大部分包名的进程）
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return false;
            android.app.ActivityManager am = (android.app.ActivityManager)
                    c.getSystemService(Context.ACTIVITY_SERVICE);
            if (am == null) return false;
            for (android.app.ActivityManager.RunningAppProcessInfo pi : am.getRunningAppProcesses()) {
                if (pi != null && pi.processName != null && pi.processName.startsWith(CAINIAO_PKG)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }
}
