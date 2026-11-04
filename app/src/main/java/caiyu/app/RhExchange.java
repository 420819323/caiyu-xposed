package caiyu.app;

import android.app.Notification;
import android.app.NotificationManager;
import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import de.robv.android.xposed.XposedBridge;

/**
 * 兑换助手引擎（v1.2.0）：
 *  - 🎁 鱼塘礼品店：列表拉取（供 UI 选择）+ 定时自动兑换
 *  - ⚡ 闲鱼币兑好礼：每日一分兑 / 每晚抢兑列表自动拉取 + 定时抢兑（提前预热，准点连发）
 *  - 🐟 鱼塘投喂：饲料投喂自动执行（次数可配）
 *  - 👑 会员签到：每日一次（接口经协议账本学习或候选探测）
 *
 * 接口解析三级策略（每个逻辑动作）：
 *   1) 配置 apiOverrides（手动绑定，最高优先）
 *   2) 协议账本 RhProtoBook 已学模板（用户在闲鱼手动做一次即学会，confirmed 优先）
 *   3) 候选接口探测（FAIL_SYS_API_NOT_FOUNDED 即弃，命中即缓存到进程内）
 *
 * 全部方法静态、无界外依赖；仅在闲鱼主进程内被调用。
 */
public final class RhExchange {

    private RhExchange() {}

    private static final long REQ_TIMEOUT_MS = 15000;
    private static final Map<String, String> RESOLVED = new ConcurrentHashMap<>();
    private static final AtomicBoolean GRABBING = new AtomicBoolean(false);

    /* ==================== 候选接口表 ==================== */

    private static final String[] CAND_POND_GIFTLIST = {
            "mtop.taobao.idle.point.pointbank.shoppingmall",   // v1.2.2 实机抓包锚定（FISH_POND_ANT_ENERGY）
            "mtop.taobao.idle.forest.gift.list",
            "mtop.taobao.idle.forest.giftstore.list",
            "mtop.taobao.idle.joy.community.gift.list",
            "mtop.taobao.idle.gift.store.list",
    };
    static final String[] CAND_POND_EXCHANGE = {
            "mtop.taobao.idle.point.pointbank.shoppingmall.upload",  // v1.2.2 实机抓包锚定（benefitId=int）
            "mtop.taobao.idle.forest.gift.exchange",
            "mtop.taobao.idle.forest.gift.use",
            "mtop.taobao.idle.joy.community.gift.exchange",
            "mtop.taobao.idle.gift.exchange",
    };
    private static final String[] CAND_POND_FEED = {
            "mtop.taobao.idle.forest.fish.feed",
            "mtop.taobao.idle.fishpond.feed",
            "mtop.taobao.idle.joy.community.fish.feed",
            "mtop.taobao.idle.forest.feed",
    };
    private static final String[] CAND_COIN_RUSHLIST = {
            "mtop.taobao.idle.point.pointbank.shoppingmall",   // v1.2.2 实机抓包锚定（XIANYU_COIN）
            "mtop.idle.interact.time.exchange.info",          // v1.3.0 新增：定时兑换场次信息（dataSourceId）
            "mtop.taobao.idle.oliver.show",                    // v1.2.2 extend: 会员任务/一分兑活动页
            "mtop.taobao.idle.coin.exchange.list",
            "mtop.taobao.idle.coin.exchange.page",
            "mtop.taobao.idle.home.coin.exchange",
            "mtop.taobao.idle.coin.exchange.listv2",
            "mtop.idle.interact.cycle.challenge.info",         // v1.3.0 新增：圈数挑战场次
            "mtop.idle.interact.multi.day.challenge.info",     // v1.3.0 新增：多日挑战场次
    };
    static final String[] CAND_COIN_EXCHANGE = {
            "mtop.taobao.idle.point.pointbank.shoppingmall.upload",  // v1.2.2 实机抓包锚定
            "mtop.taobao.idle.coin.exchange",
            "mtop.taobao.idle.coin.exchange.do",
            "mtop.taobao.idle.coin.goods.exchange",
    };
    private static final String[] CAND_MEMBER_SIGN = {
            "mtop.taobao.idle.member.signin",
            "mtop.taobao.idle.user.member.signin",
            "mtop.taobao.idle.member.sign.in",
            "mtop.taobao.idle.membersign.in",
    };

    /* ==================== 接口解析 ==================== */

    /** v1.2.2 探测参数：pointbank 系接口必须带 pointProductCode，否则返回的 ret 恒为接口不存在语义之外的空列表 */
    private static String probeDataFor(String cand) {
        if (cand == null) return "{}";
        if (cand.contains("point.pointbank.shoppingmall")) {
            // 空参实测也会返回商品列表（后端按登录态默认商城），带商品码更稳
            return "{\"pointProductCode\":\"XIANYU_COIN\"}";
        }
        if (cand.contains("time.exchange.info")) {
            // 10-21 实机抓到的 dataSourceId（定时兑换场次）
            return "{\"dataSourceId\":\"2e1ec2a69ced43ec95ae26190ebf7664\"}";
        }
        if (cand.contains("cycle.challenge.info")) {
            return "{\"activityId\":\"104042\"}";
        }
        if (cand.contains("multi.day.challenge.info")) {
            return "{\"activityId\":\"104042\"}";
        }
        if (cand.contains("oliver.show")) {
            return "{\"activityId\":\"102178\",\"extend\":{},\"needBenefits\":true,"
                    + "\"needDetails\":false,\"needHadWin\":false,\"showEmptyInventory\":false,"
                    + "\"withInventoryDetail\":false}";
        }
        return "{}";
    }

