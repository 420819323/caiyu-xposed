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
 * v1.3.0 勋章商店引擎（RhMedal）：
 *  1. 🏅 勋章商店商品列表（shopList）：拉取可兑换商品
 *     {items:[{id,name,price(勋章数),stock,openTime}]}，供 UI 勾选多样抢购商品
 *  2. 🔢 勋章数量实时查询（medalCount）：mtop.taobao.idle.medal.* / user.medal.* 候选探测，
 *     返回纯数字字符串（功能项后面实时显示勋章数量用）
 *  3. ⏰ 每日定时多线程抢购（grab）：勾选 id → 拉到点 → 多线程连发（内部 RhGrab.grabBatch）
 *
 * 接口解析三级策略（与 RhExchange 同构；tag 常量自持，不改 RhProtoBook）：
 *   1) ConfigManager.apiOverrides 手动绑定（最高优先）
 *   2) RhProtoBook 协议账本模板（真机抓到后账本模板优先——用户在闲鱼手动打开一次勋章商店即学会）
 *   3) 候选接口逐个探测（非 FAIL_SYS_API_NOT_FOUNDED 且列表非空即命中，进程内 ConcurrentHashMap 缓存）
 *
 * 请求发送复用 RhPondTask.callAndWait（ApiDirect 直调闲鱼自有协议栈 + 轮询 rh_resp_<尾段>.json，
 * 调用前先 delete 旧响应文件）；商品提取复用 RhExchange.extractItems 并剔除 categoryMetadataList 噪声。
 * 全部方法静态、try-catch 兜底不抛异常；仅在闲鱼主进程内被调用。
 */
public final class RhMedal {

    private RhMedal() {}

    /* ==================== tag 常量（自有账本键，风格同 RhProtoBook.TAG_*_EXCHANGE） ==================== */

    /** 勋章商店商品列表 */
    public static final String TAG_MEDAL_SHOPLIST = "medal.shoplist";
    /** 勋章数量（账户资产） */
    public static final String TAG_MEDAL_COUNT = "medal.count";
    /** 勋章兑换 / 抢购动作 */
    public static final String TAG_MEDAL_EXCHANGE = "medal.exchange";

    /* ==================== 候选接口表（真机抓到后账本模板优先） ==================== */

    /** 勋章商店商品列表：pointbank 商城为积分商城统一身（换 pointProductCode 即勋章商城），其余为勋章系常见形态 */
    private static final String[] CAND_MEDAL_SHOPLIST = {
            "mtop.taobao.idle.point.pointbank.shoppingmall",   // 积分商城统一身（勋章商城码 XIANYU_MEDAL）
            "mtop.taobao.idle.medal.shop.list",
            "mtop.taobao.idle.medal.store.list",
            "mtop.taobao.idle.medal.mall.list",
            "mtop.taobao.idle.medal.goods.list",
            "mtop.taobao.idle.medal.shop.goods.list",
            "mtop.taobao.idle.medal.exchange.list",
            "mtop.taobao.idle.user.medal.shop.list",
    };

    /** 勋章数量：medal.* / user.medal.* 两族候选（账户资产/钱包/主页均可透出勋章数） */
    private static final String[] CAND_MEDAL_COUNT = {
            "mtop.taobao.idle.medal.account.info",
            "mtop.taobao.idle.medal.user.info",
            "mtop.taobao.idle.user.medal.info",
            "mtop.taobao.idle.medal.count",
            "mtop.taobao.idle.medal.asset.info",
            "mtop.taobao.idle.medal.home",
            "mtop.taobao.idle.medal.mine",
            "mtop.taobao.idle.medal.wallet",
    };

    /** 勋章兑换：pointbank.upload 只认 benefitId(int)（与鱼塘/闲鱼币商城同一兑换身），其余为勋章系兑换形态 */
    private static final String[] CAND_MEDAL_EXCHANGE = {
            "mtop.taobao.idle.point.pointbank.shoppingmall.upload",
            "mtop.taobao.idle.medal.exchange",
            "mtop.taobao.idle.medal.shop.exchange",
            "mtop.taobao.idle.medal.exchange.do",
            "mtop.taobao.idle.medal.goods.exchange",
            "mtop.taobao.idle.user.medal.exchange",
            "mtop.taobao.idle.medal.redeem",
            "mtop.taobao.idle.medal.draw",
    };

