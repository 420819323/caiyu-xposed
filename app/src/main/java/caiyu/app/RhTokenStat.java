package caiyu.app;

import android.content.Context;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v1.3.7 每日代币统计
 *
 * 目标: 让"今天到底赚了多少代币/积分"一眼可见, 而不是散落在各报告里。
 * 数据来源: 闲鱼任务报告(rh_tasks_result.txt) + 菜鸟任务报告(rh_native_task.txt / rh_cainiao_*.txt)
 * 输出: 按来源分组 + 合计 + 明细行(带时间)
 */
public final class RhTokenStat {

    private RhTokenStat() { }

    private static final Pattern NUM = Pattern.compile("(\\d+(?:\\.\\d+)?)");
    /** 严格: 数字后面必须跟代币单位, 或字段名带值(如 "showCredit":115) */
    private static final Pattern UNIT_NUM = Pattern.compile(
            "(\\d+(?:\\.\\d+)?)\\s*(?:枚|个)?\\s*(?:闲鱼币|币|积分|代币|碎片|coin|point|credit)", Pattern.CASE_INSENSITIVE);
    private static final Pattern FIELD_NUM = Pattern.compile(
            "\"(showCredit|creditValue|coinAmount|pointAmount|amount|receive)\"\\s*:\\s*\"?(\\d+(?:\\.\\d+)?)");

    /** 从一段报告文本里抽取所有"数字+单位"配对 */
    private static void harvest(String text, String src, Map<String, Double> total,
                                List<String> detail) {
        if (text == null) return;
        for (String line : text.split("\n")) {
            String l = line.trim();
            if (l.isEmpty()) continue;
            // 只看带"币/积分/代币/coin/credit/碎片"的行
            boolean coin = l.contains("收币") || l.contains("积分") || l.contains("代币")
                    || l.contains("碎片") || l.contains("coin") || l.contains("credit")
                    || l.contains("creditValue") || l.contains("showCredit");
            if (!coin) continue;
            double v = 0;
            Matcher fm = FIELD_NUM.matcher(l);
            if (fm.find()) {
                try {
                    v = Double.parseDouble(fm.group(2));
                } catch (Throwable t) {
                    v = 0;
                }
            }
            if (v <= 0) {
                Matcher um = UNIT_NUM.matcher(l);
                if (um.find()) {
                    try {
                        v = Double.parseDouble(um.group(1));
                    } catch (Throwable t) {
                        v = 0;
                    }
                }
            }
            if (v > 0) {
                total.put(src, total.getOrDefault(src, 0d) + v);
                detail.add(src + "  +" + trimNum(v) + "  |  " + l);
            }
        }
    }

    private static String trimNum(double v) {
        if (v == Math.floor(v) && !Double.isInfinite(v)) return String.valueOf((long) v);
        return String.valueOf(v);
    }

    /** 汇总统计(引擎进程里调用) */
    public static String build(Context ctx) {
        Map<String, Double> total = new LinkedHashMap<>();
        List<String> detail = new ArrayList<>();
        StringBuilder sb = new StringBuilder();
        sb.append("💰 每日代币/积分统计  ").append(today()).append("\n");

        // 闲鱼
        String idle = read(ctx, "rh_tasks_result.txt");
        if (idle != null) {
            harvest(idle, "闲鱼", total, detail);
            double base = pick(idle, "idleCoinAmount");
            if (base > 0) {
                sb.append("  闲鱼币余额: ").append(trimNum(base)).append('\n');
                total.put("闲鱼币余额", base);
            }
        }
        // 菜鸟
        String cn = read(ctx, "rh_native_task.txt");
        if (cn != null) {
            harvest(cn, "菜鸟", total, detail);
            double credit = pick(cn, "裹酱积分");
            if (credit > 0) {
                sb.append("  裹酱积分余额: ").append(trimNum(credit)).append('\n');
                total.put("裹酱积分余额", credit);
            }
        }
        for (String n : new String[]{"rh_cainiao_find.txt", "rh_cainiao_task.txt"}) {
            String t2 = read(ctx, n);
            if (t2 != null) harvest(t2, "菜鸟-" + n.replace("rh_cainiao_", "").replace(".txt", ""),
                    total, detail);
        }

        // v1.3.8 优先读报告里的"今日币变化"(余额差值口径, 最可靠)
        try {
            if (idle != null) {
                Matcher dm = Pattern.compile("今日币变化\\s*\\+?(-?\\d+)").matcher(idle);
                if (dm.find()) {
                    double d = Double.parseDouble(dm.group(1));
                    total.put("闲鱼今日币变化", d);
                    detail.add("闲鱼今日币变化  " + (d >= 0 ? "+" : "") + trimNum(d) + "  (余额差值口径)");
                }
            }
        } catch (Throwable ignored) {
        }
        sb.append("\n  —— 获得明细 ——\n");
        int i = 0;
        for (String d : detail) {
            if (i++ > 40) {
                sb.append("  ...(更多)\n");
                break;
            }
            sb.append("  ").append(d).append('\n');
        }
        sb.append("\n  —— 合计 ——\n");
        double sum = 0;
        for (Map.Entry<String, Double> e : total.entrySet()) {
            sb.append("  ").append(e.getKey()).append(": +").append(trimNum(e.getValue())).append('\n');
            if (!e.getKey().contains("余额")) sum += e.getValue();
        }
        sb.append("  本次统计获得合计: +").append(trimNum(sum)).append('\n');
        return sb.toString();
    }

    /** 从报告里取"标签 数字"(如 裹酱积分 3529) */
    private static double pick(String text, String label) {
        try {
            int i = text.indexOf(label);
            if (i < 0) return 0;
            Matcher m = NUM.matcher(text.substring(i + label.length(),
                    Math.min(text.length(), i + label.length() + 20)));
            return m.find() ? Double.parseDouble(m.group(1)) : 0;
        } catch (Throwable t) {
            return 0;
        }
    }

    private static String read(Context ctx, String name) {
        try {
            if (ctx == null) return null;
            File f = new File(ctx.getExternalCacheDir(), name);
            if (!f.exists() || f.length() < 4) return null;
            byte[] b = new byte[(int) f.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(f);
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n, "UTF-8") : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String today() {
        try {
            return new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm").format(new java.util.Date());
        } catch (Throwable t) {
            return "";
        }
    }
}
