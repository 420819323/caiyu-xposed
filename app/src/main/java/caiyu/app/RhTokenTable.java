package caiyu.app;

import android.content.Context;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.3.9 每日代币数据表
 *
 * 目标：把"今天到底从哪来、拿了多少、哪个软件"用**表格**讲清楚（替代原气泡）。
 * 数据来源：当天日志 rh_log_<yyyyMMdd>.txt（引擎侧追加）+ 任务奖励接口 getolivertaskbenefit。
 *
 * 表结构：来源 | 数量 | 所属软件
 */
public final class RhTokenTable {

    public static final class Row {
        public final String source;   // 来源(任务名/签到/碎片…)
        public long amount;           // 数量(-1 = 未取到)
        public final String app;      // 所属软件(闲鱼/菜鸟)
        public final String time;     // 时间
        public final String id;       // 任务 deliveryId(用于查奖励)
        public boolean estimated;     // true = 数量为按余额差值均分的估算值

        Row(String source, long amount, String app, String time) {
            this(source, amount, app, time, "");
        }

        Row(String source, long amount, String app, String time, String id) {
            this.source = source;
            this.amount = amount;
            this.app = app;
            this.time = time;
            this.id = id == null ? "" : id;
        }
    }

    private RhTokenTable() { }

    /** 读当天日志并解析成表 */
    public static List<Row> build(Context ctx) {
        List<Row> rows = new ArrayList<>();
        String day = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        // v1.3.9 菜鱼 App 只能读自己的目录(收割器已 chown), 引擎读不了 /sdcard/Download
        String[] paths = {
                "/data/user/0/caiyu.app/files/rh_log_" + day + ".txt",
                "/storage/emulated/0/Download/rh_log_" + day + ".txt",
                "/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_log_" + day + ".txt",
                "/storage/emulated/0/Android/data/com.cainiao.wireless/cache/rh_log_" + day + ".txt" };
        List<String> txts = new ArrayList<>();
        for (String p : paths) {
            String txt = read(p);
            if (txt == null) continue;
            txts.add(txt);
            parse(txt, rows);
        }
        fillAmounts(ctx, rows);
        fillByBalanceDelta(rows, txts);
        return rows;
    }

    /** 收集所有读到的日志文本(用于余额差值兜底) */
    private static final List<String> gTexts = new ArrayList<>();