    /** 勋章商城码（pointbank shoppingmall 的 pointProductCode；真机抓到以账本模板为准） */
    private static final String MEDAL_PRODUCT_CODE = "XIANYU_MEDAL";

    /* ==================== 常量 ==================== */

    private static final long REQ_TIMEOUT_MS = 15000;
    /** 进程内探测缓存：tag -> api@version */
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();
    /** 勋章数字段候选（按优先级；含中文单位/千分位的值走数字提取） */
    private static final String[] MEDAL_NUM_KEYS = {
            "medalNum", "medalCount", "medalTotal", "totalMedal", "medalBalance",
            "count", "num", "amount", "balance", "remain", "total",
    };

    /* ==================== 对外能力 ==================== */

    /**
     * 勋章商店商品列表。
     * 返回 JSON 文本：{api, source, ret, count, items:[{id,name,price,stock,openTime,...}]}；
     * 失败返回 {error:"..."}（调用方按 JSON 解析，items 缺失即失败）。
     */
    public static String shopList(Context ctx) {
        return shopList(ctx, null);
    }

    /** v1.3.5 多页合并：pointbank 分页拉取 pages 页 items 合并（一分兑第2页=一分兑商品，第1页=精选） */
    public static String shopListPages(Context ctx, String productCodeOverride, int pages) {
        try {
            JSONObject first = new JSONObject(shopList(ctx, productCodeOverride));
            org.json.JSONArray all = first.optJSONArray("items");
            if (all == null) all = new org.json.JSONArray();
            JSONObject rs = resolve(ctxOr(ctx), TAG_MEDAL_SHOPLIST, CAND_MEDAL_SHOPLIST, "{}", true);
            String api = "mtop.taobao.idle.point.pointbank.shoppingmall";
            String ver = "2.0";
            for (int p = 2; p <= pages; p++) {
                String data = mallData(rs == null ? "{}" : rs.optString("data", "{}"), productCodeOverride);
                JSONObject dj = new JSONObject(data);
                dj.put("pageNumber", p);
                org.json.JSONObject resp = call(ctxOr(ctx), api, ver, dj.toString(), REQ_TIMEOUT_MS);
                if (resp == null) break;
                List<JSONObject> its = itemsOf(resp);
                if (its.isEmpty()) break;
                for (JSONObject it : its) all.put(it);
            }
            first.put("items", all);
            first.put("count", all.length());
            return first.toString();
        } catch (Throwable t) {
            return errJson("多页拉取异常: " + t);
        }
    }

