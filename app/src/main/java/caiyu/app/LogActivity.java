package caiyu.app;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.List;

/**
 * v1.3.9 独立日志页
 *
 * 为什么独立: 页内切页(setIndex)在部分机型上点击不响应/不切换(实测多次)，
 *   闪退则是 tvReport 为 null 导致 refreshLog NPE。这里做成独立 Activity,
 *   顶部按钮直接 startActivity, 不依赖任何页内动画与共享 View 状态。
 *
 * 内容: 当天动作日志(引擎当天日志 + 任务报告) + 今日代币数据表 + 已学接口
 */
public class LogActivity extends android.app.Activity {

    private TextView tvLog;
    private LinearLayout box;
    private LinearLayout statBox;
    private final Handler h = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle s) {
        super.onCreate(s);
        try {
            setContentView(R.layout.activity_log);
            tvLog = findViewById(R.id.logTv);
            box = findViewById(R.id.logTokenBox);
            statBox = findViewById(R.id.neuTaskStats);
            View rf = findViewById(R.id.logRefresh);
            if (rf != null) rf.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    android.widget.Toast.makeText(LogActivity.this, "正在刷新…", android.widget.Toast.LENGTH_SHORT).show();
                    reload();
                }
            });
            View back = findViewById(R.id.logBack);
            if (back != null) back.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { finish(); }
            });
        } catch (Throwable t) {
            android.util.Log.e("RhLog", "LogActivity onCreate fail", t);
            finish();
            return;
        }
        reload();
        h.postDelayed(new Runnable() {
            @Override public void run() { reload(); }
        }, 2000L);
    }

    @Override
    protected void onDestroy() {
        try { h.removeCallbacksAndMessages(null); } catch (Throwable ignored) { }
        super.onDestroy();
    }

    /** 读取并渲染 */
    private void reload() {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final String txt = readLog();
                final List<RhTokenTable.Row> rows = RhTokenTable.build(LogActivity.this);
                // v1.3.9 多次重试: 引擎报告可能尚未落盘(首次进入时通常还没跑完)
                String rep = null;
                for (int i = 0; i < 3; i++) {
                    try {
                        String r = MainActivity.socketCmd("REPORT");
                        if (r != null && r.trim().length() > 20) { rep = r; break; }
                    } catch (Throwable ignored) { }
                    try { Thread.sleep(1200L); } catch (InterruptedException ignored) { }
                }
                final String report = rep;
                String stats = (report != null && report.trim().length() > 5)
                        ? NeuTaskPanel.parseReport(report).toString()
                        : MainActivity.socketCmd("TASK_STATS");
                // v1.3.11 各商店代币统计(与商店页同源)
                try {
                    String cnt = MainActivity.socketCmd("SHOP_COUNTS");
                    org.json.JSONObject so = new org.json.JSONObject(stats == null ? "{}" : stats);
                    org.json.JSONObject co = new org.json.JSONObject(cnt == null ? "{}" : cnt);
                    so.put("counts", co);
                    stats = so.toString();
                } catch (Throwable ignored) { }
                final String statsF = stats;
                h.post(new Runnable() {
                    @Override public void run() {
                        try {
                            if (tvLog != null) tvLog.setText(txt);
                        } catch (Throwable ignored) { }
                        try {
                            if (box != null) RhTokenTable.render(box, rows);
                        } catch (Throwable ignored) { }
                        try {
                            if (statBox != null) NeuTaskPanel.render(statBox, statsF);
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }, "rh-log-page").start();
    }

    /** 读日志: 引擎当天日志(私有/公共/外部 cache) + 任务报告 */
    private String readLog() {
        // v1.3.11 全天合并日志: 闲鱼+菜鸟 -> 按时间排序 -> 时间后跟 [闲鱼]/[菜鸟] 来路
        String day = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        String day2 = new java.text.SimpleDateFormat("yyyy.MM.dd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        // (来源文件, 来路标签)
        String[][] fishSrc = {
                {"/data/user/0/caiyu.app/files/rh_all_log.txt", "闲鱼+菜鸟(已合并)"},
                {"/data/user/0/caiyu.app/files/rh_fish_run.log", "闲鱼"},
                {"/storage/emulated/0/Android/data/com.taobao.idlefish/files/zhushou_run_" + day2 + ".log", "闲鱼"},
                {"/data/user/0/caiyu.app/files/rh_log_" + day + ".txt", "闲鱼"},
                {"/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_tasks_result.txt", "闲鱼"} };
        String[][] cnSrc = {
                {"/data/user/0/caiyu.app/files/rh_cainiao_all.txt", "菜鸟"},
                {"/storage/emulated/0/Download/rh_cainiao_all.txt", "菜鸟"} };
        java.util.ArrayList<String[]> rows = new java.util.ArrayList<>();  // [排序键, 行]
        int fishLines = 0, cnLines = 0;
        // ① 全天日志: 引擎 socket 直传(最权威, 无权限问题)
        try {
            String dl = MainActivity.socketCmd("DAYLOG");
            if (dl != null && dl.trim().length() > 3) {
                fishLines += tagInto(rows, dl, "闲鱼");
            }
        } catch (Throwable ignored) { }
        // ② 文件来源兜底(收割器已搬进来的)
        for (String[] src : fishSrc) {
            String t = readPlain(src[0]);
            if (t == null || t.trim().length() < 3) continue;
            fishLines += tagInto(rows, t, src[1]);
            break;   // 只取第一个有效的闲鱼来源(优先级从高到低)
        }
        if (fishLines == 0) {
            // 兜底: 引擎 cache 的 rh_log
            String t = readPlain("/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_log_" + day + ".txt");
            if (t != null && t.trim().length() > 3) fishLines += tagInto(rows, t, "闲鱼");
        }
        for (String[] src : cnSrc) {
            String t = readPlain(src[0]);
            if (t == null || t.trim().length() < 3) continue;
            cnLines += tagInto(rows, t, src[1]);
            break;
        }
        // 引擎实时报告(闲鱼, 最新一轮)
        try {
            String rep = MainActivity.socketCmd("REPORT");
            if (rep != null && rep.trim().length() > 3) {
                fishLines += tagInto(rows, rep, "闲鱼");
            }
        } catch (Throwable ignored) { }
        // 按时间排序(HH[:mm[:ss]] 前缀; 无时间戳的行排在最前保持原序)
        java.util.Collections.sort(rows, new java.util.Comparator<String[]>() {
            @Override
            public int compare(String[] a, String[] b) {
                return a[0].compareTo(b[0]);
            }
        });
        StringBuilder sb = new StringBuilder();
        sb.append("【全天合并日志】闲鱼 ").append(fishLines).append(" 行 · 菜鸟 ")
                .append(cnLines).append(" 行 (时间升序)\n\n");
        // 正序输出, 超长保尾部
        StringBuilder body = new StringBuilder();
        int total = 0;
        for (String[] r : rows) {
            body.append(r[1]).append('\n');
            total++;
        }
        String bs = body.toString();
        if (bs.length() > 24000) bs = "…(前面已截断, 仅保最新)\n" + bs.substring(bs.length() - 24000);
        sb.append(bs);
        if (total == 0) {
            sb.append("暂无日志。\n\n");
            sb.append("· 引擎未运行: 请先手动打开【闲鱼】或【菜鸟】\n");
            sb.append("· 全天日志由收割器合并到 rh_all_log.txt(打开闲鱼后 1 分钟内生成)\n");
        }
        return sb.toString();
    }

    /** 给一段日志的每行打上 [来路] 标签(紧跟时间戳后), 返回行数; 排序键=HH:mm:ss */
    private int tagInto(java.util.ArrayList<String[]> rows, String text, String tag) {
        int n = 0;
        for (String raw : (text == null ? "" : text).split("\n", -1)) {
            String line = raw.replace("\r", "");
            if (line.trim().length() == 0) continue;
            String key = "";
            String out;
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("^(\\d{1,2}:\\d{2}(:\\d{2})?(\\.\\d{1,3})?)\\s*(.*)$").matcher(line);
            if (m.find()) {
                key = m.group(1);
                String rest = m.group(4);
                // 已带 [xx] 标签的不重复加
                if (rest.startsWith("[闲鱼]") || rest.startsWith("[菜鸟]")) out = key + ' ' + rest;
                else out = key + " [" + tag + "] " + rest;
            } else {
                out = "        [" + tag + "] " + line;
            }
            // v1.3.11 显示过滤: 原始 mtop 报文/配对等调试行折叠, 只留有效事件
            boolean noise = line.contains("[mtop-req]") || line.contains("[pair]")
                    || line.contains("elapsed=") || line.contains("[learn]")
                    || line.contains("all fields:") || line.contains("buildClone");
            boolean keep = !noise || line.contains("FAIL") || line.contains("错误")
                    || line.contains("异常");
            if (!keep) continue;
            rows.add(new String[]{key.length() == 0 ? "00:00:00" : (key + "  ".substring(0, 2 - Math.min(2, key.length()))), out});
            n++;
            if (n > 4000) break;   // 单来源上限, 防卡顿
        }
        return n;
    }

    private static String readPlain(String path) {
        try {
            File f = new File(path);
            if (!f.exists() || f.length() < 3) return null;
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
