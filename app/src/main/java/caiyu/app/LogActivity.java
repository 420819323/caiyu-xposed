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
    /** LOG_CATEGORIES: 七个分类(森林/其他/调试/记录/庄园/运行/错误) */
    private static final String[] CATS = {"森林", "其他", "调试", "记录", "庄园", "运行", "错误"};
    private static final int[] CAT_IDS = {0, 1, 2, 3, 4, 5, 6};
    private final java.util.HashMap<Integer, TextView> catViews = new java.util.HashMap<>();
    private int curCat = 3;   // 默认"记录"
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
            // 绑定七个分类
            int[] ids = {R.id.logCatForest, R.id.logCatOther, R.id.logCatDebug,
                    R.id.logCatRecord, R.id.logCatFarm, R.id.logCatRun, R.id.logCatErr};
            for (int i = 0; i < ids.length; i++) {
                final int idx = i;
                try {
                    TextView tv = findViewById(ids[i]);
                    if (tv == null) continue;
                    catViews.put(i, tv);
                    tv.setOnClickListener(new View.OnClickListener() {
                        @Override public void onClick(View v) { curCat = idx; reload(); }
                    });
                } catch (Throwable ignored) { }
            }
            // 统计卡与代币表不再显示(任务获取数据改为随任务条目实时显示)
            try { if (statBox != null) statBox.setVisibility(View.GONE); } catch (Throwable ignored) { }
            try {
                View tk = findViewById(R.id.logTokenTitle);
                if (tk != null) tk.setVisibility(View.GONE);
                if (box != null) box.setVisibility(View.GONE);
            } catch (Throwable ignored) { }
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


    /** LOG_TWO_TABS: 抓包分类内容(引擎 CAP_LOG) */
    private String readCap() {
        StringBuilder sb = new StringBuilder();
        try {
            String cap = MainActivity.socketCmd("CAP_LOG");
            if (cap != null && cap.trim().length() > 3) {
                for (String raw : cap.split("\n", -1)) {
                    String l = raw.replace("\r", "").trim();
                    if (l.length() == 0) continue;
                    // 抓包页保留报文/接口/参数, 这是抓包分类的用途
                    sb.append(l).append('\n');
                }
            }
        } catch (Throwable ignored) { }
        if (sb.length() == 0) {
            sb.append("暂无抓包记录。\n\n");
            sb.append("· 抓包内容来自引擎 CAP_LOG(需要闲鱼/菜鸟进程在运行)\n");
        }
        return sb.toString();
    }


    /** LOG_CATEGORIES: 判断一行属于哪个分类(0森林 1其他 2调试 3记录 4庄园 5运行 6错误) */
    private static int categoryOf(String line) {
        if (line == null) return 1;
        String l = line.trim();
        if (l.length() == 0) return 1;
        // 错误优先
        if (l.contains("FAIL") || l.contains("失败") || l.contains("异常") || l.contains("错误")
                || l.contains("无响应") || l.contains("✗") || l.contains("未完成")
                || l.contains("超时") || l.contains("timeout")) return 6;
        // 调试
        if (l.contains("[mtop-req]") || l.contains("[pair]") || l.contains("[learn]")
                || l.contains("[direct") || l.contains("[hijack") || l.contains("[pending")
                || l.contains("[resp-") || l.contains("[setter-") || l.contains("[token]")
                || l.contains("[oliver-step]") || l.contains("[shared]")
                || l.contains("elapsed=") || l.contains("[debug]")) return 2;
        // 森林(鱼塘/神奇鱼塘/饲料/能量)
        if (l.contains("鱼塘") || l.contains("神奇森林") || l.contains("蚂蚁森林")
                || l.contains("饲料") || l.contains("收集能量") || l.contains("鱼")
                || l.contains("森林") || l.contains("能量")) return 0;
        // 庄园
        if (l.contains("庄园")) return 4;
        // 记录(任务领取/签到/擦亮/浏览/上报)
        if (l.contains("领取") || l.contains("签到") || l.contains("擦亮") || l.contains("浏览")
                || l.contains("上报") || l.contains("任务") || l.contains("记录")
                || l.contains("奖励") || l.contains("经验") || l.contains("代币")
                || l.contains("积分")) return 3;
        // 运行
        if (l.contains("[report-server]") || l.contains("引擎") || l.contains("自动跑")
                || l.contains("调度") || l.contains("启动") || l.contains("运行")
                || l.contains("完成 ") || l.contains("小计")) return 5;
        return 1;   // 其他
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
        // 单一合并日志 + 任务汇总(完成/失败/代币)
        int okN = 0, failN = 0;
        for (String[] r : rows) {
            String l = r[1];
            if (l.contains("FAIL") || l.contains("失败") || l.contains("✗")
                    || l.contains("异常") || l.contains("未完成")) {
                failN++;
            } else {
                okN++;
            }
        }
        String tokenSum = "";
        try {
            String tk = MainActivity.socketCmd("TOKEN_STAT");
            if (tk != null && tk.trim().length() > 2) tokenSum = summarizeTokens(tk);
        } catch (Throwable ignored) { }
        sb.append("【").append(CATS[curCat]).append("·闲鱼+菜鸟合并】完成 ").append(okN)
                .append(" · 失败 ").append(failN).append(" · 共 ").append(rows.size())
                .append(" 条(时间升序)\n");
        if (tokenSum.length() > 0) {
            sb.append("【代币汇总】").append(tokenSum.replace("\n", " · ")).append('\n');
        }
        sb.append('\n');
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



    /** TOKEN_SUMMARY: 把引擎的代币统计表解析成"各功能代币数量"一行(去掉表头/分隔线) */
    private static String summarizeTokens(String raw) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String raw2 : raw.split("\n", -1)) {
                String l = raw2.trim();
                if (l.length() == 0) continue;
                if (l.startsWith("每日代币") || l.startsWith("===") || l.startsWith("---")) continue;
                if (l.startsWith("获得明细") || l.contains("本次统计获得合计")) continue;
                if (sb.length() > 0) sb.append(" · ");
                sb.append(l);
            }
            return sb.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /** TASK_ONLY_FILTER: 判断一行是否属于"任务执行结果" */
    private static boolean isTaskLine(String line) {
        if (line == null) return false;
        String l = line.trim();
        if (l.length() == 0) return false;
        // 明确剔除: 调试报文/内部流程/提醒/环境信息
        String[] drop = {"[mtop-req]", "[pair]", "[learn]", "[direct]", "[hijack]",
                "[pending", "[resp-diag]", "[setter-resp]", "[task-resp]", "[token]",
                "[report-server]", "[oliver-step]", "[shared]", "[resp-keep]", "[direct-skip]",
                "[direct-resp]", "[pending-set]", "[pending-match]", "[oliver-run]",
                "elapsed=", "all fields:", "buildClone", "[rh-env]", "环境:", "[环境",
                "[oliver-exp] scheduled", "[oliver] auto-run", "[oliver-step]",
                "[pond] ", "[captured-fallback]"};
        for (String d : drop) {
            if (l.contains(d)) return false;
        }
        // 保留: 任务执行与结果关键词
        String[] keep = {"[领取]", "[签到]", "[擦亮]", "[玩一玩", "[任务]", "[会员]", "[鱼塘]",
                "[赚饲料]", "[收能量]", "[大转盘]", "[天猫", "[步骤", "[小计]", "[结果]",
                "[结论]", "[余额]", "[商城]", "[进度]", "[复核]", "[今日币变化]",
                "[领取成功", "[领取失败", "SUCCESS", "FAIL", "成功", "失败",
                "完成", "经验", "代币", "闲鱼币", "积分", "饲料", "能量", "碎片", "勋章"};
        for (String k : keep) {
            if (l.contains(k)) return true;
        }
        return false;
    }

    /** TASK_ONLY_FILTER: 统计任务成功/失败条数(供汇总面板) */
    private static int countTask(String text, String[] kwFail) {
        int n = 0;
        if (text == null) return 0;
        for (String raw : text.split("\n", -1)) {
            String l = raw.trim();
            if (l.length() == 0 || !isTaskLine(l)) continue;
            boolean fail = false;
            for (String f : kwFail) {
                if (l.contains(f)) { fail = true; break; }
            }
            if (!fail) n++;
        }
        return n;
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
            // LOG_CATEGORIES: 只显示当前分类的行
            if (categoryOf(line) != curCat) continue;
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