    /** v1.3.5 货架码重载：rush/onecent=XIANYU_BEAN（抓包实证真实抢购货架），medal=默认码 */
    public static String shopList(Context ctx, String productCodeOverride) {
        String override = productCodeOverride == null ? MEDAL_PRODUCT_CODE : productCodeOverride;
        try {
            JSONObject rs = resolve(ctxOr(ctx), TAG_MEDAL_SHOPLIST, CAND_MEDAL_SHOPLIST, "{}", true);
            String api;
            String ver;
            String data;
            org.json.JSONObject resp;
            if (rs == null) {
                // v1.3.5 账本未就绪兜底：直接走 pointbank 全量货架
                api = "mtop.taobao.idle.point.pointbank.shoppingmall";
                ver = "2.0";
                data = mallData("{}", override);
                resp = call(ctxOr(ctx), api, ver, data, REQ_TIMEOUT_MS);
            } else {
            api = rs.optString("api");
            ver = rs.optString("version", "1.0");
            if (api.contains("point.pointbank.shoppingmall")) {
                // 积分商城必须带 pointProductCode + 分页/库存开关（缺参 = FAIL_SYS_BIZPARAM_MISSED）
                data = mallData(rs.optString("data", "{}"), override);
            } else {
                data = listData(rs);
            }
            resp = call(ctxOr(ctx), api, ver, data, REQ_TIMEOUT_MS);
            }
            // v1.3.2 learn 模板过期兜底：勋章专属 API 已下线 → 回退 pointbank 积分商城（勋章码）
            if (resp != null && firstRet(resp) != null
                    && firstRet(resp).contains("FAIL_SYS_API_NOT_FOUNDED")
                    && !api.contains("point.pointbank.shoppingmall")) {
                log("[medal] learn api dead (" + api + "), fallback to pointbank");
                String fb = mallData(rs == null ? "{}" : rs.optString("data", "{}"), override);
                org.json.JSONObject resp2 = call(ctxOr(ctx),
                        "mtop.taobao.idle.point.pointbank.shoppingmall", "2.0", fb, REQ_TIMEOUT_MS);
                if (resp2 != null && firstRet(resp2) != null
                        && firstRet(resp2).contains("SUCCESS")) {
                    api = "mtop.taobao.idle.point.pointbank.shoppingmall";
                    resp = resp2;
                }
            }
            if (resp == null) return errJson("勋章商店列表无响应");
            syncClock(resp);
            List<JSONObject> real = itemsOf(resp);
            // v1.3.2 空列表兜底：任何 api SUCCESS 但 items=0（勋章商城可能不在 pointbank
            // 体系/码值漂移/专属接口空窗）→ 回退闲鱼币码全量商城列表，保证有货可勾选
            if (real.isEmpty()) {
                log("[medal] empty list from " + api + ", fallback to XIANYU_COIN mall list");
                String fb = mallData(rs == null ? "{}" : rs.optString("data", "{}"), override);
                org.json.JSONObject resp3 = call(ctxOr(ctx),
                        "mtop.taobao.idle.point.pointbank.shoppingmall", "2.0", fb, REQ_TIMEOUT_MS);
                if (resp3 != null && firstRet(resp3) != null
                        && firstRet(resp3).contains("SUCCESS")) {
                    List<JSONObject> real3 = itemsOf(resp3);
                    if (!real3.isEmpty()) {
                        api = "mtop.taobao.idle.point.pointbank.shoppingmall";
                        resp = resp3;
                        real = real3;
                    }
                }
            }
            JSONObject out = new JSONObject();
            out.put("api", api);
            out.put("source", rs == null ? "pointbank" : rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("count", real.size());
            out.put("items", new JSONArray(real));
            writeCache("rh_medal_shop.json", out.toString());
            log("[medal] shopList " + api + " items=" + real.size());
            return out.toString();
        } catch (Throwable t) {
            return errJson("勋章商店列表异常: " + t);
        }
    }

    /**
     * 实时勋章数量：返回纯数字字符串（如 "1280"）；查不到返回 "0"（原因写运行日志）。
     * 供功能项后面实时显示勋章数量。
     */
    public static String medalCount(Context ctx) {
        return queryCount(ctxOr(ctx), TAG_MEDAL_COUNT, CAND_MEDAL_COUNT, MEDAL_NUM_KEYS, "勋章");
    }

    /**
     * 每日定时多线程抢购（勋章商店）。
     * checkedIds = UI 勾选的商品 id；到点前按商品开抢时刻休眠待命，到点 N 线程连发。
     * 返回报告文本（同时写 rh_medal_report.txt）。
     */
    public static String grab(Context ctx, List<String> checkedIds) {
        StringBuilder sb = new StringBuilder();
        try {
            if (checkedIds == null || checkedIds.isEmpty()) return "未勾选任何勋章商品";
            sb.append("🏅 勋章商店抢购 ").append(now()).append('\n');
            // 1. 拉最新列表（顺带用服务端 systemTime 校准北京时间）
            String listJson = shopList(ctxOr(ctx));
            List<JSONObject> items = RhGrab.pickChecked(listJson, checkedIds);
            if (items.isEmpty()) items = RhGrab.buildItems(checkedIds, null);
            sb.append("目标 ").append(items.size()).append(" 项，").append(RhGrab.DEFAULT_THREADS).append(" 线程\n");
            // 2. 到点多线程抢购：内部 RhGrab.grabBatch（账本/手动绑定可解析时）
            String tag = batchTag(TAG_MEDAL_EXCHANGE, CAND_MEDAL_EXCHANGE);
            RhGrab.GrabResult gr;
            if (tag != null) {
                gr = RhGrab.grabBatch(tag, CAND_MEDAL_EXCHANGE, items, RhGrab.DEFAULT_THREADS, 0);
            } else {
                // 自有 tag 尚无账本模板/手动绑定：RhExchange 侧候选探测对「动作类接口」会因列表为空而落空，
                // 连发 30 次纯探测只会打爆频控——改走引擎内同语义兜底执行器（待到点 + 线程池 + 重试）
                sb.append("（勋章兑换接口未入账，走引擎内兜底执行器；建议在闲鱼手动兑换一次让模块学会）\n");
                gr = grabFallback(ctxOr(ctx), items);
            }
            sb.append("结果: ").append(gr.summary()).append('\n');
            for (String d : gr.detail) sb.append("  ▸ ").append(d).append('\n');
            writeReport("rh_medal_report.txt", sb.toString());
        } catch (Throwable t) {
            sb.append("异常: ").append(t).append('\n');
        }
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
        // v1.3.2 tag 兜底：模板可能被误打成别的 tag（实测 shoppingmall/medal.* 全落在
        // pond.giftlist/coin.rushlist 下）——按候选 api 名直取（api 名即强语义）。
        // pointbank 排最后：勋章专属接口模板优先，商城统一身仅作终选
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
                log("[medal] probe " + cand + " ret=" + ret + " items=0 (skip)");
                continue;
            }
            String v = String.valueOf(r.opt("v"));
            if (v == null || v.equals("null") || v.length() == 0) v = "1.0";
            RESOLVED.put(tag, cand + "@" + v);
            log("[medal] probe resolved " + tag + " -> " + cand + " v" + v + " (" + ret + ")");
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
        log("[medal] resolve FAILED for " + tag + "（无模板且候选全灭——请在闲鱼手动做一次该动作让模块学会）");
        return null;
    }

