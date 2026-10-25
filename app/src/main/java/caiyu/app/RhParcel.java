package caiyu.app;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

/**
 * v1.3.0 包裹星球引擎（RhParcel）：
 *  1. 📦 做任务得碎片（runTasks）：拉任务列表 → ACCEPTED 触发推进 → AWARD 逐个领取碎片
 *  2. 🎁 自动开包裹（openParcel）：次数可配（ConfigManager 有 parcelTimes 字段则用，否则默认 3）
 *  3. 🃏 开启瓜分卡（openShareCard）：瓜分卡开启 / 领取
 *  4. 🖱️ 定时滚动拣碎片（scrollPick）：timeRange 形如 "09:00-21:00"，
 *     到点后台循环「滚动浏览商品 → 点击商品 → 拣取碎片」，intervalMs 为每轮间隔；
 *     时间段判断内部走 RhGrab.nowCn()（服务端校准的北京时间），跨天自动续入
 *  5. 🏪 兑换商店列表（exchangeList）：kind="level"(探索等级兑换)/"order"(下单兑换)/"normal"(普通兑换)
 *     返回 {kind, items:[...]}，列表后面实时显示碎片数量（fragmentCount）
 *  6. ⏰ 三类兑换各自到点多线程抢购（grab）
 *
 * 接口解析三级策略（tag 常量自持，不改 RhProtoBook）：
 *   1) ConfigManager.apiOverrides 手动绑定（最高优先）
 *   2) RhProtoBook 协议账本模板（真机抓到后账本模板优先——用户在闲鱼手动做一次即学会）
 *   3) 候选接口逐个探测（非 FAIL_SYS_API_NOT_FOUNDED 且列表非空即命中，进程内 ConcurrentHashMap 缓存）
 *
 * 请求发送复用 RhPondTask.callAndWait（ApiDirect 直调 + 轮询 rh_resp_<尾段>.json，调用前先 delete 旧文件）；
 * 商品提取复用 RhExchange.extractItems 并剔除 categoryMetadataList 噪声。
 * 全部方法静态、try-catch 兜底不抛异常；仅在闲鱼主进程内被调用。
 */
public final class RhParcel {

    private RhParcel() {}

    /* ==================== tag 常量（自有账本键，风格同 RhProtoBook.TAG_*_EXCHANGE） ==================== */

    /** 做任务得碎片：任务列表 */
    public static final String TAG_PARCEL_TASKS = "parcel.tasks";
    /** 做任务得碎片：触发推进 */
    public static final String TAG_PARCEL_TRIGGER = "parcel.trigger";
    /** 做任务得碎片：领取碎片 */
    public static final String TAG_PARCEL_AWARD = "parcel.award";
    /** 自动开包裹 */
    public static final String TAG_PARCEL_OPEN = "parcel.open";
    /** 开启瓜分卡 */
    public static final String TAG_PARCEL_SHARECARD = "parcel.sharecard";
    /** 后台滚动浏览商品 */
    public static final String TAG_PARCEL_SCROLL = "parcel.scroll";
    /** 滚动中点击商品 */
    public static final String TAG_PARCEL_CLICK = "parcel.click";
    /** 拣取碎片 */
    public static final String TAG_PARCEL_PICK = "parcel.pick";
    /** 兑换商店列表（三类共用；kind 走参数区分） */
    public static final String TAG_PARCEL_EXCHANGE_LIST = "parcel.exchangelist";
    /** 兑换动作 */
    public static final String TAG_PARCEL_EXCHANGE = "parcel.exchange";
    /** 实时碎片数量 */
    public static final String TAG_PARCEL_FRAGMENT = "parcel.fragment";

    /* ==================== 候选接口表（真机抓到后账本模板优先） ==================== */

    /** 做任务得碎片：任务列表（含包裹星球主页身，主页常带任务气泡） */
    private static final String[] CAND_PARCEL_TASKS = {
            "mtop.taobao.idle.parcel.task.list",
            "mtop.taobao.idle.planet.parcel.task.list",
            "mtop.taobao.idle.parcel.planet.task.list",
            "mtop.taobao.idle.parcel.task.query",
            "mtop.taobao.idle.parcel.mission.list",
            "mtop.taobao.idle.parcel.fragment.task.list",
            "mtop.taobao.idle.planet.task.list",
            "mtop.taobao.idle.parcel.home",
    };

    /** 做任务得碎片：触发推进（ACCEPTED → 可领） */
    private static final String[] CAND_PARCEL_TRIGGER = {
            "mtop.taobao.idle.parcel.task.trigger",
            "mtop.taobao.idle.planet.parcel.task.trigger",
            "mtop.taobao.idle.parcel.task.upload",
            "mtop.taobao.idle.parcel.task.do",
            "mtop.taobao.idle.parcel.task.complete",
            "mtop.taobao.idle.parcel.mission.trigger",
            "mtop.taobao.idle.planet.task.trigger",
    };

    /** 做任务得碎片：领取（含闲鱼通用 oliver 领奖身兜底） */
    private static final String[] CAND_PARCEL_AWARD = {
            "mtop.taobao.idle.parcel.task.award",
            "mtop.taobao.idle.planet.parcel.task.award",
            "mtop.taobao.idle.parcel.task.benefit",
            "mtop.taobao.idle.parcel.task.reward",
            "mtop.taobao.idle.parcel.mission.award",
            "mtop.taobao.idle.joy.community.activity.task.award",
            "mtop.taobao.idle.task.getolivertaskbenefit",
    };

    /** 自动开包裹 */
    private static final String[] CAND_PARCEL_OPEN = {
            "mtop.taobao.idle.parcel.open",
            "mtop.taobao.idle.planet.parcel.open",
            "mtop.taobao.idle.parcel.unpack",
            "mtop.taobao.idle.parcel.box.open",
            "mtop.taobao.idle.parcel.package.open",
            "mtop.taobao.idle.parcel.fragment.open",
            "mtop.taobao.idle.parcel.lottery.open",
    };

    /** 开启瓜分卡 */
    private static final String[] CAND_PARCEL_SHARECARD = {
            "mtop.taobao.idle.parcel.share.card",
            "mtop.taobao.idle.parcel.card.open",
            "mtop.taobao.idle.planet.parcel.card",
            "mtop.taobao.idle.parcel.sharecard.open",
            "mtop.taobao.idle.parcel.card.claim",
            "mtop.taobao.idle.parcel.share.card.open",
    };

    /** 后台滚动浏览商品 */
    private static final String[] CAND_PARCEL_SCROLL = {
            "mtop.taobao.idle.parcel.scroll",
            "mtop.taobao.idle.parcel.browse",
            "mtop.taobao.idle.planet.parcel.browse",
            "mtop.taobao.idle.parcel.item.list",
            "mtop.taobao.idle.parcel.goods.list",
            "mtop.taobao.idle.parcel.recommend",
    };

    /** 滚动中点击商品 */
    private static final String[] CAND_PARCEL_CLICK = {
            "mtop.taobao.idle.parcel.item.click",
            "mtop.taobao.idle.planet.parcel.item.click",
            "mtop.taobao.idle.parcel.click",
            "mtop.taobao.idle.parcel.item.visit",
            "mtop.taobao.idle.parcel.browse.click",
    };

    /** 拣取碎片 */
    private static final String[] CAND_PARCEL_PICK = {
            "mtop.taobao.idle.parcel.fragment.pick",
            "mtop.taobao.idle.parcel.fragment.collect",
            "mtop.taobao.idle.planet.parcel.fragment.pick",
            "mtop.taobao.idle.parcel.fragment.receive",
            "mtop.taobao.idle.parcel.pick",
            "mtop.taobao.idle.parcel.fragment.draw",
    };

