package caiyu.app;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

import de.robv.android.xposed.XposedBridge;

/**
 * 协议账本（v1.2.0 自动抓包学习器）：
 * 用户在闲鱼里手动做一次「投喂 / 礼品店兑换 / 抢兑 / 会员签到」，
 * 本类把对应 mtop 请求（api/version/data 全量）自动抄录成模板并持久化，
 * 引擎之后按模板回放（动态字段实时刷新），无需任何手工抓包配置。
 *
 * 数据流：
 *   请求侧 FishMtopHook（createMtopContext 后）→ onRequest(api, version, data)
 *   分类打 tag（gift/exchange/feed/member...）→ 模板入账 rh_learn.json
 *   响应侧 MtopFinishEvent → onResponse(api, body) → SUCCESS 即 confirmed
 *
 * 回放（RhExchange）：
 *   取 tag → confirmed 模板 → 刷新 outId/timestamp、覆盖 fishAdCode/gps/asac → 重发
 *
 * 兼容性原则：
 *   - 高频接口（feeds/nextfresh/signin/map.* 等已知链路）不入账，防文件膨胀
 *   - 同 api 同 data 去重计数；只保留最新一份模板
 *   - 全程 try-catch 静默，任何异常不影响宿主闲鱼
 */
public final class RhProtoBook {

    private RhProtoBook() {}

    public static final String TAG_POND_GIFTLIST = "pond.giftlist";
    public static final String TAG_POND_EXCHANGE = "pond.exchange";
    public static final String TAG_POND_FEED    = "pond.feed";
    public static final String TAG_COIN_RUSHLIST = "coin.rushlist";
    public static final String TAG_COIN_EXCHANGE = "coin.exchange";
    public static final String TAG_MEMBER_SIGN  = "member.signin";

    /** 不入账的已知高频接口前缀/包含（防刷盘；全部已有专用链路） */
    private static final String[] NOISE = {
            "nextfresh", "map.init", "map.roll", "coin.signin", "play.sign",
            "queryolivertasklist", "uploadolivertasktrigger", "getolivertaskbenefit",
            "ad.query", "ad.event", "prop.list", "prop.use", "lottery.",
            "energy.list", "energy.issue", "task.award",
            "device.report", "ut.log", "highway.upload", "comment.list",
            "item.recommend", "bubble.show", "item.polish", "shop.daily.benefit",
            "benefitdetail", "sharelimit", "point.pointbank.accountinfo",
            "oliver.benefit.record", "activity.task.award",
    };

    private static final Object LOCK = new Object();
    private static volatile JSONObject book;      // {apis:{api:{version,data,tag,hits,last,confirmed}}}
    private static volatile boolean loaded = false;

    /* ---------------- 初始化与持久化 ---------------- */

