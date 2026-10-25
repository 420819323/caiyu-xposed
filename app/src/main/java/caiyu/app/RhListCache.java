package caiyu.app;

import android.content.Context;

import org.json.JSONObject;

import java.util.concurrent.ConcurrentHashMap;

/**
 * v1.3.3 商店列表常驻缓存（RhListCache）：
 *  - 引擎（闲鱼主进程）后台线程每 5 分钟自动拉取全部 8 个商店列表（实时抓包）
 *  - 结果存内存 map + 落盘（沿用各模块 writeCache）
 *  - UI 打开磁贴 → LIST_CACHE 指令秒回缓存（零等待），后台仍会静默刷新
 * 与抢购调度解耦：抢购引擎（RhExchange scheduler / RhGrab）到点时用最新缓存/现场列表均可。
 */
public final class RhListCache {

    private RhListCache() {}

    /** label -> 列表 JSON（最近一次成功拉取） */
    private static final ConcurrentHashMap<String, String> CACHE = new ConcurrentHashMap<>();
    private static volatile boolean running = false;

    /** 8 个商店：label -> 拉取动作 */
    private static void refreshOne(final String label) {
        try {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) return;
            String json;
            switch (label) {
                // v1.3.5 实测定版：medal 路径（账本模板 + 40001 全量货架 + 空回退）是唯一稳定有货的调用链，
                // rush/onecent/shopListNow 手拼 data 全部超时/空 → 统一切到 medal 同款调用，场次差异由 UI 层过滤
                // v1.3.5 货架码定版（抓包实证）：rush/onecent=XIANYU_BEAN（真实抢购货架），
                // 礼品店=FISH_POND_ANT_ENERGY+140001，勋章=默认 XIANYU_MEDAL
                // v1.3.5 一分兑：页面快照优先（rh_shelf_snapshot.json = 页面真实响应存档），快照无数据才直调
                case "每日一分兑":
                    json = readPageSnapshot();
                    if (json == null) json = RhMedal.shopListPages(ctx, "XIANYU_MEDAL", 2);
                    break;
                case "鱼塘礼品店":   json = RhMedal.shopList(ctx, "FISH_POND_ANT_ENERGY"); break;
                case "勋章商店":     json = RhMedal.shopList(ctx, "XIANYU_COIN"); break;
                case "包裹星球兑换": json = RhParcel.exchangeList(ctx, "normal"); break;
                case "金豆兑换":     json = RhRedPacket.exchangeList(ctx, "redpacket"); break;
                case "裹酱商城":     json = RhCainiao.mallList(ctx); break;
                case "菜鸟秒杀":     json = RhCainiao.seckillList(ctx); break;
                default: return;
            }
            boolean isCainiaoLabel = label.contains("裹酱") || label.contains("秒杀");
            // v1.3.5 终极兜底（优先级递减，菜鸟标签不参与闲鱼兜底防串架）：
            //  1) 页面快照 rh_shelf_page.json（ANET 截获的页面真实货架，最权威）
            //  2) 已知有货的 medal 通道
            // v1.3.5 空判定：错误 JSON（无 items 数组）与空 items 都算空 → 走兜底
            boolean jsonEmpty = true;
            if (json != null && json.trim().startsWith("{")) {
                try {
                    JSONObject o = new JSONObject(json);
                    jsonEmpty = o.optJSONArray("items") == null
                            || o.optJSONArray("items").length() == 0;
                } catch (Throwable t) {
                    jsonEmpty = true;
                }
            }
            if ((json == null || jsonEmpty) && !isCainiaoLabel) {
                try {
                    Context c2 = FishMtopHook.appCtx;
                    if (c2 != null) {
                        // v1.3.5 标签→货架码映射（与页面真实请求一致）
                        String code = "XIANYU_MEDAL";
                        if (label.contains("一分兑")) code = "XIANYU_MEDAL";
                        else if (label.contains("礼品店")) code = "FISH_POND_ANT_ENERGY";
                        java.io.File sf = new java.io.File(c2.getExternalCacheDir(), "rh_shelf_" + code + ".json");
                        if (sf.exists() && sf.length() > 500) {
                            byte[] bb = new byte[(int) sf.length()];
                            java.io.FileInputStream fin = new java.io.FileInputStream(sf);
                            fin.read(bb); fin.close();
                            String snap = new String(bb, "UTF-8");
                            // 快照是 mtop 原始响应 {"api":..,"data":{"data":[...]},"ret":[..]}——转成标准 items 格式
                            if (snap.contains("\"data\"")) {
                                JSONObject so = new JSONObject(snap);
                                JSONObject sd = so.optJSONObject("data");
                                org.json.JSONArray arr = sd == null ? null : sd.optJSONArray("data");
                                if (arr != null && arr.length() > 0) {
                                    JSONObject out2 = new JSONObject();
                                    out2.put("api", "page-snapshot");
                                    out2.put("source", "anet-snapshot");
                                    out2.put("ret", "SUCCESS::调用成功");
                                    out2.put("items", arr);
                                    json = out2.toString();
                                    XposedLog("used page snapshot items=" + arr.length() + " for " + label);
                                }
                            }
                        }
                    }
                } catch (Throwable ignored) { }
            }
            if (json != null && json.trim().startsWith("{")) {
                JSONObject o = new JSONObject(json);
                boolean hasItems = o.optJSONArray("items") != null
                        && o.optJSONArray("items").length() > 0;
                if (hasItems) {
                    // 有货结果永远覆盖（包括覆盖之前的空/错误缓存）
                    CACHE.put(label, json);
                    EMPTY_STREAK.remove(label);
                } else {
                    // 空/错误结果：只在缓存里还没有"好数据"时才写入（避免好缓存被空结果冲掉）
                    String old = CACHE.get(label);
                    boolean oldGood = old != null && old.contains("\"items\":[{");
                    if (!oldGood) CACHE.put(label, json);
                    EMPTY_STREAK.merge(label, 1, Integer::sum);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 连续空结果计数（空商店下轮提前重试） */
    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> EMPTY_STREAK =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 取缓存（UI 秒回路径） */
    public static String get(String label) {
        return label == null ? null : CACHE.get(label);
    }

    /** 启动常驻刷新线程（引擎主进程 Application 就绪后调用一次） */
    public static synchronized void start(final Context ctx) {
        if (running) return;
        running = true;
        new Thread(new Runnable() {
            @Override
            public void run() {
                // 启动即先刷一轮（错开 2s/个，避免同时打接口触发频控）
                for (String label : new String[]{"每日一分兑", "鱼塘礼品店",
                        "勋章商店", "包裹星球兑换", "金豆兑换", "裹酱商城", "菜鸟秒杀"}) {
                    refreshOne(label);
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                }
                while (true) {
                    // v1.3.4 防风控（实测 5min 高频轮询触发闲鱼滑块验证）：
                    // 周期放宽到 15 分钟 + 每商店错开 5s + 仅刷有勾选/开抢临近的商店
                    try { Thread.sleep(900_000L); } catch (InterruptedException e) { return; }
                    for (String label : new String[]{"每日一分兑", "鱼塘礼品店",
                            "勋章商店", "包裹星球兑换", "金豆兑换", "裹酱商城", "菜鸟秒杀"}) {
                        refreshOne(label);
                        try { Thread.sleep(5000); } catch (InterruptedException ignored) { }
                    }
                }
            }
        }, "rh-list-cache").start();
        XposedLog("[list-cache] scheduler armed (8 shops, 5min cycle)");
    }

    /** v1.3.5 读菜鸟进程落盘的独立货架文件（su cat，跨 APP 隔离） */
    private static String readCainiaoShelf(String name) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{
                    "su", "-c", "cat /storage/emulated/0/Android/data/com.cainiao.wireless/cache/" + name});
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String ln;
            while ((ln = r.readLine()) != null) sb.append(ln).append(String.valueOf((char)10));
            p.waitFor();
            String s = sb.toString();
            return s.contains("\"items\":[{") ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** v1.3.5 读页面快照（rh_shelf_snapshot.json = 页面真实响应，一次浏览永久有效） */
    private static String readPageSnapshot() {
        try {
            Context c = FishMtopHook.appCtx;
            if (c == null) return null;
            java.io.File f = new java.io.File(c.getExternalCacheDir(), "rh_shelf_snapshot.json");
            if (!f.exists() || f.length() < 500) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream fin = new java.io.FileInputStream(f);
            fin.read(b);
            fin.close();
            String s = new String(b, "UTF-8");
            JSONObject j = new JSONObject(s);
            JSONObject d = j.optJSONObject("data");
            org.json.JSONArray arr = d == null ? null : d.optJSONArray("data");
            if (arr == null || arr.length() == 0) return null;
            JSONObject out = new JSONObject();
            out.put("api", "page-snapshot");
            out.put("source", "page-snapshot");
            out.put("ret", "SUCCESS::调用成功");
            out.put("items", arr);
            return out.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static void XposedLog(String msg) {
        try {
            de.robv.android.xposed.XposedBridge.log("[RewardHook] " + msg);
        } catch (Throwable ignored) {
        }
    }
}