    /**
     * 数量兜底: benefit 接口拿不到时, 用当天"币余额差值"按领取项均分(标注为估算)
     * 口径: [基准] 起始币余额 X  ->  [今日币变化] +N  ->  或日志里的结束余额
     */
    private static void fillByBalanceDelta(List<Row> rows, List<String> txts) {
        try {
            long delta = -1;
            for (String t : txts) {
                Matcher m = Pattern.compile("今日币变化\\s*\\+(\\d+)").matcher(t);
                if (m.find()) {
                    try {
                        delta = Long.parseLong(m.group(1));
                    } catch (Throwable ignored) {
                    }
                    break;
                }
            }
            if (delta <= 0) {
                // 用 起始余额 / 结束余额 推
                long start = -1, end = -1;
                for (String t : txts) {
                    Matcher ms = Pattern.compile("起始币余额\\s*(\\d+)").matcher(t);
                    if (ms.find()) {
                        try {
                            start = Long.parseLong(ms.group(1));
                        } catch (Throwable ignored) {
                        }
                    }
                    Matcher me = Pattern.compile("结束币余额\\s*(\\d+)").matcher(t);
                    if (me.find()) {
                        try {
                            end = Long.parseLong(me.group(1));
                        } catch (Throwable ignored) {
                        }
                    }
                }
                if (start >= 0 && end >= 0 && end > start) delta = end - start;
            }
            if (delta <= 0) return;
            // 待补的行(没有确切数量的领取项)按均分
            int unk = 0;
            for (Row r : rows) {
                if (r.amount < 0 && r.id != null && r.id.length() > 1) unk++;
            }
            if (unk <= 0) return;
            long each = delta / unk;
            for (Row r : rows) {
                if (r.amount < 0 && r.id != null && r.id.length() > 1) {
                    r.amount = each;
                    r.estimated = true;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 用 getolivertaskbenefit 补每个任务的奖励数量 */
    private static void fillAmounts(Context ctx, List<Row> rows) {
        try {
            if (ctx == null || rows.isEmpty()) return;
            for (Row r : rows) {
                if (r.amount >= 0) continue;
                if (r.id == null || r.id.length() < 2) continue;
                try {
                    // v1.3.9 通过 socket 向引擎进程查询(引擎才有闲鱼协议栈)
                    String body = MainActivity.socketCmd("BENEFIT " + r.id);
                    long v = parseBenefit(body);
                    if (v > 0) r.amount = v;
                } catch (Throwable ignored) {
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 从 benefit 响应里解析奖励数量(累加所有奖励项的 amount/coin) */
    private static long parseBenefit(String body) {
        try {
            if (body == null || body.length() < 10) return 0;
            long total = 0;
            java.util.regex.Matcher m = Pattern.compile(
                    "\"(?:amount|coin|coinAmount|rewardAmount|value)\"\\s*:\\s*\"?(\\d+)").matcher(body);
            while (m.find()) {
                try {
                    total += Long.parseLong(m.group(1));
                } catch (Throwable ignored) {
                }
            }
            if (total <= 0) {
                java.util.regex.Matcher m2 = Pattern.compile(
                        "\"(?:rewardList|rewards|awardList)\"\\s*:\\s*\\[(.*?)\\]").matcher(body);
                if (m2.find()) {
                    java.util.regex.Matcher m3 = Pattern.compile(
                            "\"(?:amount|coin|point|num)\"\\s*:\\s*\"?(\\d+)").matcher(m2.group(1));
                    while (m3.find()) {
                        try {
                            total += Long.parseLong(m3.group(1));
                        } catch (Throwable ignored) {
                        }
                    }
                }
            }
            return total;
        } catch (Throwable t) {
            return 0;
        }
    }

    /** 解析日志文本 */
    private static void parse(String txt, List<Row> rows) {
        String app = "未知";
        Pattern pSign = Pattern.compile("\\[进度·签到\\].*今日\\+(\\d+)");
        Pattern pFrag = Pattern.compile("\\[进度·包裹碎片\\]\\s*\\S+\\s*\\+(\\d+)");
        Pattern pChange = Pattern.compile("\\[今日币变化\\]\\s*\\+(\\d+)");
        Pattern pTime = Pattern.compile("^(\\d{2}:\\d{2}:\\d{2})");
        Pattern pClaim = Pattern.compile("领取成功\\s*\\d+\\s*[:：]\\s*\\[(.*)\\]");
        for (String line : txt.split("\n")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            String tm = "";
            Matcher mt = pTime.matcher(l);
            if (mt.find()) tm = mt.group(1);
            // 归属软件: 闲鱼日志特征(钓鱼/擦亮/任务总数) vs 菜鸟(裹酱/碎片)
            String curApp = app;
            if (l.contains("裹酱") || l.contains("碎片") || l.contains("菜鸟")) curApp = "菜鸟";
            else if (l.contains("擦亮") || l.contains("钓鱼") || l.contains("任务总数")
                    || l.contains("签到") || l.contains("领取") || l.contains("今日币变化")
                    || l.contains("基准")) curApp = "闲鱼";
            Matcher m1 = pSign.matcher(l);
            if (m1.find()) {
                rows.add(new Row("每日签到", Long.parseLong(m1.group(1)), curApp, tm));
                continue;
            }
            Matcher m2 = pFrag.matcher(l);
            if (m2.find()) {
                rows.add(new Row("包裹碎片", Long.parseLong(m2.group(1)), curApp, tm));
                continue;
            }
            Matcher m3 = pChange.matcher(l);
            if (m3.find()) {
                rows.add(new Row("任务合计净增", Long.parseLong(m3.group(1)), curApp, tm));
                continue;
            }
            Matcher m4 = pClaim.matcher(l);
            if (m4.find()) {
                // 领取成功的任务逐条列出: 名字(deliveryId) -> 数量稍后用 benefit 接口补
                String[] items = m4.group(1).split("[,，]");
                for (String it : items) {
                    String nm = it.trim();
                    if (nm.isEmpty()) continue;
                    String id = "";
                    int lb = nm.indexOf('(');
                    int rb = nm.lastIndexOf(')');
                    if (lb > 0 && rb > lb) {
                        id = nm.substring(lb + 1, rb).trim();
                        nm = nm.substring(0, lb).trim();
                    }
                    rows.add(new Row(nm, -1, curApp, tm, id));
                }
            }
        }
    }

    /** 合计(只算已知的正数) */
    public static long total(List<Row> rows) {
        long t = 0;
        for (Row r : rows) {
            if (r.amount > 0) t += r.amount;
        }
        return t;
    }

    /** JSON(给 socket/UI 用) */
    public static String toJson(List<Row> rows) {
        try {
            JSONArray a = new JSONArray();
            for (Row r : rows) {
                JSONObject o = new JSONObject();
                o.put("source", r.source);
                o.put("amount", r.amount);
                o.put("app", r.app);
                o.put("time", r.time);
                a.put(o);
            }
            JSONObject o = new JSONObject();
            o.put("total", total(rows));
            o.put("rows", a);
            return o.toString();
        } catch (Throwable t) {
            return "{\"total\":0,\"rows\":[]}";
        }
    }

    /* ==================== UI: 新拟物表格 ==================== */

    /** 在容器里渲染表格(凹陷行 + 蓝色数值 + 软件标签) */
    public static void render(LinearLayout box, List<Row> rows) {
        try {
            if (box == null) return;
            box.removeAllViews();
            Context ctx = box.getContext();
            float dp = ctx.getResources().getDisplayMetrics().density;

            // 表头(凸起卡片)
            TextView head = new TextView(ctx);
            head.setText("💠 今日代币获取明细    合计 +" + total(rows));
            head.setTextColor(0xFF23201D);
            head.setTextSize(12.5f);
            head.setTypeface(android.graphics.Typeface.DEFAULT, android.graphics.Typeface.BOLD);
            head.setPadding((int) (14 * dp), (int) (12 * dp), (int) (14 * dp), (int) (12 * dp));
            head.setBackgroundResource(R.drawable.bg_neu_card);
            head.setElevation(2f * dp);
            box.addView(head, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (rows.isEmpty()) {
                TextView empty = new TextView(ctx);
                empty.setText("今日暂无代币记录（任务引擎还没跑）");
                empty.setTextColor(0xFF6E655E);
                empty.setTextSize(11.5f);
                empty.setPadding((int) (14 * dp), (int) (10 * dp), (int) (14 * dp), (int) (10 * dp));
                empty.setBackgroundResource(R.drawable.bg_neu_inset);
                box.addView(empty, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                return;
            }

            // 行: 凹陷底; 左 软件标签 + 来源; 右 数量(等宽数字, 钴蓝)
            for (Row r : rows) {
                LinearLayout line = new LinearLayout(ctx);
                line.setOrientation(LinearLayout.HORIZONTAL);
                line.setGravity(android.view.Gravity.CENTER_VERTICAL);
                line.setPadding((int) (10 * dp), (int) (8 * dp), (int) (12 * dp), (int) (8 * dp));
                line.setBackgroundResource(R.drawable.bg_neu_inset);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lp.topMargin = (int) (6 * dp);
                box.addView(line, lp);

                TextView appTag = new TextView(ctx);
                appTag.setText(r.app);
                appTag.setTextSize(10f);
                appTag.setTextColor(0xFFFFFFFF);
                appTag.setGravity(android.view.Gravity.CENTER);
                appTag.setBackgroundResource(r.app.equals("菜鸟")
                        ? R.drawable.bg_neu_indicator : R.drawable.bg_neu_indicator);
                appTag.setPadding((int) (8 * dp), (int) (3 * dp), (int) (8 * dp), (int) (3 * dp));
                line.addView(appTag);

                TextView src = new TextView(ctx);
                src.setText(r.source);
                src.setTextColor(0xFF23201D);
                src.setTextSize(11.5f);
                src.setSingleLine(false);
                src.setPadding((int) (10 * dp), 0, 0, 0);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                line.addView(src, slp);

                TextView val = new TextView(ctx);
                val.setText(r.amount < 0 ? "—" : "+" + r.amount);
                val.setTextColor(r.amount < 0 ? 0xFF9A9089 : 0xFF2F4BD0);
                val.setTextSize(13f);
                val.setTypeface(android.graphics.Typeface.MONOSPACE, android.graphics.Typeface.BOLD);
                val.setGravity(android.view.Gravity.END);
                line.addView(val);

                if (r.time != null && r.time.length() > 0) {
                    TextView tm = new TextView(ctx);
                    tm.setText(r.time);
                    tm.setTextColor(0xFF9A9089);
                    tm.setTextSize(9.5f);
                    tm.setTypeface(android.graphics.Typeface.MONOSPACE);
                    tm.setPadding((int) (8 * dp), 0, 0, 0);
                    line.addView(tm);
                }
            }
        } catch (Throwable ignored) {
        }
    }

    private static String read(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || f.length() < 8) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }
}
