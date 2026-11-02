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
                final String stats = (report != null && report.trim().length() > 5)
                        ? NeuTaskPanel.parseReport(report).toString()
                        : MainActivity.socketCmd("TASK_STATS");
                h.post(new Runnable() {
                    @Override public void run() {
                        try {
                            if (tvLog != null) tvLog.setText(txt);
                        } catch (Throwable ignored) { }
                        try {
                            if (box != null) RhTokenTable.render(box, rows);
                        } catch (Throwable ignored) { }
                        try {
                            if (statBox != null) NeuTaskPanel.render(statBox, stats);
                        } catch (Throwable ignored) { }
                    }
                });
            }
        }, "rh-log-page").start();
    }

    /** 读日志: 引擎当天日志(私有/公共/外部 cache) + 任务报告 */
    private String readLog() {
        StringBuilder sb = new StringBuilder();
        String day = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
                .format(new java.util.Date());
        String[] paths = {
                "/data/user/0/caiyu.app/files/rh_log_" + day + ".txt",
                "/storage/emulated/0/Download/rh_log_" + day + ".txt",
                "/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_log_" + day + ".txt",
                "/data/user/0/com.taobao.idlefish/cache/rh_tasks_result.txt",
                "/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_tasks_result.txt" };
        boolean any = false;
        for (String p : paths) {
            String t = readPlain(p);
            if (t == null || t.trim().length() < 3) continue;
            any = true;
            sb.append("──── ").append(p.substring(p.lastIndexOf('/') + 1)).append(" ────\n");
            sb.append(t.length() > 12000 ? t.substring(0, 12000) + "\n…(截断)" : t).append("\n\n");
        }
        // 引擎报告走 socket(引擎活着时最权威)
        try {
            String rep = MainActivity.socketCmd("REPORT");
            if (rep != null && rep.trim().length() > 3) {
                any = true;
                sb.append("──── 引擎实时报告(REPORT) ────\n");
                sb.append(rep.length() > 12000 ? rep.substring(0, 12000) + "\n…(截断)" : rep).append("\n");
            }
        } catch (Throwable ignored) { }
        if (!any) {
            sb.append("暂无日志。\n\n");
            sb.append("· 引擎未运行: 请先手动打开【闲鱼】或【菜鸟】\n");
            sb.append("· 任务引擎在闲鱼进程里跑, 打开后 1 分钟内应有动作日志\n");
            sb.append("· 菜鱼 App 读不到别的 App 私有目录, 由收割器(root)搬运到本目录\n");
        }
        return sb.toString();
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