    /** 探测/兜底参数：pointbank 商城必须带 pointProductCode，否则返回空列表 */
    private static String probeDataFor(String cand) {
        if (cand == null) return "{}";
        if (cand.contains("point.pointbank.shoppingmall")) {
            return "{\"pointProductCode\":\"" + MEDAL_PRODUCT_CODE + "\",\"pageNumber\":1,"
                    + "\"pageSize\":23,\"withInventoryDetail\":true}";
        }
        return "{}";
    }

    /** 列表请求参数：账本模板自带正确参数（原样回放）；否则补分页 + 商城码。
     *  v1.3.2：pointbank 商城必须换成本模块 pointProductCode（勋章码），learn 模板存的
     *  是首次学习时（多为闲鱼币 XIANYU_COIN）的码，原样回放会拉错商城 → items=0。 */
    private static String listData(JSONObject rs) {
        String tpl = rs.optString("data", "{}");
        String api = rs.optString("api", "");
        if (api.contains("point.pointbank.shoppingmall")) return mallData(tpl, MEDAL_PRODUCT_CODE);
        if ("learn".equals(rs.optString("source"))) return RhProtoBook.replayData(tpl, null);
        JSONObject extras = new JSONObject();
        try {
            extras.put("pageNumber", 1);
            extras.put("pageSize", 23);
        } catch (Throwable ignored) {
        }
        return RhProtoBook.replayData(tpl, extras);
    }