    /**
     * v1.2.2 兜底锚定（Redmi K20 Pro / 闲鱼 7.2x 实机抓包实证）：
     * 账本里没学到模板时不瞎猜旧候选，直接落到真身 API。仅对 pointbank 系生效，其余 tag 返回 null。
     */
    private static JSONObject anchorFor(String tag, String[] candidates) {
        try {
            if (RhProtoBook.TAG_POND_GIFTLIST.equals(tag)
                    && contains(candidates, "mtop.taobao.idle.point.pointbank.shoppingmall")) {
                JSONObject o = new JSONObject();
                o.put("api", "mtop.taobao.idle.point.pointbank.shoppingmall");
                o.put("version", "2.0");
                o.put("data", "{\"categoryId\":140001,\"pageNumber\":1,\"pageSize\":23,"
                        + "\"pointProductCode\":\"FISH_POND_ANT_ENERGY\",\"withInventoryDetail\":true}");
                o.put("source", "anchor");
                return o;
            }
            if (RhProtoBook.TAG_COIN_RUSHLIST.equals(tag)
                    && contains(candidates, "mtop.taobao.idle.point.pointbank.shoppingmall")) {
                JSONObject o = new JSONObject();
                o.put("api", "mtop.taobao.idle.point.pointbank.shoppingmall");
                o.put("version", "2.0");
                o.put("data", "{\"pageNumber\":1,\"pageSize\":23,"
                        + "\"pointProductCode\":\"XIANYU_COIN\",\"withInventoryDetail\":true}");
                o.put("source", "anchor");
                return o;
            } // 闲鱼币商城实测不能带 categoryId=140001（会得空列表），不带类目位即有货
            if ((RhProtoBook.TAG_POND_EXCHANGE.equals(tag) || RhProtoBook.TAG_COIN_EXCHANGE.equals(tag))
                    && contains(candidates, "mtop.taobao.idle.point.pointbank.shoppingmall.upload")) {
                JSONObject o = new JSONObject();
                o.put("api", "mtop.taobao.idle.point.pointbank.shoppingmall.upload");
                o.put("version", "1.0");
                o.put("data", "{}"); // exchangeNow 锚定快路径：只认 {"benefitId":<int>}
                o.put("source", "anchor");
                return o;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static boolean contains(String[] arr, String v) {
        for (String s : arr) if (s.equals(v)) return true;
        return false;
    }

    /** 三级解析：apiOverrides → 账本模板 → 候选探测。返回 {api, version, data} 或 null */
    private static JSONObject resolve(String tag, String[] candidates, String fallbackData) {
        // 1) 手动绑定
        try {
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
        // 2) 协议账本模板（兜底固定锚定：账本里无该 tag 模板时直用实机抓包真身）
        JSONObject tpl = RhProtoBook.templateFor(tag);
        if (tpl != null) {
            try {
                tpl.put("source", "learn");
            } catch (Throwable ignored) {
            }
            return tpl;
        }
        JSONObject anchor = anchorFor(tag, candidates);
        if (anchor != null) return anchor;
        // 3) 进程内缓存的探测结果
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
        // 4) 逐个候选探测：响应存在且非 FAIL_SYS_API_NOT_FOUNDED 即命中
        for (String cand : candidates) {
            String pdata = probeDataFor(cand);
            org.json.JSONObject r = callApi(cand, "1.0", pdata, "探测 " + tag, 8000);
            if (r == null) continue;
            String ret = firstRet(r);
            if (ret == null || ret.contains("FAIL_SYS_API_NOT_FOUNDED") || ret.contains("FAIL_SYS_TRAFFIC_LIMIT")) {
                continue; // 接口不存在（或限流，下一个）
            }
            // 附加响应校验：避免误拿 ret 接口存在但货物列表为空壳的候选
            List<JSONObject> pi = extractItems(r);
            if (pi.isEmpty()) {
                log("[exch] probe " + cand + " ret=" + ret + " items=0 (skip)");
                continue;
            }
            String v = String.valueOf(r.opt("v"));
            if (v == null || v.equals("null") || v.length() == 0) v = "1.0";
            RESOLVED.put(tag, cand + "@" + v);
            log("[exch] probe resolved " + tag + " -> " + cand + " v" + v + " (" + ret + ") items=" + pi.size());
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
        log("[exch] resolve FAILED for " + tag + "（无模板且候选全灭——请在闲鱼手动做一次该动作让模块学会）");
        return null;
    }

    /* ==================== 礼品店列表 ==================== */

    /** 拉礼品店列表：返回给 UI 的 JSON 文本 {api, ret, items:[{id,name,price,...}]} */
    public static String shopListNow() {
        try {
            JSONObject rs = resolve(RhProtoBook.TAG_POND_GIFTLIST, CAND_POND_GIFTLIST, "{}");
            if (rs == null) return errJson("礼品店接口未解析（先在闲鱼里打开一次礼品店让模块学会）");
            String data = rs.optString("data", "{}");
            // v1.2.2 实机锚定：pointbank 商城必须带 pointProductCode + 页参（缺参 = FAIL_SYS_BIZPARAM_MISSED）
            if (rs.optString("api").contains("point.pointbank.shoppingmall")) {
                data = replayMallData(data, "FISH_POND_ANT_ENERGY", true); // 礼品店固定鱼蚂蚁能量商城码
            } else {
                data = RhProtoBook.replayData(data, null);
            }
            org.json.JSONObject resp = callApi(rs.optString("api"), rs.optString("version", "1.0"),
                    data, "礼品店列表", REQ_TIMEOUT_MS);
            // v1.3.3 专用商城码空 → 全量精选推荐兜底（COIN 码不带 categoryId，恒有货）
            if (resp != null && extractItems(resp).isEmpty()) {
                log("[exch] giftshop code empty, fallback to COIN full mall");
                String fb = replayMallData(rs.optString("data", "{}"), "XIANYU_COIN", true);
                org.json.JSONObject resp2 = callApi(rs.optString("api"), rs.optString("version", "1.0"),
                        fb, "礼品店全量兜底", REQ_TIMEOUT_MS);
                if (resp2 != null && !extractItems(resp2).isEmpty()) resp = resp2;
            }
            if (resp == null) return errJson("礼品店列表无响应");
            List<JSONObject> items = extractItems(resp);
            // v1.2.2 收口：剔除 categoryMetadataList 的类目表噪声（{"id":"40001","title":"精选推荐"}）
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            JSONObject out = new JSONObject();
            out.put("api", rs.optString("api"));
            out.put("source", rs.optString("source"));
            out.put("ret", firstRet(resp));
            out.put("items", new JSONArray(real));
            writeCache("rh_giftshop.json", out.toString());
            return out.toString();
        } catch (Throwable t) {
            return errJson("礼品店列表异常: " + t);
        }
    }

    /** v1.2.2 商城列表参数重写：替换 pointProductCode + 分页/库存开关 + 礼品店类目位。
     *  v1.3.0：新增 categoryId 参数（0=不带，服务端默认 40001 精选推荐）。
     *  10-21 实测：不传 categoryId 恒返回 40001（精选推荐）——这就是"列表显示错误商品"的根因；
     *  一分兑/虚拟权益/IP爆款/日用家居等 tab 各自对应不同 categoryId，需调用方显式指定。 */
    private static String replayMallData(String tpl, String productCode, boolean inventory) {
        return replayMallData(tpl, productCode, inventory, 0);
    }

    private static String replayMallData(String tpl, String productCode, boolean inventory, int categoryId) {
        try {
            JSONObject j = new JSONObject(tpl == null || tpl.length() < 2 ? "{}" : tpl);
            j.put("pointProductCode", productCode);
            if (!j.has("pageNumber") || j.optInt("pageNumber", 0) <= 0) j.put("pageNumber", 1);
            j.put("pageSize", 23);
            j.put("withInventoryDetail", inventory);
            // v1.3.5 抓包实锤：页面真实请求带 asac（用户会话指纹），缺失=服务端返回空货架
            if (!j.has("asac") || j.optString("asac", "").isEmpty()) {
                j.put("asac", "2A24A15RJ6Q2Z171J4TFXC");
            }
            // v1.3.0 根因修复：模板已带 categoryId（hook 学到的真实 tab，如 40007=一分兑）时
            // 必须保留，否则服务端默认 40001（精选推荐第1页）→ 列表显示错误商品。
            // 仅当模板没有 categoryId 时才按下面的规则补/删：
            //   鱼蚂蚁能量（礼品店）实测必须带 140001；闲鱼币商城不带类目位即可有货。
            if (j.has("categoryId")) {
                // 保留模板真实分类
            } else if (productCode != null && productCode.contains("FISH_POND_ANT_ENERGY")) {
                j.put("categoryId", 140001);
            } else if (categoryId > 0) {
                j.put("categoryId", categoryId);
            } else {
                j.remove("categoryId");
            }
            return j.toString();
        } catch (Throwable t) {
            return "{\"pointProductCode\":\"" + productCode + "\",\"pageNumber\":1,\"pageSize\":23,"
                    + "\"withInventoryDetail\":" + inventory + "}";
        }
    }

    /* ==================== 抢兑 / 一分兑列表 ==================== */

    /**
     * 拉闲鱼币兑好礼商品列表（v1.3.0 重写）：
     *  - mode="rush"     每晚八点抢兑场次（20:00 开抢，带"今日20:00开抢"/已预约字段）
     *  - mode="onecent"  每日一分兑场次（0.01 元 + 闲鱼币，10:00 场）
     *  - mode="all"      不筛选（默认，兼容旧 UI）
     *
     * 根因修复（v1.2.x 列表显示错误商品）：旧实现用 pointbank XIANYU_COIN 商城全量列表，
     * 那是「精选推荐」tab 的商品，不是抢兑/一分兑活动商品。v1.3.0 起：
     *   1) 优先账本模板（用户在 App 里打开对应 tab，hook 抓到的就是该 tab 真实请求）
     *   2) 无模板时用场次锚定参数（pointProductCode + 场次标记 + 分页）探测
     *   3) 输出项补 openTime/stock/price，供 UI 展示与到点抢购
     */
    public static String rushListNow(String mode) {
        // v1.3.3 缓存优先：抢购调度/列表拉取先吃 RhListCache 常驻缓存（后台每 5 分钟自抓），
        // 命中即回（零等待）；未命中才现场拉。缓存由刷新线程维护，此处只读。
        try {
            String lbl = "rush".equals(mode) ? "每晚八点抢兑"
                    : "onecent".equals(mode) ? "每日一分兑" : null;
            if (lbl != null) {
                String cached = RhListCache.get(lbl);
                if (cached != null && cached.contains("\"items\":[")) {
                    JSONObject co = new JSONObject(cached);
                    if (co.optJSONArray("items") != null && co.optJSONArray("items").length() > 0) {
                        return cached;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            String m = mode == null ? "all" : mode;
            // v1.3.4 抓包定论：cash.detail 只含抽奖活动信息（actId/costCoinNum，实测无商品字段），
            // 商品货架 = pointbank.shoppingmall（XIANYU_BEAN 码全量）。cash 路径保留但放最后兜底，
            // 先走 pointbank 真货架（下方主路径），避免 cash 空响应白耗 15s。
            // ===== pointbank 路径（v1.3.4 抓包实证修正）=====
            // 一分兑换页真实货架：pointProductCode=XIANYU_BEAN 无 categoryId（15:33:57 抓包实锤，
            // 商品含 0.01 元档；旧 XIANYU_COIN+40007/40002 = 拉错货架 → "商品列表错误"根因）
            // 八点抢兑：同货架带 openTime 商品（ rush 过滤保留）
            JSONObject rs = new JSONObject();
            rs.put("api", "mtop.taobao.idle.point.pointbank.shoppingmall");
            rs.put("version", "2.0");
            String data = "{}";
            // 两个场次共用一分兑真身货架（XIANYU_BEAN 全量），场次差异交给 filterByMode：
            //   rush = 带 openTime 的商品；onecent = 0.01 元现金档优先（空则全量）
            data = replayMallData(data, "XIANYU_BEAN", true);
            log("[exch] rush/onecent send api=shoppingmall data=" + data);
            org.json.JSONObject resp = callApi(rs.optString("api"), rs.optString("version", "1.0"),
                    data, "兑好礼列表", REQ_TIMEOUT_MS);
            if (resp == null) return errJson("兑好礼列表无响应");
            // v1.3.0：服务端时间校准本地钟（消除设备时钟漂移延时）
            String sysTime = resp.optString("systemTime", null);
            if (sysTime == null || sysTime.isEmpty()) {
                JSONObject d0 = resp.optJSONObject("data");
                if (d0 != null) sysTime = d0.optString("systemTime", null);
            }
            if (sysTime != null && !sysTime.isEmpty()) RhGrab.syncClock(sysTime);

            List<JSONObject> items = extractItems(resp);
            // v1.2.2 收口：剔除 categoryMetadataList 的类目表噪声
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            // v1.3.4 抓包实证：一分兑换真身货架（XIANYU_BEAN 全量，含 0.01 档与带 openTime 商品）。
            //   rush = 带 openTime 的商品优先（空则全量）；onecent = 0.01 元档优先（空则全量）
            List<JSONObject> filtered;
            if ("rush".equals(m) || "onecent".equals(m)) {
                List<JSONObject> strict = filterByMode(real, m);
                filtered = strict.isEmpty() ? real : strict;
            } else {
                filtered = real;
            }
            JSONObject out = new JSONObject();
            out.put("api", rs.optString("api"));
            out.put("source", rs.optString("source"));
            out.put("mode", m);
            out.put("ret", firstRet(resp));
            out.put("items", new JSONArray(filtered));
            out.put("rawCount", real.size());
            writeCache("rh_rushlist.json", out.toString());
            return out.toString();
        } catch (Throwable t) {
            return errJson("兑好礼列表异常: " + t);
        }
    }

    /** 兼容旧调用（不筛选） */
    public static String rushListNow() {
        return rushListNow("all");
    }

    /* ==================== v1.3.4 一分兑换 cash-lottery 真身（抓包清单 §4） ==================== */

    private static final String API_CASH_DETAIL = "mtop.taobao.idle.cash.detail";
    private static final String API_CASH_JOIN = "mtop.taobao.idle.cash.join";

    /**
     * 一分兑换/惊喜兑换列表：mtop.taobao.idle.cash.detail（data:{version:"v1.1"}）。
     * 返回 {items:[...]} 或 null（null = 接口未通，调用方走 pointbank 回退）。
     */
    private static String cashListNow(String mode) {
        try {
            // 1) detail 拿 actId（活动详情，清单 §4：data:{version:"v1.1"}）
            org.json.JSONObject resp = callApi(API_CASH_DETAIL, "1.0", "{\"version\":\"v1.1\"}",
                    "一分兑cash详情", REQ_TIMEOUT_MS);
            if (resp == null) {
                log("[cash] detail no resp, fallback pointbank");
                return null;
            }
            String ret = firstRet(resp);
            if (ret == null || ret.startsWith("FAIL_")) {
                log("[cash] detail ret=" + ret + ", fallback pointbank");
                return null;
            }
            // 2) detail 本体可能直接带商品；没有则用 actId 拉 join.list（清单：参与/兑换列表）
            List<JSONObject> real = extractReal(resp);
            if (real.isEmpty()) {
                String actId = resp.optJSONObject("data") != null
                        ? resp.optJSONObject("data").optJSONObject("cashDetailVO") != null
                        ? resp.optJSONObject("data").optJSONObject("cashDetailVO").optString("actId", "") : "" : "";
                if (actId.isEmpty()) {
                    // actId 兜底：从 detail 全文扫
                    java.util.regex.Matcher am = java.util.regex.Pattern
                            .compile("\"actId\":\"?(\\d{4,})").matcher(resp.toString());
                    if (am.find()) actId = am.group(1);
                }
                if (!actId.isEmpty()) {
                    String req = "{\"actId\":\"" + actId + "\",\"pageSize\":50,\"pageNum\":1,\"version\":\"v1.1\"}";
                    org.json.JSONObject resp2 = callApi("mtop.taobao.idle.cash.join.list", "1.0",
                            req, "一分兑cash参与列表", REQ_TIMEOUT_MS);
                    if (resp2 != null && firstRet(resp2) != null && firstRet(resp2).startsWith("SUCCESS")) {
                        real = extractReal(resp2);
                        log("[cash] join.list items=" + real.size() + " (actId=" + actId + ")");
                    } else {
                        log("[cash] join.list fail: " + (resp2 == null ? "null" : firstRet(resp2)));
                    }
                } else {
                    log("[cash] no actId in detail");
                }
            }
            if (real.isEmpty()) {
                log("[cash] no items from cash.*, fallback pointbank");
                return null;
            }
            JSONObject out = new JSONObject();
            out.put("api", API_CASH_DETAIL);
            out.put("source", "cash");
            out.put("mode", mode);
            out.put("ret", ret);
            out.put("items", new JSONArray(real));
            writeCache("rh_cashlist.json", out.toString());
            log("[cash] list items=" + real.size());
            return out.toString();
        } catch (Throwable t) {
            log("[cash] list err: " + t);
            return null;
        }
    }

    /** 提取商品（剔类目噪声） */
    private static List<JSONObject> extractReal(org.json.JSONObject resp) {
        List<JSONObject> real = new ArrayList<>();
        for (JSONObject it : extractItems(resp)) {
            if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
        }
        return real;
    }

    /* v1.3.0 无参包装（首页功能矩阵反射调用，避免 lambda 捕获签名耦合） */
    public static String rushListRush(Context ctx) { return rushListNow("rush"); }
    public static String rushListOnecent(Context ctx) { return rushListNow("onecent"); }
    public static String shopListNow(Context ctx) { return shopListNow(); }

    /** 是否全部落在默认类目 40001（精选推荐）——用于判断"场次 tab 商品没拿到" */
    private static boolean onlyDefaultCategory(List<JSONObject> items) {
        if (items.isEmpty()) return true;
        for (JSONObject it : items) {
            String cid = it.optString("categoryId", "");
            if (!cid.isEmpty() && !"40001".equals(cid)) return false;
        }
        return true;
    }

    /**
     * 逐个探测常见 categoryId（v1.3.0）：一分兑/虚拟权益/IP爆款/日用家居等 tab 各对应不同类目位。
     * 拿到与默认 40001 不同的商品集即采用；全探测失败返回空（调用方保持原结果）。
     */
    private static List<JSONObject> probeOtherCategories(JSONObject rs, String mode) {
        List<JSONObject> best = new ArrayList<>();
        try {
            if (!rs.optString("api").contains("point.pointbank.shoppingmall")) return best;
            int[] cids = {40002, 40003, 40004, 40005, 40006, 40007, 40008, 40009, 40010};
            for (int cid : cids) {
                String data = replayMallData(rs.optString("data", "{}"), "XIANYU_COIN", true, cid);
                org.json.JSONObject resp = callApi(rs.optString("api"), rs.optString("version", "1.0"),
                        data, "类目探测 " + cid, 8000);
                if (resp == null) continue;
                List<JSONObject> items = extractItems(resp);
                List<JSONObject> real = new ArrayList<>();
                for (JSONObject it : items) {
                    if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
                }
                if (real.isEmpty() || onlyDefaultCategory(real)) continue;
                List<JSONObject> filtered = filterByMode(real, mode);
                if (!filtered.isEmpty()) {
                    best = filtered;
                    log("[exch] 场次 " + mode + " 命中 categoryId=" + cid + " items=" + best.size());
                    break;
                }
            }
        } catch (Throwable t) {
            log("[exch] probeOtherCategories err: " + t);
        }
        return best;
    }

    /**
     * 场次筛选（v1.3.0）：
     *  - rush：有开抢时刻/预约态/已约满 的场次商品；若无任何带时间字段的（接口未下发），原样返回
     *  - onecent：价格串含 "0.01" 现金档的；若无匹配，原样返回（避免误空）
     *  - all：不过滤
     */
    private static List<JSONObject> filterByMode(List<JSONObject> items, String mode) {
        if (mode == null || "all".equals(mode) || items.isEmpty()) return items;
        List<JSONObject> out = new ArrayList<>();
        for (JSONObject it : items) {
            if ("rush".equals(mode)) {
                boolean hasTime = it.has("openTime") || it.has("startTime") || it.has("beginTime");
                boolean booked = it.has("status") && it.optString("status", "").matches(".*(预约|BOOKED|RESERVED).*");
                if (hasTime || booked) out.add(it);
            } else if ("onecent".equals(mode)) {
                String p = it.optString("price", "");
                String p2 = it.optString("priceText", "");
                if (p.contains("0.01") || p2.contains("0.01")) out.add(it);
            }
        }
        // 筛选结果空 = 该场次今日无商品或接口未下发区分字段 → 原样返回，UI 提示"未获取到场次商品"
        return out.isEmpty() ? items : out;
    }

    /* ==================== 兑换 / 抢兑执行 ==================== */

    /**
     * 立即兑换（tag = pond.exchange / coin.exchange）。
     * itemId 优先精确匹配；参数键名依次尝试：模板自带 id 键 / itemId / goodsId。
     * 返回服务端 ret 串。
     */
    /** v1.3.11 各商店货架码 + 显示名(预刷新/通知用) */
    private static final String[][] SHELF_CODES = {
            {"XIANYU_BEAN", "每日一分兑"},
            {"FISH_POND_ANT_ENERGY", "鱼塘礼品店"},
            {"XIANYU_MEDAL", "勋章商店"},
            {"XIANYU_COIN", "包裹星球兑换"} };

    /**
     * v1.3.11 上新预刷新: 距下一场次 <=10 分钟时逐店直调货架,
     * 标题集合 hash 与上次比对 -> 有变化发"商品上新"通知; 结果写引擎 cache 供分身同步。
     */
    public static void preRefreshShelves(android.content.Context ctx) {
        try {
            if (ctx == null) return;
            ConfigManager cfg = ConfigManager.load();
            // 场次门: 距下一场 <=10 分钟才刷新(其余时间守护轮只保活)
            java.util.Calendar now = java.util.Calendar.getInstance();
            int nowMin = now.get(java.util.Calendar.HOUR_OF_DAY) * 60
                    + now.get(java.util.Calendar.MINUTE);
            String[] times = new String[]{cfg.rushTime, cfg.oneCentTime, cfg.medalTime,
                    cfg.beanTime, cfg.parcelTime};
            boolean near = false;
            for (String t : times) {
                try {
                    String[] hm = t.trim().split(":");
                    int m = Integer.parseInt(hm[0]) * 60 + Integer.parseInt(hm[1]);
                    int diff = m - nowMin;
                    if (diff < 0) diff += 1440;
                    if (diff <= 10) { near = true; break; }
                } catch (Throwable ignored) { }
            }
            if (!near) return;
            for (String[] sc : SHELF_CODES) {
                try {
                    String code = sc[0], name = sc[1];
                    org.json.JSONObject d = new org.json.JSONObject();
                    d.put("pointProductCode", code);
                    d.put("pageNumber", 1);
                    d.put("pageSize", 30);
                    d.put("withInventoryDetail", true);
                    if ("FISH_POND_ANT_ENERGY".equals(code)) {
                        d.put("coinExchangeMall", true);
                        d.put("categoryId", 140001);
                    }
                    String body = ApiDirect.sendWaitDirect(ctx.getClassLoader(),
                            "mtop.taobao.idle.point.pointbank.shoppingmall",
                            "1.0", d.toString(), 15000L);
                    if (body == null || body.length() < 60 || body.contains("FAIL_SYS_")) continue;
                    org.json.JSONObject ro = new org.json.JSONObject(body);
                    org.json.JSONArray ra = FishMtopHook.firstArray(ro, 0);
                    if (ra == null || ra.length() == 0) continue;
                    // 规范化存档(引擎 cache, 分身收割同步源)
                    org.json.JSONObject out = new org.json.JSONObject();
                    out.put("items", ra);
                    out.put("source", "pre-refresh");
                    FishMtopHook.writeCacheFile("rh_shelf_" + code + ".json", out.toString());
                    // 差异比对: 标题集合 hash
                    java.util.TreeSet<String> titles = new java.util.TreeSet<>();
                    for (int i = 0; i < ra.length(); i++) {
                        org.json.JSONObject it = ra.optJSONObject(i);
                        if (it != null) titles.add(it.optString("title", it.optString("name", "")));
                    }
                    String hash = String.valueOf(titles.hashCode());
                    java.io.File hf = new java.io.File(ctx.getExternalCacheDir(),
                            "rh_shelfhash_" + code + ".json");
                    String old = "";
                    try {
                        java.io.FileInputStream in = new java.io.FileInputStream(hf);
                        byte[] b = new byte[(int) hf.length()];
                        int n = in.read(b);
                        in.close();
                        if (n > 0) old = new String(b, 0, n, "UTF-8");
                    } catch (Throwable ignored) { }
                    if (old.length() > 2 && !old.equals(hash)) {
                        // 有变化 -> 通知
                        String first = titles.isEmpty() ? "" : titles.first();
                        notifyText(ctx, "🛒 商品上新 · " + name,
                                "货架有变化, 共 " + ra.length() + " 件, 首件: " + first, 4101 + Math.abs(code.hashCode()) % 500);
                    }
                    java.io.FileWriter w = new java.io.FileWriter(hf, false);
                    w.write(hash);
                    w.close();
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
    }

    /** v1.3.11 发一条通知(复用 notifyChannel 通道) */
    public static void notifyText(android.content.Context ctx, String title, String text, int id) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    ctx.getSystemService(android.content.Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(id + 1000, notifyChannel(ctx, text, title, id + 1000));
            }
        } catch (Throwable ignored) { }
    }


    public static String exchangeNow(String tag, String[] candidates, String itemId, String label) {
        try {
            JSONObject rs = resolve(tag, candidates, "{}");
            if (rs == null) return "接口未解析（先手动做一次让模块学会）";
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String tplData = rs.optString("data", "{}");

            // v1.2.2 实机锚定：pointbank 商城兑换接口.upload 只认 {"benefitId": <int>}（抓包实证 SUCCESS）
            if (api.contains("point.pointbank.shoppingmall.upload")) {
                try {
                    // v1.2.2 收口：benefitId 一律 JSON 数字（实测字符串双引号会被服务端当非数字报错）
                    JSONObject j = RhProtoBook.replayData(tplData, null).length() > 1
                            ? new JSONObject(RhProtoBook.replayData(tplData, null)) : new JSONObject();
                    j.put("benefitId", Integer.parseInt(itemId.replaceAll("[^0-9]", "")));
                    org.json.JSONObject resp = callApi(api, ver, j.toString(), label + " benefitId", REQ_TIMEOUT_MS);
                    String ret = firstRet(resp);
                    appendReport("[" + label + "] " + api + " {benefitId:" + itemId + "} -> "
                            + (ret == null ? "无响应" : ret));
                    if (ret != null && ret.contains("SUCCESS")) {
                        notify("✓ " + label + "成功", itemId);
                    }
                    return ret == null ? "无响应" : ret;
                } catch (NumberFormatException nfe) {
                    // itemId 非纯数字 → 落到通用键变体尝试
                }
            }

            // 参数键变体：模板自带 id 键优先，其次 itemId / goodsId / skuId
            List<String> keyVariants = new ArrayList<>();
            try {
                JSONObject tj = new JSONObject(tplData);
                for (String k : new String[]{"itemId", "goodsId", "skuId", "id", "prizeId", "giftId", "benefitId"}) {
                    if (tj.has(k) && !keyVariants.contains(k)) keyVariants.add(k);
                }
            } catch (Throwable ignored) {
            }
            for (String k : new String[]{"itemId", "goodsId", "skuId", "prizeId", "giftId", "benefitId"}) {
                if (!keyVariants.contains(k)) keyVariants.add(k);
            }

            String lastRet = null;
            for (String k : keyVariants) {
                JSONObject extras = new JSONObject();
                extras.put(k, itemId);
                String data = RhProtoBook.replayData(tplData, extras);
                org.json.JSONObject resp = callApi(api, ver, data, label + " " + k, REQ_TIMEOUT_MS);
                lastRet = firstRet(resp);
                appendReport("[" + label + "] " + api + " {" + k + ":" + itemId + "} -> "
                        + (lastRet == null ? "无响应" : lastRet));
                if (lastRet != null && lastRet.contains("SUCCESS")) {
                    notify("✓ " + label + "成功", itemId);
                    return lastRet;
                }
                if (lastRet != null && (lastRet.contains("NOT_START") || lastRet.contains("NOT_STARTED"))) {
                    return lastRet; // 未开抢：不算失败，到点再来
                }
                if (lastRet != null && lastRet.contains("SYS_ERROR")) {
                    Thread.sleep(600); // 瞬时错误：短歇重试同键一次
                    resp = callApi(api, ver, data, label + " retry", REQ_TIMEOUT_MS);
                    lastRet = firstRet(resp);
                    appendReport("[" + label + "] 重试 -> " + (lastRet == null ? "无响应" : lastRet));
                    if (lastRet != null && lastRet.contains("SUCCESS")) {
                        notify("✓ " + label + "成功", itemId);
                        return lastRet;
                    }
                }
            }
            return lastRet == null ? "无响应" : lastRet;
        } catch (Throwable t) {
            return "异常: " + t;
        }
    }

    /** 定时兑换入口（鱼塘礼品店）：按配置挑目标物品并兑换 */
    private static void runPondExchange(String itemId, String name) {
        appendReport("[定时兑换] 开始 " + (name != null ? name : itemId));
        String ret = exchangeNow(RhProtoBook.TAG_POND_EXCHANGE, CAND_POND_EXCHANGE, itemId, "定时兑换");
        appendReport("[定时兑换] 结果 " + ret);
    }

    /** 定时抢兑入口（闲鱼币兑好礼）：准点连发直到成功或超次 */
    private static void runRushGrab(String tag, String[] candidates, String itemId, String label, int maxTry) {
        appendReport("[" + label + "] 开抢 item=" + itemId + " 最多 " + maxTry + " 次");
        String last = null;
        for (int i = 0; i < maxTry; i++) {
            last = exchangeNow(tag, candidates, itemId, label + "#" + (i + 1));
            if (last != null && last.contains("SUCCESS")) {
                appendReport("[" + label + "] 第 " + (i + 1) + " 次成功");
                return;
            }
            if (last != null && (last.contains("SOLD_OUT") || last.contains("STOCK_NOT_ENOUGH"))) {
                appendReport("[" + label + "] 已抢空，停止");
                return;
            }
            try { Thread.sleep(700); } catch (InterruptedException ignored) {}
        }
        appendReport("[" + label + "] 到限未抢到，最后结果: " + last);
        notify(label + " 未抢到", "最后返回: " + last);
    }

    /* ==================== 鱼塘投喂 ==================== */

    /** 投喂：次数由 cfg.pondFeedTimes 控制；模板驱动（用户手动投喂一次即学会） */
    public static void doPondFeed(StringBuilder report) {
        try {
            ConfigManager cfg = ConfigManager.load();
            int times = cfg == null ? 3 : Math.max(1, Math.min(20, cfg.pondFeedTimes));
            JSONObject rs = resolve(RhProtoBook.TAG_POND_FEED, CAND_POND_FEED, "{}");
            if (rs == null) {
                report.append("[投喂] 接口未解析（先在鱼塘手动投喂一次让模块学会）\n");
                return;
            }
            String api = rs.optString("api");
            String ver = rs.optString("version", "1.0");
            String tpl = rs.optString("data", "{}");
            int ok = 0;
            String lastRet = null;
            for (int i = 0; i < times; i++) {
                JSONObject extras = new JSONObject();
                extras.put("feedNum", 1);
                extras.put("num", 1);
                extras.put("count", 1);
                org.json.JSONObject resp = callApi(api, ver,
                        RhProtoBook.replayData(tpl, extras), "投喂#" + (i + 1), REQ_TIMEOUT_MS);
                lastRet = firstRet(resp);
                if (lastRet != null && lastRet.contains("SUCCESS")) ok++;
                else break;
                Thread.sleep(1500);
            }
            report.append("[投喂] ").append(api).append(" 成功 ").append(ok).append('/').append(times)
                    .append(lastRet != null && !lastRet.contains("SUCCESS") ? "（停止: " + lastRet + "）" : "").append('\n');
            if (ok > 0) notify("🐟 投喂完成", "成功 " + ok + " 次");
        } catch (Throwable t) {
            report.append("[投喂] 异常 ").append(t).append('\n');
        }
    }

    /* ==================== 会员签到 ==================== */

    /** 会员签到（每日一次，日期标记防重复） */
    public static String doMemberSignin() {
        try {
            String today = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date());
            File mark = internalFile("rh_member_date.txt");
            String last = readFile(mark);
            if (today.equals(last != null ? last.trim() : "")) return "今日已签过（幂等跳过）";
            JSONObject rs = resolve(RhProtoBook.TAG_MEMBER_SIGN, CAND_MEMBER_SIGN, "{}");
            // MEMBER_SIGN_PROTO_NAME: mtop 名在协议栈里查不到(FAIL_SYS_API_NOT_FOUNDED),
            //   必须用学习器记下的【协议栈 api 名】; 找不到再退回 mtop 名
            if (rs == null) {
                try {
                    String proto = RhApiLearner.protoOf(FishMtopHook.appCtx, CAND_MEMBER_SIGN[0]);
                    if (proto != null && proto.length() > 2 && !proto.equals(CAND_MEMBER_SIGN[0])) {
                        String learned2 = RhApiLearner.lastData(FishMtopHook.appCtx, CAND_MEMBER_SIGN[0]);
                        rs = new JSONObject();
                        rs.put("api", proto);
                        rs.put("version", "1.0");
                        rs.put("data", learned2 == null ? "{}" : learned2);
                        appendReport("[会员签到] 使用协议栈名 " + proto);
                    }
                } catch (Throwable ignored) {
                }
            }
            if (rs == null) {
                // MEMBER_SIGN_LEARNED: 账本没有模板时, 直接用接口学习器里【App 自己发出过的】真实参数
                try {
                    String[] cands = CAND_MEMBER_SIGN;
                    for (int ci = 0; ci < cands.length; ci++) {
                        String learned = RhApiLearner.lastData(FishMtopHook.appCtx, cands[ci]);
                        if (learned != null && learned.length() > 3) {
                            rs = new JSONObject();
                            rs.put("api", cands[ci]);
                            rs.put("version", "1.0");
                            rs.put("data", learned);
                            break;
                        }
                    }
                    // MEMBER_SIGN_PRIORITY: 学习器里若 membersign.in 有真实参数, 优先用它
                    if (rs == null || !"mtop.taobao.idle.membersign.in".equals(rs.optString("api"))) {
                        try {
                            String l3 = RhApiLearner.lastData(FishMtopHook.appCtx,
                                    "mtop.taobao.idle.membersign.in");
                            if (l3 != null && l3.length() > 3) {
                                rs = new JSONObject();
                                rs.put("api", "mtop.taobao.idle.membersign.in");
                                rs.put("version", "1.0");
                                rs.put("data", l3);
                            }
                        } catch (Throwable ignored) {
                        }
                    }
                } catch (Throwable ignored) { }
            }
            if (rs == null) return "会员签到接口未解析（学习器里也没有该接口的真实参数）";
            String data = RhProtoBook.replayData(rs.optString("data"), null);
            org.json.JSONObject resp = null;
            // MEMBER_SIGN_BORROW_CB: 宿主 ApiCallBack 是抽象类, 构造不出同类型实例 ->
            //   改为【借壳】: 改写宿主自己发出的下一个 mtop 请求, 宿主用自己的回调, 响应由 hook 捕获
            try {
                ApiDirect.takeHostCallback();
                FishMtopHook.setPendingInvoke(rs.optString("api"),
                        rs.optString("version", "1.0"), data);
                long dl = System.currentTimeMillis() + 15000L;
                while (System.currentTimeMillis() < dl) {
                    Thread.sleep(400);
                    String cb = ApiDirect.takeHostCallback();
                    if (cb != null && cb.length() > 8) {
                        resp = new org.json.JSONObject(cb);
                        appendReport("[会员签到] 借壳捕获 -> "
                                + cb.substring(0, Math.min(140, cb.length())));
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            // MEMBER_SIGN_XMC_SYNC: 退一步用高层协议栈同步通道
            if (resp == null) {
                try {
                    String xs = ApiDirect.sendViaXmcSync(FishMtopHook.appCtx.getClassLoader(),
                            rs.optString("api"), rs.optString("version", "1.0"), data, 15000L);
                    if (xs != null && xs.length() > 8) resp = new org.json.JSONObject(xs);
                } catch (Throwable ignored) {
                }
            }
            if (resp == null) {
                resp = callApi(rs.optString("api"), rs.optString("version", "1.0"),
                        data, "会员签到", REQ_TIMEOUT_MS);
            }
            if (resp == null) {
                // MEMBER_SIGN_BORROW: 直调不被接受时改走借壳(改写宿主自己的请求, 带真实 body)
                try {
                    String br = FishMtopHook.borrowViaPending(FishMtopHook.appCtx,
                            rs.optString("api"), rs.optString("version", "1.0"), data, 12000L);
                    if (br != null && br.length() > 8) {
                        resp = new org.json.JSONObject(br);
                        appendReport("[会员签到] 借壳执行 -> " + br.substring(0, Math.min(120, br.length())));
                    }
                } catch (Throwable ignored) {
                }
            }
            String ret = firstRet(resp);
            appendReport("[会员签到] " + rs.optString("api") + " -> " + (ret == null ? "无响应" : ret));
            if (ret != null && ret.contains("SUCCESS")) {
                writeFile(mark, today);
                notify("✓ 会员签到成功", "");
            }
            return ret == null ? "无响应" : ret;
        } catch (Throwable t) {
            return "异常: " + t;
        }
    }

    /* ==================== 定时调度器 ==================== */

    private static Thread scheduler;
    /** 商品自身开抢时刻缓存: kind -> 毫秒时间戳(按所选商品的最小 openTime) */
    private static final java.util.concurrent.ConcurrentHashMap<String, Long> ITEM_OPEN_AT =
            new java.util.concurrent.ConcurrentHashMap<>();
    /** 商品开抢时刻的解析结果时间戳(>0 有效) */
    private static long lastItemOpenScan = 0L;

    /** 主进程启动定时调度（闲鱼存活即生效；配置开关热读，改配置无需重启） */
    public static synchronized void startScheduler(final Context ctx) {
        if (scheduler != null && scheduler.isAlive()) return;
        scheduler = new Thread(new Runnable() {
            @Override
            public void run() {
                log("[exch] scheduler armed");
                long lastListRefresh = 0;
                long lastDriftWarn = 0;
                while (true) {
                    try {
                        Thread.sleep(10000);
                    } catch (InterruptedException e) {
                        return;
                    }
                    try {
                        ConfigManager cfg = ConfigManager.load();
                        if (cfg == null || !cfg.enabled) continue;
                        long now = System.currentTimeMillis();
                        // 兑好礼/一分兑：到点前 60s 预热拉列表，到点抢兑
                        boolean rush = cfg.rushOn && cfg.rushTime != null && cfg.rushTime.length() > 0;
                        boolean one = cfg.oneCentOn && cfg.oneCentTime != null && cfg.oneCentTime.length() > 0;
                        boolean exch = cfg.exchangeOn && cfg.exchangeTime != null && cfg.exchangeTime.length() > 0;
                        if (!rush && !one && !exch) continue;

                        if (exch) {
                            long t = nextTimeMillis(cfg.exchangeTime, 0);
                            // v1.3.8 同上: 当天未触发即可触发(补偿)
        if (t > 0 && now >= t && !doneToday("exchange")) {
                                markDone("exchange");
                                final String item = cfg.exchangeItem;
                                new Thread(new Runnable() {
                                    @Override public void run() {
                                        if (item != null && item.length() > 0) runPondExchange(item, null);
                                    }
                                }, "rh-exch-auto").start();
                            }
                        }
                        if (rush || one) {
                            if (!GRABBING.get() && now - lastListRefresh > 300_000L) {
                                // 预热：开抢前每 5 分钟刷一次列表（拿最新场次/库存，也顺带更新学习模板与北京时间校准）
                                lastListRefresh = now;
                                try {
                                    rushListNow("rush");
                                } catch (Throwable ignored) {
                                }
                            }
                            // v1.3.0：本地钟 vs 服务端钟漂移超过 2s 时告警（抢兑准点依赖校准）
                            if (RhGrab.clockReady()) {
                                long drift = RhGrab.nowCn() - System.currentTimeMillis();
                                if (Math.abs(drift) > 2000 && now - lastDriftWarn > 600_000L) {
                                    lastDriftWarn = now;
                                    appendReport("[时钟] 本地钟漂移 " + (drift / 1000) + "s，已按服务端北京时间校准");
                                }
                            }
                            long tr = rush ? nextTimeMillis(cfg.rushTime, 0) : -1;
                            long to = one ? nextTimeMillis(cfg.oneCentTime, 0) : -1;
                            long t = -1;
                            String which = null;
                            if (tr > 0 && to > 0) {
                                if (Math.abs(now - tr) <= Math.abs(now - to)) { t = tr; which = "rush"; }
                                else { t = to; which = "oneCent"; }
                            } else if (tr > 0) { t = tr; which = "rush"; }
                            else if (to > 0) { t = to; which = "oneCent"; }
                            if (t > 0 && !GRABBING.get() && now >= t - 3000 && now - t < 600_000L
                                    && !doneToday(which)) {
                                GRABBING.set(true);
                                final String w = which;
                                new Thread(new Runnable() {
                                    @Override public void run() {
                                        try {
                                            ConfigManager c2 = ConfigManager.load();
                                            // v1.3.0：北京时间校准 + 多线程抢购
                                            String mode = "rush".equals(w) ? "rush" : "onecent";
                                            String listJson = rushListNow(mode);
                                            markDone(w);
                                            if ("rush".equals(w)) {
                                                List<JSONObject> items = collectTargets(listJson,
                                                        c2 == null ? "" : c2.rushItem, true);
                                                if (items.isEmpty()) {
                                                    appendReport("[抢兑] 未指定或未找到目标物品，跳过");
                                                } else {
                                                    RhExchange.appendReport("[抢兑] 目标 " + items.size()
                                                            + " 项，" + RhGrab.DEFAULT_THREADS + " 线程开抢");
                                                    RhGrab.GrabResult gr = RhGrab.grabBatch(
                                                            RhProtoBook.TAG_COIN_EXCHANGE, CAND_COIN_EXCHANGE,
                                                            items, RhGrab.DEFAULT_THREADS, 0);
                                                    appendReport("[抢兑] " + gr.summary());
                                                }
                                            } else {
                                                List<JSONObject> items = collectTargets(listJson,
                                                        c2 == null ? "" : c2.oneCentItem, true);
                                                if (items.isEmpty()) {
                                                    appendReport("[一分兑] 未指定或未找到目标物品，跳过");
                                                } else {
                                                    RhExchange.appendReport("[一分兑] 目标 " + items.size()
                                                            + " 项，" + RhGrab.DEFAULT_THREADS + " 线程开抢");
                                                    RhGrab.GrabResult gr = RhGrab.grabBatch(
                                                            RhProtoBook.TAG_COIN_EXCHANGE, CAND_COIN_EXCHANGE,
                                                            items, RhGrab.DEFAULT_THREADS, 0);
                                                    appendReport("[一分兑] " + gr.summary());
                                                }
                                            }
                                        } finally {
                                            GRABBING.set(false);
                                        }
                                    }
                                }, "rh-grab-" + w).start();
                            }
                        }
                        // ===== v1.3.2 勋章/包裹/金豆定时自动抢（UI 勾选自动映射 medalItem 等） =====
                        // 引擎侧自取列表（后台实时抓包）+ 到点多线程抢，无需模块 App 常开
                        autoGrabKind(cfg, "medal", now);
                        autoGrabKind(cfg, "parcel", now);
                        autoGrabKind(cfg, "bean", now);
                    } catch (Throwable t) {
                        log("[exch] scheduler tick err: " + t);
                    }
                }
            }
        }, "rh-exch-sched");
        scheduler.setDaemon(true);
        scheduler.start();
    }


    /**
     * v1.3.7 缓存货架列表(蹲点预热时已抓好): 优先公共目录档案 + RhListCache 内存缓存,
     * 到点直接用, 避免"到点现拉"超时导致整场抢不到。
     */
    /** 读普通文本文件(无异常抛出) */
    private static String readPlainFile(String path) {
        try {
            java.io.File f = new java.io.File(path);
            if (!f.exists() || f.length() < 100) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static String cachedShopList(String kind, String code) {
        // ① 菜鱼私有目录档案(收割器搬运, App 一定有权限) —— 公共目录 660 root 读不到
        try {
            String[] priv = {"/data/user/0/caiyu.app/files/caiyu_shelf_" + code + ".json",
                    "/data/data/caiyu.app/files/caiyu_shelf_" + code + ".json"};
            for (String pp : priv) {
                String s = readPlainFile(pp);
                if (s != null && s.contains("\"items\":[{")) return s;
            }
        } catch (Throwable ignored) {
        }
        try {
            // ② 公共目录档案(收割器持续写入; 部分机型 App 可读)
            java.io.File f = new java.io.File(
                    new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download"),
                    "caiyu_shelf_" + code + ".json");
            if (f.exists() && f.length() > 100) {
                byte[] b = new byte[(int) f.length()];
                java.io.FileInputStream in = new java.io.FileInputStream(f);
                in.read(b);
                in.close();
                String s = new String(b, "UTF-8");
                if (s.contains("\"items\":[{")) return s;
            }
        } catch (Throwable ignored) {
        }
        try {
            // ② 引擎内存缓存(列表刷新线程维护)
            String label = "XIANYU_MEDAL".equals(code) ? "勋章商店"
                    : ("PACKAGE_STAR".equals(code) ? "包裹星球兑换"
                    : ("BEAN".equals(code) ? "金豆兑换"
                    : ("XIANYU_BEAN".equals(code) ? "每日一分兑" : "鱼塘礼品店")));
            String c = MainActivity.socketCmd("LIST_CACHE " + label);
            if (c != null && c.contains("\"items\":[")) return c;
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * 单商店到点自动抢：kind = medal|parcel|bean。
     * 到点（±15min 窗口，当日未跑）→ 后台拉最新列表（实时抓包自取）→ 按配置勾选 id 多线程抢。
     */
    private static void autoGrabKind(final ConfigManager cfg, final String kind, long now) {
        boolean on;
        String time, itemSpec;
        if ("medal".equals(kind)) {
            on = cfg.medalOn; time = cfg.medalTime; itemSpec = cfg.medalItem;
        } else if ("parcel".equals(kind)) {
            on = cfg.parcelOn; time = cfg.parcelTime; itemSpec = cfg.parcelItem;
        } else {
            on = cfg.beanOn; time = cfg.beanTime; itemSpec = cfg.beanItem;
        }
        if (!on || time == null || time.isEmpty() || itemSpec == null || itemSpec.isEmpty()) return;
        long t = nextTimeMillis(time, 0);
        // v1.3.7 开抢时刻优先取【商品自身 openTime】(每个商店/每件商品时间不同)
        long itemT = resolveItemOpenAt(kind, itemSpec, now);
        if (itemT > 0) t = itemT;
        // v1.3.8 窗口放宽: 只要今天还没触发(标记), 当天任意时刻都可触发一次(补偿抢)
        //                旧逻辑 15 分钟窗口 -> 错过整天就废(用户反馈"连续几天全错过")
        if (t <= 0 || now < t - 3000) return;
        final String doneKey = "autograb_" + kind;
        if (doneToday(doneKey)) return;
        markDone(doneKey);

        final String fKind = kind;
        final String fItem = itemSpec;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    List<JSONObject> targets = new ArrayList<>();
                    List<String> ids = new ArrayList<>();
                    for (String p : fItem.split("[,，]")) {
                        String id = p.trim();
                        if (id.length() > 0) ids.add(id);
                    }
                    if (ids.isEmpty()) return;
                    // 引擎侧实时拉最新列表（顺带校准北京时间），按勾选 id 组货
                    // v1.3.7 缓存优先(蹲点预热已抓好), 现拉仅兜底, 避免到点超时
                    if ("medal".equals(fKind)) {
                        String lj = cachedShopList(fKind, "XIANYU_MEDAL");
                        if (lj == null) lj = RhMedal.shopList(FishMtopHook.appCtx);
                        targets = RhGrab.pickChecked(lj, ids);
                    } else if ("parcel".equals(fKind)) {
                        String lj = cachedShopList(fKind, "PACKAGE_STAR");
                        if (lj == null) lj = RhParcel.exchangeList(FishMtopHook.appCtx, "normal");
                        targets = RhGrab.pickChecked(lj, ids);
                    } else {
                        String lj = cachedShopList(fKind, "BEAN");
                        if (lj == null) lj = RhRedPacket.exchangeList(FishMtopHook.appCtx, "redpacket");
                        targets = RhGrab.pickChecked(lj, ids);
                    }
                    if (targets.isEmpty()) targets = RhGrab.buildItems(ids, null);
                    appendReport("[" + fKind + "] 定时自动抢 目标 " + targets.size()
                            + " 项，" + RhGrab.DEFAULT_THREADS + " 线程");
                    if ("medal".equals(fKind)) {
                        // v1.3.7 优先走公共档案直发(不现拉列表, 现拉必超时)
                        String ar = RhAutoFlow.grabFromArchive(FishMtopHook.appCtx, "XIANYU_MEDAL",
                                fItem, "mtop.taobao.idle.medal.exchange", "1.0", "{}");
                        appendReport("[" + fKind + "] 档案直发\n" + ar);
                        String r = RhMedal.grab(FishMtopHook.appCtx, ids);
                        appendReport("[" + fKind + "] " + r);
                    } else if ("parcel".equals(fKind)) {
                        String r = RhParcel.grab(FishMtopHook.appCtx, "normal", ids);
                        appendReport("[" + fKind + "] " + r);
                    } else {
                        String r = RhRedPacket.grab(FishMtopHook.appCtx, "redpacket", ids);
                        appendReport("[" + fKind + "] " + r);
                    }
                } catch (Throwable t) {
                    log("[autograb-" + fKind + "] err: " + t);
                }
            }
        }, "rh-autograb-" + kind).start();
    }

    /**
     * v1.3.7 解析所选商品的自身开抢时间(取最小 openTime)。
     * 每 5 分钟刷新一次商品时间表；解析不到时回落到配置的固定时刻。
     */
    private static long resolveItemOpenAt(final String kind, final String itemSpec, long now) {
        Long cached = ITEM_OPEN_AT.get(kind);
        if (cached != null && cached > 0 && now - lastItemOpenScan < 300_000L) return cached;
        lastItemOpenScan = now;
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String lj;
                    if ("medal".equals(kind)) lj = RhMedal.shopList(FishMtopHook.appCtx);
                    else if ("parcel".equals(kind)) lj = RhParcel.exchangeList(FishMtopHook.appCtx, "normal");
                    else lj = RhRedPacket.exchangeList(FishMtopHook.appCtx, "redpacket");
                    if (lj == null || lj.length() < 40) return;
                    java.util.Set<String> want = new java.util.HashSet<>();
                    for (String p : itemSpec.split("[,\uff0c]")) {
                        String id = p.trim();
                        if (id.length() > 0) want.add(id);
                    }
                    long best = 0L;
                    try {
                        org.json.JSONObject o = new org.json.JSONObject(lj);
                        org.json.JSONArray arr = o.optJSONArray("items");
                        if (arr == null) {
                            org.json.JSONObject d = o.optJSONObject("data");
                            if (d != null) arr = d.optJSONArray("data");
                        }
                        if (arr != null) {
                            for (int i = 0; i < arr.length(); i++) {
                                org.json.JSONObject it = arr.optJSONObject(i);
                                if (it == null) continue;
                                String id = it.optString("id", it.optString("benefitId", ""));
                                if (!want.isEmpty() && !want.contains(id)) continue;
                                String ot = it.optString("openTime", it.optString("startTime", ""));
                                if (ot == null || ot.length() == 0) continue;
                                long ms = RhGrab.parseOpenTime(ot);
                                if (ms > 0 && (best == 0 || ms < best)) best = ms;
                            }
                        }
                    } catch (Throwable ignored) { }
                    if (best > 0) {
                        ITEM_OPEN_AT.put(kind, best);
                        appendReport("[定时] " + kind + " 商品开抢时刻 " + best
                                + " (" + new java.text.SimpleDateFormat("MM-dd HH:mm:ss").format(
                                new java.util.Date(best)) + ")");
                    }
                } catch (Throwable ignored) { }
            }
        }, "rh-item-open-" + kind).start();
        return cached == null ? 0L : cached;
    }

    /**
     * 收集抢购目标（v1.3.0 多选）：
     * spec 支持 "id1,id2" / "关键词A|关键词B" / "ALL"（全部有货）/ 空（第一个有货的）。
     * 返回 [{id,name,openTime}]，按开抢时刻升序（先到点的先抢）。
     */
    static List<JSONObject> collectTargets(String listJson, String spec, boolean skipNoStock) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONObject lj = new JSONObject(listJson == null ? "{}" : listJson);
            JSONArray items = lj.optJSONArray("items");
            if (items == null || items.length() == 0) return out;
            String s = spec == null ? "" : spec.trim();
            boolean all = "ALL".equalsIgnoreCase(s) || "*".equals(s);
            List<String> keys = new ArrayList<>();
            if (!all && s.length() > 0) {
                for (String p : s.split("[,，;；|]")) {
                    String t = p.trim();
                    if (t.length() > 0) keys.add(t);
                }
            }
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                // pointbank 商城排除课堂类目噪声：categoryMetadataList 里的 {"id":"40001","title":"精选推荐"}
                if (it.optString("path", "").contains("categoryMetadataList")) continue;
                if (skipNoStock && it.optInt("stock", 1) == 0) continue;
                String id = it.optString("id", "");
                String name = it.optString("name", id);
                boolean hit = all || keys.isEmpty();
                if (!hit) {
                    for (String k : keys) {
                        if (k.equals(id) || name.contains(k)) { hit = true; break; }
                    }
                }
                if (!hit) continue;
                JSONObject o = new JSONObject();
                o.put("id", id);
                o.put("name", name);
                o.put("openTime", it.optString("openTime",
                        it.optString("startTime", it.optString("beginTime", ""))));
                out.add(o);
                if (!all && keys.size() == 1 && out.size() >= 1) {
                    // 单关键词默认只取一个最匹配的（保持旧行为）；多关键词/ALL 全取
                    boolean exactId = keys.get(0).equals(id);
                    if (!exactId) continue;
                }
            }
            // 按开抢时刻升序
            java.util.Collections.sort(out, (a, b) -> {
                long ta = RhGrab.parseOpenTime(a.optString("openTime", null));
                long tb = RhGrab.parseOpenTime(b.optString("openTime", null));
                if (ta < 0) ta = 0;
                if (tb < 0) tb = 0;
                return Long.compare(ta, tb);
            });
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 从列表 JSON（rushListNow 输出）挑目标：keyword 精确 id / 名称包含 匹配；空则取第一个有货的 */
    private static String pickItem(String listJson, String keyword) {
        try {
            JSONObject lj = new JSONObject(listJson == null ? "{}" : listJson);
            JSONArray items = lj.optJSONArray("items");
            if (items == null || items.length() == 0) return null;
            String kw = keyword == null ? "" : keyword.trim();
            for (int i = 0; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                // pointbank 商城排除课堂类目噪声：categoryMetadataList 里的 {"id":"40001","title":"精选推荐"}
                if (it.optString("path", "").contains("categoryMetadataList")) continue;
                if (kw.length() > 0) {
                    if (kw.equals(it.optString("id")) || it.optString("name").contains(kw)) {
                        return it.optString("id");
                    }
                } else if (it.optInt("stock", 1) != 0) {
                    return it.optString("id");
                }
            }
            if (kw.length() == 0) return items.optJSONObject(0).optString("id", null);
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 解析 "HH:mm" 为今天（或明天，若已过且 allowTomorrowWrap=false 则返回已过期判定由调用方处理）的毫秒（v1.3.0：走北京时间） */
    private static long nextTimeMillis(String hhmm, int dayOffset) {
        try {
            String[] p = hhmm.trim().split(":");
            int h = Integer.parseInt(p[0].trim());
            int m = p.length > 1 ? Integer.parseInt(p[1].trim()) : 0;
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("Asia/Shanghai"), java.util.Locale.CHINA);
            c.setTimeInMillis(RhGrab.nowCn());
            c.set(java.util.Calendar.HOUR_OF_DAY, h);
            c.set(java.util.Calendar.MINUTE, m);
            c.set(java.util.Calendar.SECOND, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            c.add(java.util.Calendar.DAY_OF_MONTH, dayOffset);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return -1;
        }
    }

    /* 每日完成标记（external cache rh_exch_done.json） */

    /** v1.3.7 进程内完成标记(优先, 防止文件写失败导致每轮重复触发) */
    private static final java.util.Set<String> DONE_MEM = java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static boolean doneToday(String key) {
        try {
            String today = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date());
            if (DONE_MEM.contains(key + "@" + today)) return true;
            String raw = readCache("rh_exch_done.json");
            JSONObject j = (raw == null || raw.trim().isEmpty()) ? new JSONObject() : new JSONObject(raw);
            return today.equals(j.optString(key, ""));
        } catch (Throwable t) {
            return false;
        }
    }

    private static void markDone(String key) {
        try {
            String today = new java.text.SimpleDateFormat("yyyyMMdd", Locale.US).format(new java.util.Date());
            DONE_MEM.add(key + "@" + today);
            String raw = readCache("rh_exch_done.json");
            JSONObject j = (raw == null || raw.trim().isEmpty()) ? new JSONObject() : new JSONObject(raw);
            j.put(key, today);
            writeCache("rh_exch_done.json", j.toString());
        } catch (Throwable ignored) {
        }
    }

    /* ==================== 通用工具 ==================== */

    /** direct 发请求 + 轮询响应文件（指纹前后比对，比 mtime 可靠） */
    /** v1.3.3 全局单飞锁：所有 pointbank 调用共用一个响应文件（rh_resp_shoppingmall.json），
     *  并发 = A 删文件 B 读空/串包。所有走 callApi 的调用方（缓存线程/调度器/UI/抢购）
     *  在此串行化，配合"返回即读走"不再互相干扰。 */
    private static final Object API_LOCK = new Object();

    private static org.json.JSONObject callApi(String api, String ver, String dataJson, String tag, long timeoutMs) {
        synchronized (API_LOCK) {
            return callApiLocked(api, ver, dataJson, tag, timeoutMs);
        }
    }

    private static org.json.JSONObject callApiLocked(String api, String ver, String dataJson, String tag, long timeoutMs) {
        try {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) return null;
            String tail = api.substring(api.lastIndexOf('.') + 1);
            // v1.3.7 模块按【完整 api 名】落盘(fix62), 旧版才是尾段名 —— 两个都读
            File f = new File(ctx.getExternalCacheDir(), "rh_resp_" + api + ".json");
            if (!f.exists()) f = new File(ctx.getExternalCacheDir(), "rh_resp_" + tail + ".json");
            org.json.JSONObject last = null;
            // v1.3.0：发前删旧响应 + 最多重试 2 次，规避大响应落盘竞态（40002 偶发超时）
            for (int attempt = 0; attempt < 3; attempt++) {
                try { if (f.exists()) f.delete(); } catch (Throwable ignored) {}
                sleep(250);
                String fp0 = fp(f);
                boolean sent = ApiDirect.send(ctx.getClassLoader(), api, ver, dataJson);
                if (!sent) {
                    log("[exch] direct send failed: " + api);
                    return null;
                }
                long deadline = System.currentTimeMillis() + timeoutMs;
                while (System.currentTimeMillis() < deadline) {
                    sleep(350);
                    String fp = fp(f);
                    if (fp != null && !fp.equals(fp0)) {
                        String body = readFile(f);
                        try {
                            org.json.JSONObject j = new org.json.JSONObject(body);
                            last = j;
                            if (firstRet(j) != null && firstRet(j).startsWith("FAIL_")) {
                                log("[exch] " + tag + " attempt" + attempt + " FAIL " + firstRet(j));
                                break; // 业务失败，重试无意义
                            }
                            log("[exch] " + tag + " -> " + firstRet(j));
                            return j;
                        } catch (Throwable e) {
                            break;
                        }
                    }
                }
                log("[exch] " + tag + " attempt" + attempt + " timeout, retry");
            }
            if (last != null) return last;
            log("[exch] timeout: " + tag);
            return null;
        } catch (Throwable t) {
            log("[exch] callApi err: " + t);
            return null;
        }
    }

    /** v1.3.5 公共调用入口（RhListCache 兜底用） */
    public static org.json.JSONObject callApiPublic(String api, String ver, String dataJson, String tag, long timeoutMs) {
        return callApi(api, ver, dataJson, tag, timeoutMs);
    }

    /** v1.3.5 公共提取（RhListCache 兜底用） */
    public static org.json.JSONArray extractItemsPublic(org.json.JSONObject resp) {
        try {
            List<JSONObject> items = extractItems(resp);
            List<JSONObject> real = new ArrayList<>();
            for (JSONObject it : items) {
                if (!it.optString("path", "").contains("categoryMetadataList")) real.add(it);
            }
            org.json.JSONArray arr = new org.json.JSONArray();
            for (JSONObject it : real) arr.put(it);
            return arr;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String fp(File f) {
        try {
            if (!f.exists() || f.length() == 0) return null;
            return f.length() + ":" + f.lastModified();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 通用商品列表提取：递归找「含 id 键 + 名称键」的对象数组。
     * 输出 {id, name, price, stock, path}；兼容各期字段命名漂移。
     */
    static List<JSONObject> extractItems(Object node) {
        List<JSONObject> out = new ArrayList<>();
        walk(node, "$", out, 0);
        return out;
    }

    private static final String[] ID_KEYS = {"benefitId", "itemId", "goodsId", "skuId", "prizeId", "giftId", "id", "commodityId"};
    private static final String[] NAME_KEYS = {"title", "name", "goodsName", "itemName", "prizeName", "skuName"};
    private static final String[] PRICE_KEYS = {"coin", "price", "coinPrice", "needCoin", "costCoin", "amount", "fee", "coinNum"};
    private static final String[] STOCK_KEYS = {"inventoryRemain", "exchangeRemain", "stock", "inventory", "remain", "surplus", "stockNum", "leftNum"};

    private static void walk(Object node, String path, List<JSONObject> out, int depth) {
        if (depth > 8 || node == null) return;
        try {
            if (node instanceof JSONArray) {
                JSONArray arr = (JSONArray) node;
                for (int i = 0; i < arr.length(); i++) {
                    Object el = arr.opt(i);
                    if (el instanceof JSONObject) {
                        JSONObject item = tryItem((JSONObject) el);
                        if (item != null) {
                            item.put("path", path + "[" + i + "]");
                            out.add(item);
                        } else {
                            walk(el, path + "[" + i + "]", out, depth + 1);
                        }
                    } else {
                        walk(el, path + "[" + i + "]", out, depth + 1);
                    }
                }
            } else if (node instanceof JSONObject) {
                JSONObject j = (JSONObject) node;
                Iterator<String> it = j.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    walk(j.opt(k), path + "." + k, out, depth + 1);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static JSONObject tryItem(JSONObject o) {
        try {
            String id = null;
            for (String k : ID_KEYS) {
                String v = o.optString(k, null);
                if (v != null && v.length() > 0 && !v.equals("null")) { id = v; break; }
            }
            String name = null;
            for (String k : NAME_KEYS) {
                String v = o.optString(k, null);
                if (v != null && v.length() > 0) { name = v; break; }
            }
            if (id == null || name == null) return null;
            JSONObject out = new JSONObject();
            out.put("id", id);
            out.put("name", name);
            for (String k : PRICE_KEYS) {
                if (o.has(k)) { out.put("price", o.optString(k)); break; }
            }
            for (String k : STOCK_KEYS) {
                if (o.has(k)) { out.put("stock", parseNum(o.optString(k, "1"))); break; }
            }
            // v1.3.0：开抢时刻（抢兑/秒杀到点抢购的调度依据，原样透出多种命名）
            for (String k : new String[]{"openTime", "startTime", "beginTime", "grabTime", "saleTime",
                    "startTimeStamp", "openTimeStamp", "startTimeMillis", "openTimestamp"}) {
                if (o.has(k)) { out.put("openTime", o.optString(k)); break; }
            }
            // v1.3.0：状态/预约态/价格文案/图标/类目位（UI 展示与场次筛选用）
            if (o.has("status")) out.put("status", o.optString("status"));
            if (o.has("categoryId")) out.put("categoryId", o.optString("categoryId"));
            for (String k : new String[]{"priceText", "priceDesc", "subTitle", "desc", "buttonText"}) {
                if (o.has(k)) { out.put("priceText", o.optString(k)); break; }
            }
            for (String k : new String[]{"icon", "image", "pic", "imgUrl", "picture"}) {
                String v = o.optString(k, null);
                if (v != null && v.startsWith("http")) { out.put("icon", v); break; }
            }
            return out;
        } catch (Throwable t) {
            return null;
        }
    }

    private static int parseNum(String s) {
        try {
            StringBuilder sb = new StringBuilder();
            for (char c : String.valueOf(s).toCharArray()) {
                if (c >= '0' && c <= '9') sb.append(c);
            }
            return sb.length() == 0 ? 1 : Integer.parseInt(sb.toString());
        } catch (Throwable t) {
            return 1;
        }
    }

    private static String firstRet(org.json.JSONObject resp) {
        if (resp == null) return null;
        org.json.JSONArray ret = resp.optJSONArray("ret");
        return ret != null && ret.length() > 0 ? ret.optString(0) : String.valueOf(resp.opt("ret"));
    }

    /* 文件与通知 */

    private static File internalFile(String name) {
        Context c = FishMtopHook.appCtx;
        try {
            return new File(c != null ? c.getFilesDir() : new File("/data/data/com.taobao.idlefish/files"), name);
        } catch (Throwable t) {
            return new File("/data/data/com.taobao.idlefish/files", name);
        }
    }

    private static String readCache(String name) {
        try {
            File f = new File(FishMtopHook.appCtx.getExternalCacheDir(), name);
            return f.exists() ? readFile(f) : "";
        } catch (Throwable t) {
            return "";
        }
    }

    private static void writeCache(String name, String content) {
        try {
            File f = new File(FishMtopHook.appCtx.getExternalCacheDir(), name);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 追加报告（external cache rh_exch_report.txt，尾部 6KB 截断防膨胀） */
    static void appendReport(String line) {
        try {
            File f = new File(FishMtopHook.appCtx.getExternalCacheDir(), "rh_exch_report.txt");
            String old = f.exists() ? readFile(f) : "";
            String now = new java.text.SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new java.util.Date());
            String out = old + now + " " + line + "\n";
            if (out.length() > 6000) out = out.substring(out.length() - 6000);
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(out);
            w.close();
            log("[exch] " + line);
        } catch (Throwable ignored) {
        
        try { RhDailyLog.append(FishMtopHook.appCtx, "抢购", line); } catch (Throwable ign2) { }}
    }

    public static String readReport() {
        try {
            File f = new File(FishMtopHook.appCtx.getExternalCacheDir(), "rh_exch_report.txt");
            return f.exists() ? readFile(f) : "暂无兑换记录";
        } catch (Throwable t) {
            return "暂无兑换记录";
        }
    }

    /** v1.2.1 供守护服务复用：构建通知（不发出） */
    static Notification notifyChannel(Context c, String title, String text, int iconId) {
        NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null && android.os.Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(new android.app.NotificationChannel(
                    "reward_hook", "兑换助手", NotificationManager.IMPORTANCE_DEFAULT));
        }
        Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(c, "reward_hook") : new Notification.Builder(c);
        b.setSmallIcon(android.R.drawable.ic_menu_send)
                .setContentTitle(title == null ? "咸鱼小猪手" : title)
                .setContentText(text == null ? "" : text)
                .setOngoing(true);
        return b.build();
    }

    private static void notify(String title, String text) {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return;
            NotificationManager nm = (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            String channelId = "reward_hook";
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                nm.createNotificationChannel(new android.app.NotificationChannel(
                        channelId, "兑换助手", NotificationManager.IMPORTANCE_DEFAULT));
            }
            Notification.Builder b = android.os.Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(c, channelId) : new Notification.Builder(c);
            b.setSmallIcon(android.R.drawable.ic_menu_send)
                    .setContentTitle("咸鱼小猪手 · " + title)
                    .setContentText(text == null ? "" : text)
                    .setAutoCancel(true);
            nm.notify(1002, b.build());
        } catch (Throwable ignored) {
        }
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

    private static void writeFile(File f, String content) {
        try {
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(content);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) {}
    }

    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
