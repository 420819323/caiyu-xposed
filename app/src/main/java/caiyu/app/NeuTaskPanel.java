package caiyu.app;

import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;

/**
 * v1.3.9 今日任务统计面板（新拟物）
 *
 * 展示(按用户要求, 不再只显示"调用成功"):
 *   · 今日任务：已完成 N / 共 M 个
 *   · 获得代币：X 金币/金豆
 *   · 剩余未完成：K 个
 *   · 每项已完成任务 + 其获得的代币数
 *   · 后续计划：到点时间 + 任务名
 */
public final class NeuTaskPanel {

    private NeuTaskPanel() { }


    /** v1.3.11 代币统计网格(商店页/日志页同一数据源) */
    private static void countsGrid(LinearLayout box, JSONObject o, float dp) {
        try {
            JSONObject c = o.optJSONObject("counts");
            if (c == null) return;
            String[][] items = {{"coin", "🪙 闲鱼币"}, {"medal", "🏅 勋章"},
                    {"fragment", "🧩 碎片"}, {"bean", "🫘 金豆"},
                    {"guojiang", "🥫 菜鸟裹酱"}, {"fishpond", "🎣 鱼塘进度"}};
            TextView sec = new TextView(box.getContext());
            sec.setText("各商店代币统计");
            sec.setTextSize(11.5f);
            sec.setTypeface(Typeface.DEFAULT_BOLD);
            sec.setTextColor(0xFF57504A);
            sec.setPadding((int) (4 * dp), (int) (12 * dp), 0, (int) (4 * dp));
            box.addView(sec);
            for (String[] it : items) {
                String v = c.optString(it[0], "");
                if (v.length() == 0 || "-1".equals(v) || "null".equals(v)) continue;
                LinearLayout r = new LinearLayout(box.getContext());
                r.setOrientation(LinearLayout.HORIZONTAL);
                r.setGravity(Gravity.CENTER_VERTICAL);
                r.setBackgroundResource(R.drawable.bg_neu_inset);
                r.setPadding((int) (10 * dp), (int) (8 * dp), (int) (10 * dp), (int) (8 * dp));
                TextView nm = new TextView(box.getContext());
                nm.setText(it[1]);
                nm.setTextSize(11f);
                nm.setTextColor(0xFF23201D);
                nm.setLayoutParams(new LinearLayout.LayoutParams(0,
                        LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                r.addView(nm);
                TextView vv = new TextView(box.getContext());
                vv.setText(v);
                vv.setTextSize(11.5f);
                vv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                vv.setTextColor(0xFF2F4BD0);
                r.addView(vv);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = (int) (5 * dp);
                box.addView(r, lp);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 渲染到容器 */
    public static void render(LinearLayout box, String statsJson) {
        try {
            if (box == null) return;
            box.removeAllViews();
            ContextHolder c = new ContextHolder(box.getContext());
            float dp = box.getResources().getDisplayMetrics().density;

            JSONObject o;
            try {
                o = new JSONObject(statsJson == null ? "{}" : statsJson);
            } catch (Throwable t) {
                o = new JSONObject();
            }

            // ① 总览卡片
            int total = o.optInt("total", 0);
            int remain = o.optInt("remaining", 0);
            long coins = o.optLong("coins", 0);
            JSONArray done = o.optJSONArray("done");
            int doneCount = done == null ? 0 : done.length();

            LinearLayout head = row(box, Gravity.START);
            head.setBackgroundResource(R.drawable.bg_neu_card);
            head.setElevation(3f * dp);
            head.setPadding((int) (14 * dp), (int) (12 * dp), (int) (14 * dp), (int) (12 * dp));

            TextView t1 = text(box, "今日任务  " + doneCount + " / " + total + " 个", 13f, true, 0xFF23201D);
            TextView t2 = text(box, "获得代币  " + coins + " " + o.optString("coinUnit", "金币"), 12f, false, 0xFF2F4BD0);
            TextView t3 = text(box, "剩余未完成  " + remain + " 个", 12f, false, 0xFF57504A);
            head.addView(t1);
            head.addView(t2);
            head.addView(t3);
            box.addView(head, lp(box, 0));
            countsGrid(box, o, dp);

            // ② 已完成任务 + 代币数
            if (done != null && done.length() > 0) {
                TextView sec = text(box, "已完成任务与所得", 11.5f, true, 0xFF57504A);
                sec.setPadding((int) (4 * dp), (int) (10 * dp), 0, (int) (4 * dp));
                box.addView(sec, lp(box, 0));
                for (int i = 0; i < done.length(); i++) {
                    JSONObject it = done.optJSONObject(i);
                    if (it == null) continue;
                    String name = it.optString("name", "");
                    long coin = it.optLong("coin", 0);
                    LinearLayout r = row(box, Gravity.CENTER_VERTICAL);
                    r.setBackgroundResource(R.drawable.bg_neu_inset);
                    r.setPadding((int) (10 * dp), (int) (8 * dp), (int) (10 * dp), (int) (8 * dp));
                    TextView nm = text(box, name, 11f, false, 0xFF23201D);
                    nm.setLayoutParams(new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    r.addView(nm);
                    TextView cv = text(box, coin > 0 ? ("+" + coin) : "已领", 11.5f, true,
                            coin > 0 ? 0xFF2F4BD0 : 0xFF9A9089);
                    cv.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    r.addView(cv);
                    LinearLayout.LayoutParams p2 = lp(box, 0);
                    p2.topMargin = (int) (5 * dp);
                    box.addView(r, p2);
                }
            }

            // ③ 后续计划
            JSONArray next = o.optJSONArray("next");
            if (next != null && next.length() > 0) {
                TextView sec2 = text(box, "后续计划", 11.5f, true, 0xFF57504A);
                sec2.setPadding((int) (4 * dp), (int) (12 * dp), 0, (int) (4 * dp));
                box.addView(sec2, lp(box, 0));
                for (int i = 0; i < next.length(); i++) {
                    JSONObject it = next.optJSONObject(i);
                    if (it == null) continue;
                    LinearLayout r = row(box, Gravity.CENTER_VERTICAL);
                    r.setBackgroundResource(R.drawable.bg_neu_inset);
                    r.setPadding((int) (10 * dp), (int) (8 * dp), (int) (10 * dp), (int) (8 * dp));
                    TextView tm = text(box, it.optString("time", "--:--"), 11.5f, true, 0xFF2F4BD0);
                    tm.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    tm.setLayoutParams(new LinearLayout.LayoutParams(dpWrap(box, 62),
                            LinearLayout.LayoutParams.WRAP_CONTENT));
                    r.addView(tm);
                    TextView nm2 = text(box, it.optString("name", ""), 11f, false, 0xFF23201D);
                    r.addView(nm2);
                    LinearLayout.LayoutParams p2 = lp(box, 0);
                    p2.topMargin = (int) (5 * dp);
                    box.addView(r, p2);
                }
            }
        } catch (Throwable ignored) {
        }
    }


    /**
     * 解析引擎 REPORT 原文 -> 统计结构
     *   (引擎端解析曾被异常吞掉, 改在菜鱼侧解析, 输入是 REPORT 原文, 可靠)
     */
    public static JSONObject parseReport(String report) {
        JSONObject out = new JSONObject();
        JSONArray done = new JSONArray();
        int total = 0, remain = 0;
        long coins = 0;
        String unit = "金币";
        try {
            if (report != null) {
                for (String raw : report.split("\n")) {
                    String l = raw.trim();
                    if (l.length() == 0) continue;
                    int i = l.indexOf("任务总数");
                    if (i >= 0) { total = num(l, i + 4, total); continue; }
                    i = l.indexOf("可领");
                    if (i >= 0) { remain = num(l, i + 2, remain); continue; }
                    i = l.indexOf("今日币变化");
                    if (i >= 0) { coins = numL(l, i + 5, coins); continue; }
                    i = l.indexOf("[领取]");
                    if (i < 0) continue;
                    String rest = l.substring(i + 4).trim();
                    int arrow = rest.indexOf("->");
                    String name = (arrow > 0 ? rest.substring(0, arrow) : rest).trim();
                    int ok = name.indexOf("SUCCESS");
                    if (ok >= 0) name = name.substring(0, ok).trim();
                    if (name.endsWith("::")) name = name.substring(0, name.length() - 2).trim();
                    if (name.length() == 0) {
                        // 兜底: 整行去掉时间戳与标记
                        name = l.replace("[领取]", "").trim();
                        if (name.endsWith("::调用成功")) name = name.substring(0, name.length() - 6).trim();
                    }
                    if (name.length() == 0) continue;
                    JSONObject o = new JSONObject();
                    o.put("name", name);
                    o.put("coin", 0);
                    done.put(o);
                }
            }
            out.put("done", done);
            out.put("total", total);
            out.put("remaining", remain);
            out.put("coins", coins);
            out.put("coinUnit", unit);
        } catch (Throwable ignored) { }
        try {
            org.json.JSONArray nx = nextPlan();
            out.put("next", nx);
        } catch (Throwable ignored) { }
        return out;
    }

    /** 提取数字(从 fromIdx 起) */
    private static int num(String s, int fromIdx, int def) {
        long v = numL(s, fromIdx, def);
        return (int) v;
    }

    private static long numL(String s, int fromIdx, long def) {
        try {
            int i = Math.max(0, Math.min(fromIdx, s.length()));
            // 跳过所有非数字字符
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c >= '0' && c <= '9') break;
                i++;
            }
            if (i >= s.length()) return def;
            // 只取紧跟的一段连续数字(避免多抓)
            StringBuilder sb = new StringBuilder();
            while (i < s.length()) {
                char c = s.charAt(i);
                if (c < '0' || c > '9') break;
                sb.append(c);
                i++;
                if (sb.length() >= 7) break;
            }
            if (sb.length() == 0) return def;
            return Long.parseLong(sb.toString());
        } catch (Throwable t) {
            return def;
        }
    }

    /** 后续计划: 从配置读固定场次 */
    private static JSONArray nextPlan() {
        JSONArray next = new JSONArray();
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg == null) return next;
            String[][] slots = {{cfg.rushTime, "抢购·闲鱼币/一分兑"},
                    {cfg.medalTime, "抢购·勋章"}, {cfg.parcelTime, "抢购·包裹星球"},
                    {cfg.beanTime, "抢购·金豆"}, {cfg.oneCentTime, "抢购·一分兑"}};
            java.util.Calendar cal = java.util.Calendar.getInstance();
            for (String[] sl : slots) {
                if (sl[0] == null || sl[0].trim().isEmpty()) continue;
                try {
                    String[] hm = sl[0].trim().split(":");
                    int hh = Integer.parseInt(hm[0].trim());
                    int mm = Integer.parseInt(hm[1].trim());
                    java.util.Calendar c2 = java.util.Calendar.getInstance();
                    c2.set(java.util.Calendar.HOUR_OF_DAY, hh);
                    c2.set(java.util.Calendar.MINUTE, mm);
                    c2.set(java.util.Calendar.SECOND, 0);
                    if (c2.getTimeInMillis() <= cal.getTimeInMillis()) {
                        c2.add(java.util.Calendar.DAY_OF_YEAR, 1);
                    }
                    JSONObject o = new JSONObject();
                    o.put("time", sl[0].trim());
                    o.put("name", sl[1]);
                    o.put("at", c2.getTimeInMillis());
                    next.put(o);
                } catch (Throwable ignored) { }
            }
        } catch (Throwable ignored) { }
        return next;
    }

    /* ---------- 小工具 ---------- */
    private static final class ContextHolder {
        final android.content.Context ctx;
        ContextHolder(android.content.Context c) { ctx = c; }
    }

    private static LinearLayout row(LinearLayout parent, int gravity) {
        LinearLayout l = new LinearLayout(parent.getContext());
        l.setOrientation(LinearLayout.VERTICAL);
        l.setGravity(gravity);
        l.setLayoutParams(lp(parent, 0));
        return l;
    }

    private static TextView text(LinearLayout parent, String s, float size, boolean bold, int color) {
        TextView t = new TextView(parent.getContext());
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private static LinearLayout.LayoutParams lp(LinearLayout parent, int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p.topMargin = margin;
        return p;
    }

    private static int dpWrap(LinearLayout parent, float dp) {
        return (int) (dp * parent.getResources().getDisplayMetrics().density);
    }
}