    /** 兑换商店列表（三类共用；kind 走请求参数区分 tab） */
    private static final String[] CAND_PARCEL_EXCHANGE_LIST = {
            // v1.3.4 抓包实证：包裹星球在【闲鱼】APP（planet.parcel.home 抓包实测），
            // 货架 = pointbank 统一身 + PARCEL_FRAGMENT 码（无需菜鸟借壳）
            "mtop.taobao.idle.point.pointbank.shoppingmall",   // 积分商城统一身（碎片商城码）
            "mtop.taobao.idle.parcel.exchange.list",
            "mtop.taobao.idle.planet.parcel.exchange.list",
            "mtop.taobao.idle.parcel.shop.list",
            "mtop.taobao.idle.parcel.store.list",
            "mtop.taobao.idle.parcel.mall.list",
            "mtop.taobao.idle.parcel.goods.list",
            "mtop.taobao.idle.parcel.fragment.exchange.list",
    };

    /** 兑换动作 */
    private static final String[] CAND_PARCEL_EXCHANGE = {
            "mtop.taobao.idle.parcel.exchange",
            "mtop.taobao.idle.planet.parcel.exchange",
            "mtop.taobao.idle.parcel.shop.exchange",
            "mtop.taobao.idle.parcel.exchange.do",
            "mtop.taobao.idle.parcel.fragment.exchange",
            "mtop.taobao.idle.parcel.redeem",
            "mtop.taobao.idle.point.pointbank.shoppingmall.upload",
    };

    /** 实时碎片数量 */
    private static final String[] CAND_PARCEL_FRAGMENT = {
            "mtop.taobao.idle.parcel.fragment.info",
            "mtop.taobao.idle.parcel.user.info",
            "mtop.taobao.idle.parcel.account",
            "mtop.taobao.idle.parcel.home",
            "mtop.taobao.idle.planet.parcel.home",
            "mtop.taobao.idle.parcel.asset",
            "mtop.taobao.idle.parcel.fragment.count",
            "mtop.taobao.idle.parcel.wallet",
    };

    /** 碎片商城码（pointbank shoppingmall 的 pointProductCode；真机抓到以账本模板为准） */
    private static final String FRAGMENT_PRODUCT_CODE = "PARCEL_FRAGMENT";

    /* ==================== 常量 ==================== */

    private static final long REQ_TIMEOUT_MS = 15000;
    /** 开包裹默认次数（ConfigManager 无 parcelTimes 字段时） */
    private static final int DEFAULT_PARCEL_TIMES = 3;
    /** 滚动每轮最多点击商品数（防频控） */
    private static final int CLICK_PER_ROUND = 6;
    /** 进程内探测缓存：tag(或 tag@kind) -> api@version */
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();
    /** 滚动拣碎片调度线程运行标记（防重复启动） */
    private static final AtomicBoolean SCROLL_ON = new AtomicBoolean(false);
    /** 碎片数字段候选（模块专属键优先，通用键兜底） */
    private static final String[] FRAGMENT_NUM_KEYS = {
            "fragmentNum", "fragmentCount", "fragmentTotal", "totalFragment", "fragmentBalance",
            "count", "num", "amount", "balance", "remain", "total",
    };
    /** 三类兑换的 kind 展示名 */
    private static final String KIND_LEVEL = "level", KIND_ORDER = "order", KIND_NORMAL = "normal";

    /* ==================== 1. 做任务得碎片 ==================== */

    /**
     * 做任务得碎片 + 自动完成 + 领取：
     * 拉任务列表 → ACCEPTED 触发推进到可领 → AWARD 逐个领取 → 复核补领一轮。
     * 返回报告文本（同时写 rh_parcel_report.txt）。
     */
    public static String runTasks(Context ctx) {
        Context c = ctxOr(ctx);
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("📦 包裹星球任务报告 ").append(now()).append('\n');
        try {
            List<JSONObject> tasks = fetchTaskList(c);
            if (tasks == null) {
                sb.append("[1] 任务列表拉取失败（接口未解析或无响应）\n");
                writeReport(sb.toString());
                return sb.toString();
            }
            int nAward = 0, nAcc = 0, nComp = 0;
            for (JSONObject t : tasks) {
                String st = t.optString("idleTaskStatus", t.optString("status", ""));
                if ("AWARD".equals(st)) nAward++;
                else if ("ACCEPTED".equals(st)) nAcc++;
                else if ("COMPLETE".equals(st)) nComp++;
            }
            sb.append("[1] 任务列表: ").append(tasks.size()).append(" 个 (AWARD=").append(nAward)
                    .append(" ACCEPTED=").append(nAcc).append(" COMPLETE=").append(nComp).append(")\n");

            /* ---------- 1.5 ACCEPTED 触发推进（多次型循环触发到 needTimes 满） ---------- */
            int trigOk = 0, trigFail = 0;
            for (JSONObject t : tasks) {
                try {
                    if (!"ACCEPTED".equals(t.optString("idleTaskStatus", t.optString("status", "")))) continue;
                    String tid = taskId(t);
                    if (tid.isEmpty()) continue;
                    boolean reached = false;
                    String lastRet = null;
                    for (int k = 0; k < 4; k++) {
                        JSONObject data = triggerData(t, tid);
                        String body = call(c, CAND_PARCEL_TRIGGER, TAG_PARCEL_TRIGGER,
                                data.toString(), 5000);
                        org.json.JSONObject rj = parse(body);
                        lastRet = rj != null && hasSuccess(rj) ? "SUCCESS" : briefRet(body);
                        if (rj == null || !hasSuccess(rj)) break;
                        if (taskReached(rj) || "AWARD".equals(statusOf(rj))) {
                            reached = true;
                            break;
                        }
                        sleep(1500);
                    }
                    if (reached) {
                        trigOk++;
                        sb.append("  ✓ ").append(tid).append(' ').append(taskTitle(t)).append(" → AWARD\n");
                    } else {
                        trigFail++;
                        sb.append("  ✗ ").append(tid).append(' ').append(taskTitle(t))
                                .append(' ').append(lastRet == null ? "无响应" : lastRet).append('\n');
                    }
                    sleep(1200); // 防频控
                } catch (Throwable t2) {
                    trigFail++;
                    sb.append("  ! 触发异常: ").append(t2).append('\n');
                }
            }
            if (nAcc > 0) sb.append("  小计: 成功").append(trigOk).append(" 失败").append(trigFail).append('\n');

            /* ---------- 2. AWARD 逐个领取（重新拉列表拿最新状态） ---------- */
            if (trigOk > 0) {
                sleep(2000); // 触发后服务端异步记账有延迟
                List<JSONObject> fresh = fetchTaskList(c);
                if (fresh != null) tasks = fresh;
            }
            int gain = 0, okCnt = 0, failCnt = 0;
            nAward = 0;
            for (JSONObject t : tasks) {
                if ("AWARD".equals(t.optString("idleTaskStatus", t.optString("status", "")))) nAward++;
            }
            if (nAward > 0) sb.append("[2] 领碎片 ").append(nAward).append(" 个:\n");
            for (JSONObject t : tasks) {
                try {
                    if (!"AWARD".equals(t.optString("idleTaskStatus", t.optString("status", "")))) continue;
                    String tid = taskId(t);
                    JSONObject data = awardData(t, tid);
                    String body = call(c, CAND_PARCEL_AWARD, TAG_PARCEL_AWARD, data.toString(), 6000);
                    org.json.JSONObject rj = parse(body);
                    boolean ok = rj != null && hasSuccess(rj);
                    int frag = 0;
                    if (ok) {
                        frag = rewardNum(rj);
                        gain += frag;
                    }
                    if (ok) {
                        okCnt++;
                        sb.append("  ✓ ").append(tid).append(' ').append(taskTitle(t))
                                .append(" +").append(frag).append(" 碎片\n");
                    } else {
                        failCnt++;
                        sb.append("  ✗ ").append(tid).append(' ').append(taskTitle(t))
                                .append(' ').append(briefRet(body)).append('\n');
                    }
                    sleep(1200); // 防频控
                } catch (Throwable t2) {
                    failCnt++;
                    sb.append("  ! 领取异常: ").append(t2).append('\n');
                }
            }
            if (nAward > 0) {
                sb.append("  小计: 成功").append(okCnt).append(" 失败").append(failCnt)
                        .append(" 共+").append(gain).append(" 碎片\n");
            }
            sb.append("[3] 复核: 当前碎片 ").append(fragmentCount(c)).append('\n');
            sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000).append("s\n");
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
        writeReport(sb.toString());
        return sb.toString();
    }

