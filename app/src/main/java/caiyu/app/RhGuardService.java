package caiyu.app;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.IBinder;
import android.os.PowerManager;

/**
 * v1.2.1 后台守护服务（模块自身进程前台服务）：
 * - 每 guardIntervalMin 分钟 PING 一次闲鱼报告服务（127.0.0.1:27715）
 * - 失活 → su 静默拉起闲鱼（am start 拉起后立即回 HOME，闲鱼转入后台）
 * - 引擎随闲鱼进程启动自动加载（autoRunDaily + RhExchange.startScheduler）
 * - 开关 guard 同时控制闲鱼进程内 WakeLock 心跳（FishTaskAuto.startKeepAlive）
 * 免 root 无法拉活其他应用；本服务自身由前台通知 + AlarmManager 重启兜底。
 */
public class RhGuardService extends Service {

    private static final String CHANNEL = "reward_hook";
    private static final int NOTI_ID = 1003;
    private static final String FISH_PKG = "com.taobao.idlefish";
    private static volatile boolean running = false;
    /** 同一场抢购只蹲一次(避免每轮重复拉起) */
    private volatile long lastWarmKey = 0L;
    private static Thread loop;
    private static PowerManager.WakeLock wl;

    public static void setGuard(Context ctx, boolean on) {
        Intent i = new Intent(ctx, RhGuardService.class);
        try {
            if (on) {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
                else ctx.startService(i);
            } else {
                ctx.stopService(i);
            }
        } catch (Throwable ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            Notification n = RhExchange.notifyChannel(this, "后台守护运行中",
                    "引擎自动拉活闲鱼，可隐藏此通知", NOTI_ID);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NOTI_ID, n,
                        android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
            } else {
                startForeground(NOTI_ID, n);
            }
        } catch (Throwable t) {
            try { startForeground(NOTI_ID, RhExchange.notifyChannel(this, "后台守护", "运行中", NOTI_ID)); }
            catch (Throwable ignored) { }
        }
        startLoop();
        armAlarm();
        // v1.3.8 启动即检查一次任务气泡(不用等一个守护间隔)
        try {
            new Thread(new Runnable() {
                @Override public void run() {
                    try { Thread.sleep(8000L); notifyTokenBubble(); } catch (Throwable ignored) { }
                }
            }, "rh-bubble-start").start();
        } catch (Throwable ignored) { }
        return START_STICKY;
    }



    /* ==================== v1.3.8 任务气泡(通知栏) ==================== */

    private static long lastTokenNotifyAt = 0L;

    /**
     * 任务气泡: 读【当天日志】里的"[今日币变化]"(或领取成功条数),
     * 有新增收益就弹通知(带数量), 点击通知直接进菜鱼看明细。
     */
    /** v1.3.8 抢购自检: 广播给闲鱼进程, 让它检查今天是否已触发(错过也能补抢) */
    private void broadcastGrabSelfCheck() {
        try {
            android.content.Intent i = new android.content.Intent("caiyu.MTOP_CALL");
            i.setPackage("com.taobao.idlefish");
            i.putExtra("api", "__GRAB_CHECK__");
            getApplicationContext().sendBroadcast(i);
        } catch (Throwable ignored) {
        }
    }

    private void notifyTokenBubble() {
        try {
            String day = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(new java.util.Date());
            // v1.3.8 优先读【菜鱼自己目录】(收割器搬来的) —— Android 11+ 读不了别的 App 的 Android/data
            String[] paths = {
                    "/storage/emulated/0/Download/rh_log_" + day + ".txt",
                    "/data/user/0/caiyu.app/files/rh_log_" + day + ".txt",
                    "/storage/emulated/0/Android/data/com.taobao.idlefish/cache/rh_log_" + day + ".txt",
                    "/storage/emulated/0/Android/data/com.cainiao.wireless/cache/rh_log_" + day + ".txt" };
            double delta = 0;
            int claims = 0;
            for (String path : paths) {
                String txt = readFileSafe(path);
                if (txt == null || txt.length() < 10) continue;
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("今日币变化\\s*\\+?(-?\\d+)").matcher(txt);
                if (m.find()) {
                    try {
                        double v = Double.parseDouble(m.group(1));
                        if (v > delta) delta = v;
                    } catch (Throwable ignored) {
                    }
                }
                java.util.regex.Matcher c = java.util.regex.Pattern.compile("领取成功\\s*(\\d+)").matcher(txt);
                if (c.find()) {
                    try {
                        claims += Integer.parseInt(c.group(1));
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (delta <= 0 && claims <= 0) return;
            long now = System.currentTimeMillis();
            if (now - lastTokenNotifyAt < 30 * 60_000L) return;   // 30 分钟内不重复弹
            lastTokenNotifyAt = now;
            String text = (delta > 0 ? ("今日获得 +" + ((long) delta) + " 代币") : "")
                    + (claims > 0 ? ("  已领 " + claims + " 项任务") : "");
            postBubbleNotification(text);
        } catch (Throwable ignored) {
        }
    }

    /** 发任务气泡通知(点击进菜鱼) */
    private void postBubbleNotification(String text) {
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    getSystemService(android.content.Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            android.content.Intent i = new android.content.Intent(this, MainActivity.class);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    this, 8801, i, android.app.PendingIntent.FLAG_UPDATE_CURRENT
                            | (android.os.Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0));
            // v1.3.8 通知渠道必须先创建(Android 8+ 强���)
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                try {
                    android.app.NotificationChannel ch = new android.app.NotificationChannel(
                            "rh_bubble", "任务气泡", android.app.NotificationManager.IMPORTANCE_DEFAULT);
                    ch.setDescription("任务完成后的代币收益提醒");
                    nm.createNotificationChannel(ch);
                } catch (Throwable ignored) {
                }
            }
            android.app.Notification.Builder b;
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                b = new android.app.Notification.Builder(this, "rh_bubble");
            } else {
                b = new android.app.Notification.Builder(this);
            }
            b.setContentTitle("🎈 任务气泡 · 今日代币")
             .setContentText(text)
             .setSmallIcon(android.R.drawable.ic_dialog_info)
             .setAutoCancel(true)
             .setContentIntent(pi);
            nm.notify(8801, b.build());
            updateNoti("任务气泡: " + text);
            android.util.Log.i("RhBubble", "notify: " + text);
        } catch (Throwable t) {
            android.util.Log.w("RhBubble", "notify fail: " + t);
        }
    }

    private static String readFileSafe(String path) {
        try {
            java.io.File f = new java.io.File(path);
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

    /* ==================== v1.3.7 风控自愈 ==================== */

    private long lastHealAt = 0L;
    private int healCount = 0;
    private static final long HEAL_COOLDOWN = 10 * 60_000L;

    /**
     * 风控自愈：闲鱼进程活着但连续无原生 mtop 请求 → 判定被风控("访问被拒绝")
     * → 依次重启进程 / 切换网络 → 再重启。最多连续 3 次, 冷却 10 分钟。
     */
    private void healRiskBlock() {
        try {
            if (!pingFish()) return;                 // 进程都没, 交给保活逻辑
            long now = System.currentTimeMillis();
            long last = lastMtopReqAt;
            if (last <= 0) return;                    // 还没有请求样本, 不判定
            long idle = now - last;
            if (idle < 8 * 60_000L) { healCount = 0; return; }   // 8 分钟内有请求 -> 正常
            if (now - lastHealAt < HEAL_COOLDOWN) return;         // 冷却中
            if (healCount >= 3) return;                            // 不超过 3 次
            lastHealAt = now;
            healCount++;
            updateNoti("检测到闲鱼无原生请求(疑似风控)，自愈中(" + healCount + "/3)");
            // ① 重启闲鱼
            try {
                android.content.Intent i = new android.content.Intent();
                i.setClassName("com.taobao.idlefish",
                        "com.taobao.idlefish.appbase.HomeActivity");
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                getApplicationContext().startActivity(i);
            } catch (Throwable ignored) {
            }
            try { Thread.sleep(8000); } catch (InterruptedException ignored) { return; }
            // ② 切换一次网络(流量/无线交替), 再重启一次
            try {
                boolean useData = (healCount % 2 == 1);
                if (useData) {
                    exec("svc wifi disable");
                    exec("svc data enable");
                } else {
                    exec("svc data disable");
                    exec("svc wifi enable");
                }
            } catch (Throwable ignored) {
            }
            try { Thread.sleep(6000); } catch (InterruptedException ignored) { return; }
            try {
                android.content.Intent i = new android.content.Intent();
                i.setClassName("com.taobao.idlefish",
                        "com.taobao.idlefish.appbase.HomeActivity");
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                getApplicationContext().startActivity(i);
            } catch (Throwable ignored) {
            }
        } catch (Throwable ignored) {
        }
    }

    /** 最近一次原生 mtop 请求时间(由 FishMtopHook 更新) */
    private static volatile long lastMtopReqAt = 0L;

    public static void noteMtopRequest() {
        lastMtopReqAt = System.currentTimeMillis();
    }

    /** 执行 shell 命令(root) */
    private void exec(String cmd) {
        try {
            Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
            p.waitFor();
        } catch (Throwable ignored) {
        }
    }

    private synchronized void startLoop() {
        if (running) return;
        running = true;
        loop = new Thread(() -> {
            int fail = 0;
            while (running) {
                try {
                    ConfigManager cfg = ConfigManager.load();
                    long interval = cfg == null ? 5 : Math.max(3, cfg.guardIntervalMin);
                    if (cfg != null && !cfg.guard) {
                        // 开关关闭：停止守护
                        running = false;
                        RhGuardService.this.stopSelf();
                        return;
                    }
                    Thread.sleep(interval * 60_000L);
                    // v1.3.5 每轮同时保活菜鸟引擎（进程内直调任务+商城货架）
                    try { wakeCainiao(); } catch (Throwable ignored) { }
                    // 到点抢购预热: 提前 90 秒拉起引擎所在进程(不依赖 App 在前台)
                    try { wakeForSchedule(); } catch (Throwable ignored) { }
                    // 上下文保温: 进程在但上下文冷 → 每轮补一次预热
                    try { warmIfCold(); } catch (Throwable ignored) { }
                    // v1.3.7 风控自愈: 进程活着但长时间无原生请求 → 判定被限流, 自动重启/换网
                    try { healRiskBlock(); } catch (Throwable ignored) { }
                    // v1.3.8 抢购自检 + 任务气泡通知
                    try { broadcastGrabSelfCheck(); } catch (Throwable ignored) { }
                    try { notifyTokenBubble(); } catch (Throwable ignored) { }
                    boolean alive = pingFish();
                    if (alive) {
                        fail = 0;
                        updateNoti("闲鱼+菜鸟在线 · 引擎自动运行中");
                        continue;
                    }
                    fail++;
                    updateNoti("闲鱼失活，正在拉起…(" + fail + ")");
                    if (fail >= 2 && wakeFish()) {
                        fail = 0;
                        updateNoti("已后台拉起闲鱼 · 引擎将自动开始");
                    }
                } catch (InterruptedException e) {
                    return;
                } catch (Throwable t) {
                    try { Thread.sleep(60_000L); } catch (InterruptedException ignored) { return; }
                }
            }
        }, "rh-guard");
        loop.setDaemon(false);
        loop.start();
    }

    /** 上下文保温：给闲鱼/菜鸟各发一次预热广播（幂等、代价小） */
    private void warmIfCold() {
        try {
            execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.taobao.idlefish");
            execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.cainiao.wireless");
        } catch (Throwable ignored) {
        }
    }

    /** v1.3.5 拉起菜鸟引擎进程 */
    private boolean wakeCainiao() {
        try {
            if (hasSu()) {
                execSu("monkey -p com.cainiao.wireless -c android.intent.category.LAUNCHER 1");
                backHome();
            } else {
                android.content.pm.PackageManager pm = getPackageManager();
                if (pm == null) return false;
                Intent i = pm.getLaunchIntentForPackage("com.cainiao.wireless");
                if (i == null) return false;
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            }
            de.robv.android.xposed.XposedBridge.log("[RewardHook] [guard] cainiao woken");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 到点抢购预热：读取配置里的抢购时刻(到点前 90 秒内)，
     * 主动拉起目标 App —— 引擎随进程启动即可执行到点抢购(不再依赖 App 恰在前台)。
     */
    private void wakeForSchedule() {
        try {
            ConfigManager cfg = ConfigManager.load();
            if (cfg == null) return;
            long now = System.currentTimeMillis();
            String[] times = new String[]{cfg.rushTime, cfg.medalTime, cfg.parcelTime,
                    cfg.beanTime, cfg.oneCentTime};
            for (String hhmm : times) {
                if (hhmm == null || hhmm.trim().isEmpty()) continue;
                long at = todayAt(hhmm.trim());
                if (at <= 0) continue;
                long delta = at - now;
                // v1.3.7 提前 10 分钟蹲点(拉起+预热, 应用回后台, 引擎留在后台常驻)
                if (delta > 0 && delta <= 600_000L) {
                    long key = at / 60000L;
                    if (key == lastWarmKey) return;     // 同一场只蹲一次
                    lastWarmKey = key;
                    // 三段式：拉起进程 → 预热(把 mtopsdk 上下文热起来) → 到点执行
                    wakeFish();
                    wakeCainiao();
                    try { execSu("input keyevent KEYCODE_HOME"); } catch (Throwable ignored) { }
                    // 预热：给两个进程各发一次 __WARM_UP__（定向广播，进程在后台也能收到）
                    try { execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.taobao.idlefish"); } catch (Throwable ignored) { }
                    try { execSu("am broadcast -a caiyu.MTOP_CALL --es api __WARM_UP__ -p com.cainiao.wireless"); } catch (Throwable ignored) { }
                    updateNoti("抢购蹲点 · 已拉起并预热 " + hhmm + "（应用在后台，引擎常驻）");
                    return;
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /** 今天的 HH:mm 毫秒时间戳(北京时区), 非法返回 0 */
    private long todayAt(String hhmm) {
        try {
            String[] p = hhmm.split(":");
            if (p.length < 2) return 0;
            int h = Integer.parseInt(p[0].trim());
            int m = Integer.parseInt(p[1].trim());
            java.util.Calendar c = java.util.Calendar.getInstance(
                    java.util.TimeZone.getTimeZone("Asia/Shanghai"));
            c.set(java.util.Calendar.HOUR_OF_DAY, h);
            c.set(java.util.Calendar.MINUTE, m);
            c.set(java.util.Calendar.SECOND, 0);
            c.set(java.util.Calendar.MILLISECOND, 0);
            return c.getTimeInMillis();
        } catch (Throwable t) {
            return 0;
        }
    }

    /** PING 报告服务（闲鱼活着即通） */
    private boolean pingFish() {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", 27715), 4000);
            s.setSoTimeout(2000);
            s.getOutputStream().write("PING\n".getBytes("UTF-8"));
            s.getOutputStream().flush();
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (s != null) s.close(); } catch (Throwable ignored) { }
        }
    }

    /** 失活自动拉起闲鱼（后台保活，不弹前台）。root：su monkey 拉起 → 立即 HOME 回桌面，闲鱼留后台 */
    private boolean wakeFish() {
        if (!hasSu()) {
            updateNoti("闲鱼失活 · 无 root 请手动打开闲鱼");
            return false;
        }
        try {
            execSu("monkey -p " + FISH_PKG + " -c android.intent.category.LAUNCHER 1");
            backHome();
            updateNoti("已后台拉起闲鱼 · 引擎将随进程开始");
            return true;
        } catch (Throwable t) {
            try {
                execSu("am start -n " + FISH_PKG + "/com.taobao.idlefish.MainActivity");
                backHome();
                updateNoti("已后台拉起闲鱼 · 引擎将随进程开始");
                return true;
            } catch (Throwable ignored) {
                updateNoti("闲鱼失活 · 自动拉起失败，请手动打开");
                return false;
            }
        }
    }

    /** 拉起后立即回桌面：引擎进程继续跑，界面不弹到前台（10-21 用户要求后台保活） */
    private void backHome() {
        try {
            Thread.sleep(1200); // 等 idlefish 完成冷启动到首个 Activity
            execSu("input keyevent KEYCODE_HOME");
        } catch (Throwable ignored) {
        }
    }

    private boolean hasSu() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            return p.waitFor(8, java.util.concurrent.TimeUnit.SECONDS)
                    && p.getInputStream().available() >= 0;
        } catch (Throwable t) {
            return false;
        } finally {
            try { if (p != null) p.destroy(); } catch (Throwable ignored) { }
        }
    }

    private static void execSu(String cmd) throws Throwable {
        Process p = Runtime.getRuntime().exec(new String[]{"su", "-c", cmd});
        p.waitFor(12, java.util.concurrent.TimeUnit.SECONDS);
        try { p.destroy(); } catch (Throwable ignored) { }
    }

    private void updateNoti(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            nm.notify(NOTI_ID, RhExchange.notifyChannel(this, text, "后台守护 · 引擎自动拉活", NOTI_ID));
        } catch (Throwable ignored) {
        }
    }

    /** AlarmManager 兜底：15 分钟后若进程被杀，alarm 重新拉起本服务 */
    private void armAlarm() {
        try {
            long at = System.currentTimeMillis() + 15 * 60_000L;
            AlarmManager am = (AlarmManager) getSystemService(ALARM_SERVICE);
            PendingIntent pi = PendingIntent.getService(this, 2001, new Intent(this, RhGuardService.class),
                    Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            else am.set(AlarmManager.RTC_WAKEUP, at, pi);
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        running = false;
        try { if (loop != null) loop.interrupt(); } catch (Throwable ignored) { }
        armAlarm(); // 被杀后由 alarm 复活
        super.onDestroy();
    }
}
