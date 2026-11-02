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

    /** v1.3.9 立即刷新全部商店列表(供 socket 指令 LIST_REFRESH 触发) */
    public static String refreshAllNow() {
        try {
            new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        String[] labels = {"勋章商店", "包裹星球兑换", "金豆兑换", "每日一分兑",
                                "鱼塘礼品店", "裹酱商城", "菜鸟秒杀"};
                        for (String lb : labels) {
                            try { refreshOne(lb); } catch (Throwable ignored) { }
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }, "rh-list-refresh").start();
            return "REFRESHING";
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    /** label -> 列表 JSON（最近一次成功拉取） */
    private static final ConcurrentHashMap<String, String> CACHE = new ConcurrentHashMap<>();
    /** 防风控冷静期：检测到验证(滑块)响应后，暂停列表刷新，避免持续请求加重风控 */
    private static volatile long cooldownUntil = 0L;

    /** 进入冷静期（分钟），期间不再自动刷新商店列表 */
    public static void enterCooldown(long minutes) {
        try {
            long until = System.currentTimeMillis() + Math.max(1, minutes) * 60_000L;
            if (until > cooldownUntil) {
                cooldownUntil = until;
                XposedLog("[list-cache] cooldown " + minutes + "min (风控冷静期)");
            }
        } catch (Throwable ignored) {
        }
    }

    /** 冷静期中? */
    public static boolean inCooldown() {
        return System.currentTimeMillis() < cooldownUntil;
    }
    private static volatile boolean running = false;


    /**
     * v1.3.9 扫【引擎自己 cache】里已捕获的响应文件, 取含该货架关键字且带 items 的那份
     *   解决: 兜底档案在 /Download(660 root) 引擎读不到; 但引擎 cache 里的响应自己读得到
     *   关键字映射: 勋章→medal.shop/mall/store, 包裹星球→packagestar, 金豆→bean/dailyredpacket,
     *             一分兑→XIANYU_BEAN, 礼品店→fishpond/antenergy
     */
    private static String scanCacheResponses(Context ctx, String label) {
        try {
            if (ctx == null) return null;
            // v1.3.9 引擎写的响应在【外部 cache】(/storage/emulated/0/Android/data/<pkg>/cache)
            java.io.File dir = ctx.getExternalCacheDir();
            if (dir == null || !dir.exists()) dir = ctx.getCacheDir();
            if (dir == null) return null;
            String[] keys = keysFor(label);
            java.io.File[] fs = dir.listFiles();
            if (fs == null) return null;
            java.util.Arrays.sort(fs);   // 旧文件在前, 新的覆盖
            String best = null;
            long bestAt = 0;
            for (java.io.File f : fs) {
                String nm = f.getName();
                boolean isSnapshot = nm.startsWith("rh_shelf_snapshot");
                if (!isSnapshot && !(nm.startsWith("rh_resp_") && nm.endsWith(".json"))) continue;
                if (!isSnapshot) {
                    // 响应文件必须命中该商店的关键字
                    boolean hit = false;
                    for (String k : keys) {
                        if (nm.toLowerCase().contains(k.toLowerCase())) { hit = true; break; }
                    }
                    if (!hit) continue;
                }
                if (f.length() < 200) continue;
                String body = readAll(f);
                if (body == null || body.length() < 100) continue;
                if (body.contains("FAIL_SYS_API_NOT_FOUNDED") || body.contains("\"api\":\"\"")) continue;
                // 解析出 items
                org.json.JSONArray arr = extractItems(body);
                if (arr == null || arr.length() == 0) continue;
                long at = f.lastModified();
                if (at >= bestAt) {
                    bestAt = at;
                    best = body;
                }
            }
            if (best != null) {
                XposedLog("[list-cache] cache-resp hit for " + label + " at " + bestAt);
            }
            return best;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 标签 -> 响应文件名关键字 */
    private static String[] keysFor(String label) {
        if (label == null) return new String[0];
        if (label.contains("勋章")) return new String[]{"medal.shop", "medal.mall", "medal.store", "medal.goods"};
        if (label.contains("包裹星球")) return new String[]{"packagestar", "package.star", "packageservice"};
        if (label.contains("金豆")) return new String[]{"dailyredpacket", "bean", "pointbank"};
        if (label.contains("一分兑")) return new String[]{"pointbank.shoppingmall", "shoppingmall", "xianyu.bean"};
        if (label.contains("礼品店")) return new String[]{"fishpond", "antenergy", "fish_pond"};
        if (label.contains("裹酱")) return new String[]{"guajiang", "mall", "shop.goods"};
        if (label.contains("秒杀")) return new String[]{"seckill", "goods.list"};
        return new String[0];
    }

    /** 从 mtop 原始响应里抽出商品数组 */
    private static org.json.JSONArray extractItems(String body) {
        try {
            org.json.JSONObject o = new org.json.JSONObject(body);
            org.json.JSONArray a = o.optJSONArray("items");
            if (a != null && a.length() > 0) return a;
            org.json.JSONObject d = o.optJSONObject("data");
            if (d != null) {
                org.json.JSONArray a2 = d.optJSONArray("data");
                if (a2 != null && a2.length() > 0) return a2;
                a2 = d.optJSONArray("items");
                if (a2 != null && a2.length() > 0) return a2;
                org.json.JSONObject d2 = d.optJSONObject("data");
                if (d2 != null) {
                    a2 = d2.optJSONArray("items");
                    if (a2 != null && a2.length() > 0) return a2;
                    a2 = d2.optJSONArray("list");
                    if (a2 != null && a2.length() > 0) return a2;
                }
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String readAll(java.io.File f) {
        try {
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 8 个商店：label -> 拉取动作 */
    private static void refreshOne(final String label) {
        try {
            Context ctx = FishMtopHook.appCtx;
            if (ctx == null) return;
            // v1.3.9 风控冷静期只挡【发新请求】, 不挡【读已捕获的缓存/快照】
            //   原实现开头直接 return -> 冷却期内列表永远空 -> 商店一个都不显示
            boolean cool = inCooldown();
            String json = null;
            if (!cool) {
                switch (label) {
                // v1.3.5 实测定版：medal 路径（账本模板 + 40001 全量货架 + 空回退）是唯一稳定有货的调用链，
                // rush/onecent/shopListNow 手拼 data 全部超时/空 → 统一切到 medal 同款调用，场次差异由 UI 层过滤
                // v1.3.5 货架码定版（抓包实证）：rush/onecent=XIANYU_BEAN（真实抢购货架），
                // 礼品店=FISH_POND_ANT_ENERGY+140001，勋章=默认 XIANYU_MEDAL
                // v1.3.5 一分兑：页面快照优先（rh_shelf_snapshot.json = 页面真实响应存档），快照无数据才直调
                case "每日一分兑":
                    json = readPageSnapshot();
                    if (json == null) json = RhMedal.shopListPages(ctx, "XIANYU_BEAN", 2);
                    break;
                case "鱼塘礼品店":   json = RhMedal.shopList(ctx, "FISH_POND_ANT_ENERGY"); break;
                // v1.3.7 网关族(勋章/包裹星球/金豆)走【闲鱼进程 + 闲鱼 asac】直调(实测出货)
                case "勋章商店":     json = gatewayIdle(ctx, "mapsearch", true); break;
                case "包裹星球兑换": json = gatewayIdle(ctx, "packageStar", false); break;
                case "金豆兑换":     json = gatewayIdle(ctx, "dailyredpacket2024", false); break;
                case "裹酱商城":     json = RhCainiao.mallList(ctx); break;
                case "菜鸟秒杀":     json = RhCainiao.seckillList(ctx); break;
                default: return;
                }
                }   // v1.3.9 冷却期只跳过直调, 下面的缓存兜底照常执行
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
            // v1.3.9 第一兜底: 扫引擎自己 cache 里已捕获的商品响应(不依赖外部目录权限)
            if (json == null || jsonEmpty) {
                try {
                    String scanned = scanCacheResponses(FishMtopHook.appCtx, label);
                    if (scanned != null) {
                        org.json.JSONArray sa = extractItems(scanned);
                        if (sa != null && sa.length() > 0) {
                            org.json.JSONObject out = new org.json.JSONObject();
                            out.put("api", "cache-resp");
                            out.put("source", "engine-cache");
                            out.put("ret", "SUCCESS::缓存响应");
                            out.put("items", sa);
                            json = out.toString();
                        }
                    }
                } catch (Throwable ignored) { }
            }
            if ((json == null || jsonEmpty) && !isCainiaoLabel) {
                try {
                    Context c2 = FishMtopHook.appCtx;
                    if (c2 != null) {
                        // v1.3.5 标签→货架码映射（与页面真实请求一致）
                        // 标签 → 货架码(与各商店真实接口一致, 避免串架)
                        String code = "XIANYU_MEDAL";
                        if (label.contains("金豆")) code = "BEAN";
                        else if (label.contains("包裹星球")) code = "PACKAGE_STAR";
                        else if (label.contains("一分兑")) code = "XIANYU_BEAN";
                        else if (label.contains("礼品店")) code = "FISH_POND_ANT_ENERGY";
                        // fix55: 档案放公共目录(模块不删), 文件名前缀 caiyu_shelf_
                        java.io.File sf = new java.io.File(
                                new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download"),
                                "caiyu_shelf_" + code + ".json");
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
                    // v1.3.7 同步写公共目录档案(抢购到点直接取)
                    String acode = label.contains("金豆") ? "BEAN"
                            : (label.contains("包裹星球") ? "PACKAGE_STAR"
                            : (label.contains("一分兑") ? "XIANYU_BEAN"
                            : (label.contains("礼品店") ? "FISH_POND_ANT_ENERGY" : "XIANYU_MEDAL")));
                    writeShelfArchive(acode, json);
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


    /** 闲鱼侧网关族直调 + 商品提取(名称/编码/积分/库存) */
    private static String gatewayIdle(Context ctx, String biz, boolean sourceMode) {
        try {
            // v1.3.7 菜鸟域接口只能在【菜鸟进程】发; 在闲鱼进程直接读公共目录档案(收割器持续写入)
            String pkg = ctx != null ? ctx.getPackageName() : "";
            if (!"com.cainiao.wireless".equals(pkg)) {
                String acode = "mapsearch".equals(biz) ? "XIANYU_MEDAL"
                        : ("packageStar".equals(biz) ? "PACKAGE_STAR" : "BEAN");
                java.io.File af = new java.io.File(
                        new java.io.File(android.os.Environment.getExternalStorageDirectory(), "Download"),
                        "caiyu_shelf_" + acode + ".json");
                if (af.exists() && af.length() > 100) {
                    byte[] ab = new byte[(int) af.length()];
                    java.io.FileInputStream ain = new java.io.FileInputStream(af);
                    ain.read(ab);
                    ain.close();
                    String as = new String(ab, "UTF-8");
                    if (as.contains("\"items\":[")) return as;
                }
                return null;
            }
            String body = ApiDirect.sendGatewayIdle(ctx, biz, sourceMode, 15000L);
            if (body == null || body.length() < 20) return null;
            org.json.JSONArray items = ApiDirect.extractGatewayItems(body);
            if (items == null || items.length() == 0) return null;
            org.json.JSONObject out = new org.json.JSONObject();
            out.put("api", "mtop.cainiao.interact.sdk.gateway." + biz + ".cn");
            out.put("source", "idle-gateway");
            out.put("ret", "SUCCESS::调用成功");
            out.put("items", items);
            return out.toString();
        } catch (Throwable t) {
            return null;
        }
    }


    /** 把拉到的列表写进公共目录(caiyu_shelf_<code>.json), 供抢购到点直接取, 不再现拉超时 */
    private static void writeShelfArchive(String code, String json) {
        try {
            if (json == null || !json.contains("\"items\":[")) return;
            java.io.File dir = new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), "Download");
            if (!dir.exists()) dir.mkdirs();
            java.io.FileWriter w = new java.io.FileWriter(new java.io.File(dir, "caiyu_shelf_" + code + ".json"), false);
            w.write(json);
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 读取公共目录里的商店档案(收割器持续写入, 免去进程内现拉) */
    public static String shelfArchive(String code) {
        try {
            if (code == null) return null;
            java.io.File dir = new java.io.File(
                    android.os.Environment.getExternalStorageDirectory(), "Download");
            java.io.File f = new java.io.File(dir, "caiyu_shelf_" + code + ".json");
            if (!f.exists() || f.length() < 100) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            in.read(b);
            in.close();
            String s = new String(b, "UTF-8");
            if (s.contains("\"items\":[")) return s;
            // 兼容 arch 格式({"data":{"data":[...]}}) -> 转成 ui 格式
            try {
                org.json.JSONObject j = new org.json.JSONObject(s);
                org.json.JSONObject d = j.optJSONObject("data");
                org.json.JSONArray arr = d == null ? null : d.optJSONArray("data");
                if (arr != null && arr.length() > 0) {
                    org.json.JSONObject o = new org.json.JSONObject();
                    o.put("api", j.optString("api", ""));
                    o.put("source", "harvest-arch");
                    o.put("ret", "SUCCESS::调用成功");
                    o.put("items", arr);
                    return o.toString();
                }
            } catch (Throwable ignored) {
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 商店名 -> 档案编码 */
    public static String archiveCode(String label) {
        if (label == null) return null;
        if (label.contains("金豆")) return "BEAN";
        if (label.contains("包裹星球")) return "PACKAGE_STAR";
        if (label.contains("一分兑")) return "XIANYU_BEAN";
        if (label.contains("礼品店")) return "FISH_POND_ANT_ENERGY";
        if (label.contains("勋章")) return "XIANYU_MEDAL";
        if (label.contains("裹酱商城")) return "MALL";
        return null;
    }

    /** 取缓存（UI 秒回路径） */
    public static String get(String label) {
        if (label == null) return null;
        String v = CACHE.get(label);
        if (v != null && v.length() > 20) return v;
        // v1.3.7 进程内缓存为空时读公共目录档案(收割器持续写入, 免去现拉超时)
        String arc = shelfArchive(archiveCode(label));
        if (arc != null) return arc;
        return v;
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
                    try { Thread.sleep(480_000L); } catch (InterruptedException e) { return; }
                    for (String label : new String[]{"每日一分兑", "鱼塘礼品店",
                            "勋章商店", "包裹星球兑换", "金豆兑换", "裹酱商城", "菜鸟秒杀"}) {
                        refreshOne(label);
                        try { Thread.sleep(8000); } catch (InterruptedException ignored) { }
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