    /** pointbank 商城参数重写（照 RhExchange.replayMallData 思路；模板自带 categoryId 时保留） */
    private static String mallData(String tpl, String productCode) {
        try {
            JSONObject j = new JSONObject(tpl == null || tpl.length() < 2 ? "{}" : tpl);
            j.put("pointProductCode", productCode);
            j.put("pageNumber", 1);
            j.put("pageSize", 23);
            j.put("withInventoryDetail", true);
            // v1.3.5 抓包实锤：礼品店请求必带 coinExchangeMall+categoryId；其它货架（勋章/一分兑）不能带（带=空）
            if (productCode != null && productCode.contains("FISH_POND_ANT_ENERGY")) {
                j.put("categoryId", 140001);
                j.put("coinExchangeMall", true);
            }
            return j.toString();
        } catch (Throwable t) {
            return "{\"pointProductCode\":\"" + productCode + "\",\"pageNumber\":1,\"pageSize\":23,"
                    + "\"withInventoryDetail\":true}";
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
            for (String c : cands) {
                if (!order.contains(c)) order.add(c);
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
                    log("[medal] " + label + "数量 " + n + " <- " + api);
                    return String.valueOf(n);
                }
                log("[medal] " + label + "数量接口 " + api + " 未透出数字，换下一个候选");
            }
        } catch (Throwable t) {
            log("[medal] queryCount err: " + t);
        }
        return "0";
    }

    /** 递归找数字字段（模块专属键优先，通用键兜底）；跳过对象/数组值，容忍 "1,280枚" 形态 */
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
            for (char c : String.valueOf(s).toCharArray()) {
                if (c >= '0' && c <= '9') sb.append(c);
            }
            return sb.length() == 0 ? -1 : Long.parseLong(sb.toString());
        } catch (Throwable t) {
            return -1;
        }
    }

    /* ==================== 抢购执行 ==================== */

    /**
     * grabBatch 可用的 tag：
     *  - 自有 tag 有手动绑定/账本模板 → 返回自有 tag（RhExchange.exchangeNow 解析得到）
     *  - 学到过通用积分商城兑换模板（pointbank upload，benefitId=int）→ 回退复用 coin.exchange 账本键
     *    （勋章商城与闲鱼币商城同走 pointbank.shoppingmall.upload）
     *  - 都不满足 → 返回 null（调用方走引擎内兜底执行器，避免 RhExchange 候选探测连发打爆频控）
     */
    private static String batchTag(String ownTag, String[] cands) {
        if (hasOverride(ownTag) || RhProtoBook.templateFor(ownTag) != null) return ownTag;
        if (contains(cands, "mtop.taobao.idle.point.pointbank.shoppingmall.upload")
                && RhProtoBook.templateFor(RhProtoBook.TAG_COIN_EXCHANGE) != null) {
            log("[medal] batchTag 复用已学的积分商城兑换模板 " + RhProtoBook.TAG_COIN_EXCHANGE);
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
    private static RhGrab.GrabResult grabFallback(final Context ctx, final List<JSONObject> items) {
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
                                ret = doExchange(ctx, id, "勋章兑换 " + name);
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
                }, "rh-medal-grab-" + t);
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
            log("[medal] grabFallback err: " + t);
        }
        return r;
    }

    /**
     * 兜底兑换直调：账本模板回放 + 参数键变体逐个尝试。
     * pointbank.upload 只认 {"benefitId":<int>}（实测字符串双引号会被服务端当非数字报错）。
     */
    private static String doExchange(Context ctx, String itemId, String label) {
        try {
            JSONObject rs = resolve(ctx, TAG_MEDAL_EXCHANGE, CAND_MEDAL_EXCHANGE, "{}", false);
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
    private static org.json.JSONObject call(Context ctx, String api, String ver, String data, long timeoutMs) {
        try {
            String body = RhPondTask.callAndWait(ctx, api, ver, data, api, timeoutMs);
            if (body == null || body.length() == 0) return null;
            return new org.json.JSONObject(body);
        } catch (Throwable t) {
            log("[medal] call " + api + " err: " + t);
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

    private static boolean contains(String[] arr, String v) {
        for (String s : arr) {
            if (s.equals(v)) return true;
        }
        return false;
    }

    private static Context ctxOr(Context c) {
        return c != null ? c : FishMtopHook.appCtx;
    }

    private static String errJson(String msg) {
        try {
            JSONObject j = new JSONObject();
            j.put("error", msg);
            return j.toString();
        } catch (Throwable t) {
            return "{\"error\":\"" + msg + "\"}";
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

    private static void appendReport(String line) {
        log("[medal] " + line);
    }

    private static void writeReport(String name, String text) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c != null) {
                File f = new File(c.getExternalCacheDir(), name);
                java.io.FileWriter w = new java.io.FileWriter(f, false);
                w.write(text);
                w.close();
            }
        } catch (Throwable ignored) {
        }
        RhFileLog.write(text);
    }

    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