    private static File bookFile() {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return null;
            return new File(c.getExternalCacheDir(), "rh_learn.json");
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject book() {
        if (loaded) return book;
        synchronized (LOCK) {
            if (loaded) return book;
            book = new JSONObject();
            try {
                File f = bookFile();
                if (f != null && f.exists() && f.length() > 0) {
                    byte[] b = new byte[(int) f.length()];
                    java.io.FileInputStream in = new java.io.FileInputStream(f);
                    in.read(b);
                    in.close();
                    book = new JSONObject(new String(b, "UTF-8"));
                }
            } catch (Throwable ignored) {
            }
            loaded = true;
            return book;
        }
    }

    private static void save() {
        try {
            File f = bookFile();
            if (f == null) return;
            java.io.FileWriter w = new java.io.FileWriter(f, false);
            w.write(book().toString());
            w.close();
        } catch (Throwable t) {
            log("[learn] save fail: " + t);
        }
    }

    /* ---------------- 入账（请求侧） ---------------- */

    /** FishMtopHook 请求侧调用：分类 + 模板入账 */
    public static void onRequest(String api, String version, String data) {
        try {
            if (api == null) return;
            String la = api.toLowerCase(Locale.US);
            // v1.3.0：放宽到闲鱼 + 菜鸟业务域（菜鸟借壳中继时需要学习其接口）
            boolean idleOrCainiao = la.startsWith("mtop.taobao.idle")
                    || la.startsWith("mtop.cainiao.") || la.startsWith("mtop.com.cainiao.");
            if (!idleOrCainiao) return;
            // v1.3.1：NOISE 里的高频词（task.award / lottery. / benefitdetail 等）是【闲鱼域】的
            // 噪声定义；在菜鸟域它们恰恰是要学的核心接口（如 cnactivitycenter.v2.task.award.cn）。
            // 故噪声过滤只对闲鱼域生效，菜鸟域直接放过，交给 classify 打 tag 定夺。
            boolean cainiaoDomain = la.startsWith("mtop.cainiao.") || la.startsWith("mtop.com.cainiao.");
            if (!cainiaoDomain) {
                for (String n : NOISE) {
                    if (la.contains(n)) return;
                }
            }
            List<String> tags = classify(la);
            if (tags == null || tags.isEmpty()) return;
            if (data == null || data.length() < 2 || data.charAt(0) != '{') return;

            // v1.3.3 关键修复：pointbank.shoppingmall 是"积分商城统一身"——鱼塘/勋章/包裹/金豆
            // 各模块用不同 pointProductCode 调它，若每次请求都回写 data，后写的覆盖先写的，
            // 模板互相污染（鱼塘拉成金豆商城 → 空列表）。此 api 只记账 api/version，
            // data 由各模块调用时按自身 productCode 现生成（mallData/replayMallData 已如此）。
            if (la.equals("mtop.taobao.idle.point.pointbank.shoppingmall")) {
                synchronized (LOCK) {
                    JSONObject apis = book().optJSONObject("apis");
                    if (apis == null) return;
                    JSONObject e0 = apis.optJSONObject(api);
                    if (e0 == null) {
                        e0 = new JSONObject();
                        apis.put(api, e0);
                        e0.put("version", version == null ? "1.0" : version);
                        e0.put("data", "{}");
                        e0.put("hits", 1);
                        e0.put("tag", "coin.rushlist");
                        e0.put("tags", new org.json.JSONArray(
                                new String[]{"coin.rushlist", "pond.giftlist", "pond.exchange"}));
                        e0.put("last", System.currentTimeMillis());
                        save();
                        log("[learn] pointbank template registered (data-free, per-module codes)");
                    } else {
                        e0.put("hits", e0.optInt("hits", 0) + 1);
                        e0.put("last", System.currentTimeMillis());
                    }
                }
                return;
            }

            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null) {
                    apis = new JSONObject();
                    book().put("apis", apis);
                }
                JSONObject e = apis.optJSONObject(api);
                if (e == null) {
                    e = new JSONObject();
                    apis.put(api, e);
                }
                String oldData = e.optString("data", "");
                int hits = e.optInt("hits", 0);
                if (!data.equals(oldData)) {
                    e.put("data", data);
                    e.put("hits", hits + 1);
                    e.put("version", version == null ? "1.0" : version);
                    e.put("tag", tags.get(0));
                    e.put("tags", new org.json.JSONArray(tags));
                    e.put("last", System.currentTimeMillis());
                    save();
                    log("[learn] template captured: " + api + " v" + version
                            + " tags=" + tags + " data=" + preview(data));
                } else {
                    e.put("hits", hits + 1);
                    e.put("last", System.currentTimeMillis());
                    // 纯计数变化不落盘（防刷 IO），下次内容变化时一并保存
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 响应侧确认：SUCCESS → confirmed（回放优先用 confirmed 模板） */
    public static void onResponse(String api, String body) {
        try {
            if (api == null || body == null || !body.contains("SUCCESS")) return;
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                JSONObject e = apis == null ? null : apis.optJSONObject(api);
                if (e == null || e.optBoolean("confirmed", false)) return;
                e.put("confirmed", true);
                save();
                log("[learn] confirmed: " + api);
            }
        } catch (Throwable ignored) {
        }
    }

    /* ---------------- 跨进程学习（菜鸟借壳闭环） ---------------- */

    /**
     * v1.3.0 关键修复：把【菜鸟进程】自学的接口模板并入【当前进程】账本。
     *
     * 背景：bookFile() 用 FishMtopHook.appCtx.getExternalCacheDir()/rh_learn.json，
     * 而 appCtx 是【加载本类的那个进程】的 Context。菜鸟借壳调用时，菜鸟进程内
     * onRequest/onResponse 捕获到的接口模板写进的是【菜鸟私有缓存】的 rh_learn.json；
     * 但引擎（闲鱼进程）resolve → RhProtoBook.templateFor(tag) 读的是【闲鱼】的
     * rh_learn.json —— 两者从不互通，菜鸟学到的模板永远到不了引擎手里。
     *
     * 本方法由引擎（闲鱼进程）主动把菜鸟侧账本文本拉过来，仅合并带 cainiao.* tag
     * 的条目，从而闭合「借壳自动抓包 → 学会 → 回放」的闭环，无需任何手工抓包配置。
     */
    public static void mergeExternalJson(String json) {
        try {
            if (json == null || json.length() < 2) return;
            JSONObject ext = new JSONObject(json);
            JSONObject extApis = ext.optJSONObject("apis");
            if (extApis == null || extApis.length() == 0) return;
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null) {
                    apis = new JSONObject();
                    book().put("apis", apis);
                }
                int merged = 0;
                Iterator<String> it = extApis.keys();
                while (it.hasNext()) {
                    String api = it.next();
                    JSONObject e = extApis.optJSONObject(api);
                    if (e == null) continue;
                    if (!isCainiaoTagged(e)) continue;
                    JSONObject mine = apis.optJSONObject(api);
                    if (mine == null) {
                        apis.put(api, clone(e));
                        merged++;
                        continue;
                    }
                    // 已有同 api 模板：外部更优（confirmed / 真实 data）则取外部
                    boolean extConf = e.optBoolean("confirmed", false);
                    boolean mineConf = mine.optBoolean("confirmed", false);
                    String extData = e.optString("data", "{}");
                    String mineData = mine.optString("data", "{}");
                    if ((!mineConf && extConf) || ("{}".equals(mineData) && !"{}".equals(extData))) {
                        apis.put(api, clone(e));
                        merged++;
                    }
                }
                if (merged > 0) {
                    save();
                    log("[learn] merged " + merged + " cainiao template(s) from external book");
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * v1.3.0：引擎侧主动补录一条已验证可用的模板（含对应 tag）。
     * 用于把「候选探测命中」的 api/version 固化下来，重启后 resolve 直接 tier-1 命中，
     * 免去每次重新借壳探测（省 su 广播 + su cat 轮询）。data 可为 "{}"（列表类接口够用）。
     */
    public static void recordExternal(String api, String version, String data, String tag) {
        try {
            if (api == null || tag == null) return;
            if (data == null || data.length() < 2) data = "{}";
            List<String> tags = new ArrayList<>();
            tags.add(tag);
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null) {
                    apis = new JSONObject();
                    book().put("apis", apis);
                }
                JSONObject e = apis.optJSONObject(api);
                if (e == null) {
                    e = new JSONObject();
                    apis.put(api, e);
                }
                e.put("data", data);
                e.put("version", version == null ? "1.0" : version);
                e.put("tag", tag);
                e.put("tags", new org.json.JSONArray(tags));
                e.put("confirmed", true);
                e.put("hits", e.optInt("hits", 0) + 1);
                e.put("last", System.currentTimeMillis());
                save();
                log("[learn] recordExternal: " + api + " v" + version + " tag=" + tag);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 该模板条目是否带 cainiao.* tag（决定是否可从菜鸟侧账本导入） */
    private static boolean isCainiaoTagged(JSONObject e) {
        if (e == null) return false;
        org.json.JSONArray tags = e.optJSONArray("tags");
        if (tags != null) {
            for (int i = 0; i < tags.length(); i++) {
                if (tags.optString(i, "").startsWith("cainiao.")) return true;
            }
        }
        return e.optString("tag", "").startsWith("cainiao.");
    }

    private static JSONObject clone(JSONObject src) {
        try {
            return new JSONObject(src.toString());
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /* ---------------- 分类 ---------------- */

    private static List<String> classify(String la) {
        List<String> tags = new ArrayList<>();
        // v1.3.1 菜鸟域独立分类并短路：菜鸟 api 的字面关键字与闲鱼域大量撞车
        // （feeds→"feed"、place→"place"、goods→"gift"、reward→"exchange"），
        // 若先走闲鱼分类会把菜鸟接口错打成 pond.feed / coin.exchange，
        // 导致 (a) isCainiaoTagged 判否 → 跨进程合并不了，
        //     (b) templateFor("cainiao.xxx") 永远找不到它。
        // 故菜鸟域只出 cainiao.* tag，绝不再掺闲鱼 tag。
        if (la.startsWith("mtop.cainiao.") || la.startsWith("mtop.com.cainiao.")) {
            return classifyCainiao(la, tags);
        }
        boolean isGift = la.contains("gift") || la.contains("goods") || la.contains("shoppingmall");
        boolean isExchange = la.contains("exchange") || la.contains("swap")
                || la.contains("redeem") || la.contains("pointbank");
        if (la.contains("feed")) tags.add(TAG_POND_FEED);
        // v1.2.2 实机抓包锚定：礼品店/闲鱼币商城真身 API（Redmi K20 Pro 7.28.40 抓包）
        if (la.equals("mtop.taobao.idle.point.pointbank.shoppingmall")) {
            tags.add(TAG_POND_GIFTLIST);
            tags.add(TAG_COIN_RUSHLIST);
        }
        if (la.equals("mtop.taobao.idle.point.pointbank.shoppingmall.upload")) {
            tags.add(TAG_POND_EXCHANGE);
            tags.add(TAG_COIN_EXCHANGE);
        }
        // v1.2.2 extend：闲鱼币商城上传（benefitId 直接 JSON int 而非模板 {} 回放）特殊处理在回放侧
        if (la.equals("mtop.taobao.idle.oliver.show")) tags.add(TAG_COIN_RUSHLIST);
        if (isGift && (la.contains("list") || la.contains("store") || la.contains("index") || la.contains("page"))) {
            tags.add(TAG_POND_GIFTLIST);
        }
        if (isExchange && (la.contains("list") || la.contains("page") || la.contains("index")
                || la.contains("info") || la.contains("activity"))) {
            tags.add(TAG_COIN_RUSHLIST);
        }
        if (isExchange && (la.contains("confirm") || la.contains("create") || la.contains("submit")
                || la.contains("do.") || la.endsWith(".do") || la.contains("place") || la.contains("pick"))) {
            tags.add(TAG_COIN_EXCHANGE);
            tags.add(TAG_POND_EXCHANGE);
        }
        if (isGift && isExchange && !tags.contains(TAG_POND_EXCHANGE)) tags.add(TAG_POND_EXCHANGE);
        if (la.contains("member") && (la.contains("sign") || la.contains("signin"))) tags.add(TAG_MEMBER_SIGN);
        return tags;
    }

    /**
     * v1.3.1 菜鸟域专属分类（与 RhCainiao.TAG_CAINIAO_* 字面一致）。
     * 覆盖实机已观测到的真实形态：
     *   mtop.cainiao.cnactivitycenter.v2.feeds.rewardv2.cn  （活动中心收益流）
     *   mtop.com.cainiao.longquan.place.getpageresourcecontent.cn （龙泉页资源）
     * 以及常见 guajiang/cc/ink 前缀。未知形态一律给 cainiao.find（列表兜底），
     * 保证菜鸟接口至少能被打上 cainiao tag 从而可被合并/回放。
     */
    private static List<String> classifyCainiao(String la, List<String> tags) {
        // 1) 任务域（trigger/finish/complete/report 判定要先于 award，避免 "task.award" 误判）
        if (la.contains("task")) {
            if (la.contains("trigger") || la.contains("finish") || la.contains("complete")
                    || la.contains("report") || la.contains("sign")) {
                tags.add("cainiao.task.trigger");
            } else if (la.contains("award") || la.contains("reward") || la.contains("receive")
                    || la.contains("collect")) {
                tags.add("cainiao.task.award");
            } else {
                tags.add("cainiao.task");
            }
        }
        // 2) 秒杀域（seckill/miaosha/flashsale；buy/order/create → 下单）
        if (la.contains("seckill") || la.contains("miaosha") || la.contains("flashsale")) {
            if (la.contains("buy") || la.contains("order") || la.contains("create")
                    || la.contains("grab")) {
                tags.add("cainiao.seckill.buy");
            } else {
                tags.add("cainiao.seckill");
            }
        }
        // 3) 夺宝域（lottery/duobao/treasure）
        if (la.contains("lottery") || la.contains("duobao") || la.contains("treasure")) {
            if (la.contains("bet") || la.contains("order") || la.contains("buy")
                    || la.contains("join") || la.contains("draw")) {
                tags.add("cainiao.lottery.bet");
            } else {
                tags.add("cainiao.lottery");
            }
        }
        // 4) 商城域（mall/shop/shopping/goods）
        if (la.contains("mall") || la.contains("shopping") || la.contains("shop")
                || la.contains("goods")) {
            tags.add("cainiao.mall");
        }
        // 5) 领取域（claim/receive/collect/pick + reward/benefit）
        if (la.contains("claim") || la.contains("receive") || la.contains("collect")
                || la.contains("pickup") || la.contains("reward") || la.contains("benefit")) {
            if (!tags.contains("cainiao.task.award")) tags.add("cainiao.claim");
        }
        // 6) 列表兜底：以上都没命中时按列表/首页/活动中心/资源页判 find
        if (tags.isEmpty()) {
            tags.add("cainiao.find");
        }
        return tags;
    }

    /* ---------------- 取模板（回放侧） ---------------- */

    /**
     * 取某 tag 的最新模板。优先级：confirmed > 最新 last。
     * 返回 {api, version, data} 的 JSONObject，无模板返回 null。
     */
    public static JSONObject templateFor(String tag) {
        try {
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null) return null;
                JSONObject best = null;
                String bestApi = null;
                Iterator<String> it = apis.keys();
                while (it.hasNext()) {
                    String api = it.next();
                    JSONObject e = apis.optJSONObject(api);
                    if (e == null) continue;
                    if (!tagMatch(e, tag)) continue;
                    if (best == null) { best = e; bestApi = api; continue; }
                    boolean bc = best.optBoolean("confirmed", false);
                    boolean ec = e.optBoolean("confirmed", false);
                    if ((ec && !bc) || (ec == bc && e.optLong("last") > best.optLong("last"))) {
                        best = e; bestApi = api;
                    }
                }
                if (best == null) return null;
                JSONObject out = new JSONObject();
                out.put("api", bestApi);
                out.put("version", best.optString("version", "1.0"));
                out.put("data", best.optString("data", "{}"));
                out.put("confirmed", best.optBoolean("confirmed", false));
                return out;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 取某 tag 下指定 api 的模板（v1.3.0：八点抢兑优先走 oliver.show，一分兑走 shoppingmall）。
     * 无该 api 模板返回 null。
     */
    public static JSONObject templateByApi(String tag, String api) {
        try {
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null) return null;
                JSONObject best = null;
                Iterator<String> it = apis.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    if (!api.equals(k)) continue;
                    JSONObject e = apis.optJSONObject(k);
                    if (e == null || !tagMatch(e, tag)) continue;
                    if (best == null || e.optLong("last") > best.optLong("last")) best = e;
                }
                if (best == null) return null;
                JSONObject out = new JSONObject();
                out.put("api", api);
                out.put("version", best.optString("version", "1.0"));
                out.put("data", best.optString("data", "{}"));
                out.put("source", "learn");
                return out;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * v1.3.2 按 api 名直取模板（不校验 tag）。
     * 背景：实测闲鱼 hook 学到的勋章/包裹/金豆列表接口全被误打到 pond.giftlist /
     * coin.rushlist 大类下，各模块用自己的 tag 查 templateFor/templateByApi 都落空。
     * api 名本身即强语义（如 medal.goods.list），按名直取安全。
     */
    public static JSONObject templateByApiAny(String api) {
        try {
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null || api == null) return null;
                JSONObject e = apis.optJSONObject(api);
                if (e == null) return null;
                JSONObject out = new JSONObject();
                out.put("api", api);
                out.put("version", e.optString("version", "1.0"));
                out.put("data", e.optString("data", "{}"));
                out.put("source", "learn");
                return out;
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean tagMatch(JSONObject e, String tag) {
        if (tag.equals(e.optString("tag"))) return true;
        org.json.JSONArray arr = e.optJSONArray("tags");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                if (tag.equals(arr.optString(i))) return true;
            }
        }
        return false;
    }

    /* ---------------- 模板回放 ---------------- */

    /**
     * 模板回放准备：刷新动态字段（outId/timestamp 等 → 当前毫秒）、
     * 位置字段覆盖为本机实时捕获值、合并额外参数（如 itemId）。
     * 返回可发送的 data JSON 串。
     */
    public static String replayData(String templateData, JSONObject extras) {
        try {
            JSONObject j = new JSONObject(templateData == null ? "{}" : templateData);
            String now = String.valueOf(System.currentTimeMillis());
            String[] dynKeys = {"outId", "requestId", "reqId", "traceId", "timestamp", "time", "ts", "t"};
            for (String k : dynKeys) {
                if (j.has(k)) j.put(k, now);
            }
            String fa = RhLocationContext.fishAdCode();
            String gps = RhLocationContext.gps();
            String asac = RhLocationContext.asac();
            if (fa != null) j.put("fishAdCode", fa); else j.remove("fishAdCode");
            if (gps != null) j.put("gps", gps); else j.remove("gps");
            if (asac != null) j.put("asac", asac);
            if (extras != null) {
                Iterator<String> it = extras.keys();
                while (it.hasNext()) {
                    String k = it.next();
                    j.put(k, extras.get(k));
                }
            }
            return j.toString();
        } catch (Throwable t) {
            return templateData == null ? "{}" : templateData;
        }
    }

    /* ---------------- 汇总（UI/socket 诊断） ---------------- */

    /** 人类可读的学习成果摘要（每行 tag=api v=version hits confirmed） */
    public static String summary() {
        try {
            synchronized (LOCK) {
                JSONObject apis = book().optJSONObject("apis");
                if (apis == null || apis.length() == 0) {
                    return "尚未学到任何模板\n\n在闲鱼里手动完成一次目标动作\n（投喂 / 礼品店兑换 / 抢兑 / 会员签到），\n模块会自动抓下对应协议并学会自动执行。";
                }
                StringBuilder sb = new StringBuilder("已学协议模板 ").append(apis.length()).append(" 条：\n");
                Iterator<String> it = apis.keys();
                while (it.hasNext()) {
                    String api = it.next();
                    JSONObject e = apis.optJSONObject(api);
                    if (e == null) continue;
                    sb.append("· [").append(e.optString("tag", "?")).append("] ")
                            .append(api).append(" v").append(e.optString("version", "1.0"))
                            .append(e.optBoolean("confirmed", false) ? " ✓" : " ?")
                            .append(" ×").append(e.optInt("hits", 0)).append('\n');
                }
                return sb.toString();
            }
        } catch (Throwable t) {
            return "汇总失败: " + t;
        }
    }

    private static String preview(String s) {
        return s.length() > 160 ? s.substring(0, 160) + "...(len=" + s.length() + ")" : s;
    }

    private static void log(String msg) {
        try {
            XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
        RhFileLog.write(msg);
    }
}
