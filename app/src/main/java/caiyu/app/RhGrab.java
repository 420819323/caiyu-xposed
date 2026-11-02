package caiyu.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * v1.3.0 抢购调度引擎（RhGrab）：
 *  - ⏰ 北京时间对齐：抢兑/秒杀全部按服务端 systemTime 校准本地钟，消除设备时区/时钟漂移延时
 *  - 🚀 多线程抢购：开抢窗口内 N 个线程并发连发（默认 4），每线程独立兑换，谁先成谁停
 *  - ☑️ 多选批量：一组 itemId 并发抢，逐项汇报
 *
 * 商品更新时间来源：列表项 startTime/openTime/beginTime（服务端下发"今日20:00开抢"等），
 * 解析为今日/明日北京时间时刻，到点前 60s 预热列表，到点并发开打。
 */
public final class RhGrab {

    private RhGrab() {}

    /** 默认抢购并发线程数（过多易触发频控，4 实测稳） */
    public static final int DEFAULT_THREADS = 6;
    /** 单目标最多连发次数（到点后窗口内） */
    private static final int MAX_TRY = 60;
    /** 连发间隔（ms）——多线程下每线程各自节流，避免自家人打满频控 */
    private static final long GAP_MS = 150;

    /* ==================== 北京时间 ==================== */

    /** 服务端时间与本地偏移（ms）：正=服务端快。每次任务列表/商品列表拉到 systemTime 就刷新 */
    private static volatile long clockOffsetMs = 0;
    private static volatile long clockAt = 0;