    /* ==================== 2. 自动开包裹 ==================== */

    /**
     * 自动开包裹：次数可配——ConfigManager 若存在 parcelTimes 字段则用，否则默认 3。
     * 返回报告文本（同时写 rh_parcel_report.txt）。
     */
    public static String openParcel(Context ctx) {
        Context c = ctxOr(ctx);
        StringBuilder sb = new StringBuilder();
        try {
            int times = parcelTimes();
            sb.append("🎁 自动开包裹 ").append(now()).append(" 次数=").append(times).append('\n');
            JSONObject rs = resolve(c, TAG_PARCEL_OPEN, CAND_PARCEL_OPEN, "{}", false);
            if (rs == null) {
                sb.append("接口未解析（先在闲鱼手动开一次包裹让模块学会）\n");
                writeReport(sb.toString());
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String tpl = rs.optString("data", "{}");
            int ok = 0;
            String lastRet = null;
            for (int i = 0; i < times; i++) {
                String data = "learn".equals(rs.optString("source"))
                        ? RhProtoBook.replayData(tpl, null)
                        : RhProtoBook.replayData(tpl, openExtras(i));
                org.json.JSONObject resp = call(c, api, ver, data, REQ_TIMEOUT_MS);
                lastRet = firstRet(resp);
                boolean good = lastRet != null && lastRet.contains("SUCCESS");
                if (good) ok++;
                sb.append("  第 ").append(i + 1).append(" 次: ")
                        .append(lastRet == null ? "无响应" : lastRet).append('\n');
                if (!good) break; // 失败即停（次数用尽/接口异常）
                sleep(1200); // 防频控
            }
            sb.append("小计: 成功 ").append(ok).append('/').append(times).append('\n');
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
        writeReport(sb.toString());
        return sb.toString();
    }

    /** 开包裹次数：ConfigManager 有 parcelTimes 字段（int）则用，否则默认 3 */
    private static int parcelTimes() {
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg != null) {
                for (java.lang.reflect.Field f : cfg.getClass().getFields()) {
                    if ("parcelTimes".equalsIgnoreCase(f.getName())) {
                        if (f.getType() == int.class || f.getType() == Integer.class) {
                            int v = f.getInt(cfg);
                            if (v > 0) return Math.max(1, Math.min(50, v));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return DEFAULT_PARCEL_TIMES;
    }

    /* ==================== 3. 开启瓜分卡 ==================== */

    /**
     * 开启瓜分卡：先尝试卡片列表（若接口下发 cardId 则逐张开），否则直调开启动作一次。
     * 返回报告文本（同时写 rh_parcel_report.txt）。
     */
    public static String openShareCard(Context ctx) {
        Context c = ctxOr(ctx);
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("🃏 开启瓜分卡 ").append(now()).append('\n');
            JSONObject rs = resolve(c, TAG_PARCEL_SHARECARD, CAND_PARCEL_SHARECARD, "{}", false);
            if (rs == null) {
                sb.append("接口未解析（先在闲鱼手动开一次瓜分卡让模块学会）\n");
                writeReport(sb.toString());
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String tpl = rs.optString("data", "{}");
            String data = "learn".equals(rs.optString("source"))
                    ? RhProtoBook.replayData(tpl, null)
                    : RhProtoBook.replayData(tpl, null);
            org.json.JSONObject resp = call(c, api, ver, data, REQ_TIMEOUT_MS);
            String ret = firstRet(resp);
            sb.append(api).append(" -> ").append(ret == null ? "无响应" : ret).append('\n');
            // 响应里若带可领卡片，逐张领取
            if (resp != null) {
                for (JSONObject card : itemsOf(resp)) {
                    String cid = card.optString("id", "");
                    if (cid.isEmpty()) continue;
                    JSONObject extras = new JSONObject();
                    extras.put("cardId", cid);
                    org.json.JSONObject r2 = call(c, api, ver,
                            RhProtoBook.replayData(tpl, extras), REQ_TIMEOUT_MS);
                    String r2ret = firstRet(r2);
                    sb.append("  ▸ 卡片 ").append(cid).append(' ')
                            .append(card.optString("name", "")).append(" -> ")
                            .append(r2ret == null ? "无响应" : r2ret).append('\n');
                    sleep(1200);
                }
            }
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
        writeReport(sb.toString());
        return sb.toString();
    }

    /* ==================== 4. 定时滚动拣碎片 ==================== */

    /**
     * 定时时间段 + 间隔后台滚动点击商品并拣取碎片。
     * timeRange 形如 "09:00-21:00"（支持跨天 "22:00-02:00"；空/异常 = 全天）；
     * 到点启动，段内循环「滚动浏览 → 点击商品 → 拣取碎片」，intervalMs 为每轮间隔（<=0 按 5s）。
     * 立即返回启动报告（后台守护线程执行，报告写 rh_parcel_report.txt）；
     * 时间段判断内部用 RhGrab.nowCn()（服务端校准北京时间）。
     */
    public static String scrollPick(Context ctx, final String timeRange, final long intervalMs) {
        try {
            if (!SCROLL_ON.compareAndSet(false, true)) {
                return "包裹星球滚动拣碎片已在运行中（先停止再改参数）";
            }
            final Context c = ctxOr(ctx);
            final int[] win = parseWindow(timeRange);
            final long gap = intervalMs > 0 ? intervalMs : 5000L;
            final String label = win == null ? "全天" : (timeRange == null ? "全天" : timeRange);
            Thread th = new Thread(new Runnable() {
                @Override
                public void run() {
                    appendReport("[滚动拣碎片] 启动 时段=" + label + " 间隔=" + gap + "ms");
                    try {
                        while (SCROLL_ON.get()) {
                            long now = RhGrab.nowCn();
                            if (win != null && !inWindow(now, win)) {
                                sleep(60_000L); // 段外：每分钟复核（跨天自动再入）
                                continue;
                            }
                            doScrollRound(c);
                            sleep(gap); // 每轮间隔
                        }
                    } catch (Throwable t) {
                        log("[parcel] scrollPick err: " + t);
                    } finally {
                        SCROLL_ON.set(false);
                        appendReport("[滚动拣碎片] 已停止");
                    }
                }
            }, "rh-parcel-scroll");
            th.setDaemon(true);
            th.start();
            return "包裹星球滚动拣碎片已启动\n时段=" + label + "\n每轮间隔=" + gap + "ms\n"
                    + "（后台执行，到点自动开始；停止调用 RhParcel.stopScrollPick）";
        } catch (Throwable t) {
            SCROLL_ON.set(false);
            return "启动失败: " + t;
        }
    }

    /** 停止后台滚动拣碎片（UI 关开关用） */
    public static void stopScrollPick() {
        SCROLL_ON.set(false);
    }

    /** 滚动拣碎片是否在运行 */
    public static boolean scrollPickRunning() {
        return SCROLL_ON.get();
    }

    /** 段内一轮：滚动浏览 → 点击商品 → 拣取碎片 */
    private static void doScrollRound(Context c) {
        try {
            // 1. 滚动浏览（拿商品列表）
            String body = call(c, CAND_PARCEL_SCROLL, TAG_PARCEL_SCROLL,
                    "{\"pageNumber\":1,\"pageSize\":20}", 8000);
            org.json.JSONObject resp = parse(body);
            List<JSONObject> goods = resp == null ? new ArrayList<JSONObject>() : itemsOf(resp);
            if (resp != null) syncClock(resp);
            int nClick = 0, nClickOk = 0, pickOk = 0;
            int n = Math.min(CLICK_PER_ROUND, goods.size());
            // 2. 逐个点击商品
            for (int i = 0; i < n; i++) {
                JSONObject g = goods.get(i);
                String gid = g.optString("id", "");
                if (gid.isEmpty()) continue;
                nClick++;
                JSONObject extras = new JSONObject();
                extras.put("itemId", gid);
                String clickBody = call(c, CAND_PARCEL_CLICK, TAG_PARCEL_CLICK, extras.toString(), 8000);
                String ret = firstRet(parse(clickBody));
                if (ret != null && ret.contains("SUCCESS")) nClickOk++;
                sleep(700); // 防频控
                if (!SCROLL_ON.get()) break;
            }
            // 3. 拣取碎片
            String pbody = call(c, CAND_PARCEL_PICK, TAG_PARCEL_PICK, "{}", 8000);
            String pret = firstRet(parse(pbody));
            if (pret != null && pret.contains("SUCCESS")) pickOk = 1;
            appendReport("[滚动拣碎片] " + hm() + " 浏览 " + goods.size() + " 商品，点击 "
                    + nClick + "（成功 " + nClickOk + "），拣碎片 "
                    + (pret == null ? "无响应" : pret));
        } catch (Throwable t) {
            log("[parcel] scrollRound err: " + t);
        }
    }

    /** 解析 "HH:mm-HH:mm" → [起始分钟, 结束分钟]（分钟粒度，0..1440）；空/异常返回 null（全天） */
    private static int[] parseWindow(String range) {
        try {
            if (range == null) return null;
            String s = range.trim();
            if (s.isEmpty()) return null;
            String[] p = s.split("[-~—]");
            if (p.length != 2) return null;
            int a = hhmmToMin(p[0].trim());
            int b = hhmmToMin(p[1].trim());
            if (a < 0 || b < 0) return null;
            return new int[]{a, b};
        } catch (Throwable t) {
            return null;
        }
    }

    private static int hhmmToMin(String s) {
        try {
            String[] p = s.split(":");
            int h = Integer.parseInt(p[0].trim());
            int m = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
            if (h < 0 || h > 24 || m < 0 || m > 59) return -1;
            return h * 60 + m;
        } catch (Throwable t) {
            return -1;
        }
    }

    /** 当前时刻是否落在窗口内（北京时间；支持跨天窗口） */
    private static boolean inWindow(long nowMs, int[] win) {
        try {
            java.util.Calendar cal = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("Asia/Shanghai"), java.util.Locale.CHINA);
            cal.setTimeInMillis(nowMs);
            int cur = cal.get(java.util.Calendar.HOUR_OF_DAY) * 60
                    + cal.get(java.util.Calendar.MINUTE);
            int a = win[0], b = win[1];
            if (a <= b) return cur >= a && cur < b;      // 日内窗口 09:00-21:00
            return cur >= a || cur < b;                   // 跨天窗口 22:00-02:00
        } catch (Throwable t) {
            return true;
        }
    }

    /* ==================== 5. 兑换商店列表 ==================== */

    /**
     * 兑换商店商品列表（三类分开）：
     * kind="level"(探索等级兑换)/"order"(下单兑换)/"normal"(普通兑换)，其余按 normal。
     * 返回 JSON 文本 {kind, api, source, ret, count, items:[{id,name,price,stock,openTime,...}]}；
     * 失败返回 {kind, error:"..."}。
     */
    public static String exchangeList(Context ctx, String kind) {
        Context c = ctxOr(ctx);
        String k = normalizeKind(kind);
        try {
            String tagKey = TAG_PARCEL_EXCHANGE_LIST + "@" + k;
            JSONObject rs = resolve(c, tagKey, CAND_PARCEL_EXCHANGE_LIST, "{}", true);
            if (rs == null) {
                return errJson(k, "包裹星球兑换商店接口未解析（先打开一次菜鸟APP的「包裹星球」页让模块学会——真实接口自动抓取入账，一次学习长期自动）");
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String data;
            if (api.contains("point.pointbank.shoppingmall")) {
                // 积分商城统一身：带碎片商城码 + 分页/库存开关
                data = mallData(rs.optString("data", "{}"), FRAGMENT_PRODUCT_CODE);
            } else {
                data = RhProtoBook.replayData(rs.optString("data", "{}"), kindExtras(k));
            }
            org.json.JSONObject resp = call(c, api, ver, data, REQ_TIMEOUT_MS);
            // v1.3.2 learn 模板过期兜底：API 已下线（FAIL_SYS_API_NOT_FOUNDED）→
            // 回退 pointbank 积分商城统一身（碎片商城码），保证列表必出
            if (resp != null && firstRet(resp) != null
                    && firstRet(resp).contains("FAIL_SYS_API_NOT_FOUNDED")
                    && !"mtop.taobao.idle.point.pointbank.shoppingmall".equals(api)) {
                log("[parcel] learn api dead (" + api + "), fallback to pointbank");
                String fb = mallData(rs.optString("data", "{}"), FRAGMENT_PRODUCT_CODE);
                org.json.JSONObject resp2 = call(c, "mtop.taobao.idle.point.pointbank.shoppingmall",
                        "2.0", fb, REQ_TIMEOUT_MS);
                if (resp2 != null && firstRet(resp2) != null
                        && firstRet(resp2).contains("SUCCESS")) {
                    api = "mtop.taobao.idle.point.pointbank.shoppingmall";
                    resp = resp2;
                }
            }
            if (resp == null) return errJson(k, "兑换商店列表无响应");
            syncClock(resp);
            List<JSONObject> real = itemsOf(resp);
            JSONObject out = new JSONObject();
            out.put("kind", k);
            out.put("api", api);
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("count", real.size());
            out.put("fragment", fragmentCount(c)); // 列表后面实时显示碎片数量
            out.put("items", new JSONArray(real));
            writeCache("rh_parcel_shop_" + k + ".json", out.toString());
            log("[parcel] exchangeList kind=" + k + " " + api + " items=" + real.size());
            return out.toString();
        } catch (Throwable t) {
            return errJson(k, "兑换商店列表异常: " + t);
        }
    }

    /* ==================== 6. 实时碎片数量 ==================== */

    /**
     * 实时碎片数量：返回纯数字字符串（如 "356"）；查不到返回 "0"（原因写运行日志）。
     * 供列表后面实时显示碎片数量。
     */
    public static String fragmentCount(Context ctx) {
        return queryCount(ctxOr(ctx), TAG_PARCEL_FRAGMENT, CAND_PARCEL_FRAGMENT,
                FRAGMENT_NUM_KEYS, "碎片");
    }

    /* ==================== 7. 三类兑换到点抢购 ==================== */

    /**
     * 三类兑换各自到点多线程抢购：
     * 先拉对应 kind 的最新兑换列表（顺带校准北京时间），按勾选 id 组货，
     * 到点 N 线程连发（内部 RhGrab.grabBatch）。
     * 返回报告文本（同时写 rh_parcel_report.txt）。
     */
    public static String grab(Context ctx, String kind, List<String> checkedIds) {
        Context c = ctxOr(ctx);
        String k = normalizeKind(kind);
        StringBuilder sb = new StringBuilder();
        try {
            if (checkedIds == null || checkedIds.isEmpty()) return "未勾选任何「" + kindLabel(k) + "」商品";
            sb.append("🏪 包裹星球兑换抢购（").append(kindLabel(k)).append("）").append(now()).append('\n');
            String listJson = exchangeList(c, k);
            List<JSONObject> items = RhGrab.pickChecked(listJson, checkedIds);
            if (items.isEmpty()) items = RhGrab.buildItems(checkedIds, null);
            sb.append("目标 ").append(items.size()).append(" 项，").append(RhGrab.DEFAULT_THREADS)
                    .append(" 线程\n");
            String tag = batchTag(TAG_PARCEL_EXCHANGE, CAND_PARCEL_EXCHANGE);
            RhGrab.GrabResult gr;
            if (tag != null) {
                gr = RhGrab.grabBatch(tag, CAND_PARCEL_EXCHANGE, items, RhGrab.DEFAULT_THREADS, 0);
            } else {
                // 自有 tag 尚无账本模板/手动绑定：走引擎内兜底执行器（待到点 + 线程池 + 重试），
                // 避免 RhExchange 候选探测对「动作类接口」连发打爆频控
                sb.append("（兑换接口未入账，走引擎内兜底执行器；建议在闲鱼手动兑换一次让模块学会）\n");
                gr = grabFallback(c, k, items);
            }
            sb.append("结果: ").append(gr.summary()).append('\n');
            for (String d : gr.detail) sb.append("  ▸ ").append(d).append('\n');
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
        writeReport(sb.toString());
        return sb.toString();
    }

    /* ==================== 接口解析（apiOverrides → 账本模板 → 候选探测） ==================== */

    /**
     * 三级解析，返回 {api, version, data, source} 或 null。
     *
     * @param needItems true=列表类（探测命中要求商品列表非空）；false=动作/数量类（响应存在且接口未不存在即命中）
     */
    private static JSONObject resolve(Context ctx, String tag, String[] cands, String fallbackData, boolean needItems) {
        try {
            // 1) 手动绑定
            ConfigManager cfg = ConfigManager.load();
            if (cfg != null && cfg.apiOverrides != null) {
                JSONObject ov = cfg.apiOverrides.optJSONObject(tag);
                if (ov != null && ov.optString("api").length() > 0) {
                    JSONObject out = new JSONObject();
                    out.put("api", ov.optString("api"));
                    out.put("version", ov.optString("version", "1.0"));
                    out.put("data", ov.optString("data", fallbackData));
                    out.put("source", "override");
                    return out;
                }
            }
        } catch (Throwable ignored) {
        }
        // 2) 协议账本模板（真机抓到后账本模板优先）
        JSONObject tpl = RhProtoBook.templateFor(tag);
        // v1.3.2 tag 兜底：模板可能被误打成别的 tag——按候选 api 名直取（api 名即强语义）。
        // pointbank 排最后：包裹专属接口模板优先，商城统一身仅作终选
        if (tpl == null) {
            for (String cand : cands) {
                if (cand != null && cand.contains("point.pointbank.shoppingmall")) continue;
                tpl = RhProtoBook.templateByApiAny(cand);
                if (tpl != null) break;
            }
            if (tpl == null) {
                for (String cand : cands) {
                    if (cand == null || !cand.contains("point.pointbank.shoppingmall")) continue;
                    tpl = RhProtoBook.templateByApiAny(cand);
                    if (tpl != null) break;
                }
            }
        }
        if (tpl != null) {
            try {
                tpl.put("source", "learn");
            } catch (Throwable ignored) {
            }
            return tpl;
        }
        // 3) 进程内探测缓存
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
        // 4) 候选逐个探测：非 FAIL_SYS_API_NOT_FOUNDED（且列表类要求 items 非空）即命中
        for (String cand : cands) {
            String pdata = probeDataFor(cand);
            org.json.JSONObject r = call(ctx, cand, "1.0", pdata, 8000);
            if (r == null) continue;
            String ret = firstRet(r);
            if (ret == null || ret.contains("FAIL_SYS_API_NOT_FOUNDED") || ret.contains("FAIL_SYS_TRAFFIC_LIMIT")) {
                continue; // 接口不存在（或限流，下一个）
            }
            if (needItems && itemsOf(r).isEmpty()) {
                log("[parcel] probe " + cand + " ret=" + ret + " items=0 (skip)");
                continue;
            }
            String v = String.valueOf(r.opt("v"));
            if (v == null || v.equals("null") || v.length() == 0) v = "1.0";
            RESOLVED.put(tag, cand + "@" + v);
            log("[parcel] probe resolved " + tag + " -> " + cand + " v" + v + " (" + ret + ")");
            try {
                JSONObject out = new JSONObject();
                out.put("api", cand);
                out.put("version", v);
                out.put("data", pdata);
                out.put("source", "probe");
                return out;
            } catch (Throwable ignored) {
            }
        }
        log("[parcel] resolve FAILED for " + tag + "（无模板且候选全灭——请在闲鱼手动做一次该动作让模块学会）");
        return null;
    }

    /** 探测/兜底参数：pointbank 商城必须带 pointProductCode，否则返回空列表 */
    private static String probeDataFor(String cand) {
        if (cand == null) return "{}";
        if (cand.contains("point.pointbank.shoppingmall")) {
            return "{\"pointProductCode\":\"" + FRAGMENT_PRODUCT_CODE + "\",\"pageNumber\":1,"
                    + "\"pageSize\":23,\"withInventoryDetail\":true}";
        }
        return "{}";
    }

    /** pointbank 商城参数重写（照 RhExchange.replayMallData 思路） */
    private static String mallData(String tpl, String productCode) {
        try {
            JSONObject j = new JSONObject(tpl == null || tpl.length() < 2 ? "{}" : tpl);
            j.put("pointProductCode", productCode);
            j.put("pageNumber", 1);
            j.put("pageSize", 23);
            j.put("withInventoryDetail", true);
            return j.toString();
        } catch (Throwable t) {
            return "{\"pointProductCode\":\"" + productCode + "\",\"pageNumber\":1,\"pageSize\":23,"
                    + "\"withInventoryDetail\":true}";
        }
    }

    /** 三类兑换的探测参数标记（真机抓到后以账本模板为准） */
    private static JSONObject kindExtras(String kind) {
        JSONObject j = new JSONObject();
        try {
            j.put("exchangeType", kind.toUpperCase(Locale.US));
            j.put("tabCode", kind);
            j.put("kind", kind);
            j.put("pageNumber", 1);
            j.put("pageSize", 23);
        } catch (Throwable ignored) {
        }
        return j;
    }

    private static JSONObject openExtras(int idx) {
        JSONObject j = new JSONObject();
        try {
            j.put("times", idx + 1);
            j.put("openNum", 1);
        } catch (Throwable ignored) {
        }
        return j;
    }

    /* ==================== 任务解析辅助 ==================== */

    /** 拉任务列表（列表类接口：账本模板/手动绑定优先，候选探测兜底） */
    private static List<JSONObject> fetchTaskList(Context c) {
        try {
            JSONObject rs = resolve(c, TAG_PARCEL_TASKS, CAND_PARCEL_TASKS, "{}", true);
            if (rs == null) return null;
            String data = "learn".equals(rs.optString("source"))
                    ? RhProtoBook.replayData(rs.optString("data", "{}"), null)
                    : RhProtoBook.replayData(rs.optString("data", "{}"), null);
            org.json.JSONObject resp = call(c, rs.optString("api"), rs.optString("version", "1.0"),
                    data, REQ_TIMEOUT_MS);
            if (resp == null) return null;
            syncClock(resp);
            return extractTasks(resp);
        } catch (Throwable t) {
            log("[parcel] fetchTaskList err: " + t);
            return null;
        }
    }

    /** 从响应里提任务对象数组（taskList / tasks / list 均兼容） */
    private static List<JSONObject> extractTasks(org.json.JSONObject resp) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONObject d = resp.optJSONObject("data");
            if (d == null) return out;
            String[] keys = {"taskList", "tasks", "list", "missionList", "taskVOList"};
            for (String k : keys) {
                JSONArray arr = d.optJSONArray(k);
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject t = arr.optJSONObject(i);
                        if (t != null) out.add(t);
                    }
                    if (!out.isEmpty()) return out;
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private static String taskId(JSONObject t) {
        String id = t.optString("taskInstanceId", "");
        if (id.isEmpty()) id = t.optString("id", "");
        if (id.isEmpty()) id = t.optString("taskId", "");
        return id;
    }

    private static String taskTitle(JSONObject t) {
        try {
            JSONObject m = t.optJSONObject("materialDTO");
            if (m != null && m.optString("title", "").length() > 0) return m.optString("title");
        } catch (Throwable ignored) {
        }
        String s = t.optString("title", "");
        return s.isEmpty() ? t.optString("name", "") : s;
    }

    /** 触发推进参数：带 taskInstanceId + 活动号（若任务自带 activityId） */
    private static JSONObject triggerData(JSONObject t, String tid) {
        JSONObject j = new JSONObject();
        try {
            j.put("taskInstanceId", tid);
            long n = 0;
            try {
                n = Long.parseLong(tid);
            } catch (Throwable ignored) {
            }
            j.put("taskId", n > 0 ? n : tid);
            String act = t.optString("activityId", "");
            if (!act.isEmpty()) j.put("activityId", act);
            j.put("idempotentKey", System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
        return j;
    }

    /** 领取参数：asac 必带（鱼塘实测缺 asac 必 FAIL）；多次档位一次全领 */
    private static JSONObject awardData(JSONObject t, String tid) {
        JSONObject j = new JSONObject();
        try {
            long n = 0;
            try {
                n = Long.parseLong(tid);
            } catch (Throwable ignored) {
            }
            j.put("taskId", n > 0 ? n : tid);
            j.put("taskInstanceId", tid);
            String act = t.optString("activityId", "");
            if (!act.isEmpty()) j.put("activityId", act);
            String asac = RhLocationContext.asac();
            if (asac != null) j.put("asac", asac);
            String fa = RhLocationContext.fishAdCode();
            if (fa != null) j.put("fishAdCode", fa);
            String gps = RhLocationContext.gps();
            if (gps != null) j.put("gps", gps);
            StringBuilder idx = new StringBuilder();
            try {
                JSONObject am = t.optJSONObject("awardInfoDTOMap");
                if (am != null) {
                    java.util.Iterator<String> it = am.keys();
                    while (it.hasNext()) {
                        String k = it.next();
                        if (!"2".equals(am.getJSONObject(k).optString("status"))) {
                            if (idx.length() > 0) idx.append(',');
                            idx.append(k);
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (idx.length() > 0) j.put("awardIndexList", idx.toString());
        } catch (Throwable ignored) {
        }
        return j;
    }

    /** 触发响应是否已达可领状态（AWARD / 次数已满） */
    private static boolean taskReached(org.json.JSONObject rj) {
        try {
            JSONObject d = rj.optJSONObject("data");
            if (d == null) return false;
            JSONObject it = d.optJSONObject("idleTaskDTO");
            if (it == null) it = d.optJSONObject("taskDTO");
            if (it == null) return false;
            if ("AWARD".equals(it.optString("idleTaskStatus", it.optString("status", "")))) return true;
            JSONObject pd = it.optJSONObject("progressDTO");
            if (pd != null) {
                int times = optInt(pd.optString("times"), -1);
                int need = optInt(pd.optString("needTimes"), -1);
                int mx = optInt(pd.optString("maxTimes"), -1);
                if ((need >= 0 && times >= need) || (mx >= 0 && times >= mx)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static String statusOf(org.json.JSONObject rj) {
        try {
            JSONObject d = rj.optJSONObject("data");
            if (d == null) return "";
            JSONObject it = d.optJSONObject("idleTaskDTO");
            if (it == null) it = d.optJSONObject("taskDTO");
            return it == null ? "" : it.optString("idleTaskStatus", it.optString("status", ""));
        } catch (Throwable t) {
            return "";
        }
    }

    /** 领取响应里的碎片收益（取数字字段，无则 0） */
    private static int rewardNum(org.json.JSONObject rj) {
        try {
            long n = findNum(rj, new String[]{"fragmentNum", "fragmentCount", "rewardNum",
                    "awardNum", "pointNum", "num", "amount"}, 0);
            return n < 0 ? 0 : (int) Math.min(n, 999999);
        } catch (Throwable t) {
            return 0;
        }
    }

    /* ==================== 数量查询 ==================== */

    /**
     * 实时数量查询（勋章/碎片/金豆通用形态）：
     * 已解析接口优先，其余候选逐个尝试，首个能提出数字的接口即命中并缓存；全程不超过 4 次请求。
     */
    private static String queryCount(Context ctx, String tag, String[] cands, String[] numKeys, String label) {
        try {
            List<String> order = new ArrayList<>();
            JSONObject rs = resolve(ctx, tag, cands, "{}", false);
            if (rs != null) order.add(rs.optString("api"));
            for (String cand : cands) {
                if (!order.contains(cand)) order.add(cand);
            }
            int tries = 0;
            for (String api : order) {
                if (api == null || api.isEmpty()) continue;
                if (tries++ >= 4) break;
                String data = (rs != null && api.equals(rs.optString("api")))
                        ? RhProtoBook.replayData(rs.optString("data", "{}"), null)
                        : RhProtoBook.replayData(probeDataFor(api), null);
                org.json.JSONObject resp = call(ctx, api, "1.0", data, 8000);
                if (resp == null) continue;
                syncClock(resp);
                long n = findNum(resp, numKeys, 0);
                if (n >= 0) {
                    String v = String.valueOf(resp.opt("v"));
                    if (v == null || v.equals("null") || v.isEmpty()) v = "1.0";
                    RESOLVED.put(tag, api + "@" + v);
                    log("[parcel] " + label + "数量 " + n + " <- " + api);
                    return String.valueOf(n);
                }
                log("[parcel] " + label + "数量接口 " + api + " 未透出数字，换下一个候选");
            }
        } catch (Throwable t) {
            log("[parcel] queryCount err: " + t);
        }
        return "0";
    }

    /** 递归找数字字段（模块专属键优先，通用键兜底）；跳过对象/数组值，容忍 "1,280个" 形态 */
    private static long findNum(Object node, String[] keys, int depth) {
        if (node == null || depth > 8) return -1;
        try {
            if (node instanceof JSONObject) {
                JSONObject o = (JSONObject) node;
                for (String k : keys) {
                    if (!o.has(k)) continue;
                    Object v = o.opt(k);
                    if (v instanceof Number) return ((Number) v).longValue();
                    if (v instanceof String) {
                        long n = digits((String) v);
                        if (n >= 0) return n;
                    }
                }
                java.util.Iterator<String> it = o.keys();
                while (it.hasNext()) {
                    long n = findNum(o.opt(it.next()), keys, depth + 1);
                    if (n >= 0) return n;
                }
            } else if (node instanceof JSONArray) {
                JSONArray a = (JSONArray) node;
                for (int i = 0; i < a.length(); i++) {
                    long n = findNum(a.opt(i), keys, depth + 1);
                    if (n >= 0) return n;
                }
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    private static long digits(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (char ch : String.valueOf(s).toCharArray()) {
                if (ch >= '0' && ch <= '9') sb.append(ch);
            }
            return sb.length() == 0 ? -1 : Long.parseLong(sb.toString());
        } catch (Throwable t) {
            return -1;
        }
    }

    private static int optInt(String s, int def) {
        try {
            if (s == null || s.trim().length() == 0) return def;
            return Integer.parseInt(s.trim());
        } catch (Throwable t) {
            return def;
        }
    }

    /* ==================== 抢购执行 ==================== */

    /**
     * grabBatch 可用的 tag：
     *  - 自有 tag 有手动绑定/账本模板 → 返回自有 tag
     *  - 学到过通用积分商城兑换模板（pointbank upload，benefitId=int）→ 回退复用 coin.exchange 账本键
     *  - 都不满足 → 返回 null（调用方走引擎内兜底执行器）
     */
    private static String batchTag(String ownTag, String[] cands) {
        if (hasOverride(ownTag) || RhProtoBook.templateFor(ownTag) != null) return ownTag;
        if (contains(cands, "mtop.taobao.idle.point.pointbank.shoppingmall.upload")
                && RhProtoBook.templateFor(RhProtoBook.TAG_COIN_EXCHANGE) != null) {
            log("[parcel] batchTag 复用已学的积分商城兑换模板 " + RhProtoBook.TAG_COIN_EXCHANGE);
            return RhProtoBook.TAG_COIN_EXCHANGE;
        }
        return null;
    }

    private static boolean hasOverride(String tag) {
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg == null || cfg.apiOverrides == null) return false;
            JSONObject ov = cfg.apiOverrides.optJSONObject(tag);
            return ov != null && ov.optString("api").length() > 0;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 引擎内兜底抢购执行器（与 RhGrab.grabBatch 同语义：按最早开抢时刻待到点 → 线程池 → 逐项重试）。
     * 仅在自有 tag 无法被 RhExchange.exchangeNow 解析时启用，防止纯探测请求打满频控。
     */
    private static RhGrab.GrabResult grabFallback(final Context ctx, final String kind, final List<JSONObject> items) {
        final RhGrab.GrabResult r = new RhGrab.GrabResult();
        r.total = items.size();
        if (items.isEmpty()) return r;
        try {
            // 1. 求最早开抢时刻并待到点（北京时间已校准才等待，未校准按立即抢）
            long earliest = -1;
            for (JSONObject it : items) {
                long t = RhGrab.parseOpenTime(it.optString("openTime", null));
                if (t > 0 && (earliest < 0 || t < earliest)) earliest = t;
            }
            if (earliest > 0 && RhGrab.clockReady()) {
                long wait = earliest - RhGrab.nowCn();
                if (wait > 0) {
                    appendReport("[抢购] 最早开抢，等待 " + (wait / 1000) + "s（兜底执行器待命）");
                    Thread.sleep(Math.min(wait, 30 * 60_000L)); // 最长等 30 分钟防挂死
                }
            }
            // 2. 线程池工作队列
            final Object lock = new Object();
            final List<JSONObject> queue = new ArrayList<>(items);
            List<Thread> pool = new ArrayList<>();
            for (int t = 0; t < RhGrab.DEFAULT_THREADS; t++) {
                Thread th = new Thread(new Runnable() {
                    @Override
                    public void run() {
                        while (true) {
                            JSONObject it;
                            synchronized (lock) {
                                if (queue.isEmpty()) return;
                                it = queue.remove(0);
                            }
                            String id = it.optString("id", "");
                            String name = it.optString("name", id);
                            String ret = null;
                            for (int i = 0; i < 8; i++) {
                                ret = doExchange(ctx, id, "包裹兑换(" + kind + ") " + name);
                                if (ret != null && ret.contains("SUCCESS")) break;
                                if (ret != null && (ret.contains("SOLD_OUT") || ret.contains("ALREADY")
                                        || ret.contains("STOCK_NOT_ENOUGH"))) break; // 抢空/已兑：重试无意义
                                sleep(400);
                            }
                            synchronized (lock) {
                                if (ret != null && ret.contains("SUCCESS")) r.success++;
                                else r.fail++;
                                r.detail.add(name + " -> " + (ret == null ? "无响应" : ret));
                                appendReport("[抢购] " + name + " -> " + (ret == null ? "无响应" : ret));
                            }
                        }
                    }
                }, "rh-parcel-grab-" + t);
                pool.add(th);
            }
            for (Thread th : pool) th.start();
            for (Thread th : pool) {
                try {
                    th.join();
                } catch (InterruptedException ignored) {
                }
            }
        } catch (Throwable t) {
            log("[parcel] grabFallback err: " + t);
        }
        return r;
    }

    /**
     * 兜底兑换直调：账本模板回放 + 参数键变体逐个尝试。
     * pointbank.upload 只认 {"benefitId":<int>}（实测字符串双引号会被服务端当非数字报错）。
     */
    private static String doExchange(Context ctx, String itemId, String label) {
        try {
            JSONObject rs = resolve(ctx, TAG_PARCEL_EXCHANGE, CAND_PARCEL_EXCHANGE, "{}", false);
            if (rs == null) return "接口未解析";
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String tpl = rs.optString("data", "{}");
            if (api.contains("point.pointbank.shoppingmall.upload")) {
                try {
                    String replay = RhProtoBook.replayData(tpl, null);
                    JSONObject j = new JSONObject(replay != null && replay.length() > 1 ? replay : "{}");
                    j.put("benefitId", Integer.parseInt(itemId.replaceAll("[^0-9]", "")));
                    org.json.JSONObject resp = call(ctx, api, ver, j.toString(), REQ_TIMEOUT_MS);
                    String ret = firstRet(resp);
                    appendReport("[" + label + "] " + api + " {benefitId:" + itemId + "} -> "
                            + (ret == null ? "无响应" : ret));
                    return ret == null ? "无响应" : ret;
                } catch (NumberFormatException nfe) {
                    // itemId 非纯数字 → 落到通用键变体尝试
                }
            }
            String last = null;
            for (String k : new String[]{"itemId", "goodsId", "skuId", "benefitId", "prizeId", "giftId", "id"}) {
                JSONObject extras = new JSONObject();
                extras.put(k, itemId);
                org.json.JSONObject resp = call(ctx, api, ver, RhProtoBook.replayData(tpl, extras), REQ_TIMEOUT_MS);
                last = firstRet(resp);
                appendReport("[" + label + "] " + api + " {" + k + ":" + itemId + "} -> "
                        + (last == null ? "无响应" : last));
                if (last != null && last.contains("SUCCESS")) return last;
                if (last != null && (last.contains("SOLD_OUT") || last.contains("ALREADY"))) return last;
                sleep(600);
            }
            return last == null ? "无响应" : last;
        } catch (Throwable t) {
            return "异常: " + t;
        }
    }

    /* ==================== 通用工具 ==================== */

    /** 进程内直调一个 mtop 接口并等待响应落盘（复用 RhPondTask.callAndWait：先删旧文件再发再轮询） */
    /**
     * v1.3.3 通道分流：包裹星球是【菜鸟】玩法（cainiao.wireless 包内），请求按域名自动分流——
     *   mtop.taobao.idle.*  → 闲鱼自有协议栈直调（RhPondTask.callAndWait）
     *   mtop.cainiao.*      → 菜鸟借壳中继（RhCainiao.callApi：广播→pending→setter 改写→su 读响应）
     * 原实现一律走闲鱼直调，菜鸟域接口在闲鱼侧必然 FAIL_SYS_API_NOT_FOUNDED → 列表永远空。
     */
    private static org.json.JSONObject call(Context ctx, String api, String ver, String data, long timeoutMs) {
        try {
            String a = api == null ? "" : api;
            if (a.startsWith("mtop.cainiao.") || a.startsWith("mtop.com.cainiao.")) {
                return RhCainiao.callApiRelay(ctx, api, ver, data, "parcel", timeoutMs);
            }
            String body = RhPondTask.callAndWait(ctx, api, ver, data, api, timeoutMs);
            if (body == null || body.length() == 0) return null;
            return new org.json.JSONObject(body);
        } catch (Throwable t) {
            log("[parcel] call " + api + " err: " + t);
            return null;
        }
    }

    /** 直调候选表：首个非「接口不存在」且（列表类要求 items 非空）的候选即用 */
    private static String call(Context ctx, String[] cands, String tag, String data, long timeoutMs) {
        try {
            JSONObject rs = resolve(ctx, tag, cands, "{}", true);
            if (rs == null) return null;
            String body = RhPondTask.callAndWait(ctx, rs.optString("api"), rs.optString("version", "1.0"),
                    data, rs.optString("api"), timeoutMs);
            return body;
        } catch (Throwable t) {
            log("[parcel] call(cands) " + tag + " err: " + t);
            return null;
        }
    }

    /** 商品列表提取（复用 RhExchange.extractItems）+ 剔除 categoryMetadataList 类目表噪声 */
    private static List<JSONObject> itemsOf(org.json.JSONObject resp) {
        List<JSONObject> out = new ArrayList<>();
        try {
            for (JSONObject it : RhExchange.extractItems(resp)) {
                if (!it.optString("path", "").contains("categoryMetadataList")) out.add(it);
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 用服务端 systemTime 校准本地钟（抢购准点依赖） */
    private static void syncClock(org.json.JSONObject resp) {
        try {
            String st = resp.optString("systemTime", null);
            if (st == null || st.isEmpty()) {
                JSONObject d = resp.optJSONObject("data");
                if (d != null) st = d.optString("systemTime", null);
            }
            if (st != null && !st.isEmpty()) RhGrab.syncClock(st);
        } catch (Throwable ignored) {
        }
    }

    private static String firstRet(org.json.JSONObject resp) {
        if (resp == null) return null;
        org.json.JSONArray ret = resp.optJSONArray("ret");
        return ret != null && ret.length() > 0 ? ret.optString(0) : String.valueOf(resp.opt("ret"));
    }

    private static boolean hasSuccess(org.json.JSONObject j) {
        try {
            org.json.JSONArray ret = j.optJSONArray("ret");
            if (ret != null) {
                for (int i = 0; i < ret.length(); i++) {
                    if (ret.optString(i).contains("SUCCESS")) return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static org.json.JSONObject parse(String body) {
        if (body == null || body.length() == 0) return null;
        try {
            return new org.json.JSONObject(body);
        } catch (Throwable t) {
            return null;
        }
    }

    private static String briefRet(String body) {
        org.json.JSONObject j = parse(body);
        if (j == null) return body == null ? "无响应" : "响应异常";
        return firstRet(j) == null ? "ret解析失败" : firstRet(j);
    }

    private static String normalizeKind(String kind) {
        if (kind == null) return KIND_NORMAL;
        String k = kind.trim().toLowerCase(Locale.US);
        if (KIND_LEVEL.equals(k) || "等级".equals(k) || "levelup".equals(k)) return KIND_LEVEL;
        if (KIND_ORDER.equals(k) || "下单".equals(k)) return KIND_ORDER;
        return KIND_NORMAL;
    }

    private static String kindLabel(String kind) {
        if (KIND_LEVEL.equals(kind)) return "探索等级兑换";
        if (KIND_ORDER.equals(kind)) return "下单兑换";
        return "普通兑换";
    }

    private static boolean contains(String[] arr, String v) {
        for (String s : arr) {
            if (s.equals(v)) return true;
        }
        return false;
    }

    private static Context ctxOr(Context c) {
        return c != null ? c : FishMtopHook.appCtx;
    }

    private static String errJson(String kind, String msg) {
        try {
            JSONObject j = new JSONObject();
            j.put("kind", kind);
            j.put("error", msg);
            return j.toString();
        } catch (Throwable t) {
            return "{\"kind\":\"" + kind + "\",\"error\":\"" + msg + "\"}";
        }
    }

    /**
     * socket 指令分发（v1.3.0 UI 磁贴触发用）：
     * PARCEL task|open|sharecard|level|order|normal|fragment
     */
    public static String dispatch(Context ctx, String fn) {
        if (fn == null) fn = "";
        switch (fn.trim()) {
            case "task": return runTasks(ctx);
            case "open": return openParcel(ctx);
            case "sharecard": return openShareCard(ctx);
            case "level": return exchangeList(ctx, "level");
            case "order": return exchangeList(ctx, "order");
            case "normal": return exchangeList(ctx, "normal");
            case "fragment": return fragmentCount(ctx);
            default:
                return "用法：PARCEL task|open|sharecard|level|order|normal|fragment\n"
                        + "  task       做任务得碎片（自动完成+领取）\n"
                        + "  open       自动开包裹\n"
                        + "  sharecard  开启瓜分卡\n"
                        + "  level      探索等级兑换列表\n"
                        + "  order      下单兑换列表\n"
                        + "  normal     普通兑换列表\n"
                        + "  fragment   实时碎片数量";
        }
    }

    private static String now() {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
                    .format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static String hm() {
        try {
            return new java.text.SimpleDateFormat("HH:mm:ss", Locale.US)
                    .format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    private static void writeCache(String name, String content) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return;
            File f = new File(c.getExternalCacheDir(), name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 追加报告（external cache rh_parcel_report.txt，尾部 6KB 截断防膨胀） */
    private static void appendReport(String line) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return;
            File f = new File(c.getExternalCacheDir(), "rh_parcel_report.txt");
            String old = f.exists() ? readFile(f) : "";
            String out = old + hm() + " " + line + "\n";
            if (out.length() > 6000) out = out.substring(out.length() - 6000);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(out);
            w.close();
            log("[parcel] " + line);
        } catch (Throwable ignored) {
        }
    }

    private static void writeReport(String text) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c != null) {
                File f = new File(c.getExternalCacheDir(), "rh_parcel_report.txt");
                String old = f.exists() ? readFile(f) : "";
                String out = old + "\n" + text;
                if (out.length() > 6000) out = out.substring(out.length() - 6000);
                java.io.FileWriter w = new java.io.FileWriter(f, false);
                w.write(out);
                w.close();
            }
        } catch (Throwable ignored) {
        }
        RhFileLog.write(text);
    }

    private static String readFile(File f) {
        try {
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            byte[] b = new byte[in.available()];
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, "UTF-8") : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
