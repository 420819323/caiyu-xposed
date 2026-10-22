package com.piggyhand.fish;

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
            if (api == null || !api.toLowerCase(Locale.US).startsWith("mtop.taobao.idle")) return;
            String la = api.toLowerCase(Locale.US);
            for (String n : NOISE) {
                if (la.contains(n)) return;
            }
            List<String> tags = classify(la);
            if (tags == null || tags.isEmpty()) return;
            if (data == null || data.length() < 2 || data.charAt(0) != '{') return;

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

    /* ---------------- 分类 ---------------- */

    private static List<String> classify(String la) {
        List<String> tags = new ArrayList<>();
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