    /** 用服务端时间戳校准本地钟（serverTimeStr="yyyy-MM-dd HH:mm:ss" 或 epoch 毫秒字符串） */
    public static void syncClock(String serverTimeStr) {
        try {
            if (serverTimeStr == null) return;
            long srv;
            String s = serverTimeStr.trim();
            if (s.matches("\\d{10,13}")) {
                srv = s.length() >= 13 ? Long.parseLong(s) : Long.parseLong(s) * 1000L;
            } else {
                java.text.SimpleDateFormat f =
                        new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US);
                f.setTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
                srv = f.parse(s).getTime();
            }
            long now = System.currentTimeMillis();
            clockOffsetMs = srv - now;
            clockAt = now;
        } catch (Throwable ignored) {
        }
    }

    /** 当前北京时间（校准后）毫秒 */
    public static long nowCn() {
        return System.currentTimeMillis() + clockOffsetMs;
    }

    /** 时钟是否已校准（5 分钟内有效） */
    public static boolean clockReady() {
        return clockAt > 0 && System.currentTimeMillis() - clockAt < 5 * 60_000L;
    }

    /* ==================== v1.3.2 自定义到点覆盖 ==================== */

    /**
     * 自定义开抢时刻覆盖（北京时间 epoch ms；0=未启用）。
     * UI「到点定时抢购+自定义时间」设置后，parseOpenTime 对所有商品统一返回该时刻，
     * 使 grabBatch / 各模块 grabFallback 的等待逻辑全部按用户指定时间开抢。
     * 抢购开始后自动清零（one-shot）。
     */
    private static volatile long overrideAtMs = 0;

    /** 设置一次性自定义开抢时刻（UI 调用） */
    public static void setOverrideAt(long atMs) {
        overrideAtMs = atMs;
    }

    /** 当前覆盖时刻（0=无） */
    public static long overrideAt() {
        return overrideAtMs;
    }

    /* ==================== 时间解析 ==================== */

    /**
     * 解析商品开抢时刻 → 今日/明日北京时间毫秒。
     * 支持："HH:mm" / "今日HH:mm" / "明日HH:mm" / "yyyy-MM-dd HH:mm:ss" / epoch。
     * 解析失败返回 -1（调用方按"立即抢"处理）。
     */
    public static long parseOpenTime(String raw) {
        try {
            // v1.3.2 自定义定时覆盖：一次性生效，抢购启动即清零
            long ov = overrideAtMs;
            if (ov > 0) {
                overrideAtMs = 0;
                return ov;
            }
            if (raw == null) return -1;
            String s = raw.trim();
            if (s.length() == 0) return -1;
            if (s.matches("\\d{10,13}")) {
                long v = Long.parseLong(s);
                return v >= 1_000_000_000_000L ? v : v * 1000L;
            }
            java.util.Calendar cal = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("Asia/Shanghai"), java.util.Locale.CHINA);
            cal.setTimeInMillis(nowCn());
            boolean tomorrow = s.contains("明日") || s.contains("明天");
            java.util.regex.Matcher hm = java.util.regex.Pattern
                    .compile("(\\d{1,2}):(\\d{2})").matcher(s);
            if (hm.find()) {
                int h = Integer.parseInt(hm.group(1));
                int mi = Integer.parseInt(hm.group(2));
                cal.set(java.util.Calendar.HOUR_OF_DAY, h);
                cal.set(java.util.Calendar.MINUTE, mi);
                cal.set(java.util.Calendar.SECOND, 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                if (tomorrow) cal.add(java.util.Calendar.DAY_OF_MONTH, 1);
                long t = cal.getTimeInMillis();
                // 今日时刻已过且未标"明日" → 视为明日
                if (!tomorrow && t < nowCn() - 60_000L) t += 24L * 3600_000L;
                return t;
            }
            java.util.regex.Matcher ym = java.util.regex.Pattern
                    .compile("(\\d{4})-(\\d{1,2})-(\\d{1,2})[\\sT]+(\\d{1,2}):(\\d{2})").matcher(s);
            if (ym.find()) {
                cal.set(Integer.parseInt(ym.group(1)), Integer.parseInt(ym.group(2)) - 1,
                        Integer.parseInt(ym.group(3)), Integer.parseInt(ym.group(4)),
                        Integer.parseInt(ym.group(5)), 0);
                cal.set(java.util.Calendar.MILLISECOND, 0);
                return cal.getTimeInMillis();
            }
        } catch (Throwable ignored) {
        }
        return -1;
    }

    /* ==================== 多线程抢购 ==================== */

    public static class GrabResult {
        public int total;
        public int success;
        public int fail;
        public List<String> detail = new ArrayList<>();

        public String summary() {
            return "成功 " + success + "/" + total + (fail > 0 ? "，失败 " + fail : "");
        }
    }

    /**
     * 到点多线程抢一批商品。
     *
     * @param tag      RhProtoBook tag（coin.exchange / pond.exchange / 新模块各自的 tag）
     * @param cands    候选接口表（账本无模板时兜底探测）
     * @param items    待抢商品 [{id, name, openTime}]（id 即 benefitId）
     * @param threads  并发线程数（<=1 时退化为串行）
     * @param leadMs   提前开打毫秒（默认 0；负值=延迟，一般不用）
     */
    public static GrabResult grabBatch(final String tag, final String[] cands,
                                       final List<JSONObject> items, int threads, long leadMs) {
        final GrabResult r = new GrabResult();
        r.total = items.size();
        if (items.isEmpty()) return r;
        final int nThreads = Math.max(1, Math.min(8, threads));

        // 1. 求最早开抢时刻（有解析失败的按"已到点"处理）
        long earliest = -1;
        for (JSONObject it : items) {
            long t = parseOpenTime(it.optString("openTime", null));
            if (t > 0 && (earliest < 0 || t < earliest)) earliest = t;
        }

        // 2. 等到点（带 60s 预热；北京时间已校准才等待，未校准按立即抢，避免时钟不准永久阻塞）
        if (earliest > 0 && clockReady()) {
            long wait = earliest - nowCn() - leadMs;
            if (wait > 0) {
                RhExchange.appendReport("[抢购] 最早开抢 " + fmt(earliest)
                        + "，等待 " + (wait / 1000) + "s（" + nThreads + " 线程待命）");
                try {
                    Thread.sleep(Math.min(wait, 30 * 60_000L)); // 最长等 30 分钟防挂死
                } catch (InterruptedException ignored) {
                }
            }
        }

        final AtomicInteger done = new AtomicInteger(0);
        final Object lock = new Object();
        final List<Thread> pool = new ArrayList<>();

        // 3. 工作队列：线程池从队列取商品抢（先到点的先抢，队列天然负载均衡）
        final List<JSONObject> queue = new ArrayList<>(items);
        for (int t = 0; t < nThreads; t++) {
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
                        for (int i = 0; i < MAX_TRY; i++) {
                            ret = RhExchange.exchangeNow(tag, cands, id, "抢购 " + name);
                            if (ret != null && ret.contains("SUCCESS")) break;
                            if (ret != null && (ret.contains("SOLD_OUT") || ret.contains("STOCK_NOT_ENOUGH")
                                    || ret.contains("ALREADY"))) break; // 抢空/已兑：重试无意义
                            try {
                                Thread.sleep(GAP_MS);
                            } catch (InterruptedException ignored) {
                            }
                        }
                        synchronized (lock) {
                            if (ret != null && ret.contains("SUCCESS")) {
       r.success++;
       // v1.3.11 抢购成功通知(引擎上下文)
       try {
           android.content.Context nc = FishMtopHook.appCtx;
           if (nc != null) RhExchange.notifyText(nc,
                   "🎉 抢购成功", "商品已提交兑换/下单请求", 4300);
       } catch (Throwable ignored) { }
   }
                            else r.fail++;
                            r.detail.add(name + " -> " + (ret == null ? "无响应" : ret));
                            RhExchange.appendReport("[抢购] " + name + " -> " + (ret == null ? "无响应" : ret));
                            done.incrementAndGet();
                        }
                    }
                }
            }, "rh-grab-" + t);
            pool.add(th);
        }
        for (Thread th : pool) th.start();
        for (Thread th : pool) {
            try {
                th.join();
            } catch (InterruptedException ignored) {
            }
        }
        return r;
    }

    /** 便捷重载：默认 4 线程 */
    public static GrabResult grabBatch(String tag, String[] cands, List<JSONObject> items) {
        return grabBatch(tag, cands, items, DEFAULT_THREADS, 0);
    }

    /**
     * v1.3.2 自定义到点抢购：用户指定开抢时刻（北京时间 epoch ms），覆盖商品自带 openTime。
     * 未指定（atMs<=0）时退化为普通 grabBatch。其余逻辑（预热/多线程/重试）完全一致。
     */
    public static GrabResult grabBatchAt(final String tag, final String[] cands,
                                         final List<JSONObject> items, int threads, long atMs) {
        if (atMs <= 0) return grabBatch(tag, cands, items, threads, 0);
        // 把每项 openTime 统一改成用户指定时刻（grabBatch 内部取最早项等待）
        List<JSONObject> stamped = new ArrayList<>();
        for (JSONObject it : items) {
            JSONObject o = new JSONObject();
            try {
                o.put("id", it.optString("id"));
                o.put("name", it.optString("name", it.optString("id")));
                o.put("openTime", String.valueOf(atMs));
            } catch (Throwable ignored) {
            }
            stamped.add(o);
        }
        return grabBatch(tag, cands, stamped, threads, 0);
    }

    private static String fmt(long ms) {
        try {
            return new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US)
                    .format(new java.util.Date(ms));
        } catch (Throwable t) {
            return String.valueOf(ms);
        }
    }

    /* ==================== 列表构造（从 UI 勾选） ==================== */

    /** 把勾选的 id 列表 + 名称表组装成 items（nameMap 可空） */
    public static List<JSONObject> buildItems(List<String> ids, java.util.Map<String, String> nameMap) {
        List<JSONObject> out = new ArrayList<>();
        for (String id : ids) {
            if (id == null || id.isEmpty()) continue;
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("name", nameMap != null && nameMap.get(id) != null ? nameMap.get(id) : id);
            } catch (Throwable ignored) {
            }
            out.add(o);
        }
        return out;
    }

    /** 从列表 JSON（{items:[...]}）按勾选 id 过滤出 items */
    public static List<JSONObject> pickChecked(String listJson, List<String> checkedIds) {
        List<JSONObject> out = new ArrayList<>();
        try {
            JSONObject j = new JSONObject(listJson);
            JSONArray arr = j.optJSONArray("items");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject it = arr.getJSONObject(i);
                String id = it.optString("id", "");
                if (checkedIds.contains(id)) {
                    JSONObject o = new JSONObject();
                    o.put("id", id);
                    o.put("name", it.optString("name", id));
                    o.put("openTime", it.optString("openTime",
                            it.optString("startTime", it.optString("beginTime", ""))));
                    out.add(o);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }
}
