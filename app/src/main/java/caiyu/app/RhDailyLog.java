package caiyu.app;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * v1.3.8 当天动作日志（追加式，按天归档）
 *
 * 现状问题：各报告文件（rh_tasks_result.txt / rh_native_task.txt / rh_exch_report.txt …）
 * 都是"覆盖写"，所以 UI 里只看到最后一次动作，前面所有步骤都没了。
 * 修法：每次产生报告/日志，都**追加**到 rh_log_<yyyyMMdd>.txt，
 *      UI 日志页优先读当天这个文件 → 一天所有动作按时间顺序都在。
 */
public final class RhDailyLog {

    private RhDailyLog() { }

    public static String dayKey() {
        try {
            return new SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(new Date());
        } catch (Throwable t) {
            return "00000000";
        }
    }

    /** 当天日志文件(引擎进程 cache 里, 各 App 自己的目录互不冲突) */
    public static File file(Context ctx) {
        try {
            if (ctx == null) return null;
            File d = ctx.getExternalCacheDir();
            if (d == null) d = ctx.getFilesDir();
            if (d == null) return null;
            return new File(d, "rh_log_" + dayKey() + ".txt");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 追加一段日志(自动加时间戳与来源标签) */
    public static void append(Context ctx, String tag, String text) {
        try {
            if (text == null || text.trim().isEmpty()) return;
            File f = file(ctx);
            if (f == null) return;
            String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.CHINA).format(new Date());
            FileWriter w = new FileWriter(f, true);
            w.write("[" + ts + "][" + (tag == null ? "" : tag) + "] ");
            w.write(text.endsWith("\n") ? text : text + "\n");
            w.close();
        } catch (Throwable ignored) {
        }
    }

    /** 读当天全部日志(给 UI 用) */
    public static String read(Context ctx) {
        try {
            File f = file(ctx);
            if (f == null || !f.exists() || f.length() < 4) return null;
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
