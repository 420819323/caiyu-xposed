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

import de.robv.android.xposed.XposedBridge;

/**
 * v1.3.0 天天领红包 / 攒金豆引擎（RhRedPacket）：
 *  1. 🫘 攒金豆每日任务（runTasks）：拉任务列表 → ACCEPTED 触发推进 → AWARD 逐个领取
 *  2. 🏪 金豆兑换商品列表（exchangeList）：kind="redpacket"(红包列表)/"physical"(实物列表)，
 *     返回 {kind, items:[...]}，列表后面实时显示金豆数量（beanCount）
 *  3. 🔢 实时金豆数量（beanCount）：返回纯数字字符串
 *  4. ☑️ 多选到点抢购（grab）：红包/实物各自到点 N 线程连发（内部 RhGrab.grabBatch）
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
public final class RhRedPacket {

    private RhRedPacket() {}

    /* ==================== tag 常量（自有账本键，风格同 RhProtoBook.TAG_*_EXCHANGE） ==================== */

    /** 攒金豆任务列表 */
    public static final String TAG_BEAN_TASKS = "bean.tasks";
    /** 攒金豆触发推进 */
    public static final String TAG_BEAN_TRIGGER = "bean.trigger";
    /** 攒金豆领取 */
    public static final String TAG_BEAN_AWARD = "bean.award";
    /** 金豆兑换商品列表（两类共用；kind 走参数区分） */
    public static final String TAG_BEAN_EXCHANGE_LIST = "bean.exchangelist";
    /** 金豆兑换动作 */
    public static final String TAG_BEAN_EXCHANGE = "bean.exchange";
    /** 实时金豆数量 */
    public static final String TAG_BEAN_COUNT = "bean.count";
    /** 天天领红包列表（红包签到/活动列表） */
    public static final String TAG_REDPACKET_LIST = "redpacket.list";
    /** 天天领红包领取 */
    public static final String TAG_REDPACKET_DRAW = "redpacket.draw";

    /* ==================== 候选接口表（真机抓到后账本模板优先） ==================== */

    /** 攒金豆任务列表（含闲鱼金币任务通用身，金豆任务与金币任务同页聚合） */
    private static final String[] CAND_BEAN_TASKS = {
            "mtop.taobao.idle.bean.task.list",
            "mtop.taobao.idle.coin.task.list",
            "mtop.taobao.idle.bean.mission.list",
            "mtop.taobao.idle.bean.task.query",
            "mtop.taobao.idle.redpacket.task.list",
            "mtop.taobao.idle.oliver.show",
            "mtop.taobao.idle.task.queryolivertasklist",
    };

    /** 攒金豆触发推进（ACCEPTED → 可领） */
    private static final String[] CAND_BEAN_TRIGGER = {
            "mtop.taobao.idle.bean.task.trigger",
            "mtop.taobao.idle.coin.task.trigger",
            "mtop.taobao.idle.cube.task.trigger",
            "mtop.taobao.idle.task.uploadolivertasktrigger",
            "mtop.taobao.idle.bean.task.upload",
            "mtop.taobao.idle.bean.task.do",
            "mtop.taobao.idle.bean.task.complete",
    };

    /** 攒金豆领取（含闲鱼通用 oliver 领奖身兜底） */
    private static final String[] CAND_BEAN_AWARD = {
            "mtop.taobao.idle.bean.task.award",
            "mtop.taobao.idle.coin.task.award",
            "mtop.taobao.idle.joy.community.activity.task.award",
            "mtop.taobao.idle.task.getolivertaskbenefit",
            "mtop.taobao.idle.bean.task.reward",
            "mtop.taobao.idle.bean.task.benefit",
    };

    /** 金豆兑换商品列表（两类共用；kind 走请求参数区分红包/实物） */
    private static final String[] CAND_BEAN_EXCHANGE_LIST = {
            // v1.3.3 金豆兑换（天天领红包）是【菜鸟】玩法：菜鸟域候选（借壳中继；真名待学习）
            "mtop.cainiao.redpacket.exchange.list.cn",
            "mtop.cainiao.hongbao.exchange.list.cn",
            "mtop.cainiao.redpacket.goods.list.cn",
            "mtop.cainiao.bean.exchange.list.cn",
            "mtop.cainiao.guajiang.redpacket.list.cn",
            "mtop.cainiao.cnactivitycenter.v2.redpacket.list.cn",
            // 闲鱼域候选（历史兼容）
            "mtop.taobao.idle.bean.exchange.list",
            "mtop.taobao.idle.coin.exchange.list",
            "mtop.taobao.idle.bean.shop.list",
            "mtop.taobao.idle.bean.store.list",
            "mtop.taobao.idle.bean.mall.list",
            "mtop.taobao.idle.bean.goods.list",
            "mtop.taobao.idle.redpacket.exchange.list",
            "mtop.taobao.idle.point.pointbank.shoppingmall",   // 积分商城统一身（金豆商城码）
    };

    /** 金豆兑换动作 */
    private static final String[] CAND_BEAN_EXCHANGE = {
            "mtop.taobao.idle.bean.exchange",
            "mtop.taobao.idle.coin.exchange",
            "mtop.taobao.idle.bean.shop.exchange",
            "mtop.taobao.idle.bean.exchange.do",
            "mtop.taobao.idle.coin.exchange.do",
            "mtop.taobao.idle.bean.goods.exchange",
            "mtop.taobao.idle.point.pointbank.shoppingmall.upload",
    };

    /** 实时金豆数量（账户资产/主页均可透出金豆数） */
    private static final String[] CAND_BEAN_COUNT = {
            "mtop.taobao.idle.bean.account.info",
            "mtop.taobao.idle.bean.user.info",
            "mtop.taobao.idle.bean.asset",
            "mtop.taobao.idle.bean.count",
            "mtop.taobao.idle.bean.wallet",
            "mtop.taobao.idle.coin.account.info",
            "mtop.taobao.idle.bean.home",
            "mtop.taobao.idle.bean.mine",
    };

    /** 天天领红包：红包列表（签到/活动页） */
    private static final String[] CAND_REDPACKET_LIST = {
            "mtop.taobao.idle.redpacket.list",
            "mtop.taobao.idle.redpacket.home",
            "mtop.taobao.idle.redpacket.daily.list",
            "mtop.taobao.idle.redpacket.activity.list",
            "mtop.taobao.idle.bean.redpacket.list",
            "mtop.taobao.idle.coin.redpacket.list",
    };

    /** 天天领红包：领取 */
    private static final String[] CAND_REDPACKET_DRAW = {
            "mtop.taobao.idle.redpacket.draw",
            "mtop.taobao.idle.redpacket.receive",
            "mtop.taobao.idle.redpacket.signin",
            "mtop.taobao.idle.coin.signin",
            "mtop.taobao.idle.redpacket.claim",
    };

    /** 金豆商城码（pointbank shoppingmall 的 pointProductCode；真机抓到以账本模板为准） */
    private static final String BEAN_PRODUCT_CODE = "XIANYU_BEAN";

    /* ==================== 常量 ==================== */

    private static final long REQ_TIMEOUT_MS = 15000;
    /** 进程内探测缓存：tag(或 tag@kind) -> api@version */
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();
    /** 金豆数字段候选（模块专属键优先，通用键兜底） */
    private static final String[] BEAN_NUM_KEYS = {
            "beanNum", "beanCount", "beanTotal", "totalBean", "beanBalance",
            "count", "num", "amount", "balance", "remain", "total",
    };
    /** 两类兑换的 kind */
    private static final String KIND_REDPACKET = "redpacket", KIND_PHYSICAL = "physical";

    /* ==================== 1. 攒金豆每日任务 ==================== */

    /**
     * 攒金豆每日任务自动完成 + 领取：
     * 拉任务列表 → ACCEPTED 触发推进到可领 → AWARD 逐个领取 → 复核输出当前金豆数。
     * 返回报告文本（同时写 rh_redpacket_report.txt）。
     */
    public static String runTasks(Context ctx) {
        Context c = ctxOr(ctx);
        long t0 = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        sb.append("🫘 攒金豆任务报告 ").append(now()).append('\n');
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
                        String body = call(c, CAND_BEAN_TRIGGER, TAG_BEAN_TRIGGER, data.toString(), 5000);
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
            if (nAward > 0) sb.append("[2] 领金豆 ").append(nAward).append(" 个:\n");
            for (JSONObject t : tasks) {
                try {
                    if (!"AWARD".equals(t.optString("idleTaskStatus", t.optString("status", "")))) continue;
                    String tid = taskId(t);
                    JSONObject data = awardData(t, tid);
                    String body = call(c, CAND_BEAN_AWARD, TAG_BEAN_AWARD, data.toString(), 6000);
                    org.json.JSONObject rj = parse(body);
                    boolean ok = rj != null && hasSuccess(rj);
                    int bean = 0;
                    if (ok) {
                        bean = rewardNum(rj);
                        gain += bean;
                    }
                    if (ok) {
                        okCnt++;
                        sb.append("  ✓ ").append(tid).append(' ').append(taskTitle(t))
                                .append(" +").append(bean).append(" 金豆\n");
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
                        .append(" 共+").append(gain).append(" 金豆\n");
            }
            sb.append("[3] 复核: 当前金豆 ").append(beanCount(c)).append('\n');
            sb.append("耗时 ").append((System.currentTimeMillis() - t0) / 1000).append("s\n");
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
        writeReport(sb.toString());
        return sb.toString();
    }

    /* ==================== 2. 金豆兑换商品列表 ==================== */

    /**
     * 金豆兑换商品列表：
     * kind="redpacket"(红包列表)/"physical"(实物列表)，其余按 redpacket。
     * 返回 JSON 文本 {kind, api, source, ret, count, bean, items:[{id,name,price,stock,openTime,...}]}；
     * 失败返回 {kind, error:"..."}。
     */
    public static String exchangeList(Context ctx, String kind) {
        Context c = ctxOr(ctx);
        String k = normalizeKind(kind);
        try {
            String tagKey = TAG_BEAN_EXCHANGE_LIST + "@" + k;
            JSONObject rs = resolve(c, tagKey, CAND_BEAN_EXCHANGE_LIST, "{}", true);
            if (rs == null) {
                return errJson(k, "金豆兑换接口未解析（先打开一次菜鸟APP的「天天领红包」页让模块学会——真实接口自动抓取入账，一次学习长期自动）");
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String data;
            if (api.contains("point.pointbank.shoppingmall")) {
                // 积分商城统一身：带金豆商城码 + 分页/库存开关
                data = mallData(rs.optString("data", "{}"), BEAN_PRODUCT_CODE);
            } else {
                data = RhProtoBook.replayData(rs.optString("data", "{}"), kindExtras(k));
            }
            org.json.JSONObject resp = call(c, api, ver, data, REQ_TIMEOUT_MS);
            // v1.3.2 learn 模板过期兜底：API 已下线（FAIL_SYS_API_NOT_FOUNDED）→
            // 回退 pointbank 积分商城统一身（金豆商城码），保证列表必出
            if (resp != null && firstRet(resp) != null
                    && firstRet(resp).contains("FAIL_SYS_API_NOT_FOUNDED")
                    && !"mtop.taobao.idle.point.pointbank.shoppingmall".equals(api)) {
                log("[bean] learn api dead (" + api + "), fallback to pointbank");
                String fb = mallData(rs.optString("data", "{}"), BEAN_PRODUCT_CODE);
                org.json.JSONObject resp2 = call(c, "mtop.taobao.idle.point.pointbank.shoppingmall",
                        "2.0", fb, REQ_TIMEOUT_MS);
                if (resp2 != null && firstRet(resp2) != null
                        && firstRet(resp2).contains("SUCCESS")) {
                    api = "mtop.taobao.idle.point.pointbank.shoppingmall";
                    resp = resp2;
                }
            }
            if (resp == null) return errJson(k, "兑换商品列表无响应");
            syncClock(resp);
            List<JSONObject> real = itemsOf(resp);
            JSONObject out = new JSONObject();
            out.put("kind", k);
            out.put("api", api);
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("count", real.size());
            out.put("bean", beanCount(c)); // 列表后面实时显示金豆数量
            out.put("items", new JSONArray(real));
            writeCache("rh_redpacket_shop_" + k + ".json", out.toString());
            log("[bean] exchangeList kind=" + k + " " + api + " items=" + real.size());
            return out.toString();
        } catch (Throwable t) {
            return errJson(k, "兑换商品列表异常: " + t);
        }
    }

    /* ==================== 3. 实时金豆数量 ==================== */

    /**
     * 实时金豆数量：返回纯数字字符串（如 "5600"）；查不到返回 "0"（原因写运行日志）。
     * 供列表后面实时显示金豆数量。
     */
    public static String beanCount(Context ctx) {
        return queryCount(ctxOr(ctx), TAG_BEAN_COUNT, CAND_BEAN_COUNT, BEAN_NUM_KEYS, "金豆");
    }

    /* ==================== 4. 多选到点抢购 ==================== */

    /**
     * 多选到点抢购（红包/实物各自）：
     * 先拉对应 kind 的最新兑换列表（顺带校准北京时间），按勾选 id 组货，
     * 到点 N 线程连发（内部 RhGrab.grabBatch）。
     * 返回报告文本（同时写 rh_redpacket_report.txt）。
     */
    public static String grab(Context ctx, String kind, List<String> checkedIds) {
        Context c = ctxOr(ctx);
        String k = normalizeKind(kind);
        StringBuilder sb = new StringBuilder();
        try {
            if (checkedIds == null || checkedIds.isEmpty()) return "未勾选任何「" + kindLabel(k) + "」商品";
            sb.append("🫘 金豆兑换抢购（").append(kindLabel(k)).append("）").append(now()).append('\n');
            String listJson = exchangeList(c, k);
            List<JSONObject> items = RhGrab.pickChecked(listJson, checkedIds);
            if (items.isEmpty()) items = RhGrab.buildItems(checkedIds, null);
            sb.append("目标 ").append(items.size()).append(" 项，").append(RhGrab.DEFAULT_THREADS)
                    .append(" 线程\n");
            String tag = batchTag(TAG_BEAN_EXCHANGE, CAND_BEAN_EXCHANGE);
            RhGrab.GrabResult gr;
            if (tag != null) {
                gr = RhGrab.grabBatch(tag, CAND_BEAN_EXCHANGE, items, RhGrab.DEFAULT_THREADS, 0);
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

    /* ==================== 天天领红包列表 / 领取 ==================== */

    /**
     * 天天领红包：红包列表 + 逐个领取（红包签到/活动入口）。
     * 返回报告文本（同时写 rh_redpacket_report.txt）。
     */
    public static String redPacketList(Context ctx) {
        Context c = ctxOr(ctx);
        StringBuilder sb = new StringBuilder();
        try {
            sb.append("🧧 天天领红包 ").append(now()).append('\n');
            JSONObject rs = resolve(c, TAG_REDPACKET_LIST, CAND_REDPACKET_LIST, "{}", false);
            if (rs == null) {
                sb.append("红包列表接口未解析（先在闲鱼里打开一次天天领红包让模块学会）\n");
                writeReport(sb.toString());
                return sb.toString();
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String data = RhProtoBook.replayData(rs.optString("data", "{}"), null);
            org.json.JSONObject resp = call(c, api, ver, data, REQ_TIMEOUT_MS);
            if (resp == null) {
                sb.append("红包列表无响应\n");
                writeReport(sb.toString());
                return sb.toString();
            }
            syncClock(resp);
            int drawn = 0, failed = 0;
            for (JSONObject it : itemsOf(resp)) {
                String id = it.optString("id", "");
                if (id.isEmpty()) continue;
                String st = it.optString("status", "");
                if (st.contains("已领") || st.contains("RECEIVED")) continue;
                JSONObject extras = new JSONObject();
                extras.put("packetId", id);
                extras.put("id", id);
                String drawBody = call(c, CAND_REDPACKET_DRAW, TAG_REDPACKET_DRAW,
                        RhProtoBook.replayData("{}", extras).toString(), REQ_TIMEOUT_MS);
                String ret = firstRet(parse(drawBody));
                boolean ok = ret != null && ret.contains("SUCCESS");
                if (ok) drawn++;
                else failed++;
                sb.append("  ").append(ok ? "✓" : "✗").append(' ').append(it.optString("name", id))
                        .append(" -> ").append(ret == null ? "无响应" : ret).append('\n');
                sleep(1200); // 防频控
            }
            sb.append("小计: 领取成功 ").append(drawn).append(" 失败 ").append(failed).append('\n');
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
        // pointbank 排最后：金豆专属接口模板优先，商城统一身仅作终选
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
                log("[bean] probe " + cand + " ret=" + ret + " items=0 (skip)");
                continue;
            }
            String v = String.valueOf(r.opt("v"));
            if (v == null || v.equals("null") || v.length() == 0) v = "1.0";
            RESOLVED.put(tag, cand + "@" + v);
            log("[bean] probe resolved " + tag + " -> " + cand + " v" + v + " (" + ret + ")");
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
        log("[bean] resolve FAILED for " + tag + "（无模板且候选全灭——请在闲鱼手动做一次该动作让模块学会）");
        return null;
    }

    /** 探测/兜底参数：pointbank 商城必须带 pointProductCode，否则返回空列表 */
    private static String probeDataFor(String cand) {
        if (cand == null) return "{}";
        if (cand.contains("point.pointbank.shoppingmall")) {
            return "{\"pointProductCode\":\"" + BEAN_PRODUCT_CODE + "\",\"pageNumber\":1,"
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

    /** 两类兑换的探测参数标记（真机抓到后以账本模板为准） */
    private static JSONObject kindExtras(String kind) {
        JSONObject j = new JSONObject();
        try {
            j.put("goodsType", KIND_PHYSICAL.equals(kind) ? "PHYSICAL" : "REDPACKET");
            j.put("kind", kind);
            j.put("pageNumber", 1);
            j.put("pageSize", 23);
        } catch (Throwable ignored) {
        }
        return j;
    }

    /* ==================== 任务解析辅助 ==================== */

    /** 拉任务列表（列表类接口：账本模板/手动绑定优先，候选探测兜底） */
    private static List<JSONObject> fetchTaskList(Context c) {
        try {
            JSONObject rs = resolve(c, TAG_BEAN_TASKS, CAND_BEAN_TASKS, "{}", true);
            if (rs == null) return null;
            String data = RhProtoBook.replayData(rs.optString("data", "{}"), null);
            org.json.JSONObject resp = call(c, rs.optString("api"), rs.optString("version", "1.0"),
                    data, REQ_TIMEOUT_MS);
            if (resp == null) return null;
            syncClock(resp);
            return extractTasks(resp);
        } catch (Throwable t) {
            log("[bean] fetchTaskList err: " + t);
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

    /** 领取响应里的金豆收益（取数字字段，无则 0） */
    private static int rewardNum(org.json.JSONObject rj) {
        try {
            long n = findNum(rj, new String[]{"beanNum", "beanCount", "rewardNum",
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
                    log("[bean] " + label + "数量 " + n + " <- " + api);
                    return String.valueOf(n);
                }
                log("[bean] " + label + "数量接口 " + api + " 未透出数字，换下一个候选");
            }
        } catch (Throwable t) {
            log("[bean] queryCount err: " + t);
        }
        return "0";
    }

    /** 递归找数字字段（模块专属键优先，通用键兜底）；跳过对象/数组值，容忍 "5,600个" 形态 */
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
            log("[bean] batchTag 复用已学的积分商城兑换模板 " + RhProtoBook.TAG_COIN_EXCHANGE);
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
                                ret = doExchange(ctx, id, "金豆兑换(" + kind + ") " + name);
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
                }, "rh-bean-grab-" + t);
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
            log("[bean] grabFallback err: " + t);
        }
        return r;
    }

    /**
     * 兜底兑换直调：账本模板回放 + 参数键变体逐个尝试。
     * pointbank.upload 只认 {"benefitId":<int>}（实测字符串双引号会被服务端当非数字报错）。
     */
    private static String doExchange(Context ctx, String itemId, String label) {
        try {
            JSONObject rs = resolve(ctx, TAG_BEAN_EXCHANGE, CAND_BEAN_EXCHANGE, "{}", false);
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
     * v1.3.3 通道分流：金豆兑换（天天领红包）是【菜鸟】玩法，请求按域名自动分流——
     *   mtop.cainiao.* → 菜鸟借壳中继；mtop.taobao.idle.* → 闲鱼直调（保留兼容）。
     */
    private static org.json.JSONObject call(Context ctx, String api, String ver, String data, long timeoutMs) {
        try {
            String a = api == null ? "" : api;
            if (a.startsWith("mtop.cainiao.") || a.startsWith("mtop.com.cainiao.")) {
                return RhCainiao.callApiRelay(ctx, api, ver, data, "bean", timeoutMs);
            }
            String body = RhPondTask.callAndWait(ctx, api, ver, data, api, timeoutMs);
            if (body == null || body.length() == 0) return null;
            return new org.json.JSONObject(body);
        } catch (Throwable t) {
            log("[bean] call " + api + " err: " + t);
            return null;
        }
    }

    /** 直调候选表：先解析（账本/手动绑定优先），拿到接口再发请求 */
    private static String call(Context ctx, String[] cands, String tag, String data, long timeoutMs) {
        try {
            JSONObject rs = resolve(ctx, tag, cands, "{}", true);
            if (rs == null) return null;
            return RhPondTask.callAndWait(ctx, rs.optString("api"), rs.optString("version", "1.0"),
                    data, rs.optString("api"), timeoutMs);
        } catch (Throwable t) {
            log("[bean] call(cands) " + tag + " err: " + t);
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
        String r = firstRet(j);
        return r == null ? "ret解析失败" : r;
    }

    private static String normalizeKind(String kind) {
        if (kind == null) return KIND_REDPACKET;
        String k = kind.trim().toLowerCase(Locale.US);
        if (KIND_PHYSICAL.equals(k) || "实物".equals(k) || "goods".equals(k)) return KIND_PHYSICAL;
        return KIND_REDPACKET;
    }

    private static String kindLabel(String kind) {
        return KIND_PHYSICAL.equals(kind) ? "实物列表" : "红包列表";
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
     * REDPACKET task|redpacket|physical|bean
     */
    public static String dispatch(Context ctx, String fn) {
        if (fn == null) fn = "";
        switch (fn.trim()) {
            case "task": return runTasks(ctx);
            case "redpacket": return exchangeList(ctx, "redpacket");
            case "physical": return exchangeList(ctx, "physical");
            case "bean": return beanCount(ctx);
            case "draw": return redPacketList(ctx);
            default:
                return "用法：REDPACKET task|redpacket|physical|bean|draw\n"
                        + "  task      攒金豆每日任务（自动完成+领取）\n"
                        + "  redpacket 红包兑换列表\n"
                        + "  physical  实物兑换列表\n"
                        + "  bean      实时金豆数量\n"
                        + "  draw      天天领红包：红包列表+领取";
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

    /** 追加报告（external cache rh_redpacket_report.txt，尾部 6KB 截断防膨胀） */
    private static void appendReport(String line) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return;
            File f = new File(c.getExternalCacheDir(), "rh_redpacket_report.txt");
            String old = f.exists() ? readFile(f) : "";
            String out = old + hm() + " " + line + "\n";
            if (out.length() > 6000) out = out.substring(out.length() - 6000);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(out);
            w.close();
            log("[bean] " + line);
        } catch (Throwable ignored) {
        }
    }

    private static void writeReport(String text) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c != null) {
                File f = new File(c.getExternalCacheDir(), "rh_redpacket_report.txt");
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
