package caiyu.app;

import android.content.Context;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayDeque;
import java.util.Date;
import java.util.Locale;

/**
 * v1.3.4 内置抓包器（RhPacketCap）：
 *  - 实时捕获宿主进程内全部 mtop 请求/响应（api/version/data/ret/耗时），带进程包名标注
 *  - 环形缓冲 500 条（内存），UI 经 socket CAP_LOG 拉取 / CAP_ON / CAP_OFF 开关
 *  - 抓包日志页独立展示（与钓鱼/收菜并列），支持导出
 * 引擎双进程（闲鱼+菜鸟）各自持有实例，UI 轮询两端合并展示。
 */
public final class RhPacketCap {

    private RhPacketCap() {}

    public static class Entry {
        public long ts;
        public String dir;      // "REQ" / "RESP"
        public String pkg;      // 宿主包名（进程）
        public String api;
        public String version;
        public String data;     // 请求 data / 响应 body（截断）
        public String ret;      // 响应 ret
        public long elapsedMs;  // 配对耗时（响应条目）

        public String render() {
            StringBuilder sb = new StringBuilder();
            sb.append(fmt(ts)).append(' ').append(dir).append('[').append(shortPkg(pkg)).append("] ");
            sb.append(api);
            if (version != null && !version.isEmpty()) sb.append(" v").append(version);
            if ("REQ".equals(dir)) {
                if (data != null && !data.isEmpty()) sb.append("\n    data=").append(oneLine(data, 32768));
            } else {
                if (ret != null) sb.append("  ret=").append(ret);
                if (elapsedMs > 0) sb.append("  (").append(elapsedMs).append("ms)");
                if (data != null && !data.isEmpty()) sb.append("\n    body=").append(oneLine(data, 32768));
            }
            return sb.toString();
        }

        private static String shortPkg(String p) {
            if (p == null) return "?";
            if (p.contains("cainiao")) return "菜鸟";
            if (p.contains("idlefish")) return "闲鱼";
            return p;
        }
    }

    private static final int CAPACITY = 500;
    private static final ArrayDeque<Entry> BUF = new ArrayDeque<>(CAPACITY);
    private static volatile boolean on = true; // 默认开（开销：仅内存环形追加）
    private static final Object LOCK = new Object();

    public static boolean isOn() { return on; }

    public static void setOn(boolean v) {
        on = v;
        if (!v) return;
    }

    public static void clear() {
        synchronized (LOCK) {
            BUF.clear();
        }
    }

    /** 请求侧：MtopRequest setData/setApiName 组装完成 */
    public static void req(String pkg, String api, String version, String data) {
        if (!on) return;
        Entry e = new Entry();
        e.ts = System.currentTimeMillis();
        e.dir = "REQ";
        e.pkg = pkg;
        e.api = api;
        e.version = version;
        e.data = data;
        push(e);
    }

    /** 响应侧：MtopFinishEvent / 响应落盘处 */
    public static void resp(String pkg, String api, String body, String ret, long elapsedMs) {
        if (!on) return;
        Entry e = new Entry();
        e.ts = System.currentTimeMillis();
        e.dir = "RESP";
        e.pkg = pkg;
        e.api = api;
        e.ret = ret;
        e.elapsedMs = elapsedMs;
        e.data = body;
        push(e);
    }

    /** 拉取最近 limit 条（UI socket） */
    public static String dump(int limit) {
        StringBuilder sb = new StringBuilder();
        synchronized (LOCK) {
            int skipped = Math.max(0, BUF.size() - limit);
            int i = 0;
            for (Entry e : BUF) {
                if (i++ < skipped) continue;
                sb.append(e.render()).append('\n');
            }
        }
        if (sb.length() == 0) return "（抓包缓冲为空——开关已关或宿主无 mtop 流量）";
        return sb.toString();
    }

    public static int size() {
        synchronized (LOCK) {
            return BUF.size();
        }
    }

    private static void push(Entry e) {
        synchronized (LOCK) {
            if (BUF.size() >= CAPACITY) BUF.pollFirst();
            BUF.addLast(e);
        }
        // v1.3.5 跨进程抓包：菜鸟进程的包落盘（闲鱼 UI 的 CAP_LOG 合并读取）
        try {
            Context c = FishMtopHook.appCtx;
            if (c != null && !"com.taobao.idlefish".equals(c.getPackageName())) {
                File f = new File(c.getExternalCacheDir(), "rh_cap_cainiao.txt");
                if (f.length() > 300 * 1024) { f.delete(); }
                java.io.FileWriter w = new java.io.FileWriter(f, true);
                w.write(e.render());
                w.write('\n');
                w.close();
            }
        } catch (Throwable ignored) {
        }
    }

    private static String oneLine(String s, int max) {
        if (s == null) return "";
        String x = s.replace('\n', ' ');
        return x.length() > max ? x.substring(0, max) + "...(len=" + s.length() + ")" : x;
    }

    private static String fmt(long ts) {
        try {
            return new SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(new Date(ts));
        } catch (Throwable t) {
            return String.valueOf(ts);
        }
    }
}
